package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.ApiOnly;
import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.PackManifest;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import dev.tickstage.skill.embedded.fx.format.Playback;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class PackCatalog {
    private record Unit(SkillCatalog catalog, Map<String, ResourceDefinition> resources,
                        Map<String, ObjectStyle> styles, Set<String> namespaces) {}

    private final SkillCatalog.Loader loader;
    private final Unit loose;
    private final Map<String, PackManifest> packs;
    private final Map<String, Unit> units;
    private final SkillCatalog catalog;
    private final Set<String> apiOnly;
    private final Map<String, ResourceDefinition> resources;
    private final Map<String, ObjectStyle> styles;

    private PackCatalog(SkillCatalog.Loader loader) {
        this.loader = loader;
        catalog = SkillCatalog.EMPTY;
        apiOnly = loader.apiOnly();
        resources = Map.of();
        styles = Map.of();
        packs = Map.of();
        units = Map.of();
        loose = new Unit(catalog, resources, styles, Set.of());
    }

    static PackCatalog startup(SkillCatalog.Loader base, java.util.function.Consumer<String> failure) {
        try {
            Files.createDirectories(base.folder().resolveSibling("packs"));
            return loadRoot(base);
        } catch (IOException | RuntimeException error) {
            failure.accept("技能加载失败，已停用全部技能。修复后执行 /tskill reload。 " + error.getMessage());
            return new PackCatalog(base);
        }
    }

    boolean ready() { return catalog != SkillCatalog.EMPTY; }

    static PackCatalog loadRoot(SkillCatalog.Loader base) throws IOException {
        var file = base.folder().resolveSibling("resources.yml");
        var definitions = Files.notExists(file) ? Map.<String, ResourceDefinition>of()
                : new ResourceCompiler().compile(file.toString(), DefinitionFiles.read(file));
        return load(new SkillCatalog.Loader(base.folder(), definitions, base.items(),
                base.mapped(), base.library(), base.apiOnly(), base.history()));
    }

    private PackCatalog(SkillCatalog.Loader loader, Unit loose, Map<String, PackManifest> manifests,
                        Map<String, Unit> ordered) {
        this.loader = loader;
        this.loose = loose;
        packs = Collections.unmodifiableMap(new TreeMap<>(manifests));
        units = Collections.unmodifiableMap(new LinkedHashMap<>(ordered));
        var combined = new Merge();
        combined.add(loose, "root");
        units.forEach((id, unit) -> {
            for (String ns : packs.get(id).namespaces())
                if (loose.namespaces.contains(ns))
                    throw new IllegalArgumentException("Duplicate namespace " + ns + " in root and " + id);
            combined.add(unit, id);
        });
        checkAttachments(loose, combined.effects, "root");
        units.forEach((id, unit) -> checkAttachments(unit, combined.effects, id));
        resources = Map.copyOf(combined.resources);
        styles = Map.copyOf(combined.styles);
        catalog = new SkillCatalog(Collections.unmodifiableMap(combined.skills), new InputBindings(combined.bindings),
                Map.copyOf(combined.effects), Map.copyOf(combined.combos), List.copyOf(combined.passives.values()));
        var exclusive = new HashSet<>(loader.apiOnly());
        packs.forEach((id, pack) -> {
            if (pack.apiOnly()) exclusive.addAll(skillIds(id));
        });
        apiOnly = Set.copyOf(exclusive);
        ApiOnly.validate(apiOnly, catalog.skills(), catalog.combos().values(),
                catalog.passives(), catalog.bindings().values(), loader.history());
    }

    Set<String> apiOnly() { return apiOnly; }
    SkillCatalog.Loader loader() { return loader; }
    SkillCatalog catalog() { return catalog; }
    Map<String, ResourceDefinition> resources() { return resources; }
    Map<String, PackManifest> packs() { return packs; }
    Map<String, ObjectStyle> styles() { return styles; }

    Set<String> skillIds(String id) {
        var unit = id == null ? loose : units.get(id);
        return unit == null ? Set.of() : unit.catalog.skills().keySet();
    }

    Set<String> affectedSkillIds(String id) {
        if (id == null) return catalog.skills().keySet();
        var affected = new HashSet<String>();
        var skills = new HashSet<String>();
        affected.add(id);
        for (String key : units.keySet()) {
            if (key.equals(id) || packs.get(key).depends().stream().anyMatch(affected::contains)) {
                affected.add(key);
                skills.addAll(skillIds(key));
            }
        }
        return Set.copyOf(skills);
    }

    static PackCatalog load(SkillCatalog.Loader loader) throws IOException {
        Path root = loader.folder().getParent();
        var manifests = PackManifest.discover(root.resolve("packs"));
        var order = PackManifest.order(manifests);
        var namespaces = PackManifest.checkDefinitions(root, null);
        var loose = new Unit(loader.loadDefinitions(), loader.resources(), styles(root), namespaces);
        var units = new LinkedHashMap<String, Unit>();
        for (var id : order)
            units.put(id, read(loader, manifests.get(id), units));
        return new PackCatalog(loader, loose, manifests, units);
    }

    PackCatalog reload(String id) throws IOException {
        if (!ready()) throw new IllegalStateException("请先执行 /tskill reload");
        var manifests = new TreeMap<>(packs);
        var directory = loader.folder().resolveSibling("packs").resolve(PackManifest.checkId(id));
        manifests.put(id, PackManifest.read(directory));
        var next = new LinkedHashMap<String, Unit>();
        for (String key : PackManifest.order(manifests)) {
            var manifest = manifests.get(key);
            if (key.equals(id)) next.put(key, read(loader, manifest, next));
            else {
                var unit = units.get(key);
                if (manifest.depends().contains(id)) {
                    var visible = available(loader, manifest, unit.resources, next);
                    var rules = new SkillValidation(visible, a -> true, t -> true, fx -> true);
                    unit.catalog.skills().forEach((skill, definition) -> rules.check(key + "/" + skill, definition));
                }
                next.put(key, unit);
            }
        }
        return new PackCatalog(loader, loose, manifests, next);
    }

    PackCatalog unload(String id) {
        if (!packs.containsKey(PackManifest.checkId(id))) throw new IllegalArgumentException("Unknown pack " + id);
        var manifests = new TreeMap<>(packs);
        manifests.remove(id);
        PackManifest.order(manifests);
        var next = new LinkedHashMap<>(units);
        next.remove(id);
        return new PackCatalog(loader, loose, manifests, next);
    }

    private static Unit read(SkillCatalog.Loader loader, PackManifest manifest, Map<String, Unit> units)
            throws IOException {
        var root = loader.folder().resolveSibling("packs").resolve(manifest.id());
        var namespaces = PackManifest.checkDefinitions(root, manifest);
        var file = root.resolve("resources.yml");
        Map<String, ResourceDefinition> own = Files.notExists(file) ? Map.of()
                : new ResourceCompiler().compile(file.toString(), DefinitionFiles.read(file));
        var visible = available(loader, manifest, own, units);
        var catalog = new SkillCatalog.Loader(root.resolve("skills"), visible, loader.items(),
                loader.mapped(), loader.library(), Set.of()).loadDefinitions();
        return new Unit(catalog, own, styles(root), namespaces);
    }

    private static void checkAttachments(Unit unit, Map<String, Playback> all, String source) {
        for (var style : unit.styles.values()) {
            if (!style.fxp().isEmpty() && all.containsKey(style.fxp()) && !unit.catalog.effects().containsKey(style.fxp()))
                throw new IllegalArgumentException(source + ": foreign display FXP " + style.fxp());
        }
    }

    private static Map<String, ResourceDefinition> available(SkillCatalog.Loader loader, PackManifest manifest,
            Map<String, ResourceDefinition> own, Map<String, Unit> units) {
        var visible = new LinkedHashMap<>(loader.resources());
        for (String id : manifest.depends()) merge(visible, units.get(id).resources, "resource", id);
        merge(visible, own, "resource", manifest.id());
        return visible;
    }

    private static Map<String, ObjectStyle> styles(Path directory) throws IOException {
        var file = directory.resolve("displays.yml");
        if (Files.notExists(file)) return Map.of();
        var yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(DefinitionFiles.read(file));
        } catch (InvalidConfigurationException error) {
            throw new IllegalArgumentException(file + ": " + error.getMessage(), error);
        }
        return ObjectStyle.load(yaml.getMapList("groups"), warning -> {
            throw new IllegalArgumentException(file + ": " + warning);
        });
    }

    private static <K,V> void merge(Map<K,V> result, Map<K,V> entries, String type, String source) {
        entries.forEach((key, value) -> {
            if (result.putIfAbsent(key, value) != null)
                throw new IllegalArgumentException("Duplicate " + type + " " + key + " in " + source);
        });
    }

    private static final class Merge {
        final Map<String, Skill> skills = new LinkedHashMap<>();
        final Map<String, Combo> combos = new LinkedHashMap<>();
        final Map<String, Playback> effects = new LinkedHashMap<>();
        final Map<String, ResourceDefinition> resources = new LinkedHashMap<>();
        final Map<String, ObjectStyle> styles = new LinkedHashMap<>();
        final Map<Input, Binding> bindings = new LinkedHashMap<>();
        final Map<String, Passive> passives = new LinkedHashMap<>();

        void add(Unit unit, String id) {
            merge(skills, unit.catalog.skills(), "skill", id);
            merge(combos, unit.catalog.combos(), "combo", id);
            merge(effects, unit.catalog.effects(), "effect", id);
            merge(resources, unit.resources, "resource", id);
            merge(styles, unit.styles, "display", id);
            merge(bindings, unit.catalog.bindings().entries(), "binding", id);
            for (var rule : unit.catalog.passives()) merge(passives, Map.of(rule.id(), rule), "passive", id);
        }
    }
}
