package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

import java.util.Optional;

/** Ground selection and release checks run on the server thread. */
final class PaperGround {
    private static final double EPSILON = 1e-6;

    private PaperGround() {}

    static Optional<GroundPoint> pick(LivingEntity caster, double range) {
        try {
            if (!validRange(range) || !usable(caster)) return Optional.empty();
            var eye = caster.getEyeLocation();
            if (eye.getWorld() != caster.getWorld()) return Optional.empty();
            var hit = trace(eye, vector(eye.getDirection()), range, false);
            if (hit == null) return Optional.empty();
            return Optional.of(new GroundPoint(caster.getWorld().getUID(), hit, eye.getYaw()));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    static boolean reachable(LivingEntity caster, GroundPoint point, double range) {
        try {
            if (!validRange(range) || !active(caster, point)) return false;
            var eye = caster.getEyeLocation();
            if (eye.getWorld() != caster.getWorld()) return false;
            Vec3 delta = point.position().subtract(vector(eye.toVector()));
            double distance = delta.length();
            if (distance > range + EPSILON) return false;
            Vec3 hit = trace(eye, delta, distance, true);
            return hit != null && hit.subtract(point.position()).length() <= EPSILON;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    static boolean active(LivingEntity caster, GroundPoint point) {
        try {
            if (point == null || !usable(caster)) return false;
            var world = caster.getWorld();
            Vec3 position = point.position();
            return point.world().equals(world.getUID())
                    && world.isChunkLoaded((int) Math.floor(position.x()) >> 4, (int) Math.floor(position.z()) >> 4);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean usable(LivingEntity caster) {
        return caster != null && caster.getServer().isPrimaryThread() && PaperTargets.usable(caster);
    }

    private static boolean validRange(double range) {
        return range > 0 && range <= 64;
    }

    private static Vec3 vector(Vector v) {
        return new Vec3(v.getX(), v.getY(), v.getZ());
    }

    private static Vec3 trace(Location eye, Vec3 delta, double distance, boolean fixedPoint) {
        if (delta.y() >= 0) return null;
        Vec3 start = vector(eye.toVector());
        Vec3 direction = delta.normalize();
        World world = eye.getWorld();
        // Voxel clipping may exclude a surface exactly at the endpoint. Check the true range after tracing.
        double length = loadedLength(world, start, direction, distance + 1e-4);
        if (length <= 0 || (fixedPoint && length < distance)) return null;
        var result = world.rayTraceBlocks(eye, new Vector(direction.x(), direction.y(), direction.z()),
                length, FluidCollisionMode.NEVER, true);
        if (result == null || result.getHitBlockFace() != BlockFace.UP) return null;
        Vec3 position = vector(result.getHitPosition());
        double travelled = position.subtract(start).length();
        return position.y() < start.y() && travelled <= Math.min(length, distance) + EPSILON ? position : null;
    }

    private static double loadedLength(World world, Vec3 start, Vec3 direction, double length) {
        if (PaperAreas.loadedPath(start, start.add(direction.multiply(length)), world::isChunkLoaded)) return length;
        // On the unloaded edge only, find a safe prefix before issuing a single block query.
        double low = 0, high = length;
        while (high - low > EPSILON) {
            double middle = (low + high) * 0.5;
            if (PaperAreas.loadedPath(start, start.add(direction.multiply(middle)), world::isChunkLoaded))
                low = middle;
            else high = middle;
        }
        return low;
    }
}
