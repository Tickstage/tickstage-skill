package dev.tickstage.skill.offline;

import dev.tickstage.skill.compiler.ActionCatalog;
import dev.tickstage.skill.compiler.ApiOnly;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.compiler.ComboTiming;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.status.StatusDefinition;
import studio.fx.player.format.Playback;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static dev.tickstage.skill.compiler.DefinitionFiles.read;

/** Validated inputs for offline tools. The checker alone never retains playback timelines. */
public record OfflinePack(Map<String, Skill> skills, Map<String, ResourceDefinition> resources,
                          Map<String, Playback> effects, Map<String, Combo> combos) {
    public OfflinePack(Map<String, Skill> skills, Map<String, ResourceDefinition> resources, Map<String, Playback> effects) {
        this(skills, resources, effects, Map.of());
    }

    public OfflinePack {
        combos = Map.copyOf(combos);
        skills = Map.copyOf(skills);
        resources = Map.copyOf(resources);
        effects = Map.copyOf(effects);
    }

    private static final Set<String> BUILTIN_ATTRIBUTES = Set.of("attack", "health", "max_health", "armor");
    private static final String ITEMS = "离线仅校验材料键格式，物品是否已注册由 Paper 在加载时校验。";
    private static final String USAGE = "java -jar skill-check.jar --packs <包含 packs/ 的插件目录>\n"
            + "java -jar skill-check.jar --pack <技能包目录> [--config <config.yml>] [--actions <动作清单.json>] [--pack-sha1 <SHA-1>]\n"
            + "整包模式查找 skills/、config.yml 和配套文件，缺失的资源、特效目录按空集合处理。可显式指定配套路径。\n"
            + "java -jar skill-check.jar [--config <config.yml>] [--statuses <目录>] [--resources <文件>] "
            + "[--effects <目录> [--pack-sha1 <SHA-1>]] "
            + "[--actions <动作清单.json>] [--fragments <目录>] [--passives <文件>] [--combos <目录>] [--bindings <文件>] <技能.yml...>\n" + ITEMS;

    private static boolean builtinAttribute(String key) {
        return BUILTIN_ATTRIBUTES.contains(key) || DamagePipeline.DEFAULTS.containsKey(key);
    }

    /** Publish once on successful --pack validation only. File-list and help modes never publish. */
    public static int compile(String[] args, PrintStream out, PrintStream err, Consumer<OfflinePack> publish) {
        return compile(args, out, err, publish, null);
    }

    static int compile(String[] args, PrintStream out, PrintStream err, Consumer<OfflinePack> publish,
                       PackSetCheck collection) {
        var options = new HashMap<String, Path>();
        var files = new ArrayList<Path>();
        String sha1 = null;
        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--help", "-h" -> {
                        out.println(USAGE);
                        return 0;
                    }
                    case "--pack-sha1" -> {
                        if (sha1 != null) throw new IllegalArgumentException("重复参数 " + arg);
                        if (++i == args.length || !args[i].matches("[0-9a-fA-F]{40}"))
                            throw new IllegalArgumentException("--pack-sha1 需要 40 位十六进制值");
                        sha1 = args[i];
                    }
                    case "--pack", "--config", "--actions", "--effects", "--statuses", "--resources", "--passives", "--fragments", "--combos", "--bindings" -> {
                        if (++i == args.length || args[i].startsWith("-") || args[i].isBlank())
                            throw new IllegalArgumentException(arg + " 缺少路径");
                        if (options.putIfAbsent(arg, Path.of(args[i])) != null)
                            throw new IllegalArgumentException("重复参数 " + arg);
                    }
                    default -> {
                        if (arg.startsWith("-")) throw new IllegalArgumentException("未知参数 " + arg);
                        files.add(Path.of(arg));
                    }
                }
            }
            if (options.containsKey("--pack") && !files.isEmpty())
                throw new IllegalArgumentException("--pack 不能与单独的技能文件同时使用");
            if (sha1 != null && !options.containsKey("--effects") && !options.containsKey("--pack"))
                throw new IllegalArgumentException("--pack-sha1 需要同时指定 --effects 或 --pack");
            if (files.isEmpty() && !options.containsKey("--pack")) throw new IllegalArgumentException("请指定技能文件");
        } catch (IllegalArgumentException error) {
            err.println(error.getMessage());
            err.println(USAGE);
            return 2;
        }

        var pack = options.get("--pack");
        Map<String, Playback> timelines = publish != null && pack != null ? new HashMap<>() : null;
        Map<String, ResourceDefinition> definitions;
        var unverified = new TreeSet<String>();
        SkillCompiler compiler;
        SkillValidation checks;
        Set<String> exclusive = Set.of();
        try {
            if (pack != null) {
                var skillDir = pack.resolve("skills");
                if (collection == null || !Files.notExists(skillDir)) files.addAll(DefinitionFiles.yamlFiles(skillDir));
                if (collection == null && files.isEmpty()) throw new IllegalArgumentException(pack.resolve("skills") + " 中没有技能文件");
                for (String key : List.of("config", "statuses", "fragments", "combos", "effects", "resources", "bindings", "passives")) {
                    var name = switch (key) {
                        case "config", "resources", "bindings", "passives" -> key + ".yml";
                        default -> key;
                    };
                    var path = pack.resolve(name);
                    if (!Files.notExists(path)) options.putIfAbsent("--" + key, path);
                }
                if (sha1 != null && !options.containsKey("--effects"))
                    throw new IllegalArgumentException("指定 --pack-sha1 时需要 effects 目录");
            }
            var resources = options.get("--resources");
            definitions = resources == null ? null : new ResourceCompiler().compile(resources.toString(), read(resources));
            if (collection != null) definitions = collection.resources(definitions == null ? Map.of() : definitions);
            var directory = options.get("--effects");
            var effects = directory == null ? null : EffectFiles.load(directory, sha1, timelines);
            if (effects != null) {
                if (collection != null) collection.effects(effects);
                out.println("OK effects " + effects.size() + " " + directory);
                out.println("离线校验播放文件和特效引用，粒子与声音注册表由 Paper 在加载时校验。");
            }
            Predicate<String> supported = id -> (effects == null ? pack == null : effects.contains(id))
                    || id.equals("lightning_arc") || id.equals("tickstage:guard_ring") || dev.tickstage.skill.compiler.BuiltinFx.shape(id);
            if (pack != null) {
                checks = new SkillValidation(definitions == null ? Map.of() : definitions, key -> true,
                        type -> type.equals("magic") || type.equals("physical"), supported);
            } else if (definitions != null) {
                checks = new SkillValidation(definitions, key -> true, type -> true, supported);
            } else {
                checks = SkillValidation.effectsOnly(supported);
            }
            var config = options.get("--config");
            if (config != null) {
                var yaml = read(config);
                var aliases = AttributeSources.configuredAliases(config.toString(), yaml);
                exclusive = ApiOnly.parse(config.toString(), yaml);
                checks = checks.withAttributes(key -> builtinAttribute(key) || aliases.contains(key));
                out.println("OK config " + config);
            } else {
                checks = checks.withAttributes(key -> {
                    if (!builtinAttribute(key)) unverified.add(key);
                    return true;
                });
            }
            var actions = options.get("--actions");
            if (actions != null) {
                var catalog = ActionCatalog.parse(actions.toString(), read(actions));
                checks = checks.withActions(catalog);
                out.println("OK actions " + catalog.size() + " " + actions);
            }
            var statuses = options.get("--statuses");
            var statusCompiler = new StatusCompiler();
            var validation = checks;
            Map<String, StatusDefinition> states = statuses == null ? Map.of() : DefinitionFiles.load(
                    statuses, "状态", (source, yaml) -> {
                        var state = statusCompiler.compile(source, yaml);
                        validation.check(source, state);
                        return state;
                    }, StatusDefinition::id);
            compiler = new SkillCompiler(states);
            var library = options.get("--fragments");
            if (library != null) {
                compiler = compiler.withLibrary(library, checks);
                out.println("OK fragments " + library);
            }
        } catch (IllegalArgumentException | IOException error) {
            err.println(error.getMessage());
            return 1;
        }

        var sources = new HashMap<String, Path>();
        var skills = new HashMap<String, Skill>();
        int result = 0;
        for (Path file : files) {
            try {
                Skill skill = compiler.compile(file.toString(), read(file), checks);
                Path previous = sources.putIfAbsent(skill.id(), file);
                if (previous != null)
                    throw new IllegalArgumentException(file + " 与 " + previous + " 重复的技能 ID " + skill.id());
                skills.put(skill.id(), skill);
                out.println("OK " + skill.id() + " " + file);
            } catch (IllegalArgumentException | IOException error) {
                err.println(error.getMessage());
                result = 1;
            }
        }
        if (!unverified.isEmpty())
            out.println("未核对非内置属性 " + String.join(", ", unverified) + "。可用 --config <config.yml> 校验属性来源。");
        if (!options.containsKey("--actions") && skills.values().stream().anyMatch(s -> !s.extensions().isEmpty()))
            out.println("未核对扩展动作服务声明。可用 --actions <动作清单.json> 校验 ID 和参数名。");
        List<Passive> rules = List.of();
        var passives = options.get("--passives");
        if (passives != null) {
            try {
                rules = new PassiveCompiler().compile(passives.toString(), read(passives), skills);
                out.println("OK passives " + rules.size() + " " + passives);
            } catch (IllegalArgumentException | IOException error) {
                err.println(error.getMessage());
                result = 1;
            }
        }
        var combos = options.get("--combos");
        var bindings = options.get("--bindings");
        Map<String, Combo> sequences = Map.of();
        try {
            if (combos != null) {
                var comboCompiler = new ComboCompiler();
                sequences = DefinitionFiles.load(combos, "连招",
                        (source, yaml) -> comboCompiler.compile(source, yaml, skills.keySet()), Combo::id);
                for (var combo : sequences.values())
                    for (var warning : ComboTiming.warnings(combo, skills)) out.println("WARN " + warning);
            }
            if (combos != null) out.println("OK combos " + sequences.size() + " " + combos);
            Map<BindingCompiler.Input, BindingCompiler.Binding> inputs = Map.of();
            if (bindings != null) {
                inputs = new BindingCompiler().compileOffline(bindings.toString(), read(bindings),
                        skills.keySet(), sequences.keySet());
                out.println("OK bindings " + inputs.size() + " " + bindings);
                out.println(ITEMS);
            }
            if (collection == null) ApiOnly.validate(exclusive, skills, sequences.values(), rules, inputs.values());
            else collection.collect(exclusive, skills, sequences, rules, inputs);
        } catch (IllegalArgumentException | IOException error) {
            err.println(error.getMessage());
            result = 1;
        }
        if (result == 0 && pack != null) {
            out.println("OK pack " + skills.size() + " " + pack);
            if (publish != null) publish.accept(new OfflinePack(skills, definitions == null ? Map.of() : definitions, timelines, sequences));
        }
        return result;
    }
}
