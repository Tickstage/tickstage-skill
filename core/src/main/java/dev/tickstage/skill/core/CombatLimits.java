package dev.tickstage.skill.core;

/** Limits count active instances plus pending launches, not just this tick's work. */
public record CombatLimits(int casts, int projectiles, int zones, int objects, int objectsPerOwner, int objectWorkPerTick,
                           int movingObjects) {
    public CombatLimits(int casts, int projectiles, int zones, int objects, int objectsPerOwner, int objectWorkPerTick) {
        this(casts, projectiles, zones, objects, objectsPerOwner, objectWorkPerTick, 1024);
    }

    public CombatLimits(int casts, int projectiles, int zones, int objects, int objectsPerOwner) {
        this(casts, projectiles, zones, objects, objectsPerOwner, 20000);
    }

    public CombatLimits(int casts, int projectiles, int zones) {
        this(casts, projectiles, zones, 10000, 128);
    }

    public static final CombatLimits DEFAULT = new CombatLimits(1024, 10000, 2000);

    public CombatLimits {
        if (objects < 0 || objectsPerOwner < 0 || objectWorkPerTick < 0 || movingObjects < 0) throw new IllegalArgumentException("Negative object limit");
        if (casts < 1 || projectiles < 0 || zones < 0)
            throw new IllegalArgumentException("Expected casts >= 1, projectiles and zones >= 0");
    }
}
