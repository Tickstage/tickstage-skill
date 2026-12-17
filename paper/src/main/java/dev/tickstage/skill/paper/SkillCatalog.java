package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.ComboTiming;
import dev.tickstage.skill.compiler.ClassAccess;
import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import studio.fx.player.bukkit.PlaybackLibrary;
import studio.fx.player.format.Playback;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All definitions published together after every reference has been resolved. */
record SkillCatalog(Map<String, Skill> skills, InputBindings bindings, Map<String, Playback> effects,
                    Map<String, Combo> combos, List<Passive> passives, ClassAccess access) {
    SkillCatalog(Map<String, Skill> skills, InputBindings bindings, Map<String, Playback> effects,
                 Map<String, Combo> combos, List<Passive> passives) {
        this(skills, bindings, effects, combos, passives, ClassAccess.link(skills, combos));
        bindings.validate(access);
    }

    static final SkillCatalog EMPTY = new SkillCatalog(Map.of(), InputBindings.EMPTY, Map.of(), Map.of(), List.of());

    void warnAboutCombos(java.util.function.Consumer<String> warn) {
        for (var combo : combos.values()) ComboTiming.warnings(combo, skills).forEach(warn);
    }

    /** Install the sample pack only on a fresh server. Never repopulate an existing skills directory. */
    static List<String> missingDefaults(Path root) {
        var files = new ArrayList<>(List.of("resources.yml", "bindings.yml", "passives.yml"));
        if (Files.notExists(root.resolve("skills"))) {
            files.addAll(List.of("statuses/ember.yml", "statuses/mirror_guard.yml", "fragments/ember_hit.yml",
                    "combos/thunder_style.yml", "skills/chain_lightning.yml", "skills/ember_mark.yml",
                    "skills/ember_bolt.yml", "skills/ember_wave.yml", "skills/storm_lance.yml",
                    "skills/sweeping_arc.yml", "skills/thunder_echo.yml", "skills/storm_field.yml",
                    "skills/charged_lance.yml", "skills/flash_cut.yml", "skills/mirror_guard.yml",
                    "statuses/frost_bind.yml", "combos/frost_style.yml", "skills/frost_seal.yml", "skills/frost_break.yml",
                    "skills/healing_circle.yml", "skills/healing_touch.yml", "skills/spread_shot.yml", "skills/wind_slash.yml",
                    "skills/gale_step.yml", "combos/gale_style.yml", "skills/frost_circle.yml"));
        }
        return files.stream().filter(file -> Files.notExists(root.resolve(file))).toList();
    }

    /** Capture the platform registries on the main thread. The loader never consults a live server. */
    record Loader(Path folder, Map<String, ResourceDefinition> resources, Set<String> items,
                  Set<String> mapped, PlaybackLibrary library) {
        Loader {
            resources = Map.copyOf(resources);
            items = Set.copyOf(items);
            mapped = Set.copyOf(mapped);
        }

        SkillCatalog load() throws IOException {
            Map<String, Playback> effects = library == null ? Map.of() : library.load(folder.resolveSibling("effects"));
            var skills = SkillFiles.load(folder, folder.resolveSibling("statuses"), resources, mapped, effects);
            var combos = SkillFiles.combos(folder.resolveSibling("combos"), skills.keySet());
            var bindings = InputBindings.load(folder.resolveSibling("bindings.yml"), skills.keySet(), items, combos.keySet());
            Path file = folder.resolveSibling("passives.yml");
            List<Passive> rules = Files.notExists(file) ? List.of()
                    : new PassiveCompiler().compile(file.toString(), DefinitionFiles.read(file), skills);
            return new SkillCatalog(skills, bindings, effects, combos, rules);
        }
    }
}
