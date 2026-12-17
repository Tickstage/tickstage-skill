package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** Main-thread HUD for recent player inputs. Uses the engine clock and never issues commands. */
final class SkillFeedback {
    private static final int MAX_VIEWERS = 512;
    private static final int AFTER_RELEASE = 20;
    private static final int BAR_WIDTH = 10;
    private final LinkedHashMap<UUID, Notice> viewers = new LinkedHashMap<>();
    private final SkillEngine engine;
    private final Map<String, String> labels;
    private final BiPredicate<UUID, Component> send;
    private final DecimalFormat balance = new DecimalFormat("0.#", DecimalFormatSymbols.getInstance(Locale.ROOT));
    private boolean enabled;
    private boolean warned;

    SkillFeedback(Server server, SkillEngine engine, Map<String, String> labels, boolean enabled) {
        this(engine, labels, enabled, (id, text) -> {
            var player = server.getPlayer(id);
            if (player == null || !player.isOnline()) return false;
            player.sendActionBar(text);
            return true;
        });
    }

    SkillFeedback(SkillEngine engine, Map<String, String> labels, boolean enabled, BiPredicate<UUID, Component> send) {
        this.engine = engine;
        this.labels = Map.copyOf(labels);
        this.enabled = enabled;
        this.send = send;
    }

    /** True when the initial message reached the HUD, including one-shot notices. */
    boolean show(UUID actor, Skill skill, CastResult result) {
        return show(actor, skill, result, true);
    }

    boolean show(UUID actor, Skill skill, CastResult result, boolean showManaFallback) {
        if (!enabled || (result != CastResult.ACCEPTED && result != CastResult.COOLDOWN
                && result != CastResult.INSUFFICIENT_RESOURCE)) return false;
        var notice = new Notice(actor, skill, result, resource(skill, showManaFallback));
        viewers.putLast(actor, notice);
        if (viewers.size() > MAX_VIEWERS) viewers.pollFirstEntry();
        update(notice);
        return notice.last != null;
    }

    // One balance lookup per render. Pick a stable key even for a multi-resource skill.
    private String resource(Skill skill, boolean showManaFallback) {
        Set<String> keys = skill.cost().isEmpty() ? skill.casterResources() : skill.cost().keySet();
        if (keys.contains("mana") && labels.containsKey("mana")) return "mana";
        String first = null;
        for (String key : keys)
            if (labels.containsKey(key) && (first == null || key.compareTo(first) < 0)) first = key;
        return first == null && showManaFallback && labels.containsKey("mana") ? "mana" : first;
    }

    /** Refresh the active notice on a passive gain, without replacing charge or cooldown feedback. */
    void passive(UUID actor, Skill skill) {
        if (!enabled || skill.casterResources().isEmpty()) return;
        var notice = viewers.get(actor);
        if (notice != null) {
            if (notice.fallback && !engine.preparing(actor, notice.id)) {
                String key = resource(skill, false);
                if (key != null && skill.casterResources().contains(key)) notice.resource = key;
            }
            if (notice.resource != null && skill.casterResources().contains(notice.resource)) update(notice);
            return;
        }
        String key = resource(skill, false);
        if (key == null || !skill.casterResources().contains(key) || engine.preparing(actor, skill.id())) return;
        try {
            var text = Component.text(skill.name(), WHITE).append(balance(actor, key));
            if (enabled && !viewers.containsKey(actor)) send.test(actor, text);
        } catch (RuntimeException failure) {
            warn(failure);
        }
    }

    private Component balance(UUID actor, String key) {
        String name = labels.get(key);
        try {
            return Component.text("  " + name + " " + balance.format(engine.balance(actor, key)), AQUA);
        } catch (RuntimeException unavailable) {
            return Component.text("  " + name + "未知", GRAY);
        }
    }

