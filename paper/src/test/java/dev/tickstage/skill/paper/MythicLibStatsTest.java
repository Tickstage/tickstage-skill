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
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class MythicLibStatsTest {
    private static final String KEY = "ATTACK_DAMAGE";
    private static final UUID ACTOR = UUID.randomUUID();
    @TempDir static Path classes;

    // Match the public descriptors from MythicLib 1.7.1 without a runtime dependency on a plugin jar.
    @BeforeAll static void compileFixture() throws IOException {
        var plugin = Files.writeString(classes.resolve("MythicLib.java"), """
                package io.lumine.mythic.lib;
                import io.lumine.mythic.lib.manager.StatManager;
                public class MythicLib {
                    private static MythicLib instance = new MythicLib();
                    private final StatManager stats = new StatManager();
                    public static MythicLib inst() { return instance; }
                    public StatManager getStats() { return stats; }
                    public static void install(String key) {
                        instance = new MythicLib();
                        instance.stats.getRegisteredStats().add(key);
                    }
                }
                """);
        var manager = Files.writeString(classes.resolve("StatManager.java"), """
                package io.lumine.mythic.lib.manager;
                import java.util.*;
                public class StatManager {
                    private final Set<String> keys = new HashSet<>();
                    public Set<String> getRegisteredStats() { return keys; }
                }
                """);
        var data = Files.writeString(classes.resolve("MMOPlayerData.java"), """
                package io.lumine.mythic.lib.api.player;
                import io.lumine.mythic.lib.api.stat.StatMap;
                import java.util.UUID;
                public class MMOPlayerData {
                    private static MMOPlayerData data;
                    private UUID id;
                    private boolean online, playing;
                    private StatMap map;
                    public static void login(UUID actor, boolean online, boolean playing, double value) {
                        data = new MMOPlayerData();
                        data.id = actor;
                        data.online = online;
                        data.playing = playing;
                        data.map = new StatMap(value);
                    }
                    public static MMOPlayerData getOrNull(UUID actor) {
                        return data != null && data.id.equals(actor) ? data : null;
                    }
                    public boolean isOnline() { return online; }
                    public boolean isPlaying() { return playing; }
                    public StatMap getStatMap() {
                        if (!playing || !online) throw new AssertionError("Read fallback profile");
                        return map;
                    }
                }
                """);
        var map = Files.writeString(classes.resolve("StatMap.java"), """
                package io.lumine.mythic.lib.api.stat;
                public class StatMap {
                    private double value;
                    public StatMap(double value) { this.value = value; }
                    public double getStat(String key) {
                        if (!"ATTACK_DAMAGE".equals(key)) throw new AssertionError("Created unknown stat");
                        return value++;
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-d", classes.toString(), plugin.toString(), manager.toString(), data.toString(), map.toString()));
    }

    private static URLClassLoader loader() throws IOException {
        return new URLClassLoader(new URL[]{classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }

    private static void register(ClassLoader loader, String key) throws ReflectiveOperationException {
        loader.loadClass("io.lumine.mythic.lib.MythicLib").getMethod("install", String.class).invoke(null, key);
    }

    private static void login(ClassLoader loader, boolean online, boolean playing, double value) throws ReflectiveOperationException {
        loader.loadClass("io.lumine.mythic.lib.api.player.MMOPlayerData")
                .getMethod("login", UUID.class, boolean.class, boolean.class, double.class)
                .invoke(null, ACTOR, online, playing, value);
    }

    @Test void registrationIsLiveAndNeverProbesAnUnknownStat() throws Throwable {
        try (var loader = loader()) {
            var stats = new MythicLibStats(loader, Set.of(KEY, "TYPO"));
            login(loader, true, true, 4);
            assertFalse(stats.registered(KEY));
            register(loader, KEY);
            assertTrue(stats.registered(KEY));
            assertFalse(stats.registered("TYPO"));
            assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, "TYPO"));
            assertEquals(4, stats.read(ACTOR, KEY));
            register(loader, "OTHER");
            assertFalse(stats.registered(KEY));
            assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, KEY));
        }
    }

    @Test void requiresAnOnlineReadyProfileAndReadsCurrentValuesAcrossRelogins() throws Throwable {
        try (var loader = loader()) {
            register(loader, KEY);
            var stats = new MythicLibStats(loader, Set.of(KEY));
            assertFalse(stats.ready(ACTOR));
            assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, KEY));
            login(loader, true, false, 0);
            assertFalse(stats.ready(ACTOR));
            assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, KEY));
            login(loader, true, true, 1.5);
            assertTrue(stats.ready(ACTOR));
            assertFalse(stats.ready(UUID.randomUUID()));
            assertEquals(1.5, stats.read(ACTOR, KEY));
            assertEquals(2.5, stats.read(ACTOR, KEY));
            login(loader, false, true, 0);
            assertFalse(stats.ready(ACTOR));
            assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, KEY));
            login(loader, true, true, -7);
            assertEquals(-7, stats.read(ACTOR, KEY));
        }
    }

    @Test void rejectsDelegatedClassesAndOffThreadQueries() throws Throwable {
        try (var loader = loader(); var foreign = new URLClassLoader(new URL[0], loader)) {
            assertThrows(ClassNotFoundException.class, () -> new MythicLibStats(foreign, Set.of(KEY)));
            var stats = new MythicLibStats(loader, Set.of(KEY));
            register(loader, KEY);
            login(loader, true, true, 8);
            CompletableFuture.runAsync(() -> {
                assertThrows(IllegalStateException.class, () -> stats.registered(KEY));
                assertThrows(IllegalStateException.class, () -> stats.ready(ACTOR));
                assertThrows(IllegalStateException.class, () -> stats.read(ACTOR, KEY));
            }).join();
            assertEquals(8, stats.read(ACTOR, KEY));
        }
    }
}
