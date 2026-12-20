package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.zone.ZoneSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AttributeRequirementsTest {
    @Test void nestedInputsAreCollectedOnceAcrossAllControlPaths() {
        var pulse = new Action.Damage(Formula.compile("caster.dot"), "magic");
        var burst = new Action.Damage(Formula.compile("target.resistance"), "physical");
        var status = new StatusDefinition("mark", 8, 2, StatusDefinition.Refresh.RESET, List.of(), 2, pulse, burst);
        var branch = new Action.Branch(Condition.compile("target.armor > 2"),
                List.of(new Action.Status(status, 1, false)),
                List.of(new Action.Heal(Formula.compile("caster.wisdom"), true)));
        var extension = new Action.Extension("demo:hit", Map.of("amount", Formula.compile("target.weight")), Map.of());
        var damage = new Action.Damage(Formula.compile("caster.power"), "physical", 0, List.of(extension));
        var area = new Action.Zone(new ZoneSpec(new AreaShape.Sphere(4), AreaAnchor.TARGET, 2, true, 10, 2,
                List.of(), List.of(), List.of(), List.of(branch),
                null, AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT));
        var launch = new Action.Projectile(new ProjectileSpec(10, 16, 40, 0, 0, 0), List.of(damage));
        var spell = new Skill("spell", "Spell", 16, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Repeat(2, 1, List.of(launch)), area), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        var reads = spell.requiredAttributes(false);
        assertEquals(Set.of("dot", "resistance", "armor", "wisdom", "weight", "power"), reads);
        assertSame(reads, spell.requiredAttributes(false));
        assertThrows(UnsupportedOperationException.class, reads::clear);
        var internal = spell.requiredAttributes(true);
        assertTrue(internal.containsAll(reads));
        assertTrue(internal.containsAll(DamagePipeline.DEFAULTS.keySet()));
        assertEquals(reads.size() + 8, internal.size());
    }

    @Test void referencedResourcesIncludeCostsConditionsAndNestedReadsWithoutChangingHudRewards() {
        var condition = Condition.compile("caster.resource(fury) > 0");
        var strike = new Action.Damage(Formula.compileSkill("target.resource(guard)"), "magic", 0,
                List.of(new Action.Resource("ember:heat", 2, true)));
        var extension = new Action.Extension("demo:hit", Map.of("n", Formula.compileSkill("caster.resource(focus)")), Map.of());
        var branch = new Action.Branch(condition, List.of(strike, extension),
                List.of(new Action.Heal(Formula.compileSkill("caster.resource(life)"), true)));
        var skill = new Skill("spark", "Spark", 6, new Skill.Preparation(0, true, null, null), 0,
                List.of(branch), Map.of("mana", 2d), Skill.Target.ENEMY, 0, 1);
        assertEquals(Set.of("ember:heat"), skill.casterResources());
        assertEquals(Set.of("fury", "guard", "ember:heat", "focus", "life", "mana"), skill.referencedResources());
        assertThrows(UnsupportedOperationException.class, skill.referencedResources()::clear);
    }

    @Test void mitigationKeysAreTypeSpecificAndNeverRequiredForHealing() {
        var spell = new Skill("fire", "Fire", 16, new Skill.Preparation(0, true, null, null), 0,
                List.of(
                new Action.Damage(Formula.compile("2"), "magic")), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        assertTrue(spell.requiredAttributes(false).isEmpty());
        assertTrue(spell.requiredAttributes(true).contains("magic_defense"));
        assertFalse(spell.requiredAttributes(true).contains("physical_defense"));
        var heal = new Skill("help", "Help", 16, new Skill.Preparation(0, true, null, null), 0,
                List.of(
                new Action.Heal(Formula.compile("caster.wisdom"), true)), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(Set.of("wisdom"), heal.requiredAttributes(true));
        assertEquals(heal.requiredAttributes(true), heal.requiredAttributes(false));
    }
}
