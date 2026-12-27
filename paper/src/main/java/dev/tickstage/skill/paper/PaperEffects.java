package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.geometry.AreaShape;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

final class PaperEffects implements ObjectDisplays.Particles {
    private static final int RANGE = 48;
    static final int RING_POINTS = 32;
    private static final Vec3[] RING = new Vec3[RING_POINTS];
    private static final Vec3[] UNIT_CIRCLE = new Vec3[RING_POINTS];
    private static final Vec3[] UNIT_BOX = new Vec3[RING_POINTS];
    private static final Particle.DustOptions BLUE = new Particle.DustOptions(Color.fromRGB(64, 161, 255), 1.05f);
    private static final Particle.DustOptions WHITE = new Particle.DustOptions(Color.fromRGB(224, 247, 255), 1.3f);

    static {
        for (int i = 0; i < RING_POINTS; i++) {
            double angle = i * (2 * Math.PI / RING_POINTS);
            RING[i] = new Vec3(1.15 * Math.cos(angle), .6, 1.15 * Math.sin(angle));
            UNIT_CIRCLE[i] = new Vec3(Math.cos(angle), 0, Math.sin(angle));
            int side = RING_POINTS / 4;
            double u = 2.0 * (i % side) / side - 1;
            UNIT_BOX[i] = switch (i / side) {
                case 0 -> new Vec3(u, 0, -1);
                case 1 -> new Vec3(1, 0, u);
                case 2 -> new Vec3(-u, 0, 1);
                default -> new Vec3(-1, 0, -u);
            };
        }
    }

    private static final int MAX_LENGTH = 80;
    private final Server server;
    private final Budget budget;
    private final ParticleViewers audience;
    private LinkVfxBridge link = LinkVfxBridge.NONE;
    private final Set<Outline> outlines = new HashSet<>();
    private long sent;

    PaperEffects(Server server, int perViewerPerTick, int totalPerTick) {
        this.server = server;
        this.audience = new ParticleViewers(server);
        this.budget = new Budget(perViewerPerTick, totalPerTick);
    }

    void attachLink(LinkVfxBridge link) { this.link = link; }

    ParticleViewers audience() { return audience; }

    long sent() { return sent; }

    long skipped() { return budget.skipped(); }

    static Vec3 ringOffset(int index) { return RING[index]; }

    void shape(ParticleShape shape, Location at) {
        if (!budget.enabled() || !audience.any()) return;
        var world = at.getWorld();
        var center = point(at);
        int tick = server.getCurrentTick();
        var viewers = new Audience<Player>();
        for (var candidate : audience.candidates(world, at.getX()-RANGE, at.getX()+RANGE)) {
            var delta = candidate.position().subtract(center);
            int stride = distanceStride(delta.dot(delta));
            if (stride == 0) continue;
            var player = candidate.player();
            stride = budget.reserveRing(tick, player.getUniqueId(), stride);
            if (stride==0) continue;
            if (link==LinkVfxBridge.NONE) viewers.add(player,stride);
            else link.burst(player,at,shape.primary,shape.accent,.85f,RING_POINTS/stride);
        }
        if (viewers.ends.isEmpty()) return;
        var main = new Particle.DustOptions(Color.fromRGB(shape.primary), 1.35f);
        var accent = new Particle.DustOptions(Color.fromRGB(shape.accent), 1.5f);
        for (int i = 0; i < RING_POINTS; i++) {
            var recipients = viewers.sampleAt(i);
            if (recipients.isEmpty()) continue;
            var p = center.add(shape.sample(i, tick));
            world.spawnParticle(Particle.DUST, recipients, null, p.x(), p.y(), p.z(),
                    1, 0, 0, 0, 0, i % 3 == 0 ? accent : main, true);
            sent += recipients.size();
        }
    }

    void guardRing(UUID anchor) {
        if (!budget.enabled() || !audience.any()) return;
        if (!(server.getEntity(anchor) instanceof LivingEntity entity) || !entity.isValid() || entity.isDead()) return;
        ring(entity.getLocation(), .6);
    }

