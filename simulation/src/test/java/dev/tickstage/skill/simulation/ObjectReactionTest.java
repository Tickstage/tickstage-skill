package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.object.ObjectEvent.Kind;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ObjectReactionTest {
    private static final String SOURCE = """
            id: test:origin
            target: self
            maxLevel: 3
            release:
              - set: {key: var.cast.rank, value: skill.level}
              - spawn:
                  group: test:orbs
                  count: 1
                  lifetime: 80t
                  initial: orbit
                  verbs: {strike: seek}
                  motion:
                    radius: 2
                    height: 0
                    spin: 3
                    speed: 1
                    range: 20
                    collision: 0.2
                    damage: 3
                    stagger: 0
                    path:
                      - {tick: 0, local: [0, 0, 1]}
                      - {tick: 10, local: [0, 0, 2], easing: easeInOut, c1: [1,1,1], c2: [1,1,2]}
                  onDamage: [{if: "var.cast.rank == 2", then: [{resource: {id: mana, add: 2}}]}]
            """;
    private static final String CMD = "id: strike\ntarget: {range: 20}\nrelease: [{command: {group: 'test:orbs', verb: strike}}]";

    @Test void pathsReactOnlyToConfirmedDamageAndOnlyOnce() {
        var parser = new SkillCompiler();
        for (int level : List.of(1, 2, 3)) try (var sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(20, 5, 0)))) {
            var source = sim.spawn("a",100,0,0,0);
            var enemy = sim.spawn("b",100,9,0,0);
            sim.face(source,1,0,0);
            var engine = sim.engine();
            assertEquals(CastResult.ACCEPTED, engine.cast(source,null,parser.compile("program", SOURCE),level));
            var handle = engine.lastCast(source);
            sim.advance(5);
            var position = engine.objects(source,"test:orbs").getFirst().position();
            assertEquals(.75, position.y(), 1e-7);
            assertEquals(1.5, position.x(), 1e-7);
            if (level == 3) sim.projectileWorld().addObstacle(new Aabb(new Vec3(4,.01,-5),new Vec3(5,5,5)));
            assertEquals(CastResult.ACCEPTED, engine.cast(source,enemy,parser.compile("command",CMD)));
            sim.advance(40);
            assertEquals(level == 2 ? 7 : 5, engine.balance(source,"mana"));
            assertEquals(level == 3 ? 100 : 97, sim.health(enemy));
            assertEquals(level == 3 ? 0 : 1, sim.objectEvents().stream().filter(e->e.kind()==Kind.DAMAGED).count());
            if (level != 3) {
                assertEquals(handle.id(),sim.hits().getFirst().request().castId());
                assertEquals(engine.objects(source,"test:orbs").getFirst().objectId(),sim.hits().getFirst().request().objectId());
            }
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void rejectsRecursiveDamageAndUnboundedPrograms() {
        var parser = new SkillCompiler();
        for (var denied : List.of("damage: 5", "knockback: 3", "use: another", "fx: {id: ring, at: point}"))
            assertThrows(IllegalArgumentException.class,()->parser.compile("bad",SOURCE.replace("resource: {id: mana, add: 2}",denied)));
        String prefix=SOURCE.substring(0,SOURCE.indexOf("onDamage:"));
        assertThrows(IllegalArgumentException.class,()->parser.compile("bad",prefix+"onDamage: ["+String.join(",",Collections.nCopies(9,"{heal: 1}"))+"]"));
        assertThrows(IllegalArgumentException.class,()->parser.compile("bad",SOURCE.replace("tick: 10","tick: 0")));
        assertThrows(IllegalArgumentException.class,()->parser.compile("bad",SOURCE.replace(", c2: [1,1,2]","")));
    }
}
