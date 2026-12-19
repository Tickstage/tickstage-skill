package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.object.movement.FlightPath;
import dev.tickstage.skill.core.object.movement.MotionSpec;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import java.util.Set;
import java.util.UUID;

/** One moving object's state, independent of the summoning cast and any later catalog. */
final class Flight {
    final FlightPath path;
    final MotionSpec spec;
    final String skill;
    private final int delay;
    final int slot;
    private boolean redirected;
    TargetOrder order;
    // True until an explicit non-guard command takes control, including during the return leg.
    boolean guarding;
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private boolean fromFormation;
    private long formationStart;
    private Vec3 forward = new Vec3(0, 0, 1);
    Vec3 forward() { return forward; }
    UUID target;
    long changed;
    int obstructed;

    Flight(String skill, MotionSpec spec, int slot, int count, Vec3 center, long now, boolean guarding) {
        this.guarding = guarding;
        this.skill = skill;
        this.spec = spec;
        this.slot = slot;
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

    void place(ProjectileWorld space, UUID owner, Vec3 center, Vec3 forward) {
        this.forward = spec.tip() > 0 ? UP : forward;
        if (!spec.path().isEmpty()) path.place(center, forward);
        Vec3 slot = path.position();
        double fraction = space.terrainFraction(owner, center, slot, spec.collision());
        if (fraction <= 1) path.commit(clip(center, slot, fraction));
    }

    void enter(long now, UUID target, String previous) {
        fromFormation = target != null && "formation".equals(previous);
        if (fromFormation) formationStart = changed;
        this.target = target;
        order = null;
        redirected = false;
        changed = now;
        obstructed = 0;
    }

    private int launchDelay() { return spec.aimTicks() + (guarding ? 0 : delay); }

    String displayState(String state, long now) {
        int wait = launchDelay();
        return "seek".equals(state) && wait > 0 && now - changed <= wait ? "aim" : state;
    }

    enum Outcome { MOVED, LOST, HIT, BLOCKED, ARRIVED, STUCK }
    UUID victim;
    Vec3 blockedAt;

    Outcome advance(CombatWorld world, FlightQueries queries, UUID owner, Vec3 center, String state, long age, long now,
                    Vec3 forward, boolean retarget) {
        var space = world.projectileWorld();
        long phase = now - changed;
        String mode = state.equals("guard") ? "orbit" : state;
        Vec3 from = path.position();
        Vec3 goal = null;
        boolean aiming = false;
        if (mode.equals("seek")) {
            if (order != null) {
                target = order.next(world, owner, spec.range());
                order = null;
            }
            if (target == null) return Outcome.LOST;
            goal = queries.acquire(world, owner, target, spec.range());
            // Never restart the launch clock, retrace a segment, or redirect a confirmed impact.
            if (retarget && !redirected && (goal == null || goal.subtract(center).length() > spec.range())) {
                redirected = true;
                target = queries.replacement(world, owner, target, spec.range());
                if (target == null) return Outcome.LOST;
                goal = queries.acquire(world, owner, target, spec.range());
            }
            if (goal == null || goal.subtract(center).length() > spec.range()) return Outcome.LOST;
            // Hold the formation slot (including a moving anchor) until this object's launch.
            int launchDelay = launchDelay();
            if (phase <= launchDelay) {
                aiming = true;
                mode = fromFormation ? "formation" : "orbit";
                if (fromFormation) phase = now - formationStart;
            } else phase -= launchDelay;
        }
        Vec3 to = path.next(mode, center, goal, age, phase, forward);
        // The world coordinate is the contact point. Renderers place the hilt behind it.
        // Aim in place before firing, then align to the actual swept segment, not owner yaw.
        Vec3 direction = aiming ? goal.subtract(to) :
                mode.equals("seek") ? to.subtract(from) :
                mode.equals("return") && spec.tip() > 0 ? to.subtract(from) :
                mode.equals("orbit") && spec.tip() > 0 ? UP : forward;
        if (direction.length() > 1e-8)
            this.forward = mode.equals("seek") ? direction.normalize() : path.facing(this.forward, direction);
        Outcome result = Outcome.MOVED;
        if (mode.equals("seek")) {
            var hit = space.trace(owner, from, to, spec.collision(), Set.of()).orElse(null);
            if (hit != null) {
                to = from.add(to.subtract(from).multiply(hit.fraction()));
                victim = hit.target();
                result = victim == null ? Outcome.BLOCKED : Outcome.HIT;
                if (victim == null) {
                    blockedAt = to;
                    to = from;
                }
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
                    if (to.subtract(center).length() <= path.homeRadius(age) + 1e-5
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
        if (mode.equals("return") && path.arrived(center, age, forward)) return Outcome.ARRIVED;
        return result;
    }
}