    void groundRing(World world, Vec3 point) {
        if (budget.enabled() && audience.any()) ring(new Location(world, point.x(), point.y(), point.z()), .08);
    }

    private void ring(Location center, double height) {
        draw(center, height, RING, 1, 1, BLUE, null, null);
    }

    static Vec3 boundaryUnit(boolean box, int index) {
        return (box ? UNIT_BOX : UNIT_CIRCLE)[index];
    }

    private static final Particle.DustOptions WARNING = new Particle.DustOptions(Color.fromRGB(255, 63, 18), 1.5f);

    static Vec3 sectorOffset(AreaShape.Sector sector, Vec3 direction, int index) {
        double half = Math.toRadians(sector.angleDegrees() / 2);
        double forward = Math.atan2(direction.z(), direction.x());
        int side = RING_POINTS / 4;
        double angle = forward + half * Math.clamp((index - 2.0 * side) / side, -1, 1);
        double scale = Math.min(1, (double) Math.min(index, RING_POINTS - index) / side);
        return new Vec3(Math.cos(angle) * scale, 0, Math.sin(angle) * scale);
    }

    CombatWorld.AreaVisual outline(Location center, LivingEntity anchor, AreaShape shape, Vec3 direction,
                                    int ticks, boolean hostile, boolean zone) {
        var projection = LinkVfxBridge.Projection.of(shape, direction, zone);
        if (!budget.enabled() || projection == null) return null;
        var offsets = shape instanceof AreaShape.Box ? UNIT_BOX : UNIT_CIRCLE;
        if (shape instanceof AreaShape.Sector sector) {
            offsets = new Vec3[RING_POINTS];
            for (int i = 0; i < offsets.length; i++) offsets[i] = sectorOffset(sector, direction, i);
        }
        var outline = new Outline(center, anchor, offsets, projection, ticks, hostile, zone);
        outlines.add(outline);
        return outline;
    }

    void tick() {
        for (var outline : outlines) outline.update(false);
    }

    private final class Outline implements CombatWorld.AreaVisual {
        final Location origin;
        final LivingEntity anchor;
        final Vec3[] offsets;
        final LinkVfxBridge.Projection projection;
        final int start = server.getCurrentTick(), duration;
        final boolean hostile, zone;
        final Map<UUID, LinkVfxBridge.Mark> marks = new HashMap<>();
        final Set<UUID> nearby = new HashSet<>();
        Location decalOrigin;
        int lastDraw = start - 3;

        Outline(Location origin, LivingEntity anchor, Vec3[] offsets, LinkVfxBridge.Projection projection,
                int duration, boolean hostile, boolean zone) {
            this.origin = origin;
            this.anchor = anchor;
            this.offsets = offsets;
            this.projection = projection;
            this.duration = duration;
            this.hostile = hostile;
            this.zone = zone;
        }

        @Override public void refresh() { update(true); }

        void update(boolean refresh) {
            int now = server.getCurrentTick();
            if (now - start >= duration) return;
            if (!refresh && lastDraw == now) return;
            nearby.clear();
            var center = anchor == null ? origin : anchor.getBoundingBox().getCenter().toLocation(anchor.getWorld());
            decalOrigin = anchor == null ? center : center.clone().subtract(anchor.getLocation());
            double x = offsets == UNIT_BOX ? projection.width() / 2 : projection.radius();
            double z = offsets == UNIT_BOX ? projection.depth() / 2 : projection.radius();
            if (refresh || now - lastDraw >= 3) lastDraw = now;
            draw(center, zone ? (anchor == null ? .08 : 0) : .12, offsets, x, z,
                    hostile ? WARNING : BLUE, this, null);
            marks.entrySet().removeIf(entry -> {
                if (nearby.contains(entry.getKey())) return false;
                entry.getValue().cancel();
                return true;
            });
        }

        void reconcile(Player player, int now) {
            var id = player.getUniqueId();
            nearby.add(id);
            var before = marks.get(id);
            // An entity-relative effect is invisible until the client tracks the anchor.
            if (anchor != null && anchor != player && !anchor.isTrackedBy(player)) {
                if (before != null) marks.remove(id).cancel();
                return;
            }
            var mark = link.reconcile(before, player, decalOrigin, projection, hostile, duration, now - start,
                    anchor == null ? -1 : anchor.getEntityId());
            if (mark == null) {
                marks.remove(id);
                return;
            }
            marks.put(id, mark);
        }

