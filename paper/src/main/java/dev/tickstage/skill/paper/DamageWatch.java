package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.DamagePipeline;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** One bounded server-wide sample. Keep only immutable values, format when an admin asks. */
final class DamageWatch implements DamagePipeline.Observer {
    private static final int WINDOW = 200, RETENTION = 1200, LIMIT = 12;
    private record Sample(int tick, DamageRequest original, double submitted, DamageResult result) {
        String line() {
            String outcome = switch (result.outcome()) {
                case APPLIED -> String.format(Locale.ROOT, "%.3f", result.healthLost());
                case UNKNOWN -> "未知";
                case IMMUNE -> "免疫";
                case CANCELLED -> "已取消";
            };
            return String.format(Locale.ROOT, "+%dt %s %s → %s  公式 %.3f  提交 %s  掉血 %s",
                    tick, original.skillId(), original.type(), original.target(), original.amount(),
                    submitted == 0 ? "未提交" : String.format(Locale.ROOT, "%.3f", submitted), outcome);
        }
    }

    private final ArrayDeque<Sample> recent = new ArrayDeque<>(LIMIT);
    private UUID caster;
    private int ticks;
    private long total, contacts, submissions, applied, unknown;
    private double confirmedLoss;

    void contact(ObjectEvent event) {
        if (ticks < WINDOW && event.kind() == ObjectEvent.Kind.HIT && event.owner().equals(caster)) contacts++;
    }

    String start(UUID actor) {
        clear();
        caster = actor;
        return "开始记录 " + actor + " 的技能伤害，共 " + WINDOW + " 刻。用 /tskill damage 查看";
    }

    @Override public void completed(DamageRequest original, double submitted, DamageResult result) {
        if (caster == null || ticks >= WINDOW || !caster.equals(original.caster())) return;
        total++;
        if (submitted > 0) submissions++;
        if (result.outcome() == DamageResult.Outcome.UNKNOWN) unknown++;
        if (result.outcome() == DamageResult.Outcome.APPLIED && result.healthLost() > 0) {
            applied++;
            confirmedLoss += result.healthLost();
        }
        if (recent.size() == LIMIT) recent.removeFirst();
        recent.addLast(new Sample(ticks, original, submitted, result));
    }

    void tick() {
        if (caster != null && ++ticks >= RETENTION) clear();
    }

    List<String> describe() {
        if (caster == null) return List.of("用 /tskill damage watch <玩家名或实体UUID> 开始记录技能伤害");
        var lines = new ArrayList<String>();
        lines.add("施法者 " + caster + (ticks < WINDOW ? "  记录中" : "  记录结束") + "  显示最近 "
                + recent.size() + " / " + total + " 次结算" + String.format(Locale.ROOT,
                "  对象碰撞 %d  伤害提交 %d  确认扣血 %d 次共 %.3f  未知 %d",
                contacts, submissions, applied, confirmedLoss, unknown));
        for (var sample : recent) lines.add(sample.line());
        return lines;
    }

    void clear() {
        caster = null;
        ticks = 0;
        total = contacts = submissions = applied = unknown = 0;
        confirmedLoss = 0;
        recent.clear();
    }
}
