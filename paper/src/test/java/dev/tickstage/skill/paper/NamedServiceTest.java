package dev.tickstage.skill.paper;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class NamedServiceTest {
    private record Service(String id) {}

    private final List<RegisteredServiceProvider<Service>> registrations = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();
    private boolean enabled = true;
    private int scans;
    private Runnable duringLookup = () -> {};
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> service) {
            assertEquals(Service.class, service);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };

    private NamedService<Service> selector() {
        logger.setLevel(Level.OFF);
        return new NamedService<>(services, logger, Service.class, "stats", service -> {
            duringLookup.run();
            if (service.id() == null) throw new IllegalStateException("broken provider");
            return service.id();
        });
    }

    private Service register(String owner, String id) {
        var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> owner;
                    case "isEnabled" -> enabled;
                    default -> throw new AssertionError(method);
                });
        var service = new Service(id);
        registrations.add(new RegisteredServiceProvider<>(Service.class, service, ServicePriority.Normal, plugin));
        return service;
    }

    @Test void unrelatedEventsDoNotScanAndAsyncNotificationsCoalesce() {
        var named = selector();
        assertFalse(named.available());
        assertThrows(IllegalStateException.class, named::require);
        named.serviceChanged(String.class, true);
        named.serviceChanged(String.class, false);
        assertFalse(named.available());
        register("Broken", null);
        register("Other", "stats2");
        var service = register("Levels", "stats");
        named.serviceChanged(Service.class, true);
        named.serviceChanged(Service.class, true);
        assertEquals(1, scans);
        assertSame(service, named.require());
        assertTrue(named.available());
        assertEquals(2, scans);
        enabled = false;
        assertFalse(named.available());
        assertThrows(IllegalStateException.class, named::require);
        enabled = true;
        assertSame(service, named.require());
        assertEquals(2, scans);
    }

    @Test void initialConflictDoesNotPinEitherOwnerAndSubsequentOwnerCannotChange() {
        register("Wrong", "stats");
        var original = register("Right", "stats");
        var named = selector();
        assertFalse(named.available());
        registrations.removeFirst();
        named.serviceChanged(Service.class, false);
        assertEquals(2, scans);
        assertSame(original, named.require());
        register("Right", "stats");
        named.serviceChanged(Service.class, false);
        assertThrows(IllegalStateException.class, named::require);
        registrations.clear();
        named.serviceChanged(Service.class, false);
        assertFalse(named.available());
        register("Wrong", "stats");
        named.serviceChanged(Service.class, false);
        assertThrows(IllegalStateException.class, named::require);
        registrations.clear();
        var replacement = register("Right", "stats");
        named.serviceChanged(Service.class, false);
        assertSame(replacement, named.require());
    }

    @Test void synchronousUnregisterAndCloseImmediatelyInvalidateTheProvider() {
        register("Plugin", "stats");
        var named = selector();
        registrations.clear();
        named.serviceChanged(Service.class, false);
        assertEquals(2, scans);
        assertThrows(IllegalStateException.class, named::require);
        register("Plugin", "stats");
        named.serviceChanged(Service.class, true);
        named.close();
        named.serviceChanged(Service.class, false);
        named.serviceChanged(Service.class, true);
        assertFalse(named.available());
        assertThrows(IllegalStateException.class, named::require);
        assertEquals(2, scans);
    }

    @Test void providerCallbackCannotPublishAnAlreadyRemovedRegistrationOrReviveClosedSelector() {
        var named = selector();
        register("Removed", "stats");
        duringLookup = () -> {
            registrations.clear();
            named.serviceChanged(Service.class, false);
            assertFalse(named.available());
        };
        named.serviceChanged(Service.class, false);
        duringLookup = () -> {};
        var replacement = register("NewOwner", "stats");
        assertSame(replacement, named.require());
        duringLookup = named::close;
        named.serviceChanged(Service.class, false);
        assertThrows(IllegalStateException.class, named::require);
    }

    @Test void invalidConfiguredIdFailsBeforeScanning() {
        for (var id : List.of("", " ", "Bad", "bad name")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new NamedService<>(services, logger, Service.class, id, Service::id));
        }
        assertEquals(0, scans);
    }
}
