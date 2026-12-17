package dev.tickstage.skill.paper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    @Test void sharedActionsAreReplacedTogetherWithTheirCallers(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        var fragments = Files.createDirectory(root.resolve("fragments"));
        Files.writeString(root.resolve("bindings.yml"), "[]");
        Files.writeString(skills.resolve("arc.yml"), "id: arc\nrelease: [{use: hit}]");
        var hit = fragments.resolve("hit.yml");
        Files.writeString(hit, "id: hit\neffects: [{fx: lightning_arc}]");
        var old = TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of());
        Files.writeString(hit, "id: hit\neffects: [{fx: missing}]");
        assertThrows(IllegalArgumentException.class,
                () -> TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of()));
        Files.writeString(hit, "id: hit\neffects: [{fx: lightning_arc}, {damage: 1}]");
        var current = TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of());
        assertEquals(1, old.skills().get("arc").release().size());
        assertEquals(2, current.skills().get("arc").release().size());
    }

    @Test void invalidPassiveCannotReplaceTheCurrentCatalog(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        Files.writeString(skills.resolve("bolt.yml"), "id: bolt\nrelease: [{damage: 1}]");
        Files.writeString(root.resolve("bindings.yml"), "[]");
        var file = root.resolve("passives.yml");
        Files.writeString(file, "- {id: shock, trigger: damaged, skill: bolt}");
        var old = TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of());
        Files.writeString(file, "- {id: shock, trigger: damaged, skill: missing}");
        assertThrows(IllegalArgumentException.class,
                () -> TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of()));
        assertEquals("bolt", old.passives().getFirst().skillId());
        Files.writeString(file, "[]");
        assertTrue(TickstageSkillPlugin.Catalog.load(skills, Map.of(), Set.of()).passives().isEmpty());
    }

    @Test void failedBindingPreventsPublishingEvenValidSkillEdits(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        var skill = skills.resolve("bolt.yml");
        Files.writeString(skill, "id: bolt\nrelease: [{damage: 5}]");
        var binding = root.resolve("bindings.yml");
        Files.writeString(binding, "- {trigger: right_click, material: STICK, skill: bolt}");
        var items = Set.of("STICK");
        var old = TickstageSkillPlugin.Catalog.load(skills, Map.of(), items);
        assertEquals(1, old.bindings().size());
        Files.writeString(skill, "id: renamed\nrelease: [{damage: 10}]");
        assertThrows(IllegalArgumentException.class,
                () -> TickstageSkillPlugin.Catalog.load(skills, Map.of(), items));
        assertEquals(Set.of("bolt"), old.skills().keySet());
        Files.writeString(binding, "[]");
        var updated = TickstageSkillPlugin.Catalog.load(skills, Map.of(), items);
        assertEquals(0, updated.bindings().size());
        assertEquals(Set.of("renamed"), updated.skills().keySet());
    }
}
