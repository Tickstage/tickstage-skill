package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

/** Reuse up to eight target samples per owner/range within one movement pass.
 * A hit, event or failed query invalidates the samples before callbacks may change the world. */
final class FlightQueries {
    private UUID owner;
    private double range;
    private final HashMap<UUID, Vec3> positions = new HashMap<>();
    private final HashMap<UUID, UUID> replacements = new HashMap<>();

    private void select(UUID source, double max) {
        if (!source.equals(owner) || range != max) {
            invalidate();
            owner = source;
            range = max;
        }
    }

    Vec3 acquire(CombatWorld world, UUID source, UUID victim, double max) {
        select(source, max);
        if (positions.containsKey(victim)) return positions.get(victim);
        Vec3 point = world.active(victim) && world.canTarget(source, source, victim, max)
                ? world.projectileWorld().position(victim).orElse(null) : null;
        if (positions.size() >= 8) positions.clear();
        positions.put(victim, point);
        return point;
    }

    UUID replacement(CombatWorld world, UUID source, UUID lost, double max) {
        select(source, max);
        if (replacements.containsKey(lost)) return replacements.get(lost);
        UUID next = world.nearestEnemy(source, source, max, Set.of(source, lost)).orElse(null);
        if (replacements.size() >= 8) replacements.clear();
        replacements.put(lost, next);
        return next;
    }

    void invalidate() {
        owner = null;
        positions.clear();
        replacements.clear();
    }
}
