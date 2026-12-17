package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.combat.Attributes;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Main-thread adapter. Only the external entry point is cached, never a player's value. */
final class PlaceholderAttributes implements Listener {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern TOKEN = Pattern.compile("%[A-Za-z0-9][A-Za-z0-9.-]*_[\\p{L}\\p{N}_.:-]+%");
    private static final Pattern NUMBER = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]+)?");
    private static final MethodType SIGNATURE = MethodType.methodType(String.class, OfflinePlayer.class, String.class);

    private final Server server;
    private final Map<String, String> mapping;
    private Plugin owner;
    private MethodHandle expand;
    private WeakReference<Plugin> disabling;
    private boolean closed;

    PlaceholderAttributes(Server server, Map<String, String> mapping) {
        this.server = Objects.requireNonNull(server);
        this.mapping = Map.copyOf(mapping);
        this.mapping.forEach((key, token) -> {
            if (!KEY.matcher(key).matches() || token.length() > 128 || !TOKEN.matcher(token).matches())
                throw new IllegalArgumentException("无效的 PlaceholderAPI 属性映射 " + key);
        });
    }

    boolean available() {
        if (closed) return false;
        var plugin = server.getPluginManager().getPlugin("PlaceholderAPI");
        if (plugin != null && (!plugin.isEnabled() || disabling != null && disabling.get() == plugin)) plugin = null;
        if (plugin != owner) {
            owner = plugin;
            expand = plugin == null ? null : resolve(plugin);
        }
        return expand != null;
    }

    private static MethodHandle resolve(Plugin plugin) {
        try {
            var loader = plugin.getClass().getClassLoader();
            var api = Class.forName("me.clip.placeholderapi.PlaceholderAPI", false, loader);
            if (api.getClassLoader() != loader) return null;
            return MethodHandles.publicLookup().findStatic(api, "setPlaceholders", SIGNATURE);
        } catch (ReflectiveOperationException | LinkageError | SecurityException failure) {
            // Cache incompatible installations as unavailable until this plugin instance changes.
            return null;
        }
    }

    double attribute(UUID actor, String key, Attributes.Base local) {
        return attribute(actor, key, local, null);
    }

    double attribute(UUID actor, String key, Attributes.Base local, Double nonPlayer) {
        if (closed) throw new IllegalStateException("PlaceholderAPI 属性适配器已关闭");
        String token = mapping.get(key);
        if (token == null) return local.get(actor, key);
        var player = server.getPlayer(actor);
        if (player == null) return nonPlayer == null ? local.get(actor, key) : nonPlayer;
        if (!player.isOnline() || !available()) throw new IllegalStateException("PlaceholderAPI 属性不可用 " + key);
        var handle = expand;
        String text;
        try {
            text = (String) handle.invokeExact((OfflinePlayer) player, token);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            throw new IllegalStateException("PlaceholderAPI 属性读取失败 " + key, failure);
        }
        if (handle != expand || !owner.isEnabled() || !player.isOnline())
            throw new IllegalStateException("PlaceholderAPI 属性已失效 " + key);
        if (text == null || text.length() > 512 || !NUMBER.matcher(text).matches())
            throw new ArithmeticException("PlaceholderAPI 属性非纯十进制数 " + key);
        double value = Double.parseDouble(text);
        if (!Double.isFinite(value)) throw new ArithmeticException("PlaceholderAPI 属性超出范围 " + key);
        return value;
    }

    @EventHandler
    public void disabled(PluginDisableEvent event) {
        pluginDisabled(event.getPlugin());
    }

    void pluginDisabled(Plugin plugin) {
        if (plugin != owner) return;
        // Disable events can precede isEnabled() becoming false. Do not rebind during teardown.
        disabling = new WeakReference<>(plugin);
        release();
    }

    @EventHandler
    public void enabled(PluginEnableEvent event) {
        if (disabling != null && disabling.get() == event.getPlugin()) disabling = null;
    }

    private void release() {
        owner = null;
        expand = null;
    }

    void close() {
        closed = true;
        release();
    }
}
