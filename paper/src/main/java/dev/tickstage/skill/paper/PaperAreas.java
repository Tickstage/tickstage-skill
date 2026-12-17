package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

final class PaperAreas implements AreaQuery {
    private final Server server;
    private final PaperCombatWorld combat;

    PaperAreas(Server server, PaperCombatWorld combat) {
        this.server = server;
        this.combat = combat;
    }

    @Override
    public List<UUID> enemies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight) {
        if (!combat.active(caster) || !combat.active(center) || !combat.active(aim)) return List.of();
        if (!(server.getEntity(caster) instanceof LivingEntity source)
                || !(server.getEntity(center) instanceof LivingEntity anchor)
                || !(server.getEntity(aim) instanceof LivingEntity target)) return List.of();
        World world = source.getWorld();
        if (world != anchor.getWorld() || world != target.getWorld()) return List.of();
        Vec3 origin = point(anchor);
        Vec3 direction = point(target).subtract(point(source));
        var nearest = new Nearest(origin, direction, shape, limit,
                sight ? (from, to) -> clearLine(world, from, to) : null);
        Aabb box = shape.bounds(origin, direction);
        if (box.min().equals(box.max())) return List.of();
        Vec3 low = box.min(), high = box.max();
        // Query the loaded entity index only. Expand for Bukkit's strict face overlap.
        var bounds = new BoundingBox(low.x(), low.y(), low.z(), high.x(), high.y(), high.z()).expand(1e-7);
        for (var entity : world.getNearbyEntities(bounds, e -> e instanceof Enemy && !(e instanceof Player))) {
            var enemy = (Enemy) entity;
            if (!enemy.isValid() || enemy.isDead() || !PaperCombatWorld.permitted(source, enemy)) continue;
            nearest.offer(enemy.getUniqueId(), point(enemy));
        }
        return nearest.result();
    }

    private static Vec3 point(LivingEntity entity) {
        Vector center = entity.getBoundingBox().getCenter();
        return new Vec3(center.getX(), center.getY(), center.getZ());
    }

    private static boolean clearLine(World world, Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double length = delta.length();
        if (length == 0) return true;
        if (!loadedPath(from, to, world::isChunkLoaded)) return false;
        return world.rayTraceBlocks(new Location(world, from.x(), from.y(), from.z()),
                new Vector(delta.x(), delta.y(), delta.z()), length, FluidCollisionMode.NEVER, true) == null;
    }

    static boolean loadedPath(Vec3 from, Vec3 to, BiPredicate<Integer, Integer> loaded) {
        // Include the small extension used by voxel traversal at both ends of the ray.
        double pad = 1e-7 * (1 + from.subtract(to).length());
        int x0 = chunk(Math.min(from.x(), to.x()) - pad), x1 = chunk(Math.max(from.x(), to.x()) + pad);
        int z0 = chunk(Math.min(from.z(), to.z()) - pad), z1 = chunk(Math.max(from.z(), to.z()) + pad);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (loaded.test(x, z)) continue;
                var column = new Aabb(new Vec3(x * 16 - pad, Math.min(from.y(), to.y()), z * 16 - pad),
                        new Vec3(x * 16 + 16 + pad, Math.max(from.y(), to.y()), z * 16 + 16 + pad));
                if (column.intersect(from, to).isPresent()) return false;
            }
        }
        return true;
    }

    private static int chunk(double coordinate) { return (int) Math.floor(coordinate) >> 4; }
}
