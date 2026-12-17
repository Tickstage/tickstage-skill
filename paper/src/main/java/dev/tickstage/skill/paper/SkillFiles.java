package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;

import dev.tickstage.skill.core.resource.ResourceDefinition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SkillFiles {
    static Map<String, Skill> load(Path directory) throws IOException {
        return load(directory, null, Map.of());
    }

    static Map<String, Skill> load(Path directory, Path statuses, Map<String, ResourceDefinition> resources) throws IOException {
        var compiler = new SkillCompiler(loadStatuses(statuses));
        var skills = new LinkedHashMap<String, Skill>();
        var sources = new LinkedHashMap<String, String>();
        try (var entries = Files.list(directory)) {
            for (var path : entries.filter(SkillFiles::isYaml).sorted().toList()) {
                String source = path.getFileName().toString();
                if (Files.size(path) > 4L * 65_536) throw new IllegalArgumentException(source + " 文件过大");
                Skill skill = compiler.compile(source, Files.readString(path));
                for (var entry : skill.cost().entrySet()) {
                    var resource = resources.get(entry.getKey());
                    if (resource == null || entry.getValue() > resource.max())
                        throw new IllegalArgumentException(source + " 未定义的资源或消耗超过上限 " + entry.getKey());
                }
                validate(source, skill.release(), resources);
                String previous = sources.putIfAbsent(skill.id(), source);
                if (previous != null) {
                    throw new IllegalArgumentException(source + " 与 " + previous + " 的技能 ID 重复 " + skill.id());
                }
                skills.put(skill.id(), skill);
            }
        }
        if (skills.isEmpty()) throw new IllegalArgumentException(directory + " 中没有技能文件");
        return Collections.unmodifiableMap(skills);
    }

    private static Map<String, StatusDefinition> loadStatuses(Path directory) throws IOException {
        if (directory == null || Files.notExists(directory)) return Map.of();
        var compiler = new StatusCompiler();
        var definitions = new LinkedHashMap<String, StatusDefinition>();
        try (var entries = Files.list(directory)) {
            for (var path : entries.filter(SkillFiles::isYaml).sorted().toList()) {
                String source = path.getFileName().toString();
                if (Files.size(path) > 4L * 65_536) throw new IllegalArgumentException(source + " 文件过大");
                var status = compiler.compile(source, Files.readString(path));
                if (definitions.putIfAbsent(status.id(), status) != null)
                    throw new IllegalArgumentException(source + " 重复的状态 " + status.id());
                for (var modifier : status.modifiers()) {
                    if (!PaperCombatWorld.supports(modifier.key()))
                        throw new IllegalArgumentException(source + " 不支持的属性 " + modifier.key());
                }
                if (status.periodic() != null) validate(source, List.of(status.periodic()), Map.of());
                if (status.onFull() != null) validate(source, List.of(status.onFull()), Map.of());
            }
        }
        return definitions;
    }

    private static void validate(String source, List<Action> actions, Map<String, ResourceDefinition> resources) {
        for (var action : actions) {
            switch (action) {
                case Action.Branch branch -> {
                    for (String key : branch.condition().attributes()) {
                        if (!PaperCombatWorld.supports(key))
                            throw new IllegalArgumentException(source + " 不支持的条件属性 " + key);
                    }
                    validate(source, branch.thenActions(), resources);
                    validate(source, branch.elseActions(), resources);
                }
                case Action.Zone zone -> {
                    var spec = zone.spec();
                    validate(source, spec.onEnter(), resources);
                    validate(source, spec.onExit(), resources);
                    validate(source, spec.onPulse(), resources);
                    validate(source, spec.onExpire(), resources);
                }
                case Action.Area area -> validate(source, area.effects(), resources);
                case Action.Projectile p -> validate(source, p.onHit(), resources);
                case Action.Chain chain -> validate(source, chain.effects(), resources);
                case Action.Repeat repeat -> validate(source, repeat.effects(), resources);
                case Action.Resource resource -> {
                    if (!resources.containsKey(resource.id()))
                        throw new IllegalArgumentException(source + " 未定义的资源 " + resource.id());
                }
                case Action.Delay ignored -> {}
                case Action.Status ignored -> {}
                case Action.RemoveStatus ignored -> {}
                case Action.Fx fx -> {
                    if (!fx.id().equals("lightning_arc")) {
                        throw new IllegalArgumentException(source + " 不支持的特效 " + fx.id());
                    }
                }
                case Action.Heal heal -> {
                    for (String key : heal.amount().attributes()) {
                        if (!PaperCombatWorld.supports(key))
                            throw new IllegalArgumentException(source + " 不支持的治疗属性 " + key);
                    }
                }
                case Action.Damage damage -> {
                    validate(source, damage.onDamage(), resources);
                    if (!damage.type().equals("magic") && !damage.type().equals("physical")) {
                        throw new IllegalArgumentException(source + " 不支持的伤害类型 " + damage.type());
                    }
                    for (String key : damage.amount().attributes()) {
                        if (!PaperCombatWorld.supports(key)) {
                            throw new IllegalArgumentException(source + " 不支持的属性 " + key);
                        }
                    }
                }
            }
        }
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString();
        return (name.endsWith(".yml") || name.endsWith(".yaml")) && Files.isRegularFile(path);
    }
}
