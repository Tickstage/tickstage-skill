package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

final class PaperProjectiles implements ProjectileWorld {
    private static final double SEGMENT_LENGTH = 4;
    private static final double EPSILON = 1e-7;
    private final PaperCombatWorld combat;
    private final PaperEffects effects;

    PaperProjectiles(PaperCombatWorld combat, PaperEffects effects) {
        this.effects = effects;
        this.combat = combat;
    }

    @Override
    public boolean active(UUID actor) {
        return combat.active(actor);
    }

    @Override
    public Optional<Vec3> position(UUID actor) {
        var entity = combat.living(actor);
        if (entity == null) return Optional.empty();
        var center = entity.getBoundingBox().getCenter();
        return Optional.of(new Vec3(center.getX(), center.getY(), center.getZ()));
    }

    private java.lang.reflect.Method attachment;

    @Override
    public Optional<Vec3> locator(UUID actor, String name) {
        var entity = combat.living(actor);
        if (entity == null) return Optional.empty();
        var services = org.bukkit.Bukkit.getServicesManager();
        try {
            for (var api : services.getKnownServices()) {
                if (!api.getName().equals("dev.tickstage.model.ModelApi")) continue;
                var model = services.load(api);
                if (model == null) continue;
                if (attachment == null || attachment.getDeclaringClass() != api)
                    attachment = api.getMethod("locator", UUID.class, String.class);
                if (attachment.invoke(model, actor, name) instanceof Location at && at.getWorld() == entity.getWorld()) {
                    at.checkFinite();
                    if (entity.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4))
                        return Optional.of(new Vec3(at.getX(), at.getY(), at.getZ()));
                }
            }
        } catch (ReflectiveOperationException | IllegalArgumentException | IllegalStateException unavailable) {
            // Older or unloading model providers have no usable attachment.
        }
        return Optional.empty();
    }

    @Override
    public Optional<Aim> aim(UUID actor) {
        var caster = actor == null ? null : combat.living(actor);
        if (caster == null) return Optional.empty();
        try {
            Location eye = caster.getEyeLocation();
            if (eye == null) return Optional.empty();
            World world = eye.getWorld();
            if (world == null || world != caster.getWorld()) return Optional.empty();
            eye.checkFinite();
            if (!world.isChunkLoaded(eye.getBlockX() >> 4, eye.getBlockZ() >> 4)) return Optional.empty();
            Vector direction = eye.getDirection();
            if (direction == null) return Optional.empty();
            return Optional.of(new Aim(new Vec3(eye.getX(), eye.getY(), eye.getZ()),
                    new Vec3(direction.getX(), direction.getY(), direction.getZ())));
        } catch (IllegalArgumentException invalidAim) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        return tracePlayers(owner, from, to, radius, excluded, null);
    }

    @Override public Optional<Collision> tracePlayers(UUID owner, Vec3 from, Vec3 to, double radius,
                                                       Set<UUID> excluded, java.util.function.Predicate<UUID> permit) {
        var caster = combat.living(owner);
        if (caster == null || permit != null && !(caster instanceof org.bukkit.entity.Enemy))
            return Optional.of(Collision.block(0));
        Vec3 delta = to.subtract(from);
        int parts = Math.max(1, (int) Math.ceil(delta.length() / SEGMENT_LENGTH));
        Vec3 start = from;
        for (int i = 1; i <= parts; i++) {
            Vec3 end = i == parts ? to : from.add(delta.multiply((double) i / parts));
            Collision hit = segment(caster, start, end, radius, excluded, permit);
            if (hit != null) return Optional.of(new Collision((i - 1 + hit.fraction()) / parts, hit.target()));
            start = end;
        }
        return Optional.empty();
    }

    @Override public double terrainFraction(UUID owner, Vec3 from, Vec3 to, double radius) {
        var caster = combat.living(owner);
        if (caster == null) return 0;
        Vec3 delta = to.subtract(from);
        int parts = Math.max(1, (int) Math.ceil(delta.length() / SEGMENT_LENGTH));
        Vec3 start = from;
        for (int i = 1; i <= parts; i++) {
            Vec3 end = i == parts ? to : from.add(delta.multiply((double) i / parts));
            var bounds = new BoundingBox(start.x(), start.y(), start.z(), end.x(), end.y(), end.z())
                    .expand(radius + EPSILON);
            double fraction = terrain(caster.getWorld(), bounds, start, end, radius);
            if (fraction <= 1) return (i - 1 + fraction) / parts;
            start = end;
        }
        return Double.POSITIVE_INFINITY;
    }

    private Collision segment(LivingEntity caster, Vec3 from, Vec3 to, double radius, Set<UUID> excluded,
                              java.util.function.Predicate<UUID> permit) {
        World world = caster.getWorld();
        var bounds = new BoundingBox(from.x(), from.y(), from.z(), to.x(), to.y(), to.z()).expand(radius + EPSILON);
        double wall = terrain(world, bounds, from, to, radius);
        if (wall == 0) return Collision.block(0);
        Collision best = null;
        var targets = permit == null ? combat.automatic(caster) : PaperTargets.PLAYERS;
        for (var entity : world.getNearbyEntities(bounds, targets)) {
            var enemy = (LivingEntity) entity;
            UUID id = enemy.getUniqueId();
            if (excluded.contains(id) || !targets.allowed(caster, enemy)) continue;
            var contact = box(enemy.getBoundingBox()).expand(radius).intersect(from, to);
            if (contact.isEmpty()) continue;
            double t = contact.getAsDouble();
            if (t + EPSILON >= wall || permit != null && !permit.test(id)) continue;
            if (best == null || t < best.fraction() || (t == best.fraction() && id.compareTo(best.target()) < 0))
                best = Collision.hit(t, id);
        }
        if (best != null) return best;
        return wall <= 1 ? Collision.block(wall) : null;
    }

    private static double terrain(World world, BoundingBox bounds, Vec3 from, Vec3 to, double radius) {
        int x0 = (int) Math.floor(bounds.getMinX()), x1 = (int) Math.floor(bounds.getMaxX());
        int z0 = (int) Math.floor(bounds.getMinZ()), z1 = (int) Math.floor(bounds.getMaxZ());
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
        effects.trail(owner, from, to);
    }
}
