package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.motion.MotionSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.tickstage.skill.core.motion.MotionSpec.Easing.*;
import static dev.tickstage.skill.core.motion.MotionSpec.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class MotionCompilerTest {
    private List<Action> compile(String release) {
        return new SkillCompiler().compile("motion.yml", "id: move\nrelease: " + release).release();
    }

    private void rejects(String release, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(release), release);
        assertTrue(error.getMessage().startsWith("motion.yml:2:"), error.getMessage());
        assertTrue(error.getMessage().contains("$.release[0]." + path + ":"), error.getMessage());
    }

    @Test void shorthandAndAllEasingNamesCompileWithBoundsAndDefaults() {
        var actions = compile("""
                [{dash: 5}, {pull: {distance: 0.5}}, {knockback: {distance: 32, duration: 10s, easing: easeIn}},
                 {pull: {distance: 1, duration: 0.05s, easing: easeInOut}},
                 {dash: {distance: 4, duration: 4t, easing: easeOut}}, {knockback: {distance: 2, easing: linear}}]
                """);
        assertEquals(List.of(
                new Action.Motion(new MotionSpec(DASH, 5, 4, LINEAR)),
                new Action.Motion(new MotionSpec(PULL, .5, 4, LINEAR)),
                new Action.Motion(new MotionSpec(KNOCKBACK, 32, 200, EASE_IN)),
                new Action.Motion(new MotionSpec(PULL, 1, 1, EASE_IN_OUT)),
                new Action.Motion(new MotionSpec(DASH, 4, 4, EASE_OUT)),
                new Action.Motion(new MotionSpec(KNOCKBACK, 2, 4, LINEAR))), actions);
    }

    @Test void timelineAllowsDashAndPerTargetContextsAllowBothTargetMotions() {
        var actions = compile("""
                [{timeline: [{at: 1t, effects: [{dash: 3}, {knockback: 2}, {pull: 1}]}]},
                 {repeat: {count: 2, interval: 3t, effects: [{knockback: 2}, {pull: 1}]}},
                 {projectile: {speed: 10, range: 8, onHit: [{knockback: 2}, {pull: 1}]}},
                 {damage: {amount: 3, onDamage: [{knockback: 2}, {pull: 1}]}}]
                """);
        assertEquals(new Action.Delay(1), actions.getFirst());
        assertEquals(new Action.Motion(new MotionSpec(DASH, 3, 4, LINEAR)), actions.get(1));
        var pair = actions.subList(2, 4);
        assertEquals(pair, assertInstanceOf(Action.Repeat.class, actions.get(4)).effects());
        assertEquals(pair, assertInstanceOf(Action.Projectile.class, actions.get(5)).onHit());
        assertEquals(pair, assertInstanceOf(Action.Damage.class, actions.get(6)).onDamage());
    }

    @Test void nestedDashIsRejectedAtTheActionKey() {
        rejects("[{repeat: {count: 2, interval: 1t, effects: [{dash: 1}]}}]", "repeat.effects[0].dash");
        rejects("[{projectile: {speed: 2, range: 5, onHit: [{dash: 1}]}}]", "projectile.onHit[0].dash");
        rejects("[{area: {radius: 2, effects: [{dash: 1}]}}]", "area.effects[0].dash");
        rejects("[{if: 'true', then: [{dash: 1}]}]", "then[0].dash");
        rejects("[{damage: {amount: 3, onDamage: [{dash: 2}]}}]", "damage.onDamage[0].dash");
        var error = assertThrows(IllegalArgumentException.class, () -> new SkillCompiler().compile("move.yml", """
                id: move
                fragments: {jump: [{dash: 2}]}
                release: [{call: jump}, {area: {radius: 2, effects: [{call: jump}]}}]
                """));
        assertTrue(error.getMessage().contains("$.fragments.jump[0].dash:"), error.getMessage());
    }

    @Test void malformedFieldsUseTheOriginalYamlPath() {
        for (String invalid : List.of("-1", "0", "32.0000000000000001", "true", "'2'", "null", "[]", ".nan")) {
            rejects("[{dash: " + invalid + "}]", "dash");
            rejects("[{pull: {distance: " + invalid + "}}]", "pull.distance");
        }
        for (String invalid : List.of("0t", "201t", "-1t", "0.01s", "4", "true"))
            rejects("[{knockback: {distance: 2, duration: " + invalid + "}}]", "knockback.duration");
        rejects("[{dash: {duration: 1s}}]", "dash.distance");
        rejects("[{dash: {distance: 2, easing: ease_out}}]", "dash.easing");
        rejects("[{pull: {distance: 2, easing: 1}}]", "pull.easing");
        rejects("[{knockback: {distance: 2, velocity: 4}}]", "knockback.velocity");
        rejects("[{pull: {distance: 2, distance: 3}}]", "pull.distance");
    }
}
