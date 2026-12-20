package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aabb;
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
    public boolean allied(UUID caster, UUID target) {
        var source = combat.living(caster);
        if (!PaperParty.eligible(source) || !party.available()) return false;
        if (caster.equals(target)) return true;
        return PaperParty.allows(source, combat.living(target), party.members((Player) source), true);
    }

    @Override
    public List<UUID> select(Search s) {
        var source = combat.living(s.caster());
        if (source == null || s.point() != null && !PaperGround.active(source, s.point())) return List.of();
        Vec3 origin, direction;
        if (s.point() != null) {
            origin = s.point().position();
            direction = new Vec3(0, 0, 1);
        } else if (s.aim() != null) {
            origin = s.aim().origin();
            direction = s.aim().direction();
        } else {
            var anchor = s.center().equals(s.caster()) ? source : combat.living(s.center());
            var primary = s.primary().equals(s.caster()) ? source : s.primary().equals(s.center()) ? anchor : combat.living(s.primary());
            if (anchor == null || primary == null || source.getWorld() != anchor.getWorld() || source.getWorld() != primary.getWorld())
                return List.of();
            origin = point(anchor);
            direction = point(primary).subtract(point(source));
        }
        var sightOrigin = s.point() == null ? origin : s.point().above();
        var recipients = s.target();
        var shape = s.shape();
        boolean players = recipients == AreaTarget.MOB_PLAYERS;
        if (players && !(source instanceof org.bukkit.entity.Enemy)) return List.of();
        boolean friendly = !recipients.hostile();
        if (friendly && (!PaperParty.eligible(source) || !party.available())) return List.of();
        World world = source.getWorld();
        var nearest = new Nearest(origin, direction, shape, s.limit(),
                s.sight() ? (from, to) -> clearLine(world, sightOrigin, to) : null, s.sort());
        Aabb box = shape.bounds(origin, direction);
        if (box.min().equals(box.max())) return List.of();
        Vec3 low = box.min(), high = box.max();
        var bounds = new BoundingBox(low.x(), low.y(), low.z(), high.x(), high.y(), high.z()).expand(1e-7);
        var filter = friendly || players ? PaperTargets.PLAYERS : combat.automatic(source);
        var members = friendly ? party.members((Player) source) : null;
        for (var entity : world.getNearbyEntities(bounds, filter)) {
            var candidate = (LivingEntity) entity;
            boolean allowed = friendly ? PaperParty.allows(source, candidate, members, recipients == AreaTarget.PARTY)
                    : filter.allowed(source, candidate);
            if (!allowed) continue;
            var pos = point(candidate);
            if (!shape.contains(origin, direction, pos) || !s.filter().test(candidate.getUniqueId())) continue;
            double health = 0;
            if (s.sort() == Sort.LOWEST_HEALTH) {
                var max = candidate.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                if (max == null || max.getValue() <= 0) continue;
                health = candidate.getHealth() / max.getValue();
            }
            nearest.offer(candidate.getUniqueId(), pos, health);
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
