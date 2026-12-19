package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.control.Control;

import java.util.List;
import java.util.UUID;

public enum AreaTarget {
    ENEMIES, MOB_PLAYERS, ALLIES, PARTY;

    public boolean hostile() { return this == ENEMIES || this == MOB_PLAYERS; }

    public List<UUID> select(AreaQuery query, UUID caster, UUID center, UUID aim, AreaShape shape,
                             int limit, boolean sight) {
        if (this == MOB_PLAYERS) return List.of();
        return this == ENEMIES ? query.enemies(caster, center, aim, shape, limit, sight)
                : query.allies(caster, center, aim, shape, limit, sight, this == PARTY);
    }

    public boolean permits(AreaQuery query, UUID caster, UUID recipient) {
        return switch (this) {
            case ENEMIES, MOB_PLAYERS -> !caster.equals(recipient);
            case ALLIES -> !caster.equals(recipient) && query.allied(caster, recipient);
            case PARTY -> query.allied(caster, recipient);
        };
    }

    public void validate(List<Action> actions) {
        if (hostile()) return;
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
