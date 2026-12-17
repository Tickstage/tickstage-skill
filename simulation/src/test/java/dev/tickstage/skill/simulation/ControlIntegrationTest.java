package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.control.Control;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class ControlIntegrationTest {
    @Test void silenceInterruptsWindupButAllowsExistingFlightsToFinish() {
        try (var sim = new SkillSimulation()) {
            var mute = new StatusCompiler().compile("mute", "id: mute\nduration: 6t\ncontrols: [silence]");
            var compiler = new SkillCompiler(Map.of("mute", mute));
            var silence = compiler.compile("stop", "id: stop\nrelease: [{status: mute}]");
            var bolt = compiler.compile("bolt", """
                    id: bolt
                    release:
                      - projectile: {range: 10, speed: 20, onHit: [{damage: 2}]}
                    """);
            var channel = compiler.compile("heal", """
                    id: heal
                    target: self
                    cast: {duration: 4t}
                    cooldown: 20t
                    release: [{heal: 5}]
                    """);
            var a = sim.spawn("a", 20, 0,0,0);
            var b = sim.spawn("b", 20, 3,0,0);
            var engine = sim.engine();
            assertEquals(ACCEPTED, engine.cast(a, b, bolt));
            assertEquals(ACCEPTED, engine.cast(a, null, channel));
            engine.cast(b, a, silence);
            assertTrue(engine.controlled(a, Control.SILENCE));
            assertEquals(0, engine.movementControls());
            assertEquals(0, engine.activeCasts());
            assertEquals(CONTROLLED, engine.cast(a, null, channel));
            sim.advance(6);
            assertEquals(0, engine.activeControls());
            assertEquals(0, engine.cooldownRemaining(a, "heal"));
            assertEquals(18, sim.health(b));
            assertEquals(ACCEPTED, engine.cast(a, null, channel));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void rootStopsDashButAllowsNormalSkills() {
        try (var sim = new SkillSimulation()) {
            var root = new StatusCompiler().compile("bind", "id: bind\nduration: 5t\ncontrols: [root]");
            var compiler = new SkillCompiler(Map.of("bind", root));
            var bind = compiler.compile("bind", "id: bind\nrelease: [{status: bind}]");
            var dash = compiler.compile("dash", "id: dash\nrelease: [{dash: 5}]");
            var attack = compiler.compile("bolt", "id: bolt\nrelease: [{damage: 2}]");
            var a = sim.spawn("a", 20, 0,0,0);
            var b = sim.spawn("b", 20, 7,0,0);
            var engine = sim.engine();
            engine.cast(a, b, dash);
            assertEquals(1, engine.activeMotions());
            engine.cast(b, a, bind);
            assertEquals(0, engine.activeMotions());
            assertEquals(ACCEPTED, engine.cast(a, b, attack));
            sim.advance(5);
            assertEquals(18, sim.health(b));
            assertEquals(0, engine.movementControls());
            assertEquals(0, sim.point(a).x());
        }
    }
}
