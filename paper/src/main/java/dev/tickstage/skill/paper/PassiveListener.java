package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.passive.PassiveQueue;
import dev.tickstage.skill.core.passive.PassiveTrigger;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.function.ToIntBiFunction;

final class PassiveListener implements Listener {
    private static final String USE = "tickstage.skill.use";
    private final Server server;
    private CastMetrics metrics;
    private final BooleanSupplier dealingDamage;
    private final ToIntBiFunction<UUID, Skill> levels;
    private final BiConsumer<UUID, Skill> accepted;
    private final PassiveQueue queue = new PassiveQueue(1024);
    private Map<PassiveTrigger, List<Passive>> byTrigger = Map.of();
    private Map<String, Skill> skills = Map.of();
    private boolean closed;

    PassiveListener(Server server, SkillEngine engine, BooleanSupplier dealingDamage,
                    ToIntBiFunction<UUID, Skill> levels) {
        this(server, new CastMetrics(engine, 1), dealingDamage, levels);
    }

    PassiveListener(Server server, CastMetrics metrics, BooleanSupplier dealingDamage,
                    ToIntBiFunction<UUID, Skill> levels) {
        this(server, metrics, dealingDamage, levels, (actor, skill) -> {});
    }

    PassiveListener(Server server, CastMetrics metrics, BooleanSupplier dealingDamage,
                    ToIntBiFunction<UUID, Skill> levels, BiConsumer<UUID, Skill> accepted) {
        this.accepted = accepted;
        this.levels = levels;
        this.server = server;
        this.metrics = metrics;
        this.dealingDamage = dealingDamage;
    }

    void reload(List<Passive> rules, Map<String, Skill> skills) {
        reload(rules, skills, null);
    }

    void reload(List<Passive> rules, Map<String, Skill> skills, java.util.Set<String> retired) {
        if (closed) return;
        var index = new EnumMap<PassiveTrigger, List<Passive>>(PassiveTrigger.class);
        for (Passive rule : rules) {
            if (!skills.containsKey(rule.skillId())) throw new IllegalArgumentException("未知被动技能 " + rule.skillId());
            index.computeIfAbsent(rule.trigger(), ignored -> new ArrayList<>()).add(rule);
        }
        this.skills = Map.copyOf(skills);
        byTrigger = index;
        if (retired == null) queue.clear();
        else queue.clearSkills(retired);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void damage(EntityDamageByEntityEvent event) {
        if (!server.isPrimaryThread() || byTrigger.isEmpty() || event.isCancelled()
                || event.getCause() != DamageCause.ENTITY_ATTACK || dealingDamage.getAsBoolean()) return;
        double damage = event.getFinalDamage();
        if (!(damage > 0) || !Double.isFinite(damage)) return;
        var attacker = event.getDamager();
        var victim = event.getEntity();
        var source = event.getDamageSource();
        if (source.isIndirect() || !attacker.equals(source.getDirectEntity())
                || !attacker.equals(source.getCausingEntity()) || attacker.equals(victim)) return;
        if (attacker instanceof Player player && victim instanceof Enemy enemy) {
            offer(player, enemy, PassiveTrigger.MELEE_HIT);
        } else if (victim instanceof Player player && attacker instanceof Enemy enemy) {
            offer(player, enemy, PassiveTrigger.DAMAGED);
        }
    }

    private static String permission(Passive rule) { return "tickstage.skill.passive." + rule.id(); }

    static boolean permitted(Player player, Passive rule) {
        String exact = permission(rule);
        return player.hasPermission(USE) && (player.isPermissionSet(exact)
                ? player.hasPermission(exact) : player.hasPermission("tickstage.skill.passives"));
    }

    List<String> diagnose(Player player) {
        var lines = new ArrayList<String>();
        lines.add(player.getName() + " · " + USE + "=" + player.hasPermission(USE)
                + " · tickstage.skill.passives=" + player.hasPermission("tickstage.skill.passives"));
        if (byTrigger.isEmpty()) lines.add("未加载被动规则");
        for (var rules : byTrigger.values()) for (var rule : rules) {
            var skill = skills.get(rule.skillId());
            int level = levels.applyAsInt(player.getUniqueId(), skill);
            String result = !player.hasPermission(USE) ? "缺少使用权限"
                    : !permitted(player, rule) ? "被动未授权"
                    : level < 0 ? "等级服务不可用" : level == 0 ? "未授予技能" : "已授权 Lv." + level;
            lines.add(rule.trigger() + " → " + rule.skillId() + " · " + permission(rule)
                    + (player.isPermissionSet(permission(rule)) ? "=" + player.hasPermission(permission(rule)) : "（继承）")
                    + " · " + result);
        }
        return lines;
    }

    private void offer(Player player, Enemy enemy, PassiveTrigger trigger) {
        var rules = byTrigger.get(trigger);
        if (rules == null || !player.hasPermission(USE)) return;
        for (var rule : rules) {
            if (!permitted(player, rule)) continue;
            if (closed) return;
            if (levels.applyAsInt(player.getUniqueId(), skills.get(rule.skillId())) > 0 && !closed)
                queue.offer(player.getUniqueId(), enemy.getUniqueId(), rule);
        }
    }

    void tick() {
        if (closed || !server.isPrimaryThread() || queue.size() == 0 || dealingDamage.getAsBoolean()) return;
        queue.drain(this::cast);
    }

    private void cast(UUID actor, UUID other, Passive passive) {
        Player player = server.getPlayer(actor);
        if (player == null || !player.isOnline() || !player.isValid() || player.isDead()
                || player.getGameMode() == GameMode.SPECTATOR || !permitted(player, passive)) return;
        if (!(server.getEntity(other) instanceof Enemy enemy) || !enemy.isValid() || enemy.isDead()
                || player.getWorld() != enemy.getWorld()) return;
        Skill skill = skills.get(passive.skillId());
        if (closed || skill == null) return;
        int level = levels.applyAsInt(actor, skill);
        if (closed || level <= 0) return;
        var result = metrics.cast(actor, skill.selfTarget() ? null : other, skill, level,
                () -> !closed && player.isOnline() && permitted(player, passive)
                        && levels.applyAsInt(actor, skill) >= level);
        if (result == CastResult.ACCEPTED && !closed) accepted.accept(actor, skill);
    }

    void forget(UUID entity) { queue.forget(entity); }

    void close() {
        closed = true;
        metrics = null;
        byTrigger = Map.of();
        skills = Map.of();
        queue.clear();
    }

    long dropped() { return queue.dropped(); }
}
