package dev.tickstage.skill.core;

import java.util.List;
import dev.tickstage.skill.core.geometry.AreaShape;

public record Charge(int minTicks, int maxTicks, double maxScale, List<Tier> tiers, boolean stationary) {
    public record Tier(int ticks, double scale, double radius, String timeline) {
        public Tier {
            if (ticks < 0 || !(scale >= 1 && scale <= 16) || !(radius > 0 && radius <= 1)
                    || timeline != null && !timeline.matches("[a-zA-Z_][a-zA-Z0-9_.-]{0,47}"))
                throw new IllegalArgumentException("Invalid charge tier");
        }
        public AreaShape shape(AreaShape base) {
            if (radius == 1) return base;
            return switch (base) {
                case AreaShape.Sphere s -> new AreaShape.Sphere(s.radius()*radius);
                case AreaShape.Cylinder s -> new AreaShape.Cylinder(s.radius()*radius, s.height());
                case AreaShape.Sector s -> new AreaShape.Sector(s.radius()*radius, s.height(), s.angleDegrees());
                default -> base;
            };
        }
    }

    public Charge(int min, int max, double scale) { this(min, max, scale, List.of(), false); }

    public Charge {
        Skill.checkTicks(minTicks, 0);
        Skill.checkTicks(maxTicks, 1);
        tiers = List.copyOf(tiers);
        if (minTicks > maxTicks || !(maxScale >= 1 && maxScale <= 16) || tiers.size() > 16)
            throw new IllegalArgumentException("Invalid charge bounds");
        int previous = -1;
        for (var tier : tiers) {
            if (tier.ticks <= previous || tier.ticks > maxTicks || previous < 0 && tier.ticks != minTicks
                    || tier.scale > maxScale) throw new IllegalArgumentException("Invalid charge thresholds");
            previous = tier.ticks;
        }
    }

    public Tier tier(long held) {
        for (int i = tiers.size()-1; i >= 0; i--) if (held >= tiers.get(i).ticks) return tiers.get(i);
        double power = held >= maxTicks ? maxScale : held <= minTicks ? 1 :
                1 + (maxScale - 1) * (held - minTicks) / (maxTicks - minTicks);
        return new Tier(0, power, 1, null);
    }

    public double scale(long held) { return tier(held).scale(); }
}
