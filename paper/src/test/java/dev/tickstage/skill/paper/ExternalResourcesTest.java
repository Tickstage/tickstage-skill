package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.paper.api.SkillResourceProvider;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ExternalResourcesTest {
    private final UUID actor = UUID.randomUUID();
    private final Map<String, ResourceDefinition> definitions = Map.of(
            "mana", new ResourceDefinition(100, 100, 5), "rage", new ResourceDefinition(10, 0, 0));
    private final Map<String, Double> cost = Map.of("mana", 10d, "rage", 3d);
    private final List<RegisteredServiceProvider<SkillResourceProvider>> registrations = new ArrayList<>();
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> type) {
            assertEquals(SkillResourceProvider.class, type);
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };
    private final Provider provider = new Provider();

    private final class Provider implements SkillResourceProvider {
        double balance = 35;
        int reads, checks, commits, changes;
        Map<String, Double> lastCost;
        boolean paid = true;
        Runnable duringPayment = () -> {};

        @Override public String id() { return "test:pool"; }
        @Override public double amount(UUID owner, String key) {
            assertEquals(actor, owner);
            reads++;
            return balance;
        }
        @Override public boolean canPay(UUID owner, Map<String, Double> price) {
            assertEquals(actor, owner);
            checks++;
            lastCost = price;
            return true;
        }
        @Override public boolean pay(UUID owner, Map<String, Double> price) {
            assertEquals(actor, owner);
            commits++;
            lastCost = price;
            duringPayment.run();
            return paid;
        }
        @Override public double add(UUID owner, String key, double delta) {
            assertEquals(actor, owner);
            changes++;
            return balance = Math.clamp(balance + delta, 0, definitions.get(key).max());
        }
    }

    private RegisteredServiceProvider<SkillResourceProvider> register(Provider instance) {
        var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "TestPool";
                    case "isEnabled" -> true;
                    default -> throw new AssertionError(method);
                });
        var registration = new RegisteredServiceProvider<>(SkillResourceProvider.class, instance,
                ServicePriority.Normal, plugin);
        registrations.add(registration);
        return registration;
    }

    private ExternalResources resources() {
        var logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        return new ExternalResources(services, logger, "test:pool", definitions);
    }

    @Test void reconfigureUpdatesConstraintsWithoutInvokingOrResettingTheService() {
        register(provider);
        var resources = resources();
        resources.reconfigure(Map.of("mana", new ResourceDefinition(30, 10, 0)));
        assertThrows(IllegalArgumentException.class, () -> resources.amount(actor, "rage", 0));
        assertFalse(resources.canPay(actor, Map.of("mana", 31d), 0));
        assertEquals(0, provider.reads + provider.commits + provider.checks + provider.changes);
        assertThrows(IllegalStateException.class, () -> resources.amount(actor, "mana", 0));
        resources.reconfigure(definitions);
        assertThrows(IllegalArgumentException.class, () -> resources.reconfigure(
                Map.of("Bad", new ResourceDefinition(30, 10, 0))));
        assertEquals(35, resources.amount(actor, "mana", 0));
        provider.duringPayment = () -> assertThrows(IllegalStateException.class, () -> resources.reconfigure(Map.of()));
        assertTrue(resources.pay(actor, cost, 0));
        assertEquals(35, resources.amount(actor, "mana", 0));
    }

    @Test void forwardsRegistrationEventsAndNeverUsesLocalBalances() {
        var resources = resources();
        assertFalse(resources.available());
        assertThrows(IllegalStateException.class, () -> resources.amount(actor, "mana", 0));
        assertThrows(IllegalStateException.class, () -> resources.add(actor, "mana", 1, 0));
        assertThrows(IllegalStateException.class, () -> resources.canPay(actor, cost, 0));
        assertThrows(IllegalStateException.class, () -> resources.pay(actor, cost, 0));
        var first = register(provider);
        resources.selector().serviceChanged(first.getService(), true);
        assertTrue(resources.available());
        assertEquals(35, resources.amount(actor, "mana", 0));
        var second = register(new Provider());
        resources.selector().serviceChanged(second.getService(), false);
        assertFalse(resources.available());
        assertThrows(IllegalStateException.class, () -> resources.pay(actor, cost, 1));
        registrations.remove(second);
        resources.selector().serviceChanged(second.getService(), false);
        assertTrue(resources.available());
        registrations.remove(first);
        resources.selector().serviceChanged(first.getService(), false);
        assertFalse(resources.available());
        assertThrows(IllegalStateException.class, () -> resources.pay(actor, cost, 2));
        assertEquals(0, provider.commits);
    }

    @Test void forwardsOneImmutablePurchaseWithoutExtraReadsOrProbes() {
        register(provider);
        var resources = resources();
        var mutable = new HashMap<>(cost);
        assertTrue(resources.canPay(actor, mutable, 0));
        assertThrows(UnsupportedOperationException.class, provider.lastCost::clear);
        assertEquals(0, provider.commits);
        assertTrue(resources.pay(actor, mutable, 1));
        mutable.clear();
        assertEquals(cost, provider.lastCost);
        assertThrows(UnsupportedOperationException.class, provider.lastCost::clear);
        assertEquals(1, provider.commits);
        provider.paid = false;
        assertFalse(resources.pay(actor, cost, 1));
        assertEquals(2, provider.commits);
        assertEquals(1, provider.checks);
        assertEquals(0, provider.reads);
    }

    @Test void ambiguousCommitIsNeverRetriedEvenIfTheServiceIsReplacedDuringPayment() {
        var first = register(provider);
        var replacement = new Provider();
        var resources = resources();
        var failure = new IllegalStateException("uncertain payment");
        provider.duringPayment = () -> {
            registrations.remove(first);
            resources.selector().serviceChanged(first.getService(), false);
            resources.selector().serviceChanged(register(replacement).getService(), false);
            throw failure;
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> resources.pay(actor, cost, 1)));
        assertEquals(1, provider.commits);
        assertEquals(0, replacement.commits);
        assertTrue(resources.available());
        assertTrue(resources.pay(actor, cost, 2));
        assertEquals(1, replacement.commits);
    }

    @Test void nestedOperationsAreRejectedWithoutCorruptingTheOuterGuard() {
        register(provider);
        var resources = resources();
        provider.duringPayment = () -> {
            assertFalse(resources.available());
            assertThrows(IllegalStateException.class, () -> resources.pay(actor, cost, 0));
            assertThrows(IllegalStateException.class, () -> resources.canPay(actor, cost, 0));
            assertThrows(IllegalStateException.class, () -> resources.amount(actor, "mana", 0));
            assertThrows(IllegalStateException.class, () -> resources.add(actor, "mana", 2, 0));
        };
        assertTrue(resources.pay(actor, cost, 0));
        assertTrue(resources.available());
        assertEquals(1, provider.commits);
        assertEquals(0, provider.reads + provider.checks + provider.changes);
    }

    @Test void validatesAllKeysAndPricesBeforeSubmitting() {
        register(provider);
        var resources = resources();
        for (double price : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            var invalid = Map.of("mana", 1d, "rage", price);
            assertThrows(IllegalArgumentException.class, () -> resources.pay(actor, invalid, 0));
            assertThrows(IllegalArgumentException.class, () -> resources.canPay(actor, invalid, 0));
        }
        assertFalse(resources.pay(actor, Map.of("rage", 11d), 0));
        assertFalse(resources.canPay(actor, Map.of("rage", 11d), 0));
        assertThrows(IllegalArgumentException.class, () -> resources.pay(actor, Map.of("bad", 1d), 0));
        assertThrows(IllegalArgumentException.class, () -> resources.add(actor, "bad", 1, 0));
        assertThrows(IllegalArgumentException.class, () -> resources.amount(actor, "bad", 0));
        assertThrows(IllegalArgumentException.class, () -> resources.add(actor, "mana", Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExternalResources(services, Logger.getAnonymousLogger(),
                "test:pool", Map.of("Invalid", definitions.get("mana"))));
        assertEquals(0, provider.reads + provider.commits + provider.checks + provider.changes);
    }

    @Test void invalidResultsFailWithoutReplacingOrRepeatingTheOperation() {
        register(provider);
        var resources = resources();
        for (double invalid : new double[]{-1, 10.01, Double.NaN, Double.POSITIVE_INFINITY}) {
            provider.balance = invalid;
            assertThrows(IllegalStateException.class, () -> resources.amount(actor, "rage", 0));
        }
        provider.balance = Double.NaN;
        assertThrows(IllegalStateException.class, () -> resources.add(actor, "mana", 10, 0));
        assertEquals(1, provider.changes);
        assertEquals(4, provider.reads);
    }

    @Test void onlyTheProviderChangesBalancesAndClearClosesTheBindingPermanently() {
        var first = register(provider);
        var resources = resources();
        assertEquals(0, resources.add(actor, "mana", -50, 0));
        assertEquals(100, resources.add(actor, "mana", 200, 0));
        assertEquals(90, resources.add(actor, "mana", -10, 0));
        resources.tick(5000);
        resources.forget(actor);
        assertEquals(90, resources.amount(actor, "mana", 5000));
        resources.clear();
        resources.clear();
        resources.selector().serviceChanged(first.getService(), false);
        assertFalse(resources.available());
        assertThrows(IllegalStateException.class, () -> resources.amount(actor, "mana", 5001));
        assertEquals(90, provider.balance);
        assertEquals(3, provider.changes);
        assertEquals(1, provider.reads);
    }
}
