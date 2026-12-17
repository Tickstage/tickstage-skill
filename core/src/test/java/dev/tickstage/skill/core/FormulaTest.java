package dev.tickstage.skill.core;

import org.junit.jupiter.api.Test;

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

    private double evaluate(String expression) {
        return Formula.compile(expression).evaluate(null, null, null);
    }
}
