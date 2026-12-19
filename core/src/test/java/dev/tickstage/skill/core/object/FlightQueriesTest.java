package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Vec3;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlightQueriesTest {
    @Test void sameBurstSharesOnlyCompatibleVisibleTargetsUntilImpact() {
        var calls = new AtomicInteger();
        var point = new Vec3(5, 2, 0);
        var loader = getClass().getClassLoader();
        var space = (ProjectileWorld) Proxy.newProxyInstance(loader, new Class<?>[]{ProjectileWorld.class},
                (p, m, args) -> Optional.of(point));
        var world = (CombatWorld) Proxy.newProxyInstance(loader, new Class<?>[]{CombatWorld.class},
                (p, m, args) -> switch (m.getName()) {
                    case "projectileWorld" -> space;
                    case "active" -> true;
                    case "canTarget" -> { calls.incrementAndGet(); yield (double) args[3] >= 5; }
                    default -> throw new AssertionError(m);
                });
        var owner = UUID.randomUUID();
        var target = UUID.randomUUID();
        var queries = new FlightQueries();
        for (int i = 0; i < 12; i++) assertEquals(point, queries.acquire(world, owner, target, 8));
        assertEquals(1, calls.get());
        queries.invalidate();
        assertEquals(point, queries.acquire(world, owner, target, 8));
        assertNull(queries.acquire(world, owner, target, 3));
        assertEquals(point, queries.acquire(world, owner, target, 8));
        assertEquals(point, queries.acquire(world, UUID.randomUUID(), target, 8));
        assertEquals(5, calls.get());
    }
}
