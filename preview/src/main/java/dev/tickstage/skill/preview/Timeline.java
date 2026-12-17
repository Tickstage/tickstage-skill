package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.simulation.SkillSimulation;
import dev.tickstage.skill.simulation.SkillSimulation.Cue;
import studio.fx.player.format.Op;
import studio.fx.player.format.Playback;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Merge observed world events and Studio commands at their actual ticks. Positions are world anchors. */
final class Timeline {
    static final int MAX_EVENTS = 20_000;
    private final Map<UUID, String> names;
    private final List<Replay.Frame> frames;
    private final List<JsonObject> events = new ArrayList<>();
    private final Map<String, Map<Integer, int[]>> summaries = new HashMap<>();

    Timeline(Map<UUID, String> names, List<Replay.Frame> frames) {
        this.names = names;
        this.frames = frames;
    }

    static IllegalArgumentException tooMany() {
        return new IllegalArgumentException("回放事件超过 " + MAX_EVENTS + " 条，请减少目标或缩短 --ticks");
    }

    private JsonObject event(long tick, String type) {
        if (events.size() >= MAX_EVENTS) throw tooMany();
        var e = new JsonObject();
        e.addProperty("tick", tick);
        e.addProperty("type", type);
        events.add(e);
        return e;
    }

    void action(int tick, String type, String id) {
        event(tick, type).addProperty("id", id);
    }

    private static void place(JsonObject e, Vec3 position) {
        e.addProperty("x", position.x());
        e.addProperty("y", position.y());
        e.addProperty("z", position.z());
    }

    private JsonObject impact(long tick, String type, UUID from, UUID to, double amount, double actual) {
        var e = event(tick, type);
        e.addProperty("from", names.get(from));
        e.addProperty("to", names.get(to));
        e.addProperty("amount", amount);
        e.addProperty("actual", actual);
        return e;
    }

    private Replay.Actor actor(UUID id, int tick) {
        var name = names.get(id);
        for (var actor : frames.get(tick).actors()) if (actor.id().equals(name)) return actor;
        throw new IllegalStateException("回放中找不到角色 " + id);
    }

    private void boundary(SkillSimulation.Boundary b) {
        var e = event(b.tick(), "boundary");
        place(e, b.point() != null ? b.point().position() : actor(b.center(), (int) b.tick()).position());
        switch (b.shape()) {
            case AreaShape.Box box -> {
                e.addProperty("id", "box");
                e.addProperty("width", box.width());
                e.addProperty("depth", box.depth());
            }
            case AreaShape.Sphere ball -> e.addProperty("radius", ball.radius());
            case AreaShape.Cylinder column -> e.addProperty("radius", column.radius());
            default -> throw new IllegalStateException("未知法阵形状");
        }
    }

    List<JsonObject> finish(SkillSimulation world, Map<String, Playback> effects, List<String> warnings, boolean withModels) {
        for (var trail : world.projectileWorld().trails()) {
            var e = event(trail.tick(), "trail");
            e.addProperty("from", names.get(trail.owner()));
            place(e, trail.from());
            e.addProperty("endX", trail.to().x());
            e.addProperty("endY", trail.to().y());
            e.addProperty("endZ", trail.to().z());
        }
        var lastHit = new HashMap<UUID, Long>();
        boolean warned = false;
        for (var hit : world.hits()) {
            var r = hit.request();
            var previous = lastHit.put(r.target(), hit.tick());
            if (!warned && previous != null && previous == hit.tick()) {
                warned = true;
                warnings.add("第 " + hit.tick() + " 刻同一目标受到多次伤害。离线模拟逐次扣血，"
                        + "实服可能受无敌帧影响。可用 /tskill damage watch <施法者> 对照实际掉血。");
            }
            impact(hit.tick(), "hit", r.caster(), r.target(), r.amount(), hit.healthLost()).addProperty("id", r.skillId());
        }
        for (var h : world.heals()) impact(h.tick(), "heal", h.source(), h.recipient(), h.requested(), h.restored());
        for (var b : world.boundaries()) boundary(b);
        var cues = world.cues();
        var stops = new HashMap<Long, Long>();
        for (var cue : cues) if (cue.phase().equals("stop")) stops.put(cue.instance(), cue.tick());
        for (var cue : cues) {
            var e = event(cue.tick(), "fx");
            place(e, cue.position());
            e.addProperty("id", cue.id());
            e.addProperty("instance", cue.instance());
            e.addProperty("yaw", cue.yaw());
            e.addProperty("phase", cue.phase());
            e.addProperty("from", names.get(cue.caster()));
            if (cue.anchor() != null) e.addProperty("to", names.get(cue.anchor()));
            var playback = effects.get(cue.id());
            if (playback != null && !cue.phase().equals("stop"))
                studio(playback, cue, stops.getOrDefault(cue.instance(), Long.MAX_VALUE));
        }
        if (!summaries.isEmpty()) warnings.add(withModels
                ? "3D 视图按刻显示模型和粒子发射位置。声音只记录触发信息，未模拟客户端光影。"
                : "Studio 显示锚点和各刻指令数量。可用 --resource-pack 加载三维模型。");
        events.sort(Comparator.comparingInt(e -> e.get("tick").getAsInt()));
        return events;
    }

    private void studio(Playback playback, Cue cue, long stop) {
        var counts = summaries.computeIfAbsent(cue.id(), id -> summarize(playback));
        for (var entry : counts.entrySet()) {
            int tick = (int) cue.tick() + entry.getKey();
            // Tick zero executes synchronously. A later stop precedes the player's update on that tick.
            if (tick >= frames.size() || (tick > cue.tick() && tick >= stop)) break;
            var position = cue.position();
            if (cue.anchor() != null && tick > cue.tick()) {
                var anchor = actor(cue.anchor(), tick);
                if (anchor.hp() <= 0) break;
                if (!playback.anchorFixed()) position = anchor.position();
            }
            for (int i = 0; i < Op.ORDER.length; i++) {
                int count = entry.getValue()[i];
                if (count == 0) continue;
                var e = event(tick, "studio");
                e.addProperty("id", cue.id());
                e.addProperty("instance", cue.instance());
                e.addProperty("phase", Op.ORDER[i]);
                e.addProperty("count", count);
                place(e, position);
            }
        }
    }

    private static Map<Integer, int[]> summarize(Playback playback) {
        var counts = new TreeMap<Integer, int[]>();
        playback.timeline().forEach((tick, ops) -> {
            if (tick > playback.durationTicks() || tick > playback.timeoutTicks()) return;
            var totals = new int[Op.ORDER.length];
            for (var op : ops) {
                int i = switch (op) {
                    case Op.Spawn ignored -> 0;
                    case Op.Model ignored -> 1;
                    case Op.TransformTo ignored -> 2;
                    case Op.Particle ignored -> 3;
                    case Op.Sound ignored -> 4;
                    case Op.Despawn ignored -> 5;
                };
                totals[i]++;
            }
            counts.put(tick, totals);
        });
        return counts;
    }
}
