package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.status.StatusDefinition;
import studio.fx.player.format.Playback;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

final class SkillFiles {
    record StudioAsset(Playback data) implements Action.Fx.Asset {
        @Override public String id() { return data.id(); }
    }

    static Map<String, Skill> load(Path directory) throws IOException {
        return load(directory, null, Map.of());
    }

    static Map<String, Skill> load(Path directory, Path statuses, Map<String, ResourceDefinition> resources) throws IOException {
        return load(directory, statuses, resources, Set.of(), Map.of());
    }

    static Map<String, Skill> load(Path directory, Path statuses, Map<String, ResourceDefinition> resources,
                                   Set<String> mapped, Map<String, Playback> effects) throws IOException {
        var validation = new SkillValidation(resources,
                key -> mapped.contains(key) || PaperCombatWorld.supports(key),
                type -> type.equals("magic") || type.equals("physical"), id -> id.equals("lightning_arc")
                        || id.equals("tickstage:guard_ring") || effects.containsKey(id));
        var base = new SkillCompiler(loadStatuses(statuses, validation), id -> {
            var data = effects.get(id);
            return data == null ? null : new StudioAsset(data);
        });
        Path fragments = directory.resolveSibling("fragments");
        var compiler = Files.notExists(fragments) ? base : base.withLibrary(fragments, validation);
        var skills = DefinitionFiles.load(directory, "技能", (source, yaml) -> {
            Skill skill = compiler.compile(source, yaml);
            validation.check(source, skill);
            return skill;
        }, Skill::id);
        if (skills.isEmpty()) throw new IllegalArgumentException(directory + " 中没有技能文件");
        return skills;
    }

    private static Map<String, StatusDefinition> loadStatuses(Path directory, SkillValidation validation) throws IOException {
        if (directory == null || Files.notExists(directory)) return Map.of();
        var compiler = new StatusCompiler();
        return DefinitionFiles.load(directory, "状态", (source, yaml) -> {
            var status = compiler.compile(source, yaml);
            validation.check(source, status);
            return status;
        }, StatusDefinition::id);
    }

    static Map<String, Combo> combos(Path directory, Set<String> skills) throws IOException {
        if (Files.notExists(directory)) return Map.of();
        var compiler = new ComboCompiler();
        return DefinitionFiles.load(directory, "连招",
                (source, yaml) -> compiler.compile(source, yaml, skills), Combo::id);
    }
}
