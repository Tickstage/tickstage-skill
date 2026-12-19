package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.simulation.SkillSimulation.Fx;
import dev.tickstage.skill.simulation.SkillSimulation.Hit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class SkillSimulationTest {
    private static Skill lightning;
    private final SkillSimulation sim = new SkillSimulation();
    private final SkillEngine engine = sim.engine();
    private final UUID caster = sim.spawn("blue", 100, 0, 0, 0);
    private final UUID first = sim.spawn("red", 30, 20, 0, 0);

    @BeforeAll static void compileBundledSkill() throws IOException {
        String path = "/skills/chain_lightning.yml";
        try (var stream = SkillSimulationTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            lightning = new SkillCompiler().compile(path, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @BeforeEach void configureCaster() {
        sim.setAttribute(caster, "attack", 8);
    }

    @Test void bundledLightningUsesFourDistinctTargetsAndReleaseBasedCooldown() {
        UUID second = sim.spawn("red", 30, 26, 0, 0);
        UUID third = sim.spawn("red", 30, 32, 0, 0);
        UUID fourth = sim.spawn("red", 30, 38, 0, 0);
        UUID fifth = sim.spawn("red", 30, 44, 0, 0);
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
        sim.advance(5);
        assertTrue(sim.hits().isEmpty());
        assertEquals(0, engine.cooldownRemaining(caster, lightning.id()));
        sim.advance(1);
        assertEquals(80, engine.cooldownRemaining(caster, lightning.id()));
        sim.advance(9);
        assertEquals(List.of(6L, 9L, 12L, 15L), sim.hits().stream().map(Hit::tick).toList());
        assertEquals(List.of(first, second, third, fourth),
                sim.hits().stream().map(hit -> hit.request().target()).toList());
        for (Hit hit : sim.hits()) {
            assertEquals(new DamageRequest(caster, hit.request().target(), "chain_lightning", 9, "magic", engine.lastCast(caster).id(), 0),
                    hit.request());
            assertEquals(9, hit.healthLost());
            assertEquals(21, sim.health(hit.request().target()));
        }
        assertEquals(30, sim.health(fifth));
        assertEquals(List.of(new Fx(6, "lightning_arc", caster, first),
                new Fx(9, "lightning_arc", first, second),
                new Fx(12, "lightning_arc", second, third),
                new Fx(15, "lightning_arc", third, fourth)), sim.effects());
        assertTrue(sim.errors().isEmpty());
        assertEquals(0, engine.pendingTasks());
        sim.advance(70);
        assertEquals(COOLDOWN, engine.cast(caster, first, lightning));
        sim.advance(1);
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
    }

    @Test void lostOrOutOfRangeTargetDuringWindupCostsNoCooldown() {
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
        sim.move(first, 20, 1, 0);
        sim.advance(6);
        assertEquals(0, engine.cooldownRemaining(caster, lightning.id()));
        sim.move(first, 20, 0, 0);
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
        sim.remove(first);
        sim.advance(6);
        assertEquals(0, engine.cooldownRemaining(caster, lightning.id()));
        assertEquals(INVALID_TARGET, engine.cast(caster, first, lightning));
        assertTrue(sim.hits().isEmpty());
        assertTrue(sim.effects().isEmpty());
        assertTrue(sim.errors().isEmpty());
    }

    @Test void jumpsUseLivePositionsAndAttributesAndBreakTiesByUuid() {
        UUID ally = sim.spawn("blue", 30, 19, 0, 0);
        UUID escaped = sim.spawn("red", 30, 20, 0, 1);
        UUID earlier = sim.spawn("red", 30, 20, 8, 0);
        UUID later = sim.spawn("red", 30, 20, 0, 6);
        assertEquals(INVALID_TARGET, engine.cast(caster, ally, lightning));
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
        sim.advance(8);
        sim.move(escaped, 20, 0, 7);
        sim.move(earlier, 20, 6, 0);
        sim.setAttribute(caster, "attack", 14);
        sim.advance(4);
        assertEquals(List.of(first, earlier), sim.hits().stream().map(hit -> hit.request().target()).toList());
        assertEquals(18, sim.health(earlier));
        assertEquals(30, sim.health(later));
        assertEquals(0, engine.activeCasts());
    }

    @Test void interruptBeforeOrAfterReleaseRemovesFutureWork() {
        sim.spawn("red", 30, 21, 0, 0);
        engine.cast(caster, first, lightning);
        sim.advance(5);
        assertTrue(engine.interrupt(caster));
        assertEquals(ACCEPTED, engine.cast(caster, first, lightning));
        sim.advance(6);
        assertTrue(engine.interrupt(caster));
        sim.advance(10);
        assertEquals(70, engine.cooldownRemaining(caster, lightning.id()));
        assertEquals(1, sim.hits().size());
        assertEquals(1, sim.effects().size());
        assertEquals(0, engine.pendingTasks());
    }

    @Test void lethalDamageCapsHealthLossAndCancelsVictimWindup() {
        UUID fragile = sim.spawn("red", 3, 10, 0, 0);
        sim.setAttribute(fragile, "attack", 10);
        engine.cast(caster, fragile, lightning);
        engine.cast(fragile, caster, lightning);
        sim.advance(6);
        assertEquals(1, sim.hits().size());
        assertEquals(3, sim.hits().getFirst().healthLost());
        assertEquals(0, sim.attribute(fragile, "health"));
        assertEquals(3, sim.attribute(fragile, "max_health"));
        assertFalse(sim.active(fragile));
        assertEquals(0, engine.activeCasts());
        assertEquals(0, engine.pendingTasks());
    }

    @Test void missingAttributeIsReportedWithTickAndSkill() {
        UUID other = sim.spawn("blue", 100, 1, 0, 0);
        engine.cast(other, first, lightning);
        sim.advance(6);
        assertTrue(sim.hits().isEmpty());
        assertEquals(1, sim.errors().size());
        var failure = sim.errors().getFirst();
        assertEquals(6, failure.tick());
        assertEquals(other, failure.caster());
        assertEquals(lightning.id(), failure.skillId());
        assertInstanceOf(IllegalArgumentException.class, failure.cause());
    }

    @Test void simultaneousCastsKeepSeparateTargetsAndCleanupWindows() {
        var crowd = new SkillSimulation();
        UUID[] casters = new UUID[100];
        UUID[] targets = new UUID[500];
        for (int i = 0; i < targets.length; i++)
            targets[i] = crowd.spawn("red", 2000, i % 25, 0, i / 25);
        for (int i = 0; i < casters.length; i++) {
            var actor = casters[i] = crowd.spawn("blue", 20, i % 25, 0, -1);
            crowd.setAttribute(actor, "attack", 1);
            assertEquals(ACCEPTED, crowd.engine().cast(actor, targets[i], lightning));
        }
        crowd.advance(6);
        assertEquals(100, crowd.hits().size());
        for (int i = 0; i < 20; i++) assertTrue(crowd.engine().interrupt(casters[i]));
        crowd.advance(9);
        assertTrue(crowd.errors().isEmpty());
        assertEquals(20 + 80 * 4, crowd.hits().size());
        assertEquals(crowd.hits().size(), crowd.effects().size());
        var hits = crowd.hits();
        for (int i = 0; i < casters.length; i++) {
            UUID actor = casters[i];
            assertEquals(i < 20 ? 1 : 4, hits.stream().map(Hit::request)
                    .filter(h -> actor.equals(h.caster())).map(DamageRequest::target).distinct().count());
        }
        assertEquals(0, crowd.engine().activeCasts());
        assertEquals(0, crowd.engine().pendingTasks());
        crowd.advance(71);
        for (UUID actor : casters) assertEquals(0, crowd.engine().cooldownRemaining(actor, lightning.id()));
        crowd.close();
    }
}
