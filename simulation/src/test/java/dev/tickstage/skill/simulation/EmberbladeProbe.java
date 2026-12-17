package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.ComboCompiler;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;
import dev.tickstage.skill.core.control.Control;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.passive.PassiveQueue;
import dev.tickstage.skill.core.passive.PassiveTrigger;
import dev.tickstage.skill.core.status.StatusDefinition;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.compiler.BindingCompiler.Trigger.*;
import static dev.tickstage.skill.compiler.DefinitionFiles.read;
import static dev.tickstage.skill.core.CastResult.*;

/** Run from the SDK integration test against the exact files that passed the CLI pack check. */
public final class EmberbladeProbe {
    private static final String HEAT = "emberblade:heat", BRAND = "emberblade:brand";
    private final Map<String, Skill> skills;
    private final Map<Input, Binding> bindings;
    private final Combo combo;
    private final Passive edge;
    private final ComboEngine combos = new ComboEngine();
    private final PassiveQueue queue = new PassiveQueue(8);
    private final SkillSimulation sim;
    private final SkillEngine engine;
    private final UUID blade, ally, enemy;

    public static void main(String[] args) throws IOException {
        var root = Path.of(args[0]);
        var resources = root.resolve("resources.yml");
        try (var simulation = new SkillSimulation(new ResourceCompiler().compile(resources.toString(), read(resources)))) {
            var probe = new EmberbladeProbe(root, simulation);
            probe.assault();
            probe.detonate();
            probe.charge();
            probe.disconnect();
            check(simulation.errors().isEmpty(), "simulation errors: " + simulation.errors());
        }
        System.out.println("OK Emberblade simulation");
    }

    private EmberbladeProbe(Path root, SkillSimulation sim) throws IOException {
        var statuses = DefinitionFiles.load(root.resolve("statuses"), "status", new StatusCompiler()::compile, StatusDefinition::id);
        var compiler = new SkillCompiler(statuses).withLibrary(root.resolve("fragments"), null);
        skills = DefinitionFiles.load(root.resolve("skills"), "skill", compiler::compile, Skill::id);
        var comboCompiler = new ComboCompiler();
        var sequences = DefinitionFiles.load(root.resolve("combos"), "combo",
                (path, yaml) -> comboCompiler.compile(path, yaml, skills.keySet()), Combo::id);
        var controls = root.resolve("bindings.yml");
        bindings = new BindingCompiler().compileOffline(controls.toString(), read(controls), skills.keySet(), sequences.keySet());
        combo = sequences.get(bindings.get(new Input(RIGHT_CLICK, "IRON_SWORD")).skill());
        var rules = root.resolve("passives.yml");
        edge = new PassiveCompiler().compile(rules.toString(), read(rules), skills).stream()
                .filter(p -> p.trigger() == PassiveTrigger.MELEE_HIT).findFirst().orElseThrow();

        this.sim = sim;
        engine = sim.engine();
        blade = sim.spawn("blue", 40, 20, 0, 0, 0);
        sim.setAttribute(blade, "attack", 6);
        ally = sim.spawn("blue", 40, 7, 0, 1);
        enemy = sim.spawn("red", 200, 8, 0, 0);
    }

    private void advance(int ticks) {
        for (int i = 0; i < ticks; i++) {
            combos.tick();
            engine.tick();
            queue.drain((actor, other, rule) ->
                    check(engine.cast(actor, other, skills.get(rule.skillId())) == ACCEPTED, "melee passive"));
        }
    }

    private CastResult cast(String id) {
        var skill = skills.get(id);
        return engine.cast(blade, skill.selfTarget() || skill.needsNoEntity() ? null : enemy, skill);
    }

    private CastResult press(String material, BindingCompiler.Trigger trigger) {
        var input = bindings.get(new Input(trigger, material));
        return switch (input.operation()) {
            case SKILL -> cast(input.skill());
            case RELEASE -> engine.release(blade);
            case INTERRUPT -> engine.interrupt(blade) ? ACCEPTED : NOT_CHARGING;
            case COMBO -> throw new AssertionError("Use the combo engine");
        };
    }

    private boolean swordCombo() {
        return combos.trigger(blade, combo, id -> cast(id) == ACCEPTED);
    }

