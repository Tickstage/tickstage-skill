package dev.tickstage.skill.core.projectile;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Single-threaded, driven by the host at 20 ticks per second. */
public final class ProjectileEngine implements AutoCloseable {
    private final ProjectileWorld world;
    private final Map<Long, Flight> flights = new LinkedHashMap<>();
    private long lastId;
    private boolean closed;
    private boolean ticking;

    public ProjectileEngine(ProjectileWorld world) {
        this.world = Objects.requireNonNull(world);
    }

    /** Target may be null. Each hit receives the current owner and the actor contacted. */
    public long launch(UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
                       BiConsumer<UUID, UUID> onHit) {
        if (closed) throw new IllegalStateException("Projectile engine closed");
        Flight flight = new Flight(++lastId, owner, target, origin, direction, spec, onHit);
        flights.put(flight.id, flight);
        return flight.id;
    }

    public int size() { return flights.size(); }

    public Optional<ProjectileState> state(long id) {
        Flight f = flights.get(id);
        if (f == null) return Optional.empty();
        return Optional.of(new ProjectileState(id, f.owner, f.target, f.position, f.direction, f.age, f.distance));
    }

    /** Redirect towards the previous owner, preserving age, travelled distance and hit history. */
    public boolean reflect(long id, UUID newOwner, Vec3 direction) {
        Flight f = flights.get(id);
        if (f == null) return false;
        Objects.requireNonNull(newOwner);
        f.direction = direction.normalize();
        f.target = f.owner;
        f.owner = newOwner;
        f.updateExcluded();
        f.revision++;
        return true;
    }

    public boolean cancel(long id) { return flights.remove(id) != null; }

    public void forget(UUID owner) {
        flights.values().removeIf(f -> f.owner.equals(owner));
    }

    @Override
    public void close() {
        closed = true;
        flights.clear();
    }

    public void tick() {
        if (closed || ticking || flights.isEmpty()) return;
        ticking = true;
        try {
            // Callbacks can cancel peers or launch new flights, which start next tick.
            for (Flight f : flights.values().toArray(Flight[]::new)) {
                if (!flights.containsKey(f.id)) continue;
                f.age++;
                try {
                    f.advance(f.revision);
                } catch (RuntimeException error) {
                    cancel(f.id);
                    f.report(error);
                }
                if (f.age >= f.spec.lifetimeTicks() || f.distance >= f.spec.range()) cancel(f.id);
            }
        } finally {
            ticking = false;
        }
    }

    private final class Flight {
        final long id;
        final ProjectileSpec spec;
        final BiConsumer<UUID, UUID> onHit;
        final Set<UUID> hits = new HashSet<>();
        Set<UUID> excluded;
        UUID owner, target;
        Vec3 position, direction;
        int age, revision;
        double distance, roundingError;

        Flight(long id, UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
               BiConsumer<UUID, UUID> onHit) {
            this.id = id;
            this.owner = Objects.requireNonNull(owner);
            this.target = target;
            this.position = Objects.requireNonNull(origin);
            this.direction = direction.normalize();
            this.spec = Objects.requireNonNull(spec);
            this.onHit = Objects.requireNonNull(onHit);
            this.excluded = Set.of(owner);
        }

        void updateExcluded() {
            var actors = new HashSet<>(hits);
            actors.add(owner);
            excluded = Set.copyOf(actors);
        }

        boolean current(int version) {
            return version == revision && flights.containsKey(id);
        }

        void report(RuntimeException error) {
            try {
                world.onProjectileError(owner, id, error);
            } catch (RuntimeException ignored) {
                // Diagnostics must not interrupt unrelated flights.
            }
        }

        void advance(int version) {
            boolean alive = world.active(owner);
            if (!current(version)) return;
            if (!alive) {
                cancel(id);
                return;
            }
            if (target != null && spec.turnDegreesPerTick() > 0) {
                var aim = world.position(target);
                if (!current(version)) return;
                if (aim.isPresent())
                    direction = direction.turnTowards(aim.get().subtract(position), spec.turnDegreesPerTick());
            }

            // Compensate accumulated roundoff so e.g. ten 0.1-block steps reach one block.
            double stride = spec.speed() / 20 - roundingError;
            double endDistance = Math.min(spec.range(), distance + stride);
            roundingError = (endDistance - distance) - stride;
            Vec3 end = position.add(direction.multiply(endDistance - distance));
            while (current(version) && distance < endDistance) {
                Collision contact = world.trace(owner, position, end, spec.radius(), excluded).orElse(null);
                if (!current(version)) return;
                Vec3 from = position;
                if (contact == null || contact.fraction() == 1) {
                    position = end;
                    distance = endDistance;
                } else {
                    double step = (endDistance - distance) * contact.fraction();
                    position = position.add(direction.multiply(step));
                    distance += step;
                }
                try {
                    world.trail(owner, from, position);
                } catch (RuntimeException error) {
                    report(error);
                }
                if (!current(version) || contact == null) return;
                UUID actor = contact.target();
                if (actor == null || excluded.contains(actor)) {
                    cancel(id);
                    return;
                }
                hits.add(actor);
                onHit.accept(owner, actor);
                if (!current(version)) return;
                if (hits.size() > spec.pierce()) {
                    cancel(id);
                    return;
                }
                updateExcluded();
            }
        }
    }
}
