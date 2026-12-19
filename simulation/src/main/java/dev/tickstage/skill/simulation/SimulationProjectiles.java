package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Projectiles sweep an axis-aligned box against actor bounds and solid obstacles. */
public final class SimulationProjectiles implements ProjectileWorld {
    public record Trail(long tick, UUID owner, Vec3 from, Vec3 to) {}

    private final SkillSimulation simulation;
    private final List<Aabb> obstacles = new ArrayList<>();
    private final List<Trail> trails = new ArrayList<>();

    public SimulationProjectiles(SkillSimulation simulation) {
        this.simulation = Objects.requireNonNull(simulation);
    }

    public void addObstacle(Aabb box) { obstacles.add(Objects.requireNonNull(box)); }
    public void clearObstacles() { obstacles.clear(); }
    int trailCount() { return trails.size(); }
    public List<Trail> trails() { return List.copyOf(trails); }

    /** Only the nearest collision counts. Hitting a wall cannot select terrain behind it. */
    Optional<Vec3> surface(Vec3 from, Vec3 to) {
        if (to.y() >= from.y()) return Optional.empty();
        double first = Double.POSITIVE_INFINITY;
        Vec3 hit = null;
        Vec3 delta = to.subtract(from);
        for (var box : obstacles) {
            var contact = box.intersect(from, to);
            if (contact.isEmpty() || contact.getAsDouble() > first) continue;
            double fraction = contact.getAsDouble();
            Vec3 location = from.add(delta.multiply(fraction));
            boolean top = fraction > 0 && Math.abs(location.y() - box.max().y()) < 1e-8;
            if (!top) hit = null;
            else if (fraction < first) hit = new Vec3(location.x(), box.max().y(), location.z());
            first = fraction;
        }
        return Optional.ofNullable(hit);
    }

    boolean hasObstacles() { return !obstacles.isEmpty(); }

    boolean clearLine(Vec3 from, Vec3 to) {
        if (from.equals(to)) return true;
        for (Aabb obstacle : obstacles) {
            if (obstacle.intersect(from, to).isPresent()) return false;
        }
        return true;
    }

    @Override
    public boolean active(UUID actor) { return simulation.active(actor); }

    @Override
    public Optional<Aim> aim(UUID actor) {
        return active(actor) ? Optional.of(new Aim(simulation.point(actor), simulation.facing(actor))) : Optional.empty();
    }

    @Override
    public Optional<Vec3> position(UUID actor) {
        return active(actor) ? Optional.of(simulation.point(actor)) : Optional.empty();
    }

    @Override public double terrainFraction(UUID owner, Vec3 from, Vec3 to, double radius) {
        if (!Double.isFinite(radius) || radius < 0) throw new IllegalArgumentException("Invalid radius");
        double first = Double.POSITIVE_INFINITY;
        for (var box : obstacles) {
            first = Math.min(first, box.expand(radius).intersect(from, to).orElse(Double.POSITIVE_INFINITY));
            if (first == 0) break;
        }
        return first;
    }

    @Override
    public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        if (!Double.isFinite(radius) || radius < 0) throw new IllegalArgumentException("Invalid radius");
        class FirstContact {
            Collision best;

            void offer(UUID id, Vec3 point) {
                if (excluded.contains(id)) return;
                var contact = simulation.projectileBounds(id, point).expand(radius).intersect(from, to);
                if (contact.isEmpty()) return;
                double fraction = contact.getAsDouble();
                if (best != null && fraction > best.fraction()) return;
                // Terrain wins equal distances, then actor spawn order.
                if (best != null && fraction == best.fraction()
                        && (best.target() == null || id.compareTo(best.target()) >= 0)) return;
                best = Collision.hit(fraction, id);
            }
        }
        var first = new FirstContact();
        for (Aabb box : obstacles) {
            var contact = box.expand(radius).intersect(from, to);
            if (contact.isPresent() && (first.best == null || contact.getAsDouble() < first.best.fraction()))
                first.best = Collision.block(contact.getAsDouble());
        }
        simulation.visitEnemies(owner, from, to, radius + simulation.maxHalfWidth(), first::offer);
        return Optional.ofNullable(first.best);
    }

    @Override
    public void trail(UUID owner, Vec3 from, Vec3 to) {
        trails.add(new Trail(simulation.engine().currentTick(), owner, from, to));
    }

    @Override
    public void onProjectileError(UUID owner, long id, RuntimeException error) {
        simulation.onError(owner, "projectile:" + id, error);
    }
}