    private void assault() {
        check(engine.balance(blade, HEAT) == 20, "initial heat");
        check(press("IRON_SWORD", SWAP_HAND) == ACCEPTED, "guard");
        check(engine.balance(blade, HEAT) == 10 && sim.health(blade) == 23, "guard cost and healing");
        check(engine.controlled(blade, Control.REFLECT_PROJECTILES), "guard reflection");
        advance(4);
        check(swordCombo(), "rush");
        advance(4);
        check(sim.point(blade).x() == 6 && !swordCombo(), "rush distance and recovery");
        advance(2);
        check(swordCombo() && combos.size() == 0, "cleave after recovery");
        check(sim.health(enemy) == 194, "guard-boosted cleave");
        check(engine.stacks(blade, enemy, BRAND) == 1 && engine.balance(blade, HEAT) == 20, "cleave stoke");
        advance(8);
    }

    private void melee() {
        check(queue.offer(blade, enemy, edge), "queue melee");
        advance(1);
    }

    private void detonate() {
        check(queue.offer(ally, enemy, edge), "queue ally melee");
        melee();
        advance(5);
        melee();
        check(engine.stacks(blade, enemy, BRAND) == 3 && engine.balance(blade, HEAT) == 40, "full brand");
        check(press("IRON_SWORD", SNEAK_RIGHT_CLICK) == ACCEPTED, "rupture");
        check(sim.health(enemy) == 181 && Math.abs(sim.health(blade) - 25.6) < 1e-8, "damage and life steal");
        check(engine.stacks(blade, enemy, BRAND) == 0 && engine.stacks(ally, enemy, BRAND) == 1, "source isolation");
        advance(8);
        check(press("IRON_SWORD", SNEAK_RIGHT_CLICK) == COOLDOWN, "rupture cooldown");
        check(press("BLAZE_ROD", RIGHT_CLICK) == INSUFFICIENT_RESOURCE, "insufficient heat");
        check(engine.balance(blade, HEAT) == 20, "rejections must not spend heat");
    }

    private void charge() {
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 3; i++) {
                melee();
                advance(5);
            }
            if (round == 1) {
                check(press("BLAZE_ROD", RIGHT_CLICK) == COOLDOWN, "flare cooldown");
                advance(Math.toIntExact(engine.cooldownRemaining(blade, "emberblade:flare")));
            }
            check(press("BLAZE_ROD", RIGHT_CLICK) == ACCEPTED, "begin charge");
            double before = sim.health(enemy);
            if (round == 0) {
                check(press("BLAZE_ROD", LEFT_CLICK) == TOO_EARLY, "minimum charge");
                check(press("BLAZE_ROD", SNEAK_RIGHT_CLICK) == ACCEPTED, "interrupt");
                check(press("BLAZE_ROD", RIGHT_CLICK) == ACCEPTED, "restart charge");
                advance(15);
                check(engine.balance(blade, HEAT) == 50, "only pay on release");
                check(press("BLAZE_ROD", LEFT_CLICK) == ACCEPTED, "manual release");
            } else {
                advance(24);
                check(engine.chargeTicks(blade) == -1, "automatic release");
            }
            check(before - sim.health(enemy) == (round == 0 ? 19.5 : 26), "scaled flare");
            check(engine.stacks(blade, enemy, BRAND) == 0 && engine.balance(blade, HEAT) == 20, "flare cost and cleanse");
            advance(10);
        }
    }

    private void disconnect() {
        check(press("IRON_SWORD", SWAP_HAND) == ACCEPTED, "guard available again");
        advance(4);
        check(swordCombo() && engine.activeMotions() == 1 && combos.size() == 1, "live dash and combo");
        check(queue.offer(blade, enemy, edge), "pending passive");
        queue.forget(blade);
        combos.forget(blade);
        engine.detach(blade);
        check(queue.size() == 0 && queue.dropped() == 0 && combos.size() == 0, "input cleanup");
        check(engine.activeMotions() == 0 && engine.activeControls() == 0 && engine.activeStatuses() == 0, "effect cleanup");
        check(engine.activeCasts() == 0 && engine.pendingTasks() == 0, "cast cleanup");
        check(engine.balance(blade, HEAT) == 10 && engine.cooldownRemaining(blade, "emberblade:guard") > 0,
                "disconnect preserves costs and cooldowns");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
