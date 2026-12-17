package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.control.Control;

import java.util.List;
import java.util.UUID;

/** PARTY includes the caster in the same geometry, visibility and nearest-N selection as teammates. */
public enum AreaTarget {
    ENEMIES, ALLIES, PARTY;

    public List<UUID> select(AreaQuery query, UUID caster, UUID center, UUID aim, AreaShape shape,
                             int limit, boolean sight) {
        return this == ENEMIES ? query.enemies(caster, center, aim, shape, limit, sight)
                : query.allies(caster, center, aim, shape, limit, sight, this == PARTY);
    }

    /** A host callback can change team membership between two effects or between zone samples. */
    public boolean permits(AreaQuery query, UUID caster, UUID recipient) {
        return switch (this) {
            case ENEMIES -> !caster.equals(recipient);
            case ALLIES -> !caster.equals(recipient) && query.allied(caster, recipient);
            case PARTY -> query.allied(caster, recipient);
        };
    }

    /** Validate compiled actions too, including shared fragments and unreachable branches. */
    public void validate(List<Action> actions) {
        if (this == ENEMIES) return;
        for (Action action : actions) {
            switch (action) {
                case Action.Heal ignored -> {}
                case Action.Fx ignored -> {}
                case Action.RemoveStatus ignored -> {}
                case Action.Resource change -> {
                    if (change.delta() < 0) throw new IllegalArgumentException("Friendly areas cannot consume resources");
                }
                case Action.Status apply -> {
                    var status = apply.definition();
                    var flags = status.controls();
                    if (status.periodic() != null || status.onFull() != null || flags.contains(Control.STUN)
                            || flags.contains(Control.ROOT) || flags.contains(Control.SILENCE)
                            || status.modifiers().stream().anyMatch(m -> m.add() < 0 || m.multiplier() < 1))
                        throw new IllegalArgumentException("Unsafe status for friendly area: " + status.id());
                }
                case Action.Branch branch -> {
                    validate(branch.thenActions());
                    validate(branch.elseActions());
                }
                default -> throw new IllegalArgumentException("Unsupported friendly area effect: "
                        + action.getClass().getSimpleName());
            }
        }
    }
}
