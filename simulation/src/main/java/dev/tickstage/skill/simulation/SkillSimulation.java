package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * In-memory test world for one SkillEngine. Actors default to points and can opt into projectile hitboxes.
 * Obstacles affect projectiles and area queries. There are no vanilla invulnerability frames. Callers control
 * movement between ticks. Event accessors return snapshots in execution order.
 */
public final class SkillSimulation implements CombatWorld, AutoCloseable {
    public record Hit(long tick, DamageRequest request, double healthLost) {}
    public record Heal(long tick, UUID source, UUID recipient, double requested, double restored) {}
    public record Fx(long tick, String id, UUID from, UUID target) {}
    /** A one-shot play, or a start/stop pair sharing one instance number. Fixed points have no entity anchor. */
    public record Cue(long tick, String id, long instance, String phase, UUID caster, UUID anchor, Vec3 position,
                      float yaw) {
        public Cue(long tick, String id, long instance, String phase, UUID caster, UUID anchor, Vec3 position) {
            this(tick, id, instance, phase, caster, anchor, position, -90f);
        }
    }
    public record Boundary(long tick, UUID caster, UUID center, GroundPoint point,
                           AreaShape shape) {}
    public record PointFx(long tick, String id, UUID caster, GroundPoint point, boolean hold) {}
    public record Failure(long tick, UUID caster, String skillId, RuntimeException cause) {}

