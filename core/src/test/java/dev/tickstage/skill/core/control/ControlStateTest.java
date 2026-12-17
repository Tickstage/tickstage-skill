package dev.tickstage.skill.core.control;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.status.StatusEngine;
import dev.tickstage.skill.core.status.StatusInstance;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.core.control.Control.*;
import static dev.tickstage.skill.core.status.StatusDefinition.Refresh.RESET;
import static org.junit.jupiter.api.Assertions.*;

class ControlStateTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private final ControlState state = new ControlState();

    private static StatusInstance effect(UUID source, UUID target, String id, Control... controls) {
        var definition = new StatusDefinition(id, 10, 3, RESET, List.of(), 0, null, null, Set.of(controls));
        return new StatusInstance(source, target, definition, 1, 10);
    }

    @Test void oldConstructorDefaultsToNoControlAndInputSetIsCopied() {
        var plain = new StatusDefinition("plain", 1, 1, RESET, List.of(), 0, null, null);
        assertTrue(plain.controls().isEmpty());
        var flags = EnumSet.of(SILENCE);
        var definition = new StatusDefinition("mute", 2, 1, RESET, List.of(), 0, null, null, flags);
        flags.add(ROOT);
        assertEquals(Set.of(SILENCE), definition.controls());
        assertThrows(UnsupportedOperationException.class, () -> definition.controls().clear());
    }

    @Test void sharedControlSurvivesPartialRemovalAndReapplication() {
        var first = effect(A, C, "bind", STUN, ROOT);
        var second = effect(B, C, "bind", STUN);
        var other = effect(A, C, "mute", SILENCE, ROOT);
        state.changed(first);
        state.changed(second);
        state.changed(other);
        assertEquals(3, state.size());
        assertFalse(state.has(A, STUN));
        state.ended(first);
        assertTrue(state.has(C, STUN));
        assertTrue(state.has(C, ROOT));
        var reapplied = effect(A, C, "bind", STUN, ROOT);
        state.changed(reapplied);
        state.ended(second);
        state.ended(first);
        assertTrue(state.has(C, STUN));
        state.ended(reapplied);
        assertFalse(state.has(C, STUN));
        assertTrue(state.has(C, ROOT));
        assertTrue(state.has(C, SILENCE));
        state.ended(other);
        assertEquals(0, state.size());
        assertFalse(state.has(C, SILENCE));
        assertFalse(state.has(C, ROOT));
    }

    @Test void identicalAndStackedRefreshNeverDoubleCounts() {
        var old = effect(A, C, "lock", STUN);
        var fresh = effect(A, C, "lock", STUN);
        assertEquals(old, fresh);
        state.changed(old);
        state.changed(old);
        state.changed(fresh);
        state.ended(old);
        assertTrue(state.has(C, STUN));
        var stacked = new StatusInstance(A, C, old.definition(), 3, 20);
        state.changed(stacked);
        state.ended(fresh);
        assertEquals(1, state.size());
        state.ended(stacked);
        state.ended(stacked);
        assertFalse(state.has(C, STUN));
        assertEquals(0, state.size());
    }

    @Test void replacingDefinitionCanChangeOrRemoveControls() {
        state.changed(effect(A, B, "curse", ROOT, STUN));
        state.changed(effect(A, B, "curse", ROOT, SILENCE));
        assertTrue(state.has(B, ROOT));
        assertTrue(state.has(B, SILENCE));
        assertFalse(state.has(B, STUN));
        state.changed(effect(A, B, "curse"));
        assertEquals(0, state.size());
        assertFalse(state.has(B, ROOT));
        assertFalse(state.has(B, SILENCE));
    }

    @Test void forgetCleansSelfSourceAndTargetButPreservesOtherContributions() {
        state.changed(effect(A, A, "lock", STUN));
        state.changed(effect(A, B, "lock", STUN));
        state.changed(effect(B, A, "lock", SILENCE));
        state.changed(effect(B, C, "lock", SILENCE));
        state.changed(effect(C, B, "lock", STUN));
        state.forget(A);
        state.forget(A);
        assertEquals(2, state.size());
        assertFalse(state.has(A, STUN));
        assertFalse(state.has(A, SILENCE));
        assertTrue(state.has(B, STUN));
        assertTrue(state.has(C, SILENCE));
        state.clear();
        assertFalse(state.has(B, STUN));
        assertFalse(state.has(C, SILENCE));
        assertEquals(0, state.size());
    }

    @Test void movementCountTracksStatusesAcrossRefreshReplacementAndCleanup() {
        var both = effect(A, C, "lock", ROOT, STUN);
        state.changed(both);
        state.changed(both);
        state.changed(effect(A, C, "lock", ROOT, STUN));
        state.ended(both);
        assertEquals(1, state.movementCount());
        state.changed(effect(B, C, "mute", SILENCE));
        assertEquals(1, state.movementCount());
        state.changed(effect(B, C, "mute", STUN));
        assertEquals(2, state.movementCount());
        state.changed(effect(A, C, "lock", SILENCE));
        assertEquals(1, state.movementCount());
        state.forget(B);
        assertEquals(0, state.movementCount());
        state.changed(both);
        state.changed(effect(A, C, "lock"));
        assertEquals(0, state.movementCount());
        state.changed(both);
        state.clear();
        state.ended(both);
        assertEquals(0, state.movementCount());
    }

    @Test void statusExpiryCanReentrantlyRemoveOneSourceWithoutEndingAnother() {
        class Listener implements StatusEngine.Listener {
            final StatusEngine statuses = new StatusEngine(this);
            @Override public void changed(StatusInstance status) { state.changed(status); }
            @Override public void ended(StatusInstance status) {
                state.ended(status);
                if (status.source().equals(A)) {
                    statuses.remove(B, C, "lock");
                    assertTrue(state.has(C, ROOT));
                }
            }
            @Override public void damage(StatusInstance status, Action.Damage damage, boolean periodic) {
                fail("Unexpected damage");
            }
        }
        var engine = new Listener().statuses;
        var definition = effect(A, C, "lock", ROOT).definition();
        engine.apply(A, C, definition, 1);
        engine.apply(B, C, definition, 1);
        engine.tick();
        engine.apply(C, C, definition, 1);
        for (int i = 0; i < 9; i++) engine.tick();
        assertEquals(1, state.size());
        assertEquals(1, state.movementCount());
        assertTrue(state.has(C, ROOT));
        engine.tick();
        assertEquals(0, state.size());
        assertEquals(0, state.movementCount());
        assertFalse(state.has(C, ROOT));
    }
}
