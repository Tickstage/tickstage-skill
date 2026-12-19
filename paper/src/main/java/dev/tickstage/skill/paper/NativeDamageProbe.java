package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

import java.util.Locale;

/** Short-lived scope around exactly one synchronous LivingEntity.damage call. */
final class NativeDamageProbe {
    record Evidence(DamageResult observed, String detail, boolean absorptionChanged, boolean possibleFrames) {}

    final NativeDamageProbe parent;
    final DamageRequest request;
    final long generation;
    private final double absorption;
    private int remaining, maximum;
    private EntityDamageEvent match;
    private boolean ambiguous, cancelled;

    NativeDamageProbe(NativeDamageProbe parent, DamageRequest request, long generation, LivingEntity victim) {
        this.parent = parent;
        this.request = request;
        this.generation = generation;
        absorption = absorption(victim);
        try {
            remaining = victim.getNoDamageTicks();
            maximum = victim.getMaximumNoDamageTicks();
        } catch (RuntimeException | LinkageError ignored) {
            remaining = maximum = 0;
        }
    }

    private static double absorption(LivingEntity victim) {
        try { return victim.getAbsorptionAmount(); }
        catch (RuntimeException | LinkageError ignored) { return Double.NaN; }
    }

    void observe(EntityDamageEvent event, boolean nested) {
        try {
            if (!request.target().equals(event.getEntity().getUniqueId())) return;
            // The health delta covers every synchronous change to this victim, even another
            // plugin's nested damage. Never attribute that aggregate to this request.
            if (nested || match != null) {
                ambiguous = true;
                return;
            }
            var source = event.getDamageSource().getCausingEntity();
            if (source == null && event instanceof EntityDamageByEntityEvent by) source = by.getDamager();
            if (source == null || !request.caster().equals(source.getUniqueId())) {
                ambiguous = true;
                return;
            }
            match = event;
            cancelled = event.isCancelled();
        } catch (RuntimeException | LinkageError ignored) {
            ambiguous = true;
        }
    }

    Evidence finish(LivingEntity victim, DamageResult raw) {
        double delta = absorption(victim) - absorption;
        boolean changed = Double.isFinite(delta) && delta != 0;
        String suffix = changed ? String.format(Locale.ROOT, "  吸收变化 %+.3f", delta) : "";
        if (match != null) {
            try {
                if (cancelled != match.isCancelled()) ambiguous = true;
            } catch (RuntimeException | LinkageError ignored) {
                ambiguous = true;
            }
        }
        if (ambiguous)
            return new Evidence(DamageResult.unknown(), "事件归因不明" + suffix, changed, false);
        if (match == null) {
            boolean possible = !changed && raw.outcome() == DamageResult.Outcome.UNKNOWN
                    && maximum > 0 && remaining > maximum / 2;
            String hint = possible ? "  可能处于无敌时间 " + remaining + "/" + maximum + "t" : "";
            return new Evidence(DamageResult.unknown(), "未观测到匹配事件" + hint + suffix, changed, possible);
        }
        if (cancelled) {
            if (changed || raw.outcome() == DamageResult.Outcome.APPLIED)
                return new Evidence(DamageResult.unknown(), "事件取消但数值变化" + suffix, changed, false);
            return new Evidence(new DamageResult(DamageResult.Outcome.CANCELLED, 0),
                    "MONITOR 观测到取消", false, false);
        }
        return new Evidence(raw, "MONITOR 未取消" + suffix, changed, false);
    }
}
