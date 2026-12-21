package dev.tickstage.skill.core.projectile;

public record ProjectileSpec(double speed, double range, int lifetimeTicks, double turnDegreesPerTick,
                             double radius, int pierce, double arcHeight, boolean impactBlocks) {
    public ProjectileSpec(double speed, double range, int lifetimeTicks, double turnDegreesPerTick,
                          double radius, int pierce) {
        this(speed, range, lifetimeTicks, turnDegreesPerTick, radius, pierce, 0, false);
    }

    public ProjectileSpec {
        if (!(arcHeight >= 0 && arcHeight <= 16)) throw new IllegalArgumentException("Expected arcHeight in [0,16]");
        if (impactBlocks && pierce != 0) throw new IllegalArgumentException("Block impacts stop on first contact");
        if (!(speed > 0 && speed <= 1280)) throw new IllegalArgumentException("Speed must be in (0,1280]");
        if (!(range > 0 && range <= 64)) throw new IllegalArgumentException("Range must be in (0,64]");
        if (lifetimeTicks < 1 || lifetimeTicks > 72000) throw new IllegalArgumentException("Invalid lifetime");
        if (!(turnDegreesPerTick >= 0 && turnDegreesPerTick <= 180))
            throw new IllegalArgumentException("Turn must be in [0,180]");
        if (!(radius >= 0 && radius <= 4)) throw new IllegalArgumentException("Radius must be in [0,4]");
        if (pierce < 0 || pierce > 16) throw new IllegalArgumentException("Pierce must be in [0,16]");
    }
}
