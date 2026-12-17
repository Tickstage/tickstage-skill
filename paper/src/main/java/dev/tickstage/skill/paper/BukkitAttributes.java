package dev.tickstage.skill.paper;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.LivingEntity;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Resolve registry entries on startup. Entity instances and their modified values are always live. */
final class BukkitAttributes {
    private final Server server;
    private final Map<String, Attribute> attributes = new HashMap<>();

    BukkitAttributes(Server server, Set<String> keys) {
        this(server, keys, key -> Registry.ATTRIBUTE.get(key));
    }

    BukkitAttributes(Server server, Set<String> keys, Function<NamespacedKey, Attribute> lookup) {
        this.server = server;
        requireMainThread();
        for (String key : keys) {
            var name = NamespacedKey.fromString(key);
            // Bukkit supplies the minecraft namespace for unqualified and leading-colon inputs.
            if (name == null || name.getKey().isEmpty() || !name.toString().equals(key))
                throw new IllegalArgumentException("需要完整的 Bukkit 属性 ID " + key);
            var attribute = lookup.apply(name);
            if (attribute == null) throw new IllegalArgumentException("未知 Bukkit 属性 " + key);
            attributes.put(key, attribute);
        }
    }

    double read(UUID actor, String key) {
        requireMainThread();
        var attribute = attributes.get(key);
        if (attribute == null) throw new IllegalArgumentException("未配置 Bukkit 属性 " + key);
        if (!(server.getEntity(actor) instanceof LivingEntity entity))
            throw new IllegalStateException("无法读取角色的 Bukkit 属性 " + key);
        var instance = entity.getAttribute(attribute);
        if (instance == null) throw new IllegalStateException("角色缺少 Bukkit 属性 " + key);
        double value = instance.getValue();
        if (!Double.isFinite(value)) throw new ArithmeticException("Bukkit 属性值非有限数 " + key);
        return value;
    }

    private void requireMainThread() {
        if (!server.isPrimaryThread()) throw new IllegalStateException("Bukkit 属性仅支持主线程访问");
    }
}
