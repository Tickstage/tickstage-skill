package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

final class PaperProjectiles implements ProjectileWorld {
    private static final double SEGMENT_LENGTH = 4;
    private static final double EPSILON = 1e-7;
    private final Server server;
    private final PaperCombatWorld combat;

    PaperProjectiles(Server server, PaperCombatWorld combat) {
        this.server = server;
        this.combat = combat;
    }

    @Override
    public boolean active(UUID actor) {
        return combat.active(actor);
    }

    @Override
    public Optional<Vec3> position(UUID actor) {
        if (!active(actor) || !(server.getEntity(actor) instanceof LivingEntity entity)) return Optional.empty();
        var center = entity.getBoundingBox().getCenter();
        return Optional.of(new Vec3(center.getX(), center.getY(), center.getZ()));
    }

    @Override
    public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        if (!(server.getEntity(owner) instanceof LivingEntity caster)) return Optional.of(Collision.block(0));
        Vec3 delta = to.subtract(from);
        int parts = Math.max(1, (int) Math.ceil(delta.length() / SEGMENT_LENGTH));
        Vec3 start = from;
        for (int i = 1; i <= parts; i++) {
            Vec3 end = i == parts ? to : from.add(delta.multiply((double) i / parts));
            Collision hit = segment(caster, start, end, radius, excluded);
            if (hit != null) return Optional.of(new Collision((i - 1 + hit.fraction()) / parts, hit.target()));
            start = end;
        }
        return Optional.empty();
    }

    private static Collision segment(LivingEntity caster, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        World world = caster.getWorld();
        // Bukkit broad-phase overlap is strict, whereas Aabb includes touching faces.
        var bounds = new BoundingBox(from.x(), from.y(), from.z(), to.x(), to.y(), to.z()).expand(radius + EPSILON);
        double wall = terrain(world, bounds, from, to, radius);
        if (wall == 0) return Collision.block(0);
        Collision best = null;
        for (var entity : world.getNearbyEntities(bounds, e -> e instanceof Enemy && !(e instanceof Player))) {
            var enemy = (Enemy) entity;
            UUID id = enemy.getUniqueId();
            if (id.equals(caster.getUniqueId()) || excluded.contains(id) || !enemy.isValid() || enemy.isDead()
                    || !PaperCombatWorld.permitted(caster, enemy)) continue;
            var contact = box(enemy.getBoundingBox()).expand(radius).intersect(from, to);
            if (contact.isEmpty()) continue;
            double t = contact.getAsDouble();
            if (t + EPSILON >= wall) continue;
            if (best == null || t < best.fraction() || (t == best.fraction() && id.compareTo(best.target()) < 0))
                best = Collision.hit(t, id);
        }
        if (best != null) return best;
        return wall <= 1 ? Collision.block(wall) : null;
    }

    private static double terrain(World world, BoundingBox bounds, Vec3 from, Vec3 to, double radius) {
        int x0 = (int) Math.floor(bounds.getMinX()), x1 = (int) Math.floor(bounds.getMaxX());
        int z0 = (int) Math.floor(bounds.getMinZ()), z1 = (int) Math.floor(bounds.getMaxZ());
        // Never load or generate terrain to continue a flight.
        for (int cx = x0 >> 4; cx <= (x1 >> 4); cx++)
            for (int cz = z0 >> 4; cz <= (z1 >> 4); cz++)
                if (!world.isChunkLoaded(cx, cz)) return 0;

        Vec3 delta = to.subtract(from);
        double length = delta.length();
        double closest = Double.POSITIVE_INFINITY;
        if (length > 0) {
            var start = location(world, from);
            var direction = new Vector(delta.x(), delta.y(), delta.z());
            var hit = world.rayTraceBlocks(start, direction, length, FluidCollisionMode.NEVER, true);
            if (hit != null) closest = Math.min(1, hit.getHitPosition().distance(start.toVector()) / length);
            if (radius == 0) return closest;
        }

        // Fences and walls extend above their block. Paper's voxel boxes are block-local.
        int y0 = Math.max(world.getMinHeight(), (int) Math.floor(bounds.getMinY()) - 1);
        int y1 = Math.min(world.getMaxHeight() - 1, (int) Math.floor(bounds.getMaxY()));
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    var block = world.getBlockAt(x, y, z);
                    if (block.isPassable()) continue;
                    for (var shape : block.getCollisionShape().getBoundingBoxes()) {
                        var contact = box(shape.shift(x, y, z)).expand(radius).intersect(from, to);
                        closest = Math.min(closest, contact.orElse(Double.POSITIVE_INFINITY));
                        if (closest == 0) return 0;
                    }
                }
            }
        }
        return closest;
    }

    private static Aabb box(BoundingBox box) {
        return new Aabb(new Vec3(box.getMinX(), box.getMinY(), box.getMinZ()),
                new Vec3(box.getMaxX(), box.getMaxY(), box.getMaxZ()));
    }

    private static Location location(World world, Vec3 point) {
        return new Location(world, point.x(), point.y(), point.z());
    }

    @Override
    public void trail(UUID owner, Vec3 from, Vec3 to) {
        var entity = server.getEntity(owner);
        if (entity == null) return;
        World world = entity.getWorld();
        Vec3 delta = to.subtract(from);
        double length = delta.length();
        var middle = location(world, from.add(delta.multiply(.5)));
        var viewers = List.copyOf(world.getNearbyPlayers(middle, 48 + length / 2));
        if (viewers.isEmpty()) return;
        int count = Math.clamp((int) Math.ceil(length * 3), 1, 48);
        for (int i = 1; i <= count; i++) {
            Vec3 point = from.add(delta.multiply((double) i / count));
            world.spawnParticle(Particle.ELECTRIC_SPARK, viewers, null, point.x(), point.y(), point.z(),
                    1, 0, 0, 0, 0, null, false);
        }
    }
}
