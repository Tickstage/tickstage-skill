package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import org.junit.jupiter.api.Test;

import static dev.tickstage.skill.core.CastResult.ACCEPTED;
import static org.junit.jupiter.api.Assertions.*;

class ObjectPathTest {
    private static final String SCRIPT = """
            id: arc
            target: self
            release:
              - spawn:
                  group: blades
                  initial: orbit
                  lifetime: 100t
                  count: 1
                  verbs: {line: formation, recall: return}
                  motion:
                    radius: 1
                    height: 0
                    spin: 6
                    speed: 2
                    range: 12
                    collision: 0.1
                    damage: 3
                    stagger: 0
                    path:
                      - {tick: 0, local: [0, 0, 1]}
                      - {tick: 4, local: [0, 0, 5], easing: easeInOut, c1: [0, 2, 1], c2: [0, 2, 5]}
            """;

    private Skill compile(String yaml) {
        return new SkillCompiler().compile("path.yml", yaml);
    }

    @Test void curveUsesSpawnHeadingAndReturnsToTheRotatedTranslatedSlot() {
        try (var world = new SkillSimulation()) {
            var owner = world.spawn("a", 100, 0, 0, 0);
            var engine = world.engine();
            world.face(owner, 0, 0, 1);
            assertEquals(ACCEPTED, engine.cast(owner, null, compile(SCRIPT)));
            assertEquals(new Vec3(0, 0, 1), engine.objects(owner, "blades").getFirst().position());
            world.advance(2);
            assertEquals(new Vec3(0, 1.5, 3), engine.objects(owner, "blades").getFirst().position());
            var line = "id: line\ntarget: self\nrelease: [{command: {group: blades, verb: line}}]";
            assertEquals(ACCEPTED, engine.cast(owner, null, compile(line)));
            world.face(owner, 1, .5, 0);
            world.move(owner, 2, 1, 0);
            world.advance(4);
            assertEquals(ACCEPTED, engine.cast(owner, null, compile(line.replace("line", "recall"))));
            world.advance(8);
            var object = engine.objects(owner, "blades").getFirst();
            assertEquals("orbit", object.state());
            assertEquals(new Vec3(7, 1, 0), object.position());
            assertEquals(1, world.objectEvents().stream().filter(e -> e.kind() == ObjectEvent.Kind.ARRIVED).count());
            assertTrue(world.errors().isEmpty());
        }
    }

    @Test void terrainClipsThePathFromBirthAndGuardDoesNotJumpThroughTheWall() {
        try (var world = new SkillSimulation()) {
            var owner = world.spawn("a", 100, 0, 0, 0);
            world.projectileWorld().addObstacle(new Aabb(new Vec3(.8,-4,-4), new Vec3(1.2,4,4)));
            assertEquals(ACCEPTED, world.engine().cast(owner, null, compile(SCRIPT.replace("initial: orbit", "initial: guard"))));
            for (int i = 0; i <= 8; i++) {
                var object = world.engine().objects(owner, "blades").getFirst();
                assertEquals("guard", object.state());
                assertTrue(object.position().x() < .7);
                world.advance(1);
            }
            world.projectileWorld().clearObstacles();
            world.advance(4);
            assertEquals(new Vec3(5, 0, 0), world.engine().objects(owner, "blades").getFirst().position());
            assertTrue(world.errors().isEmpty());
        }
    }

    @Test void compilerRejectsMalformedSegments() {
        for (String invalid : new String[]{
                SCRIPT.replace("tick: 0", "tick: 4"),
                SCRIPT.replace("tick: 4", "tick: 0"),
                SCRIPT.replace(", c1: [0, 2, 1]", ""),
                SCRIPT.replace("c2: [0, 2, 5]", "c2: [1, 2]"),
                SCRIPT.replace("[0, 0, 1]", "[0, 0, 13]"),
                SCRIPT.replace("easeInOut", "easeInOtu")})
            assertThrows(IllegalArgumentException.class, () -> compile(invalid));
    }
}
