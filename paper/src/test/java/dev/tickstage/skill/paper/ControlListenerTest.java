package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.control.Control;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ControlListenerTest {
    private final UUID actor = UUID.randomUUID();
    private final EnumSet<Control> controls = EnumSet.noneOf(Control.class);
    private final ControlListener listener = new ControlListener(
            (id, control) -> id.equals(actor) && controls.contains(control),
            () -> controls.contains(Control.ROOT) || controls.contains(Control.STUN) ? 1 : 0);
    private final Location from = new Location(null, -2, 100, 3, 80, 25);
    private final Location to = new Location(null, -1, 98, 5, 40, -10);

    @Test void rootAndStunConstrainOnlyHorizontalMovement() {
        for (Control control : EnumSet.of(Control.ROOT, Control.STUN)) {
            controls.add(control);
            var result = listener.restrict(actor, from, to);
            assertNotNull(result);
            assertEquals(-2, result.getX());
            assertEquals(3, result.getZ());
            assertEquals(98, result.getY());
            assertEquals(40, result.getYaw());
            assertEquals(-10, result.getPitch());
            assertEquals(-1, to.getX());
            assertNull(listener.restrict(actor, from, result));
            assertNull(listener.restrict(UUID.randomUUID(), from, to));
            controls.clear();
        }
    }

    @Test void teleportsAndSilenceDoNotInterfereWithMovement() {
        controls.add(Control.SILENCE);
        assertNull(listener.restrict(actor, from, to));
        controls.add(Control.STUN);
        var teleport = new PlayerTeleportEvent(null, from, to, PlayerTeleportEvent.TeleportCause.PLUGIN);
        listener.move(teleport);
        assertSame(to, teleport.getTo());
        assertFalse(teleport.isCancelled());
    }

    @Test void onlyStunBlocksMeleeAndAlreadyReleasedDamageIsExempt() {
        controls.addAll(EnumSet.of(Control.ROOT, Control.SILENCE));
        assertFalse(listener.blocksAttack(actor, DamageCause.ENTITY_ATTACK, false));
        controls.add(Control.STUN);
        for (DamageCause cause : DamageCause.values()) {
            assertFalse(listener.blocksAttack(actor, cause, true));
            assertEquals(cause == DamageCause.ENTITY_ATTACK || cause == DamageCause.ENTITY_SWEEP_ATTACK,
                    listener.blocksAttack(actor, cause, false));
        }
        assertFalse(listener.blocksAttack(UUID.randomUUID(), DamageCause.ENTITY_ATTACK, false));
    }

    @Test void registersMobMovementOnlyOnTransitionIntoMovementControl() {
        var registrations = new AtomicInteger();
        PluginManager manager = proxy(PluginManager.class, "registerEvents", () -> {
            registrations.incrementAndGet();
            return null;
        });
        Server server = proxy(Server.class, "getPluginManager", () -> manager);
        Plugin plugin = proxy(Plugin.class, "getServer", () -> server);
        controls.add(Control.SILENCE);
        listener.sync(plugin);
        assertEquals(0, registrations.get());
        controls.add(Control.STUN);
        listener.sync(plugin);
        controls.add(Control.ROOT);
        listener.sync(plugin);
        assertEquals(1, registrations.get());
        controls.clear();
        listener.sync(plugin);
        controls.add(Control.ROOT);
        listener.sync(plugin);
        assertEquals(2, registrations.get());
        listener.close();
        listener.sync(plugin);
        assertEquals(2, registrations.get());
        assertNull(listener.restrict(actor, from, to));
    }

    private static <T> T proxy(Class<T> type, String method, java.util.function.Supplier<?> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, called, args) -> {
            assertEquals(method, called.getName());
            return answer.get();
        }));
    }
}
