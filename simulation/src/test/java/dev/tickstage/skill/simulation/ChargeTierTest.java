package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChargeTierTest {
    private static final String SOURCE = """
            id: split
            target: aim
            cooldown: 10t
            charge:
              min: 2t
              max: 10t
              maxScale: 3
              tiers: [{at: 2t, scale: 1, radius: 0.5}, {at: 5t, scale: 2}, {at: 9t, scale: 3}]
            release:
              - area: {at: caster, shape: sector, radius: 8, angle: 90, height: 4, effects: [{damage: 10}]}
            """;

    @Test void lostResourcesAndRevokedAuthorizationNeverCommit() {
        var pool = new dev.tickstage.skill.core.resource.ResourcePool(java.util.Map.of("mana",
                new dev.tickstage.skill.core.resource.ResourceDefinition(10,10,0)));
        var skill = new SkillCompiler().compile("split",SOURCE+"cost: {mana: 8}\n");
        try (var sim=new SkillSimulation()) {
            var player=sim.spawn("a",100,0,0,0);
            sim.spawn("b",100,2,0,0);
            var engine = new SkillEngine(sim,pool);
            var permitted = new java.util.concurrent.atomic.AtomicBoolean(true);
            assertEquals(CastResult.ACCEPTED,engine.castChecked(player,null,skill,1,permitted::get));
            engine.tick();
            engine.tick();
            permitted.set(false);
            assertEquals(CastResult.NOT_AUTHORIZED,engine.release(player));
            assertEquals(10,engine.balance(player,"mana"));
            assertEquals(0,engine.cooldownRemaining(player,"split"));
            assertEquals(CastResult.ACCEPTED,engine.cast(player,null,skill));
            pool.add(player,"mana",-5,engine.currentTick());
            engine.tick();
            engine.tick();
            assertEquals(CastResult.INSUFFICIENT_RESOURCE,engine.release(player));
            assertEquals(5,engine.balance(player,"mana"));
            assertEquals(0,engine.cooldownRemaining(player,"split"));
            assertTrue(sim.hits().isEmpty());
            engine.close();
        }
    }

    @Test void tiersRollbackAndAutomaticRelease() {
        var skill = new SkillCompiler().compile("split",SOURCE);
        for (int held:new int[]{2,5,9,10}) try (var sim=new SkillSimulation()) {
            var player=sim.spawn("a",100,0,0,0);
            var ally=sim.spawn("a",100,2,0,0);
            var near=sim.spawn("b",100,3,0,0);
            var far=sim.spawn("b",100,6,0,0);
            var engine=sim.engine();
            assertEquals(CastResult.ACCEPTED,engine.cast(player,null,skill));
            sim.advance(5);
            assertTrue(engine.interrupt(player));
            assertEquals(0,engine.cooldownRemaining(player,"split"));
            assertTrue(sim.hits().isEmpty());
            assertEquals(CastResult.ACCEPTED,engine.cast(player,null,skill));
            sim.advance(held);
            if (held<10) assertEquals(CastResult.ACCEPTED,engine.release(player));
            assertEquals(held<5?90:held<9?80:70,sim.health(near));
            assertEquals(held<5?100:sim.health(near),sim.health(far));
            assertEquals(100,sim.health(ally));
            assertEquals(10,engine.cooldownRemaining(player,"split"));
        }
        assertThrows(IllegalArgumentException.class,()->new SkillCompiler().compile("bad",SOURCE.replace("5t","1t")));
    }
}
