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
