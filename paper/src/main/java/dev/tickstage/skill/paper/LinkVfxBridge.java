package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.Player;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** Resolve the provider's public interfaces, never its package-private implementations. */
final class LinkVfxBridge {
    private static final String API = "dev.tickstage.link.api.TickstageLinkApi";
    private final Server server;
    private int tick;
    private boolean checked;
    private Binding binding;

    LinkVfxBridge(Server server) { this.server = server; }

    private Binding current() {
        int now = server.getCurrentTick();
        if (checked && tick == now) return binding;
        tick = now;
        checked = true;
        try {
            var services = server.getServicesManager();
            for (var type : services.getKnownServices()) {
                if (!type.getName().equals(API)) continue;
                var api = services.load(type);
                if (api == null) continue;
                if (binding == null || binding.api != api) binding = new Binding(type, api);
                return binding;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Optional service may be missing or changing versions during reload.
        }
        return binding = null;
    }

    private static final class Binding {
        final Object api, fx, camera, arc;
        final Method spatial, particles, motion, spawn, emit, slash, shake, active, cancel;
        final Constructor<?> decal, particle, ribbon;

        Binding(Class<?> type, Object api) throws ReflectiveOperationException {
            this.api = api;
            var vfx = type.getMethod("vfx");
            var cam = type.getMethod("camera");
            fx = vfx.invoke(api);
            camera = cam.invoke(api);
            var service = vfx.getReturnType();
            spatial = service.getMethod("canRenderSpatialFx", Player.class);
            particles = service.getMethod("canRenderParticles", Player.class);
            motion = cam.getReturnType().getMethod("canRenderCamera", Player.class);
            shake = cam.getReturnType().getMethod("shake", Collection.class, float.class, int.class, float.class);
            decal = spec(type, "DecalSpec");
            particle = spec(type, "ParticleSpec");
            ribbon = spec(type, "RibbonSpec");
            arc = ribbon.getParameterTypes()[0].getField("ARC_SLASH").get(null);
            spawn = service.getMethod("spawnDecal", decal.getDeclaringClass(), Collection.class);
            emit = service.getMethod("emitParticles", particle.getDeclaringClass(), Collection.class);
            slash = service.getMethod("spawnRibbon", ribbon.getDeclaringClass(), Collection.class);
            active = spawn.getReturnType().getMethod("active");
            cancel = spawn.getReturnType().getMethod("cancel");
        }

        private static Constructor<?> spec(Class<?> api, String name) throws ReflectiveOperationException {
            var type = api.getClassLoader().loadClass(api.getPackageName() + "." + name);
            return type.getConstructor(Arrays.stream(type.getRecordComponents())
                    .map(RecordComponent::getType).toArray(Class<?>[]::new));
        }
    }

    record Projection(String shape, float yaw, float radius, float width, float depth, float angle) {
        static Projection of(AreaShape shape, Vec3 direction, boolean zone) {
            return switch (shape) {
                case AreaShape.Sector s -> new Projection("SECTOR", yaw(direction), (float) s.radius(),
                        0, 0, (float) s.angleDegrees());
                case AreaShape.Box b -> new Projection("BOX", 0, 0, (float) b.width(), (float) b.depth(), 0);
                case AreaShape.Sphere s -> circle(s.radius(), zone);
                case AreaShape.Cylinder c -> circle(c.radius(), zone);
                default -> null;
            };
        }

        private static Projection circle(double radius, boolean zone) {
            return new Projection(zone ? "RING" : "CIRCLE", 0, (float) radius,
                    zone ? (float) Math.min(.42, radius * .2) : 0, 0, 360);
        }

        private static float yaw(Vec3 direction) {
            return direction == null ? 0 : (float) Math.toDegrees(Math.atan2(-direction.x(), direction.z()));
        }
    }

    record Mark(Binding owner, Object handle) {
        void cancel() {
            try { owner.cancel.invoke(handle); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Handles are also bounded by the remaining lifetime on the client.
            }
        }
    }

    Mark reconcile(Mark previous, Player player, Location at, Projection p, boolean hostile,
                   int duration, int elapsed, int anchor) {
        var b = current();
        try {
            if (b != null && (boolean) b.spatial.invoke(b.fx, player)) {
                if (previous != null && previous.owner == b && (boolean) b.active.invoke(previous.handle))
                    return previous;
                if (previous != null) previous.cancel();
                var shape = b.decal.getParameterTypes()[0].getField(p.shape).get(null);
                var spec = b.decal.newInstance(shape, at.getX(), at.getY(), at.getZ(), p.yaw, p.radius,
                        p.width, p.depth, p.angle, duration, elapsed, hostile ? 0x69ff2310 : 0x660082ff,
                        hostile ? 0xbaff4a0b : 0xac00caff, hostile ? 0xffffc454 : 0xff88ffff, "", anchor);
                var handle = b.spawn.invoke(b.fx, spec, List.of(player));
                return (boolean) b.active.invoke(handle) ? new Mark(b, handle) : null;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Null means this viewer must receive the vanilla outline.
        }
        if (previous != null) previous.cancel();
        return null;
    }

    boolean burst(Player player, Location at, int main, int accent, float spread, int count) {
        var b = current();
        if (b == null) return false;
        try {
            if (!(boolean) b.particles.invoke(b.fx, player)) return false;
            var spec = b.particle.newInstance(at.getX(), at.getY() + .85, at.getZ(),
                    spread, .36f, spread, 0f, .14f, 0f, .26f, count, 19, .37f, .025f,
                    0xff000000 | accent, 0xde000000 | main, .012f, .94f, .15f, true, true, "");
            return (int) b.emit.invoke(b.fx, spec, List.of(player)) == 1;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    void impact(Player player, Location at, Projection p, int main, int accent, boolean close) {
        var b = current();
        if (b == null) return;
        float radius = p.radius > 0 ? p.radius : Math.min(p.width, p.depth) / 2;
        try {
            if ((boolean) b.spatial.invoke(b.fx, player)) {
                float half = p.angle == 0 ? 180 : p.angle / 2;
                var spec = b.ribbon.newInstance(b.arc, at.getX(), at.getY() + 1.65, at.getZ(),
                        p.yaw, List.of(), radius * .78f, -half, half, -1, .12f, 1.15f,
                        0xff000000 | main, 0xff000000 | accent, 16, 9, true, "");
                b.slash.invoke(b.fx, spec, List.of(player));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Camera and particles remain independent of spatial effects.
        }
        try {
            if (close && radius >= 3 && (boolean) b.motion.invoke(b.camera, player))
                b.shake.invoke(b.camera, List.of(player), .65f, 9, 7.5f);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Camera feedback is optional.
        }
    }
}
