package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.paper.api.TickstageSkillApi.DamageEntry;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.DamagePipeline;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** One bounded server-wide sample. Keep only immutable values, format when an admin asks. */
final class DamageWatch implements DamagePipeline.Observer, Listener {
    private static final int WINDOW = 200, RETENTION = 1200, LIMIT = 12;
    private record Sample(int tick, DamageRequest original, double submitted, DamageResult result, String detail) {
        private static String id(long value) { return value == 0 ? "未知" : Long.toString(value); }

        String line() {
            String outcome = switch (result.outcome()) {
                case APPLIED -> String.format(Locale.ROOT, "%.3f", result.healthLost());
                case UNKNOWN -> "未知";
                case IMMUNE -> "免疫";
                case CANCELLED -> "已取消";
            };
            return String.format(Locale.ROOT, "+%dt %s %s → %s  公式 %.3f  提交 %s  掉血 %s",
                    tick, original.skillId(), original.type(), original.target(), original.amount(),
                    submitted == 0 ? "未提交" : String.format(Locale.ROOT, "%.3f", submitted), outcome)
                    + "  castId=" + id(original.castId()) + " objectId=" + id(original.objectId())
                    + (detail.isEmpty() ? "" : "  " + detail);
        }
    }

    final CombatEvents events = new CombatEvents();
    final CastDamageLedger ledger = new CastDamageLedger();
    private final ArrayDeque<Sample> recent = new ArrayDeque<>(LIMIT);
    private UUID caster;
    private int ticks;
    private long total, contacts, submissions, applied, unknown;
    private double confirmedLoss;
    private long generation, cancelled, absorptionChanges, possibleFrames;
    private NativeDamageProbe current;
    private DamageResult pendingResult;
    private NativeDamageProbe.Evidence pending;

    // The pipeline calls completed synchronously with the exact result returned by the
    // committer. Match by identity, never by amount or IDs (a resolver may rewrite amount).
    boolean recording(DamageRequest request) {
        return caster != null && ticks < WINDOW && caster.equals(request.caster());
    }

    private boolean observing(DamageRequest request) {
        return ledger.tracks(request.castId()) || events.damage.interested(request.caster());
    }

    NativeDamageProbe begin(DamageRequest request, LivingEntity victim) {
        if (!recording(request) && !observing(request)) return null;
        return current = new NativeDamageProbe(current, request, generation, victim);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void damage(EntityDamageEvent event) {
        for (var scope = current; scope != null; scope = scope.parent)
            scope.observe(event, scope != current);
    }

    void end(NativeDamageProbe scope, LivingEntity victim, DamageResult result) {
        if (scope == null) return;
        current = scope.parent;
        if (result == null || (scope.generation != generation && !observing(scope.request))) return;
        pending = scope.finish(victim, result);
        pendingResult = result;
    }

    void delegated(DamageRequest request, DamageResult result) {
        if (!recording(request) && !observing(request)) return;
        pending = new NativeDamageProbe.Evidence(result, "外部服务回执", false, false);
        pendingResult = result;
    }


    void contact(ObjectEvent event) {
        if (ticks < WINDOW && event.kind() == ObjectEvent.Kind.HIT && event.owner().equals(caster)) contacts++;
        events.objects.publish(event.owner(), event);
    }

    String start(UUID actor) {
        clear();
        caster = actor;
        return "开始记录 " + actor + " 的技能伤害，共 " + WINDOW + " 刻。用 /tskill damage 查看";
    }

    @Override public void completed(DamageRequest original, double submitted, DamageResult result) {
        var evidence = result == pendingResult ? pending : null;
        pendingResult = null;
        pending = null;
        boolean tracked = ledger.tracks(original.castId());
        if (tracked || events.damage.interested(original.caster())) {
            var entry = new DamageEntry(original, submitted, evidence == null ? result : evidence.observed(),
                    evidence != null && evidence.absorptionChanged(), evidence != null && evidence.possibleFrames(),
                    evidence == null ? "" : evidence.detail());
            if (tracked) ledger.append(entry);
            events.damage.publish(original.caster(), entry);
        }
        if (!recording(original)) return;
        if (evidence != null) {
            result = evidence.observed();
            if (evidence.absorptionChanged()) absorptionChanges++;
            if (evidence.possibleFrames()) possibleFrames++;
        }
        if (result.outcome() == DamageResult.Outcome.CANCELLED) cancelled++;
        total++;
        if (submitted > 0) submissions++;
        if (result.outcome() == DamageResult.Outcome.UNKNOWN) unknown++;
        if (result.outcome() == DamageResult.Outcome.APPLIED && result.healthLost() > 0) {
            applied++;
            confirmedLoss += result.healthLost();
        }
        if (recent.size() == LIMIT) recent.removeFirst();
        recent.addLast(new Sample(ticks, original, submitted, result, evidence == null ? "" : evidence.detail()));
    }

    void tick() {
        ledger.tick();
        if (caster != null && ++ticks >= RETENTION) clear();
    }

    List<String> describe() {
        if (caster == null) return List.of("用 /tskill damage watch <玩家名或实体UUID> 开始记录技能伤害");
        var lines = new ArrayList<String>();
        lines.add("施法者 " + caster + (ticks < WINDOW ? "  记录中" : "  记录结束") + "  显示最近 "
                + recent.size() + " / " + total + " 次结算" + String.format(Locale.ROOT,
                "  对象碰撞 %d  伤害提交 %d  确认扣血 %d 次共 %.3f  未知 %d",
                contacts, submissions, applied, confirmedLoss, unknown)
                + "  取消 " + cancelled + "  吸收变化 " + absorptionChanges + "  疑似无敌时间 " + possibleFrames);
        for (var sample : recent) lines.add(sample.line());
        return lines;
    }

    void clear() {
        generation++;
        pending = null;
        pendingResult = null;
        cancelled = absorptionChanges = possibleFrames = 0;
        caster = null;
        ticks = 0;
        total = contacts = submissions = applied = unknown = 0;
        confirmedLoss = 0;
        recent.clear();
    }
}
