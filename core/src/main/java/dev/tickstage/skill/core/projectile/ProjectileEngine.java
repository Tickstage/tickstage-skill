package dev.tickstage.skill.core.projectile;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class ProjectileEngine implements AutoCloseable {
    @FunctionalInterface
    public interface Impact {
        void hit(UUID owner, UUID victim, Vec3 position, java.util.function.BooleanSupplier current);
    }

    public enum Contact { HIT, BLOCK, REFLECT }

    private final ProjectileWorld world;
    private final Function<UUID, Contact> defense;
    private final Map<Long, Flight> flights = new LinkedHashMap<>();
    private final Map<UUID, Flight> byOwner = new HashMap<>();
    private Flight[] snapshot = new Flight[0];
    private long lastId;
    private boolean closed;
    private boolean ticking;

    public ProjectileEngine(ProjectileWorld world) {
        this(world, actor -> Contact.HIT);
    }

    public ProjectileEngine(ProjectileWorld world, Function<UUID, Contact> defense) {
        this.world = Objects.requireNonNull(world);
        this.defense = Objects.requireNonNull(defense);
    }

    public long launch(UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
                       BiConsumer<UUID, UUID> onHit) {
        return launch(owner, target, origin, direction, spec, onHit, 0);
    }

    public long launch(UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
                       BiConsumer<UUID, UUID> onHit, long castId) {
        return launch(owner, target, origin, direction, spec, onHit, castId, null);
    }

    public long launch(UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
                       BiConsumer<UUID, UUID> onHit, long castId, String skill) {
        Objects.requireNonNull(onHit);
        return launch(owner, target, origin, direction, spec, (source, victim, pos, current) -> onHit.accept(source, victim),
                castId, skill, null, null, null);
    }

    public long launch(UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
                       Impact onHit, long castId, String skill,
                       java.util.function.BooleanSupplier live, java.util.function.Predicate<UUID> players, Runnable cleanup) {
        if (castId < 0) throw new IllegalArgumentException("Negative cast ID");
        if (closed) throw new IllegalStateException("Projectile engine closed");
        Flight flight = new Flight(++lastId, owner, target, origin, direction, spec, onHit, castId, skill);
        flight.cleanup = cleanup;
        flight.live = live;
        flight.players = players;
        flights.put(flight.id, flight);
        index(flight);
        return flight.id;
    }

    /** Seed a parabola through the locked point. Each tick still sweeps the full travelled segment. */
    public void arc(long id, Vec3 target) {
        Flight f = flights.get(id);
        if (f == null || f.age != 0 || f.spec.arcHeight() <= 0) throw new IllegalArgumentException("Not a new arc");
        f.arc = new Arc(f.position, target.subtract(f.position), f.spec);
    }

    private record Arc(Vec3 start, Vec3 delta, int ticks, double height) {
        Arc(Vec3 start, Vec3 delta, ProjectileSpec spec) {
            this(start, delta, Math.max(2, (int) Math.ceil(20 * delta.length() / spec.speed())), spec.arcHeight());
        }
        Vec3 at(int tick) {
            double t = tick / (double) ticks;
            return start.add(delta.multiply(t)).add(new Vec3(0, 4 * height * t * (1 - t), 0));
        }
    }

    public int size() { return flights.size(); }

    public Optional<ProjectileState> state(long id) {
        Flight f = flights.get(id);
        if (f == null) return Optional.empty();
        return Optional.of(new ProjectileState(id, f.owner, f.target, f.position, f.direction, f.age, f.distance));
    }

    public boolean reflect(long id, UUID newOwner, Vec3 direction) {
        Flight f = flights.get(id);
        if (f == null) return false;
        Objects.requireNonNull(newOwner);
        f.direction = direction.normalize();
        f.arc = null;
        f.target = f.owner;
        if (!newOwner.equals(f.owner)) {
            f.release();
            f.live = null;
            f.players = null;
            unindex(f);
            f.owner = newOwner;
            f.castId = 0;
            index(f);
        }
        f.updateExcluded();
        f.revision++;
        return true;
    }

    private void index(Flight flight) {
        Flight next = byOwner.put(flight.owner, flight);
        flight.next = next;
        if (next != null) next.previous = flight;
    }

    private void unindex(Flight flight) {
        if (flight.previous != null) flight.previous.next = flight.next;
        else if (flight.next == null) byOwner.remove(flight.owner);
        else byOwner.put(flight.owner, flight.next);
        if (flight.next != null) flight.next.previous = flight.previous;
        flight.previous = flight.next = null;
    }

    public boolean cancel(long id) {
        var removed = flights.remove(id);
        if (removed == null) return false;
        unindex(removed);
        removed.cancelled = true;
        removed.release();
        return true;
    }

    public int countCast(UUID owner, long castId) {
        if (castId <= 0) return 0;
        int count = 0;
        for (Flight f = byOwner.get(owner); f != null; f = f.next)
            if (f.castId == castId) count++;
        return count;
    }

    public int clearCast(UUID owner, long castId) {
        if (castId <= 0) return 0;
        int count = 0;
        for (Flight f = byOwner.get(owner); f != null; ) {
            Flight next = f.next;
            if (f.castId == castId && cancel(f.id)) count++;
            f = next;
        }
        return count;
    }

    public int clearSkills(Set<String> ids) {
        int removed = 0;
        for (var it = flights.values().iterator(); it.hasNext(); ) {
            var flight = it.next();
            if (flight.skill == null || !ids.contains(flight.skill)) continue;
            it.remove();
            unindex(flight);
            flight.cancelled = true;
            flight.release();
            removed++;
        }
        return removed;
    }

    public int clearOwned(UUID owner) {
        Flight flight = byOwner.remove(owner);
        int count = 0;
        while (flight != null) {
            flights.remove(flight.id);
            flight.cancelled = true;
            flight.release();
            flight = flight.next;
            count++;
        }
        return count;
    }

    public void forget(UUID owner) { clearOwned(owner); }

    @Override
    public void close() {
        closed = true;
        flights.values().forEach(Flight::release);
        flights.clear();
        byOwner.clear();
        snapshot = null;
    }

    public void tick() {
        if (closed || ticking || flights.isEmpty()) return;
        int count = flights.size();
        if (snapshot.length < count) snapshot = new Flight[Math.max(count, snapshot.length * 2)];
        var batch = flights.values().toArray(snapshot);
        ticking = true;
        try {
            for (int i = 0; i < count && !closed; i++) {
                Flight f = batch[i];
                if (f.cancelled) continue;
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
            Arrays.fill(batch, 0, count, null);
            ticking = false;
        }
    }

    private final class Flight {
        final long id;
        long castId;
        final String skill;
        final ProjectileSpec spec;
        final Impact onHit;
        Runnable cleanup;
        final Set<UUID> hits = new HashSet<>();
        Set<UUID> excluded;
        UUID owner, target;
        Flight previous, next;
        Vec3 position, direction;
        Arc arc;
        int age, revision;
        boolean cancelled, reflectedByDefense;
        java.util.function.BooleanSupplier live;
        java.util.function.Predicate<UUID> players;
        double distance, roundingError;

        Flight(long id, UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
               Impact onHit, long castId, String skill) {
            this.skill = skill;
            this.id = id;
            this.castId = castId;
            this.owner = Objects.requireNonNull(owner);
            this.target = target;
            this.position = Objects.requireNonNull(origin);
            this.direction = direction.normalize();
            this.spec = Objects.requireNonNull(spec);
            this.onHit = Objects.requireNonNull(onHit);
            this.excluded = Set.of(owner);
        }

        void release() {
            if (cleanup != null) cleanup.run();
            cleanup = null;
        }

        void updateExcluded() {
            var actors = new HashSet<>(hits);
            actors.add(owner);
            excluded = Set.copyOf(actors);
        }

        boolean current(int version) {
            return !closed && !cancelled && version == revision;
        }

        void report(RuntimeException error) {
            try {
                world.onProjectileError(owner, id, error);
            } catch (RuntimeException ignored) {
            }
        }

        void returnToOwner(UUID defender, int version) {
            if (reflectedByDefense) {
                cancel(id);
                return;
            }
            boolean valid = world.active(owner);
            if (!current(version)) return;
            if (!valid) {
                cancel(id);
                return;
            }
            Vec3 destination = world.position(owner).orElse(null);
            if (!current(version)) return;
            Vec3 offset = destination == null ? null : destination.subtract(position);
            if (offset == null || offset.length() == 0) {
                cancel(id);
                return;
            }
            reflectedByDefense = true;
            reflect(id, defender, offset);
        }

        void advance(int version) {
            boolean alive = world.active(owner) && (live == null || live.getAsBoolean());
            if (!current(version)) return;
            if (!alive) {
                cancel(id);
                return;
            }
            if (target != null && !hits.contains(target) && spec.turnDegreesPerTick() > 0) {
                var aim = world.position(target);
                if (!current(version)) return;
                if (aim.isPresent())
                    direction = direction.turnTowards(aim.get().subtract(position), spec.turnDegreesPerTick());
            }

            double stride = spec.speed() / 20 - roundingError;
            if (arc != null) {
                Vec3 step = arc.at(age).subtract(position);
                stride = step.length();
                if (stride == 0) return;
                direction = step.normalize();
            }
            double endDistance = Math.min(spec.range(), distance + stride);
            roundingError = (endDistance - distance) - stride;
            Vec3 end = position.add(direction.multiply(endDistance - distance));
            while (current(version) && distance < endDistance) {
                Collision contact = (players == null ? world.trace(owner, position, end, spec.radius(), excluded)
                        : world.tracePlayers(owner, position, end, spec.radius(), excluded, players)).orElse(null);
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
                if (actor == null && !contact.unavailable() && spec.impactBlocks()) {
                    onHit.hit(owner, null, position, () -> current(version));
                    if (current(version)) cancel(id);
                    return;
                }
                if (actor == null || excluded.contains(actor)) {
                    cancel(id);
                    return;
                }
                Contact decision = defense.apply(actor);
                if (!current(version)) return;
                switch (decision) {
                    case BLOCK -> {
                        cancel(id);
                        return;
                    }
                    case REFLECT -> {
                        returnToOwner(actor, version);
                        return;
                    }
                    case HIT -> {}
                }
                hits.add(actor);
                onHit.hit(owner, actor, position, () -> current(version));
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