        @Override public void close() {
            outlines.remove(this);
            marks.values().forEach(LinkVfxBridge.Mark::cancel);
            marks.clear();
        }
    }

    void impact(Location center, AreaShape shape, Vec3 direction, ParticleShape palette) {
        if (!budget.enabled() || !audience.any()) return;
        var projection = LinkVfxBridge.Projection.of(shape, direction, false);
        if (projection == null) return;
        draw(center, .65, RING, 1, 1, new Particle.DustOptions(Color.fromRGB(palette.primary), 1.4f),
                null, new Impact(projection, palette));
    }

    private record Impact(LinkVfxBridge.Projection projection, ParticleShape palette) {}

    private void draw(Location center, double height, Vec3[] offsets, double halfX, double halfZ,
                      Particle.DustOptions tint, Outline outline, Impact impact) {
        var world = center.getWorld();
        double padding = offsets == RING ? 0 : Math.max(halfX, halfZ);
        double radius = RANGE + padding;
        var nearby = audience.candidates(world, center.getX() - radius, center.getX() + radius);
        if (nearby.isEmpty()) return;
        int tick = server.getCurrentTick();
        var viewers = new Audience<Player>();
        for (var candidate : nearby) {
            var viewer = candidate.position();
            var player = candidate.player();
            double dx = viewer.x() - center.getX(), dy = viewer.y() - center.getY(), dz = viewer.z() - center.getZ();
            int stride = offsets == RING ? distanceStride(dx * dx + dy * dy + dz * dz)
                    : boundaryStride(dx, dy - height, dz, offsets == UNIT_BOX, halfX, halfZ);
            if (stride == 0) continue;
            if (outline != null) {
                if (link != LinkVfxBridge.NONE) {
                    outline.reconcile(player,tick);
                    continue;
                }
                if (tick != outline.lastDraw) continue;
            }
            if (impact != null) link.impact(player, center, impact.projection, impact.palette.primary,
                    impact.palette.accent, stride == 1);
            stride = budget.reserveRing(tick, player.getUniqueId(), stride);
            if (stride == 0) continue;
            if (link != LinkVfxBridge.NONE) {
                int main = impact == null ? 0x40a1ff : impact.palette.primary;
                int accent = impact == null ? 0xe0f7ff : impact.palette.accent;
                link.burst(player, center, main, accent, impact == null ? .55f : 1.3f,
                        (impact == null ? RING_POINTS : 160) / stride);
                continue;
            }
            viewers.add(player, stride);
        }
        if (viewers.ends.isEmpty()) return;

        for (int i = 0; i < RING_POINTS; i++) {
            var recipients = viewers.sampleAt(i);
            if (recipients.isEmpty()) continue;
            var offset = offsets[i];
            var color = i % (RING_POINTS / 4) == 0 ? WHITE : tint;
            double x = center.getX() + offset.x() * halfX, z = center.getZ() + offset.z() * halfZ;
            double y = center.getY() + height;
            if (outline != null) y = visibleHeight(world, x, y, z);
            world.spawnParticle(Particle.DUST, recipients, null, x, y, z, 1, 0, 0, 0, 0, color, true);
            sent += recipients.size();
        }
    }

