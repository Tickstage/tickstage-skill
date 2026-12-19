package dev.tickstage.skill.preview;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.offline.OfflinePack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Generate ordinary scenario input from compiled actions, including fragment and local expansions. */
final class ChaseScenario {
    private ChaseScenario() {}

    private static Skill select(List<Skill> matches, String purpose, String hint) {
        if (matches.size() > 1)
            throw new IllegalArgumentException("发现多个" + purpose + "技能 " + matches.stream().map(Skill::id).toList()
                    + "，请为各组分配独立的 group，或手工指定场景中的 cast.skill");
        if (matches.isEmpty()) throw new IllegalArgumentException(hint);
        return matches.getFirst();
    }

    private static List<Skill> commands(List<Skill> skills, Action.Spawn spawn, String state, Skill.Target target) {
        return skills.stream().filter(skill -> skill.target() == target && skill.release().stream()
                .anyMatch(action -> action instanceof Action.Command command
                        && spawn.spec().group().equals(command.group())
                        && state.equals(spawn.spec().verbs().get(command.verb())))).toList();
    }

    private static int prep(Skill skill) {
        return skill.windupTicks() + (skill.charge() == null ? 0 : skill.charge().maxTicks());
    }

    private static int waitAfter(Skill skill) {
        long delay = 0;
        for (var action : skill.release()) {
            if (action instanceof Action.Delay step) delay += step.ticks();
            if (action instanceof Action.Repeat repeat) delay += (long) repeat.intervalTicks() * (repeat.count() - 1);
            if (action instanceof Action.Chain chain) delay += (long) chain.intervalTicks() * chain.maxTargets();
        }
        return (int) Math.min(1201, Math.max(delay + 1, skill.recoveryTicks()));
    }

    static JsonObject generate(OfflinePack pack, String group) {
        var skills = pack.skills().values().stream().sorted(Comparator.comparing(Skill::id)).toList();
        var summon = select(skills.stream().filter(s -> s.selfTarget() && s.release().stream()
                .anyMatch(a -> a instanceof Action.Spawn spawn && spawn.spec().group().equals(group))).toList(),
                "召唤", "找不到 " + group + " 的自身召唤技能。请核对 spawn.group 和 target: self");
        var spawn = summon.release().stream().filter(Action.Spawn.class::isInstance)
                .map(Action.Spawn.class::cast).findFirst().orElseThrow();
        var spec = spawn.spec();
        var motion = spec.motion();
        if (motion == null || !spec.initial().equals("orbit"))
            throw new IllegalArgumentException("自动追击场景要求运动对象。请设置 spawn.motion 和 initial: orbit，警戒组可手写场景");
        var attack = select(commands(skills, spawn, "seek", Skill.Target.ENEMY), "追击",
                "找不到 " + group + " 的追击技能。请将 spawn.verbs 中的动词映射到 seek，使用相同 group 和 verb 的敌方目标 command");
        var layouts = commands(skills, spawn, "formation", Skill.Target.SELF);
        var steps = new ArrayList<Map<String, Object>>();
        int born = prep(summon);
        steps.add(Map.of("tick", 0, "cast", Map.of("actor", "hero", "skill", summon.id())));
        steps.add(Map.of("tick", born, "assert", Map.of("actor", "hero", "group", group, "objects", spawn.count())));
        int ready = born + waitAfter(summon);
        if (!layouts.isEmpty()) {
            var line = select(layouts, "列阵", "");
            steps.add(Map.of("tick", ready, "cast", Map.of("actor", "hero", "skill", line.id())));
            int duration = motion.formation() == null ? 15 : motion.formation().duration();
            if (!motion.stages().isEmpty()) {
                var last = motion.stages().getLast();
                duration = last.tick() + last.formation().duration();
            }
            int formed = ready + prep(line) + duration;
            var check = new JsonObject();
            check.addProperty("actor", "hero");
            check.addProperty("group", group);
            check.addProperty("state", "formation");
            if (spawn.count() > 1) check.addProperty("minSpacing", .05);
            steps.add(Map.of("tick", formed, "assert", check));
            ready += prep(line) + Math.max(waitAfter(line), duration);
        }
        int launched = ready + prep(attack);
        int finalLaunch = launched + motion.aimTicks() + (spawn.count() - 1) * motion.stagger() + 1;
        if (finalLaunch >= born + spec.lifetimeTicks() || finalLaunch > 1200)
            throw new IllegalArgumentException("最后一个对象预计第 " + finalLaunch + " 刻出击，需早于到期刻 "
                    + (born + spec.lifetimeTicks()) + " 且不超过 1200 刻。请延长 lifetime 或缩短 stages、aimTicks、stagger");
        double distance = Math.min(12, Math.min(attack.range(), motion.range()) * .8);
        steps.add(Map.of("tick", ready, "cast", Map.of("actor", "hero", "skill", attack.id(), "target", "dummy")));
        int limit = Math.min(1200, Math.min(born + spec.lifetimeTicks(), finalLaunch + 60
                + (int) Math.ceil(2 * (distance + 24) / motion.speed())));
        steps.add(Map.of("tick", limit, "assert", Map.of("actor", "hero", "group", group, "contacts", spawn.count(),
                "damaged", motion.damage() > 0 ? spawn.count() : 0)));
        var actors = List.of(Map.of("id", "hero", "team", "blue", "at", List.of(0, 0, 0)),
                Map.of("id", "dummy", "team", "red", "health", 1000000, "at", List.of(distance, 0, 0),
                        "hitbox", List.of(.6, 1.8)));
        return new Gson().toJsonTree(Map.of("ticks", limit, "actors", actors, "steps", steps)).getAsJsonObject();
    }
}
