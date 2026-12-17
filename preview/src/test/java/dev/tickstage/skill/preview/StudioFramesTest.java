package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import studio.fx.player.format.Op;
import studio.fx.player.format.Playback;
import studio.fx.player.format.Transform;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioFramesTest {
    private static final String A = "demo:one", B = "demo:two";
    private static final Transform IDLE = transform(1);
    private static final double EPS = 1e-7;

    private static Transform transform(double y) {
        return new Transform(new double[]{0,y,1}, new double[]{0,0,0,1}, new double[]{1,1,1});
    }

    private static Playback effect(boolean fixed) {
        return new Playback("gem", "1", "demo", "1.21.11", 75, "0".repeat(40), "0".repeat(64),
                4, 6, fixed, true, Set.of(A, B),
                List.of(new Playback.EntitySpec("display", "fixed", 12, 1)), List.of(), List.of(),
                Map.of(0, List.of(new Op.Spawn("display", A, IDLE)),
                        1, List.of(new Op.TransformTo("display", transform(5), 2)),
                        2, List.of(new Op.Model("display", B))), 3);
    }

    private static List<Replay.Frame> frames(int deadAt) {
        return IntStream.rangeClosed(0, 9).mapToObj(tick -> new Replay.Frame(tick, 0, "idle", 0, 0, -1,
                0, 0, 0, Map.of(), List.of(new Replay.Actor("caster", "party", tick < deadAt ? 20 : 0, 20,
                2*tick, 0, 0, tick == 0 ? -90 : 0)))).toList();
    }

    private static JsonObject event(long id, String phase, int tick, boolean point) {
        var e = new JsonObject();
        e.addProperty("tick", tick);
        e.addProperty("id", "gem");
        e.addProperty("instance", id);
        e.addProperty("type", "fx");
        e.addProperty("phase", phase);
        e.addProperty("x", 0);
        e.addProperty("y", 0);
        e.addProperty("z", 0);
        e.addProperty("yaw", -90);
        e.addProperty("from", "caster");
        if (!point) e.addProperty("to", "caster");
        return e;
    }

    @Test void followsCurrentAnchorRetargetsAndChangesModelsAtPlaybackTicks() {
        var output = new StudioFrames(frames(20)).render(List.of(event(1,"play",0,false)), Map.of("gem", effect(false)));
        assertEquals(10, output.size());
        var first = output.getFirst().getFirst();
        assertEquals(A, first.model());
        assertEquals(12, first.brightness());
        assertArrayEquals(new double[]{1,1,0}, first.position(), EPS);
        assertArrayEquals(new double[]{2,1,1}, output.get(1).getFirst().position(), EPS);
        var half = output.get(2).getFirst();
        assertEquals(B, half.model());
        assertArrayEquals(new double[]{4,3,1}, half.position(), EPS);
        assertArrayEquals(new double[]{6,5,1}, output.get(3).getFirst().position(), EPS);
        assertTrue(output.get(4).isEmpty());
    }

    @Test void fixedAndGroundAnchorsKeepTheInitialYawButStillExpireOnOwnerDeath() {
        for (boolean point : List.of(true, false)) {
            var output = new StudioFrames(frames(3)).render(List.of(event(1,"start",0,point)),
                    Map.of("gem", effect(!point)));
            assertArrayEquals(new double[]{1,3,0}, output.get(2).getFirst().position(), EPS);
            assertTrue(output.get(3).isEmpty());
        }
    }

    @Test void concurrentInstancesStopIndividuallyHoldAndTimeOut() {
        var events = List.of(event(1,"start",0,false), event(2,"start",1,false),
                event(1,"stop",2,false), event(3,"start",3,false), event(3,"stop",3,false));
        var output = new StudioFrames(frames(20)).render(events, Map.of("gem", effect(false)));
        assertEquals(2, output.get(1).size());
        assertEquals(1, output.get(2).size());
        assertEquals(2, output.get(2).getFirst().instance());
        assertEquals(A, output.get(2).getFirst().model());
        assertEquals(1, output.get(3).size());
        assertEquals(B, output.get(7).getFirst().model());
        assertTrue(output.get(8).isEmpty());
    }
}
