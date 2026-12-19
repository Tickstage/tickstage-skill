package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.object.ObjectEngine.Pose;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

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
    private final int limit;
    private final boolean sounds;
    private final Consumer<ItemDisplay> equip;
    private final Map<Long, Visual> active = new HashMap<>();
    private final Map<Long, Cue> pending = new HashMap<>();
    private boolean closed;
    private long failures;

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds) {
        this(server, log, limit, sounds, display -> display.setItemStack(new ItemStack(Material.IRON_SWORD)));
    }

    ObjectDisplays(Server server, Logger log, int limit, boolean sounds, Consumer<ItemDisplay> equip) {
        this.server = server;
        this.log = log;
        this.limit = Math.clamp(limit, 0, 512);
        this.sounds = sounds;
        this.equip = equip;
    }

    int size() { return active.size(); }
    int limit() { return limit; }
    long failures() { return failures; }

    @Override public void accept(ObjectEvent event) {
        if (!sounds || closed || limit == 0) return;
        Cue cue = switch (event.kind()) {
            case SPAWNED -> Cue.SPAWN;
            case HIT -> Cue.HIT;
            case STATE_CHANGED -> event.verb() != null && event.state().equals("return") ? Cue.RECALL : null;
            default -> null;
        };
        if (cue != null && (pending.size() < limit || pending.containsKey(event.objectId())))
            pending.put(event.objectId(), cue);
    }

    void tick(List<Pose> poses) {
        if (closed || limit == 0 || poses.isEmpty() && active.isEmpty() && pending.isEmpty()) return;
        var wanted = new HashSet<Long>();
        for (var pose : poses) {
            if (wanted.size() == limit) break;
            wanted.add(pose.id());
        }
        // Release old slots first, even if all previous objects expired on the same tick.
        for (var id : List.copyOf(active.keySet())) if (!wanted.contains(id)) remove(id);
        var voices = new HashSet<Voice>();
        for (var pose : poses) {
            if (closed || !wanted.contains(pose.id())) break;
            try {
                var location = sync(pose);
                var cue = pending.get(pose.id());
                if (location != null && cue != null && voices.size() < 16 && voices.add(new Voice(pose.owner(), cue)))
                    location.getWorld().playSound(location, cue.key, SoundCategory.PLAYERS, .4f, cue.pitch);
            } catch (RuntimeException failure) {
                failed(failure);
            }
        }
        pending.clear();
    }

    private Location sync(Pose pose) {
        if (!(server.getEntity(pose.owner()) instanceof LivingEntity owner) || !owner.isValid() || owner.isDead()) {
            remove(pose.id());
            return null;
        }
        var world = owner.getWorld();
        var pos = pose.position();
        var at = new Location(world, pos.x(), pos.y(), pos.z());
        if (!world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
            remove(pose.id());
            return null;
        }
        var previous = active.get(pose.id());
        if (previous != null && (!previous.entity.isValid() || previous.entity.getWorld() != world)) {
            remove(pose.id());
            previous = null;
        }
        if (previous == null) {
            var entity = world.spawn(at, ItemDisplay.class, this::initialize);
            if (closed || !entity.isValid()) {
                entity.remove();
                return null;
            }
            active.put(pose.id(), new Visual(entity, pos));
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
        var visual = active.remove(id);
        if (visual != null) {
            try { visual.entity.remove(); }
            catch (RuntimeException failure) { failed(failure); }
        }
    }

    private void failed(RuntimeException error) {
        if (++failures == 1) log.log(Level.WARNING, "运动对象展示异常，技能继续执行", error);
    }

    @Override public void close() {
        closed = true;
        pending.clear();
        for (var id : List.copyOf(active.keySet())) remove(id);
    }
}
