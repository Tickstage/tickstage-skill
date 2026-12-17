package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ComboTimingTest {
    private static final Action.Fx FX = new Action.Fx("strike");
    private static final Skill NEXT = new Skill("next", "Next", 6, 0, true, 0, List.of(FX));

    private List<String> warnings(Skill skill, int window, String next) {
        var combo = new Combo("style", List.of(new Combo.Step("first", window), new Combo.Step(next, 1)));
        return ComboTiming.warnings(combo, Map.of("first", skill, "next", NEXT));
    }

    @Test void includesTheLastTickAndDoesNotSumOverlappingRecoveryAndDelays() {
        var start = new Skill("first", "Start", 6, 3, true, 40,
                List.of(new Action.Delay(2), new Action.Repeat(3, 4, List.of(FX))), Map.of(), false, null, 8);
        assertTrue(warnings(start, 13, "next").isEmpty());
        assertTrue(warnings(start, 12, "next").getFirst().contains("13t"));
        assertTrue(warnings(start, 42, "first").getFirst().contains("43t"));
        assertTrue(warnings(start, 43, "first").isEmpty());
    }

    @Test void manualReleaseIsDistinguishedFromUnreachableNormalCompletion() {
        var start = new Skill("first", "Start", 6, 1, true, 40, List.of(FX), Map.of(), false, new Charge(2, 10, 2), 5);
        assertTrue(warnings(start, 7, "next").getFirst().contains("8t"));
        assertTrue(warnings(start, 8, "next").getFirst().contains("手动释放"));
        assertTrue(warnings(start, 16, "next").isEmpty());
    }

    @Test void nonAdjacentReuseIsCheckedAgainstTheTotalWindow() {
        var combo = new Combo("style", List.of(new Combo.Step("first", 10),
                new Combo.Step("next", 5), new Combo.Step("first", 1)));
        for (int cooldown : List.of(15, 16)) {
            var start = new Skill("first", "Start", 6, 0, true, cooldown, List.of(FX));
            var warnings = ComboTiming.warnings(combo, Map.of("first", start, "next", NEXT));
            assertEquals(cooldown == 15 ? 0 : 1, warnings.size());
        }
    }
}
