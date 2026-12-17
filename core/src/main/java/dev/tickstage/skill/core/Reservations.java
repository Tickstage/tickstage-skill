package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaTarget;

/** Reserve a whole burst before accepting it. Each emitted instance then occupies its own slot. */
final class Reservations {
    private final CombatLimits limits;
    private int projectiles;
    private int zones;
    private long rejected;

    Reservations(CombatLimits limits) { this.limits = java.util.Objects.requireNonNull(limits); }

    long rejected() { return rejected; }

    Claim acquire(Skill skill, int active, int flying, int fields) {
        int shots = 0, areas = 0;
        boolean needsParty = false;
        boolean needsDash = false;
        for (var action : skill.release()) {
            if (action instanceof Action.Zone zone) {
                areas++;
                needsParty |= zone.spec().target() != AreaTarget.ENEMIES;
            }
            if (action instanceof Action.Area area) needsParty |= area.target() != AreaTarget.ENEMIES;
            if (action instanceof Action.Motion && skill.aimTarget()) needsDash = true;
            if (action instanceof Action.Projectile) shots++;
            if (action instanceof Action.Repeat repeat) {
                for (var item : repeat.effects())
                    if (item instanceof Action.Projectile) shots += repeat.count();
            }
        }
        if (active >= limits.casts() || shots > limits.projectiles() - flying - projectiles
                || areas > limits.zones() - fields - zones) {
            rejected++;
            return null;
        }
        projectiles += shots;
        zones += areas;
        return new Claim(shots, areas, needsParty, needsDash);
    }

    final class Claim {
        private int shots;
        private int areas;

        final boolean needsParty;

        final boolean needsDash;

        private Claim(int shots, int areas, boolean needsParty, boolean needsDash) {
            this.needsDash = needsDash;
            this.needsParty = needsParty;
            this.shots = shots;
            this.areas = areas;
        }

        boolean needsFlights() { return shots > 0; }

        void launch() {
            if (shots == 0) throw new IllegalStateException("Unreserved projectile");
            shots--;
            projectiles--;
        }

        void createZone() {
            if (areas == 0) throw new IllegalStateException("Unreserved zone");
            areas--;
            zones--;
        }

        void release() {
            projectiles -= shots;
            zones -= areas;
            shots = areas = 0;
        }
    }
}
