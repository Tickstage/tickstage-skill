package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import java.util.Locale;

/** One-shot, data-free particle shapes. No engine clock, actors or combat state are mutated. */
public enum ParticleShape {
    VORTEX(0xad52ff, 0xff92dd), SOLAR(0xff520d, 0xffe384),
    AEGIS(0x32e6ff, 0xb5fff8), BLOOM(0x3dff8c, 0xffed9a),
    THUNDER(0x559dff, 0xf6ffff), WIND(0x72faff, 0xf5ffff);

    public final String id;
    public final int primary, accent;

    ParticleShape(int primary, int accent) {
        this.id = "tickstage:" + name().toLowerCase(Locale.ROOT);
        this.primary = primary;
        this.accent = accent;
    }

    private static final ParticleShape[] ALL = values();
    public static ParticleShape find(String id) {
        for (var shape : ALL) if (shape.id.equals(id)) return shape;
        return null;
    }

    public Vec3 sample(int index, int tick) {
        double t = index / 32d, a = t * Math.TAU, phase = Math.floorMod(tick, 80) * Math.TAU / 80;
        double radius, y;
        switch (this) {
            case VORTEX -> {
                double k = (index % 16) / 15d;
                radius = .5 + k * 4.5;
                a = a * 3 + phase * 3;
                y = .18 + (1 - k) * 2.4;
            }
            case SOLAR -> {
                radius = 4.8 + .55 * Math.sin(8*a);
                y = .24 + .25 * (1 + Math.cos(8*a));
                a += phase;
            }
            case AEGIS -> {
                double h = 2*t-1;
                a = index * 2.399963 + phase * 3;
                radius = 1.8 * Math.sqrt(1-h*h);
                y = 1.35 + 1.65*h;
            }
            case BLOOM -> {
                radius = .95 + .55 * Math.cos(5*a);
                y = .9 + .7 * Math.sin(phase * 2 + a);
                a += phase;
            }
            case THUNDER -> {
                double k = (index % 16) / 15d;
                radius = .14 + .46 * Math.sin(k * 13 + phase);
                a = Math.floor(index / 16d)*Math.PI + phase + 13*k;
                y = .25 + 7.5*k;
            }
            case WIND -> {
                radius = 1.25;
                y = .8 + .6*Math.sin(2*a);
                a += phase;
            }
            default -> throw new AssertionError();
        }
        return new Vec3(radius*Math.cos(a), y, radius*Math.sin(a));
    }
}
