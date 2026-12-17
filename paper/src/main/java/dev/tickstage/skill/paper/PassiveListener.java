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

/** Capture confirmed melee events now and dispatch through the shared engine on its next tick. */
final class PassiveListener implements Listener {
    private static final String USE = "tickstage.skill.use";
    private final Server server;
    private CastMetrics metrics;
    private final BooleanSupplier dealingDamage;
    private final ToIntBiFunction<UUID, Skill> levels;
    private final BiConsumer<UUID, Skill> accepted;
    private final ClassSessions classes;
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
        this(server, metrics, dealingDamage, levels, (actor, skill) -> {}, null);
    }

    PassiveListener(Server server, CastMetrics metrics, BooleanSupplier dealingDamage,
                    ToIntBiFunction<UUID, Skill> levels, BiConsumer<UUID, Skill> accepted, ClassSessions classes) {
        this.classes = classes;
        this.accepted = accepted;
        this.levels = levels;
        this.server = server;
        this.metrics = metrics;
        this.dealingDamage = dealingDamage;
    }

    void reload(List<Passive> rules, Map<String, Skill> skills) {
        if (closed) return;
        var index = new EnumMap<PassiveTrigger, List<Passive>>(PassiveTrigger.class);
        for (Passive rule : rules) {
            if (!skills.containsKey(rule.skillId())) throw new IllegalArgumentException("未知被动技能 " + rule.skillId());
            index.computeIfAbsent(rule.trigger(), ignored -> new ArrayList<>()).add(rule);
        }
        this.skills = Map.copyOf(skills);
        byTrigger = index;
        queue.clear();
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

    private void offer(Player player, Enemy enemy, PassiveTrigger trigger) {
        var rules = byTrigger.get(trigger);
        if (rules == null || !player.hasPermission(USE)) return;
        ClassSessions.Session session = classes == null ? ClassSessions.SHARED : null;
        for (var rule : rules) {
            if (!player.hasPermission("tickstage.skill.passive." + rule.id())) continue;
            if (session == null) session = classes.read(player);
            if (session == null || closed) return;
            if (skills.get(rule.skillId()).allowsClass(session.id()))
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
                || player.getGameMode() == GameMode.SPECTATOR || !player.hasPermission(USE)
                || !player.hasPermission("tickstage.skill.passive." + passive.id())) return;
        if (!(server.getEntity(other) instanceof Enemy enemy) || !enemy.isValid() || enemy.isDead()
                || player.getWorld() != enemy.getWorld()) return;
        Skill skill = skills.get(passive.skillId());
        var session = classes == null ? ClassSessions.SHARED : classes.resume(player);
        if (closed || skill == null || session == null || !skill.allowsClass(session.id())) return;
        int level = levels.applyAsInt(actor, skill);
        if (closed || level <= 0) return;
        var result = metrics.cast(actor, skill.selfTarget() ? null : other, skill, level,
                classes == null ? null : classes.guard(actor, session));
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
