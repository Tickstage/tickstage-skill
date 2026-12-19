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

/** Single-threaded, driven by the host at 20 ticks per second. */
public final class ProjectileEngine implements AutoCloseable {
    public enum Contact { HIT, BLOCK, REFLECT }

    private final ProjectileWorld world;
    private final Function<UUID, Contact> defense;
    private final Map<Long, Flight> flights = new LinkedHashMap<>();
    // Each flight has exactly one owner. Link siblings directly to avoid per-shot set entries.
    private final Map<UUID, Flight> byOwner = new HashMap<>();
    private Flight[] snapshot = new Flight[0];
    private long lastId;
    private boolean closed;
    private boolean ticking;

    public ProjectileEngine(ProjectileWorld world) {
        this(world, actor -> Contact.HIT);
    }

    /** Resolve entity defenses before counting a hit. Terrain always stops the flight. */
    public ProjectileEngine(ProjectileWorld world, Function<UUID, Contact> defense) {
        this.world = Objects.requireNonNull(world);
        this.defense = Objects.requireNonNull(defense);
    }

    /** Target may be null. Each hit receives the current owner and the actor contacted. */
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
        if (castId < 0) throw new IllegalArgumentException("Negative cast ID");
        if (closed) throw new IllegalStateException("Projectile engine closed");
        Flight flight = new Flight(++lastId, owner, target, origin, direction, spec, onHit, castId, skill);
        flights.put(flight.id, flight);
        index(flight);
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
        if (!newOwner.equals(f.owner)) {
            unindex(f);
            f.owner = newOwner;
            // A transferred projectile is not part of either owner's cast, even after a second reflection.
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
            Flight next = f.next; // cancel unlinks both siblings, even inside a hit callback.
            if (f.castId == castId && cancel(f.id)) count++;
            f = next;
        }
        return count;
    }

    /** Reflection transfers actor ownership, but the onHit program still belongs to its skill. */
    public int clearSkills(Set<String> ids) {
        int removed = 0;
        for (var it = flights.values().iterator(); it.hasNext(); ) {
            var flight = it.next();
            if (flight.skill == null || !ids.contains(flight.skill)) continue;
            it.remove();
            unindex(flight);
            flight.cancelled = true;
            removed++;
        }
        return removed;
    }

    public int clearOwned(UUID owner) {
        Flight flight = byOwner.remove(owner);
        int count = 0;
        while (flight != null) {
            flights.remove(flight.id);
            flight.cancelled = true; // May still be in the current tick's snapshot.
            flight = flight.next;
            count++;
        }
        return count;
    }

    public void forget(UUID owner) { clearOwned(owner); }

    @Override
    public void close() {
        closed = true;
        flights.clear();
        byOwner.clear();
        snapshot = null;
    }

    public void tick() {
        if (closed || ticking || flights.isEmpty()) return;
        int count = flights.size();
        if (snapshot.length < count) snapshot = new Flight[Math.max(count, snapshot.length * 2)];
        // Only the initial flights run. Keep a local reference in case a callback closes the engine.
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
        final BiConsumer<UUID, UUID> onHit;
        final Set<UUID> hits = new HashSet<>();
        Set<UUID> excluded;
        UUID owner, target;
        Flight previous, next;
        Vec3 position, direction;
        int age, revision;
        boolean cancelled, reflectedByDefense;
        double distance, roundingError;

        Flight(long id, UUID owner, UUID target, Vec3 origin, Vec3 direction, ProjectileSpec spec,
               BiConsumer<UUID, UUID> onHit, long castId, String skill) {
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
                // Diagnostics must not interrupt unrelated flights.
            }
        }

        // Defensive reflections are limited to one. Explicit redirects keep their original semantics.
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