    // Raise buried dots on steps without loading chunks or projecting onto distant ceilings.
    private static double visibleHeight(World world, double x, double y, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), by = (int) Math.floor(y);
        if (!world.isChunkLoaded(bx >> 4, bz >> 4) || by < world.getMinHeight()) return y;
        for (int i = by; i <= by + 2 && i < world.getMaxHeight(); i++) {
            var block = world.getBlockAt(bx, i, bz);
            if (block.isPassable()) break;
            y = Math.max(y, block.getBoundingBox().getMaxY() + .12);
        }
        return y;
    }

    static int boundaryStride(double x, double y, double z, boolean box, double halfX, double halfZ) {
        double horizontal;
        if (box) {
            double dx = Math.abs(x) - halfX, dz = Math.abs(z) - halfZ;
            horizontal = dx <= 0 && dz <= 0 ? Math.max(dx, dz) : Math.hypot(Math.max(0, dx), Math.max(0, dz));
        } else horizontal = Math.hypot(x, z) - halfX;
        return distanceStride(horizontal * horizontal + y * y);
    }

    void lightning(UUID from, UUID target) {
        if (!budget.enabled() || !audience.any()) return;
        if (!(server.getEntity(from) instanceof LivingEntity source) || !source.isValid() || source.isDead()
                || !(server.getEntity(target) instanceof LivingEntity victim) || !victim.isValid() || victim.isDead()
                || source.getWorld() != victim.getWorld()) return;
        lightning(source, point(victim.getLocation().add(0, victim.getHeight() * .6, 0)));
    }

    void lightning(LivingEntity source, Vec3 destination) {
        if (!budget.enabled() || !audience.any()) return;
        Location start = source.getEyeLocation();
        Vec3 eye = source instanceof Player ? point(start) : null;
        if (eye != null) {
            double yaw = Math.toRadians(start.getYaw());
            start.add(-Math.cos(yaw) * .36, -.42, -Math.sin(yaw) * .36);
        }
        line(source.getWorld(), point(start), destination, eye, true);
    }

    @Override public boolean objectParticle(Location at, String key, int range) {
        if (!budget.enabled() || !audience.any()) return false;
        var name = org.bukkit.NamespacedKey.fromString(key);
        var particle = name == null ? null : org.bukkit.Registry.PARTICLE_TYPE.get(name);
        if (particle == null || particle.getDataType() != Void.class) return false;
        var recipients = new ArrayList<Player>();
        var center = point(at);
        var tick = server.getCurrentTick();
        for (var candidate : audience.candidates(at.getWorld(), at.getX() - range, at.getX() + range)) {
            var delta = candidate.position().subtract(center);
            if (delta.dot(delta) <= (double) range * range
                    && budget.reserve(tick, candidate.player().getUniqueId(), 0, 1) != 0)
                recipients.add(candidate.player());
        }
        if (recipients.isEmpty()) return false;
        at.getWorld().spawnParticle(particle, recipients, null, at.getX(), at.getY(), at.getZ(),
                1, 0, 0, 0, 0, null, true);
        sent += recipients.size();
        return true;
    }

    void trail(UUID owner, Vec3 from, Vec3 to) {
        if (!budget.enabled() || !audience.any()) return;
        var entity = server.getEntity(owner);
        if (entity == null) return;
        Vec3 eye = entity instanceof Player player ? point(player.getEyeLocation()) : null;
        line(entity.getWorld(), from, to, eye, false);
    }

    private static Vec3 point(Location location) {
        return new Vec3(location.getX(), location.getY(), location.getZ());
    }

    static Vec3 visibleStart(Vec3 from, Vec3 to, Vec3 eye) {
        Vec3 delta = to.subtract(from);
        double squared = delta.dot(delta);
        if (squared > MAX_LENGTH * MAX_LENGTH) return null;
        if (eye == null || squared == 0) return from;
        Vec3 offset = from.subtract(eye);
        double radiusSquared = offset.dot(offset);
        if (radiusSquared >= 1) return from;
        double projection = offset.dot(delta);
        double t = (Math.sqrt(projection * projection + squared * (1 - radiusSquared)) - projection) / squared;
        return t >= 1 ? to : from.add(delta.multiply(t));
    }

    private void line(World world, Vec3 from, Vec3 to, Vec3 eye, boolean lightning) {
        from = visibleStart(from, to, eye);
        if (from == null) return;
        Vec3 delta = to.subtract(from);
        double length = delta.length();
        int steps = length == 0 ? 0 : lightning
                ? Math.clamp((int) Math.ceil(length * 4), 2, 64)
                : Math.clamp((int) Math.ceil(length * 3), 1, 48);
        var nearby = audience.candidates(world, Math.min(from.x(), to.x()) - RANGE,
                Math.max(from.x(), to.x()) + RANGE);
        if (nearby.isEmpty()) return;
        int tick = server.getCurrentTick();
        var viewers = new Audience<Player>();
        for (var candidate : nearby) {
            var player = candidate.player();
            int stride = stride(from, delta, candidate.position());
            if (stride == 0) continue;
            viewers.add(player, budget.reserve(tick, player.getUniqueId(), steps, stride));
        }
        if (viewers.ends.isEmpty()) return;

        for (int i = 0; i <= steps; i++) {
            var recipients = viewers.at(i, steps);
            if (recipients.isEmpty()) continue;
            Vec3 position = i == 0 ? from : i == steps ? to : from.add(delta.multiply((double) i / steps));
            if (lightning && i > 0 && i < steps) {
                var rng = ThreadLocalRandom.current();
                position = position.add(new Vec3(rng.nextDouble(-.16, .16), rng.nextDouble(-.16, .16),
                        rng.nextDouble(-.16, .16)));
            }
            world.spawnParticle(Particle.ELECTRIC_SPARK, recipients, null, position.x(), position.y(), position.z(),
                    1, 0, 0, 0, 0, null, true);
            sent += recipients.size();
        }
    }

    static int stride(Vec3 from, Vec3 delta, Vec3 viewer) {
        Vec3 offset = viewer.subtract(from);
        double lengthSquared = delta.dot(delta);
        double t = lengthSquared == 0 ? 0 : Math.clamp(offset.dot(delta) / lengthSquared, 0, 1);
        Vec3 separation = offset.subtract(delta.multiply(t));
        return distanceStride(separation.dot(separation));
    }

    static int distanceStride(double d2) {
        return d2 <= 16 * 16 ? 1 : d2 <= 32 * 32 ? 2 : d2 <= RANGE * RANGE ? 4 : 0;
    }

    static final class Audience<T> {
        private final List<T> full = new ArrayList<>();
        private final List<T> half = new ArrayList<>();
        private final List<T> quarter = new ArrayList<>();
        private final List<T> ends = new ArrayList<>();

        void add(T viewer, int stride) {
            if (stride == 0) return;
            if (stride == 1) full.add(viewer);
            if (stride <= 2) half.add(viewer);
            if (stride <= 4) quarter.add(viewer);
            ends.add(viewer);
        }

        List<T> at(int index, int steps) {
            if (index == 0 || index == steps) return ends;
            return sampleAt(index);
        }

        List<T> sampleAt(int index) {
            return index % 4 == 0 ? quarter : index % 2 == 0 ? half : full;
        }
    }

    static final class Budget {
        private final int perViewer, total;
        private final Map<UUID, Integer> spent = new HashMap<>();
        private int tick, used;
        private long skipped;

        Budget(int perViewer, int total) {
            if (perViewer < 0 || total < 0) throw new IllegalArgumentException("粒子预算不能为负数");
            this.perViewer = perViewer;
            this.total = total;
        }

        boolean enabled() { return perViewer > 0 && total > 0; }
        long skipped() { return skipped; }

        int reserve(int now, UUID actor, int steps, int stride) {
            return reserve(now, actor, steps, stride, false);
        }

        int reserveRing(int now, UUID actor, int stride) {
            return reserve(now, actor, RING_POINTS, stride, true);
        }

        private int reserve(int now, UUID actor, int steps, int stride, boolean ring) {
            if (tick != now) {
                spent.clear();
                used = 0;
                tick = now;
            }
            int previous = spent.getOrDefault(actor, 0);
            int remaining = Math.min(perViewer - previous, total - used);
            int requested = ring ? steps / stride : 1 + Math.ceilDiv(steps, stride);
            int count = requested;
            while (count > remaining && stride < 4) {
                stride *= 2;
                count = ring ? steps / stride : 1 + Math.ceilDiv(steps, stride);
            }
            if (count > remaining && !ring) {
                stride = 8;
                count = Math.min(2, steps + 1);
            }
            if (count > remaining) {
                skipped += requested;
                return 0;
            }
            skipped += requested - count;
            spent.put(actor, previous + count);
            used += count;
            return stride;
        }
    }
}
