package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioTest {
    @TempDir Path root;

    private static final String ACTORS = """
            [{"id":"a","team":"blue","at":[0,0,0],"attributes":{"attack":7}},
             {"id":"b","team":"red","at":[4,0,0],"hitbox":[0.6,1.8]}]
            """;
    private static final String BOLT = """
            id: bolt
            target: {range: 10}
            cooldown: 10t
            cost: {mana: 3}
            release:
              - projectile: {speed: 32, range: 10, radius: 0.2, onHit: [{damage: caster.attack}]}
            """;

    private void pack(String source) throws IOException {
        Files.createDirectories(root.resolve("skills"));
        Files.writeString(root.resolve("skills/skill.yml"), source);
        Files.writeString(root.resolve("resources.yml"), "mana: {max: 10, initial: 10, regenPerSecond: 0}");
    }

    private JsonObject run(int expected, String script, String... options) throws IOException {
        var file = Files.writeString(root.resolve("input.json"), script);
        String[] args = options.length == 0
                ? new String[]{"--pack", root.toString(), "--scenario", file.toString()} : options;
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int status = Preview.run(args, new PrintStream(out), new PrintStream(err));
        String json = out.toString(StandardCharsets.UTF_8);
        assertEquals("", err.toString(StandardCharsets.UTF_8));
        assertEquals(expected, status, json);
        assertEquals(1, json.lines().count());
        var result = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("tickstage.scenario.v1", result.get("schema").getAsString());
        assertEquals(expected == 0, result.get("ok").getAsBoolean());
        return result;
    }

    private String scenario(String steps) {
        return "{\"ticks\":10,\"actors\":" + ACTORS + ",\"steps\":[" + steps + "]}";
    }

    @Test void actualProjectileDamageCooldownBalanceAndMovementReplayDeterministically() throws IOException {
        pack(BOLT);
        var input = scenario("""
                {"tick":0,"cast":{"actor":"a","skill":"bolt","target":"b"}},
                {"tick":0,"cast":{"actor":"a","skill":"bolt","target":"b","expect":"COOLDOWN"}},
                {"tick":1,"move":{"actor":"b","to":[5,0,0]}},
                {"tick":5,"assert":{"actor":"a","resources":{"mana":7},"hits":1}},
                {"tick":5,"assert":{"actor":"b","health":93,"hits":0}}
                """);
        var result = run(0, input);
        assertEquals(result, run(0, input));
        assertEquals(6, result.getAsJsonArray("checks").size());
        var hit = result.getAsJsonArray("events").get(3).getAsJsonObject();
        assertEquals("hit", hit.get("type").getAsString());
        assertEquals("b", hit.get("target").getAsString());
        assertEquals(7, hit.get("damage").getAsInt());
        assertEquals(3, hit.get("tick").getAsInt());
    }

    @Test void terrainWinsAndMismatchReturnsAnActionableReport() throws IOException {
        pack(BOLT);
        var result = run(1, scenario("""
                {"tick":0,"obstacle":{"min":[2,-1,-1],"max":[3,1,1]}},
                {"tick":0,"cast":{"actor":"a","skill":"bolt","target":"b"}},
                {"tick":5,"assert":{"actor":"a","hits":0}},
                {"tick":5,"assert":{"actor":"b","health":93}}
                """));
        var failed = result.getAsJsonArray("checks").get(2).getAsJsonObject();
        assertFalse(failed.get("ok").getAsBoolean());
        assertEquals(93, failed.get("expected").getAsInt());
        assertEquals(100, failed.get("actual").getAsInt());
        assertEquals("health", failed.get("field").getAsString());
        assertEquals(5, failed.get("tick").getAsInt());
        assertEquals("b", failed.get("actor").getAsString());
    }

    @Test void stateRequiresLiveObjectsAndExpiryIsReportedAtItsTick() throws IOException {
        pack("""
                id: summon
                target: self
                release:
                  - spawn: {group: blades, count: 2, lifetime: 3t, initial: orbit, verbs: {}}
                """);
        var result = run(1, scenario("""
                {"tick":0,"cast":{"actor":"a","skill":"summon"}},
                {"tick":0,"assert":{"actor":"a","group":"blades","objects":2,"state":"orbit"}},
                {"tick":3,"assert":{"actor":"a","group":"blades","objects":0,"state":"orbit"}}
                """));
        assertEquals(5, result.getAsJsonArray("events").size());
        var expired = result.getAsJsonArray("events").get(4).getAsJsonObject();
        assertEquals("EXPIRED", expired.get("kind").getAsString());
        assertEquals(3, expired.get("tick").getAsInt());
        assertFalse(result.getAsJsonArray("checks").get(4).getAsJsonObject().get("ok").getAsBoolean());
    }

    @Test void rejectsTyposDuplicateFieldsAndInvalidOrderingWithoutLeakingCompilerOutput() throws IOException {
        pack(BOLT);
        for (String step : new String[]{
                "{\"tick\":0,\"assert\":{\"actor\":\"b\",\"heath\":1}}",
                "{\"tick\":0,\"tick\":1,\"assert\":{\"actor\":\"b\",\"hits\":1}}",
                "{\"tick\":0,\"assert\":{\"actor\":\"unknown\",\"hits\":1}}",
                "{\"tick\":0,\"assert\":{\"actor\":\"a\",\"hits\":\"1\"}}",
                "{\"tick\":0,\"assert\":{\"actor\":\"a\"}}",
                "{\"tick\":0,\"cast\":{\"actor\":\"a\",\"skill\":\"unknown\"}}",
                "{\"tick\":12,\"cast\":{\"actor\":\"a\",\"skill\":\"bolt\"}}",
                "{\"tick\":2,\"assert\":{\"actor\":\"b\",\"hits\":0}},{\"tick\":1,\"assert\":{\"actor\":\"b\",\"hits\":0}}"})
            assertFalse(run(2, scenario(step)).getAsJsonArray("errors").isEmpty());
        run(2, "[]", "--scenario", "missing");
        run(2, "{broken");
        run(2, " ".repeat(262145));
        pack("invalid: oops");
        assertTrue(run(2, scenario("{}")).getAsJsonArray("errors").toString().contains("skill.yml"));
    }

    private static final String ORBIT = """
            id: orbit
            target: self
            release:
              - spawn:
                  group: blades
                  count: 2
                  lifetime: 5t
                  initial: orbit
                  verbs: {}
                  motion: {radius: 1, height: 0, spin: 0, speed: 1, range: 16, collision: 0.1, damage: 1, stagger: 0}
            """;

    @Test void poseLimitsUseOnlyRequestedOwnerAndReportActualWorstCaseAtStepTime() throws IOException {
        pack(ORBIT);
        var script = scenario("""
                {"tick":0,"cast":{"actor":"a","skill":"orbit"}},
                {"tick":0,"cast":{"actor":"b","skill":"orbit"}},
                {"tick":1,"assert":{"actor":"a","group":"blades","minSpacing":2,"aim":{"target":"b","maxAngle":0}}},
                {"tick":1,"move":{"actor":"b","to":[0,0,0]}},
                {"tick":1,"assert":{"actor":"a","group":"blades","minSpacing":2.1,"aim":{"target":"b","maxAngle":179}}}
                """);
        var result = run(1, script);
        assertEquals(result, run(1, script));
        var checks = result.getAsJsonArray("checks");
        assertEquals(6, checks.size());
        assertTrue(checks.get(2).getAsJsonObject().get("ok").getAsBoolean());
        assertTrue(checks.get(3).getAsJsonObject().get("ok").getAsBoolean());
        var distance = checks.get(4).getAsJsonObject();
        assertFalse(distance.get("ok").getAsBoolean());
        assertEquals(2, distance.get("actual").getAsDouble(), 1e-8);
        var angle = checks.get(5).getAsJsonObject();
        assertEquals("blades.aim.b.maxAngle", angle.get("field").getAsString());
        assertEquals(180, angle.get("actual").getAsDouble(), 1e-8);
        assertFalse(angle.get("ok").getAsBoolean());
    }

    @Test void undefinedGeometryNeverPassesEvenAtTheMostPermissiveLimits() throws IOException {
        var script = scenario("""
                {"tick":0,"cast":{"actor":"a","skill":"orbit"}},
                {"tick":0,"move":{"actor":"b","to":[1,0,0]}},
                {"tick":0,"assert":{"actor":"a","group":"blades","minSpacing":0,"aim":{"target":"b","maxAngle":180}}},
                {"tick":5,"assert":{"actor":"a","group":"blades","minSpacing":0,"aim":{"target":"b","maxAngle":180}}}
                """);
        for (String source : new String[]{ORBIT.replace("count: 2", "count: 1"),
                ORBIT.substring(0, ORBIT.indexOf("motion:"))}) {
            pack(source);
            var checks = run(1, script).getAsJsonArray("checks");
            assertEquals(5, checks.size());
            for (int i = 1; i < 5; i++) {
                var check = checks.get(i).getAsJsonObject();
                assertFalse(check.get("ok").getAsBoolean());
                assertTrue(check.get("actual").getAsJsonPrimitive().isString());
            }
        }
    }

    @Test void malformedGeometryIsInputErrorEvenWhenTheGroupIsEmpty() throws IOException {
        pack(ORBIT);
        for (String assertion : new String[]{
                "\"minSpacing\":1",
                "\"group\":\"blades\",\"minSpacing\":-1",
                "\"group\":\"blades\",\"aim\":{\"target\":\"unknown\",\"maxAngle\":1}",
                "\"group\":\"blades\",\"aim\":{\"target\":\"b\",\"maxAngle\":181}",
                "\"group\":\"blades\",\"aim\":{\"target\":\"b\",\"maxAngle\":0,\"typo\":1}",
                "\"group\":\"blades\",\"aim\":{\"target\":\"b\"}"}) {
            var script = scenario("{\"tick\":0,\"assert\":{\"actor\":\"a\"," + assertion + "}}");
            assertTrue(run(2, script).getAsJsonArray("errors").toString().contains("steps[0]"));
        }
    }

    @Test void eventBudgetAbortsRunBeforeTheRequestedEnd() throws IOException {
        pack("""
                id: summon
                target: self
                release:
                  - spawn:
                      group: blades
                      count: 64
                      lifetime: 1200t
                      initial: orbit
                      verbs: {}
                      motion: {radius: 2.4, height: 1, spin: 5, speed: 1, range: 16, collision: 0.1, damage: 1, stagger: 0}
                """);
        var script = scenario("{\"tick\":0,\"cast\":{\"actor\":\"a\",\"skill\":\"summon\"}}")
                .replace("\"ticks\":10", "\"ticks\":1200");
        var result = run(1, script);
        assertTrue(result.get("ticks").getAsInt() < 1200);
        assertTrue(result.getAsJsonArray("errors").toString().contains("budget"));
    }
}
