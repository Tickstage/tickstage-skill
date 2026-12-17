package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TimelineCompilerTest {
    private static YamlValue yaml(String text) {
        return YamlValue.parse("timeline.yml", text);
    }

    private static List<Action> compile(String text) {
        var root = yaml(text).fields("marks", "timeline");
        var marks = TimelineCompiler.marks(root.get("marks"));
        return TimelineCompiler.compile(root.require("timeline"), marks, body ->
                body.sequence(16).stream().<Action>map(value -> new Action.Fx(SkillCompiler.identifier(
                        value.fields("fx").require("fx")))).toList());
    }

    @Test void sortsAbsoluteTimesStablyAndEmitsOnlyPositiveDifferences() {
        var actions = compile("""
                marks: {draw: 0t, hit: 5t, cleanup: 0.01m}
                timeline:
                  - {at: hit, effects: [{fx: first}, {fx: second}]}
                  - {at: 0.5s, effects: [{fx: spark}]}
                  - {at: draw, effects: [{fx: draw}]}
                  - {at: 0.25s, effects: [{fx: third}]}
                  - {at: cleanup, effects: [{fx: end}]}
                  - {at: 5t, effects: [{fx: fourth}]}
                """);
        assertEquals(List.of(new Action.Fx("draw"), new Action.Delay(5), new Action.Fx("first"),
                new Action.Fx("second"), new Action.Fx("third"), new Action.Fx("fourth"),
                new Action.Delay(5), new Action.Fx("spark"), new Action.Delay(2), new Action.Fx("end")), actions);
        assertThrows(UnsupportedOperationException.class, actions::clear);
    }

    @Test void optionalMarksAndInitialWaitUseSameTimeUnitsAsSkills() {
        assertEquals(Map.of(), TimelineCompiler.marks(null));
        assertEquals(Map.of(), TimelineCompiler.marks(yaml("null")));
        assertEquals(Map.of(), TimelineCompiler.marks(yaml("{}")));
        var marks = TimelineCompiler.marks(yaml("{skill:draw: 0.05s, hit: 1m}"));
        assertEquals(Map.of("skill:draw", 1, "hit", 1200), marks);
        assertThrows(UnsupportedOperationException.class, marks::clear);
        assertEquals(List.of(new Action.Delay(72000), new Action.Fx("end")),
                compile("timeline: [{at: 60m, effects: [{fx: end}]}]"));
    }

    @Test void rejectsMalformedMarksAndShowsSourcePaths() {
        for (String marks : List.of("{hit: 1t, hit: 2t}", "{Invalid: 0t}", "{hit: 0.01s}",
                "{hit: 72001t}", "{hit: 1}", "{hit: other}", "[]")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compile("marks: " + marks));
            assertTrue(error.getMessage().contains("$.marks"), error.getMessage());
        }
    }

    @Test void rejectsUnknownReferencesInvalidTimesAndMalformedEvents() {
        for (String at : List.of("missing", "Bad", "1", "-5t", "0.01s", "72001t", "1.0t", "hit+1t")) {
            var error = assertThrows(IllegalArgumentException.class, () ->
                    compile("timeline: [{at: " + at + ", effects: [{fx: hit}]}]"));
            assertTrue(error.getMessage().contains("$.timeline[0].at"), error.getMessage());
            assertTrue(error.getMessage().startsWith("timeline.yml:1:"));
        }
        for (String events : List.of("[]", "{}", "[{at: 0t}]", "[{effects: [{fx: arc}]}]",
                "[{at: 0t, effects: []}]", "[{at: 1t, effects: [{fx: x}], typo: 1}]"))
            assertThrows(IllegalArgumentException.class, () -> compile("timeline: " + events));
        assertThrows(IllegalArgumentException.class, () ->
                compile("timeline:\n" + "  - {at: 0t, effects: [{fx: arc}]}\n".repeat(65)));
    }

    @Test void rejectsTimeConsumingActionsEvenIfEffectParserAllowsThem() {
        var sequence = yaml("[{at: 0t, effects: [{fx: arc}]}]");
        List<Action> effects = List.of(new Action.Fx("arc"));
        for (Action action : List.of(new Action.Delay(1), new Action.Repeat(2, 1, effects),
                new Action.Chain(2, 5, 1, effects))) {
            var error = assertThrows(IllegalArgumentException.class, () ->
                    TimelineCompiler.compile(sequence, Map.of(), body -> List.of(effects.getFirst(), action)));
            assertTrue(error.getMessage().contains("$[0].effects"), error.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () ->
                TimelineCompiler.compile(sequence, Map.of(), body -> List.of()));
    }
}
