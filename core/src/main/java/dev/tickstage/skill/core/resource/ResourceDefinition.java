package dev.tickstage.skill.core.resource;

/** Initial balance is granted on first access. Regeneration is measured per 20 ticks. */
public record ResourceDefinition(double max, double initial, double regenPerSecond) {
    public ResourceDefinition {
        if (!Double.isFinite(max) || max <= 0 || !(initial >= 0 && initial <= max)
                || !Double.isFinite(regenPerSecond) || regenPerSecond < 0)
            throw new IllegalArgumentException("Invalid resource definition");
    }
}
