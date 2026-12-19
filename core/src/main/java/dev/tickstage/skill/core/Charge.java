package dev.tickstage.skill.core;

public record Charge(int minTicks, int maxTicks, double maxScale) {
    public Charge {
        Skill.checkTicks(minTicks, 0);
        Skill.checkTicks(maxTicks, 1);
        if (minTicks > maxTicks || !(maxScale >= 1 && maxScale <= 16))
            throw new IllegalArgumentException("Invalid charge bounds");
    }

    double scale(long held) {
        if (held >= maxTicks) return maxScale;
        if (held <= minTicks) return 1;
        return 1 + (maxScale - 1) * (held - minTicks) / (maxTicks - minTicks);
    }
}
