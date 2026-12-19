package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class NativeAttributesTest {
    private static final String KEY = "auraskills/strength";
    private static final Map<String, AttributeSources.Source> SOURCES = AttributeSources.compile("config", """
            attribute-sources:
              attack: {auraskills: auraskills/strength, non-player: 3, scale: 2, offset: 1}
              bonus: {auraskills: auraskills/strength}
            """);
    private final UUID actor = UUID.randomUUID(), other = UUID.randomUUID();
    private boolean online = true, ready = true, registered = true;
    private double value = 5;
    private int links, reads, profiles;
    private Runnable onRead = () -> {};
    private Plugin plugin = plugin();
    private final Player player = proxy(Player.class, (p, m, args) -> switch (m.getName()) {
        case "isOnline" -> online;
        default -> throw new AssertionError(m);
    });
    private final PluginManager manager = proxy(PluginManager.class, (p, m, args) -> {
        assertEquals("getPlugin", m.getName());
        assertEquals("AuraSkills", args[0]);
        return plugin;
    });
    private final Server server = proxy(Server.class, (p, m, args) -> switch (m.getName()) {
        case "getPluginManager" -> manager;
        case "getPlayer" -> actor.equals(args[0]) ? player : null;
        default -> throw new AssertionError(m);
    });

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Plugin plugin() {
        return proxy(Plugin.class, (p, m, args) -> switch (m.getName()) {
            case "isEnabled" -> true;
            case "getName" -> "AuraSkills";
            default -> throw new AssertionError(m);
        });
    }

    private final NativeAttributes adapter = new NativeAttributes(server, "AuraSkills", Set.of(KEY), (loader, keys) -> {
        links++;
        return new NativeAttributes.Stats() {
            public boolean registered(String key) { return registered && keys.contains(key); }
            public boolean ready(UUID id) { profiles++; return ready; }
            public double read(UUID id, String key) {
                reads++;
                onRead.run();
                return value;
            }
        };
    });

    private double read() {
        return adapter.read(actor, "attack", SOURCES.get("attack"), (id, alias) -> fail());
    }

    @Test void checksBothKnownActorsWithoutReadingValuesAndNeverCachesEquipment() {
        assertEquals("就绪", adapter.status(KEY));
        assertEquals(0, profiles);
        assertTrue(adapter.available(KEY, actor, actor));
        assertEquals(1, profiles);
        ready = false;
        assertFalse(adapter.available(KEY, actor, null));
        assertFalse(adapter.available(KEY, other, actor));
        assertTrue(adapter.available(KEY, other, null));
        ready = true;
        registered = false;
        assertFalse(adapter.available(KEY, actor, null));
        registered = true;
        assertEquals(0, reads);
        assertEquals(5, read());
        value = 9;
        assertEquals(9, read());
        assertEquals(3, adapter.read(other, "attack", SOURCES.get("attack"), (id, alias) -> fail()));
        assertEquals(7, adapter.read(other, "bonus", SOURCES.get("bonus"), (id, alias) -> 7));
        assertEquals(2, reads);
        assertEquals(1, links);
    }

    @Test void disableDuringReadInvalidatesHandlesAndPreventsPrematureRebinding() {
        onRead = () -> adapter.pluginDisabled(plugin);
        assertThrows(IllegalStateException.class, this::read);
        assertFalse(adapter.available(KEY, actor, null));
        onRead = () -> {};
        adapter.pluginEnabled(plugin);
        assertEquals(5, read());
        assertEquals(2, links);
        adapter.close();
        assertFalse(adapter.available(KEY, actor, null));
        assertThrows(IllegalStateException.class, this::read);
    }

    @Test void rejectsReentryEvenIfCallbackCatchesItAndRejectsOwnerOrPlayerLoss() {
        onRead = () -> assertThrows(IllegalStateException.class, this::read);
        assertThrows(IllegalStateException.class, this::read);
        onRead = () -> plugin = plugin();
        assertThrows(IllegalStateException.class, this::read);
        onRead = () -> online = false;
        assertThrows(IllegalStateException.class, this::read);
        assertFalse(adapter.available(KEY, actor, null));
        online = true;
        onRead = () -> { throw new NoSuchMethodError(); };
        assertThrows(IllegalStateException.class, this::read);
        onRead = () -> {};
        assertEquals(5, read());
    }

    @Test void missingOrIncompatibleApiOnlyBlocksSkillsThatNeedIt() {
        var bridge = new CombatBridge(new SimpleServicesManager(), Logger.getAnonymousLogger(),
                new AttributeSources.Combat(AttributeSources.Mode.VANILLA, null, SOURCES, false), server);
        var hit = new Skill("hit", "Hit", 5, 0, true, 0,
                List.of(new Action.Damage(Formula.compile("caster.attack"), "magic")));
        var free = new Skill("free", "Free", 5, 0, true, 0, List.of(new Action.Fx("free")));
        assertFalse(bridge.available(hit, actor, null));
        assertTrue(bridge.describe(List.of(hit, free)).stream().anyMatch(line -> line.contains("API 不兼容")));
        plugin = null;
        assertFalse(bridge.available(hit, actor, other));
        assertTrue(bridge.available(free, actor, other));
        assertThrows(IllegalStateException.class, () -> bridge.attribute(actor, "attack", (id, key) -> 0));
        assertTrue(bridge.describe(List.of(hit, free)).stream().anyMatch(line -> line.contains("依赖 attack 的技能 [hit]")));
        bridge.close();
    }
}
