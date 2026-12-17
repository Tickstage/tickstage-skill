package dev.tickstage.skill.core;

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
        for (var action : skill.release()) {
            if (action instanceof Action.Zone) areas++;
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
        return new Claim(shots, areas);
    }

    final class Claim {
        private int shots;
        private int areas;

        private Claim(int shots, int areas) {
            this.shots = shots;
            this.areas = areas;
        }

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
