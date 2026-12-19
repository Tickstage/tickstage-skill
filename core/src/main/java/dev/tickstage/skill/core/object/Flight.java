package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.object.movement.FlightPath;
import dev.tickstage.skill.core.object.movement.MotionSpec;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Aim;
import java.util.Set;
import java.util.UUID;

/** One moving object's state, independent of the summoning cast and any later catalog. */
final class Flight {
    final FlightPath path;
    final MotionSpec spec;
    final String skill;
    private final int delay;
    // True until an explicit non-guard command takes control, including during the return leg.
    boolean guarding;
    UUID target;
    long changed;
    int obstructed;

    Flight(String skill, MotionSpec spec, int slot, int count, Vec3 center, long now, boolean guarding) {
        this.guarding = guarding;
        this.skill = skill;
        this.spec = spec;
        this.delay = slot * spec.stagger();
        this.changed = now;
        this.path = new FlightPath(spec, slot, count, center);
    }

    // The collision box includes its boundary. Stop just short so the next sweep can move away.
    private static Vec3 clip(Vec3 from, Vec3 to, double fraction) {
        Vec3 step = to.subtract(from);
        double length = step.length();
        if (fraction <= 0 || length == 0) return from;
        return from.add(step.multiply(Math.max(0, fraction - 1e-5 / length)));
    }

    void place(ProjectileWorld space, UUID owner, Vec3 center) {
        Vec3 slot = path.position();
        double fraction = space.terrainFraction(owner, center, slot, spec.collision());
        if (fraction <= 1) path.commit(clip(center, slot, fraction));
    }

    void enter(long now, UUID target) {
        this.target = target;
        changed = now;
        obstructed = 0;
    }

    enum Outcome { MOVED, LOST, HIT, BLOCKED, ARRIVED, STUCK }
    UUID victim;

    Outcome advance(CombatWorld world, UUID owner, Vec3 center, String state, long age, long now) {
        var space = world.projectileWorld();
        long phase = now - changed;
        String mode = state.equals("guard") ? "orbit" : state;
        Vec3 goal = null;
        if (state.equals("seek")) {
            // Automatic launches were already staggered by the acquisition schedule.
            int launchDelay = guarding ? 0 : delay;
            if (phase <= launchDelay) mode = "orbit";
            else {
                phase -= launchDelay;
                if (target == null || !world.active(target)) return Outcome.LOST;
                goal = space.position(target).orElse(null);
                if (goal == null || goal.subtract(center).length() > spec.range()
                        || !world.canTarget(owner, owner, target, spec.range())) return Outcome.LOST;
            }
        }
        Vec3 from = path.position();
        Vec3 to = mode.equals("formation")
                ? path.next(mode, center, goal, age, phase, space.aim(owner).map(Aim::direction).orElse(new Vec3(0, 0, 1)))
                : path.next(mode, center, goal, age, phase);
        Outcome result = Outcome.MOVED;
        if (mode.equals("seek")) {
            var hit = space.trace(owner, from, to, spec.collision(), Set.of()).orElse(null);
            if (hit != null) {
                to = from.add(to.subtract(from).multiply(hit.fraction()));
                victim = hit.target();
                result = victim == null ? Outcome.BLOCKED : Outcome.HIT;
                if (victim == null) to = from;
            }
        } else if (!from.equals(to)) {
            double wall = space.terrainFraction(owner, from, to, spec.collision());
            if (wall <= 1) {
                // Terrain can change after spawn. Re-anchor a covered object without emitting
                // a trail or attacking across the intervening wall. Never warp on an ordinary hit.
                if (wall == 0 && !from.equals(center)
                        && !space.obstructed(owner, center, center, spec.collision())) {
                    path.commit(center);
                    obstructed = 0;
                    return Outcome.MOVED;
                }
                to = clip(from, to, wall);
                if (mode.equals("return")) {
                    // A blocked slot still counts as home on the owner's side of the wall.
                    // Do not mistake a wall between a returning object and its owner for arrival.
                    if (to.subtract(center).length() <= Math.hypot(spec.radius(), spec.height()) + 1e-5
                            && !space.obstructed(owner, center, to, spec.collision())) {
                        result = Outcome.ARRIVED;
                    } else if (++obstructed >= 20) return Outcome.STUCK;
                }
            } else obstructed = 0;
        }
        path.commit(to);
        if (!from.equals(to)) {
            try { space.trail(owner, from, to); }
            catch (RuntimeException ignored) { /* Optional presentation cannot cancel a hit. */ }
        }
        if (mode.equals("return") && path.arrived(center, age)) return Outcome.ARRIVED;
        return result;
    }
}
