package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FormulaTest {
    @Test void precedenceAssociativityAndDamageFloor() {
        assertEquals(7.5, evaluate(" 10 - 1 - 2 * 3 / 4 "));
        assertEquals(4.0, evaluate("-(2 - 6) * (3 + 5) / 8"));
        assertEquals(0, evaluate("3 - 10"));
    }

    @Test void invalidArithmeticCannotBecomeGameDamage() {
        assertThrows(ArithmeticException.class, () -> evaluate("10 / 0"));
        assertThrows(ArithmeticException.class, () -> evaluate("0 / 0"));
    }

    @Test void rejectsUnexpectedNamesTrailingSyntaxAndUnboundedNesting() {
        for (String input : new String[]{"attack", "caster.", "1 *", "1 2", "1 + target.hp()", "1)",
                "(".repeat(25) + "1" + ")".repeat(25), "9".repeat(257)}) {
            assertThrows(IllegalArgumentException.class, () -> Formula.compile(input), input);
        }
    }

    @Test void skillLevelIsAnIndependentInputAndNeverAnAttribute() {
        UUID caster = UUID.randomUUID(), target = UUID.randomUUID();
        var value = Formula.compileSkill("-(skill.level - 2) + caster.attack * skill.level / target.armor");
        assertEquals(Set.of("attack", "armor"), value.attributes());
        Attributes.Base base = (actor, key) -> {
            if (actor.equals(caster) && key.equals("attack")) return 8;
            if (actor.equals(target) && key.equals("armor")) return 2;
            return fail("Unexpected attribute " + key);
        };
        assertEquals(5, value.evaluateWith(base, caster, target));
        assertEquals(32, value.number(base, caster, target, 10));
        assertEquals(3002, value.evaluateWith(base, caster, target, 1000));
        assertEquals(5, value.number(base, caster, target));
        var level = Formula.compileSkill("skill.level");
        assertTrue(level.attributes().isEmpty());
        assertEquals(1, level.evaluate(null, caster, target));
        assertEquals(7, level.number(null, caster, target, 7));
        assertEquals(Set.of("level"), Formula.compileSkill("caster.level + skill.level").attributes());
    }

    @Test void levelBoundsSignedResultsAndDivisionAreCheckedAtEvaluation() {
        var value = Formula.compileSkill("skill.level - 5");
        assertEquals(-3, value.number(null, null, null, 2));
        assertEquals(0, value.evaluateWith(null, null, null, 2));
        for (int invalid : new int[]{-1, 0, 1001, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> value.number(null, null, null, invalid));
            assertThrows(IllegalArgumentException.class, () -> value.evaluateWith(null, null, null, invalid));
        }
        var reciprocal = Formula.compileSkill("1 / (skill.level - 2)");
        assertThrows(ArithmeticException.class, () -> reciprocal.number(null, null, null, 2));
    }

    @Test void levelTokenIsRestrictedToSkillFormulasAndUsesExistingLimits() {
        assertThrows(IllegalArgumentException.class, () -> Formula.compile("caster.attack + skill.level"));
        for (String invalid : new String[]{"skill", "skill.level2", "skill.Level", "skill.level()",
                "skill.level.attack", "skill .level", "skill.level" + " ".repeat(246),
                "(".repeat(25) + "skill.level" + ")".repeat(25)}) {
            assertThrows(IllegalArgumentException.class, () -> Formula.compileSkill(invalid), invalid);
        }
    }

    private double evaluate(String expression) {
        return Formula.compile(expression).evaluate(null, null, null);
    }
}
