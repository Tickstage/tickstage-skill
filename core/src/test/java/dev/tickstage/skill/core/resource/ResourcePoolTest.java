package dev.tickstage.skill.core.resource;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResourcePoolTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final ResourcePool pool = new ResourcePool(Map.of(
            "mana", new ResourceDefinition(100, 100, 10),
            "rage", new ResourceDefinition(20, 0, 5),
            "energy", new ResourceDefinition(10, 8, 0)));

    @Test void reconfigurePreservesIdenticalBalancesAndDropsStaleDeadlinesAndFullMarkers() {
        pool.add(actor, "mana", -80, 0);
        pool.add(actor, "energy", -4, 0);
        pool.add(other, "rage", 20, 0);
        pool.add(actor, "rage", 10, 0);
        assertEquals(2, pool.scheduledTicks());
        pool.tick(10);
        assertThrows(IllegalArgumentException.class,
                () -> pool.reconfigure(Map.of("Bad", new ResourceDefinition(1, 1, 0))));
        assertEquals(4, pool.amount(actor, "energy", 10));
        var next = new HashMap<>(Map.of("mana", new ResourceDefinition(100, 100, 10),
                "energy", new ResourceDefinition(9, 3, 0)));
        pool.reconfigure(next);
        next.clear();
        assertEquals(1, pool.scheduledTicks());
        assertEquals(30, pool.amount(actor, "mana", 20));
        assertEquals(3, pool.amount(actor, "energy", 20));
        assertThrows(IllegalArgumentException.class, () -> pool.amount(other, "rage", 20));
        pool.reconfigure(Map.of("rage", new ResourceDefinition(20, 0, 5)));
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.scheduledTicks());
        assertEquals(0, pool.amount(other, "rage", 20));
        assertEquals(0, pool.amount(actor, "rage", 20));
        assertThrows(IllegalArgumentException.class, () -> pool.tick(19));
    }

    @Test void checkDoesNotChargeAndPaymentRechecksEveryResource() {
        Map<String, Double> cost = Map.of("mana", 60d, "energy", 7d);
        assertTrue(pool.canPay(actor, cost, 0));
        assertTrue(pool.canPay(actor, cost, 0));
        assertEquals(100, pool.amount(actor, "mana", 0));
        assertEquals(8, pool.amount(actor, "energy", 0));
        pool.add(actor, "energy", -2, 0);
        assertFalse(pool.pay(actor, cost, 0));
        assertEquals(100, pool.amount(actor, "mana", 0));
        assertEquals(6, pool.amount(actor, "energy", 0));
        pool.add(actor, "energy", 1, 0);
        assertTrue(pool.pay(actor, cost, 0));
        assertEquals(40, pool.amount(actor, "mana", 0));
        assertEquals(0, pool.amount(actor, "energy", 0));
        assertFalse(pool.pay(actor, cost, 0));
        assertEquals(40, pool.amount(actor, "mana", 0));
        assertEquals(100, pool.amount(other, "mana", 0));
        assertEquals(8, pool.amount(other, "energy", 0));
    }

    @Test void failedCheckStartsAllRegenerationAtFirstAccess() {
        var cost = Map.of("rage", 5d, "mana", 5d);
        assertFalse(pool.canPay(actor, cost, 1000));
        assertEquals(4.75, pool.amount(actor, "rage", 1019));
        assertTrue(pool.pay(actor, cost, 1020));
        assertEquals(0, pool.amount(actor, "rage", 1020));
        assertEquals(95, pool.amount(actor, "mana", 1020));
    }

    @Test void reclaimsFullBalancesWithoutRegrantingInitialValue() {
        assertEquals(100, pool.amount(actor, "mana", 0));
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.amount(actor, "rage", 0));
        assertEquals(1, pool.trackedBalances());
        pool.tick(80);
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.scheduledTicks());
        assertEquals(20, pool.amount(actor, "rage", 80));
        assertTrue(pool.pay(actor, Map.of("rage", 10d), 80));
        assertEquals(20, pool.amount(actor, "rage", 1000));
        assertEquals(0, pool.trackedBalances());
        pool.forget(actor);
        assertEquals(0, pool.amount(actor, "rage", 1000));
    }

    @Test void changingBalanceReschedulesOnlyAffectedActor() {
        pool.add(actor, "mana", -50, 0);
        pool.add(other, "mana", -50, 0);
        assertEquals(1, pool.scheduledTicks());
        assertEquals(50, pool.add(actor, "mana", -10, 20));
        assertEquals(2, pool.scheduledTicks());
        pool.tick(100);
        assertEquals(1, pool.trackedBalances());
        assertEquals(90, pool.amount(actor, "mana", 100));
        assertEquals(100, pool.amount(other, "mana", 100));
        assertEquals(100, pool.add(actor, "mana", 500, 100));
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.scheduledTicks());
    }

    @Test void repeatedChangesDoNotAccumulateStaleDeadlines() {
        for (int i = 1; i <= 1000; i++) {
            pool.add(actor, "mana", -1, i);
            assertEquals(1, pool.trackedBalances());
            assertEquals(1, pool.scheduledTicks());
        }
        pool.forget(actor);
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.scheduledTicks());
    }

    @Test void noPassiveResetDuringLongAbsenceAndExplicitClearResetsClock() {
        assertEquals(0, pool.add(actor, "energy", -500, 0));
        pool.tick(500_000);
        assertEquals(0, pool.amount(actor, "energy", 500_000));
        assertEquals(0, pool.scheduledTicks());
        pool.add(actor, "mana", -30, 500_000);
        pool.clear();
        assertEquals(0, pool.trackedBalances());
        assertEquals(0, pool.scheduledTicks());
        assertEquals(8, pool.amount(actor, "energy", 0));
    }

    @Test void invalidCostsDoNotChargeOrInitializeBalances() {
        for (double price : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            var cost = Map.of("mana", 10d, "rage", price);
            assertThrows(IllegalArgumentException.class, () -> pool.pay(actor, cost, 0));
            assertThrows(IllegalArgumentException.class, () -> pool.canPay(actor, cost, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> pool.pay(actor, Map.of("mana", 5d, "unknown", 2d), 0));
        assertThrows(IllegalArgumentException.class, () -> pool.add(actor, "mana", Double.NaN, 0));
        assertEquals(0, pool.trackedBalances());
        assertTrue(pool.pay(actor, Map.of(), 0));
        assertTrue(pool.pay(actor, Map.of("mana", 0d), 0));
        assertEquals(100, pool.amount(actor, "mana", 0));
    }

    @Test void definitionsAreImmutableAndTimesMustNotRewind() {
        var definitions = new HashMap<String, ResourceDefinition>();
        definitions.put("mana", new ResourceDefinition(1, 0, .1));
        var ledger = new ResourcePool(definitions);
        definitions.clear();
        for (int i = 0; i < 200; i++) assertEquals(i / 200d, ledger.amount(actor, "mana", i), 1e-15);
        assertEquals(1, ledger.amount(actor, "mana", 200));
        assertThrows(IllegalArgumentException.class, () -> ledger.tick(199));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, 11, 1));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(Double.POSITIVE_INFINITY, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> new ResourceDefinition(10, 1, Double.NaN));
    }
}
