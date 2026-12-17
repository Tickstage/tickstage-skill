package dev.tickstage.skill.cli;

import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.status.StatusDefinition;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import java.util.function.Predicate;

import static dev.tickstage.skill.compiler.DefinitionFiles.read;

public final class Check {
    private static final String ITEMS = "离线仅校验材料键格式，物品是否已注册由 Paper 在加载时校验。";
    private static final String USAGE = "java -jar skill-check.jar [--statuses <目录>] [--resources <文件>] "
            + "[--effects <目录> [--pack-sha1 <SHA-1>]] "
            + "[--fragments <目录>] [--passives <文件>] [--combos <目录>] [--bindings <文件>] <技能.yml...>\n" + ITEMS;

    private Check() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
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
                    case "--effects", "--statuses", "--resources", "--passives", "--fragments", "--combos", "--bindings" -> {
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
            if (sha1 != null && !options.containsKey("--effects"))
                throw new IllegalArgumentException("--pack-sha1 需要同时指定 --effects");
            if (files.isEmpty()) throw new IllegalArgumentException("请指定技能文件");
        } catch (IllegalArgumentException error) {
            err.println(error.getMessage());
            err.println(USAGE);
            return 2;
        }

        SkillCompiler compiler;
        SkillValidation checks;
        try {
            var statuses = options.get("--statuses");
            compiler = statuses == null ? new SkillCompiler() : new SkillCompiler(DefinitionFiles.load(
                    statuses, "状态", new StatusCompiler()::compile, StatusDefinition::id));
            var resources = options.get("--resources");
            var definitions = resources == null ? null : new ResourceCompiler().compile(resources.toString(), read(resources));
            var directory = options.get("--effects");
            var effects = directory == null ? null : EffectFiles.load(directory, sha1);
            if (effects != null) {
                out.println("OK effects " + effects.size() + " " + directory);
                out.println("离线校验播放文件和特效引用，粒子与声音注册表由 Paper 在加载时校验。");
            }
            Predicate<String> supported = id -> effects == null || effects.contains(id)
                    || id.equals("lightning_arc") || id.equals("tickstage:guard_ring");
            checks = definitions != null ? new SkillValidation(definitions, key -> true, type -> true, supported)
                    : effects == null ? null : SkillValidation.effectsOnly(supported);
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
                Skill skill = compiler.compile(file.toString(), read(file));
                if (checks != null) checks.check(file.toString(), skill);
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
        var passives = options.get("--passives");
        if (passives != null) {
            try {
                var rules = new PassiveCompiler().compile(passives.toString(), read(passives), skills);
                out.println("OK passives " + rules.size() + " " + passives);
            } catch (IllegalArgumentException | IOException error) {
                err.println(error.getMessage());
                result = 1;
            }
        }
        var combos = options.get("--combos");
        var bindings = options.get("--bindings");
        try {
            Set<String> comboIds = Set.of();
            if (combos != null) {
                var comboCompiler = new ComboCompiler();
                comboIds = DefinitionFiles.load(combos, "连招",
                        (source, yaml) -> comboCompiler.compile(source, yaml, skills.keySet()), Combo::id).keySet();
                out.println("OK combos " + comboIds.size() + " " + combos);
            }
            if (bindings != null) {
                var inputs = new BindingCompiler().compileOffline(bindings.toString(), read(bindings),
                        skills.keySet(), comboIds);
                out.println("OK bindings " + inputs.size() + " " + bindings);
                out.println(ITEMS);
            }
        } catch (IllegalArgumentException | IOException error) {
            err.println(error.getMessage());
            result = 1;
        }
        return result;
    }
}
