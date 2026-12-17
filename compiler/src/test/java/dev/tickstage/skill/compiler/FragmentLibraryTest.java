package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class FragmentLibraryTest {
    @TempDir Path directory;
    private final SkillCompiler base = new SkillCompiler();

    private void file(String name, String id, String effects) throws IOException {
        Files.writeString(directory.resolve(name + ".yml"), "id: " + id + "\neffects: " + effects);
    }

    private Skill compile(SkillCompiler compiler, String release) {
        return compiler.compile("test.yml", "id: test\nrelease: [" + release + "]");
    }

    private void rejects(String expected) {
        var error = assertThrows(IllegalArgumentException.class, () -> base.withLibrary(directory, null));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    @Test void forwardReferencesShareImmutableActionsAndRetainAssetAndStatusBindings() throws Exception {
        var status = new StatusCompiler().compile("a.yml", "id: slow\nduration: 1s");
        Action.Fx.Asset asset = () -> "arc";
        var reads = new AtomicInteger();
        var compiler = new SkillCompiler(Map.of(status.id(), status), id -> {
            reads.incrementAndGet();
            return asset;
        });
        file("a", "combo", "[{use: common:hit}, {use: common:hit}]");
        file("z", "common:hit", "[{status: slow}, {fx: arc}, {damage: skill.level}]");
        var loaded = compiler.withLibrary(directory, null);
        var actions = compile(loaded, "{use: combo}").release();
        assertEquals(6, actions.size());
        assertSame(status, assertInstanceOf(Action.Status.class, actions.get(0)).definition());
        assertSame(asset, assertInstanceOf(Action.Fx.class, actions.get(1)).asset());
        assertSame(actions.get(2), actions.get(5));
        IntStream.range(0, 20).parallel().forEach(i ->
                assertSame(actions.get(0), compile(loaded, "{use: common:hit}").release().getFirst()));
        assertEquals(1, reads.get());
        assertThrows(IllegalArgumentException.class, () -> compile(compiler, "{use: combo}"));
    }

    @Test void independentNamespacesAndCatalogReplacement() throws Exception {
        file("hit", "hit", "[{fx: first}]");
        var old = base.withLibrary(directory, null);
        String source = """
                id: spark
                fragments: {hit: [{fx: local}, {use: hit}]}
                release: [{call: hit}, {use: hit}]
                """;
        assertEquals(List.of(new Action.Fx("local"), new Action.Fx("first"), new Action.Fx("first")),
                old.compile("spark.yml", source).release());
        file("hit", "new", "[{use: hit}]");
        assertThrows(IllegalArgumentException.class, () -> old.withLibrary(directory, null));
        file("hit", "new", "[{fx: second}]");
        var current = old.withLibrary(directory, null);
        assertThrows(IllegalArgumentException.class, () -> compile(current, "{use: hit}"));
        assertEquals(new Action.Fx("first"), compile(old, "{use: hit}").release().getFirst());
        assertEquals(new Action.Fx("second"), compile(current, "{use: new}").release().getFirst());
    }

    @Test void validatesUnusedFilesWithSourcePathsAndNoImplicitCallerContext() throws Exception {
        file("bad", "test", "[{call: private}]");
        rejects("bad.yml:2:18 $.effects[0].call");
        file("bad", "test", "[{timeline: [{at: private, effects: [{fx: ok}]}]}]");
        rejects("$.effects[0].timeline[0].at: unknown timeline mark");
        file("bad", "test", "[{use: ../outside}]");
        rejects("$.effects[0].use: invalid identifier");
        file("bad", "test", "[{use: missing}]");
        rejects("$.effects[0].use: unknown shared fragment");
        file("bad", "test", "[{status: absent}]");
        rejects("$.effects[0].status: unknown status");
        file("bad", "test", "[{use: missing, fx: a}]");
        rejects("$.effects[0]: expected exactly one action");
        file("bad", "test", "[]");
        rejects("$.effects: expected non-empty sequence");
        file("bad", "test", "[{fx: arc}]\ncooldown: 1s");
        rejects("$.cooldown: unknown field");
        file("bad", "test", "[{fx: arc}]");
        var validation = new SkillValidation(Map.of(), key -> true, key -> true, key -> false);
        var error = assertThrows(IllegalArgumentException.class, () -> base.withLibrary(directory, validation));
        assertTrue(error.getMessage().contains("bad.yml:2:10 $.effects"), error.getMessage());
        file("dup", "test", "[{damage: 1}]");
        rejects("重复的共享片段 ID test");
    }

    @Test void sourceScopesSurviveNestedUseAndTimelineLowering() throws Exception {
        file("a", "timed", "[{timeline: [{at: 0t, effects: [{fx: ok}]}]}]");
        file("b", "wrapper", "[{use: timed}]");
        file("c", "shot", "[{projectile: {speed: 4, range: 5, onHit: [{damage: 1}]}}]");
        file("d", "splash", "[{area: {radius: 2, effects: [{fx: hit}]}}]");
        var compiler = base.withLibrary(directory, null);
        assertEquals(new Action.Fx("ok"), compile(compiler, "{use: wrapper}").release().getFirst());
        assertInstanceOf(Action.Repeat.class, compile(compiler,
                "{repeat: {count: 2, interval: 1t, effects: [{use: shot}]}}").release().getFirst());
        assertInstanceOf(Action.Area.class, compile(compiler,
                "{timeline: [{at: 0t, effects: [{use: splash}]}]}").release().getFirst());
        for (String body : List.of("{if: 'true', then: [{use: wrapper}]}",
                "{timeline: [{at: 1t, effects: [{use: timed}]}]}",
                "{repeat: {count: 2, interval: 1t, effects: [{use: splash}]}}",
                "{chain: {maxTargets: 2, radius: 2, interval: 1t, effects: [{use: shot}]}}")) {
            var error = assertThrows(IllegalArgumentException.class, () -> compile(compiler, body));
            assertTrue(error.getMessage().contains(".use: shared fragment"), error.getMessage());
        }
        file("e", "bad", "[{if: 'true', then: [{use: shot}]}]");
        rejects("$.effects[0].then[0].use: shared fragment shot");
    }

    @Test void detectsNestedCyclesEvenInUnreachableBranches() throws Exception {
        file("a", "a", "[{if: 'false', then: [{use: b}]}]");
        file("b", "b", "[{damage: {amount: 1, onDamage: [{use: a}]}}]");
        rejects("$.effects[0].damage.onDamage[0].use: shared fragment cycle: a -> b -> a");
    }

    @Test void countsCachedDependenciesAndMixedLocalDepth() throws Exception {
        file("a00", "f0", "[{fx: ok}]");
        for (int i = 1; i < 16; i++)
            file("a%02d".formatted(i), "f" + i, "[{use: f" + (i - 1) + "}]");
        var compiler = base.withLibrary(directory, null);
        assertEquals(1, compile(compiler, "{use: f15}").release().size());
        var mixed = assertThrows(IllegalArgumentException.class, () -> compiler.compile("test.yml",
                "id: test\nfragments: {outer: [{use: f15}]}\nrelease: [{call: outer}]"));
        assertTrue(mixed.getMessage().contains("$.fragments.outer[0].use: fragment call depth exceeds 16"));
        file("a16", "f16", "[{use: f15}]");
        rejects("fragment call depth exceeds 16");
    }

    @Test void sharedBranchesCannotMultiplyPastTheExpansionBudget() throws Exception {
        file("base", "f0", "[{fx: ok}]");
        for (int i = 1; i <= 9; i++) {
            var branch = "[{use: f" + (i - 1) + "}]";
            file("level" + i, "f" + i, "[{if: 'true', then: " + branch + ", else: " + branch + "}]");
        }
        var compiler = base.withLibrary(directory, null);
        assertEquals(1, compile(compiler, "{use: f9}").release().size());
        var over = assertThrows(IllegalArgumentException.class, () -> compile(compiler, "{use: f9}, {use: f9}"));
        assertTrue(over.getMessage().contains("fragment expansion exceeds 1024"));
        file("over", "over", "[{use: f9}, {use: f9}]");
        rejects("fragment expansion exceeds 1024");
    }

    @Test void validatesWeightedLimitsSelfTargetAndPerSequenceLimitsAfterExpansion() throws Exception {
        file("a", "eight", "[" + "{damage: 1}, ".repeat(7) + "{damage: 1}]");
        var compiler = base.withLibrary(directory, null);
        assertThrows(IllegalArgumentException.class, () -> compiler.compile("test.yml",
                "id: test\ntarget: self\nrelease: [{use: eight}]"));
        assertThrows(IllegalArgumentException.class, () ->
                compile(compiler, "{use: eight}, ".repeat(8) + "{use: eight}"));
        assertThrows(IllegalArgumentException.class, () ->
                compile(compiler, "{if: 'true', then: [{use: eight}, {use: eight}, {use: eight}]}"));
        file("b", "over", "[{repeat: {count: 64, interval: 1t, effects: [{use: eight}, {use: eight}]}}, {fx: extra}]");
        rejects("Expanded action count exceeds 1024");
    }
}
