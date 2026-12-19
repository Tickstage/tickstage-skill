package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.RecoveryBuffer;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;

import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.LongPredicate;

/** Separates consuming a keypress from accepting a cast. Only acceptance advances a combo. */
final class BufferedBindings {
    record Intent(Binding binding, int slot, String material, int step) {
        boolean matches(int currentSlot, String currentMaterial, int currentStep) {
            return slot == currentSlot && material.equals(currentMaterial) && step == currentStep;
        }
    }

    private final RecoveryBuffer<Intent> queue = new RecoveryBuffer<>();
    private final ComboEngine combos;

    BufferedBindings(ComboEngine combos) { this.combos = combos; }

    /** The callback may offer a delay only if the engine specifically rejected the cast for recovery. */
    boolean press(UUID actor, Binding binding, int slot, String material, Combo combo,
                  BiPredicate<String, LongPredicate> cast) {
        class Offer implements LongPredicate {
            boolean stored;
            public boolean test(long delay) {
                int step = combo == null ? 0 : combos.pendingStep(actor, combo, delay);
                if (step < 0) return false;
                stored = queue.offer(actor, new Intent(binding, slot, material, step),
                        CastResult.RECOVERING, delay, binding.bufferTicks());
                return stored;
            }
        }
        var offer = new Offer();
        boolean accepted = combo == null ? cast.test(binding.skill(), offer)
                : combos.trigger(actor, combo, skill -> cast.test(skill, offer));
        return accepted || offer.stored;
    }

    void tick(BiConsumer<UUID, Intent> replay) { queue.tick(replay); }
    void forget(UUID actor) { queue.forget(actor); }
    void retire(java.util.Set<String> skills, java.util.Set<String> combos) {
        queue.removeIf(intent -> (intent.binding().combo() ? combos : skills).contains(intent.binding().skill()));
    }
    void clear() { queue.clear(); }
    int size() { return queue.size(); }
}
