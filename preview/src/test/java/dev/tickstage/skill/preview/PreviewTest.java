package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.offline.OfflinePack;
import org.junit.jupiter.api.Test;
import dev.tickstage.skill.embedded.fx.format.PlaybackParser;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PreviewTest {
    private static final String PACK = "../paper/src/main/resources";

    private static String run(int expected, String... args) {
        var options = new ArrayList<>(List.of("--pack", PACK));
        options.addAll(List.of(args));
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        assertEquals(expected, Preview.run(options.toArray(String[]::new), new PrintStream(out), new PrintStream(err)),
                () -> err.toString(StandardCharsets.UTF_8));
        assertEquals(0, (expected == 0 ? err : out).size());
        return (expected == 0 ? out : err).toString(StandardCharsets.UTF_8);
    }

    private static JsonObject trace(String... args) {
        return JsonParser.parseString(run(0, args)).getAsJsonObject();
    }

    private static List<JsonObject> events(JsonObject trace, String type) {
        return trace.getAsJsonArray("events").asList().stream().map(e -> e.getAsJsonObject())
                .filter(e -> e.get("type").getAsString().equals(type)).toList();
    }

    @Test void actualMotionChargeConsumptionAndImpactUseTheEngineClock() {
        var t = trace("--skill", "charged_lance", "--ticks", "60", "--distance", "14");
        var frames = t.getAsJsonArray("frames");
        assertEquals(61, frames.size());
        assertEquals("charge", frames.get(4).getAsJsonObject().get("phase").getAsString());
        assertEquals(100, frames.get(43).getAsJsonObject().getAsJsonObject("resources").get("mana").getAsDouble());
        assertEquals(75, frames.get(44).getAsJsonObject().getAsJsonObject("resources").get("mana").getAsDouble());
        assertEquals(44, events(t, "release").getFirst().get("tick").getAsInt());
        assertEquals(52, events(t, "hit").getFirst().get("tick").getAsInt());
        assertEquals(35, events(t, "hit").getFirst().get("actual").getAsDouble());
        assertEquals(8, events(t, "trail").size());
        var cancelled = trace("--skill", "charged_lance", "--interrupt", "10");
        assertEquals(1, events(cancelled, "interrupt").size());
        assertTrue(events(cancelled, "release").isEmpty());
        assertTrue(events(cancelled, "hit").isEmpty());
    }

    @Test void verifiesAreaGeometryHealingAndSeededDamage() {
        var ground = trace("--skill", "frost_circle", "--distance", "7", "--ticks", "70");
        var ring = events(ground, "boundary").getFirst();
        assertEquals(7, ring.get("x").getAsDouble(), 1e-6);
        assertEquals(3, ring.get("radius").getAsDouble());
        assertEquals("ally1", events(trace("--skill", "healing_touch"), "heal").getFirst().get("to").getAsString());
        String[] args = {"--skill", "chain_lightning", "--mode", "internal", "--seed", "3",
                "--target", "magic_defense=100", "--caster", "crit_chance=0.5"};
        assertEquals(run(0, args), run(0, args));
        var damage = events(trace(args), "hit");
        assertEquals(3, damage.size());
        assertEquals(5, damage.getFirst().get("actual").getAsDouble());
    }

    @Test void realPlaybackStartsInTheSameTickAndStopsBeforeTheReleaseTick() throws Exception {
        var fx = PlaybackParser.parse(Files.readString(Path.of(
                "../fx-runtime/src/test/resources/playback/valid/minimal.fxp.json"))).playback();
        var skill = new Skill("guard", "Guard", 10,
                new Skill.Preparation(10, true, null, new Action.Fx("fixture", Action.Fx.Anchor.CASTER)),
                1, List.of(new Action.Fx("flash")), Map.of(), Skill.Target.SELF, 0, 1);
        var opts = new Preview.Options();
        opts.id = skill.id();
        var pack = new OfflinePack(Map.of(skill.id(), skill), Map.of(), Map.of(fx.id(), fx));
        var t = Replay.run(pack, opts);
        var ops = t.events().stream().filter(e -> e.get("type").getAsString().equals("studio")).toList();
        assertEquals(List.of("spawn", "sound", "transform"), ops.stream().map(e -> e.get("phase").getAsString()).toList());
        assertEquals(1, ops.getLast().get("tick").getAsInt());
        opts.interrupt = 1;
        var stopped = Replay.run(pack, opts);
        assertEquals(2, stopped.events().stream().filter(e -> e.get("type").getAsString().equals("studio")).count());
    }

    @Test void followUpDetonatesTheExistingZoneAndPreservesItsDamageSource() {
        var combo = trace("--combo", "frost_style", "--press", "20");
        var frames = combo.getAsJsonArray("frames");
        assertEquals("frost_style", combo.getAsJsonObject("combo").get("id").getAsString());
        assertEquals(80, frames.get(0).getAsJsonObject().getAsJsonObject("resources").get("mana").getAsDouble());
        assertEquals(0, frames.get(19).getAsJsonObject().get("step").getAsInt());
        assertEquals(1, frames.get(20).getAsJsonObject().get("step").getAsInt());
        assertEquals("windup", frames.get(20).getAsJsonObject().get("phase").getAsString());
        assertEquals(1, frames.get(22).getAsJsonObject().get("zones").getAsInt());
        assertEquals(0, frames.get(23).getAsJsonObject().get("zones").getAsInt());
        assertEquals(3, events(combo, "hit").size());
        assertTrue(events(combo, "hit").stream().allMatch(e -> e.get("tick").getAsInt() == 23
                && e.get("id").getAsString().equals("frost_seal")));
        assertEquals(2, events(combo, "release").size());
        assertEquals("frost_break", events(combo, "release").getLast().get("id").getAsString());
        var cancelled = trace("--combo", "frost_style", "--press", "20", "--interrupt", "21");
        assertEquals(1, events(cancelled, "release").size());
        assertEquals(80, events(cancelled, "hit").getFirst().get("tick").getAsInt());
    }

    @Test void comboRequiresLegalPressesAndDoesNotSkipRecovery() {
        assertEquals(73, events(trace("--combo", "frost_style", "--press", "70"), "hit").getFirst().get("tick").getAsInt());
        assertTrue(run(1, "--combo", "frost_style", "--press", "71").contains("连招窗口"));
        assertTrue(run(1, "--combo", "gale_style", "--press", "5").contains("RECOVERING"));
        assertEquals(2, events(trace("--combo", "gale_style", "--press", "6", "--distance", "8"), "release").size());
        assertEquals(3, events(trace("--combo", "thunder_style", "--press", "13,31"), "release").size());
        assertTrue(run(1, "--combo", "thunder_style", "--press", "13").contains("需要 2 个后续输入"));
        assertTrue(run(2, "--combo", "thunder_style", "--press", "13,13").contains("严格递增"));
        assertTrue(run(2, "--skill", "frost_seal", "--press", "5").contains("配合使用"));
    }

    @Test void flagsRepeatedHitsOnOneTargetWithoutConflatingSimultaneousAreaTargets() {
        var damage = new Action.Damage(dev.tickstage.skill.core.Formula.compile("2"), "magic");
        var skill = new Skill("burst", "Burst", 10, new Skill.Preparation(0, true, null, null), 0,
                List.of(damage, damage, damage), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        var opts = new Preview.Options();
        opts.id = skill.id();
        var t = Replay.run(new OfflinePack(Map.of(skill.id(), skill), Map.of(), Map.of()), opts);
        assertEquals(1, t.warnings().size());
        assertTrue(t.warnings().getFirst().contains("无敌帧"));
        assertEquals(3, t.events().stream().filter(e -> e.get("type").getAsString().equals("hit")).count());
        var area = trace("--skill", "sweeping_arc");
        assertEquals(3, events(area, "hit").size());
        assertTrue(area.getAsJsonArray("warnings").isEmpty());
    }

    @Test void rejectsFailuresInsteadOfProducingEmptyOrFabricatedFrames() {
        assertTrue(run(1, "--skill", "frost_break").contains("NO_ZONE"));
        assertTrue(run(1, "--skill", "charged_lance", "--release", "5").contains("TOO_EARLY"));
        assertTrue(run(1, "--skill", "ember_bolt", "--resource", "mana=1").contains("INSUFFICIENT_RESOURCE"));
        assertTrue(run(2, "--skill", "x", "--ticks", "1201").contains("--ticks"));
        assertTrue(run(2, "--skill", "x", "--distance", "NaN").contains("有限"));
        assertTrue(run(2, "--skill", "x", "--caster", "attack=4", "--caster", "attack=1").contains("重复"));
    }
}
