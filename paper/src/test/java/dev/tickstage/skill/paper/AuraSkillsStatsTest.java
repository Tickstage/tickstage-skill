package dev.tickstage.skill.paper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuraSkillsStatsTest {
    private static final String KEY = "custom/strength";
    private static final UUID PLAYER = UUID.randomUUID();
    @TempDir static Path classes;

    @BeforeAll static void compileFixture() throws IOException {
        // Public API descriptors only. Deliberately replace both profile and stat on reload.
        var api = Files.writeString(classes.resolve("AuraSkillsApi.java"), """
                package dev.aurelium.auraskills.api;
                import dev.aurelium.auraskills.api.registry.*;
                import dev.aurelium.auraskills.api.stat.Stat;
                import dev.aurelium.auraskills.api.user.SkillsUser;
                import java.util.UUID;
                public class AuraSkillsApi {
                    private static AuraSkillsApi api;
                    private UUID actor;
                    private GlobalRegistry registry;
                    private SkillsUser user;
                    public static AuraSkillsApi get() { return api; }
                    public GlobalRegistry getGlobalRegistry() { return registry; }
                    public SkillsUser getUser(UUID id) { return id.equals(actor) ? user : null; }
                    public static void reload(UUID actor, boolean loaded, boolean enabled, double level) {
                        api = new AuraSkillsApi();
                        api.actor = actor;
                        var stat = new Stat(enabled);
                        api.registry = new GlobalRegistry(stat);
                        api.user = new SkillsUser(loaded, stat, level);
                    }
                }
                """);
        var names = Files.writeString(classes.resolve("NamespacedId.java"), """
                package dev.aurelium.auraskills.api.registry;
                public record NamespacedId(String id) {
                    public static NamespacedId fromString(String id) { return new NamespacedId(id); }
                }
                """);
        var stats = Files.writeString(classes.resolve("Stat.java"), """
                package dev.aurelium.auraskills.api.stat;
                public record Stat(boolean isEnabled) {}
                """);
        var registry = Files.writeString(classes.resolve("GlobalRegistry.java"), """
                package dev.aurelium.auraskills.api.registry;
                import dev.aurelium.auraskills.api.stat.Stat;
                public record GlobalRegistry(Stat stat) {
                    public Stat getStat(NamespacedId key) { return key.id().equals("custom/strength") ? stat : null; }
                }
                """);
        var users = Files.writeString(classes.resolve("SkillsUser.java"), """
                package dev.aurelium.auraskills.api.user;
                import dev.aurelium.auraskills.api.stat.Stat;
                public record SkillsUser(boolean isLoaded, Stat stat, double level) {
                    public double getStatLevel(Stat key) {
                        if (!isLoaded || stat != key || !key.isEnabled()) throw new AssertionError("Stale read");
                        return level;
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                "-d", classes.toString(), api.toString(), names.toString(), stats.toString(),
                registry.toString(), users.toString()));
    }

    @Test void doesNotRetainDisabledStatsOrStaleProfilesAcrossRegistryReloads() throws Throwable {
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var api = new AuraSkillsStats(loader, Set.of(KEY, "other/strength"));
            var reload = loader.loadClass("dev.aurelium.auraskills.api.AuraSkillsApi").getMethod("reload",
                    UUID.class, boolean.class, boolean.class, double.class);
            reload.invoke(null, PLAYER, true, true, 1.25);
            assertTrue(api.registered(KEY));
            assertFalse(api.registered("other/strength"));
            assertFalse(api.ready(UUID.randomUUID()));
            assertTrue(api.ready(PLAYER));
            assertEquals(1.25, api.read(PLAYER, KEY));
            reload.invoke(null, PLAYER, false, true, 0);
            assertFalse(api.ready(PLAYER));
            assertThrows(IllegalStateException.class, () -> api.read(PLAYER, KEY));
            reload.invoke(null, PLAYER, true, false, 4);
            assertFalse(api.registered(KEY));
            assertThrows(IllegalStateException.class, () -> api.read(PLAYER, KEY));
            reload.invoke(null, PLAYER, true, true, 7);
            assertEquals(7, api.read(PLAYER, KEY));
            try (var other = new URLClassLoader(new URL[0], loader)) {
                assertThrows(ClassNotFoundException.class, () -> new AuraSkillsStats(other, Set.of(KEY)));
            }
        }
    }
}
