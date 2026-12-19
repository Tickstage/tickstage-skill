package dev.tickstage.skill.paper;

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
    private long sent;

    PaperEffects(Server server, int perViewerPerTick, int totalPerTick) {
        this.server = server;
        this.audience = new ParticleViewers(server);
        this.budget = new Budget(perViewerPerTick, totalPerTick);
    }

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
            if (stride > 0) viewers.add(candidate.player(), budget.reserveRing(tick, candidate.player().getUniqueId(), stride));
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
        draw(center, height, RING, 1, 1);
    }

    static Vec3 boundaryUnit(boolean box, int index) {
        return (box ? UNIT_BOX : UNIT_CIRCLE)[index];
    }

    void boundary(Location center, double height, AreaShape shape) {
        if (!budget.enabled() || !audience.any()) return;
        switch (shape) {
            case AreaShape.Box box -> draw(center, height, UNIT_BOX, box.width() / 2, box.depth() / 2);
            case AreaShape.Sphere sphere -> draw(center, height, UNIT_CIRCLE, sphere.radius(), sphere.radius());
            case AreaShape.Cylinder cylinder -> draw(center, height, UNIT_CIRCLE, cylinder.radius(), cylinder.radius());
            default -> throw new IllegalArgumentException("Unsupported zone shape");
        }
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

    void warning(Location center, AreaShape shape, Vec3 direction) {
        if (!budget.enabled() || !audience.any()) return;
        if (shape instanceof AreaShape.Cylinder cylinder) {
            draw(center, .12, UNIT_CIRCLE, cylinder.radius(), cylinder.radius(), WARNING);
        } else if (shape instanceof AreaShape.Sector sector) {
            var offsets = new Vec3[RING_POINTS];
            for (int i = 0; i < offsets.length; i++) offsets[i] = sectorOffset(sector, direction, i);
            draw(center, .12, offsets, sector.radius(), sector.radius(), WARNING);
        }
    }

    private void draw(Location center, double height, Vec3[] offsets, double halfX, double halfZ) {
        draw(center, height, offsets, halfX, halfZ, BLUE);
    }

    private void draw(Location center, double height, Vec3[] offsets, double halfX, double halfZ, Particle.DustOptions tint) {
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
            if (stride != 0) viewers.add(player, budget.reserveRing(tick, player.getUniqueId(), stride));
        }
        if (viewers.ends.isEmpty()) return;

        for (int i = 0; i < RING_POINTS; i++) {
            var recipients = viewers.sampleAt(i);
            if (recipients.isEmpty()) continue;
            var offset = offsets[i];
            var color = i % (RING_POINTS / 4) == 0 ? WHITE : tint;
            world.spawnParticle(Particle.DUST, recipients, null, center.getX() + offset.x() * halfX, center.getY() + height,
                    center.getZ() + offset.z() * halfZ, 1, 0, 0, 0, 0, color, true);
            sent += recipients.size();
        }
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
