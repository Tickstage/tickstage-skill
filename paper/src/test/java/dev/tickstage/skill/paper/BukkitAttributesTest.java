package dev.tickstage.skill.paper;

import org.bukkit.Server;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BukkitAttributesTest {
    private static final String SPEED = "minecraft:movement_speed";
    private final UUID actor = UUID.randomUUID();
    private boolean primary = true;
    private int lookups, reads;
    private double value = 0.1;
    private final Attribute speed = proxy(Attribute.class, (p, method, args) -> fail(method.toString()));
    private AttributeInstance instance = proxy(AttributeInstance.class, (p, method, args) -> {
        assertEquals("getValue", method.getName());
        reads++;
        return value;
    });
    private Entity entity = proxy(LivingEntity.class, (p, method, args) -> {
        assertEquals("getAttribute", method.getName());
        assertSame(speed, args[0]);
        return instance;
    });
    private final Server server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
        case "isPrimaryThread" -> primary;
        case "getEntity" -> {
            assertTrue(primary);
            yield actor.equals(args[0]) ? entity : null;
        }
        default -> throw new AssertionError(method);
    });

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private BukkitAttributes configured() {
        return new BukkitAttributes(server, Set.of(SPEED), key -> {
            assertTrue(primary);
            assertEquals(SPEED, key.toString());
            lookups++;
            return speed;
        });
    }

    @Test void resolvesOnlyOnceButAlwaysReadsTheCurrentInstanceAndValue() {
        var attributes = configured();
        assertEquals(1, lookups);
        assertEquals(0, reads);
        assertEquals(0.1, attributes.read(actor, SPEED));
        value = 0;
        assertEquals(0, attributes.read(actor, SPEED));
        assertEquals(2, reads);
        instance = proxy(AttributeInstance.class, (p, method, args) -> -0.2);
        assertEquals(-0.2, attributes.read(actor, SPEED));
        assertThrows(IllegalArgumentException.class, () -> attributes.read(actor, "minecraft:armor"));
        assertEquals(1, lookups);
    }

    @Test void requiresAnExplicitNamespaceAndKnownEntryAtStartup() {
        for (String bad : List.of("", "movement_speed", ":movement_speed", "minecraft:", "minecraft:A",
                "minecraft:movement speed", "a:b:c")) {
            assertThrows(IllegalArgumentException.class, () -> new BukkitAttributes(server, Set.of(bad),
                    key -> fail("Malformed key reached registry: " + key)));
        }
        var failure = assertThrows(IllegalArgumentException.class, () ->
                new BukkitAttributes(server, Set.of("example:unknown"), key -> null));
        assertTrue(failure.getMessage().contains("example:unknown"));
        assertDoesNotThrow(() -> new BukkitAttributes(server, Set.of()));
    }

    @Test void missingEntityOrInstanceDoesNotSilentlyBecomeZero() {
        var attributes = configured();
        assertThrows(IllegalStateException.class, () -> attributes.read(UUID.randomUUID(), SPEED));
        instance = null;
        assertThrows(IllegalStateException.class, () -> attributes.read(actor, SPEED));
        entity = proxy(Entity.class, (p, method, args) -> fail(method.toString()));
        assertThrows(IllegalStateException.class, () -> attributes.read(actor, SPEED));
    }

    @Test void rejectsNonFiniteValuesAndCanRecoverOnTheNextRead() {
        var attributes = configured();
        for (double bad : List.of(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            value = bad;
            assertThrows(ArithmeticException.class, () -> attributes.read(actor, SPEED));
        }
        value = 1;
        assertEquals(1, attributes.read(actor, SPEED));
    }

    @Test void guardsBothLookupAndReadBeforeAccessingBukkitOffThread() {
        var attributes = configured();
        primary = false;
        assertThrows(IllegalStateException.class, this::configured);
        assertThrows(IllegalStateException.class, () -> attributes.read(actor, SPEED));
        assertEquals(1, lookups);
        assertEquals(0, reads);
    }
}
