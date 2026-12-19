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
    private SkillCatalog load(Path skills, Set<String> items) throws IOException {
        return new SkillCatalog.Loader(skills, Map.of(), items, Set.of(), null, Set.of()).load();
    }

    @Test void reloadRejectsEveryManagedReferenceToApiOnlySkills(@TempDir Path root) throws IOException {
        var folder = Files.createDirectory(root.resolve("skills"));
        var bindings = Files.writeString(root.resolve("bindings.yml"), "[]");
        Files.writeString(folder.resolve("light.yml"), "id: light\nrelease: [{damage: 1}]");
        var loader = new SkillCatalog.Loader(folder, Map.of(), Set.of("STICK"), Set.of(), null, Set.of("bolt"));
        assertThrows(IllegalArgumentException.class, loader::load);
        var file = Files.writeString(folder.resolve("bolt.yml"), "id: bolt\nrelease: [{damage: 1}]");
        var old = loader.load();
        var access = new PlayerSkillLevels(null, null, "", System::nanoTime, loader.apiOnly());
        assertEquals(java.util.List.of("light"), old.visibleSkills(access, java.util.UUID.randomUUID(), ""));
        assertEquals(java.util.List.of("light"), old.visibleSkills(access, null, ""));
        assertTrue(old.visibleSkills(access, null, "bo").isEmpty());

        Files.writeString(bindings, "- {trigger: right_click, material: STICK, skill: bolt}");
        assertThrows(IllegalArgumentException.class, loader::load);
        Files.writeString(bindings, "[]");
        var combo = Files.createDirectory(root.resolve("combos")).resolve("pair.yml");
        Files.writeString(combo, "id: pair\nsteps: [{skill: light, window: 20t}, {skill: bolt, window: 20t}]");
        assertThrows(IllegalArgumentException.class, loader::load);
        Files.delete(combo);
        var passive = Files.writeString(root.resolve("passives.yml"), "- {id: shock, trigger: damaged, skill: bolt}");
        assertThrows(IllegalArgumentException.class, loader::load);
        Files.delete(passive);
        Files.delete(file);
        assertThrows(IllegalArgumentException.class, loader::load);
        assertEquals(Set.of("light", "bolt"), old.skills().keySet());
        assertTrue(old.combos().isEmpty());
        assertTrue(old.passives().isEmpty());
        assertEquals(0, old.bindings().size());
        Files.writeString(file, "id: bolt\nrelease: [{damage: 2}]");
        assertNotSame(old.skills().get("bolt"), loader.load().skills().get("bolt"));
    }

    @Test void apiOnlyZonesCannotBeReplacedOrExpiredEvenAfterReload(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("bindings.yml"), "[]");
        var folder = Files.createDirectory(root.resolve("skills"));
        String zone = "target: self\nrelease: [{zone: {key: arena, at: caster, shape: cylinder, radius: 4, "
                + "height: 3, limit: 4, duration: 4s, interval: 1s, onExpire: [{damage: 2}]}}]";
        var boss = Files.writeString(folder.resolve("boss.yml"), "id: boss:field\n" + zone);
        var loader = new SkillCatalog.Loader(folder, Map.of(), Set.of(), Set.of(), null, Set.of("boss:field"));
        assertEquals(1, loader.load().skills().size());
        var user = Files.writeString(folder.resolve("user.yml"), "id: player:replace\n" + zone);
        assertTrue(assertThrows(IllegalArgumentException.class, loader::load).getMessage().contains("zone key"));
        Files.writeString(boss, "id: boss:field\nrelease: [{damage: 2}]");
        Files.writeString(user, "id: player:end\ntarget: self\nrelease: [{endZone: {key: arena, expire: true}}]");
        assertTrue(assertThrows(IllegalArgumentException.class, loader::load).getMessage().contains("zone key"));
        Files.writeString(user, "id: player:field\n" + zone.replace("arena", "other"));
        assertEquals(2, loader.load().skills().size());
    }

    @Test void oldCommandsAndOwnerDataCannotCrossAccessDomainsAfterReload(@TempDir Path root) throws IOException {
        var folder = Files.createDirectory(root.resolve("skills"));
        Files.writeString(root.resolve("bindings.yml"), "[]");
        var boss = Files.writeString(folder.resolve("boss.yml"), """
                id: boss:summon
                target: self
                release:
                  - set: {key: var.owner.n, value: 1}
                  - spawn: {group: swords, count: 12, lifetime: 5s, initial: hover, verbs: {recall: return}}
                """);
        var user = Files.writeString(folder.resolve("user.yml"), "id: boss:user\nrelease: [{damage: 1}]");
        var loader = new SkillCatalog.Loader(folder, Map.of(), Set.of(), Set.of(), null, Set.of("boss:summon"));
        assertEquals(2, loader.load().skills().size());
        Files.writeString(boss, "id: boss:summon\nrelease: [{damage: 2}]");
        loader.load();
        Files.writeString(user, "id: user\ntarget: self\nrelease: [{command: {group: swords, verb: recall}}]");
        assertTrue(assertThrows(IllegalArgumentException.class, loader::load).getMessage().contains("object group"));
        Files.writeString(user, "id: boss:user\nrelease: [{damage: var.owner.n}]");
        assertTrue(assertThrows(IllegalArgumentException.class, loader::load).getMessage().contains("owner namespace"));
        Files.writeString(user, "id: player:user\nrelease: [{damage: var.owner.n}]");
        assertEquals(2, loader.load().skills().size());
    }

    @Test void freshCatalogIsEmptyAndNeverInstallsExamples(@TempDir Path root) throws IOException {
        var skills = root.resolve("skills");
        assertEquals(SkillCatalog.EMPTY, load(skills, Set.of()));
        try (var files = Files.list(root)) {
            assertTrue(files.findAny().isEmpty());
        }
        Files.createDirectory(skills);
        var skill = Files.writeString(skills.resolve("bolt.yml"), "id: bolt\nrelease: [{damage: 1}]");
        var installed = load(skills, Set.of());
        assertEquals(Set.of("bolt"), installed.skills().keySet());
        assertEquals(0, installed.bindings().size());
        assertTrue(installed.passives().isEmpty());
        Files.delete(skill);
        assertEquals(SkillCatalog.EMPTY, load(skills, Set.of()));
        assertTrue(Files.notExists(root.resolve("resources.yml")));
    }

    @Test void emptyCatalogStillRejectsDanglingBindingsAndMalformedDirectories(@TempDir Path root) throws IOException {
        var skills = root.resolve("skills");
        var bindings = Files.writeString(root.resolve("bindings.yml"),
                "- {trigger: right_click, material: STICK, skill: absent}");
        assertThrows(IllegalArgumentException.class, () -> load(skills, Set.of("STICK")));
        Files.delete(bindings);
        Files.writeString(skills, "not a directory");
        assertThrows(IOException.class, () -> load(skills, Set.of()));
    }

    @Test void sharedActionsAreReplacedTogetherWithTheirCallers(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        var fragments = Files.createDirectory(root.resolve("fragments"));
        Files.writeString(root.resolve("bindings.yml"), "[]");
        Files.writeString(skills.resolve("arc.yml"), "id: arc\nrelease: [{use: hit}]");
        var hit = fragments.resolve("hit.yml");
        Files.writeString(hit, "id: hit\neffects: [{fx: lightning_arc}]");
        var old = load(skills, Set.of());
        Files.writeString(hit, "id: hit\neffects: [{fx: missing}]");
        assertThrows(IllegalArgumentException.class,
                () -> load(skills, Set.of()));
        Files.writeString(hit, "id: hit\neffects: [{fx: lightning_arc}, {damage: 1}]");
        var current = load(skills, Set.of());
        assertEquals(1, old.skills().get("arc").release().size());
        assertEquals(2, current.skills().get("arc").release().size());
    }

    @Test void invalidPassiveCannotReplaceTheCurrentCatalog(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        Files.writeString(skills.resolve("bolt.yml"), "id: bolt\nrelease: [{damage: 1}]");
        Files.writeString(root.resolve("bindings.yml"), "[]");
        var file = root.resolve("passives.yml");
        Files.writeString(file, "- {id: shock, trigger: damaged, skill: bolt}");
        var old = load(skills, Set.of());
        Files.writeString(file, "- {id: shock, trigger: damaged, skill: missing}");
        assertThrows(IllegalArgumentException.class,
                () -> load(skills, Set.of()));
        assertEquals("bolt", old.passives().getFirst().skillId());
        Files.writeString(file, "[]");
        assertTrue(load(skills, Set.of()).passives().isEmpty());
    }

    @Test void failedBindingPreventsPublishingEvenValidSkillEdits(@TempDir Path root) throws IOException {
        var skills = Files.createDirectory(root.resolve("skills"));
        var skill = skills.resolve("bolt.yml");
        Files.writeString(skill, "id: bolt\nrelease: [{damage: 5}]");
        var binding = root.resolve("bindings.yml");
        Files.writeString(binding, "- {trigger: right_click, material: STICK, skill: bolt}");
        var items = Set.of("STICK");
        var old = load(skills, items);
        assertEquals(1, old.bindings().size());
        Files.writeString(skill, "id: renamed\nrelease: [{damage: 10}]");
        assertThrows(IllegalArgumentException.class,
                () -> load(skills, items));
        assertEquals(Set.of("bolt"), old.skills().keySet());
        Files.writeString(binding, "[]");
        var updated = load(skills, items);
        assertEquals(0, updated.bindings().size());
        assertEquals(Set.of("renamed"), updated.skills().keySet());
    }
}
