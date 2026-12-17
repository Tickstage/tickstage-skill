package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

final class PaperAreas implements AreaQuery {
    private final PaperCombatWorld combat;
    private final PaperParty party;

    PaperAreas(PaperCombatWorld combat) {
        this(combat, PaperParty::scoreboard);
    }

    PaperAreas(PaperCombatWorld combat, PaperParty party) {
        this.combat = combat;
        this.party = party;
    }

    @Override
    public List<UUID> enemies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight) {
        return select(caster, center, aim, shape, limit, sight, AreaTarget.ENEMIES);
    }

    @Override
    public List<UUID> allies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight,
                             boolean includeSelf) {
        return select(caster, center, aim, shape, limit, sight, includeSelf ? AreaTarget.PARTY : AreaTarget.ALLIES);
    }

    @Override
    public List<UUID> aimed(UUID caster, Aim aim, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        var source = combat.living(caster);
        if (source == null) return List.of();
        return select(source, aim.origin(), aim.direction(), shape, limit, sight, target);
    }

    @Override
    public List<UUID> atPoint(UUID caster, GroundPoint point, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        var source = combat.living(caster);
        if (!PaperGround.active(source, point)) return List.of();
        return select(source, point.position(), new Vec3(0, 0, 1), shape, limit, sight, target, point.above());
    }

    @Override
    public boolean allied(UUID caster, UUID target) {
        var source = combat.living(caster);
        if (!PaperParty.eligible(source) || !party.available()) return false;
        if (caster.equals(target)) return true;
        return PaperParty.allows(source, combat.living(target), party.members((Player) source), true);
    }

    private List<UUID> select(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight,
                              AreaTarget recipients) {
        var source = combat.living(caster);
        var anchor = center.equals(caster) ? source : combat.living(center);
        var target = aim.equals(caster) ? source : aim.equals(center) ? anchor : combat.living(aim);
        if (source == null || anchor == null || target == null) return List.of();
        World world = source.getWorld();
        if (world != anchor.getWorld() || world != target.getWorld()) return List.of();
        return select(source, point(anchor), point(target).subtract(point(source)), shape, limit, sight, recipients);
    }

    private List<UUID> select(LivingEntity source, Vec3 origin, Vec3 direction, AreaShape shape, int limit,
                              boolean sight, AreaTarget recipients) {
        return select(source, origin, direction, shape, limit, sight, recipients, origin);
    }

    private List<UUID> select(LivingEntity source, Vec3 origin, Vec3 direction, AreaShape shape, int limit,
                              boolean sight, AreaTarget recipients, Vec3 sightOrigin) {
        boolean friendly = recipients != AreaTarget.ENEMIES;
        if (friendly && (!PaperParty.eligible(source) || !party.available())) return List.of();
        World world = source.getWorld();
        var nearest = new Nearest(origin, direction, shape, limit,
                sight ? (from, to) -> clearLine(world, sightOrigin, to) : null);
        Aabb box = shape.bounds(origin, direction);
        if (box.min().equals(box.max())) return List.of();
        Vec3 low = box.min(), high = box.max();
        // Query the loaded entity index only. Expand for Bukkit's strict face overlap.
        var bounds = new BoundingBox(low.x(), low.y(), low.z(), high.x(), high.y(), high.z()).expand(1e-7);
        var filter = friendly ? PaperTargets.PLAYERS : combat.automatic(source);
        var members = friendly ? party.members((Player) source) : null;
        for (var entity : world.getNearbyEntities(bounds, filter)) {
            var candidate = (LivingEntity) entity;
            boolean allowed = friendly ? PaperParty.allows(source, candidate, members, recipients == AreaTarget.PARTY)
                    : PaperTargets.allowed(source, candidate);
            if (allowed) nearest.offer(candidate.getUniqueId(), point(candidate));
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
