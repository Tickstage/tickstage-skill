package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlaceholderAttributesTest {
    @TempDir static Path classes;

    // A separate plugin loader with just the verified OfflinePlayer signature, no PAPI test dependency.
    @BeforeAll static void compileFixture() throws IOException {
        var source = Files.writeString(classes.resolve("PlaceholderAPI.java"), """
                package me.clip.placeholderapi;
                import org.bukkit.OfflinePlayer;
                public final class PlaceholderAPI {
                    public static String setPlaceholders(OfflinePlayer actor, String token) {
                        if (!token.equals("%stats_attack%")) return token;
                        return actor.getName();
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-classpath", System.getProperty("java.class.path"), "-d", classes.toString(), source.toString()));
    }

    private final List<URLClassLoader> loaders = new ArrayList<>();
    private final UUID actor = UUID.randomUUID();
    private boolean enabled = true;
    private boolean online = true;
    private int reads;
    private String value = "12.5";
    private Runnable onRead = () -> {};
    private Plugin current;
    private final Player player = proxy(Player.class, (p, method, args) -> switch (method.getName()) {
        case "isOnline" -> online;
        case "getName" -> {
            reads++;
            onRead.run();
            yield value;
        }
        default -> throw new AssertionError(method);
    });
    private final PluginManager manager = proxy(PluginManager.class, (p, method, args) -> {
        assertEquals("getPlugin", method.getName());
        assertEquals("PlaceholderAPI", args[0]);
        return current;
    });
    private final Server server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
        case "getPluginManager" -> manager;
        case "getPlayer" -> actor.equals(args[0]) ? player : null;
        default -> throw new AssertionError(method);
    });
    private static final AttributeSources.Source ATTACK = AttributeSources.compile("config",
            "attribute-sources: {attack: {placeholder: '%stats_attack%'}}").get("attack");
    private final PlaceholderAttributes adapter = new PlaceholderAttributes(server);

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private Plugin install(boolean compatible) throws IOException {
        var urls = compatible ? new URL[]{classes.toUri().toURL()} : new URL[0];
        var loader = new URLClassLoader(urls, getClass().getClassLoader());
        loaders.add(loader);
        current = (Plugin) Proxy.newProxyInstance(loader, new Class<?>[]{Plugin.class}, (p, method, args) -> {
            assertEquals("isEnabled", method.getName());
            return enabled;
        });
        return current;
    }

    private double read() {
        return adapter.read(actor, "attack", ATTACK, (id, key) -> fail("Mapped player must not fall back"));
    }

    @AfterEach void close() throws IOException {
        adapter.close();
        for (var loader : loaders) loader.close();
    }

    @Test void legacyAndExplicitTokensShareOneAdapterAndLegacyReadiness() throws IOException {
        var settings = AttributeSources.combat("config", """
                damage-mode: placeholder
                attribute-mapping: {attack: '%stats_attack%'}
                attribute-sources: {power: {placeholder: '%stats_attack%', scale: 2}}
                """);
        var bridge = new CombatBridge(new org.bukkit.plugin.SimpleServicesManager(),
                java.util.logging.Logger.getAnonymousLogger(), settings, server);
        assertEquals(1, bridge.routes().listeners().size());
        assertFalse(bridge.available());
        assertEquals(7, bridge.attribute(actor, "health", (id, key) -> 7));
        install(true);
        assertTrue(bridge.available());
        assertEquals(12.5, bridge.attribute(actor, "attack", (id, key) -> fail()));
        assertEquals(25, bridge.attribute(actor, "power", (id, key) -> fail()));
        enabled = false;
        assertFalse(bridge.available());
        bridge.close();
    }

    @Test void missingPluginAndIncompatibleClassloaderOnlyAffectMappedPlayers() throws IOException {
        assertFalse(adapter.available());
        assertThrows(IllegalStateException.class, this::read);
        assertEquals(8, adapter.read(UUID.randomUUID(), "attack", ATTACK, (id, key) -> 8));
        install(false);
        assertFalse(adapter.available());
        assertThrows(IllegalStateException.class, this::read);
        install(true);
        assertTrue(adapter.available());
        online = false;
        assertThrows(IllegalStateException.class, this::read);
        assertEquals(0, reads);
    }

    @Test void mixedPlaceholderHasItsOwnNonPlayerDefaultAndStillRejectsBadPlayerValues() throws IOException {
        var settings = AttributeSources.combat("config", """
                attribute-sources:
                  wisdom: {placeholder: "%stats_attack%", non-player: 10, scale: 2, offset: 1}
                """);
        var bridge = new CombatBridge(new org.bukkit.plugin.SimpleServicesManager(), java.util.logging.Logger.getAnonymousLogger(),
                settings, server);
        var skill = new dev.tickstage.skill.compiler.SkillCompiler().compile("spell", """
                id: spell
                release: [{damage: "caster.wisdom"}]
                """);
        assertTrue(bridge.available());
        assertFalse(bridge.available(skill));
        install(true);
        assertTrue(bridge.available(skill));
        assertEquals(26, bridge.attribute(actor, "wisdom", (id, key) -> fail()));
        assertEquals(21, bridge.attribute(UUID.randomUUID(), "wisdom", (id, key) -> fail()));
        value = "%stats_attack%";
        assertThrows(ArithmeticException.class, () -> bridge.attribute(actor, "wisdom", (id, key) -> fail()));
        assertEquals(2, reads);
        bridge.close();
        assertFalse(bridge.available(skill));
    }

    @Test void readsLiveValuesAndRejectsNonDecimalOutputsAndExceptions() throws IOException {
        install(true);
        assertEquals(12.5, read());
        value = "-1.25";
        assertEquals(-1.25, read());
        value = "0";
        assertEquals(0, read());
        assertEquals(3, reads);
        for (var invalid : List.of("", "%stats_attack%", "§a10", "&b10", "15%", " 10", "10 ", "1,000", "NaN",
                "Infinity", "1e3", "0x2", "5.5d", "9".repeat(310), "1".repeat(513))) {
            value = invalid;
            assertThrows(ArithmeticException.class, this::read, invalid);
        }
        value = null;
        assertThrows(ArithmeticException.class, this::read);
        var cause = new IllegalStateException("Expansion failed");
        onRead = () -> { throw cause; };
        assertSame(cause, assertThrows(IllegalStateException.class, this::read).getCause());
    }

    @Test void pluginReplacementAndDisableInvalidateTheOldHandle() throws IOException {
        var first = install(true);
        assertEquals(12.5, read());
        install(false);
        assertFalse(adapter.available());
        var replacement = install(true);
        adapter.pluginDisabled(first);
        assertEquals(12.5, read());
        enabled = false;
        assertFalse(adapter.available());
        enabled = true;
        assertEquals(12.5, read());
        onRead = () -> adapter.pluginDisabled(replacement);
        assertThrows(IllegalStateException.class, this::read);
        assertFalse(adapter.available());
        current = null;
        assertFalse(adapter.available());
        adapter.close();
        install(true);
        assertFalse(adapter.available());
        assertThrows(IllegalStateException.class, this::read);
    }
}
