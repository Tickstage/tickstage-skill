package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.api.TickstageFxApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import studio.fx.player.bukkit.EmbeddedFx;
import studio.fx.player.bukkit.FxTestPlayer;
import studio.fx.player.format.Playback;
import studio.fx.player.runtime.Anchor;
import studio.fx.player.runtime.AnchorPose;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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

    @Test void threadGuardAndDisableProtectStaleReferences() {
        primary = false;
        assertThrows(IllegalStateException.class, () -> api.play(first, "spark"));
        assertThrows(IllegalStateException.class, api::effectIds);
        assertThrows(IllegalStateException.class, api::activeInstances);
        assertThrows(IllegalStateException.class, service::close);
        primary = true;
        service.close();
        service.close();
        assertEquals(CLOSED, api.play(first, "spark"));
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
        assertEquals(CLOSED, api.play(first, "spark"));
        assertEquals(0, player.size());
    }
}
