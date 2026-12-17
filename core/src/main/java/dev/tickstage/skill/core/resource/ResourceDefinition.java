package dev.tickstage.skill.core.resource;

/** Initial balance is granted on first access. Regeneration is measured per 20 ticks. */
public record ResourceDefinition(double max, double initial, double regenPerSecond, String name) {
    public ResourceDefinition(double max, double initial, double regenPerSecond) {
        this(max, initial, regenPerSecond, null);
    }

    public ResourceDefinition {
        if (!Double.isFinite(max) || max <= 0 || !(initial >= 0 && initial <= max)
                || !Double.isFinite(regenPerSecond) || regenPerSecond < 0)
            throw new IllegalArgumentException("Invalid resource definition");
        if (name != null && (name.length() > 32 || name.chars().allMatch(Character::isSpaceChar)
                || name.chars().anyMatch(Character::isISOControl)))
            throw new IllegalArgumentException("Expected nonblank resource name up to 32 characters without controls");
    }
}