    private static double distanceSquared(Vec3 a, Vec3 b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static final class Actor {
        final UUID id;
        String team;
        final double maxHealth;
        final Map<String, Double> attributes = new HashMap<>();
        double health;
        Vec3 position;
        Vec3 halfExtents;
        Vec3 facing = new Vec3(1, 0, 0);

        Actor(UUID id, String team, double health, Vec3 position) {
            if (team.isBlank() || !Double.isFinite(health) || health <= 0)
                throw new IllegalArgumentException("Expected team and positive finite health");
            this.id = id;
            this.team = team;
            this.health = maxHealth = health;
            this.position = position;
        }
    }

    private final SimulationAreas areas = new SimulationAreas(this);
    private final SimulationMotion motion = new SimulationMotion(this);
    @Override public SimulationMotion motionWorld() { return motion; }
    @Override public SimulationAreas areas() { return areas; }

    private final SimulationProjectiles projectileWorld = new SimulationProjectiles(this);
    private final SkillEngine engine;
    private final List<ObjectEvent> objectEvents = new ArrayList<>();
    public List<ObjectEvent> objectEvents() { return List.copyOf(objectEvents); }
    private final java.util.Random rolls;

    public SkillSimulation() {
        this(null, Map.of());
    }

    public SkillSimulation(Map<String, ResourceDefinition> resources) {
        this(null, resources);
    }

    /** Use the built-in mitigation and critical hit rules with repeatable rolls. */
    public static SkillSimulation builtin(long seed) {
        return builtin(seed, Map.of());
    }

    public static SkillSimulation builtin(long seed, Map<String, ResourceDefinition> resources) {
        return new SkillSimulation(new java.util.Random(seed), resources);
    }

    private SkillSimulation(java.util.Random rolls, Map<String, ResourceDefinition> resources) {
        this(rolls, resources, CombatLimits.DEFAULT);
    }

    public SkillSimulation(Map<String, ResourceDefinition> resources, CombatLimits limits) {
        this(null, resources, limits);
    }

    private SkillSimulation(java.util.Random rolls, Map<String, ResourceDefinition> resources, CombatLimits limits) {
        this.rolls = rolls;
        this.engine = new SkillEngine(this, new ResourcePool(resources), limits, objectEvents::add);
    }

    @Override
    public DamagePipeline damagePipeline(Attributes attributes) {
        if (rolls == null) return CombatWorld.super.damagePipeline(attributes);
        return new DamagePipeline(DamagePipeline.builtin(attributes, rolls::nextDouble), this::damage);
    }

    private static final int INDEX_THRESHOLD = 64;
    private final Map<UUID, Actor> actors = new HashMap<>();
    private SpatialIndex<Actor> index;
    // Horizontal broad phase indexes centers. Track multiplicity so removing the widest actor
    // immediately shrinks subsequent projectile scans, including after a resize.
    private final TreeMap<Double, Integer> halfWidths = new TreeMap<>();
    private final List<Hit> hits = new ArrayList<>();
    private final List<Heal> heals = new ArrayList<>();
    private final List<Fx> effects = new ArrayList<>();
    private final List<Cue> cues = new ArrayList<>();
    private final Map<UUID, Cue> held = new LinkedHashMap<>();
    private long nextInstance;
    private final List<Boundary> boundaries = new ArrayList<>();
    private final List<PointFx> pointEffects = new ArrayList<>();
    private static final UUID WORLD = new UUID(1, 0);
    private boolean groundLoaded = true;
    private final List<Failure> errors = new ArrayList<>();
    private long nextId;
    private record Handler(ExtensionSignature signature, Consumer<ExtensionCall> callback) {}
    private final Map<String, Handler> extensions = new HashMap<>();

    public void register(ExtensionSignature signature, Consumer<ExtensionCall> callback) {
        var handler = new Handler(signature, java.util.Objects.requireNonNull(callback));
        if (extensions.putIfAbsent(signature.id(), handler) != null)
            throw new IllegalArgumentException("Duplicate extension " + signature.id());
    }

    public void unregister(String id) { extensions.remove(id); }

    @Override public boolean extensionAvailable(ExtensionSignature signature) {
        var handler = extensions.get(signature.id());
        return handler != null && handler.signature.equals(signature);
    }

    @Override public void extension(ExtensionCall call) {
        if (extensionAvailable(call.signature())) extensions.get(call.signature().id()).callback.accept(call);
    }


    public SkillEngine engine() { return engine; }
    int impactCount() { return hits.size() + heals.size(); }
    /** Constant-time budget check for hosts that consume snapshots at the end of a run. */
    public int recordedEvents() {
        return objectEvents.size() + impactCount() + cues.size() + boundaries.size() + projectileWorld.trailCount();
    }
    public List<Hit> hits() { return List.copyOf(hits); }
    public List<Heal> heals() { return List.copyOf(heals); }
    public List<Fx> effects() { return List.copyOf(effects); }
    /** Replay events in execution order. Sampled zone outlines are reported separately by boundaries(). */
    public List<Cue> cues() { return List.copyOf(cues); }
    public List<Failure> errors() { return List.copyOf(errors); }

    public void advance(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Negative tick count");
        for (int i = 0; i < ticks; i++) engine.tick();
    }

    /** UUID order follows spawn order, including after removals. */
    public UUID spawn(String team, double health, double x, double y, double z) {
        return spawn(team, health, health, x, y, z);
    }

    /** Set up an injured actor without creating a synthetic damage event. */
    public UUID spawn(String team, double maxHealth, double initialHealth, double x, double y, double z) {
        if (!(initialHealth > 0 && initialHealth <= maxHealth))
            throw new IllegalArgumentException("Expected initial health in (0, maxHealth]");
        UUID id = new UUID(0, nextId + 1);
        Actor actor = new Actor(id, team, maxHealth, new Vec3(x, y, z));
        actor.health = initialHealth;
        nextId++;
        actors.put(id, actor);
        if (index != null) {
            index.add(actor, actor.position);
        } else if (actors.size() >= INDEX_THRESHOLD) {
            index = new SpatialIndex<>();
            actors.values().forEach(existing -> index.add(existing, existing.position));
        }
        return id;
    }

    public void remove(UUID id) {
        engine.forget(id);
        stopAnchored(id);
        Actor removed = actors.remove(id);
        if (removed == null) return;
        removeWidth(removed);
        if (index == null) return;
        // Avoid repeatedly rebuilding the index as actors join and leave near the threshold.
        if (actors.size() < INDEX_THRESHOLD / 2) index = null;
        else index.remove(removed, removed.position);
    }

    private Actor actor(UUID id) {
        Actor actor = actors.get(id);
        if (actor == null) throw new IllegalArgumentException("Unknown actor " + id);
        return actor;
    }

    /** Centered projectile collision box, in blocks. Pass (0, 0) to restore a point.
     * Range, area, aim and team queries still use the actor's center. */
    public void setHitbox(UUID id, double width, double height) {
        Actor actor = actor(id);
        boolean point = width == 0 && height == 0;
        if (!point && (!(width > 0 && height > 0) || !Double.isFinite(width) || !Double.isFinite(height)))
            throw new IllegalArgumentException("Expected positive finite hitbox dimensions or (0, 0)");
        removeWidth(actor);
        actor.halfExtents = point ? null : new Vec3(width / 2, height / 2, width / 2);
        if (!point) halfWidths.merge(actor.halfExtents.x(), 1, Integer::sum);
    }

    private void removeWidth(Actor actor) {
        if (actor.halfExtents != null)
            halfWidths.computeIfPresent(actor.halfExtents.x(), (width, count) -> count == 1 ? null : count - 1);
    }

    double maxHalfWidth() { return halfWidths.isEmpty() ? 0 : halfWidths.lastKey(); }

    Aabb projectileBounds(UUID id, Vec3 center) {
        Vec3 half = halfWidths.isEmpty() ? null : actor(id).halfExtents;
        return half == null ? new Aabb(center, center) : new Aabb(center.subtract(half), center.add(half));
    }

    /** Team changes take effect on the next selection, without disturbing spatial membership. */
    public void setTeam(UUID id, String team) {
        if (team.isBlank()) throw new IllegalArgumentException("Expected team");
        actor(id).team = team;
    }

    /** Simulated eyes coincide with the actor point. Actors face +X until explicitly turned. */
    public void face(UUID id, double x, double y, double z) {
        actor(id).facing = new Vec3(x, y, z).normalize();
    }

    Vec3 facing(UUID id) { return actor(id).facing; }

    /** Minecraft yaw in degrees. Simulated actors initially face +X (-90 degrees). */
    public float yaw(UUID id) {
        var direction = facing(id);
        return (float) Math.toDegrees(Math.atan2(-direction.x(), direction.z()));
    }

    public void move(UUID id, double x, double y, double z) {
        Actor actor = actor(id);
        var next = new Vec3(x, y, z);
        if (index != null) index.move(actor, actor.position, next);
        actor.position = next;
    }

    /** Current coordinates, including those of a dead actor until explicitly removed. */
    public Vec3 position(UUID actor) { return point(actor); }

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

    /** In this single-world simulation the ground is made of the projectile obstacles. */
    public void setGroundLoaded(boolean loaded) { groundLoaded = loaded; }

    public List<Boundary> boundaries() { return List.copyOf(boundaries); }

    @Override public void zoneBoundary(UUID caster, UUID center, GroundPoint point,
                                       AreaShape shape) {
        boundaries.add(new Boundary(engine.currentTick(), caster, center, point, shape));
    }

    public List<PointFx> pointEffects() { return List.copyOf(pointEffects); }

    @Override public Optional<GroundPoint> pickGround(UUID caster, double range) {
        if (!groundLoaded || !active(caster)) return Optional.empty();
        Vec3 origin = point(caster), direction = facing(caster);
        float yaw = yaw(caster);
        return projectileWorld.surface(origin, origin.add(direction.multiply(range)))
                .map(hit -> new GroundPoint(WORLD, hit, yaw));
    }

    @Override public boolean pointActive(UUID caster, GroundPoint point) {
        return groundLoaded && WORLD.equals(point.world()) && active(caster);
    }

    @Override public boolean canReachGround(UUID caster, GroundPoint point, double range) {
        if (!pointActive(caster, point)) return false;
        var origin = point(caster);
        var delta = point.position().subtract(origin);
        double length = delta.length();
        if (length <= 0 || length > range + 1e-8) return false;
        return projectileWorld.surface(origin, origin.add(delta.multiply(1 + 1e-6 / length)))
                .filter(hit -> hit.subtract(point.position()).length() < 1e-7).isPresent();
    }

    @Override public UUID pointFx(Action.Fx effect, UUID caster, GroundPoint point, boolean hold) {
        if (!pointActive(caster, point)) return null;
        pointEffects.add(new PointFx(engine.currentTick(), effect.id(), caster, point, hold));
        return cue(effect.id(), caster, null, point.position(), point.yaw(), hold);
    }

    public SimulationProjectiles projectileWorld() { return projectileWorld; }

    Vec3 point(UUID id) { return actor(id).position; }

    void visitEnemies(UUID caster, Vec3 from, Vec3 to, double radius, BiConsumer<UUID, Vec3> offer) {
        visitActors(caster, from, to, radius, false, false, offer);
    }

    void visitActors(UUID caster, Vec3 from, Vec3 to, double radius, boolean allies, boolean includeSelf,
                     BiConsumer<UUID, Vec3> offer) {
        Actor source = actors.get(caster);
        if (source == null || source.health <= 0) return;
        Consumer<Actor> visit = actor -> {
            if (actor.health > 0 && (includeSelf || source != actor) && source.team.equals(actor.team) == allies)
                offer.accept(actor.id, actor.position);
        };
        if (index == null || !index.visit(from, to, radius, visit)) actors.values().forEach(visit);
    }

    boolean enemies(UUID caster, UUID target) {
        return active(caster) && active(target) && !actor(caster).team.equals(actor(target).team);
    }

    @Override
    public boolean canAssist(UUID caster, UUID target, double range) {
        return !caster.equals(target) && areas.allied(caster, target)
                && distanceSquared(point(caster), point(target)) <= range * range
                && projectileWorld.clearLine(point(caster), point(target));
    }

    @Override
    public boolean canTarget(UUID caster, UUID from, UUID target, double range) {
        return enemies(caster, target) && active(from) && range >= 0
                && distanceSquared(point(from), point(target)) <= range * range;
    }

    @Override
    public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
        if (!active(from) || !active(caster) || !(radius >= 0)) return Optional.empty();
        Vec3 origin = point(from);
        class Nearest {
            UUID best;
            double limit = radius * radius;

            void offer(UUID id, Vec3 position) {
                if (excluded.contains(id)) return;
                double distance = distanceSquared(origin, position);
                if (distance > limit || (distance == limit && best != null && id.compareTo(best) >= 0)) return;
                best = id;
                limit = distance;
            }
        }
        var nearest = new Nearest();
        visitEnemies(caster, origin, origin, radius, nearest::offer);
        return Optional.ofNullable(nearest.best);
    }

