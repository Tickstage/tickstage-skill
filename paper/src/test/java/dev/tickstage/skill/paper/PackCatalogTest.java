package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PackCatalogTest {
    @TempDir Path root;

    private Path pack(String id, String fields) throws IOException {
        var path = Files.createDirectories(root.resolve("packs").resolve(id));
        Files.writeString(path.resolve("pack.yml"), "id: " + id + "\n" + fields);
        return path;
    }

    private Path skill(Path folder, String id, String body) throws IOException {
        var dir = Files.createDirectories(folder.resolve("skills"));
        return Files.writeString(dir.resolve(id.replace(':', '_') + ".yml"), "id: " + id + "\n" + body);
    }

    private SkillCatalog.Loader loader(String... apiOnly) {
        return new SkillCatalog.Loader(root.resolve("skills"), Map.of("mana", new ResourceDefinition(20, 20, 0)),
                Set.of("STICK"), Set.of(), null, Set.of(apiOnly));
    }

    @Test void multipleNamespacesWithLooseResourcesAndStyles() throws IOException {
        var loose = PackCatalog.load(loader());
        assertTrue(loose.packs().isEmpty());
        skill(root, "legacy", "release: [{damage: 1}]");
        var dir = pack("elements", "namespaces: [earth, wind]");
        skill(dir, "earth:hit", "cost: {mana: 1}\nrelease: [{damage: 1}]");
        skill(dir, "wind:hit", "release: [{damage: 1}]");
        Files.writeString(dir.resolve("displays.yml"), "groups:\n  - group: earth:stones\n    item: AMETHYST_SHARD\n"
                + "    phases:\n      seek: {trail: minecraft:flame}");
        var snapshot = PackCatalog.load(loader());
        assertEquals(Set.of("legacy"), snapshot.skillIds(null));
        assertEquals(Set.of("earth:hit", "wind:hit"), snapshot.skillIds("elements"));
        assertEquals("minecraft:flame", snapshot.styles().get("earth:stones").phases().get("seek").trail());
        assertEquals(3, snapshot.catalog().skills().size());
        assertThrows(UnsupportedOperationException.class, snapshot.packs()::clear);
        assertThrows(UnsupportedOperationException.class, snapshot.catalog().skills()::clear);
        assertTrue(snapshot.unload("elements").styles().isEmpty());
        skill(root, "earth:other", "release: [{damage: 1}]");
        assertThrows(IllegalArgumentException.class, () -> PackCatalog.load(loader()));
    }

    @Test void targetedReloadReadsOnlyTheSelectedPackAndRevalidatesConsumers() throws IOException {
        var base = pack("base", "");
        var resources = Files.writeString(base.resolve("resources.yml"), "base:heat: {max: 10}");
        var user = pack("user", "depends: [base]");
        var path = skill(user, "user:hit", "cost: {base:heat: 7}\nrelease: [{damage: 1}]");
        var other = pack("other", "");
        var old = PackCatalog.load(loader());
        var original = old.catalog().skills().get("user:hit");
        Files.writeString(path, "bad: yaml");
        Files.writeString(other.resolve("pack.yml"), "not a manifest");
        Files.writeString(resources, "base:heat: {max: 6}");
        assertThrows(IllegalArgumentException.class, () -> old.reload("base"));
        assertEquals(10, old.resources().get("base:heat").max());
        Files.writeString(resources, "base:heat: {max: 30}");
        var current = old.reload("base");
        assertEquals(30, current.resources().get("base:heat").max());
        assertSame(original, current.catalog().skills().get("user:hit"));
        assertEquals(Set.of("user:hit"), current.affectedSkillIds("base"));
        assertThrows(IllegalArgumentException.class, () -> current.reload("user"));
        assertThrows(IllegalArgumentException.class, () -> current.unload("base"));
        var unloaded = current.unload("user").unload("base");
        assertEquals(Set.of("mana"), unloaded.resources().keySet());
        assertTrue(unloaded.catalog().skills().isEmpty());
        skill(user, "user:hit", "release: [{damage: 2}]");
        var restored = unloaded.reload("base").reload("user");
        assertNotSame(original, restored.catalog().skills().get("user:hit"));
        assertThrows(IllegalArgumentException.class, () -> restored.reload("../base"));
    }

    @Test void onlyDirectResourceDependenciesAreVisible() throws IOException {
        Files.writeString(pack("base", "").resolve("resources.yml"), "base:heat: {max: 10}");
        pack("middle", "depends: [base]");
        var user = pack("user", "depends: [middle]");
        skill(user, "user:hit", "release: [{damage: 'caster.resource(base:heat)'}]");
        assertThrows(IllegalArgumentException.class, () -> PackCatalog.load(loader()));
        pack("user", "depends: [base, middle]");
        var snapshot = PackCatalog.load(loader());
        assertTrue(snapshot.catalog().skills().containsKey("user:hit"));
        Files.delete(root.resolve("packs/base/resources.yml"));
        assertThrows(IllegalArgumentException.class, () -> snapshot.reload("base"));
    }

    @Test void mergeRejectsBindingConflictWithoutClaimingFailedApiDomain() throws IOException {
        var admin = pack("admin", "");
        var body = "target: self\nrelease: [{command: {group: admin:orbs, verb: stop}}]";
        skill(admin, "admin:only", body);
        skill(admin, "admin:free", "release: [{damage: 2}]");
        var other = pack("other", "");
        skill(other, "other:free", "release: [{damage: 1}]");
        var binding = "- {trigger: right_click, material: STICK, skill: ";
        Files.writeString(admin.resolve("bindings.yml"), binding + "admin:free}");
        var clash = Files.writeString(other.resolve("bindings.yml"), binding + "other:free}");
        var loader = loader("admin:only");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> PackCatalog.load(loader))
                .getMessage().contains("binding"));
        Files.delete(clash);
        skill(admin, "admin:only", "release: [{damage: 2}]");
        skill(admin, "admin:free", body);
        var accepted = PackCatalog.load(loader);
        assertThrows(IllegalArgumentException.class, () -> accepted.unload("admin"));
        skill(admin, "admin:free", "release: [{damage: 2}]");
        skill(admin, "admin:only", body);
        assertThrows(IllegalArgumentException.class, () -> accepted.reload("admin"));
    }

    @Test void targetedReloadCannotEscapeThroughSymlinks() throws IOException {
        var dir = pack("a", "");
        var snapshot = PackCatalog.load(loader());
        var outside = Files.createDirectory(root.resolve("outside"));
        Files.createSymbolicLink(dir.resolve("skills"), outside);
        assertThrows(IllegalArgumentException.class, () -> snapshot.reload("a"));
        assertThrows(IllegalArgumentException.class, () -> PackCatalog.load(loader()));
        Files.delete(dir.resolve("skills"));
        Files.createSymbolicLink(dir.resolve("displays.yml"), outside.resolve("not-present"));
        assertThrows(IllegalArgumentException.class, () -> snapshot.reload("a"));
    }

    @Test void invalidColdStartIsEmptyUntilFullReloadRestoresPermissionsAndResources() throws IOException {
        var path = pack("phase", "api-only: true");
        var bad = skill(path, "phase:storm", "release: [{typo: 1}]");
        skill(root, "secret", "release: [{damage: 1}]");
        var messages = new java.util.ArrayList<String>();
        var empty = PackCatalog.startup(loader("secret"), messages::add);
        assertFalse(empty.ready());
        assertTrue(empty.catalog().skills().isEmpty());
        assertTrue(empty.catalog().passives().isEmpty());
        assertTrue(empty.catalog().bindings().values().isEmpty());
        assertTrue(empty.resources().isEmpty());
        assertEquals(Set.of("secret"), empty.apiOnly());
        assertTrue(messages.getFirst().contains("/tskill reload"));
        assertThrows(IllegalStateException.class, () -> empty.reload("phase"));
        Files.writeString(bad, "id: phase:storm\nrelease: [{damage: 2}]");
        Files.writeString(root.resolve("resources.yml"), "mana: {max: 10, initial: 5, regenPerSecond: 1}");
        var live = PackCatalog.loadRoot(empty.loader());
        assertTrue(live.ready());
        assertEquals(Set.of("secret", "phase:storm"), live.apiOnly());
        assertEquals(2, live.catalog().skills().size());
        assertEquals(Set.of("mana"), live.resources().keySet());
        Files.writeString(root.resolve("resources.yml"), "mana: {max: -1}");
        assertFalse(PackCatalog.startup(loader("secret"), messages::add).ready());
        assertThrows(IllegalArgumentException.class, () -> PackCatalog.loadRoot(live.loader()));
    }

    @Test void revisionsAndApiOnlyFollowOnlySuccessfulPublications() throws IOException {
        var a = pack("a", "api-only: true");
        var b = pack("b", "");
        var file = skill(a, "a:one", "release: [{damage: 1}]");
        skill(b, "b:two", "release: [{damage: 2}]");
        var before = PackCatalog.load(loader());
        assertEquals(Set.of("a:one"), before.apiOnly());
        var live = new java.util.concurrent.atomic.AtomicReference<>(before);
        var world = (dev.tickstage.skill.core.CombatWorld) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{dev.tickstage.skill.core.CombatWorld.class},
                (proxy, method, args) -> method.isDefault()
                        ? java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args) : fail(method.toString()));
        try (var engine = new dev.tickstage.skill.core.SkillEngine(world)) {
            var api = new PaperSkillService(engine, () -> live.get().catalog().skills(), () -> true);
            long old = api.revision("a:one"), sibling = api.revision("b:two");
            assertTrue(old > 0 && sibling > 0);
            Files.writeString(file, "bad: true");
            assertThrows(IllegalArgumentException.class, () -> before.reload("a"));
            assertEquals(old, api.revision("a:one"));
            skill(a, "a:one", "release: [{damage: 1}]");
            live.set(before.reload("a"));
            api.published(before.affectedSkillIds("a"));
            assertTrue(api.revision("a:one") > old);
            assertEquals(sibling, api.revision("b:two"));
            var stage = skill(b, "b:two", "target: self\nrelease: [{heal: 1}]");
            var keep = api.revision("a:one");
            var ordinary = live.get();
            live.set(ordinary.reload("b"));
            api.published(ordinary.affectedSkillIds("b"));
            assertTrue(api.revision("b:two") > sibling);
            assertEquals("self", api.targetType("b:two"));
            assertEquals(keep, api.revision("a:one"));
            sibling = api.revision("b:two");
            Files.delete(stage);
            live.set(live.get().unload("a"));
            api.published(before.affectedSkillIds("a"));
            assertEquals(0, api.revision("a:one"));
            assertTrue(live.get().apiOnly().isEmpty());
            assertEquals(sibling, api.revision("b:two"));
        }
    }
}
