package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.passive.PassiveTrigger;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PassiveListenerTest {
    private final UUID actor = UUID.randomUUID(), other = UUID.randomUUID();
    private final Set<String> permissions = new HashSet<>(Set.of("tickstage.skill.use",
            "tickstage.skill.passive.counter", "tickstage.skill.passive.strike"));
    private final Set<String> denied = new HashSet<>();
    private final List<UUID> targets = new ArrayList<>();
    private boolean primary = true, alive = true, online = true, canTarget = true, dealing;
    private final Player player = proxy(Player.class, (p, method, args) -> switch (method.getName()) {
        case "getName" -> "Tester";
        case "isPermissionSet" -> permissions.contains(args[0]) || denied.contains(args[0]);
        case "hasPermission" -> permissions.contains(args[0]) && !denied.contains(args[0]);
        case "getUniqueId" -> actor;
        case "isOnline", "isValid" -> online;
        case "isDead" -> false;
        case "getGameMode" -> GameMode.SURVIVAL;
        case "getWorld" -> null;
        default -> throw new AssertionError(method);
    });
    private final Enemy enemy = proxy(Enemy.class, (p, method, args) -> switch (method.getName()) {
        case "getUniqueId" -> other;
        case "isValid" -> alive;
        case "isDead" -> !alive;
        case "getWorld" -> null;
        default -> throw new AssertionError(method);
    });
    private final Server server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
        case "isPrimaryThread" -> primary;
        case "getPlayer" -> actor.equals(args[0]) ? player : null;
        case "getEntity" -> other.equals(args[0]) ? enemy : null;
        default -> throw new AssertionError(method);
    });

    private final SkillEngine engine = new SkillEngine(new CombatWorld() {
        @Override public boolean active(UUID id) { return true; }
        @Override public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return canTarget; }
        @Override public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            return Optional.empty();
        }
        @Override public double attribute(UUID actor, String key) { return fail(); }
        @Override public DamageResult damage(DamageRequest request) { return fail(); }
        @Override public void fx(String id, UUID from, UUID to) { targets.add(to); }
    });
    private int level = 1;
    private final PassiveListener listener = new PassiveListener(server, engine, () -> dealing, (id, skill) -> level);
    private final List<Passive> rules = List.of(new Passive("strike", PassiveTrigger.MELEE_HIT, "attack"),
            new Passive("counter", PassiveTrigger.DAMAGED, "buff"));
    private final Map<String, Skill> skills = Map.of(
            "attack", SkillFixture.enemy("attack", "Attack", 8, List.of(new Action.Fx("attack"))),
            "buff", new Skill("buff", "Buff", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Fx("buff")), Map.of(), Skill.Target.SELF, 0, 1));

    @BeforeEach void load() { listener.reload(rules, skills); }
    @AfterEach void close() { listener.close(); engine.close(); }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) ->
                method.getName().equals("equals") ? p == args[0] : handler.invoke(p, method, args)));
    }

    @SuppressWarnings("removal")
    private static EntityDamageByEntityEvent hit(Entity attacker, Entity victim, DamageCause cause, double amount,
                                                boolean indirect) {
        DamageSource source = proxy(DamageSource.class, (p, method, args) -> switch (method.getName()) {
            case "isIndirect" -> indirect;
            case "getDirectEntity", "getCausingEntity" -> attacker;
            default -> throw new AssertionError(method);
        });
        return new EntityDamageByEntityEvent(attacker, victim, cause, source, amount);
    }

    private void melee() {
        listener.damage(hit(player, enemy, DamageCause.ENTITY_ATTACK, 1, false));
    }

    @Test void lockedWhenCapturedCannotActivateAfterUnlock() {
        level = 0;
        melee();
        level = 1;
        listener.tick();
        assertTrue(targets.isEmpty());
        melee();
        listener.tick();
        assertEquals(List.of(other), targets);
    }

    @Test void losingLevelOrPassivePermissionDuringWindupDoesNotSpendCooldown() {
        var strike = new Skill("attack", "Attack", 8, new Skill.Preparation(1, true, null, null), 20,
                List.of(new Action.Fx("attack")), Map.of(), Skill.Target.ENEMY, 0, 2);
        listener.reload(List.of(rules.getFirst()), Map.of("attack", strike));
        level = 2;
        melee();
        listener.tick();
        assertTrue(engine.preparing(actor, "attack"));
        level = 1;
        engine.tick();
        assertEquals(0, engine.cooldownRemaining(actor, "attack"));
        melee();
        listener.tick();
        assertTrue(engine.preparing(actor, "attack"));
        permissions.remove("tickstage.skill.passive.strike");
        engine.tick();
        assertEquals(0, engine.cooldownRemaining(actor, "attack"));
        assertTrue(targets.isEmpty());
    }

    @Test void sharedWindowIncludesDispatchedPassivesAndApiCallsExactlyOnce() {
        var metrics = new CastMetrics(engine, 8);
        var api = new PaperSkillService(engine, () -> skills, () -> primary, metrics);
        var measured = new PassiveListener(server, metrics, () -> dealing, (id, skill) -> level);
        measured.reload(rules, skills);
        var event = hit(player, enemy, DamageCause.ENTITY_ATTACK, 1, false);
        measured.damage(event);
        measured.damage(event);
        assertEquals(0, metrics.attempts());
        measured.tick();
        assertEquals(1, metrics.attempts());
        assertEquals(1, metrics.accepted());
        canTarget = false;
        measured.damage(event);
        measured.tick();
        level = 0;
        measured.damage(event);
        measured.tick();
        assertEquals(2, metrics.attempts());
        assertEquals(1, metrics.accepted());
        measured.close();
        api.cast(actor, "buff");
        api.close();
        assertEquals(3, metrics.attempts());
        assertEquals(2, metrics.accepted());
        assertEquals(List.of(other, actor), targets);
    }

    @Test void defersBothDirectionsAndRoutesOnlyMatchingRules() {
        melee();
        melee();
        listener.damage(hit(enemy, player, DamageCause.ENTITY_ATTACK, 1, false));
        assertTrue(targets.isEmpty());
        listener.tick();
        listener.tick();
        assertEquals(List.of(other, actor), targets);
        assertEquals(1, listener.dropped());
    }

    @Test void lockedOrUnavailableLevelAtDispatchBlocksThePassive() {
        for (int denied : new int[]{0, -1}) {
            level = 1;
            melee();
            level = denied;
            listener.tick();
        }
        assertTrue(targets.isEmpty());
        level = 1;
        melee();
        listener.tick();
        assertEquals(List.of(other), targets);
    }

    @Test void filtersProtectedIndirectAndEngineDamage() {
        var cancelled = hit(player, enemy, DamageCause.ENTITY_ATTACK, 1, false);
        cancelled.setCancelled(true);
        listener.damage(cancelled);
        for (double amount : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY})
            listener.damage(hit(player, enemy, DamageCause.ENTITY_ATTACK, amount, false));
        listener.damage(hit(player, enemy, DamageCause.ENTITY_ATTACK, 1, true));
        listener.damage(hit(player, player, DamageCause.ENTITY_ATTACK, 1, false));
        listener.damage(hit(player, proxy(Player.class, (p, m, a) -> fail()), DamageCause.ENTITY_ATTACK, 1, false));
        listener.damage(hit(enemy, player, DamageCause.ENTITY_SWEEP_ATTACK, 1, false));
        listener.damage(hit(player, enemy, DamageCause.PROJECTILE, 1, false));
        dealing = true;
        melee();
        dealing = false;
        primary = false;
        melee();
        primary = true;
        listener.tick();
        assertTrue(targets.isEmpty());
        assertEquals(0, listener.dropped());
    }

    @Test void allPassivesRequiresUseAndExplicitDenialWinsAtEveryBoundary() {
        String exact = "tickstage.skill.passive.strike";
        permissions.remove(exact);
        permissions.add("tickstage.skill.passives");
        assertTrue(listener.diagnose(player).stream().anyMatch(line -> line.contains(exact) && line.contains("已授权")));
        melee();
        denied.add(exact);
        listener.tick();
        assertTrue(targets.isEmpty());
        assertTrue(listener.diagnose(player).stream().anyMatch(line -> line.contains(exact + "=false") && line.contains("未授权")));
        denied.clear();
        permissions.remove("tickstage.skill.use");
        melee();
        permissions.add("tickstage.skill.use");
        listener.tick();
        assertTrue(targets.isEmpty());
        var strike = new Skill("attack", "Attack", 8, new Skill.Preparation(1, true, null, null), 20,
                List.of(new Action.Fx("attack")), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        listener.reload(List.of(rules.getFirst()), Map.of("attack", strike));
        melee();
        listener.tick();
        assertTrue(engine.preparing(actor, "attack"));
        denied.add(exact);
        engine.tick();
        assertTrue(targets.isEmpty());
        assertEquals(0, engine.cooldownRemaining(actor, "attack"));
        denied.clear();
        melee();
        listener.tick();
        engine.tick();
        assertEquals(List.of(other), targets);
        level = 0;
        assertTrue(listener.diagnose(player).getLast().contains("未授予技能"));
    }

    @Test void checksBothPermissionsAtCaptureAndDispatch() {
        for (String permission : List.of("tickstage.skill.use", "tickstage.skill.passive.strike")) {
            permissions.remove(permission);
            melee();
            permissions.add(permission);
            listener.tick();
            melee();
            permissions.remove(permission);
            listener.tick();
            permissions.add(permission);
        }
        assertTrue(targets.isEmpty());
    }

    @Test void revalidatesParticipantsAndHonorsEngineRules() {
        melee();
        alive = false;
        listener.tick();
        alive = true;
        melee();
        online = false;
        listener.tick();
        online = true;
        melee();
        canTarget = false;
        listener.tick();
        canTarget = true;
        listener.tick();
        assertTrue(targets.isEmpty());
    }

    @Test void forgetReloadAndCloseDiscardPendingWork() {
        melee();
        listener.forget(other);
        listener.tick();
        melee();
        listener.forget(actor);
        listener.tick();
        melee();
        listener.reload(rules, skills);
        listener.tick();
        assertThrows(IllegalArgumentException.class, () -> listener.reload(rules, Map.of()));
        melee();
        listener.close();
        listener.reload(rules, skills);
        melee();
        listener.tick();
        assertTrue(targets.isEmpty());
    }
}
