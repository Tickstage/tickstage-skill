package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Operation;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;

import static org.junit.jupiter.api.Assertions.*;

class BufferedBindingsTest {
    private final UUID actor = UUID.randomUUID();
    private UUID target = UUID.randomUUID();
    private final List<UUID> hits = new ArrayList<>();
    private final SkillEngine engine = new SkillEngine(new CombatWorld() {
        public boolean active(UUID actor) { return true; }
        public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return true; }
        public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            return Optional.empty();
        }
        public double attribute(UUID actor, String key) { return fail(); }
        public DamageResult damage(DamageRequest request) { return fail(); }
        public void fx(String id, UUID from, UUID target) { hits.add(target); }
    }, new ResourcePool(Map.of("mana", new ResourceDefinition(100, 100, 0))));
    private final ComboEngine combos = new ComboEngine();
    private final BufferedBindings inputs = new BufferedBindings(combos);
    private final Combo combo = new Combo("pair", List.of(new Combo.Step("open", 4), new Combo.Step("cut", 1)));
    private final Binding pair = new Binding("pair", true, Operation.COMBO, 3);
    private final Binding cut = new Binding("cut", true, Operation.SKILL, 3);
    private final Skill opener = skill("open", 4);
    private final Skill finisher = skill("cut", 0);

    private Skill skill(String id, int recovery) {
        return new Skill(id, id, 10, new Skill.Preparation(0, true, null, null), 20,
            List.of(new Action.Fx(id)), Map.of("mana", 7d), Skill.Target.ENEMY, recovery, 1);
    }

    @AfterEach void close() { engine.close(); }

    private boolean cast(String id, LongPredicate offer) {
        var result = engine.cast(actor, target, id.equals("open") ? opener : finisher);
        if (result == CastResult.RECOVERING && offer != null) offer.test(engine.recoveryRemaining(actor));
        return result == CastResult.ACCEPTED;
    }

    private boolean press(Binding binding) {
        return inputs.press(actor, binding, 0, "STICK", binding.combo() ? combo : null, this::cast);
    }

    private void tick() {
        combos.tick();
        engine.tick();
        inputs.tick((id, intent) -> {
            if (intent.binding().combo()) combos.trigger(id, combo, skill -> cast(skill, null));
            else cast(intent.binding().skill(), null);
        });
    }

    @Test void repeatedKeysConsumeInputButOnlyReplayAdvancesAndPaysOnFinalWindowTick() {
        UUID initial = target;
        assertTrue(press(pair));
        assertFalse(press(cut));
        assertEquals(0, inputs.size());
        tick();
        assertTrue(press(cut));
        assertTrue(press(pair));
        assertTrue(press(pair));
        assertEquals(1, inputs.size());
        tick();
        tick();
        assertEquals(List.of(initial), hits);
        assertEquals(93, engine.balance(actor, "mana"));
        assertEquals(0, engine.cooldownRemaining(actor, "cut"));
        assertEquals("cut", combos.next(actor, combo));
        target = UUID.randomUUID();
        tick();
        assertEquals(List.of(initial, target), hits);
        assertEquals(86, engine.balance(actor, "mana"));
        assertEquals(20, engine.cooldownRemaining(actor, "cut"));
        assertEquals("open", combos.next(actor, combo));
        assertEquals(0, inputs.size());
        for (int i = 0; i < 25; i++) tick();
        assertEquals(2, hits.size());
    }

    @Test void failedReplayHasNoRetryOrCost() {
        assertTrue(press(pair));
        tick();
        assertTrue(press(pair));
        target = null;
        tick();
        tick();
        tick();
        assertEquals("cut", combos.next(actor, combo));
        assertEquals(0, inputs.size());
        target = UUID.randomUUID();
        tick();
        assertEquals(1, hits.size());
        assertEquals(93, engine.balance(actor, "mana"));
        assertEquals(0, engine.cooldownRemaining(actor, "cut"));
    }

    @Test void shortComboWindowAndChangedHeldItemCannotLeakAnIntent() {
        var shortPair = new Combo("pair", List.of(new Combo.Step("open", 3), new Combo.Step("cut", 1)));
        assertTrue(inputs.press(actor, pair, 0, "STICK", shortPair, this::cast));
        tick();
        assertFalse(inputs.press(actor, pair, 0, "STICK", shortPair, this::cast));
        assertEquals(0, inputs.size());
        var intent = new BufferedBindings.Intent(pair, 0, "STICK", 1);
        assertFalse(intent.matches(0, "STICK", 0));
        assertFalse(intent.matches(0, "FEATHER", 1));
        assertFalse(intent.matches(1, "STICK", 1));
        assertTrue(intent.matches(0, "STICK", 1));
        assertTrue(press(cut));
        inputs.forget(actor);
        assertTrue(press(cut));
        inputs.clear();
        for (int i = 0; i < 5; i++) tick();
        assertEquals(1, hits.size());
    }
}
