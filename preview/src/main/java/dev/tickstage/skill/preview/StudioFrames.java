package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import studio.fx.player.format.Op;
import studio.fx.player.format.Playback;
import studio.fx.player.format.Transform;
import studio.fx.player.runtime.Anchor;
import studio.fx.player.runtime.AnchorPose;
import studio.fx.player.runtime.EffectInstance;
import studio.fx.player.runtime.EndReason;
import studio.fx.player.runtime.FxBackend;
import studio.fx.player.runtime.InstanceManager;
import studio.fx.player.runtime.PlayOptions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** Offline backend for the same effect player used by Paper. No simulated entity IDs escape. */
final class StudioFrames implements FxBackend {
    record Pose(long instance, String effect, String entity, String model, double[] position,
                double[] rotation, double[] scale, Integer brightness, String billboard, double[] anchor) {}

    record Emission(int tick, long instance, String effect, String particle, double[] position, int count,
                    double[] spread, double speed, double size, double[] color, double[] toColor, boolean force) {}
    record Sound(int tick, long instance, String effect, String sound, double[] position,
                 String category, double volume, double pitch) {}

    private static final int MAX_COMMANDS = 16_384;
    private final List<Emission> emissions = new ArrayList<>();
    private final List<Sound> sounds = new ArrayList<>();
    // Distinct instances can occupy the exact same position. Keep identity, not coordinate equality.
    private final Map<AnchorPose, RecordedAnchor> sources = new IdentityHashMap<>();
    private int dropped;

    List<Emission> emissions() { return List.copyOf(emissions); }
    List<Sound> sounds() { return List.copyOf(sounds); }
    int dropped() { return dropped; }

    private static final int MAX_POSES = 16_384;
    private static final PlayOptions HOLD = PlayOptions.DEFAULT.withUntilStopped(true);
    private final Map<Long, UUID> active = new HashMap<>();
    private final Set<Display> live = new LinkedHashSet<>();
    private final List<Replay.Frame> frames;
    private final InstanceManager manager;
    private String error;
    private int tick;
    private long operations;

    StudioFrames(List<Replay.Frame> frames) {
        this.frames = frames;
        manager = new InstanceManager(this, Logger.getLogger(StudioFrames.class.getName()), 128, 128,
                () -> tick, instance -> {
                    active.remove(Long.parseLong(instance.options().tag()));
                    if (instance.endReason() == EndReason.ERROR) error = instance.playback().id();
                });
    }

    List<List<Pose>> render(List<JsonObject> events, Map<String, Playback> effects) {
        var output = new ArrayList<List<Pose>>(frames.size());
        int next = 0, total = 0;
        try {
            for (tick = 0; tick < frames.size(); tick++) {
                sources.clear();
                while (next < events.size() && events.get(next).get("tick").getAsInt() == tick) {
                    var e = events.get(next++);
                    if (!e.get("type").getAsString().equals("fx")) continue;
                    var playback = effects.get(e.get("id").getAsString());
                    if (playback != null) play(e, playback);
                }
                manager.tickAll();
                if (error != null) throw new IllegalArgumentException("Studio 预览指令执行失败 " + error);
                total += live.size();
                if (total > MAX_POSES || live.size() > 512)
                    throw new IllegalArgumentException("三维回放超过展示实体预算，请缩短 --ticks 或减少目标");
                output.add(live.stream().map(d -> d.snapshot(tick)).toList());
            }
            return output;
        } finally {
            manager.stopAll(EndReason.STOPPED);
            sources.clear();
        }
    }

    private void play(JsonObject e, Playback playback) {
        long id = e.get("instance").getAsLong();
        String phase = e.get("phase").getAsString();
        if (phase.equals("stop")) {
            var handle = active.remove(id);
            if (handle != null) manager.stop(handle, EndReason.STOPPED);
            return;
        }
        operations += playback.opCount();
        if (operations > 2_000_000) throw new IllegalArgumentException("三维特效指令过多，请减少目标或缩短回放");
        var anchor = new RecordedAnchor(e, playback.anchorFixed());
        try {
            var options = phase.equals("start") ? HOLD : PlayOptions.DEFAULT;
            var instance = manager.play(playback, anchor, options.withTag(Long.toString(id)));
            if (instance.running()) active.put(id, instance.id());
        } catch (InstanceManager.LimitException budget) {
            throw new IllegalArgumentException(budget.getMessage(), budget);
        }
    }

