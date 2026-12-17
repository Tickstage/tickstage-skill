package dev.tickstage.skill.core;

/** Limits count active instances plus pending launches, not just this tick's work. */
public record CombatLimits(int casts, int projectiles, int zones) {
    public static final CombatLimits DEFAULT = new CombatLimits(1024, 10000, 2000);

    public CombatLimits {
        if (casts < 1 || projectiles < 0 || zones < 0)
            throw new IllegalArgumentException("Expected casts >= 1, projectiles and zones >= 0");
    }
}
