package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.PlayerClasses.Selection;
import dev.tickstage.skill.paper.api.SkillClassProvider;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlayerClassesTest {
    private static final Selection NONE = new Selection(null, true);
    private static final Selection UNAVAILABLE = new Selection(null, false);
    private static final Selection BLADE = new Selection("demo:blade", true);

    private final Logger logger = Logger.getAnonymousLogger();
    private final UUID actor = UUID.randomUUID();
    private Set<String> tags = Set.of();
    private boolean enabled = true;
    private int tagReads, scans, calls;
    private Supplier<String> current = BLADE::id;
    private final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
            new Class<?>[]{Player.class}, (p, method, args) -> switch (method.getName()) {
                case "getScoreboardTags" -> { tagReads++; yield tags; }
                case "getUniqueId" -> actor;
                default -> throw new AssertionError(method);
            });
    @Test void sessionsSkipUnclassifiedPacksAndInvalidateQueuedActionsOnObservedChanges() {
        var changed = new ArrayList<UUID>();
        var source = new PlayerClasses(new SimpleServicesManager(), logger, "");
        var sessions = new ClassSessions(source, id -> player, changed::add);
        assertSame(ClassSessions.SHARED, sessions.read(player));
        assertSame(ClassSessions.SHARED, sessions.resume(player));
        assertNull(sessions.guard(actor, ClassSessions.SHARED));
        assertEquals(0, tagReads);
        sessions.enable(true);
        var unassigned = sessions.read(player);
        assertNull(unassigned.id());
        assertSame(unassigned, sessions.resume(player));
        tags = Set.of("tskill.class.ember");
        assertNull(sessions.resume(player));
        var ember = sessions.read(player);
        var guard = sessions.guard(actor, ember);
        assertTrue(guard.getAsBoolean());
        tags = Set.of("tskill.class.frost");
        assertFalse(guard.getAsBoolean());
        tags = Set.of("tskill.class.ember");
        assertFalse(guard.getAsBoolean());
        assertNotSame(ember, sessions.read(player));
        assertEquals(List.of(actor, actor, actor), changed);
        tags = Set.of("tskill.class.ember", "tskill.class.frost");
        assertNull(sessions.read(player));
        assertNull(sessions.resume(player));
        assertEquals(4, changed.size());
        tags = Set.of("tskill.class.ember");
        var current = sessions.read(player);
        sessions.forget(actor);
        assertFalse(sessions.guard(actor, current).getAsBoolean());
        sessions.close();
        assertNull(sessions.read(player));
    }

    private final Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
            new Class<?>[]{Plugin.class}, (p, method, args) -> switch (method.getName()) {
                case "getName" -> "Profiles";
                case "isEnabled" -> enabled;
                default -> throw new AssertionError(method);
            });
    private final SkillClassProvider provider = new SkillClassProvider() {
        @Override public String id() { return "demo:classes"; }
        @Override public String currentClass(UUID id) {
            assertEquals(actor, id);
            calls++;
            return current.get();
        }
    };
    private final List<RegisteredServiceProvider<SkillClassProvider>> registrations = new ArrayList<>();
    private final SimpleServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> type) {
            assertEquals(SkillClassProvider.class, type);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };

    @BeforeEach void quiet() { logger.setUseParentHandlers(false); }

    private void register() {
        registrations.add(new RegisteredServiceProvider<>(SkillClassProvider.class, provider, ServicePriority.Normal, plugin));
    }

    @Test void tagsAreLiveAndOnlyOneValidClassTagIsAccepted() {
        register();
        for (String id : new String[]{null, "", " "}) {
            var classes = new PlayerClasses(services, logger, id);
            assertNull(classes.selector());
            tags = Set.of("guild:blue", "tskill.other", "tskill.classic");
            assertEquals(NONE, classes.read(player));
            tags = Set.of("guild:blue", "tskill.class.demo:blade");
            assertEquals(BLADE, classes.read(player));
            tags = Set.of("tskill.class.demo:blade", "tskill.class.archer");
            assertEquals(UNAVAILABLE, classes.read(player));
            for (String bad : List.of("", "Demo", "a:b:c", "bad id", "a".repeat(97))) {
                tags = Set.of("tskill.class." + bad);
                assertEquals(UNAVAILABLE, classes.read(player));
            }
            tags = Set.of("tskill.class.archer");
            assertEquals(new Selection("archer", true), classes.read(player));
            classes.close();
            assertEquals(UNAVAILABLE, classes.read(player));
        }
        assertEquals(0, scans);
        assertEquals(0, calls);
    }

    @Test void explicitProviderNeverConsultsTagsEvenWhenMissingDisabledOrAmbiguous() {
        tags = Set.of("tskill.class.demo:blade");
        var classes = new PlayerClasses(services, logger, provider.id());
        assertEquals(UNAVAILABLE, classes.read(player));
        register();
        classes.selector().serviceChanged(SkillClassProvider.class, true);
        assertEquals(BLADE, classes.read(player));
        current = () -> null;
        assertEquals(NONE, classes.read(player));
        assertEquals(2, scans);
        enabled = false;
        assertEquals(UNAVAILABLE, classes.read(player));
        enabled = true;
        register();
        classes.selector().serviceChanged(SkillClassProvider.class, false);
        assertEquals(UNAVAILABLE, classes.read(player));
        registrations.clear();
        classes.selector().serviceChanged(SkillClassProvider.class, false);
        assertEquals(UNAVAILABLE, classes.read(player));
        assertEquals(0, tagReads);
        assertEquals(2, calls);
        assertThrows(IllegalArgumentException.class, () -> new PlayerClasses(services, logger, "Bad ID"));
    }

    @Test void exceptionsAndMalformedResultsAreNotRetriedAndDoNotPoisonTheNextRead() {
        register();
        var classes = new PlayerClasses(services, logger, provider.id());
        for (String bad : List.of("", "Bad", "a:", "a".repeat(97))) {
            current = () -> bad;
            assertEquals(UNAVAILABLE, classes.read(player));
        }
        current = () -> { throw new IllegalStateException("profile not loaded"); };
        assertEquals(UNAVAILABLE, classes.read(player));
        current = () -> { throw new NoClassDefFoundError(); };
        assertEquals(UNAVAILABLE, classes.read(player));
        current = BLADE::id;
        assertEquals(BLADE, classes.read(player));
        assertEquals(7, calls);
        assertEquals(1, scans);
    }

    @Test void reentryAndSameObjectReregistrationInvalidateTheOuterSelection() {
        register();
        var classes = new PlayerClasses(services, logger, provider.id());
        current = () -> {
            assertEquals(UNAVAILABLE, classes.read(player));
            return BLADE.id();
        };
        assertEquals(UNAVAILABLE, classes.read(player));
        current = () -> {
            registrations.clear();
            register();
            classes.selector().serviceChanged(SkillClassProvider.class, false);
            return BLADE.id();
        };
        assertEquals(UNAVAILABLE, classes.read(player));
        current = BLADE::id;
        assertEquals(BLADE, classes.read(player));
        current = () -> {
            classes.close();
            return BLADE.id();
        };
        assertEquals(UNAVAILABLE, classes.read(player));
        assertEquals(UNAVAILABLE, classes.read(player));
        assertEquals(4, calls);
    }

    @Test void offThreadReadsRejectBeforeTouchingBukkitOrTheProvider() {
        register();
        for (String id : List.of("", provider.id())) {
            var classes = new PlayerClasses(services, logger, id);
            assertEquals(UNAVAILABLE, CompletableFuture.supplyAsync(() -> classes.read(player)).join());
        }
        assertEquals(0, tagReads);
        assertEquals(0, calls);
    }
}
