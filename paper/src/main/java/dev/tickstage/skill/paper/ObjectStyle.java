package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Immutable configuration. Bad visual entries never invalidate the underlying skill catalog. */
record ObjectStyle(String item, String model, Vec3 offset, Float tipOffset, float scale, Facing facing, Vec3 rotation,
                   String fxp, Map<Cue, Signal> signals, Map<String, Phase> phases) {
    record Phase(ObjectStyle appearance, String trail, int interval, Signal enter) {}
    private static final Set<String> STATES = Set.of("orbit", "formation", "aim", "seek", "return", "guard");
    private static final Set<String> FIELDS = Set.of("item", "item-model", "scale", "tip-offset", "rotation",
            "offset", "facing", "trail", "interval", "enter");
    enum Facing { FORWARD, VELOCITY, FIXED }
    enum Cue {
        SPAWN("minecraft:block.amethyst_block.chime", 1.25f),
        CONTACT("", 1f),
        BLOCKED("", 1f),
        ARRIVED("", 1f),
        DAMAGED("minecraft:entity.player.attack.sweep", 1.15f),
        RECALL("minecraft:item.trident.return", 1.45f),
        DESTROY("", 1f);

        final String sound;
        final float pitch;
        Cue(String sound, float pitch) { this.sound = sound; this.pitch = pitch; }
    }
    record Signal(String sound, String particle, float volume, float pitch) {}
    private static final Vec3 ZERO = new Vec3(0, 0, 0);
    static final ObjectStyle DEFAULT = parse(Map.of(), Map.of());

    static Map<String, ObjectStyle> load(List<Map<?, ?>> groups, Consumer<String> warn) {
        var styles = new HashMap<String, ObjectStyle>();
        for (var row : groups) {
            try {
                String group = text(row, "group", "");
                Skill.checkId(group);
                if (styles.putIfAbsent(group, parse(row, phases(row, warn))) != null)
                    warn.accept("重复的运动展示组，保留第一项 " + group);
            } catch (IllegalArgumentException failure) {
                warn.accept("运动展示组已忽略 " + row.get("group") + " " + failure.getMessage());
            }
        }
        return Map.copyOf(styles);
    }

    private static Map<String, Phase> phases(Map<?, ?> row, Consumer<String> warn) {
        if (!row.containsKey("phases")) return Map.of();
        if (!(row.get("phases") instanceof Map<?, ?> raw)) {
            warn.accept("阶段外观配置已忽略 " + row.get("group"));
            return Map.of();
        }
        var phases = new HashMap<String, Phase>();
        for (var entry : raw.entrySet()) {
            try {
                if (!(entry.getKey() instanceof String name) || !STATES.contains(name)
                        || !(entry.getValue() instanceof Map<?, ?> fields)
                        || fields.keySet().stream().anyMatch(k -> !(k instanceof String) || !FIELDS.contains(k)))
                    throw new IllegalArgumentException("phase");
                var merged = new HashMap<Object, Object>(row);
                // Switching the material also switches back to its vanilla model unless specified.
                if (fields.containsKey("item")) merged.remove("item-model");
                merged.putAll(fields);
                Object rawInterval = fields.containsKey("interval") ? fields.get("interval") : 1;
                if (!(rawInterval instanceof Number interval) || interval.intValue() < 1 || interval.intValue() > 40
                        || interval.doubleValue() != interval.intValue())
                    throw new IllegalArgumentException("interval");
                phases.put(name, new Phase(parse(merged, Map.of()), text(fields, "trail", ""), interval.intValue(),
                        signal(fields, "enter", "", 1)));
            } catch (IllegalArgumentException invalid) {
                warn.accept("阶段外观已忽略 " + row.get("group") + "." + entry.getKey() + " " + invalid.getMessage());
            }
        }
        return Map.copyOf(phases);
    }

    private static Signal signal(Map<?, ?> row, String key, String sound, float pitch) {
        var node = row.get(key);
        if (node != null && !(node instanceof Map)) throw new IllegalArgumentException(key);
        Map<?, ?> fields = node == null ? Map.of() : (Map<?, ?>) node;
        return new Signal(text(fields, "sound", sound), text(fields, "particle", ""),
                number(fields, "volume", .4f, 0, 2), number(fields, "pitch", pitch, .5f, 2));
    }

    private static ObjectStyle parse(Map<?, ?> row, Map<String, Phase> phases) {
        var signals = new EnumMap<Cue, Signal>(Cue.class);
        for (var cue : Cue.values())
            signals.put(cue, signal(row, cue.name().toLowerCase(Locale.ROOT), cue.sound, cue.pitch));
        return new ObjectStyle(text(row, "item", "IRON_SWORD"), text(row, "item-model", ""),
                vector(row, "offset", 4), row.containsKey("tip-offset") ? number(row, "tip-offset", 0, 0, 8) : null,
                number(row, "scale", 1.05f, .01f, 8),
                Facing.valueOf(text(row, "facing", "forward").toUpperCase(Locale.ROOT)),
                vector(row, "rotation", 360), text(row, "fxp", ""), Map.copyOf(signals), phases);
    }

    private static String text(Map<?, ?> values, String key, String fallback) {
        if (!values.containsKey(key)) return fallback;
        if (values.get(key) instanceof String value) return value.trim();
        throw new IllegalArgumentException(key);
    }

    private static float number(Map<?, ?> values, String key, float fallback, float lower, float upper) {
        if (!values.containsKey(key)) return fallback;
        if (values.get(key) instanceof Number n && n.doubleValue() >= lower && n.doubleValue() <= upper)
            return n.floatValue();
        throw new IllegalArgumentException(key);
    }

    private static Vec3 vector(Map<?, ?> row, String key, int limit) {
        if (!row.containsKey(key)) return ZERO;
        if (!(row.get(key) instanceof List<?> v) || v.size() != 3) throw new IllegalArgumentException(key);
        for (var n : v)
            if (!(n instanceof Number value) || !(Math.abs(value.doubleValue()) <= limit))
                throw new IllegalArgumentException(key);
        return new Vec3(((Number) v.get(0)).doubleValue(), ((Number) v.get(1)).doubleValue(),
                ((Number) v.get(2)).doubleValue());
    }
}
