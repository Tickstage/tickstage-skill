package dev.tickstage.skill.offline;

import dev.tickstage.skill.compiler.ApiOnly;
import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.PackManifest;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.resource.ResourceDefinition;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PackSetCheck {
    private final Map<String, Map<String, ResourceDefinition>> exports = new HashMap<>();
    private final Map<BindingCompiler.Input, Path> bindings = new HashMap<>();
    private final Map<String, Path> effects = new HashMap<>();
    private final Map<String, Skill> skills = new HashMap<>();
    private final List<Combo> combos = new ArrayList<>();
    private final List<Passive> passives = new ArrayList<>();
    private final List<BindingCompiler.Binding> inputs = new ArrayList<>();
    private final Set<String> exclusive = new java.util.HashSet<>();
    private Path directory;
    private PackManifest manifest;

    private PackSetCheck() {}

    public static int check(Path root, PrintStream out, PrintStream err) {
        try {
            Path folder = root.resolve("packs");
            if (!Files.isDirectory(folder)) throw new IllegalArgumentException("Expected packs/ under " + root);
            var manifests = PackManifest.discover(folder);
            var order = PackManifest.order(manifests);
            var loose = PackManifest.checkDefinitions(root, null);
            var collection = new PackSetCheck();
            var config = root.resolve("config.yml");
            for (String id : order) {
                var pack = manifests.get(id);
                for (var namespace : pack.namespaces()) if (loose.contains(namespace))
                    throw new IllegalArgumentException(id + " conflicts with root namespace " + namespace);
                PackManifest.checkDefinitions(folder.resolve(id), pack);
            }
            if (!collection.compile(root, null, config, out, err)) return 1;
            for (String id : order)
                if (!collection.compile(folder.resolve(id), manifests.get(id), config, out, err)) return 1;
            ApiOnly.validate(collection.exclusive, collection.skills, collection.combos, collection.passives, collection.inputs);
            out.println("OK packs " + order.size() + " " + root);
            return 0;
        } catch (IllegalArgumentException | IOException error) {
            err.println(error.getMessage());
            return 1;
        }
    }

    private boolean compile(Path dir, PackManifest pack, Path config, PrintStream out, PrintStream err) {
        directory = dir;
        manifest = pack;
        String[] args = Files.exists(config)
                ? new String[]{"--pack", dir.toString(), "--config", config.toString()}
                : new String[]{"--pack", dir.toString()};
        return OfflinePack.compile(args, out, err, null, this) == 0;
    }

    Map<String, ResourceDefinition> resources(Map<String, ResourceDefinition> own) {
        exports.put(manifest == null ? "" : manifest.id(), own);
        if (manifest == null) return own;
        var visible = new HashMap<>(exports.get(""));
        for (String id : manifest.depends()) visible.putAll(exports.get(id));
        visible.putAll(own);
        return visible;
    }

    private <K> void claim(Map<K, Path> index, K key) {
        Path previous = index.putIfAbsent(key, directory);
        if (previous != null) throw new IllegalArgumentException("Duplicate " + key + " in " + previous + " and " + directory);
    }

    void effects(Set<String> ids) { ids.forEach(id -> claim(effects, id)); }

    void collect(Set<String> apiOnly, Map<String, Skill> localSkills, Map<String, Combo> localCombos,
                 List<Passive> rules, Map<BindingCompiler.Input, BindingCompiler.Binding> controls) {
        exclusive.addAll(apiOnly);
        if (manifest != null && manifest.apiOnly()) exclusive.addAll(localSkills.keySet());
        controls.keySet().forEach(key -> claim(bindings, key));
        skills.putAll(localSkills);
        combos.addAll(localCombos.values());
        passives.addAll(rules);
        inputs.addAll(controls.values());
    }
}
