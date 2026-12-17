package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConditionTest {
    private final UUID caster = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test void signedFormulasRemainDistinctFromDamage() {
        var formula = Formula.compile("3 - 10");
        assertEquals(-7, formula.number(null, caster, target));
        assertEquals(0, formula.evaluateWith(null, caster, target));
        assertTrue(test("-3 < -2 && -1 > -2 && 0 <= -0 && -0 >= 0 && -3 == 1 - 4 && -1 != -2"));
        for (String expression : new String[]{"2 < 2", "2 > 2", "2 >= 3", "2 <= 1", "1 == 2", "2 != 2"})
            assertFalse(test(expression), expression);
    }

    @Test void distinguishesBooleanGroupsFromParenthesizedArithmetic() {
        assertTrue(test(" ( ((1 + 2) * -2) / 3 < -(4 - 3) ) && (2 + 2) == (8/2) "));
        assertTrue(test("!((3-1) > 2 || !(4 >= (1 + 3)))"));
        assertTrue(test("!false && !!true || false"));
        assertTrue(test("true || false && false"));
        assertFalse(test("(true || false) && false"));
        assertFalse(test("!true && false"));
        assertFalse(test("! ( 1 != 2 )"));
    }

    @Test void bindsBothActorsAndReadsLiveValuesOnEachEvaluation() {
        var condition = Condition.compile("(caster.attack + 1) * 2 >= target.health - target.armor / 2");
        assertEquals(Set.of("attack", "health", "armor"), condition.attributes());
        assertThrows(UnsupportedOperationException.class, () -> condition.attributes().clear());
        var attack = new AtomicInteger(3);
        Attributes.Base base = (actor, key) -> {
            assertEquals(key.equals("attack") ? caster : target, actor);
            return switch (key) {
                case "attack" -> attack.get();
                case "health" -> 12;
                case "armor" -> 4;
                default -> fail(key);
            };
        };
        assertFalse(condition.test(base, caster, target));
        attack.incrementAndGet();
        assertTrue(condition.test(base, caster, target));
    }

    @Test void skippedBranchesCompileAndReportKeysWithoutReadingThem() {
        var condition = Condition.compile("false && target.health < 1 || true || caster.attack > 1/0");
        assertEquals(Set.of("health", "attack"), condition.attributes());
        assertTrue(condition.test((actor, key) -> fail("unexpected read"), caster, target));
        assertFalse(test("false && 1/0 > 1"));
        assertThrows(ArithmeticException.class, () -> test("false || 1/0 > 1"));
        assertThrows(ArithmeticException.class, () ->
                Condition.compile("caster.attack != 0").test((id, key) -> Double.NaN, caster, target));
        assertThrows(IllegalArgumentException.class, () -> Condition.compile("true || missing() > 0"));
    }

    @Test void rejectsBareArithmeticChainedComparisonsScriptsAndMalformedTokens() {
        for (String source : new String[]{"", " ", "1", "(2 + 3)", "true1", "true == false", "TRUE",
                "true ||", "&& true", "true & false", "false | true", "true false", "false)",
                "()", "((true)", "(1 < 2", "1 < (2", "1 < 2)", "(1 < 2) == 3", "1 < 2 < 3",
                "1 = 1", "1 !== 2", "1 ! 2", "1 < = 2", "1 > ", "< 3", "!", "1 <> 3", "1 >= 2;",
                "random() > 0", "target.hp() == 3", "new Object()", "caster.hp > 0; true"})
            assertThrows(IllegalArgumentException.class, () -> Condition.compile(source), source);
    }

    @Test void enforcesSourceAndNestingLimits() {
        assertTrue(test("(".repeat(24) + "true" + ")".repeat(24)));
        assertTrue(test("!".repeat(24) + "true"));
        assertTrue(test("true" + " ".repeat(508)));
        for (String source : new String[]{"(".repeat(25) + "true" + ")".repeat(25),
                "!".repeat(25) + "true", "!".repeat(20) + "(((((true)))))",
                "true" + " ".repeat(509), "9".repeat(257) + " > 1"})
            assertThrows(IllegalArgumentException.class, () -> Condition.compile(source));
    }

    @Test void skillLevelFlowsThroughBothOperandsAndShortCircuitGroups() {
        var condition = Condition.compile("skill.level == 1 || (!(skill.level - 4 < 0) && target.health <= 3 * skill.level)");
        assertEquals(Set.of("health"), condition.attributes());
        Attributes.Base unread = (id, key) -> fail("Unexpected read " + key);
        assertTrue(condition.test(unread, caster, target));
        assertFalse(condition.test(unread, caster, target, 3));
        assertTrue(condition.test((id, key) -> 12, caster, target, 4));
        assertFalse(condition.test((id, key) -> 13, caster, target, 4));
        assertTrue(condition.test((id, key) -> 3000, caster, target, 1000));
    }

    @Test void constantConditionsStillCheckLevelBoundsAndSkippedBranchesStillCompile() {
        var always = Condition.compile("true");
        assertThrows(IllegalArgumentException.class, () -> always.test(null, caster, target, 0));
        assertThrows(IllegalArgumentException.class, () -> always.test(null, caster, target, 1001));
        assertThrows(IllegalArgumentException.class, () -> Condition.compile("true || skill.power > 1"));
        assertThrows(IllegalArgumentException.class, () -> Condition.compile("skill.level"));
    }

    private boolean test(String source) {
        return Condition.compile(source).test(null, caster, target);
    }
}
