package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;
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

/** Replay a skill or a timed combo using the same engine as Paper. All distances are in blocks. */
final class Replay {
    record Definition(String id, String name, int level, String target, int windup,
                      int chargeMin, int chargeMax, int cooldown, int recovery) {
        Definition(Skill s, int level) {
            this(s.id(), s.name(), level, s.target().name().toLowerCase(Locale.ROOT), s.windupTicks(),
                    s.charge() == null ? 0 : s.charge().minTicks(), s.charge() == null ? 0 : s.charge().maxTicks(),
                    s.cooldownTicks(), s.recoveryTicks());
        }
    }

    record Actor(String id, String team, double hp, double maxHp, double x, double y, double z, float yaw) {
        Vec3 position() { return new Vec3(x, y, z); }
    }
    record Frame(int tick, int step, String phase, long cooldown, long recovery, long charge, int projectiles, int zones,
                 int statuses, Map<String, Double> resources, List<Actor> actors) {}
    record Sequence(String id, List<Definition> steps) {}
    record Trace(String schema, Definition skill, Sequence combo, int ticks, String mode, List<Frame> frames,
                 List<JsonObject> events, List<String> warnings, Preview.Scene scene) {}

    private final SkillSimulation world;
    private final List<Skill> steps;
    private final Combo combo;
    private final ComboEngine combos = new ComboEngine();
    private int step;
    private boolean pendingRelease;
    private long releases;
    private int lastRelease = -1;
    private final Preview.Options options;
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final List<Frame> frames = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final Timeline timeline = new Timeline(names, frames);
    private final List<String> resourceKeys;
    private final UUID caster, enemy, ally;
    private final double distance;

    static Trace run(OfflinePack pack, Preview.Options options) {
        var combo = options.combo == null ? null : pack.combos().get(options.combo);
        if (options.combo != null && combo == null) throw new IllegalArgumentException("未知连招 " + options.combo);
        var ids = combo == null ? List.of(options.id) : combo.steps().stream().map(Combo.Step::skillId).toList();
        if (ids.size() != options.presses.size() + 1)
            throw new IllegalArgumentException("连招需要 " + (ids.size() - 1) + " 个后续输入");
        var steps = new ArrayList<Skill>();
        for (String id : ids) {
            var skill = pack.skills().get(id);
            if (skill == null) throw new IllegalArgumentException("未知技能 " + id);
            if (!skill.extensions().isEmpty()) throw new IllegalArgumentException("离线场景无法执行外部动作 " + skill.extensions());
            if (options.level > skill.maxLevel()) throw new IllegalArgumentException(id + " 技能等级上限 " + skill.maxLevel());
            steps.add(skill);
        }
        var definitions = new TreeMap<>(pack.resources());
        options.resources.forEach((key, value) -> {
            var resource = definitions.get(key);
            if (resource == null) throw new IllegalArgumentException("未定义的资源 " + key);
            definitions.put(key, new ResourceDefinition(resource.max(), value, resource.regenPerSecond(), resource.name()));
        });
        try (var world = options.internal ? SkillSimulation.builtin(options.seed, definitions) : new SkillSimulation(definitions)) {
            return new Replay(world, steps, combo, options).execute(pack);
        }
    }

