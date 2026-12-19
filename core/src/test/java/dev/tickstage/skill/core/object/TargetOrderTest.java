package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TargetOrderTest {
    private final UUID owner = UUID.randomUUID();
    private final List<UUID> enemies = java.util.stream.IntStream.range(1, 11)
            .mapToObj(i -> new UUID(0, i)).toList();
    private final AtomicInteger scans = new AtomicInteger();

    private CombatWorld world(int count) {
        return (CombatWorld) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CombatWorld.class},
                (p, method, args) -> {
                    if (!method.getName().equals("nearestEnemy")) throw new AssertionError(method);
                    assertEquals(owner, args[0]);
                    assertEquals(owner, args[1]);
                    assertEquals(12d, args[2]);
                    Set<?> excluded = (Set<?>) args[3];
                    assertTrue(excluded.contains(owner));
                    scans.incrementAndGet();
                    return enemies.stream().limit(count).filter(id -> !excluded.contains(id)).findFirst();
                });
    }

    @Test void volleySharesOneScanPerAdditionalRankAndStopsAfterExhaustion() {
        var world = world(10);
        var order = new TargetOrder(enemies.getLast(), 8);
        for (int i = 0; i < 64; i++)
            assertEquals(enemies.get(i % 8 == 0 ? 9 : i % 8 - 1), order.next(world, owner, 12));
        assertEquals(7, scans.get());
        scans.set(0);
        world = world(2);
        order = new TargetOrder(enemies.getFirst(), 8);
        for (int i = 0; i < 64; i++) assertEquals(enemies.get(i % 2), order.next(world, owner, 12));
        assertEquals(2, scans.get());
    }

    @Test void lostLocksShareOneReplacementQueryUntilEventInvalidation() {
        var queries = new FlightQueries();
        var world = world(2);
        for (int i = 0; i < 64; i++)
            assertEquals(enemies.get(1), queries.replacement(world, owner, enemies.getFirst(), 12));
        assertEquals(1, scans.get());
        queries.invalidate();
        assertNull(queries.replacement(world(1), owner, enemies.getFirst(), 12));
        assertEquals(2, scans.get());
    }
}
