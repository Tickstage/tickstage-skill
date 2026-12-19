package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** One manual volley, shared by compatible flights. Only IDs survive the query.
 * The first flight keeps the explicit target. Each further rank makes at most one
 * nearest-enemy query, even when the group is much larger than the enemy count. */
final class TargetOrder {
    private final UUID[] targets;
    private int count, cursor;
    private boolean exhausted;

    TargetOrder(UUID primary, int limit) {
        targets = new UUID[limit];
        if (primary != null) targets[count++] = primary;
    }

    UUID next(CombatWorld world, UUID owner, double range) {
        if (!exhausted && count < targets.length && cursor == count) {
            var excluded = new LinkedHashSet<UUID>();
            excluded.add(owner);
            for (int i = 0; i < count; i++) excluded.add(targets[i]);
            var candidate = world.nearestEnemy(owner, owner, range, excluded).orElse(null);
            if (candidate == null || excluded.contains(candidate)) exhausted = true;
            else targets[count++] = candidate;
        }
        return count == 0 ? null : targets[cursor++ % count];
    }

    /** Each guard has its own staggered scan tick, so do not retain a list across ticks. */
    static UUID guard(CombatWorld world, UUID owner, double range, int slot, int limit) {
        int rank = slot % limit;
        if (rank == 0) return world.nearestEnemy(owner, owner, range, Set.of(owner)).orElse(null);
        var order = new TargetOrder(null, rank + 1);
        UUID result = null;
        for (int i = 0; i <= rank; i++) result = order.next(world, owner, range);
        return result;
    }
}
