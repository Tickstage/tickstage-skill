package dev.tickstage.skill.cli;

import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.Action;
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
import java.util.List;
import java.util.Map;

public final class Check {
    private static final String USAGE = "java -jar skill-check.jar [--statuses <目录>] [--resources <文件>] <技能.yml...>";

    private Check() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Path statuses = null, resources = null;
        var files = new ArrayList<Path>();
        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--help", "-h" -> {
                        out.println(USAGE);
                        return 0;
                    }
                    case "--statuses", "--resources" -> {
                        if (++i == args.length || args[i].startsWith("-") || args[i].isBlank())
                            throw new IllegalArgumentException(arg + " 缺少路径");
                        if (arg.equals("--statuses")) {
                            if (statuses != null) throw new IllegalArgumentException("重复参数 " + arg);
                            statuses = Path.of(args[i]);
                        } else {
                            if (resources != null) throw new IllegalArgumentException("重复参数 " + arg);
                            resources = Path.of(args[i]);
                        }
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
            compiler = new SkillCompiler(loadStatuses(statuses));
            definitions = resources == null ? null : new ResourceCompiler().compile(resources.toString(), read(resources));
        } catch (IllegalArgumentException | IOException | UncheckedIOException error) {
            err.println(error.getMessage());
            return 1;
        }

        var sources = new HashMap<String, Path>();
        int result = 0;
        for (Path file : files) {
            try {
                Skill skill = compiler.compile(file.toString(), read(file));
                if (definitions != null) validate(file, skill, definitions);
                Path previous = sources.putIfAbsent(skill.id(), file);
                if (previous != null)
                    throw new IllegalArgumentException(file + " 与 " + previous + " 重复的技能 ID " + skill.id());
                out.println("OK " + skill.id() + " " + file);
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

    private static void validate(Path file, Skill skill, Map<String, ResourceDefinition> definitions) {
        skill.cost().forEach((id, price) -> {
            var resource = definitions.get(id);
            if (resource == null) throw new IllegalArgumentException(file + " 未定义的资源 " + id);
            if (price > resource.max()) throw new IllegalArgumentException(file + " 消耗超过资源上限 " + id);
        });
        validateActions(file, skill.release(), definitions);
    }

    private static void validateActions(Path file, List<Action> actions, Map<String, ResourceDefinition> definitions) {
        for (Action action : actions) {
            switch (action) {
                case Action.Resource resource -> {
                    if (!definitions.containsKey(resource.id()))
                        throw new IllegalArgumentException(file + " 未定义的资源 " + resource.id());
                }
                case Action.Damage hit -> validateActions(file, hit.onDamage(), definitions);
                case Action.Zone zone -> {
                    var spec = zone.spec();
                    validateActions(file, spec.onEnter(), definitions);
                    validateActions(file, spec.onExit(), definitions);
                    validateActions(file, spec.onPulse(), definitions);
                    validateActions(file, spec.onExpire(), definitions);
                }
                case Action.Area area -> validateActions(file, area.effects(), definitions);
                case Action.Projectile projectile -> validateActions(file, projectile.onHit(), definitions);
                case Action.Repeat repeat -> validateActions(file, repeat.effects(), definitions);
                case Action.Chain chain -> validateActions(file, chain.effects(), definitions);
                case Action.Branch branch -> {
                    validateActions(file, branch.thenActions(), definitions);
                    validateActions(file, branch.elseActions(), definitions);
                }
                default -> {}
            }
        }
    }
}
