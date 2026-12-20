package dev.tickstage.skill.core;

final class Reservations {
    private final CombatLimits limits;
    private int projectiles;
    private int zones;
    private long rejected;

    Reservations(CombatLimits limits) { this.limits = java.util.Objects.requireNonNull(limits); }

    long rejected() { return rejected; }

    Claim acquire(Skill skill, int active, int flying, int fields) {
        var plan = skill.plan();
        int shots = plan.shots, areas = plan.zones;
        if (active >= limits.casts() || shots > limits.projectiles() - flying - projectiles
                || areas > limits.zones() - fields - zones) {
            rejected++;
            return null;
        }
        projectiles += shots;
        zones += areas;
        return new Claim(shots, areas, plan.needsParty, plan.hasMotion && skill.aimTarget());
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

        Claim reserveImpact(int count) {
            if (count > areas) throw new IllegalStateException("Unreserved impact zones");
            areas -= count;
            return new Claim(0, count, false, false);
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
