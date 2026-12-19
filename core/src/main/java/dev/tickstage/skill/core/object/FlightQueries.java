package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import java.util.UUID;

/** Reuse only consecutive, identical tracking queries within one movement pass.
 * A hit, event or failed query invalidates the sample before callbacks may change the world. */
final class FlightQueries {
    private UUID owner, target;
    private double range;
    private Vec3 position;

    Vec3 acquire(CombatWorld world, UUID source, UUID victim, double max) {
        if (source.equals(owner) && victim.equals(target) && range == max) return position;
        invalidate();
        if (!world.active(victim) || !world.canTarget(source, source, victim, max)) return null;
        position = world.projectileWorld().position(victim).orElse(null);
        owner = source;
        target = victim;
        range = max;
        return position;
    }

    void invalidate() { owner = target = null; position = null; }
}