    void tick() {
        if (viewers.isEmpty() || engine.currentTick() % 2 != 0) return;
        // Sending can synchronously disconnect a player or disable the plugin.
        for (var notice : viewers.values().toArray(Notice[]::new)) {
            if (viewers.get(notice.actor) == notice) update(notice);
        }
    }

    private void update(Notice notice) {
        try {
            if (!render(notice)) viewers.remove(notice.actor, notice);
        } catch (RuntimeException error) {
            viewers.remove(notice.actor, notice);
            warn(error);
        }
    }

    private void warn(RuntimeException error) {
        if (warned) return;
        warned = true;
        System.getLogger(SkillFeedback.class.getName()).log(System.Logger.Level.WARNING,
                "技能提示发送失败，已停止该玩家本次提示", error);
    }

    private boolean render(Notice notice) {
        UUID actor = notice.actor;
        long now = engine.currentTick();
        if (now >= notice.expires) return false;
        Component text = notice.title;
        boolean keep;
        if (notice.result == CastResult.INSUFFICIENT_RESOURCE) {
            text = text.append(Component.text("资源不足", RED));
            keep = false;
        } else if (notice.expires == Long.MAX_VALUE && engine.preparing(actor, notice.id)) {
            long held = engine.chargeTicks(actor);
            if (held < 0) {
                if (notice.last != null) return true;
                text = text.append(Component.text("准备中", YELLOW));
            } else {
                text = text.append(charge(notice.charge, held));
            }
            keep = true;
        } else {
            long remaining = engine.cooldownRemaining(actor, notice.id);
            if (notice.expires == Long.MAX_VALUE) notice.expires = now + AFTER_RELEASE;
            keep = remaining > 0;
            text = text.append(keep ? Component.text("冷却 " + seconds(remaining) + " 秒", GOLD)
                    : Component.text("就绪", GREEN));
        }
        if (notice.resource != null) {
            text = text.append(balance(actor, notice.resource));
            if (viewers.get(actor) != notice) return false;
        }
        if (!text.equals(notice.last) || now - notice.lastSent >= 20) {
            if (!send.test(actor, text)) return false;
            notice.last = text;
            notice.lastSent = now;
        }
        return keep;
    }

    private static Component charge(Charge charge, long held) {
        boolean ready = held >= charge.minTicks();
        int filled = (int) Math.min(BAR_WIDTH, held * BAR_WIDTH / charge.maxTicks());
        return Component.text("蓄力 ", YELLOW)
                .append(Component.text("■".repeat(filled), ready ? GREEN : GOLD))
                .append(Component.text("□".repeat(BAR_WIDTH - filled), DARK_GRAY))
                .append(ready ? Component.text(" 可释放", GREEN)
                        : Component.text(" " + seconds(charge.minTicks() - held) + " 秒后可释放", YELLOW));
    }

    private static String seconds(long ticks) {
        long tenths = Math.ceilDiv(ticks, 2);
        return tenths / 10 + "." + tenths % 10;
    }

    // Do not send an empty ActionBar on removal, which could erase another plugin's message.
    boolean interrupted(UUID actor) {
        var notice = viewers.remove(actor);
        if (notice == null || !enabled) return false;
        try {
            return send.test(actor, notice.title.append(Component.text("已打断", GRAY)));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    void forget(UUID actor) { viewers.remove(actor); }

    void close() {
        enabled = false;
        viewers.clear();
    }

    int size() { return viewers.size(); }

    private static final class Notice {
        final UUID actor;
        final String id;
        final Component title;
        final Charge charge;
        final CastResult result;
        final boolean fallback;
        String resource;
        long expires = Long.MAX_VALUE;
        long lastSent;
        Component last;

        Notice(UUID actor, Skill skill, CastResult result, String resource) {
            this.resource = resource;
            this.fallback = skill.cost().isEmpty() && skill.casterResources().isEmpty();
            this.actor = actor;
            this.id = skill.id();
            this.title = Component.text(skill.name() + "  ", WHITE);
            this.charge = skill.charge();
            this.result = result;
        }
    }
}
