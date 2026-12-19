package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ChaseScenarioTest {
    @TempDir Path root;
    private void pack(String lifetime) throws Exception {
        var skills = Files.createDirectories(root.resolve("skills"));
        Files.writeString(skills.resolve("lights.yml"), """
                id: custom:lights
                target: self
                release:
                  - spawn:
                      group: custom:lights
                      count: 2
                      lifetime: %s
                      initial: orbit
                      verbs: {send: seek}
                      motion: {radius: 1, height: 0, spin: 0, speed: 1, range: 20, collision: 0.2, damage: 3, stagger: 2}
                      onDamage: [{add: {key: var.object.hits, value: 1}}]
                """.formatted(lifetime));
        Files.writeString(skills.resolve("send.yml"), """
                id: custom:send
                target: {range: 20}
                release: [{command: {group: 'custom:lights', verb: send}}]
                """);
    }

    private JsonObject run(String op, String value, int code) {
        var out = new ByteArrayOutputStream();
        int result = Preview.run(new String[]{"--pack", root.toString(), op, value}, new PrintStream(out), System.err);
        var text = out.toString(StandardCharsets.UTF_8);
        assertEquals(code, result, text);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test void plainYamlAndPerInstanceChecks() throws Exception {
        pack("150t");
        var script = run("--chase", "custom:lights", 0).getAsJsonObject("script");
        var steps = script.getAsJsonArray("steps");
        assertEquals("custom:send", steps.get(2).getAsJsonObject().getAsJsonObject("cast").get("skill").getAsString());
        var check = steps.get(3).getAsJsonObject().getAsJsonObject("assert");
        var expected = new JsonObject();
        check.add("objectValues", expected);
        expected.addProperty("hits", 1);
        var path = Files.writeString(root.resolve("test.json"), script.toString());
        run("--scenario", path.toString(), 0);
        expected.addProperty("hits", 2);
        Files.writeString(path, script.toString());
        assertTrue(run("--scenario", path.toString(), 1).toString().contains("objectValues.hits#"));
        expected.addProperty("hits", 0);
        script.addProperty("ticks", 150);
        steps.get(3).getAsJsonObject().addProperty("tick", 150);
        Files.writeString(path, script.toString());
        assertTrue(run("--scenario", path.toString(), 1).toString().contains("empty group"));
    }

    @Test void impossibleTimingAndUnmappedCommandsAreActionable() throws Exception {
        pack("2t");
        assertTrue(run("--chase", "custom:lights", 2).toString().contains("lifetime"));
        Files.delete(root.resolve("skills/send.yml"));
        assertTrue(run("--chase", "custom:lights", 2).toString().contains("seek"));
    }
}
