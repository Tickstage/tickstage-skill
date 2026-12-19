package dev.tickstage.skill.compiler;

import com.google.gson.stream.JsonReader;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Shared manifest, directory and ownership checks for Paper and the standalone checker. */
public record PackManifest(String id, Set<String> namespaces, Set<String> depends) {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,31}");
    private static final int LIMIT = 256;

    public PackManifest {
        checkId(id);
        namespaces = Set.copyOf(namespaces);
        depends = Set.copyOf(depends);
        if (namespaces.isEmpty() || namespaces.size() > LIMIT || depends.size() > LIMIT)
            throw new IllegalArgumentException("Expected 1..256 namespaces and at most 256 dependencies");
        namespaces.forEach(PackManifest::checkId);
        depends.forEach(PackManifest::checkId);
        if (depends.contains(id)) throw new IllegalArgumentException("Pack depends on itself: " + id);
    }

    public static String checkId(String id) {
        if (id == null || !ID.matcher(id).matches())
            throw new IllegalArgumentException("Invalid pack id or namespace: " + id);
        return id;
    }

    public boolean owns(String key) {
        int colon = key.indexOf(':');
        return colon > 0 && namespaces.contains(key.substring(0, colon));
    }

    public static PackManifest parse(String source, String yaml) {
        var fields = YamlValue.parse(source, yaml).fields("id", "namespaces", "depends");
        var id = fields.require("id").string();
        return new PackManifest(id, names(fields.get("namespaces"), Set.of(id)),
                names(fields.get("depends"), Set.of()));
    }

    private static Set<String> names(YamlValue field, Set<String> fallback) {
        if (field == null) return fallback;
        var result = new HashSet<String>();
        for (var entry : list(field, LIMIT)) {
            if (!result.add(checkId(entry.string()))) throw entry.error("duplicate name: " + entry.string());
        }
        return result;
    }

    private static List<YamlValue> list(YamlValue value, int limit) {
        if (value.node() instanceof SequenceNode seq && Tag.SEQ.equals(seq.getTag()) && seq.getValue().isEmpty())
            return List.of();
        return value.sequence(limit);
    }

    private static void noLink(Path file) {
        if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("Pack symlink forbidden: " + file);
    }

    public static Map<String, PackManifest> discover(Path packsDirectory) throws IOException {
        noLink(packsDirectory);
        if (Files.notExists(packsDirectory)) return Map.of();
        var result = new TreeMap<String, PackManifest>();
        try (var entries = Files.newDirectoryStream(packsDirectory)) {
            for (var dir : entries) {
                noLink(dir);
                if (dir.getFileName().toString().startsWith(".") || !Files.isDirectory(dir)) continue;
                if (result.size() >= LIMIT) throw new IllegalArgumentException("At most 256 packs");
                var manifest = read(dir);
                if (result.putIfAbsent(manifest.id(), manifest) != null)
                    throw new IllegalArgumentException("Duplicate pack " + manifest.id());
            }
        }
        return result;
    }

    public static PackManifest read(Path directory) throws IOException {
        String expected = checkId(directory.getFileName().toString());
        if (directory.getParent() != null) noLink(directory.getParent());
        // Do not follow links, including links hidden under a definition or effects directory.
        try (var tree = Files.walk(directory)) { tree.forEach(PackManifest::noLink); }
        if (Files.exists(directory.resolve("config.yml")))
            throw new IllegalArgumentException(directory + ": config.yml belongs to the plugin root");
        var file = directory.resolve("pack.yml");
        var manifest = parse(file.toString(), DefinitionFiles.read(file));
        if (!expected.equals(manifest.id())) throw new IllegalArgumentException(file + ": expected id " + expected);
        return manifest;
    }

    /** Stable dependency-first order. Duplicate namespace claims are rejected even in empty packs. */
    public static List<String> order(Map<String, PackManifest> packs) {
        if (packs.size() > LIMIT) throw new IllegalArgumentException("At most 256 packs");
        var remaining = new TreeMap<>(packs);
        var owners = new HashMap<String, String>();
        remaining.forEach((key, pack) -> {
            if (!pack.id().equals(key)) throw new IllegalArgumentException("Mismatched pack id " + key);
            for (String ns : pack.namespaces()) {
                String previous = owners.putIfAbsent(ns, key);
                if (previous != null) throw new IllegalArgumentException("Duplicate namespace " + ns + ": " + previous + ", " + key);
            }
            for (String dependency : pack.depends())
                if (!packs.containsKey(dependency)) throw new IllegalArgumentException(key + " requires missing pack " + dependency);
        });
        var result = new ArrayList<String>();
        while (!remaining.isEmpty()) {
            int before = remaining.size();
            remaining.values().removeIf(pack -> {
                if (pack.depends().stream().anyMatch(remaining::containsKey)) return false;
                result.add(pack.id());
                return true;
            });
            if (remaining.size() == before) throw new IllegalArgumentException("Pack dependency cycle: " + remaining.keySet());
        }
        return List.copyOf(result);
    }

    /** Validate IDs before compilation discards template/unused status names. Null denotes loose root files. */
    public static Set<String> checkDefinitions(Path directory, PackManifest manifest) throws IOException {
        var used = new HashSet<String>();
        Consumer<YamlValue> claim = field -> {
            String key = SkillCompiler.identifier(field);
            if (manifest != null && !manifest.owns(key))
                throw field.error("Key outside pack " + manifest.id + " namespaces: " + key);
            if (key.contains(":")) used.add(key.substring(0, key.indexOf(':')));
        };
        for (String kind : List.of("skills", "statuses", "fragments", "combos")) {
            var dir = directory.resolve(kind);
            if (Files.notExists(dir)) continue;
            for (var path : DefinitionFiles.yamlFiles(dir)) {
                var fields = yaml(path).fields(k -> {});
                claim.accept(fields.require("id"));
                if (kind.equals("skills")) {
                    checkActions(fields.require("release"), claim);
                    var locals = fields.get("fragments");
                    if (locals != null) for (var body : locals.fields(k -> {}).values().values())
                        checkActions(body.isMapping() ? body.fields(k -> {}).require("effects") : body, claim);
                }
                if (kind.equals("fragments")) checkActions(fields.require("effects"), claim);
            }
        }
        var resources = directory.resolve("resources.yml");
        if (Files.exists(resources)) yaml(resources).fields(claim);
        var passives = directory.resolve("passives.yml");
        if (Files.exists(passives))
            for (var entry : list(yaml(passives), 64)) claim.accept(entry.fields(k -> {}).require("id"));
        var displays = directory.resolve("displays.yml");
        if (Files.exists(displays)) {
            var groups = yaml(displays).fields("groups").require("groups");
            var seen = new HashSet<String>();
            for (var row : list(groups, 1024)) {
                var group = row.fields(k -> {}).require("group");
                claim.accept(group);
                if (!seen.add(group.string())) throw group.error("Duplicate display group " + group.string());
            }
        }
        var effects = directory.resolve("effects");
        if (Files.exists(effects)) try (var files = Files.newDirectoryStream(effects, "*.fxp.json")) {
            for (var file : files) {
                String ns = effectNamespace(file);
                if (manifest != null && !manifest.namespaces.contains(ns))
                    throw new IllegalArgumentException(file + ": FXP namespace not owned by " + manifest.id);
                used.add(ns);
            }
        }
        return Set.copyOf(used);
    }

    private static YamlValue yaml(Path file) throws IOException {
        return YamlValue.parse(file.toString(), DefinitionFiles.read(file));
    }

    // These four actions can only occur at release level. Other references use the local compiler.
    private static void checkActions(YamlValue entries, Consumer<YamlValue> claim) {
        for (var entry : list(entries, 1024)) {
            var fields = entry.fields(k -> {});
            for (var key : List.of("command", "spawn"))
                if (fields.get(key) != null) claim.accept(fields.get(key).fields(k -> {}).require("group"));
            var zone = fields.get("zone");
            if (zone != null) {
                var key = zone.fields(k -> {}).get("key");
                if (key != null) claim.accept(key);
            }
            var end = fields.get("endZone");
            if (end != null) claim.accept(end.isMapping() ? end.fields(k -> {}).require("key") : end);
        }
    }

    // FXP keeps the namespace separate from its short ID. Validate only metadata here;
    // the host's existing FXP parser will validate the timeline and actual assets.
    private static String effectNamespace(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > 16L * 1024 * 1024)
            throw new IOException("Invalid FXP file " + file);
        try (var in = new JsonReader(Files.newBufferedReader(file))) {
            in.beginObject();
            while (in.hasNext()) {
                if (!in.nextName().equals("effect")) { in.skipValue(); continue; }
                in.beginObject();
                while (in.hasNext()) {
                    if (in.nextName().equals("namespace")) return in.nextString();
                    in.skipValue();
                }
                in.endObject();
            }
        } catch (IllegalStateException malformed) {
            throw new IllegalArgumentException("Invalid FXP metadata in " + file, malformed);
        }
        throw new IllegalArgumentException("Missing namespace in " + file);
    }
}
