package dev.tickstage.skill.compiler;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import dev.tickstage.skill.core.ExtensionSignature;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;

/** Portable service declarations only. No plugin code or server objects cross the file boundary. */
public final class ActionCatalog {
    private final Map<String, ExtensionSignature> signatures;

    public ActionCatalog(Collection<ExtensionSignature> declarations) {
        var byId = new TreeMap<String, ExtensionSignature>();
        for (var signature : declarations)
            if (byId.putIfAbsent(signature.id(), signature) != null)
                throw new IllegalArgumentException("重复的扩展动作 " + signature.id());
        signatures = Collections.unmodifiableMap(byId);
    }

    public int size() { return signatures.size(); }

    void check(String source, ExtensionSignature required) {
        var actual = signatures.get(required.id());
        if (actual == null) throw new IllegalArgumentException(source + " 未注册扩展动作 " + required.id());
        if (!actual.equals(required)) throw new IllegalArgumentException(source + " 扩展动作 " + required.id()
                + " 参数不匹配，声明 args " + actual.args() + " options " + actual.options()
                + "，技能使用 args " + required.args() + " options " + required.options());
    }

    public String json() throws IOException {
        var text = new StringWriter();
        try (var writer = new JsonWriter(text)) {
            writer.beginObject().name("version").value(1).name("actions").beginArray();
            for (var signature : signatures.values()) {
                writer.beginObject().name("id").value(signature.id()).name("args").beginArray();
                for (String name : new TreeSet<>(signature.args())) writer.value(name);
                writer.endArray().name("options").beginArray();
                for (String name : new TreeSet<>(signature.options())) writer.value(name);
                writer.endArray().endObject();
            }
            writer.endArray().endObject();
        }
        // All IDs are ASCII. Keep exports readable via DefinitionFiles.read.
        if (text.getBuffer().length() > DefinitionFiles.MAX_BYTES) throw new IOException("扩展动作清单过大");
        return text.toString();
    }

    public static ActionCatalog parse(String source, String json) {
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            var keys = new HashSet<String>();
            var declarations = new ArrayList<ExtensionSignature>();
            while (reader.hasNext()) {
                String name = field(reader, keys);
                switch (name) {
                    case "version" -> {
                        if (reader.peek() != JsonToken.NUMBER || !reader.nextString().equals("1"))
                            throw new IllegalArgumentException("不支持的扩展动作清单版本");
                    }
                    case "actions" -> {
                        reader.beginArray();
                        while (reader.hasNext()) declarations.add(signature(reader));
                        reader.endArray();
                    }
                    default -> throw new IllegalArgumentException("未知字段 " + name);
                }
            }
            reader.endObject();
            if (keys.size() != 2 || reader.peek() != JsonToken.END_DOCUMENT)
                throw new IllegalArgumentException("需要完整的 version 和 actions");
            return new ActionCatalog(declarations);
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            throw new IllegalArgumentException(source + " 扩展动作清单无效 " + e.getMessage(), e);
        }
    }

    private static ExtensionSignature signature(JsonReader reader) throws IOException {
        reader.beginObject();
        var keys = new HashSet<String>();
        String id = null;
        Set<String> args = null, options = null;
        while (reader.hasNext()) {
            String name = field(reader, keys);
            switch (name) {
                case "id" -> id = text(reader);
                case "args" -> args = names(reader);
                case "options" -> options = names(reader);
                default -> throw new IllegalArgumentException("未知动作字段 " + name);
            }
        }
        reader.endObject();
        if (id == null || args == null || options == null)
            throw new IllegalArgumentException("动作声明需要 id、args 和 options");
        return new ExtensionSignature(id, args, options);
    }

    private static String field(JsonReader reader, Set<String> keys) throws IOException {
        String name = reader.nextName();
        if (!keys.add(name)) throw new IllegalArgumentException("重复字段 " + name);
        return name;
    }

    private static Set<String> names(JsonReader reader) throws IOException {
        reader.beginArray();
        var names = new HashSet<String>();
        while (reader.hasNext()) {
            if (!names.add(text(reader))) throw new IllegalArgumentException("重复的动作参数 " + reader.getPath());
        }
        reader.endArray();
        return names;
    }

    private static String text(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.STRING) throw new IllegalArgumentException("需要字符串 " + reader.getPath());
        return reader.nextString();
    }
}
