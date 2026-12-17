package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillActionProvider;
import org.bukkit.Server;
import org.bukkit.entity.Enemy;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ExternalActionsTest {
    private final ExtensionSignature mark = new ExtensionSignature("demo:mark", Set.of("power"), Set.of("element"));
    private final ExtensionSignature other = new ExtensionSignature("demo:mark", Set.of("power"), Set.of());
    private final UUID actor = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final ExtensionCall call = new ExtensionCall(mark, actor, actor, victim, "spell", 1, 2, 1.5,
            Map.of("power", 3d), Map.of("element", "frost"));
    private final List<RegisteredServiceProvider<SkillActionProvider>> registrations = new ArrayList<>();
    private int scans;
    private boolean enabled = true;
    private final Logger logger = Logger.getAnonymousLogger();
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> type) {
            assertEquals(SkillActionProvider.class, type);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };
    private final ExternalActions actions = new ExternalActions(services, logger);

    private static class Provider implements SkillActionProvider {
        int declarations, calls;
        ExtensionSignature signature;
        Runnable declare = () -> {};
        Consumer<ExtensionCall> run = call -> {};

        @Override public ExtensionSignature signature() {
            declarations++;
            declare.run();
            return signature;
        }
        @Override public void execute(ExtensionCall call) {
            calls++;
            run.accept(call);
        }
    }

    private Provider add(String name, ExtensionSignature signature) {
        logger.setUseParentHandlers(false);
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    default -> throw new AssertionError(method);
                });
        var provider = new Provider();
        provider.signature = signature;
        registrations.add(new RegisteredServiceProvider<>(SkillActionProvider.class, provider, ServicePriority.Normal, plugin));
        return provider;
    }

    @Test void signaturesAreCachedAndAsyncChangesWaitForMainThread() {
        var provider = add("Demo", mark);
        assertTrue(actions.available(mark));
        assertFalse(actions.available(other));
        actions.changed(String.class, false);
        for (int i = 0; i < 1000; i++) {
            actions.refresh();
            assertTrue(actions.available(mark));
            actions.execute(call);
        }
        assertEquals(1000, provider.calls);
        assertEquals(1, provider.declarations);
        assertEquals(1, scans);
        enabled = false;
        actions.execute(call);
        assertEquals(1000, provider.calls);
        enabled = true;
        registrations.clear();
        actions.changed(SkillActionProvider.class, true);
        assertEquals(1, scans);
        assertFalse(actions.available(mark));
        assertEquals(2, scans);
    }

    @Test void microsecondDisplayPreservesFastCallbacksWithoutChangingOtherTimingUnits() {
        var samples = new TickSamples(100);
        for (int i = 1; i <= 100; i++) samples.record(i * 3L);
        var snapshot = samples.snapshot();
        assertEquals(0.000150, snapshot.p50());
        String report = ExternalActions.timing(snapshot);
        assertTrue(report.contains("最近 100 次，微秒"));
        assertTrue(report.contains("P50 0.150  P95 0.285  P99 0.297  最大 0.300"));
    }

    @Test void timingsIncludeFailuresButNotRejectedCallsAndKeepPerRegistrationTotalsSeparate() {
        var provider = add("Demo", mark);
        for (int i = 0; i < 1205; i++) actions.execute(call);
        provider.run = ignored -> { throw new IllegalStateException("committed"); };
        actions.execute(call);
        add("Extra", new ExtensionSignature("demo:extra", Set.of(), Set.of()));
        actions.changed(SkillActionProvider.class, false);
        var timings = actions.timings();
        assertEquals(1200, timings.count());
        assertTrue(timings.p50() <= timings.p95() && timings.p95() <= timings.p99() && timings.p99() <= timings.max());
        var lines = actions.describe(List.of());
        assertTrue(lines.stream().anyMatch(line -> line.contains("demo:mark") && line.contains("本次注册调用 1206  异常 1")));
        assertTrue(lines.stream().anyMatch(line -> line.contains("demo:extra") && line.contains("本次注册调用 0")));
        enabled = false;
        actions.execute(call);
        assertEquals(timings, actions.timings());
        assertTrue(actions.describe(List.of()).getFirst().contains("可用 0"));
        enabled = true;
        registrations.clear();
        add("Demo", mark);
        actions.changed(SkillActionProvider.class, false);
        assertTrue(actions.describe(List.of()).getLast().contains("本次注册调用 0"));
        assertEquals(timings, actions.timings());
    }

    @Test void snapshotsAreDetachedAndOnlyIncludeUniqueEnabledServices() throws Exception {
        add("Demo", mark);
        var original = actions.snapshot();
        assertEquals(1, original.size());
        enabled = false;
        assertEquals(0, actions.snapshot().size());
        enabled = true;
        add("Demo", mark);
        actions.changed(SkillActionProvider.class, false);
        assertEquals(0, actions.snapshot().size());
        assertTrue(original.json().contains("demo:mark"));
        actions.close();
        assertThrows(IllegalStateException.class, actions::snapshot);
    }

    @Test void duplicateIdsBlockOnlyThatActionAndDifferentPluginCannotTakeOver() {
        var independent = new ExtensionSignature("demo:independent", Set.of(), Set.of());
        add("Demo", mark);
        assertTrue(actions.available(mark));
        add("Another", other);
        add("Another", independent);
        actions.changed(SkillActionProvider.class, false);
        assertFalse(actions.available(mark));
        assertFalse(actions.available(other));
        assertTrue(actions.available(independent));
        registrations.removeFirst();
        actions.changed(SkillActionProvider.class, false);
        assertFalse(actions.available(other));
        registrations.removeFirst();
        add("Demo", other);
        actions.changed(SkillActionProvider.class, false);
        assertTrue(actions.available(other));
        assertFalse(actions.available(mark));
        actions.close();
        assertFalse(actions.available(other));
    }

    @Test void callbacksCannotPublishStaleSignaturesOrReenterExecution() {
        var provider = add("Demo", mark);
        provider.declare = () -> actions.changed(SkillActionProvider.class, false);
        assertFalse(actions.available(mark));
        provider.declare = () -> {};
        provider.run = actions::execute;
        actions.execute(call);
        assertEquals(1, provider.calls);
        provider.declare = actions::close;
        actions.changed(SkillActionProvider.class, false);
        assertFalse(actions.available(mark));
    }

    @Test void badDeclarationDoesNotBlockOtherProvidersAndFailuresAreCountedWithoutRetry() {
        var invalid = add("Invalid", other);
        invalid.declare = () -> { throw new NoClassDefFoundError(); };
        var provider = add("Demo", mark);
        provider.run = ignored -> { throw new IllegalStateException("uncertain"); };
        actions.execute(call);
        provider.run = ignored -> { throw new NoClassDefFoundError(); };
        actions.execute(call);
        assertEquals(2, provider.calls);
        var spell = new Skill("spell", "Spell", 5, 0, true, 0, List.of(
                new Action.Extension(other, Map.of("power", Formula.compile("1")), Map.of())));
        var diagnostics = actions.describe(List.of(spell));
        assertTrue(diagnostics.getFirst().contains("异常 2"));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("spell") && line.contains("参数不匹配")));
    }

    @Test void liveEnemyChecksAndDamageGuardCoverProviderAndReleaseOnFailure() {
        var provider = add("Demo", mark);
        provider.run = ignored -> {
            assertTrue(PaperCombatWorld.skillDamageActive());
            throw new IllegalStateException("after hit");
        };
        Enemy source = mob(false);
        var target = new java.util.concurrent.atomic.AtomicReference<>(mob(false));
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (p, m, args) -> {
                    assertEquals("getEntity", m.getName());
                    return actor.equals(args[0]) ? source : target.get();
                });
        var world = new PaperCombatWorld(server, logger, null, null, null, () -> {}, false, PaperParty::scoreboard, actions);
        world.extension(call);
        assertEquals(1, provider.calls);
        assertFalse(PaperCombatWorld.skillDamageActive());
        // Switch to an invulnerable target without unregistering the provider.
        target.set(mob(true));
        world.extension(call);
        assertEquals(1, provider.calls);
    }

    private Enemy mob(boolean immune) {
        return (Enemy) Proxy.newProxyInstance(Enemy.class.getClassLoader(), new Class<?>[]{Enemy.class},
                (p, m, args) -> switch (m.getName()) {
                    case "isValid" -> true;
                    case "isDead" -> false;
                    case "getWorld" -> null;
                    case "isInvulnerable" -> immune;
                    case "equals" -> p == args[0];
                    default -> throw new AssertionError(m);
                });
    }
}
