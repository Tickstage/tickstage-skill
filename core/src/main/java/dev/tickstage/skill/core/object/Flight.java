package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.object.movement.FlightPath;
import dev.tickstage.skill.core.object.movement.MotionSpec;
import dev.tickstage.skill.core.projectile.Vec3;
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
        Vec3 to = path.next(mode, center, goal, age, phase);
        Outcome result = Outcome.MOVED;
        if (mode.equals("seek")) {
            var hit = space.trace(owner, from, to, spec.collision(), Set.of()).orElse(null);
            if (hit != null) {
                to = from.add(to.subtract(from).multiply(hit.fraction()));
                victim = hit.target();
                result = victim == null ? Outcome.BLOCKED : Outcome.HIT;
                if (victim == null) to = from;
            }
        } else if (mode.equals("return") && space.obstructed(owner, from, to, spec.collision())) {
            return ++obstructed >= 20 ? Outcome.STUCK : Outcome.MOVED;
        }
        obstructed = 0;
        path.commit(to);
        if (!from.equals(to)) {
            try { space.trail(owner, from, to); }
            catch (RuntimeException ignored) { /* Optional presentation cannot cancel a hit. */ }
        }
        if (mode.equals("return") && path.arrived(center, age)) return Outcome.ARRIVED;
        return result;
    }
}
