package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioMovieTest {
    @TempDir Path root;

    private String run(int expected, String format) {
        var bytes = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        String[] args = {"--format", format, "--pack", root.toString(),
                "--scenario", root.resolve("script.json").toString()};
        int status = Preview.run(args, new PrintStream(bytes), new PrintStream(err));
        assertEquals(0, err.size());
        var result = bytes.toString(StandardCharsets.UTF_8);
        assertEquals(expected, status, () -> result.substring(0, Math.min(result.length(), 256)));
        return result;
    }

    private JsonObject page(String html) {
        assertTrue(html.startsWith("<!doctype html>"));
        assertFalse(html.contains("__SCENARIO_DATA__"));
        assertFalse(html.contains("src=\"http"));
        String start = "<script type=\"application/json\" id=\"record\">";
        int from = html.indexOf(start) + start.length();
        return JsonParser.parseString(html.substring(from, html.indexOf("</script>", from))).getAsJsonObject();
    }

    @Test void recordsExactPostInputPositionsAndKeepsFailedChecks() throws Exception {
        Files.createDirectory(root.resolve("skills"));
        Files.writeString(root.resolve("skills/test.yml"), """
                id: test
                target: self
                release:
                  - spawn:
                      group: orbiters
                      initial: orbit
                      count: 2
                      lifetime: 3t
                      verbs: {}
                      motion: {radius: 1, height: 2, spin: 30, speed: 1, range: 16, collision: 0.2, damage: 3, stagger: 0}
                """);
        var file = root.resolve("script.json");
        var input = """
                {"ticks":3,"actors":[{"id":"a","team":"blue","at":[0,0,0],"hitbox":[0.6,1.8]}],
                 "steps":[{"tick":0,"cast":{"actor":"a","skill":"test"}},
                          {"tick":1,"move":{"actor":"a","to":[0,0,4]}},
                          {"tick":1,"move":{"actor":"a","to":[0,0,2]}},
                          {"tick":2,"assert":{"actor":"a","group":"orbiters","objects":1}}]}
                """;
        Files.writeString(file, input);
        JsonObject data = page(run(1, "html"));
        assertEquals(JsonParser.parseString(run(1, "json")), data.get("report"));
        var frames = data.getAsJsonArray("frames");
        assertEquals(4, frames.size());
        var first = frames.get(0).getAsJsonObject().getAsJsonArray("objects").get(0).getAsJsonObject();
        assertEquals(1, first.getAsJsonObject("position").get("x").getAsDouble());
        assertEquals(2, first.getAsJsonObject("position").get("y").getAsDouble());
        assertEquals(.2, first.get("collision").getAsDouble());
        var one = frames.get(1).getAsJsonObject();
        assertEquals(2, one.getAsJsonArray("actors").get(0).getAsJsonObject().getAsJsonObject("position").get("z").getAsInt());
        assertEquals(.5, one.getAsJsonArray("objects").get(0).getAsJsonObject().getAsJsonObject("position").get("z").getAsDouble(), 1e-6);
        assertTrue(frames.get(3).getAsJsonObject().getAsJsonArray("objects").isEmpty());
        Files.writeString(file, input.replace("\"objects\":1", "\"objects\":2"));
        assertTrue(page(run(0, "html")).getAsJsonObject("report").get("ok").getAsBoolean());
    }

    @Test void invalidFormatAndBadInputKeepMachineReadableDiagnostics() throws Exception {
        Files.writeString(root.resolve("script.json"), "{");
        for (var format : new String[]{"gif", "html"})
            assertFalse(JsonParser.parseString(run(2, format)).getAsJsonObject().get("ok").getAsBoolean());
    }
}
