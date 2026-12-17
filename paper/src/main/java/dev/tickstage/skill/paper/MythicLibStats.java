package dev.tickstage.skill.paper;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Set;
import java.util.UUID;

import static java.lang.invoke.MethodType.methodType;

/** Bound once on the server thread for the lifetime of one MythicLib installation. */
final class MythicLibStats implements NativeAttributes.Stats {
    private final Thread owner = Thread.currentThread();
    private final Set<String> keys;
    private final MethodHandle registry, lookup, online, playing, stat;

    MythicLibStats(ClassLoader loader, Set<String> keys) throws ReflectiveOperationException {
        this.keys = Set.copyOf(keys);
        var plugin = type(loader, "MythicLib");
        var manager = type(loader, "manager.StatManager");
        var data = type(loader, "api.player.MMOPlayerData");
        var map = type(loader, "api.stat.StatMap");
        var api = MethodHandles.publicLookup();

        // MythicLib.inst().getStats().getRegisteredStats() returns the current handler key set.
        var instance = api.findStatic(plugin, "inst", methodType(plugin));
        var stats = api.findVirtual(plugin, "getStats", methodType(manager));
        var registered = api.findVirtual(manager, "getRegisteredStats", methodType(Set.class));
        registry = MethodHandles.filterReturnValue(MethodHandles.filterReturnValue(instance, stats), registered);

        lookup = api.findStatic(data, "getOrNull", methodType(data, UUID.class))
                .asType(methodType(Object.class, UUID.class));
        online = api.findVirtual(data, "isOnline", methodType(boolean.class))
                .asType(methodType(boolean.class, Object.class));
        playing = api.findVirtual(data, "isPlaying", methodType(boolean.class))
                .asType(methodType(boolean.class, Object.class));

        // StatMap.getStat delegates to getInstance(key).getFinal() in MythicLib 1.7.1.
        var statMap = api.findVirtual(data, "getStatMap", methodType(map));
        var value = api.findVirtual(map, "getStat", methodType(double.class, String.class));
        stat = MethodHandles.filterArguments(value, 0, statMap)
                .asType(methodType(double.class, Object.class, String.class));
    }

    private static Class<?> type(ClassLoader loader, String suffix) throws ClassNotFoundException {
        var type = Class.forName("io.lumine.mythic.lib." + suffix, false, loader);
        if (type.getClassLoader() != loader) throw new ClassNotFoundException("Foreign API class " + type.getName());
        return type;
    }

    private void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("MythicLib 属性必须在主线程读取");
    }

    @Override public boolean registered(String key) throws Throwable {
        checkThread();
        return keys.contains(key) && ((Set<?>) registry.invokeExact()).contains(key);
    }

    private Object profile(UUID actor) throws Throwable {
        Object data = (Object) lookup.invokeExact(actor);
        // An online player without a ready session would otherwise read the fallback profile.
        return data != null && (boolean) online.invokeExact(data) && (boolean) playing.invokeExact(data) ? data : null;
    }

    @Override public boolean ready(UUID actor) throws Throwable {
        checkThread();
        return profile(actor) != null;
    }

    @Override public double read(UUID actor, String key) throws Throwable {
        if (!registered(key)) throw new IllegalStateException("MythicLib 未注册属性 " + key);
        Object data = profile(actor);
        if (data == null) throw new IllegalStateException("MythicLib 玩家档案未就绪");
        return (double) stat.invokeExact(data, key);
    }
}
