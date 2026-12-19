package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.object.ObjectEngine.Pose;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.paper.ObjectStyle.Cue;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Rendering runs after combat dispatch. Events only queue optional signals, never Bukkit calls. */
final class ObjectDisplays implements Consumer<ObjectEvent>, AutoCloseable {
    static final String TAG = "tickstage_skill_object";
    interface Attachment {
        UUID start(String key, UUID owner, UUID anchor);
        boolean active(UUID instance);
        void stop(UUID instance);
    }

    interface Particles {
        boolean objectParticle(Location at, String key, int range);
    }
    private record Voice(UUID owner, String group, String cue) {}
    private record Visual(ItemDisplay entity, Pose pose, Vec3 forward, UUID instance, Quaternionf rotation) {}

    private Map<String, ObjectStyle> styles;
    private final Particles effects;
    private final Attachment attachment;
    private final boolean packConfigured;
    private long degraded;
    private final Server server;
    private final Logger log;
    private final int limit, range;
    private final ParticleViewers audience;
    private final boolean sounds;
    private final Consumer<ItemDisplay> equip;
    private final Map<Long, Visual> active = new HashMap<>();
    private final Map<Long, EnumMap<Cue, Vec3>> pending = new HashMap<>();
    private boolean closed;
    private long failures, created, removed;
    private int culled, overflow;

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds, ParticleViewers audience, int range,
                   Consumer<ItemDisplay> equip) {
        this(server, log, limit, sounds, audience, range, equip, Map.of(), null, null, false);
    }

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds, ParticleViewers audience, int range,
                   Consumer<ItemDisplay> equip, Map<String, ObjectStyle> styles, Particles effects,
                   Attachment attachment, boolean packConfigured) {
        this.styles = styles;
        this.effects = effects;
        this.attachment = attachment;
        this.packConfigured = packConfigured;
        this.audience = audience;
        this.range = Math.clamp(range, 1, 128);
        this.server = server;
        this.log = log;
        this.limit = Math.clamp(limit, 0, 512);
        this.sounds = sounds;
        this.equip = equip;
    }

    void replaceStyles(Map<String, ObjectStyle> next) {
        for (var entry : List.copyOf(active.entrySet())) {
            String group = entry.getValue().pose().group();
            if (!java.util.Objects.equals(styles.get(group), next.get(group))) remove(entry.getKey());
        }
        styles = Map.copyOf(next);
    }

    long degraded() { return degraded; }
    long attached() {
        return active.values().stream().filter(v -> v.instance != null && attachment.active(v.instance)).count();
    }

    int size() { return active.size(); }
    int limit() { return limit; }
    long failures() { return failures; }
    long created() { return created; }
    long removed() { return removed; }
    int range() { return range; }
    int culled() { return culled; }
    int overflow() { return overflow; }

    // Only explicitly configured groups (or a supplied equipment renderer) have visuals.
    // An unconfigured group must not displace another group's model or play default sounds.
    private boolean configured(String group) {
        return equip != null || group != null && styles.containsKey(group);
    }

    @Override public void accept(ObjectEvent event) {
        if (closed || limit == 0 || !configured(event.group())) return;
        Cue cue = switch (event.kind()) {
            case SPAWNED -> Cue.SPAWN;
            case HIT -> Cue.CONTACT;
            case BLOCKED -> Cue.BLOCKED;
            case ARRIVED -> Cue.ARRIVED;
            case DAMAGED -> Cue.DAMAGED;
            case EXPIRED, DISSOLVED -> Cue.DESTROY;
            case STATE_CHANGED -> event.verb() != null && event.state().equals("return") ? Cue.RECALL : null;
        };
        if (cue == null || pending.size() >= 1024 && !pending.containsKey(event.objectId())) return;
        var signal = style(event.group()).signals().get(cue);
        if (cue != Cue.DESTROY && (!sounds || signal.sound().isEmpty() || signal.volume() <= 0)
                && (effects == null || signal.particle().isEmpty())) return;
        // One signal per object and stage. A blocked object's pose may still be before the wall.
        pending.computeIfAbsent(event.objectId(), ignored -> new EnumMap<>(Cue.class)).put(cue, event.position());
    }

    void tick(SkillEngine engine) {
        if (closed || limit == 0 || equip == null && styles.isEmpty() && active.isEmpty()) return;
        try {
            // The combat engine already limits moving objects. Do not truncate the snapshot to
            // display slots: the first objects might be in empty worlds or all share one owner.
            tick(engine.activeObjects() != 0 && audience.any() ? engine.movingObjects(Integer.MAX_VALUE) : List.of());
        } catch (RuntimeException failure) {
            failed(failure);
            clear();
        }
    }

    private World ownerWorld(UUID id) {
        return server.getEntity(id) instanceof LivingEntity owner && owner.isValid() && !owner.isDead()
                ? owner.getWorld() : null;
    }

    void tick(List<Pose> poses) {
        culled = overflow = 0;
        if (closed || limit == 0) return;
        if (poses.isEmpty() && active.isEmpty() || !audience.any()) {
            culled = poses.size();
            clear();
            return;
        }
        var voices = new HashSet<Voice>();
        for (var entry : List.copyOf(pending.entrySet())) {
            if (closed) return;
            if (!entry.getValue().containsKey(Cue.DESTROY)) continue;
            var old = active.get(entry.getKey());
            if (old == null || !old.entity.isValid()) continue;
            try {
                var at = old.entity.getLocation();
                var p = old.pose.position();
                if (at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)
                        && audience.nearby(at.getWorld(), p, range))
                    signal(old.pose, at, voices);
            } catch (RuntimeException failure) {
                failed(failure);
            }
        }
        var worlds = new HashMap<UUID, World>();
        var queues = new LinkedHashMap<UUID, ArrayDeque<Pose>>();
        int visible = 0;
        for (var pose : poses) {
            if (!configured(pose.group())) continue;
            try {
                if (!worlds.containsKey(pose.owner())) worlds.put(pose.owner(), ownerWorld(pose.owner()));
                var world = worlds.get(pose.owner());
                if (world == null) continue;
                var p = pose.position();
                if (!audience.nearby(world, p, range)) {
                    culled++;
                    continue;
                }
                if (!world.isChunkLoaded((int) Math.floor(p.x()) >> 4, (int) Math.floor(p.z()) >> 4)) continue;
                queues.computeIfAbsent(pose.owner(), ignored -> new ArrayDeque<>()).addLast(pose);
                visible++;
            } catch (RuntimeException failure) {
                failed(failure);
            }
        }
        overflow = Math.max(0, visible - limit);
        var turns = new ArrayDeque<>(queues.values());
        // Stable for a second, then rotate which caster gets any extra slots. A single large
        // group cannot crowd everyone else out. Keep each owner's oldest poses to avoid churn.
        if (overflow > 0) {
            int shift = Math.floorMod(Math.floorDiv(server.getCurrentTick(), 20), turns.size());
            for (int i = 0; i < shift; i++) turns.addLast(turns.removeFirst());
        }
        var wanted = new LinkedHashMap<Long, Pose>();
        while (!turns.isEmpty() && wanted.size() < limit) {
            var queue = turns.removeFirst();
            var pose = queue.removeFirst();
            wanted.put(pose.id(), pose);
            if (!queue.isEmpty()) turns.addLast(queue);
        }
        for (var id : List.copyOf(active.keySet())) if (!wanted.containsKey(id)) remove(id);
        for (var pose : wanted.values()) {
            if (closed) break;
            try {
                var previous = active.get(pose.id());
                var location = sync(pose, worlds.get(pose.owner()));
                if (location == null) continue;
                if (pending.containsKey(pose.id())) signal(pose, location, voices);
                // Enter cues require a witnessed transition. Visibility changes must not replay them.
                if (previous != null && !closed && active.get(pose.id()).entity == previous.entity)
                    phaseEffects(previous.pose, pose, location, voices);
            } catch (RuntimeException failure) {
                failed(failure);
            }
        }
        pending.clear();
    }

    private ObjectStyle style(String group) {
        return group == null ? ObjectStyle.DEFAULT : styles.getOrDefault(group, ObjectStyle.DEFAULT);
    }

    private void signal(Pose pose, Location anchor, HashSet<Voice> voices) {
        var cues = pending.get(pose.id());
        if (closed || cues == null) return;
        var world = anchor.getWorld();
        for (var cue : cues.keySet()) {
            if (closed) return;
            Location at = anchor;
            var point = cues.get(cue);
            if (point != null && !point.equals(pose.position())) {
                at = new Location(world, point.x(), point.y(), point.z());
                if (!audience.nearby(world, point, range)
                        || !world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) continue;
            }
            emit(pose, at, cue.name(), style(pose.group()).signals().get(cue), voices);
        }
    }

    private void emit(Pose pose, Location at, String cue, ObjectStyle.Signal signal, HashSet<Voice> voices) {
        if (sounds && !signal.sound().isEmpty() && signal.volume() > 0
                && voices.size() < 16 && voices.add(new Voice(pose.owner(), pose.group(), cue)))
            at.getWorld().playSound(at, signal.sound(), SoundCategory.PLAYERS, signal.volume(), signal.pitch());
        if (!signal.particle().isEmpty() && effects != null
                && !effects.objectParticle(at, signal.particle(), range)) degraded++;
    }

    private void phaseEffects(Pose before, Pose pose, Location at, HashSet<Voice> voices) {
        var phase = style(pose.group()).phases().get(pose.state());
        if (phase == null) return;
        if (!pose.state().equals(before.state())) emit(pose, at, pose.state(), phase.enter(), voices);
        // One sample at the segment's trailing end. Stagger samples to spread the shared particle budget.
        if (closed || effects == null || phase.trail().isEmpty() || before.position().equals(pose.position())
                || (server.getCurrentTick() + pose.id()) % phase.interval() != 0) return;
        var from = before.position();
        var world = at.getWorld();
        if (!audience.nearby(world, from, range)
                || !world.isChunkLoaded((int) Math.floor(from.x()) >> 4, (int) Math.floor(from.z()) >> 4)) return;
        if (!effects.objectParticle(new Location(world, from.x(), from.y(), from.z()), phase.trail(), range)) degraded++;
    }

    private ObjectStyle appearance(Pose pose) {
        var group = style(pose.group());
        var phase = group.phases().get(pose.state());
        return phase == null ? group : phase.appearance();
    }

    private Location sync(Pose pose, World world) {
        var pos = pose.position();
        var at = new Location(world, pos.x(), pos.y(), pos.z());
        if (!world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
            remove(pose.id());
            return null;
        }
        var previous = active.get(pose.id());
        if (previous != null && (!previous.entity.isValid() || previous.entity.getWorld() != world)) {
            remove(pose.id());
            if (active.containsKey(pose.id())) return null;
            previous = null;
        }
        ObjectStyle style = appearance(pose);
        Vec3 forward = facing(style, pose, previous);
        if (previous == null) {
            if (active.size() >= limit) return null;
            var transform = transform(forward, style, pose.tip(), null);
            var entity = world.spawn(at, ItemDisplay.class, e -> initialize(e, pose, style, transform));
            if (closed || !entity.isValid()) {
                entity.remove();
                return null;
            }
            active.put(pose.id(), new Visual(entity, pose, forward, null, transform.getLeftRotation()));
            created++;
            if (!style.fxp().isEmpty() && attachment != null) {
                UUID instance = attachment.start(style.fxp(), pose.owner(), entity.getUniqueId());
                if (instance == null) degraded++;
                else if (closed || !active.containsKey(pose.id())) attachment.stop(instance);
                else active.put(pose.id(), new Visual(entity, pose, forward, instance, transform.getLeftRotation()));
            }
        } else if (!pos.equals(previous.pose.position()) || !forward.equals(previous.forward)
                || pose.tip() != previous.pose.tip() || !pose.state().equals(previous.pose.state())) {
            var entity = previous.entity;
            try {
                if (!pos.equals(previous.pose.position()) && (!entity.teleport(at) || closed)) {
                    remove(pose.id());
                    return null;
                }
                var rotation = previous.rotation;
                var oldStyle = appearance(previous.pose);
                if (!oldStyle.item().equals(style.item()) || !oldStyle.model().equals(style.model()))
                    equip(entity, style);
                if (oldStyle != style || !forward.equals(previous.forward) || pose.tip() != previous.pose.tip()) {
                    var transform = transform(forward, style, pose.tip(), rotation);
                    entity.setInterpolationDelay(0);
                    entity.setTransformation(transform);
                    rotation = transform.getLeftRotation();
                }
                active.put(pose.id(), new Visual(entity, pose, forward, previous.instance, rotation));
            } catch (RuntimeException failure) {
                remove(pose.id());
                throw failure;
            }
        }
        return at;
    }

    private static final Vec3 UP = new Vec3(0, 1, 0), FORWARD = new Vec3(0, 0, 1);

    private static Vec3 facing(ObjectStyle style, Pose pose, Visual previous) {
        if (style.facing() == ObjectStyle.Facing.FIXED) return FORWARD;
        Vec3 direction = style.facing() == ObjectStyle.Facing.VELOCITY && previous != null
                ? pose.position().subtract(previous.pose.position()) : pose.forward();
        if (direction != null && direction.length() > 1e-8) return direction.normalize();
        if (previous == null) return UP;
        var delta = pose.position().subtract(previous.pose.position());
        return delta.length() > 1e-8 ? delta.normalize() : previous.forward;
    }

    private void initialize(ItemDisplay entity, Pose pose, ObjectStyle style, Transformation transform) {
        entity.setPersistent(false);
        entity.setGravity(false);
        entity.addScoreboardTag(TAG);
        if (pose.group() != null && !pose.group().isEmpty()) entity.addScoreboardTag("tickstage_group_" + pose.group());
        equip(entity, style);
        entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
        entity.setBillboard(Display.Billboard.FIXED);
        entity.setTeleportDuration(1);
        entity.setInterpolationDuration(1);
        entity.setInterpolationDelay(0);
        entity.setTransformation(transform);
    }

    private void equip(ItemDisplay entity, ObjectStyle style) {
        if (equip != null) equip.accept(entity);
        else entity.setItemStack(item(style));
    }

    private ItemStack item(ObjectStyle style) {
        // Paper accepts a null stack. An FXP or cue-only group may need an invisible anchor.
        if (style.item().isEmpty()) return null;
        Material material = Material.matchMaterial(style.item());
        if (material == null || material.isAir() || !material.isItem()) {
            degraded++;
            return null;
        }
        var stack = new ItemStack(material);
        if (!style.model().isEmpty()) {
            var key = NamespacedKey.fromString(style.model());
            if (key == null || (!key.getNamespace().equals("minecraft") && !packConfigured)) degraded++;
            else {
                var meta = stack.getItemMeta();
                meta.setItemModel(key);
                if (!stack.setItemMeta(meta)) degraded++;
            }
        }
        return stack;
    }

    static Transformation transform(Vec3 delta) { return transform(delta, ObjectStyle.DEFAULT); }

    static Transformation transform(Vec3 delta, ObjectStyle style) {
        return transform(delta, style, 0, null);
    }

    static Transformation transform(Vec3 delta, ObjectStyle style, double tip, Quaternionf previous) {
        double yaw = Math.atan2(delta.x(), delta.z());
        float pitch = (float) -Math.atan2(delta.y(), Math.hypot(delta.x(), delta.z()));
        // Compute yaw in double precision near +/- pi, where float cosFromSin loses the small component.
        var frame = new Quaternionf(0, (float) Math.sin(yaw * .5), 0, (float) Math.cos(yaw * .5)).rotateX(pitch);
        var offset = style.offset();
        var translation = new Vector3f((float) offset.x(), (float) offset.y(), (float) offset.z()).rotate(frame);
        var angles = style.rotation();
        frame.rotateYXZ((float) Math.toRadians(angles.x()), (float) Math.toRadians(angles.y()),
                (float) Math.toRadians(angles.z()));
        // Keep the entity (and attached FX) on the traced point. Translate only the item,
        // in block units, so a model rotation pivots around its tip rather than its center.
        float distance = style.tipOffset() == null ? (float) tip : style.tipOffset();
        if (distance > 0) translation.add(new Vector3f(0, 0, -distance).rotate(frame));
        if (style.model().isEmpty() && style.item().toUpperCase(java.util.Locale.ROOT).endsWith("_SWORD")) {
            // ItemDisplayRenderer applies Y(pi) after this matrix, turning the vanilla
            // sprite's (+X,+Y) diagonal into (-X,+Y). Align that actual diagonal to +Z.
            var aim = previous == null ? null : new Quaternionf(frame);
            alignBlade(frame, .35f);
            if (previous != null) {
                // Crossing vertical can flip yaw by pi. The two faces of the blade are
                // interchangeable; choose the closer roll, then the shorter quaternion arc.
                var reverse = alignBlade(aim, .35f + (float) Math.PI);
                if (Math.abs(previous.dot(reverse)) > Math.abs(previous.dot(frame))) frame = reverse;
                if (previous.dot(frame) < 0) frame.mul(-1f);
            }
        }
        return new Transformation(translation, frame, new Vector3f(style.scale()), new Quaternionf());
    }

    private static Quaternionf alignBlade(Quaternionf frame, float roll) {
        return frame.rotateZ(roll).rotateY((float) (-Math.PI / 2)).rotateZ((float) (-3 * Math.PI / 4));
    }

    private void remove(long id) {
        var visual = active.get(id);
        if (visual == null) return;
        if (visual.instance != null) {
            try { attachment.stop(visual.instance); }
            catch (RuntimeException failure) { failed(failure); }
        }
        try {
            visual.entity.remove();
            active.remove(id);
            removed++;
        } catch (RuntimeException failure) {
            // Retain the slot for cleanup on a subsequent tick instead of orphaning the display.
            failed(failure);
        }
    }

    private void failed(RuntimeException error) {
        if (++failures == 1) log.log(Level.WARNING, "运动对象展示异常，技能继续执行", error);
    }

    private void clear() {
        pending.clear();
        if (!active.isEmpty()) for (var id : List.copyOf(active.keySet())) remove(id);
    }

    @Override public void close() {
        closed = true;
        clear();
    }
}