    @Override
    public void heal(UUID source, UUID recipient, double amount) {
        if (!active(source) || !active(recipient)) return;
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Invalid healing");
        Actor entity = actor(recipient);
        double before = entity.health;
        entity.health = Math.min(entity.maxHealth, before + amount);
        heals.add(new Heal(engine.currentTick(), source, recipient, amount, entity.health - before));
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
        if (target.health == 0) {
            engine.detach(request.target());
            stopAnchored(request.target());
        }
        return new DamageResult(DamageResult.Outcome.APPLIED, loss);
    }

    @Override
    public void fx(String id, UUID from, UUID target) {
        entityFx(id, from, from, target, false);
    }

    @Override
    public void fx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        entityFx(effect.id(), caster, from, target, false);
    }

    @Override
    public UUID startPreparationFx(Action.Fx effect, UUID caster, UUID anchor) {
        return entityFx(effect.id(), caster, caster, anchor, true);
    }

    private UUID entityFx(String id, UUID caster, UUID from, UUID anchor, boolean hold) {
        effects.add(new Fx(engine.currentTick(), id, from, anchor));
        return cue(id, caster, anchor, position(anchor), yaw(anchor), hold);
    }

    private UUID cue(String id, UUID caster, UUID anchor, Vec3 position, float yaw, boolean hold) {
        var event = new Cue(engine.currentTick(), id, ++nextInstance, hold ? "start" : "play", caster, anchor, position, yaw);
        cues.add(event);
        if (!hold) return null;
        var handle = new UUID(2, event.instance());
        held.put(handle, event);
        return handle;
    }

    @Override
    public void stopPreparationFx(UUID instance) {
        var start = held.remove(instance);
        if (start != null) stop(start);
    }

    // Another actor may still be winding up a skill anchored to the departing target.
    private void stopAnchored(UUID actor) {
        held.values().removeIf(start -> {
            if (!actor.equals(start.anchor())) return false;
            stop(start);
            return true;
        });
    }

    private void stop(Cue start) {
        var position = start.anchor() == null ? start.position() : position(start.anchor());
        cues.add(new Cue(engine.currentTick(), start.id(), start.instance(), "stop", start.caster(), start.anchor(), position,
                start.anchor() == null ? start.yaw() : yaw(start.anchor())));
    }

    @Override
    public void onError(UUID caster, String skillId, RuntimeException error) {
        errors.add(new Failure(engine.currentTick(), caster, skillId, error));
    }

    @Override
    public void close() {
        engine.close();
        held.values().forEach(this::stop);
        held.clear();
        extensions.clear();
    }
}
