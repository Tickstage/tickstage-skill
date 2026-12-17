package dev.tickstage.skill.cli;

import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.status.StatusDefinition;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public final class Check {
    private static final String USAGE = "java -jar skill-check.jar [--statuses <目录>] [--resources <文件>] [--passives <文件>] <技能.yml...>";

    private Check() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        var options = new HashMap<String, Path>();
        var files = new ArrayList<Path>();
        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--help", "-h" -> {
                        out.println(USAGE);
                        return 0;
                    }
                    case "--statuses", "--resources", "--passives" -> {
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
            if (files.isEmpty()) throw new IllegalArgumentException("请指定技能文件");
        } catch (IllegalArgumentException error) {
            err.println(error.getMessage());
            err.println(USAGE);
            return 2;
        }

        SkillCompiler compiler;
        Map<String, ResourceDefinition> definitions;
        try {
            compiler = new SkillCompiler(loadStatuses(options.get("--statuses")));
            var resources = options.get("--resources");
            definitions = resources == null ? null : new ResourceCompiler().compile(resources.toString(), read(resources));
        } catch (IllegalArgumentException | IOException | UncheckedIOException error) {
            err.println(error.getMessage());
            return 1;
        }

        var sources = new HashMap<String, Path>();
        var skills = new HashMap<String, Skill>();
        var checks = definitions == null ? null : new SkillValidation(definitions, key -> true, type -> true, id -> true);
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
        return result;
    }

    private static String read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException(path + " 不是可读取的普通文件");
        if (Files.size(path) > 4L * 65_536) throw new IOException(path + " 文件过大");
        try {
            return Files.readString(path);
        } catch (IOException error) {
            throw new IOException(path + " 读取失败 " + error.getMessage(), error);
        }
    }

    private static Map<String, StatusDefinition> loadStatuses(Path directory) throws IOException {
        if (directory == null) return Map.of();
        var statuses = new HashMap<String, StatusDefinition>();
        var compiler = new StatusCompiler();
        try (var entries = Files.list(directory)) {
            for (var file : entries.filter(Files::isRegularFile).sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".yml") && !name.endsWith(".yaml")) continue;
                var status = compiler.compile(file.toString(), read(file));
                if (statuses.putIfAbsent(status.id(), status) != null)
                    throw new IllegalArgumentException(file + " 重复的状态 ID " + status.id());
            }
        }
        return statuses;
    }
}
