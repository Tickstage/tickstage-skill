package dev.tickstage.skill.core.variable;

import dev.tickstage.skill.core.Condition;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.variable.Variables.Key;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VariablesTest {
    private static final Key CAST = Key.parse("var.cast.x");
    private static final Key OBJECT = Key.parse("var.object.x");
    private static final Key OWNER = Key.parse("var.owner.x");
    private static final Formula.Context HOST = new Formula.Context() {
        public double get(UUID actor, String key) { return 2; }
        public int stacks(UUID source, UUID target, String id) { return 3; }
        public double resource(UUID actor, String id) { return 5; }
    };

    @Test void castAndObjectFramesAreIndependentAndOwnerIsExplicitlyShared() {
        var owner = new Variables.Owner();
        var cast = Variables.forCast(owner);
        assertEquals(0, cast.get(CAST));
        assertThrows(IllegalStateException.class, () -> cast.get(OBJECT));
        cast.set(CAST, 4);
        cast.set(OWNER, 7);
        var first = cast.forObject();
        var second = cast.forObject();
        cast.add(CAST, 8);
        first.add(OBJECT, 2);
        second.add(OWNER, -1);
        assertEquals(4, first.get(CAST));
        assertEquals(0, second.get(OBJECT));
        assertEquals(6, first.get(OWNER));
        assertEquals(6, Variables.forCast(owner).get(OWNER));
        assertEquals(0, Variables.forCast(owner).get(CAST));
        assertEquals(0, new Variables().get(OWNER));
        assertTrue(cast.objectSnapshot().isEmpty());
        var snapshot = first.objectSnapshot();
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        var saved = first.copy();
        first.add(CAST, 1);
        first.add(OBJECT, 1);
        assertEquals(Map.of("x", 2d), snapshot);
        owner.clear();
        assertEquals(0, first.get(OWNER));
        assertEquals(4, saved.get(CAST));
        assertEquals(2, saved.get(OBJECT));
        assertEquals(6, saved.get(OWNER));
    }

    @Test void immutableSnapshotContainsOnlyCastValuesAndRestoresByValue() {
        var cast = new Variables();
        cast.set(CAST, -8);
        cast.set(OWNER, 3);
        var snapshot = cast.castSnapshot();
        cast.set(CAST, 42);
        assertEquals(Map.of("x", -8d), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        var mutable = new HashMap<>(snapshot);
        var restored = Variables.forObject(new Variables.Owner(), mutable);
        mutable.clear();
        assertEquals(-8, restored.get(CAST));
        assertEquals(0, restored.get(OWNER));
        assertThrows(IllegalArgumentException.class, () -> Variables.forObject(new Variables.Owner(), Map.of("a.b", 4d)));
        assertThrows(IllegalArgumentException.class, () -> Variables.forObject(new Variables.Owner(), Map.of("x", Double.NaN)));
    }

    @Test void writesAreBoundedAndFailuresDoNotChangeState() {
        var vars = new Variables();
        vars.set(CAST, Variables.MAX_VALUE);
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -Variables.MAX_VALUE - 1}) {
            assertThrows(IllegalArgumentException.class, () -> vars.set(CAST, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> vars.add(CAST, 1));
        assertEquals(Variables.MAX_VALUE, vars.get(CAST));
        for (int i = 1; i < Variables.MAX_KEYS; i++) vars.add(Key.parse("var.cast.v" + i), 1);
        var extra = Key.parse("var.cast.extra");
        assertThrows(IllegalStateException.class, () -> vars.set(extra, 1));
        assertEquals(0, vars.get(extra));
        vars.set(OWNER, 1);
        vars.set(CAST, 2);
        vars.add(CAST, -2);
        vars.set(extra, 1);
        assertEquals(Variables.MAX_KEYS, vars.castSnapshot().size());
    }

    @Test void formulasReadLiveFramesAndStillDelegateAllOtherKindsOfReads() {
        var vars = new Variables().forObject();
        var context = vars.bind(HOST);
        vars.set(CAST, 3);
        vars.set(OWNER, 1);
        vars.set(OBJECT, -2);
        var arg = new Formula.Argument("var.object.x * 2", Map.of());
        var args = Map.of("v", arg);
        var formula = Formula.compileSkill("var.cast.x + param.v + var.owner.x + caster.attack + target.stacks(burn) + caster.resource(mana)", args);
        assertEquals(Set.of(CAST, OWNER, OBJECT), formula.variables());
        assertEquals(Set.of("attack"), formula.attributes());
        assertEquals(10, formula.number(context, null, null));
        var condition = Condition.compile("var.cast.x + param.v < var.owner.x && var.owner.x > 0", args);
        assertEquals(formula.variables(), condition.variables());
        assertTrue(condition.test(context, null, null));
        vars.add(OBJECT, 1);
        assertFalse(condition.test(context, null, null));
        assertThrows(UnsupportedOperationException.class, condition.variables()::clear);
    }

    @Test void invalidScopeAndMissingContextFailInsteadOfReadingAnAttribute() {
        assertThrows(IllegalArgumentException.class, () -> Formula.compile("var.owner.x"));
        for (var bad : new String[]{"var.", "var.x", "var.global.x", "var.cast.", "var.object.x.y",
                "var.cast.10", "var.owner.X", "var.owner." + "a".repeat(33)}) {
            assertThrows(IllegalArgumentException.class, () -> Formula.compileSkill(bad), bad);
            assertThrows(IllegalArgumentException.class, () -> Condition.compile(bad + " > 0"), bad);
        }
        var formula = Formula.compileSkill("var.owner.x");
        assertThrows(IllegalStateException.class, () -> formula.number(HOST, null, null));
        assertThrows(IllegalStateException.class, () -> formula.number((id, key) -> 42, null, null));
        assertFalse(Condition.compile("false && var.owner.x > 0").test(HOST, null, null));
    }
}
