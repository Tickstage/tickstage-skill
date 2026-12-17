package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.combo.Combo;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ComboCompilerTest {
    private Combo compile(String yaml) {
        return new ComboCompiler().compile("arc.yml", yaml, Set.of("slash", "storm:hit"));
    }

    private void rejects(String yaml, String path, String reason) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(yaml));
        assertTrue(error.getMessage().startsWith("arc.yml:"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ": " + reason), error.getMessage());
    }

    @Test void resolvesStepsInOrderWithRepeatedSkillsAndWholeTickWindows() {
        var combo = compile("""
                id: sword:arc
                steps:
                  - {skill: slash}
                  - {skill: storm:hit, window: 0.05s}
                  - {skill: slash, window: 1m}
                """);
        assertEquals(new Combo("sword:arc", List.of(new Combo.Step("slash", 15),
                new Combo.Step("storm:hit", 1), new Combo.Step("slash", 1200))), combo);
    }

    @Test void stepCountIsBounded() {
        String head = "id: arc\nsteps: ";
        rejects(head + "[]", "$.steps", "expected non-empty sequence");
        rejects(head + "[{skill: slash}]", "$.steps", "expected 2..16 combo steps");
        String steps = String.join(",", Collections.nCopies(16, "{skill: slash}"));
        assertEquals(16, compile(head + "[" + steps + "]").steps().size());
        rejects(head + "[" + steps + ",{skill: slash}]", "$.steps", "expected at most 16");
    }

    @Test void invalidWindowIsReportedAtTheStep() {
        String start = "id: arc\nsteps: [{skill: slash}, {skill: slash, window: ";
        for (String value : List.of("0t", "1201t", "60.05s"))
            rejects(start + value + "}]", "$.steps[1].window", "expected combo window");
        rejects(start + "0.01s}]", "$.steps[1].window", "duration must resolve to whole ticks");
        rejects(start + "15}]", "$.steps[1].window", "expected string");
        rejects(start + "-1t}]", "$.steps[1].window", "expected duration");
    }

    @Test void rejectsUnknownReferencesDuplicateKeysAndNonSkillSteps() {
        String start = "id: arc\nsteps: [{skill: slash}, ";
        rejects(start + "{skill: missing}]", "$.steps[1].skill", "unknown skill: missing");
        rejects(start + "{skill: slash, skill: slash}]", "$.steps[1].skill", "duplicate field");
        rejects(start + "{combo: arc}]", "$.steps[1].combo", "unknown field");
        rejects(start + "{window: 3t}]", "$.steps[1].skill", "missing field");
        rejects(start + "{skill: slash}]\nextra: true", "$.extra", "unknown field");
        rejects("id: Bad\nsteps: []", "$.id", "invalid identifier");
    }
}
