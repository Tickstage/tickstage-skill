package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.api.TickstageFxApi;
import dev.tickstage.skill.core.Action;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import dev.tickstage.skill.embedded.fx.bukkit.EmbeddedFx;
import dev.tickstage.skill.embedded.fx.bukkit.FxTestPlayer;
import dev.tickstage.skill.embedded.fx.format.Playback;
import dev.tickstage.skill.embedded.fx.runtime.Anchor;
import dev.tickstage.skill.embedded.fx.runtime.AnchorPose;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static dev.tickstage.skill.paper.api.TickstageFxApi.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class PaperFxServiceTest {
    private final UUID first = new UUID(0, 1), second = new UUID(0, 2), absent = new UUID(0, 3);
    private final Playback spark = playback("spark", 10);
    private Map<String, Playback> catalog = Map.of("spark", spark);
    private boolean primary = true;
    private Runnable onAnchor = () -> {};
    private final EmbeddedFx player = FxTestPlayer.create(id -> {
        onAnchor.run();
        return id.equals(absent) ? null : Anchor.fixed(new AnchorPose("world", 1, 2, 3, 0));
    });
    private final PaperFxService service = new PaperFxService(player, () -> catalog, () -> primary);
    private final TickstageFxApi api = service;

    private static Playback playback(String id, int duration) {
        return new Playback(id, "1", "test", "1.21.11", 1, "", "", duration, 20,
                false, false, Set.of(), List.of(), List.of(), List.of(), Map.of(), 0);
    }

    @AfterEach void close() { player.close(); }

    @Test void sameAnchorInstancesAreIndependentlyAddressableAcrossCatalogReload() {
        var clock = new AtomicLong();
        try (var shared = FxTestPlayer.create(id -> Anchor.fixed(new AnchorPose("world", 1, 2, 3, 0)),
                clock::get, 2)) {
            var caller = new PaperFxService(shared, () -> catalog, () -> true);
            var peer = new PaperFxService(shared, () -> catalog, () -> true);
            var a = caller.start(first, "spark", true);
            var b = peer.start(first, "spark", false);
            assertEquals(ACCEPTED, a.result());
            assertEquals(ACCEPTED, b.result());
            assertNotNull(a.instanceId());
            assertNotNull(b.instanceId());
            assertNotEquals(a.instanceId(), b.instanceId());
            assertEquals(4, a.instanceId().version());
            assertEquals(2, caller.activeInstances());
            assertFalse(caller.stop(first));
            assertFalse(caller.active(first));
            catalog = Map.of();
            assertTrue(caller.active(a.instanceId()));
            assertTrue(caller.stop(a.instanceId()));
            assertFalse(caller.active(a.instanceId()));
            assertFalse(caller.stop(a.instanceId()));
            assertTrue(peer.active(b.instanceId()));
            assertEquals(1, peer.activeInstances());
            assertTrue(peer.stop(b.instanceId()));
            assertEquals(0, peer.activeInstances());
        }
    }

    @Test void heldFinalFrameStillTimesOutAndImmediateCompletionHasAHandle() {
        var clock = new AtomicLong();
        try (var shared = FxTestPlayer.create(id -> Anchor.fixed(new AnchorPose("world", 1, 2, 3, 0)),
                clock::get, 2)) {
            var fx = new PaperFxService(shared, () -> catalog, () -> true);
            catalog = Map.of("flash", playback("flash", 0));
            var completed = fx.start(first, "flash", false);
            assertEquals(ACCEPTED, completed.result());
            assertNotNull(completed.instanceId());
            assertFalse(fx.active(completed.instanceId()));
            assertFalse(fx.stop(completed.instanceId()));
            var held = fx.start(first, "flash", true);
            assertEquals(ACCEPTED, held.result());
            assertTrue(fx.active(held.instanceId()));
            for (int i = 0; i < 22; i++) {
                clock.incrementAndGet();
                shared.tick();
            }
            assertFalse(fx.active(held.instanceId()));
            assertFalse(fx.stop(held.instanceId()));
            assertEquals(0, fx.activeInstances());
        }
    }

    @Test void failureCannotLeakAHandleOrStopAnotherPlayback() {
        assertEquals(new TickstageFxApi.Start(UNKNOWN_EFFECT, null), api.start(first, "missing", false));
        assertEquals(new TickstageFxApi.Start(UNAVAILABLE, null), api.start(null, "spark", true));
        assertEquals(new TickstageFxApi.Start(UNAVAILABLE, null), api.start(absent, "spark", false));
        assertEquals(ACCEPTED, api.play(first, "spark"));
        assertEquals(new TickstageFxApi.Start(UNAVAILABLE, null), api.start(first, "spark", false));
        assertFalse(api.stop(null));
        assertFalse(api.active(null));
        assertFalse(api.stop(first));
        assertEquals(1, api.activeInstances());
        assertThrows(IllegalArgumentException.class, () -> new TickstageFxApi.Start(ACCEPTED, null));
        assertThrows(IllegalArgumentException.class, () -> new TickstageFxApi.Start(CLOSED, first));
        assertThrows(NullPointerException.class, () -> new TickstageFxApi.Start(null, null));
    }

    @Test void queriesAndPlaybackTrackTheLatestCatalogWithoutMutatingSnapshots() {
        var snapshot = api.effectIds();
        assertEquals(Set.of("spark"), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertEquals(UNKNOWN_EFFECT, api.play(first, null));
        assertEquals(UNKNOWN_EFFECT, api.play(first, "missing"));
        assertEquals(0, player.skipped());
        assertEquals(ACCEPTED, api.play(first, "spark"));
        catalog = Map.of("flash", playback("flash", 0));
        assertEquals(Set.of("spark"), snapshot);
        assertEquals(Set.of("flash"), api.effectIds());
        assertEquals(UNKNOWN_EFFECT, api.play(second, "spark"));
        assertEquals(ACCEPTED, api.play(second, "flash"));
        assertEquals(1, api.activeInstances());
    }

    @Test void compiledSkillsKeepTheirPlaybackAfterReplacementOrRemoval(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("blink.yml"), """
                id: blink
                release:
                  - delay: 1t
                  - fx: {id: spark, at: caster}
                  - fx: spark
                """);
        var old = SkillFiles.load(directory, null, Map.of(), Set.of(), catalog).get("blink");
        var replacement = playback("spark", 0);
        catalog = Map.of("spark", replacement);
        var next = SkillFiles.load(directory, null, Map.of(), Set.of(), catalog).get("blink");
        catalog = Map.of();
        assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory, null, Map.of(), Set.of(), catalog));
        var host = new PaperCombatWorld(null, null, null, null, player, () -> {});
        host.fx((Action.Fx) next.release().get(1), second, second);
        assertEquals(0, player.size());
        host.fx((Action.Fx) old.release().get(1), first, first);
        host.fx((Action.Fx) old.release().get(2), first, second);
        assertEquals(2, player.size());
        assertEquals(UNKNOWN_EFFECT, api.play(second, "spark"));
    }

    @Test void builtinsCannotBeOverriddenByPackAssets(@TempDir Path directory) {
        for (String id : List.of("lightning_arc", "tickstage:chime", "tickstage:guard_ring", "tickstage:boundary", "tickstage:wind")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> SkillFiles.load(directory, null, Map.of(), Set.of(), Map.of(id, playback(id, 0))));
            assertTrue(error.getMessage().contains(id));
        }
    }

    @Test void preparationHoldsTheFinalFrameAndStopsOnlyItsOwnInstance(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("ward.yml"), """
                id: ward
                cast: {duration: 5t, fx: spark}
                release: [{damage: 1}]
                """);
        assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(dir));
        var data = playback("spark", 0);
        var skill = SkillFiles.load(dir, null, Map.of(), Set.of(), Map.of("spark", data)).get("ward");
        var host = new PaperCombatWorld(null, null, null, null, player, () -> {});
        var id = host.startPreparationFx(skill.preparation().fx(), first, first);
        assertTrue(player.active(id));
        var other = api.start(second, "spark", true);
        host.stopPreparationFx(id);
        assertFalse(player.active(id));
        assertTrue(api.active(other.instanceId()));
        assertEquals(1, player.size());
    }

    @Test void missingAnchorsAndSharedCapacityDoNotStopOtherCallers() {
        assertEquals(UNAVAILABLE, api.play(null, "spark"));
        assertEquals(UNAVAILABLE, api.play(absent, "spark"));
        assertTrue(player.play(spark, first));
        assertEquals(UNAVAILABLE, api.play(first, "spark"));
        assertEquals(ACCEPTED, api.play(second, "spark"));
        assertEquals(UNAVAILABLE, api.play(new UUID(0, 4), "spark"));
        assertEquals(2, api.activeInstances());
        service.close();
        assertEquals(2, player.size());
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    @Test void fixedPointUsesTheLiveCatalogAndCanBeStoppedThroughTheSameService() {
        var world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
            case "getUID" -> second;
            case "getName" -> "test";
            case "isChunkLoaded" -> args[0].equals(1) && args[1].equals(-1);
            default -> throw new AssertionError(method);
        });
        var owner = proxy(Entity.class, (p, method, args) -> switch (method.getName()) {
            case "isValid" -> true;
            case "isDead" -> false;
            case "getWorld" -> world;
            default -> throw new AssertionError(method);
        });
        var server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
            case "getCurrentTick" -> 0;
            case "isPrimaryThread" -> primary;
            case "getWorld" -> second.equals(args[0]) ? world : null;
            case "getEntity" -> first.equals(args[0]) ? owner : null;
            default -> throw new AssertionError(method);
        });
        var plugin = proxy(Plugin.class, (p, method, args) -> switch (method.getName()) {
            case "getServer" -> server;
            case "getLogger" -> java.util.logging.Logger.getAnonymousLogger();
            case "namespace" -> "testplugin";
            default -> throw new AssertionError(method);
        });
        try (var live = new EmbeddedFx(plugin, 2, 1, 0)) {
            TickstageFxApi service = new PaperFxService(live, () -> catalog, () -> primary);
            catalog = Map.of("flash", playback("flash", 0));
            assertEquals(UNAVAILABLE, service.startAt(first, "flash", second, 16, 0, 0, 0, true).result());
            var held = service.startAt(first, "flash", second, 16, 0, -1, 90, true);
            assertEquals(ACCEPTED, held.result());
            assertTrue(service.active(held.instanceId()));
            catalog = Map.of();
            assertEquals(UNKNOWN_EFFECT, service.startAt(first, "flash", second, 16, 0, -1, 90, true).result());
            assertTrue(service.stop(held.instanceId()));
            assertEquals(0, service.activeInstances());
        }
    }

    @Test void fixedPointFailuresPreserveTheApiResultContract() {
        assertEquals(UNKNOWN_EFFECT, api.startAt(first, "missing", second, 0, 0, 0, 0, false).result());
        assertEquals(UNAVAILABLE, api.startAt(null, "spark", second, 0, 0, 0, 0, false).result());
        assertEquals(UNAVAILABLE, api.startAt(first, "spark", null, 0, 0, 0, 0, false).result());
        assertEquals(UNAVAILABLE, api.startAt(first, "spark", second, 0, 0, 0, 0, false).result());
        assertEquals(0, api.activeInstances());
    }

    @Test void threadGuardAndDisableProtectStaleReferences() {
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.play(first, "spark"));
        assertThrows(IllegalStateException.class, () -> api.startAt(first, "spark", second, 0, 0, 0, 0, true));
        assertThrows(IllegalStateException.class, () -> api.start(first, "spark", true));
        assertThrows(IllegalStateException.class, () -> api.active(first));
        assertThrows(IllegalStateException.class, () -> api.stop(first));
        assertThrows(IllegalStateException.class, api::effectIds);
        assertThrows(IllegalStateException.class, api::activeInstances);
        assertThrows(IllegalStateException.class, service::close);
        primary = true;
        service.close();
        service.close();
        assertEquals(CLOSED, api.play(first, "spark"));
        assertEquals(CLOSED, api.startAt(first, "spark", second, 0, 0, 0, 0, false).result());
        assertEquals(new TickstageFxApi.Start(CLOSED, null), api.start(first, "spark", false));
        assertThrows(IllegalStateException.class, () -> api.active(first));
        assertThrows(IllegalStateException.class, () -> api.stop(first));
        assertThrows(IllegalStateException.class, api::effectIds);
        assertThrows(IllegalStateException.class, api::activeInstances);
        var replacement = new PaperFxService(player, () -> catalog, () -> true);
        assertEquals(ACCEPTED, replacement.play(first, "spark"));
        assertEquals(CLOSED, api.play(second, "spark"));
        assertEquals(1, replacement.activeInstances());
    }

    @Test void reentrantDisableIsReportedDuringSynchronousPlayback() {
        onAnchor = () -> {
            service.close();
            player.close();
        };
        assertEquals(new TickstageFxApi.Start(CLOSED, null), api.start(first, "spark", true));
        assertEquals(CLOSED, api.play(first, "spark"));
        assertEquals(CLOSED, api.startAt(first, "spark", second, 0, 0, 0, 0, false).result());
        assertEquals(0, player.size());
    }

    @Test void replacingOrUnloadingRetiresOnlyInstancesOfOldPlayback() {
        var other = playback("other", 10);
        catalog = Map.of("spark", spark, "other", other);
        var crown = api.start(first, "spark", true);
        var sibling = api.start(second, "other", true);
        assertTrue(api.active(crown.instanceId()));
        assertTrue(api.active(sibling.instanceId()));
        assertEquals(0, service.retireReplaced(catalog));
        var replacement = Map.of("spark", playback("spark", 10), "other", other);
        assertEquals(1, service.retireReplaced(replacement));
        assertFalse(api.active(crown.instanceId()));
        assertTrue(api.active(sibling.instanceId()));
        catalog = replacement;
        var fresh = api.start(first, "spark", false);
        assertEquals(1, service.retireReplaced(Map.of("other", other)));
        assertFalse(api.active(fresh.instanceId()));
        assertTrue(api.active(sibling.instanceId()));
    }
}