    private final class RecordedAnchor implements Anchor {
        private final long instance;
        private final String effect;
        private final String owner;
        private final boolean fixed;
        private final AnchorPose initial;
        private final int born = tick;

        RecordedAnchor(JsonObject cue, boolean fixed) {
            instance = cue.get("instance").getAsLong();
            effect = cue.get("id").getAsString();
            owner = cue.get(cue.has("to") ? "to" : "from").getAsString();
            this.fixed = fixed || !cue.has("to");
            initial = new AnchorPose("preview", cue.get("x").getAsDouble(), cue.get("y").getAsDouble(),
                    cue.get("z").getAsDouble(), cue.get("yaw").getAsFloat());
        }

        @Override public AnchorPose pose() {
            var current = currentPose();
            if (current != null) sources.put(current, this);
            return current;
        }

        private AnchorPose currentPose() {
            if (tick == born) return initial;
            for (var actor : frames.get(tick).actors()) {
                if (!owner.equals(actor.id())) continue;
                if (actor.hp() <= 0) return null;
                if (fixed) return initial;
                return new AnchorPose("preview", actor.x(), actor.y(), actor.z(), actor.yaw());
            }
            return null;
        }

        @Override public boolean moves() { return !fixed; }
        @Override public String key() { return owner; }
    }

    private static final class Display implements Handle {
        final long id;
        final String effect;
        final Playback.EntitySpec spec;
        final DisplayMotion motion;
        final boolean followYaw;
        String model;
        AnchorPose anchor;

        Display(EffectInstance owner, Playback.EntitySpec spec, String model, Transform initial,
                AnchorPose anchor, boolean followYaw) {
            this.id = Long.parseLong(owner.options().tag());
            this.effect = owner.playback().id();
            this.spec = spec;
            this.model = model;
            this.motion = new DisplayMotion(initial);
            this.anchor = anchor;
            this.followYaw = followYaw;
        }

        Pose snapshot(int tick) {
            var state = motion.at(tick);
            var pos = anchor.toWorld(state.tx(), state.ty(), state.tz(), followYaw);
            var rotation = DisplayMotion.worldRotation(state.rotation(), followYaw ? anchor.yaw() : 0);
            return new Pose(id, effect, spec.id(), model, pos, rotation, state.scale(), spec.brightness(),
                    spec.billboard(), new double[]{anchor.x(), anchor.y(), anchor.z()});
        }
    }

    @Override public Handle spawn(EffectInstance owner, Playback.EntitySpec spec, String model,
                                  Transform initial, AnchorPose pose, boolean followYaw) {
        var display = new Display(owner, spec, model, initial, pose, followYaw);
        live.add(display);
        return display;
    }

    @Override public void setModel(Handle handle, String model) { ((Display) handle).model = model; }
    @Override public void setTransform(Handle handle, Transform target, int duration) {
        ((Display) handle).motion.change(tick, target, duration);
    }
    @Override public void moveTo(Handle handle, AnchorPose pose, boolean followYaw) { ((Display) handle).anchor = pose; }
    @Override public boolean isAlive(Handle handle) { return live.contains(handle); }
    @Override public void remove(Handle handle) { live.remove(handle); }

    private boolean retainCommand() {
        if (emissions.size() + sounds.size() < MAX_COMMANDS) return true;
        dropped++;
        return false;
    }

    @Override public void particle(AnchorPose pose, Op.Particle op, double[] world) {
        if (!retainCommand()) return;
        var source = sources.get(pose);
        emissions.add(new Emission(tick, source.instance, source.effect, op.particle(), world,
                op.count(), op.spread(), op.speed(), op.size(), op.color(), op.toColor(), op.force()));
    }

    @Override public void sound(AnchorPose pose, Op.Sound op, double[] world) {
        if (!retainCommand()) return;
        var source = sources.get(pose);
        sounds.add(new Sound(tick, source.instance, source.effect, op.sound(), world, op.category(),
                op.volume(), op.pitch()));
    }
}