    private Replay(SkillSimulation world, List<Skill> steps, Combo combo, Preview.Options options) {
        this.world = world;
        this.steps = steps;
        this.combo = combo;
        this.options = options;
        resourceKeys = steps.stream().flatMap(s -> s.referencedResources().stream()).distinct().sorted().toList();
        if (resourceKeys.size() > 64) throw new IllegalArgumentException("单次回放最多展示 64 种资源");
        double range = steps.stream().mapToDouble(Skill::range).min().orElseThrow();
        distance = options.distance == null ? Math.min(4, range * .75) : options.distance;
        double height = steps.stream().anyMatch(Skill::pointTarget) ? Math.min(1, range * .25) : 0;
        caster = spawn("caster", 0, height, 0, options.caster);
        if (height > 0) world.projectileWorld().addObstacle(new Aabb(new Vec3(-128, -1, -128), new Vec3(128, 0, 128)));
        UUID first = null;
        for (int i = 0; i < options.targets; i++) {
            double z = (i % 2 == 1 ? 1 : -1) * ((i + 1) / 2) * 1.35;
            var id = spawn("enemy" + (i + 1), distance, height, z, options.target);
            if (i == 0) first = id;
        }
        enemy = first;
        boolean friendly = steps.stream().anyMatch(Skill::allyTarget);
        ally = spawn("ally1", friendly ? distance : Math.min(distance, 2),
                height, friendly ? 0 : -2.5, friendly ? options.target : Map.of());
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

    private void cast(int tick, Skill skill) {
        var target = switch (skill.target()) {
            case SELF, AIM, POINT -> null;
            case ALLY -> ally;
            case ENEMY -> enemy;
        };
        if (skill.pointTarget()) world.face(caster, distance, -world.position(caster).y(), 0);
        else if (skill.aimTarget()) world.face(caster, 1, 0, 0);
        var result = world.engine().cast(caster, target, skill, options.level);
        if (result != CastResult.ACCEPTED)
            throw new IllegalArgumentException("第 " + tick + " 刻 " + skill.id() + " 施法未受理 " + result);
        pendingRelease = true;
        timeline.action(tick, "cast", skill.id());
    }

    private void press(int tick, int index) {
        if (combo == null) cast(tick, steps.getFirst());
        else {
            if (combos.pendingStep(caster, combo, 0) != index)
                throw new IllegalArgumentException("第 " + tick + " 刻已错过连招窗口 " + combo.id());
            if (!combos.trigger(caster, combo, id -> {
                cast(tick, steps.get(index));
                return true;
            })) throw new IllegalArgumentException("第 " + tick + " 刻无法推进连招 " + combo.id());
        }
        step = index;
    }

    private void observeRelease(int tick) {
        if (!pendingRelease) return;
        var skill = steps.get(step);
        if (world.engine().preparing(caster, skill.id())) return;
        if (world.engine().releases() == releases)
            throw new IllegalStateException("第 " + tick + " 刻准备结束，未能通过释放检查 " + skill.id());
        releases = world.engine().releases();
        pendingRelease = false;
        lastRelease = tick;
        timeline.action(tick, "release", skill.id());
    }

    private Trace execute(OfflinePack pack) {
        var engine = world.engine();
        for (int tick = 0; tick <= options.ticks; tick++) {
            if (tick > 0) {
                combos.tick();
                world.advance(1);
                observeRelease(tick);
            }
            if (tick == 0) press(tick, 0);
            else if (step < options.presses.size() && tick == options.presses.get(step)) press(tick, step + 1);
            var skill = steps.get(step);
            if (tick == options.release) {
                var release = engine.release(caster);
                if (release != CastResult.ACCEPTED) throw new IllegalArgumentException("第 " + tick + " 刻无法释放 " + release);
            }
            if (tick == options.interrupt) {
                if (!engine.preparing(caster, skill.id()) || !engine.interrupt(caster))
                    throw new IllegalArgumentException("第 " + tick + " 刻没有可打断的准备动作");
                pendingRelease = false;
                timeline.action(tick, "interrupt", skill.id());
            }
            if (!world.errors().isEmpty()) {
                var failure = world.errors().getFirst();
                throw new IllegalStateException("第 " + failure.tick() + " 刻 " + failure.skillId() + " " + failure.cause());
            }
            if (world.recordedEvents() > Timeline.MAX_EVENTS) throw Timeline.tooMany();
            observeRelease(tick);
            long charge = engine.chargeTicks(caster);
            long recovery = engine.recoveryRemaining(caster);
            String phase = pendingRelease ? (charge >= 0 ? "charge" : "windup")
                    : tick == lastRelease || engine.activeCasts() > 0 ? "release" : recovery > 0 ? "recovery" : "idle";
            var resources = new LinkedHashMap<String, Double>();
            for (var key : resourceKeys) resources.put(key, engine.balance(caster, key));
            var actors = new ArrayList<Actor>();
            names.forEach((id, name) -> {
                var pos = world.position(id);
                actors.add(new Actor(name, name.startsWith("enemy") ? "enemy" : "party", world.health(id),
                        world.attribute(id, "max_health"), pos.x(), pos.y(), pos.z(), world.yaw(id)));
            });
            frames.add(new Frame(tick, step, phase, engine.cooldownRemaining(caster, skill.id()), recovery, charge,
                    engine.activeProjectiles(), engine.activeZones(), engine.activeStatuses(), resources, actors));
        }
        if (engine.activeCasts() + engine.activeProjectiles() + engine.activeZones() + engine.activeMotions()
                + engine.activeStatuses() > 0) warnings.add("回放结束时仍有技能、状态或运动在执行，可增大 --ticks。");
        var events = timeline.finish(world, pack.effects(), warnings, options.resourcePack != null);
        var definitions = steps.stream().map(s -> new Definition(s, options.level)).toList();
        var sequence = combo == null ? null : new Sequence(combo.id(), definitions);
        return new Trace("tickstage-skill-preview/v1", definitions.getFirst(), sequence, options.ticks,
                options.internal ? "internal" : "vanilla", frames, events, warnings, null);
    }
}
