package dev.tickstage.skill.core.variable;

import dev.tickstage.skill.core.Formula;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Engine-thread numeric state. Missing names read as zero. A zero write releases the slot.
 * Every cast has a private frame; objects copy the cast values at spawn and own a second frame.
 * Only the owner frame is shared, and its lifetime and namespace belong to the host.
 */
public final class Variables {
    public static final int MAX_KEYS = 64;
    public static final double MAX_VALUE = 1_000_000_000d;
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,31}");

    public enum Scope { CAST, OBJECT, OWNER }

    public record Key(Scope scope, String name) {
        public Key {
            Objects.requireNonNull(scope);
            checkName(name);
        }

        public static Key parse(String token) {
            if (token.startsWith("var.cast.")) return new Key(Scope.CAST, token.substring("var.cast.".length()));
            if (token.startsWith("var.object.")) return new Key(Scope.OBJECT, token.substring("var.object.".length()));
            if (token.startsWith("var.owner.")) return new Key(Scope.OWNER, token.substring("var.owner.".length()));
            throw new IllegalArgumentException("Invalid variable reference " + token);
        }
    }

    private static void checkName(String name) {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("Invalid variable name " + name);
    }

    private static final class Frame {
        private Map<String, Double> data;

        double get(String name) {
            return data == null ? 0 : data.getOrDefault(name, 0d);
        }

        void put(String name, double value) {
            if (!Double.isFinite(value) || Math.abs(value) > MAX_VALUE)
                throw new IllegalArgumentException("Variable " + name + " out of bounds");
            if (value == 0) {
                if (data != null) data.remove(name);
                return;
            }
            if (data == null) data = new HashMap<>();
            if (data.size() >= MAX_KEYS && !data.containsKey(name))
                throw new IllegalStateException("Variable limit exceeded: " + MAX_KEYS);
            data.put(name, value);
        }

        Frame copy() {
            var copy = new Frame();
            if (data != null && !data.isEmpty()) copy.data = new HashMap<>(data);
            return copy;
        }
    }

    public static final class Owner {
        private final Frame frame;

        public Owner() { this(new Frame()); }
        private Owner(Frame frame) { this.frame = frame; }

        public void clear() { frame.data = null; }
    }

    private final Owner owner;
    private final Frame cast;
    private final Frame object;

    public Variables() { this(new Owner(), new Frame(), null); }

    private Variables(Owner owner, Frame cast, Frame object) {
        this.owner = Objects.requireNonNull(owner);
        this.cast = cast;
        this.object = object;
    }

    public static Variables forCast(Owner owner) { return new Variables(owner, new Frame(), null); }

    public Variables forObject() { return new Variables(owner, cast.copy(), new Frame()); }

    public static Variables forObject(Owner owner, Map<String, Double> castSnapshot) {
        Frame cast = new Frame();
        if (castSnapshot.size() > MAX_KEYS) throw new IllegalArgumentException("Too many cast variables");
        castSnapshot.forEach((name, value) -> {
            checkName(name);
            cast.put(name, value);
        });
        return new Variables(owner, cast, new Frame());
    }

    public Map<String, Double> castSnapshot() {
        return cast.data == null ? Map.of() : Map.copyOf(cast.data);
    }

    public Map<String, Double> objectSnapshot() {
        return object == null || object.data == null ? Map.of() : Map.copyOf(object.data);
    }

    /** Isolate even owner variables, for a full value snapshot. */
    public Variables copy() {
        return new Variables(new Owner(owner.frame.copy()), cast.copy(), object == null ? null : object.copy());
    }

    /** Publish the validated release prefix only after the host has committed its resource payment.
     * Preserve the owner frame identity shared with live objects. */
    public void commitWritesFrom(Variables staged) {
        owner.frame.data = staged.owner.frame.copy().data;
        cast.data = staged.cast.copy().data;
    }

    private Frame frame(Key key) {
        return switch (key.scope()) {
            case CAST -> cast;
            case OWNER -> owner.frame;
            case OBJECT -> {
                if (object == null) throw new IllegalStateException("Object variable outside an object: " + key.name());
                yield object;
            }
        };
    }

    public double get(Key key) { return frame(key).get(key.name()); }
    public void set(Key key, double value) { frame(key).put(key.name(), value); }

    public void add(Key key, double delta) {
        Frame frame = frame(key);
        frame.put(key.name(), frame.get(key.name()) + delta);
    }

    /** Delegate all host reads without storing a mutable current-cast pointer on the world. */
    public Formula.Context bind(Formula.Context world) {
        Objects.requireNonNull(world);
        return new Formula.Context() {
            @Override public double get(UUID actor, String key) { return world.get(actor, key); }
            @Override public double resource(UUID actor, String id) { return world.resource(actor, id); }
            @Override public int stacks(UUID source, UUID target, String id) { return world.stacks(source, target, id); }
            @Override public double variable(Key key) { return Variables.this.get(key); }
        };
    }
}
