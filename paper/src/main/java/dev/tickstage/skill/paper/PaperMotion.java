package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.motion.MotionWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import io.papermc.paper.entity.TeleportFlag.Relative;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.util.BoundingBox;

import java.util.Optional;
import java.util.UUID;

final class PaperMotion implements MotionWorld {
    private final Server server;
    private final PaperCombatWorld combat;

    PaperMotion(Server server, PaperCombatWorld combat) {
        this.server = server;
        this.combat = combat;
    }

    @Override
    public Optional<UUID> dashWorld(UUID actor) {
        if (!server.isPrimaryThread()) return Optional.empty();
        var source = combat.living(actor);
        if (source == null || source.isInsideVehicle() || !source.getPassengers().isEmpty()) return Optional.empty();
        return Optional.of(source.getWorld().getUID());
    }

    @Override
    public Optional<Frame> frame(UUID caster, UUID target, MotionSpec.Kind kind) {
        if (!server.isPrimaryThread() || !combat.active(caster) || !combat.active(target)
                || !(server.getEntity(caster) instanceof LivingEntity source)
                || !(server.getEntity(target) instanceof LivingEntity victim)
                || !combat.validHit(source, victim)) return Optional.empty();
        if (kind != MotionSpec.Kind.DASH && (!(victim instanceof Enemy) || victim instanceof Player))
            return Optional.empty();
        return frame(source, victim);
    }

    @Override
    public Optional<Frame> mobPlayerFrame(UUID caster, UUID target) {
        if (!server.isPrimaryThread()) return Optional.empty();
        var source = combat.living(caster);
        var victim = combat.living(target);
        if (!(source instanceof Enemy) || source instanceof Player || !(victim instanceof Player)
                || !PaperTargets.PLAYERS.allowed(source, victim)) return Optional.empty();
        return frame(source, victim);
    }

    private static Optional<Frame> frame(LivingEntity source, LivingEntity victim) {
        var a = center(source);
        var b = center(victim);
        double dx = Math.abs(a.x() - b.x()), dz = Math.abs(a.z() - b.z());
        double axis = Math.max(dx, dz);
        double gap = axis == 0 ? 0 : (source.getWidth() + victim.getWidth()) * 0.5 * Math.hypot(dx, dz) / axis;
        return Optional.of(new Frame(source.getWorld().getUID(), a, b, gap));
    }

    private static Vec3 center(LivingEntity actor) {
        var point = actor.getBoundingBox().getCenter();
        return new Vec3(point.getX(), point.getY(), point.getZ());
    }

    @Override
    public boolean move(UUID mover, UUID world, Vec3 delta) {
        if (!server.isPrimaryThread() || !(server.getEntity(mover) instanceof LivingEntity actor)
                || !actor.getWorld().getUID().equals(world) || !actor.isValid() || actor.isDead()
                || actor.isInsideVehicle() || !actor.getPassengers().isEmpty()) return false;
        if (!clear(actor, delta)) return false;
        var destination = actor.getLocation().add(delta.x(), 0, delta.z());
        if (actor instanceof Player player) {
            if (!player.teleport(destination.clone(), TeleportCause.PLUGIN, Relative.VELOCITY_X, Relative.VELOCITY_Y,
                    Relative.VELOCITY_Z, Relative.VELOCITY_ROTATION)) return false;
        } else if (!actor.teleport(destination.clone(), TeleportCause.PLUGIN)) return false;
        var actual = actor.getLocation();
        return actual.getWorld() == destination.getWorld() && actual.distanceSquared(destination) < 1e-10;
    }

    private static boolean clear(LivingEntity actor, Vec3 delta) {
        World world = actor.getWorld();
        var box = actor.getBoundingBox();
        var sweep = box.clone().expandDirectional(delta.x(), 0, delta.z());
        if (sweep.getMinY() < world.getMinHeight() || sweep.getMaxY() > world.getMaxHeight()
                || !loaded(world, sweep)) return false;
        var border = world.getWorldBorder();
        var center = border.getCenter();
        double half = border.getSize() / 2;
        if (sweep.getMinX() < center.getX() - half || sweep.getMaxX() > center.getX() + half
                || sweep.getMinZ() < center.getZ() - half || sweep.getMaxZ() > center.getZ() + half) return false;

        if (delta.x() == 0 || delta.z() == 0) return !actor.wouldCollideUsing(sweep);
        int parts = Math.max(1, (int) Math.ceil(delta.length() * 2));
        double dx = delta.x() / parts, dz = delta.z() / parts;
        for (int i = 0; i < parts; i++) {
            var segment = box.clone().shift(i * dx, 0, i * dz).expandDirectional(dx, 0, dz);
            if (actor.wouldCollideUsing(segment)) return false;
        }
        return true;
    }

    private static boolean loaded(World world, BoundingBox sweep) {
        int x0 = (int) Math.floor(sweep.getMinX() - 1) >> 4, x1 = (int) Math.floor(sweep.getMaxX() + 1) >> 4;
        int z0 = (int) Math.floor(sweep.getMinZ() - 1) >> 4, z1 = (int) Math.floor(sweep.getMaxZ() + 1) >> 4;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) if (!world.isChunkLoaded(x, z)) return false;
        }
        return true;
    }

    @Override
    public void onMotionError(UUID caster, RuntimeException error) {
        combat.onError(caster, "motion", error);
    }
}
