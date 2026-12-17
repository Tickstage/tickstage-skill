package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.offline.OfflinePack;
import dev.tickstage.skill.simulation.SkillSimulation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Replay one accepted cast using the same engine as Paper. All distances are in blocks. */
final class Replay {
    record Definition(String id, String name, int level, String target, int windup,
                      int chargeMin, int chargeMax, int cooldown, int recovery) {
        Definition(Skill s, int level) {
            this(s.id(), s.name(), level, s.target().name().toLowerCase(Locale.ROOT), s.windupTicks(),
                    s.charge() == null ? 0 : s.charge().minTicks(), s.charge() == null ? 0 : s.charge().maxTicks(),
                    s.cooldownTicks(), s.recoveryTicks());
        }
    }

    record Actor(String id, String team, double hp, double maxHp, double x, double y, double z) {
        Vec3 position() { return new Vec3(x, y, z); }
    }
    record Frame(int tick, String phase, long cooldown, long recovery, long charge, int projectiles, int zones,
                 int statuses, Map<String, Double> resources, List<Actor> actors) {}
    record Trace(String schema, Definition skill, int ticks, String mode, List<Frame> frames,
                 List<JsonObject> events, List<String> warnings) {}

    private final SkillSimulation world;
    private final Skill skill;
    private final Preview.Options options;
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final List<Frame> frames = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final Timeline timeline = new Timeline(names, frames);
    private final List<String> resourceKeys;
    private final UUID caster, target;

    static Trace run(OfflinePack pack, Preview.Options options) {
        var skill = pack.skills().get(options.id);
        if (skill == null) throw new IllegalArgumentException("未知技能 " + options.id);
        if (!skill.extensions().isEmpty()) throw new IllegalArgumentException("离线场景无法执行外部动作 " + skill.extensions());
        if (options.level > skill.maxLevel()) throw new IllegalArgumentException("技能等级上限 " + skill.maxLevel());
        var definitions = new TreeMap<>(pack.resources());
        options.resources.forEach((key, value) -> {
            var resource = definitions.get(key);
            if (resource == null) throw new IllegalArgumentException("未定义的资源 " + key);
            definitions.put(key, new ResourceDefinition(resource.max(), value, resource.regenPerSecond(), resource.name()));
        });
        try (var world = options.internal ? SkillSimulation.builtin(options.seed, definitions) : new SkillSimulation(definitions)) {
            return new Replay(world, skill, options).execute(pack);
        }
    }

    private Replay(SkillSimulation world, Skill skill, Preview.Options options) {
        this.world = world;
        this.skill = skill;
        this.options = options;
        resourceKeys = skill.referencedResources().stream().sorted().toList();
        if (resourceKeys.size() > 64) throw new IllegalArgumentException("单次回放最多展示 64 种资源");
        double distance = options.distance == null ? Math.min(4, skill.range() * .75) : options.distance;
        double height = skill.pointTarget() ? Math.min(1, skill.range() * .25) : 0;
        caster = spawn("caster", 0, height, 0, options.caster);
        if (skill.pointTarget()) {
            world.projectileWorld().addObstacle(new Aabb(new Vec3(-128, -1, -128), new Vec3(128, 0, 128)));
            world.face(caster, distance, -height, 0);
        }
        UUID first = null;
        for (int i = 0; i < options.targets; i++) {
            double z = (i % 2 == 1 ? 1 : -1) * ((i + 1) / 2) * 1.35;
            var id = spawn("enemy" + (i + 1), distance, height, z, options.target);
            if (i == 0) first = id;
        }
        var ally = spawn("ally1", skill.allyTarget() ? distance : Math.min(distance, 2),
                height, skill.allyTarget() ? 0 : -2.5, skill.allyTarget() ? options.target : Map.of());
        target = switch (skill.target()) {
            case SELF, AIM, POINT -> null;
            case ALLY -> ally;
            case ENEMY -> first;
        };
    }

    private UUID spawn(String name, double x, double y, double z, Map<String, Double> attributes) {
        boolean enemy = name.startsWith("enemy");
        double max = attributes.getOrDefault("max_health", 100d);
        double hp = attributes.getOrDefault("health", enemy ? max : max * .6);
        var id = world.spawn(enemy ? "enemy" : "party", max, hp, x, y, z);
        names.put(id, name);
        world.setAttribute(id, "attack", 10);
        world.setAttribute(id, "armor", 0);
        attributes.forEach((key, value) -> {
            if (!key.equals("health") && !key.equals("max_health")) world.setAttribute(id, key, value);
        });
        return id;
    }

    private Trace execute(OfflinePack pack) {
        var engine = world.engine();
        var result = engine.cast(caster, target, skill, options.level);
        if (result != CastResult.ACCEPTED) throw new IllegalArgumentException("施法未受理 " + result);
        timeline.action(0, "cast", skill.id());
        boolean released = false, interrupted = false;
        for (int tick = 0; tick <= options.ticks; tick++) {
            if (tick > 0) world.advance(1);
            if (tick == options.release) {
                var release = engine.release(caster);
                if (release != CastResult.ACCEPTED) throw new IllegalArgumentException("第 " + tick + " 刻无法释放 " + release);
            }
            if (tick == options.interrupt) {
                if (!engine.preparing(caster, skill.id()) || !engine.interrupt(caster))
                    throw new IllegalArgumentException("第 " + tick + " 刻没有可打断的准备动作");
                interrupted = true;
                timeline.action(tick, "interrupt", skill.id());
            }
            if (!world.errors().isEmpty()) {
                var failure = world.errors().getFirst();
                throw new IllegalStateException("第 " + failure.tick() + " 刻 " + failure.skillId() + " " + failure.cause());
            }
            if (world.recordedEvents() > Timeline.MAX_EVENTS) throw Timeline.tooMany();
            boolean preparing = engine.preparing(caster, skill.id());
            boolean started = !released && engine.releases() > 0;
            if (!preparing && !interrupted && !released && !started)
                throw new IllegalStateException("第 " + tick + " 刻准备结束，未能通过释放检查");
            if (started) {
                released = true;
                timeline.action(tick, "release", skill.id());
            }
            long charge = engine.chargeTicks(caster);
            long recovery = engine.recoveryRemaining(caster);
            String phase = preparing ? (charge >= 0 ? "charge" : "windup")
                    : started || engine.activeCasts() > 0 ? "release" : recovery > 0 ? "recovery" : "idle";
            var resources = new LinkedHashMap<String, Double>();
            for (var key : resourceKeys) resources.put(key, engine.balance(caster, key));
            var actors = new ArrayList<Actor>();
            names.forEach((id, name) -> {
                var pos = world.position(id);
                actors.add(new Actor(name, name.startsWith("enemy") ? "enemy" : "party", world.health(id),
                        world.attribute(id, "max_health"), pos.x(), pos.y(), pos.z()));
            });
            frames.add(new Frame(tick, phase, engine.cooldownRemaining(caster, skill.id()), recovery, charge,
                    engine.activeProjectiles(), engine.activeZones(), engine.activeStatuses(), resources, actors));
        }
        if (engine.activeCasts() + engine.activeProjectiles() + engine.activeZones() + engine.activeMotions()
                + engine.activeStatuses() > 0) warnings.add("回放结束时仍有技能、状态或运动在执行，可增大 --ticks。");
        var events = timeline.finish(world, pack.effects(), warnings);
        return new Trace("tickstage-skill-preview/v1", new Definition(skill, options.level), options.ticks,
                options.internal ? "internal" : "vanilla", frames, events, warnings);
    }
}
