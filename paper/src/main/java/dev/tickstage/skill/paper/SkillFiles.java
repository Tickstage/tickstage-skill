package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.Skill;

import dev.tickstage.skill.core.resource.ResourceDefinition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.Map;

final class SkillFiles {
    static Map<String, Skill> load(Path directory) throws IOException {
        return load(directory, null, Map.of());
    }

    static Map<String, Skill> load(Path directory, Path statuses, Map<String, ResourceDefinition> resources) throws IOException {
        return load(directory, statuses, resources, Set.of(), Set.of());
    }

    static Map<String, Skill> load(Path directory, Path statuses, Map<String, ResourceDefinition> resources,
                                   Set<String> mapped, Set<String> effects) throws IOException {
        var validation = new SkillValidation(resources,
                key -> mapped.contains(key) || PaperCombatWorld.supports(key),
                type -> type.equals("magic") || type.equals("physical"), id -> id.equals("lightning_arc") || effects.contains(id));
        var compiler = new SkillCompiler(loadStatuses(statuses, validation));
        var skills = new LinkedHashMap<String, Skill>();
        var sources = new LinkedHashMap<String, String>();
        try (var entries = Files.list(directory)) {
            for (var path : entries.filter(SkillFiles::isYaml).sorted().toList()) {
                String source = path.getFileName().toString();
                if (Files.size(path) > 4L * 65_536) throw new IllegalArgumentException(source + " 文件过大");
                Skill skill = compiler.compile(source, Files.readString(path));
                validation.check(source, skill);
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

    private static Map<String, StatusDefinition> loadStatuses(Path directory, SkillValidation validation) throws IOException {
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
                validation.check(source, status);
            }
        }
        return definitions;
    }

    static Map<String, Combo> combos(Path directory, Set<String> skills) throws IOException {
        if (Files.notExists(directory)) return Map.of();
        var compiler = new ComboCompiler();
        var definitions = new LinkedHashMap<String, Combo>();
        try (var entries = Files.list(directory)) {
            for (var path : entries.filter(SkillFiles::isYaml).sorted().toList()) {
                if (Files.size(path) > 4L * 65_536) throw new IllegalArgumentException(path + " 文件过大");
                var combo = compiler.compile(path.getFileName().toString(), Files.readString(path), skills);
                if (definitions.putIfAbsent(combo.id(), combo) != null)
                    throw new IllegalArgumentException(path + " 重复的连招 ID " + combo.id());
            }
        }
        return Collections.unmodifiableMap(definitions);
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString();
        return (name.endsWith(".yml") || name.endsWith(".yaml")) && Files.isRegularFile(path);
    }
}
