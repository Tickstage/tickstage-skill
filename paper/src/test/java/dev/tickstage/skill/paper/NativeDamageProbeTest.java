package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class NativeDamageProbeTest {
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private final UUID actor = UUID.randomUUID(), target = UUID.randomUUID();
    private final DamageRequest hit = new DamageRequest(actor, target, "blades:summon", 4, "physical", 41, 89);
    private final World world = proxy(World.class, (p, m, a) -> fail(m.toString()));
    private double health = 100, absorption;
    private int frames, commits, readings;
    private Runnable onDamage = () -> {};
    private final LivingEntity attacker = proxy(LivingEntity.class, (p, m, a) -> switch (m.getName()) {
        case "getUniqueId" -> actor;
        case "equals" -> p == a[0];
        case "isValid" -> true;
        case "isDead" -> false;
        case "getWorld" -> world;
        default -> fail(m.toString());
    });
    private final Enemy victim = proxy(Enemy.class, (p, m, a) -> switch (m.getName()) {
        case "getUniqueId" -> target;
        case "isValid" -> true;
        case "isDead", "isInvulnerable" -> false;
        case "getWorld" -> world;
        case "getHealth" -> health;
        case "getAbsorptionAmount" -> { readings++; yield absorption; }
        case "getNoDamageTicks" -> frames;
        case "getMaximumNoDamageTicks" -> 20;
        case "damage" -> { commits++; onDamage.run(); yield null; }
        default -> fail(m.toString());
    });
    private final Server server = proxy(Server.class, (p, m, a) -> {
        assertEquals("getEntity", m.getName());
        return actor.equals(a[0]) ? attacker : target.equals(a[0]) ? victim : null;
    });
    private final SimpleServicesManager services = new SimpleServicesManager();
    private final Logger logger = Logger.getAnonymousLogger();
    private final CombatBridge bridge = new CombatBridge(services, logger, AttributeSources.combat("config", ""), null);
    private final DamageWatch watch = bridge.watch();
    private final DamagePipeline pipeline = pipeline(bridge);

    private DamagePipeline pipeline(CombatBridge b) {
        return new PaperCombatWorld(server, logger, b, null, null, null)
                .damagePipeline(new Attributes((id, key) -> 0));
    }

    @SuppressWarnings("removal")
    private EntityDamageEvent event(boolean cancelled) {
        var source = proxy(DamageSource.class, (p, m, a) -> switch (m.getName()) {
            case "getCausingEntity", "getDirectEntity" -> attacker;
            default -> fail(m.toString());
        });
        var event = new EntityDamageByEntityEvent(attacker, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 4);
        event.setCancelled(cancelled);
        return event;
    }

    private String last() { return watch.describe().getLast(); }

    @Test void cancellationIsObservedAtMonitorAndDoesNotChangeGameplay() throws Exception {
        var handler = DamageWatch.class.getMethod("damage", EntityDamageEvent.class).getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, handler.priority());
        assertFalse(handler.ignoreCancelled());
        onDamage = () -> watch.damage(event(true));
        assertEquals(DamageResult.unknown(), pipeline.apply(hit));
        assertEquals(0, readings);
        watch.start(actor);
        assertEquals(DamageResult.unknown(), pipeline.apply(hit));
        assertTrue(last().contains("掉血 已取消  castId=41 objectId=89  MONITOR 观测到取消"), this::last);
        assertTrue(watch.describe().getFirst().contains("取消 1"));
        assertEquals(2, commits);
    }

    @Test void subscribedUntrackedNativeDamageIsScopedAndKeepsAmbiguity() {
        var receipts = new java.util.ArrayList<dev.tickstage.skill.paper.api.TickstageSkillApi.DamageEntry>();
        var ignored = watch.events.damage.subscribe(target, receipts::add);
        onDamage = () -> watch.damage(event(true));
        pipeline.apply(hit);
        assertEquals(0, readings);
        assertTrue(receipts.isEmpty());
        var remove = watch.events.damage.subscribe(actor, receipts::add);
        assertEquals(DamageResult.unknown(), pipeline.apply(hit));
        assertEquals(DamageResult.Outcome.CANCELLED, receipts.getFirst().result().outcome());
        onDamage = () -> { watch.damage(event(false)); watch.damage(event(false)); health -= 2; };
        assertEquals(2, pipeline.apply(hit).healthLost());
        assertEquals(DamageResult.Outcome.UNKNOWN, receipts.getLast().result().outcome());
        assertTrue(receipts.getLast().detail().contains("归因不明"));
        onDamage = () -> {};
        frames = 16;
        pipeline.apply(hit);
        assertTrue(receipts.getLast().possibleFrames());
        assertTrue(Double.isNaN(receipts.getLast().result().healthLost()));
        int before = readings;
        remove.run();
        ignored.run();
        pipeline.apply(hit);
        assertEquals(before, readings);
        assertEquals(3, receipts.size());
    }

    @Test void absorptionAndNoEventAreObservationsNotConfirmedCauses() {
        watch.start(actor);
        absorption = 8;
        onDamage = () -> { watch.damage(event(false)); absorption -= 4; };
        pipeline.apply(hit);
        assertTrue(last().contains("掉血 未知"), this::last);
        assertTrue(last().contains("吸收变化 -4.000"));
        frames = 17;
        onDamage = () -> {};
        pipeline.apply(hit);
        assertTrue(last().contains("掉血 未知"));
        assertTrue(last().contains("可能处于无敌时间 17/20t"));
        frames = 10;
        pipeline.apply(hit);
        assertFalse(last().contains("可能处于无敌时间"));
        assertTrue(watch.describe().getFirst().contains("吸收变化 1  疑似无敌时间 1"));
    }

    @Test void matchingEventWithActualLossCanAlsoObservePartialAbsorption() {
        watch.start(actor);
        absorption = 2;
        onDamage = () -> { watch.damage(event(false)); absorption = 0; health -= 2; };
        assertEquals(2, pipeline.apply(hit).healthLost());
        assertTrue(last().contains("掉血 2.000"), this::last);
        assertTrue(last().contains("吸收变化 -2.000"));
        assertTrue(watch.describe().getFirst().contains("确认扣血 1 次共 2.000"));
    }

    @Test void reentrantSameVictimDoesNotDoubleCountHealthLoss() {
        watch.start(actor);
        onDamage = () -> {
            onDamage = () -> { watch.damage(event(false)); health -= 3; };
            pipeline.apply(new DamageRequest(actor, target, "nested", 3, "physical", 42, 90));
            watch.damage(event(true));
        };
        pipeline.apply(hit);
        assertTrue(watch.describe().get(1).contains("掉血 3.000  castId=42 objectId=90"));
        assertTrue(last().contains("掉血 未知  castId=41 objectId=89  事件归因不明"), this::last);
        assertTrue(watch.describe().getFirst().contains("确认扣血 1 次共 3.000  未知 1"));
    }

    @Test void conflictingEvidenceOrCancelledFlagModifiedAfterMonitorStaysUnknown() {
        watch.start(actor);
        onDamage = () -> { var e = event(true); watch.damage(e); e.setCancelled(false); };
        pipeline.apply(hit);
        assertTrue(last().contains("掉血 未知"));
        onDamage = () -> { watch.damage(event(true)); health -= 1; };
        pipeline.apply(hit);
        assertTrue(last().contains("掉血 未知"));
        assertTrue(last().contains("事件取消但数值变化"));
        assertTrue(watch.describe().getFirst().contains("确认扣血 0 次"));
    }

    @Test void exceptionAndUnrelatedCallsNeverLeakPendingEvents() {
        watch.start(actor);
        onDamage = () -> { watch.damage(event(true)); throw new IllegalStateException("failed commit"); };
        assertThrows(IllegalStateException.class, () -> pipeline.apply(hit));
        assertFalse(PaperCombatWorld.skillDamageActive());
        watch.damage(event(true));
        onDamage = () -> {};
        pipeline.apply(hit);
        assertTrue(last().contains("未观测到匹配事件"));
        assertTrue(watch.describe().getFirst().contains("取消 0"));
    }

    @Test void delegatedReceiptAloneIsUsedEvenWhenProviderDispatchesBukkitDamage() {
        Plugin plugin = proxy(Plugin.class, (p, m, a) -> switch (m.getName()) {
            case "getName" -> "fixture";
            case "isEnabled" -> true;
            default -> fail(m.toString());
        });
        var observer = new java.util.concurrent.atomic.AtomicReference<DamageWatch>();
        var provider = new SkillCombatProvider() {
            public String id() { return "test:combat"; }
            public double attribute(UUID player, String key) { return 0; }
            public DamageOutcome damage(UUID player, UUID enemy, String skill, double amount, String type) {
                observer.get().damage(event(true));
                return new DamageOutcome(Outcome.APPLIED, 2);
            }
        };
        var registration = new org.bukkit.plugin.RegisteredServiceProvider<>(SkillCombatProvider.class,
                provider, ServicePriority.Normal, plugin);
        var registered = new SimpleServicesManager() {
            @Override @SuppressWarnings("unchecked")
            public <T> java.util.List<org.bukkit.plugin.RegisteredServiceProvider<T>> getRegistrations(Class<T> service) {
                return (java.util.List<org.bukkit.plugin.RegisteredServiceProvider<T>>) (java.util.List<?>) java.util.List.of(registration);
            }
        };
        var linked = new CombatBridge(registered, logger, AttributeSources.combat("config",
                "damage-mode: delegated\ncombat-provider: test:combat"), null);
        observer.set(linked.watch());
        linked.watch().start(actor);
        assertEquals(2, pipeline(linked).apply(hit).healthLost());
        assertTrue(linked.watch().describe().getLast().contains("外部服务回执"));
        assertTrue(linked.watch().describe().getFirst().contains("确认扣血 1 次共 2.000"));
        assertEquals(0, readings);
    }
}
