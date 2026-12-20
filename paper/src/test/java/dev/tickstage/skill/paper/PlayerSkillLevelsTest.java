package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillLevelProvider;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlayerSkillLevelsTest {
    private final UUID player = UUID.randomUUID();
    private final Skill skill = new Skill("bolt", "Bolt", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Fx("arc")), Map.of(), Skill.Target.ENEMY, 0, 5);
    private final Logger logger = Logger.getAnonymousLogger();
    private final List<LogRecord> warnings = new ArrayList<>();
    private final List<RegisteredServiceProvider<SkillLevelProvider>> registrations = new ArrayList<>();
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> type) {
            assertEquals(SkillLevelProvider.class, type);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };
    private int scans, calls;
    private long now;
    private boolean enabled = true;
    private IntSupplier read = () -> 3;

    @Test void apiOnlyDeniedEvenWithNoProviderOrAnExplicitGrant() {
        register("demo");
        var ids = PlayerSkillLevels.apiOnly(List.of("bolt"));
        for (var provider : List.of("", "levels")) {
            var access = new PlayerSkillLevels(services, logger, provider, System::nanoTime, ids);
            assertEquals(0, access.level(player, skill));
            assertTrue(access.apiExclusive("bolt"));
            assertFalse(access.apiExclusive(null));
            assertFalse(access.apiExclusive("other"));
            access.close();
        }
        assertEquals(0, calls);
        assertThrows(IllegalArgumentException.class, () -> PlayerSkillLevels.apiOnly("bolt"));
        assertThrows(IllegalArgumentException.class, () -> PlayerSkillLevels.apiOnly(List.of(1)));
        assertThrows(IllegalArgumentException.class, () -> PlayerSkillLevels.apiOnly(List.of("bad ID")));
    }

    @BeforeEach void captureWarnings() {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        });
    }

    private void register(String owner) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getName" -> owner;
                    case "isEnabled" -> enabled;
                    default -> throw new AssertionError(method);
                });
        SkillLevelProvider provider = new SkillLevelProvider() {
            @Override public String id() { return "levels"; }
            @Override public int level(UUID actor, String id) {
                assertEquals(player, actor);
                assertEquals(skill.id(), id);
                calls++;
                return read.getAsInt();
            }
        };
        registrations.add(new RegisteredServiceProvider<>(SkillLevelProvider.class, provider, ServicePriority.Normal, plugin));
    }

    private PlayerSkillLevels levels() {
        return new PlayerSkillLevels(services, logger, "levels", () -> now);
    }

    @Test void unconfiguredUsesOneWithoutConsultingServicesAndCloseIsTerminal() {
        register("RPG");
        for (String id : new String[]{null, "", " "}) {
            var levels = new PlayerSkillLevels(services, logger, id);
            assertEquals(1, levels.level(player, skill));
            levels.close();
            assertEquals(-1, levels.level(player, skill));
        }
        assertEquals(0, scans);
        assertEquals(0, calls);
        assertThrows(IllegalArgumentException.class, () -> new PlayerSkillLevels(services, logger, "Bad Id"));
    }

    @Test void readsLiveLevelsIncludingLockedAndValidatesAgainstEachSkillLimit() {
        register("RPG");
        var levels = levels();
        for (int value : new int[]{0, 1, 5, 3, -1, 6, Integer.MAX_VALUE}) {
            read = () -> value;
            assertEquals(value >= 0 && value <= 5 ? value : -1, levels.level(player, skill));
        }
        assertEquals(7, calls);
        assertEquals(1, scans);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().getMessage().contains("bolt"));
    }

    @Test void failuresDoNotRetryOrFloodLogsAndRecoveryIsImmediate() {
        register("RPG");
        var levels = levels();
        var failure = new IllegalStateException("profile unavailable");
        read = () -> { throw failure; };
        assertEquals(-1, levels.level(player, skill));
        assertEquals(1, calls);
        assertSame(failure, warnings.getFirst().getThrown());
        now = TimeUnit.SECONDS.toNanos(30) - 1;
        for (int i = 0; i < 100; i++) assertEquals(-1, levels.level(player, skill));
        assertEquals(1, warnings.size());
        now++;
        read = () -> { throw new NoClassDefFoundError("provider dependency"); };
        assertEquals(-1, levels.level(player, skill));
        assertEquals(2, warnings.size());
        read = () -> 4;
        assertEquals(4, levels.level(player, skill));
    }

    @Test void reentryRejectsBothCallsEvenIfProviderReturnsAnApparentlyValidLevel() {
        register("RPG");
        var levels = levels();
        read = () -> {
            assertEquals(-1, levels.level(player, skill));
            return 4;
        };
        assertEquals(-1, levels.level(player, skill));
        assertEquals(1, calls);
        read = () -> 2;
        assertEquals(2, levels.level(player, skill));
    }

    @Test void missingDisabledConflictingAndRemovedServicesNeverFallBackToOne() {
        var levels = levels();
        assertEquals(-1, levels.level(player, skill));
        register("RPG");
        levels.selector().serviceChanged(Runnable.class, false);
        assertEquals(-1, levels.level(player, skill));
        levels.selector().serviceChanged(SkillLevelProvider.class, true);
        assertEquals(1, scans);
        assertEquals(3, levels.level(player, skill));
        enabled = false;
        assertEquals(-1, levels.level(player, skill));
        enabled = true;
        register("Other");
        levels.selector().serviceChanged(SkillLevelProvider.class, false);
        assertEquals(-1, levels.level(player, skill));
        registrations.removeFirst();
        levels.selector().serviceChanged(SkillLevelProvider.class, false);
        assertEquals(-1, levels.level(player, skill));
        registrations.clear();
        levels.selector().serviceChanged(SkillLevelProvider.class, false);
        assertEquals(-1, levels.level(player, skill));
        register("RPG");
        levels.selector().serviceChanged(SkillLevelProvider.class, false);
        assertEquals(3, levels.level(player, skill));
        levels.close();
        levels.selector().serviceChanged(SkillLevelProvider.class, false);
        assertEquals(-1, levels.level(player, skill));
        assertEquals(2, calls);
    }

    @Test void rejectsStaleLevelWhenProviderChangesOrServiceClosesDuringLookup() {
        register("RPG");
        var levels = levels();
        read = () -> {
            registrations.clear();
            register("RPG");
            levels.selector().serviceChanged(SkillLevelProvider.class, false);
            return 3;
        };
        assertEquals(-1, levels.level(player, skill));
        read = () -> {
            levels.close();
            return 3;
        };
        assertEquals(-1, levels.level(player, skill));
        assertEquals(2, calls);
    }
}
