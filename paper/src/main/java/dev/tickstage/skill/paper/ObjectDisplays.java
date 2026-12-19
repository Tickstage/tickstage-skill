package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.object.ObjectEngine.Pose;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.Material;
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
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Rendering runs after combat dispatch. Events only queue optional sounds, never Bukkit calls. */
final class ObjectDisplays implements Consumer<ObjectEvent>, AutoCloseable {
    static final String TAG = "tickstage_skill_object";
    private enum Cue {
        SPAWN("minecraft:block.amethyst_block.chime", 1.25f),
        HIT("minecraft:entity.player.attack.sweep", 1.15f),
        RECALL("minecraft:item.trident.return", 1.45f);

        final String key;
        final float pitch;
        Cue(String key, float pitch) { this.key = key; this.pitch = pitch; }
    }
    private record Voice(UUID owner, Cue cue) {}
    private record Visual(ItemDisplay entity, Vec3 position) {}

    private final Server server;
    private final Logger log;
    private final int limit, range;
    private final ParticleViewers audience;
    private final boolean sounds;
    private final Consumer<ItemDisplay> equip;
    private final Map<Long, Visual> active = new HashMap<>();
    private final Map<Long, Cue> pending = new HashMap<>();
    private boolean closed;
    private long failures, created, removed;
    private int culled, overflow;

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds, ParticleViewers audience, int range) {
        this(server, log, limit, sounds, audience, range,
                display -> display.setItemStack(new ItemStack(Material.IRON_SWORD)));
    }

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds, ParticleViewers audience, int range,
                   Consumer<ItemDisplay> equip) {
        this.audience = audience;
        this.range = Math.clamp(range, 1, 128);
        this.server = server;
        this.log = log;
        this.limit = Math.clamp(limit, 0, 512);
        this.sounds = sounds;
        this.equip = equip;
    }

    int size() { return active.size(); }
    int limit() { return limit; }
    long failures() { return failures; }
    long created() { return created; }
    long removed() { return removed; }
    int range() { return range; }
    int culled() { return culled; }
    int overflow() { return overflow; }

    @Override public void accept(ObjectEvent event) {
        if (!sounds || closed || limit == 0) return;
        Cue cue = switch (event.kind()) {
            case SPAWNED -> Cue.SPAWN;
            case HIT -> Cue.HIT;
            case STATE_CHANGED -> event.verb() != null && event.state().equals("return") ? Cue.RECALL : null;
            default -> null;
        };
        if (cue != null && (pending.size() < 1024 || pending.containsKey(event.objectId())))
            pending.put(event.objectId(), cue);
    }

    void tick(SkillEngine engine) {
        if (closed || limit == 0) return;
        try {
            // The combat engine already limits moving objects. Do not truncate the snapshot to
            // display slots: the first objects might be in empty worlds or all share one owner.
            tick(engine.activeObjects() != 0 && audience.any() ? engine.movingObjects(Integer.MAX_VALUE) : List.of());
        } catch (RuntimeException failure) {
            failed(failure);
            tick(List.of());
        }
    }

    private World ownerWorld(UUID id) {
        return server.getEntity(id) instanceof LivingEntity owner && owner.isValid() && !owner.isDead()
                ? owner.getWorld() : null;
    }

    void tick(List<Pose> poses) {
        culled = overflow = 0;
        if (closed || limit == 0) return;
        if (poses.isEmpty() || !audience.any()) {
            culled = poses.size();
            clear();
            return;
        }
        var worlds = new HashMap<UUID, World>();
        var queues = new LinkedHashMap<UUID, ArrayDeque<Pose>>();
        int visible = 0;
        for (var pose : poses) {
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
        var voices = new HashSet<Voice>();
        for (var pose : wanted.values()) {
            if (closed) break;
            try {
                var location = sync(pose, worlds.get(pose.owner()));
                var cue = pending.get(pose.id());
                if (location != null && cue != null && voices.size() < 16 && voices.add(new Voice(pose.owner(), cue)))
                    location.getWorld().playSound(location, cue.key, SoundCategory.PLAYERS, .4f, cue.pitch);
            } catch (RuntimeException failure) {
                failed(failure);
            }
        }
        pending.clear();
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
        if (previous == null) {
            if (active.size() >= limit) return null;
            var entity = world.spawn(at, ItemDisplay.class, this::initialize);
            if (closed || !entity.isValid()) {
                entity.remove();
                return null;
            }
            active.put(pose.id(), new Visual(entity, pos));
            created++;
        } else if (!pos.equals(previous.position)) {
            var entity = previous.entity;
            try {
                if (!entity.teleport(at) || closed) {
                    remove(pose.id());
                    return null;
                }
                entity.setInterpolationDelay(0);
                entity.setTransformation(transform(pos.subtract(previous.position)));
                active.put(pose.id(), new Visual(entity, pos));
            } catch (RuntimeException failure) {
                remove(pose.id());
                throw failure;
            }
        }
        return at;
    }

    private void initialize(ItemDisplay entity) {
        entity.setPersistent(false);
        entity.setGravity(false);
        entity.addScoreboardTag(TAG);
        equip.accept(entity);
        entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
        entity.setBillboard(Display.Billboard.FIXED);
        entity.setTeleportDuration(1);
        entity.setInterpolationDuration(1);
        entity.setInterpolationDelay(0);
        entity.setTransformation(transform(new Vec3(0, 1, 0)));
    }

    // The sword sprite points along its local XY diagonal. Aim the blade along displacement;
    // roll it slightly about its long axis to avoid presenting a thin edge from the side.
    static Transformation transform(Vec3 delta) {
        float yaw = (float) Math.atan2(delta.x(), delta.z());
        float pitch = (float) -Math.atan2(delta.y(), Math.hypot(delta.x(), delta.z()));
        var rotation = new Quaternionf().rotationY(yaw).rotateX(pitch).rotateZ(.35f)
                .rotateY((float) (-Math.PI / 2)).rotateZ((float) (-Math.PI / 4));
        return new Transformation(new Vector3f(), rotation, new Vector3f(1.05f), new Quaternionf());
    }

    private void remove(long id) {
        var visual = active.get(id);
        if (visual == null) return;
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
