package dev.tickstage.skill.simulation;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combat.Modifier;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CombatTest {
    private final Skill skill = new Skill("bolt", "雷击", 20, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Damage(Formula.compile("caster.attack * 2"), "magic")), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);

    @Test void builtinUsesLiveAttributesAndOnlyOneCommit() {
        try (var sim = SkillSimulation.builtin(17)) {
            var actor = sim.spawn("a", 100, 0, 0, 0);
            var target = sim.spawn("b", 100, 1, 0, 0);
            sim.setAttribute(actor, "attack", 10);
            sim.setAttribute(target, "magic_defense", 120);
            sim.setAttribute(actor, "magic_penetration", 20);
            sim.setAttribute(actor, "crit_chance", 1);
            sim.engine().attributes().replace(actor, "buff", List.of(new Modifier("attack", 5, 2)));
            sim.engine().cast(actor, target, skill);
            assertEquals(55, sim.health(target));
            assertEquals(1, sim.hits().size());
            sim.engine().attributes().remove(actor, "buff");
            sim.engine().cast(actor, target, skill);
            assertEquals(40, sim.health(target));
            assertTrue(sim.errors().isEmpty());
        }
    }

    @Test void defaultModeLeavesMitigationToHost() {
        try (var sim = new SkillSimulation()) {
            var actor = sim.spawn("a", 100, 0, 0, 0);
            var target = sim.spawn("b", 100, 1, 0, 0);
            sim.setAttribute(actor, "attack", 10);
            sim.setAttribute(target, "magic_defense", 100);
            sim.engine().cast(actor, target, skill);
            assertEquals(80, sim.health(target));
        }
    }
}
