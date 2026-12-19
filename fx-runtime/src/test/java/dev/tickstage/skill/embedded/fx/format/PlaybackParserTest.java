package dev.tickstage.skill.embedded.fx.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import dev.tickstage.skill.embedded.fx.PlaybackFixtures;

class PlaybackParserTest {
    private static Set<String> codes(PlaybackParser.Result r) {
        Set<String> s = new TreeSet<>();
        r.errors().forEach(i -> s.add(i.code() + " " + i.pointer()));
        return s;
    }

    @Test
    void rejectsMisorderedOperationsAtTheExactPointer() throws IOException {
        var result = PlaybackParser.parse(PlaybackFixtures.read("invalid/op_order.fxp.json"));
        assertFalse(result.ok());
        assertEquals(Set.of("op_order /timeline/2/ops/2/op"), codes(result));
    }

    @Test
    void minimalFixtureParses() throws Exception {
        Playback pb = PlaybackParser.parseOrThrow(PlaybackFixtures.minimal());
        assertEquals("fixture", pb.id());
        assertEquals("1.21.11", pb.minecraft());
        assertEquals(75, pb.resourcePackFormat());
        assertEquals(20, pb.durationTicks());
        assertEquals(7, pb.opCount());
        assertTrue(pb.timeline().get(0).get(0) instanceof Op.Spawn);
        Op.TransformTo t = (Op.TransformTo) pb.timeline().get(1).get(0);
        assertEquals(9, t.duration());
        Op.Particle dust = (Op.Particle) pb.timeline().get(10).get(1);
        assertEquals(ParticleKind.DUST, dust.kind());
        assertEquals("core", dust.entity());
    }

    @Test
    void rejectsOtherPackFormatsAndMalformedHashes() throws IOException {
        JsonObject json = JsonParser.parseString(PlaybackFixtures.minimal()).getAsJsonObject();
        json.getAsJsonObject("target").addProperty("resourcePackFormat", 74);
        json.getAsJsonObject("resourcePack").addProperty("sha1", "bad");
        assertEquals(Set.of("version_mismatch /target/resourcePackFormat", "invalid_value /resourcePack/sha1"),
            codes(PlaybackParser.parse(json.toString())));
    }

    @Test
    void garbageAndHugeInputsAreRejectedWithoutThrowing() {
        assertEquals(Set.of("invalid_json "), codes(PlaybackParser.parse("{not json")));
        assertEquals(Set.of("wrong_type "), codes(PlaybackParser.parse("[]")));
        PlaybackParser.Result r = PlaybackParser.parse("x".repeat((int) PlaybackParser.MAX_INPUT_BYTES + 1));
        assertEquals(Set.of("input_too_large "), codes(r));
    }

    @Test
    void xPrefixedExtensionsAreAllowed() throws Exception {
        JsonObject o = JsonParser.parseString(PlaybackFixtures.minimal()).getAsJsonObject();
        o.addProperty("x-editor", "anything");
        assertNotNull(PlaybackParser.parseOrThrow(o.toString()));
    }

    @Test
    void parsedPlaybackIsImmutable() throws Exception {
        Playback pb = PlaybackParser.parseOrThrow(PlaybackFixtures.minimal());
        Op.Spawn s = (Op.Spawn) pb.timeline().get(0).get(0);
        s.transform().translation()[0] = 99;
        assertEquals(0.0, ((Op.Spawn) pb.timeline().get(0).get(0)).transform().translation()[0]);
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, () -> pb.timeline().get(0).clear());
    }
}
