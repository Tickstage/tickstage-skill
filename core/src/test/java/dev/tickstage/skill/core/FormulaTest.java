package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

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

    @Test void skillReadsBindSourceRecipientAndIdsAndUseLiveValues() {
        UUID caster = UUID.randomUUID(), target = UUID.randomUUID();
        var formula = Formula.compileSkill("caster.attack * target.stacks( ember ) + caster.stacks (fire:ember) "
                + "+ caster.resource(mana) - target.resource( core:rage ) / skill.level");
        assertEquals(Set.of("attack"), formula.attributes());
        assertEquals(Set.of("ember", "fire:ember"), formula.statuses());
        assertEquals(Set.of("mana", "core:rage"), formula.resources());
        assertThrows(UnsupportedOperationException.class, formula.statuses()::clear);
        assertThrows(UnsupportedOperationException.class, formula.resources()::clear);
        var context = new Formula.Context() {
            int stacks = 3;
            double mana = 2.5;
            @Override public double get(UUID actor, String key) {
                assertEquals(caster, actor);
                assertEquals("attack", key);
                return 4;
            }
            @Override public int stacks(UUID source, UUID recipient, String id) {
                assertEquals(caster, source);
                if (id.equals("ember")) {
                    assertEquals(target, recipient);
                    return stacks;
                }
                assertEquals("fire:ember", id);
                assertEquals(caster, recipient);
                return 1;
            }
            @Override public double resource(UUID actor, String id) {
                if (id.equals("mana")) {
                    assertEquals(caster, actor);
                    return mana;
                }
                assertEquals(target, actor);
                assertEquals("core:rage", id);
                return 8;
            }
        };
        assertEquals(11.5, formula.evaluateWith(context, caster, target, 2));
        context.stacks = 0;
        context.mana = 1.25;
        assertEquals(-1.75, formula.number(context, caster, target, 2));
        assertEquals(0, formula.evaluateWith(context, caster, target, 2));
    }

    @Test void contextualReadsRequireSkillCompilationAndAnActualContext() {
        for (String atom : new String[]{"target.stacks(ember)", "caster.resource(mana)"}) {
            assertThrows(IllegalArgumentException.class, () -> Formula.compile(atom));
            var skill = Formula.compileSkill(atom);
            var error = assertThrows(IllegalStateException.class,
                    () -> skill.number((actor, key) -> fail("unexpected attribute"), null, null));
            assertTrue(error.getMessage().contains("Formula.Context"));
            assertThrows(IllegalStateException.class, () -> skill.number(null, null, null));
        }
        for (var plain : new Formula[]{Formula.compile("target.stacks + caster.resource"),
                Formula.compileSkill("target.stacks + caster.resource")}) {
            assertEquals(Set.of("stacks", "resource"), plain.attributes());
            assertTrue(plain.statuses().isEmpty());
            assertTrue(plain.resources().isEmpty());
            assertEquals(2, plain.evaluateWith((actor, key) -> 1, null, null));
        }
    }

    @Test void contextualArgumentsAreSingleIdentifiersAndCountTowardsNesting() {
        String atom = "target.stacks(core:a.b-c_d)";
        assertEquals(Set.of("core:a.b-c_d"),
                Formula.compileSkill("(".repeat(23) + atom + ")".repeat(23)).statuses());
        assertThrows(IllegalArgumentException.class,
                () -> Formula.compileSkill("(".repeat(24) + atom + ")".repeat(24)));
        for (String input : new String[]{"", " ", "A", "0", "a:b:c", "a b", "'ember'", "\"ember\"",
                "a,b", "foo()", "a + b", "a / b", "a".repeat(97)}) {
            for (String key : new String[]{"target.stacks", "caster.resource"}) {
                assertThrows(IllegalArgumentException.class, () -> Formula.compileSkill(key + "(" + input + ")"), input);
            }
        }
        for (String input : new String[]{"target.stacks(ember", "target.stacks(ember))", "target.stacks(ember)(a)",
                "skill.stacks(a)", "resource(a)", "caster.resources(a)", "target.stack(a)", "caster .resource(a)"})
            assertThrows(IllegalArgumentException.class, () -> Formula.compileSkill(input), input);
    }

    @Test void nonFiniteResourceFailsBeforeDivisionCanMaskIt() {
        var formula = Formula.compileSkill("1 / caster.resource(mana)");
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            var context = new Formula.Context() {
                @Override public double get(UUID actor, String key) { return fail(key); }
                @Override public int stacks(UUID source, UUID recipient, String id) { return fail(id); }
                @Override public double resource(UUID actor, String id) { return value; }
            };
            assertThrows(ArithmeticException.class, () -> formula.number(context, null, null));
        }
    }

    @Test void repeatedAttributesAreReadOncePerSideInFirstUseOrderOnlyWithinOneEvaluation() {
        var formula = Formula.compileSkill("caster.power * (target.power + caster.power) + target.armor "
                + "- target.power / caster.power + target.armor");
        var reads = new ArrayList<String>();
        var actor = UUID.randomUUID();
        Attributes.Base attributes = (id, key) -> {
            assertEquals(actor, id);
            reads.add(key);
            return reads.size();
        };
        // Both sides intentionally identify the same actor; each token still gets its own first read.
        assertEquals(7, formula.number(attributes, actor, actor));
        assertEquals(List.of("power", "power", "armor"), reads);
        assertEquals(46.75, formula.evaluateWith(attributes, actor, actor));
        assertEquals(6, reads.size());
        assertEquals(14, Formula.compile("caster.power + caster.power").number(attributes, actor, actor));
        assertEquals(7, reads.size());
    }

    @Test void functionCallsStayLiveEvenWhenTheCorrespondingAttributeIsRepeated() {
        var formula = Formula.compileSkill("caster.resource + caster.resource(mana) + caster.resource(mana) "
                + "+ target.stacks(ember) + target.stacks(ember) + caster.resource");
        var reads = new ArrayList<String>();
        var context = new Formula.Context() {
            @Override public double get(UUID actor, String key) { reads.add(key); return 10; }
            @Override public int stacks(UUID source, UUID target, String id) { reads.add(id); return reads.size(); }
            @Override public double resource(UUID actor, String id) { reads.add(id); return reads.size(); }
        };
        assertEquals(34, formula.number(context, null, null));
        assertEquals(List.of("resource", "mana", "mana", "ember", "ember"), reads);
    }

    @Test void failedReadsAndArithmeticDoNotPrefetchOrLeakIntoLaterCalls() {
        var formula = Formula.compile("caster.power / caster.power + target.armor");
        var failure = new IllegalStateException("provider offline");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> formula.number((actor, key) -> { throw failure; }, null, null)));
        for (double invalid : new double[]{0, Double.NaN, Double.POSITIVE_INFINITY}) {
            var reads = new ArrayList<String>();
            assertThrows(ArithmeticException.class,
                    () -> formula.number((actor, key) -> { reads.add(key); return invalid; }, null, null));
            assertEquals(List.of("power"), reads);
        }
        assertEquals(3, formula.number((actor, key) -> 2, null, null));
    }

    @Test void nestedAndConcurrentEvaluationsCannotOverwriteAnOuterRead() {
        var formula = Formula.compile("caster.power + target.other + caster.power");
        Attributes.Base inner = (actor, key) -> 5;
        var result = formula.number((actor, key) -> {
            if (key.equals("power")) return 3;
            assertEquals(15, formula.number(inner, null, null));
            assertEquals(21, CompletableFuture.supplyAsync(
                    () -> formula.number((id, name) -> 7, null, null)).join());
            return 2;
        }, null, null);
        assertEquals(8, result);
    }

    private double evaluate(String expression) {
        return Formula.compile(expression).evaluate(null, null, null);
    }
}
