package dev.tickstage.skill.paper;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static java.lang.invoke.MethodType.methodType;

/** AuraSkills 2.x public API. Keep namespaced IDs, but resolve the mutable registry on demand. */
final class AuraSkillsStats implements NativeAttributes.Stats {
    private final MethodHandle instance, registry, getStat, enabled, user, loaded, level;
    private final Map<String, Object> ids = new HashMap<>();

    AuraSkillsStats(ClassLoader loader, Set<String> keys) throws ReflectiveOperationException {
        var api = type(loader, "AuraSkillsApi");
        var global = type(loader, "registry.GlobalRegistry");
        var id = type(loader, "registry.NamespacedId");
        var stat = type(loader, "stat.Stat");
        var profile = type(loader, "user.SkillsUser");
        var lookup = MethodHandles.publicLookup();
        instance = lookup.findStatic(api, "get", methodType(api));
        registry = lookup.findVirtual(api, "getGlobalRegistry", methodType(global));
        getStat = lookup.findVirtual(global, "getStat", methodType(stat, id));
        enabled = lookup.findVirtual(stat, "isEnabled", methodType(boolean.class));
        user = lookup.findVirtual(api, "getUser", methodType(profile, UUID.class));
        loaded = lookup.findVirtual(profile, "isLoaded", methodType(boolean.class));
        level = lookup.findVirtual(profile, "getStatLevel", methodType(double.class, stat));
        var parse = id.getMethod("fromString", String.class);
        for (String key : keys) ids.put(key, parse.invoke(null, key));
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        var type = Class.forName("dev.aurelium.auraskills.api." + name, false, loader);
        if (type.getClassLoader() != loader) throw new ClassNotFoundException(name);
        return type;
    }

    private Object stat(Object api, String key) throws Throwable {
        var stat = getStat.invoke(registry.invoke(api), ids.get(key));
        return stat != null && (boolean) enabled.invoke(stat) ? stat : null;
    }

    @Override public boolean registered(String key) throws Throwable {
        return stat(instance.invoke(), key) != null;
    }

    @Override public boolean ready(UUID actor) throws Throwable {
        var profile = user.invoke(instance.invoke(), actor);
        return profile != null && (boolean) loaded.invoke(profile);
    }

    @Override public double read(UUID actor, String key) throws Throwable {
        var api = instance.invoke();
        var stat = stat(api, key);
        if (stat == null) throw new IllegalStateException("属性不可用 " + key);
        var profile = user.invoke(api, actor);
        if (profile == null || !(boolean) loaded.invoke(profile)) throw new IllegalStateException("玩家档案未加载");
        return (double) level.invoke(profile, stat);
    }
}
