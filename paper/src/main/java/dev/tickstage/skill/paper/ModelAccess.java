package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CombatAnimation;
import java.lang.reflect.Method;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.Entity;

/** Optional service: use the provider's own API class loader, never a shaded copy. */
final class ModelAccess {
    private final Server server;
    private Binding cached;

    ModelAccess(Server server) { this.server = server; }

    private record Binding(Class<?> type, Method socket, Method clip, Method release, Method hit,
                           Method end, Method start, Method active, Method close) {
        static Binding resolve(Class<?> type) throws ReflectiveOperationException {
            Method clip = type.getMethod("combat", UUID.class, String.class);
            Class<?> lease = clip.getReturnType();
            return new Binding(type, type.getMethod("locator", UUID.class, String.class), clip,
                    lease.getMethod("releaseTick"), lease.getMethod("hitTick"), lease.getMethod("endTick"),
                    lease.getMethod("start"), lease.getMethod("active"), lease.getMethod("close"));
        }
    }

    private Binding binding() {
        var services = server.getServicesManager();
        if (cached != null && services.load(cached.type) != null) return cached;
        cached = null;
        for (var type : services.getKnownServices()) {
            if (!type.getName().equals("dev.tickstage.model.ModelApi")) continue;
            try { return cached = Binding.resolve(type); }
            catch (ReflectiveOperationException | LinkageError error) {
                throw new IllegalStateException("Incompatible TickstageModel API", error);
            }
        }
        throw new IllegalStateException("Missing TickstageModel service");
    }

    private static Object call(Method method, Object receiver, Object... args) {
        try { return method.invoke(receiver, args); }
        catch (ReflectiveOperationException | LinkageError failure) {
            throw new IllegalStateException("TickstageModel." + method.getName(), failure);
        }
    }

    Location socket(UUID id, String name) {
        Binding b = binding();
        Entity owner = server.getEntity(id);
        if (owner == null || owner.isDead() || !owner.isValid()) return null;
        var at = (Location) call(b.socket, server.getServicesManager().load(b.type), id, name);
        if (at == null || at.getWorld() != owner.getWorld() || !at.isChunkLoaded()) return null;
        at.checkFinite();
        return at;
    }

    CombatAnimation animation(UUID id, String name) {
        Binding b = binding();
        var service = server.getServicesManager().load(b.type);
        var lease = call(b.clip, service, id, name);
        if (lease == null) return null;
        return new CombatAnimation() {
            public int releaseTick() { return (int) call(b.release, lease); }
            public int hitTick() { return (int) call(b.hit, lease); }
            public int endTick() { return (int) call(b.end, lease); }
            public boolean start() { return current() && (boolean) call(b.start, lease); }
            public boolean active() { return current() && (boolean) call(b.active, lease); }
            private boolean current() { return service == server.getServicesManager().load(b.type); }
            public void close() { call(b.close, lease); }
        };
    }
}
