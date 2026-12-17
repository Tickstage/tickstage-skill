package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.api.SkillPartyProvider;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ExternalPartyTest {
    private final Player caster = player(new UUID(0, 1));
    private final Player other = player(new UUID(0, 2));
    private final Logger logger = Logger.getAnonymousLogger();
    private final List<LogRecord> warnings = new ArrayList<>();
    private final List<RegisteredServiceProvider<SkillPartyProvider>> registrations = new ArrayList<>();
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> type) {
            assertEquals(SkillPartyProvider.class, type);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };
    private boolean enabled = true;
    private BooleanSupplier pluginEnabled = () -> enabled;
    private long now;
    private int scans;
    private ExternalParty party;

    private final class Provider implements SkillPartyProvider {
        BooleanSupplier response = () -> true;
        int calls, idReads;

        @Override public String id() {
            idReads++;
            return "guild:party";
        }

        @Override public boolean allied(UUID source, UUID recipient) {
            assertEquals(caster.getUniqueId(), source);
            assertEquals(other.getUniqueId(), recipient);
            calls++;
            return response.getAsBoolean();
        }
    }

    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    assertEquals("getUniqueId", method.getName(), "No scoreboard lookup is allowed");
                    return id;
                });
    }

    private Provider register(String name, Provider provider) {
        var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> pluginEnabled.getAsBoolean();
                    default -> throw new AssertionError(method);
                });
        registrations.add(new RegisteredServiceProvider<>(SkillPartyProvider.class, provider, ServicePriority.Normal, plugin));
        return provider;
    }

    private void refresh() {
        party.selector().serviceChanged(SkillPartyProvider.class, false);
    }

    @BeforeEach void captureWarnings() {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        });
    }

    private ExternalParty create() {
        return party = new ExternalParty(services, logger, "guild:party", () -> now);
    }

    @Test void batchChecksLiveMembershipWithoutRepeatedSelectionOrSelfLookup() {
        var provider = register("Guild", new Provider());
        var batch = create().members(caster);
        assertTrue(party.available());
        assertFalse(batch.test(caster));
        assertFalse(batch.test(player(caster.getUniqueId())));
        assertEquals(0, provider.calls);
        assertTrue(batch.test(other));
        provider.response = () -> false;
        assertFalse(batch.test(other));
        assertEquals(2, provider.calls);
        assertEquals(1, scans);
        assertEquals(1, provider.idReads);
    }

    @Test void unavailableConflictingAndDisabledProvidersNeverFallBack() {
        var absent = create().members(caster);
        assertFalse(party.available());
        assertFalse(absent.test(other));
        var original = register("Guild", new Provider());
        party.selector().serviceChanged(SkillPartyProvider.class, true);
        assertEquals(1, scans);
        var current = party.members(caster);
        assertFalse(absent.test(other));
        assertTrue(current.test(other));
        enabled = false;
        assertFalse(current.test(other));
        assertFalse(party.available());
        enabled = true;
        var foreign = register("Unrelated", new Provider());
        refresh();
        assertFalse(current.test(other));
        assertFalse(party.members(caster).test(other));
        registrations.removeFirst();
        refresh();
        assertFalse(party.available());
        assertFalse(party.members(caster).test(other));
        assertEquals(1, original.calls);
        assertEquals(0, foreign.calls);
    }

    @Test void invalidationBetweenAvailabilityAndBindingNeverEscapesToTheCaller() {
        var provider = register("Guild", new Provider());
        create();
        pluginEnabled = () -> {
            pluginEnabled = () -> false;
            return true;
        };
        assertFalse(party.members(caster).test(other));
        pluginEnabled = () -> { throw new IllegalStateException("service disabled"); };
        assertFalse(party.available());
        assertFalse(party.members(caster).test(other));
        assertEquals(1, warnings.size());
        assertEquals(0, provider.calls);
    }

    @Test void staleBatchCannotCallAReplacementOrReuseAnOldProvider() {
        var first = register("Guild", new Provider());
        var batch = create().members(caster);
        registrations.clear();
        var replacement = register("Guild", new Provider());
        refresh();
        assertFalse(batch.test(other));
        assertEquals(0, first.calls);
        assertEquals(0, replacement.calls);
        var second = party.members(caster);
        assertTrue(second.test(other));
        registrations.clear();
        refresh();
        register("Guild", replacement);
        refresh();
        assertFalse(second.test(other));
        assertEquals(1, replacement.calls);
        assertTrue(party.members(caster).test(other));
    }

    @Test void replacementUnregistrationAndCloseDuringCallbackDiscardTheAnswer() {
        var provider = register("Guild", new Provider());
        var batch = create().members(caster);
        var replacement = new Provider();
        provider.response = () -> {
            registrations.clear();
            register("Guild", replacement);
            refresh();
            return true;
        };
        assertFalse(batch.test(other));
        assertEquals(0, replacement.calls);
        replacement.response = () -> {
            registrations.clear();
            party.selector().serviceChanged(SkillPartyProvider.class, true);
            return true;
        };
        assertFalse(party.members(caster).test(other));
        assertFalse(party.available());
        register("Guild", provider);
        refresh();
        provider.response = () -> {
            party.close();
            return true;
        };
        var finalBatch = party.members(caster);
        assertFalse(finalBatch.test(other));
        refresh();
        assertFalse(finalBatch.test(other));
        assertFalse(party.available());
        assertFalse(party.members(caster).test(other));
    }

    @Test void reentryRejectsBothNestedAndOuterResultsAndRecovers() {
        var provider = register("Guild", new Provider());
        var batch = create().members(caster);
        provider.response = () -> {
            assertFalse(batch.test(other));
            assertFalse(party.members(caster).test(other));
            return true;
        };
        assertFalse(batch.test(other));
        assertEquals(1, provider.calls);
        assertEquals(1, warnings.size());
        provider.response = () -> true;
        assertTrue(batch.test(other));
    }

    @Test void exceptionsAreNotRetriedAndWarningsAreRateLimited() {
        var provider = register("Guild", new Provider());
        var batch = create().members(caster);
        var failure = new IllegalStateException("missing profile");
        provider.response = () -> { throw failure; };
        assertFalse(batch.test(other));
        assertEquals(1, provider.calls);
        assertSame(failure, warnings.getFirst().getThrown());
        now = TimeUnit.SECONDS.toNanos(30) - 1;
        for (int i = 0; i < 100; i++) assertFalse(batch.test(other));
        assertEquals(1, warnings.size());
        now++;
        provider.response = () -> { throw new NoClassDefFoundError("dependency"); };
        assertFalse(batch.test(other));
        assertEquals(2, warnings.size());
        assertEquals(102, provider.calls);
        provider.response = () -> true;
        assertTrue(batch.test(other));
        assertEquals(1, scans);
    }
}
