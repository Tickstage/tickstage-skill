package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.SkillEngine;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory test world for one SkillEngine. Actors are points with teams and health.
 * Obstacles affect projectiles and area queries. There are no vanilla invulnerability frames. Callers control
 * movement between ticks. Event accessors return snapshots in execution order.
 */
public final class SkillSimulation implements CombatWorld, AutoCloseable {
    public record Hit(long tick, DamageRequest request, double healthLost) {}
    public record Fx(long tick, String id, UUID from, UUID target) {}
    public record Failure(long tick, UUID caster, String skillId, RuntimeException cause) {}

    private record Position(double x, double y, double z) {
        Position {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Coordinates must be finite");
        }

        double distanceSquared(Position other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    private static final class Actor {
        final String team;
        final double maxHealth;
        final Map<String, Double> attributes = new HashMap<>();
        double health;
        Position position;

        Actor(String team, double health, Position position) {
            if (team.isBlank() || !Double.isFinite(health) || health <= 0)
                throw new IllegalArgumentException("Expected team and positive finite health");
            this.team = team;
            this.health = maxHealth = health;
            this.position = position;
        }
    }

    private final SimulationAreas areas = new SimulationAreas(this);
    @Override public SimulationMotion motionWorld() { return new SimulationMotion(this); }
    @Override public SimulationAreas areas() { return areas; }

    private final SimulationProjectiles projectileWorld = new SimulationProjectiles(this);
    private final SkillEngine engine;
    private final java.util.Random rolls;

    public SkillSimulation() {
        this(null, Map.of());
    }

    public SkillSimulation(Map<String, ResourceDefinition> resources) {
        this(null, resources);
    }

    /** Use the built-in mitigation and critical hit rules with repeatable rolls. */
    public static SkillSimulation builtin(long seed) {
        return new SkillSimulation(new java.util.Random(seed), Map.of());
    }

    private SkillSimulation(java.util.Random rolls, Map<String, ResourceDefinition> resources) {
        this.rolls = rolls;
        this.engine = new SkillEngine(this, new ResourcePool(resources));
    }

    @Override
    public DamagePipeline damagePipeline(Attributes attributes) {
        if (rolls == null) return CombatWorld.super.damagePipeline(attributes);
        return new DamagePipeline(DamagePipeline.builtin(attributes, rolls::nextDouble), this::damage);
    }

    private final Map<UUID, Actor> actors = new HashMap<>();
    private final List<Hit> hits = new ArrayList<>();
    private final List<Fx> effects = new ArrayList<>();
    private final List<Failure> errors = new ArrayList<>();
    private long nextId;

    public SkillEngine engine() { return engine; }
    public List<Hit> hits() { return List.copyOf(hits); }
    public List<Fx> effects() { return List.copyOf(effects); }
    public List<Failure> errors() { return List.copyOf(errors); }

    public void advance(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Negative tick count");
        for (int i = 0; i < ticks; i++) engine.tick();
    }

    /** UUID order follows spawn order, including after removals. */
    public UUID spawn(String team, double health, double x, double y, double z) {
        Actor actor = new Actor(team, health, new Position(x, y, z));
        UUID id = new UUID(0, ++nextId);
        actors.put(id, actor);
        return id;
    }

    public void remove(UUID id) {
        engine.forget(id);
        actors.remove(id);
    }

    private Actor actor(UUID id) {
        Actor actor = actors.get(id);
        if (actor == null) throw new IllegalArgumentException("Unknown actor " + id);
        return actor;
    }

    public void move(UUID id, double x, double y, double z) {
        actor(id).position = new Position(x, y, z);
    }

    public double health(UUID id) {
        return actor(id).health;
    }

    public void setAttribute(UUID id, String key, double value) {
        if (key.isBlank() || key.equals("health") || key.equals("max_health") || !Double.isFinite(value))
            throw new IllegalArgumentException("Expected writable attribute and finite value");
        actor(id).attributes.put(key, value);
    }

    @Override
    public double attribute(UUID id, String key) {
        Actor actor = actor(id);
        return switch (key) {
            case "health" -> actor.health;
            case "max_health" -> actor.maxHealth;
            default -> {
                Double value = actor.attributes.getOrDefault(key, DamagePipeline.DEFAULTS.get(key));
                if (value == null) throw new IllegalArgumentException("Unset attribute " + key);
                yield value;
            }
        };
    }

    @Override
    public boolean active(UUID id) {
        Actor actor = actors.get(id);
        return actor != null && actor.health > 0;
    }

    public SimulationProjectiles projectileWorld() { return projectileWorld; }

    Set<UUID> actorIds() { return actors.keySet(); }

    Vec3 point(UUID id) {
        Position point = actor(id).position;
        return new Vec3(point.x(), point.y(), point.z());
    }

    boolean enemies(UUID caster, UUID target) {
        return active(caster) && active(target) && !actor(caster).team.equals(actor(target).team);
    }

    @Override
    public boolean canTarget(UUID caster, UUID from, UUID target, double range) {
        return enemies(caster, target) && active(from) && range >= 0
                && actor(from).position.distanceSquared(actor(target).position) <= range * range;
    }

    @Override
    public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
        if (!active(from) || !active(caster) || !(radius >= 0)) return Optional.empty();
        Position origin = actor(from).position;
        UUID best = null;
        double limit = radius * radius;
        for (var entry : actors.entrySet()) {
            UUID id = entry.getKey();
            if (excluded.contains(id) || !enemies(caster, id)) continue;
            double distance = origin.distanceSquared(entry.getValue().position);
            if (distance > limit || (distance == limit && best != null && id.compareTo(best) >= 0)) continue;
            best = id;
            limit = distance;
        }
        return Optional.ofNullable(best);
    }

    @Override
    public void heal(UUID source, UUID recipient, double amount) {
        if (!active(source) || !active(recipient)) return;
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Invalid healing");
        Actor entity = actor(recipient);
        entity.health = Math.min(entity.maxHealth, entity.health + amount);
    }

    @Override
    public DamageResult damage(DamageRequest request) {
        if (!enemies(request.caster(), request.target()))
            return new DamageResult(DamageResult.Outcome.CANCELLED, 0);
        Actor target = actor(request.target());
        double before = target.health;
        target.health = Math.max(0, before - request.amount());
        double loss = before - target.health;
        hits.add(new Hit(engine.currentTick(), request, loss));
        if (target.health == 0) engine.detach(request.target());
        return new DamageResult(DamageResult.Outcome.APPLIED, loss);
    }

    @Override
    public void fx(String id, UUID from, UUID target) {
        effects.add(new Fx(engine.currentTick(), id, from, target));
    }

    @Override
    public void onError(UUID caster, String skillId, RuntimeException error) {
        errors.add(new Failure(engine.currentTick(), caster, skillId, error));
    }

    @Override
    public void close() {
        engine.close();
    }
}
