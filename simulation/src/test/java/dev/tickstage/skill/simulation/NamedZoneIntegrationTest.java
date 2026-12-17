package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class NamedZoneIntegrationTest {
    private final SkillSimulation sim = new SkillSimulation(Map.of("mana", new ResourceDefinition(50, 50, 0)));
    private final UUID caster = sim.spawn("blue", 50, 0, 0, 0);
    private final UUID ally = sim.spawn("blue", 50, 0, 0, 0);
    private final UUID earlier = sim.spawn("red", 50, 2, 0, 0);
    private final UUID later = sim.spawn("red", 50, 8, 0, 0);
    private final SkillCompiler compiler = new SkillCompiler();
    private final Skill place = compiler.compile("place", """
            id: place
            maxLevel: 6
            target: self
            release:
              - zone:
                  key: rune:ice
                  radius: 4
                  interval: 5t
                  duration: 10t
                  onEnter: [{fx: first}]
                  onPulse: [{damage: 1}]
                  onExit: [{damage: 2}]
                  onExpire: [{damage: "skill.level + 1"}]
            """);
    private final Skill end = compiler.compile("end", """
            id: end
            target: self
            cooldown: 1s
            cost: {mana: 8}
            cast: {duration: 2t}
            release: [{endZone: {key: rune:ice, expire: true}}]
            """);

    @Test void detonationResamplesOnlyTheOwnersZoneAndRetainsItsOriginalLevel() {
        var engine = sim.engine();
        assertEquals(ACCEPTED, engine.cast(caster, null, place, 5));
        assertEquals(ACCEPTED, engine.cast(ally, null, place, 2));
        assertEquals(ACCEPTED, engine.cast(caster, null, end));
        sim.move(earlier, 8, 0, 0);
        sim.move(later, 2, 0, 0);
        sim.advance(2);
        assertEquals(44, sim.health(later));
        assertEquals(50, sim.health(earlier));
        assertEquals(2, sim.effects().size());
        assertEquals(1, sim.hits().size());
        assertEquals("place", sim.hits().getFirst().request().skillId());
        assertFalse(engine.hasZone(caster, "rune:ice"));
        assertTrue(engine.hasZone(ally, "rune:ice"));
        assertEquals(42, engine.balance(caster, "mana"));
        assertEquals(20, engine.cooldownRemaining(caster, "end"));
        assertTrue(engine.endZone(ally, "rune:ice", false));
        sim.advance(12);
        assertEquals(1, sim.hits().size());
        assertEquals(0, engine.activeZones());
    }

    @Test void noZoneAtAdmissionOrAfterWindupDoesNotConsumeResourcesOrStartCooldown() {
        var engine = sim.engine();
        assertEquals(NO_ZONE, engine.cast(caster, null, end));
        assertEquals(ACCEPTED, engine.cast(caster, null, place));
        sim.advance(9);
        assertEquals(ACCEPTED, engine.cast(caster, null, end));
        sim.advance(2);
        assertEquals(50, engine.balance(caster, "mana"));
        assertEquals(0, engine.cooldownRemaining(caster, "end"));
        assertFalse(engine.hasZone(caster, "rune:ice"));
        assertEquals(46, sim.health(earlier));
        assertTrue(sim.errors().isEmpty());
    }
}
