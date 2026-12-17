package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Projectiles sweep an axis-aligned box against point actors and solid obstacles. */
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
    public List<Trail> trails() { return List.copyOf(trails); }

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
    public Optional<Vec3> position(UUID actor) {
        return active(actor) ? Optional.of(simulation.point(actor)) : Optional.empty();
    }

    @Override
    public Optional<Collision> trace(UUID owner, Vec3 from, Vec3 to, double radius, Set<UUID> excluded) {
        Collision best = null;
        for (Aabb box : obstacles) {
            var contact = box.expand(radius).intersect(from, to);
            if (contact.isPresent() && (best == null || contact.getAsDouble() < best.fraction()))
                best = Collision.block(contact.getAsDouble());
        }
        for (UUID id : simulation.actorIds()) {
            if (excluded.contains(id) || !simulation.enemies(owner, id)) continue;
            Vec3 point = simulation.point(id);
            var contact = new Aabb(point, point).expand(radius).intersect(from, to);
            if (contact.isEmpty()) continue;
            double fraction = contact.getAsDouble();
            if (best != null && fraction > best.fraction()) continue;
            // Terrain wins equal distances, then actor spawn order.
            if (best != null && fraction == best.fraction()
                    && (best.target() == null || id.compareTo(best.target()) >= 0)) continue;
            best = Collision.hit(fraction, id);
        }
        return Optional.ofNullable(best);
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
