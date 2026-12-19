package dev.tickstage.skill.preview;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.tickstage.skill.core.projectile.Vec3;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Strict scenario input. Reject duplicate keys, scalar coercion, and silently ignored assertions. */
final class ScenarioInput {
    private static final int MAX_BYTES = 256 * 1024;
    private ScenarioInput() {}

    static JsonObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES)
            throw new IllegalArgumentException("Expected a scenario file of at most 256 KiB");
        try (var stream = Files.newInputStream(file)) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Scenario exceeds 256 KiB");
            String source = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            try (var reader = new JsonReader(new StringReader(source))) {
                reader.setStrictness(Strictness.STRICT);
                var value = value(reader, 0);
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException("Trailing JSON data");
                return fields(value, "scenario", "ticks", "actors", "steps");
            }
        }
    }

    private static JsonElement value(JsonReader reader, int depth) throws IOException {
        if (depth > 10) throw new IllegalArgumentException("Scenario nesting exceeds 10");
        return switch (reader.peek()) {
            case BEGIN_ARRAY -> {
                reader.beginArray();
                var array = new JsonArray();
                while (reader.hasNext()) array.add(value(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var object = new JsonObject();
                while (reader.hasNext()) {
                    var key = reader.nextName();
                    if (object.has(key)) throw new IllegalArgumentException("Duplicate key at " + reader.getPath());
                    object.add(key, value(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case NUMBER -> {
                var n = reader.nextString();
                if (n.length() > 48) throw new IllegalArgumentException("Number too long at " + reader.getPath());
                var number = new BigDecimal(n);
                double asDouble = number.doubleValue();
                if (!Double.isFinite(asDouble) || (asDouble == 0 && number.signum() != 0))
                    throw new IllegalArgumentException("Number out of range at " + reader.getPath());
                yield new JsonPrimitive(number);
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            default -> throw new IllegalArgumentException("Unexpected value at " + reader.getPath());
        };
    }

    static JsonObject fields(JsonElement node, String name, String... keys) {
        if (node == null || !node.isJsonObject()) throw new IllegalArgumentException("Expected object " + name);
        var obj = node.getAsJsonObject();
        var allowed = Set.of(keys);
        for (String k : obj.keySet())
            if (keys.length > 0 && !allowed.contains(k)) throw new IllegalArgumentException("Unknown field " + name + "." + k);
        return obj;
    }

    static JsonArray array(JsonObject obj, String key, int min, int max) {
        var v = obj.get(key);
        if (v == null || !v.isJsonArray() || v.getAsJsonArray().size() < min || v.getAsJsonArray().size() > max)
            throw new IllegalArgumentException("Expected " + key + " array of length " + min + ".." + max);
        return v.getAsJsonArray();
    }

    static String id(JsonObject obj, String key) {
        var v = obj.get(key);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()
                || !v.getAsString().matches("[A-Za-z][A-Za-z0-9_:.\\-]{0,95}"))
            throw new IllegalArgumentException("Expected identifier " + key);
        return v.getAsString();
    }

    static double number(JsonElement v, String key, double min, double max) {
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()
                || !(v.getAsDouble() >= min && v.getAsDouble() <= max))
            throw new IllegalArgumentException("Expected " + key + " in [" + min + "," + max + "]");
        return v.getAsDouble();
    }

    static int integer(JsonObject obj, String key, int min, int max) {
        number(obj.get(key), key, min, max);
        try { return obj.get(key).getAsBigDecimal().intValueExact(); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("Expected integer " + key); }
    }

    static Vec3 point(JsonObject obj, String key) {
        var coords = array(obj, key, 3, 3);
        return new Vec3(number(coords.get(0), key, -1e6, 1e6), number(coords.get(1), key, -1e6, 1e6),
                number(coords.get(2), key, -1e6, 1e6));
    }
}
