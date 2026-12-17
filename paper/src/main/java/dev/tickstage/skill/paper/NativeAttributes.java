package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources.Source;
import dev.tickstage.skill.core.combat.Attributes;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.UUID;

/** Main thread only. Resolve API handles per plugin lifetime and read live stats on every hit. */
final class NativeAttributes implements Listener, AutoCloseable {
    interface Stats {
        boolean registered(String key) throws Throwable;
        boolean ready(UUID actor) throws Throwable;
        double read(UUID actor, String key) throws Throwable;
    }

    interface Factory {
        Stats bind(ClassLoader loader, Set<String> keys) throws ReflectiveOperationException;
    }

    private final Server server;
    private final String name;
    private final Set<String> keys;
    private final Factory factory;
    private Plugin owner;
    private Stats stats;
    private WeakReference<Plugin> disabling;
    private boolean closed, busy, reentered;

    NativeAttributes(Server server, String name, Set<String> keys, Factory factory) {
        this.server = server;
        this.name = name;
        this.keys = Set.copyOf(keys);
        this.factory = factory;
    }

    private Stats resolve() {
        if (closed) return null;
        Plugin current = server.getPluginManager().getPlugin(name);
        if (current != null && (!current.isEnabled() || disabling != null && disabling.get() == current)) current = null;
        if (current != owner) {
            owner = current;
            stats = null;
            if (current != null) {
                try {
                    var bound = factory.bind(current.getClass().getClassLoader(), keys);
                    if (owner == current && !closed) stats = bound;
                } catch (ReflectiveOperationException | SecurityException | LinkageError incompatible) {
                    // Do not re-link an incompatible API on every cast.
                }
            }
        }
        return stats;
    }

    private boolean ready(Stats api, UUID actor) throws Throwable {
        if (actor == null) return true;
        var player = server.getPlayer(actor);
        return player == null || player.isOnline() && api.ready(actor) && player.isOnline();
    }

    boolean available(String key, UUID caster, UUID target) {
        if (busy) {
            reentered = true;
            return false;
        }
        busy = true;
        reentered = false;
        try {
            var api = resolve();
            return api != null && api.registered(key) && ready(api, caster)
                    && (target == null || target.equals(caster) || ready(api, target))
                    && current(api);
        } catch (Throwable failure) {
            propagateFatal(failure);
            return false;
        } finally {
            busy = false;
        }
    }

    private boolean current(Stats api) {
        return !reentered && !closed && stats == api && owner != null && owner.isEnabled()
                && server.getPluginManager().getPlugin(name) == owner;
    }

    double read(UUID actor, String alias, Source source, Attributes.Base local) {
        if (busy) {
            reentered = true;
            throw new IllegalStateException(name + " 属性回调重入");
        }
        busy = true;
        reentered = false;
        try {
            var api = resolve();
            if (api == null) throw new IllegalStateException("插件或 API 未就绪");
            var player = server.getPlayer(actor);
            double raw;
            if (player == null) {
                if (!api.registered(source.key())) throw new IllegalStateException("未注册或已禁用");
                raw = source.nonPlayer() == null ? local.get(actor, alias) : source.nonPlayer();
            } else {
                if (!player.isOnline()) throw new IllegalStateException("玩家离线");
                raw = api.read(actor, source.key());
                if (!player.isOnline()) throw new IllegalStateException("读取期间玩家离线");
            }
            if (!current(api)) throw new IllegalStateException("读取期间来源失效");
            return raw;
        } catch (Throwable failure) {
            propagateFatal(failure);
            throw new IllegalStateException(name + " 属性读取失败 " + source.key(), failure);
        } finally {
            busy = false;
        }
    }

    private static void propagateFatal(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
    }

    String status(String key) {
        if (available(key, null, null)) return "就绪";
        if (owner == null) return "插件未就绪";
        return stats == null ? "API 不兼容" : "属性不可用或未注册";
    }

    @EventHandler
    public void disabled(PluginDisableEvent event) {
        pluginDisabled(event.getPlugin());
    }

    void pluginDisabled(Plugin plugin) {
        if (plugin != owner && !name.equals(plugin.getName())) return;
        disabling = new WeakReference<>(plugin);
        owner = null;
        stats = null;
    }

    @EventHandler
    public void enabled(PluginEnableEvent event) {
        pluginEnabled(event.getPlugin());
    }

    void pluginEnabled(Plugin plugin) {
        if (disabling != null && disabling.get() == plugin) disabling = null;
    }

    @Override public void close() {
        closed = true;
        owner = null;
        stats = null;
    }
}
