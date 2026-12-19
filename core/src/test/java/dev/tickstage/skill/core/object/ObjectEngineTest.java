package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.variable.Variables;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.tickstage.skill.core.object.ObjectEvent.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class ObjectEngineTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final ObjectSpec swords = new ObjectSpec("swords", 4, "hover", Map.of("recall", "return"));
    private final List<ObjectEvent> seen = new ArrayList<>();
    private ObjectEngine engine = new ObjectEngine(32, 16, seen::add);

    @Test void aCastSpansGroupsButNeverAnotherOwnerOrAnUntrackedObject() {
        var orbs = new ObjectSpec("orbs", 4, "idle", Map.of());
        var vars = new Variables();
        engine.spawn(owner, swords, 2, vars, null, null, null, 41);
        engine.spawn(owner, orbs, 1, vars, null, null, null, 41);
        engine.spawn(owner, swords, 1, vars, null, null, null, 42);
        engine.spawn(owner, swords, 1);
        engine.spawn(other, swords, 1, vars, null, null, null, 41);
        assertEquals(List.of(41L, 41L, 42L, 0L),
                engine.snapshots(owner, "swords").stream().map(ObjectSnapshot::castId).toList());
        assertEquals(41, engine.castOf(1));
        assertEquals(0, engine.castOf(5));
        assertEquals(3, engine.countCast(owner, 41));
        assertEquals(0, engine.clearCast(owner, 0));
        seen.clear();
        assertEquals(3, engine.clearCast(owner, 41));
        assertEquals(0, engine.castOf(1));
        assertEquals(0, engine.clearCast(owner, 41));
        assertEquals(List.of(1L, 2L, 3L), seen.stream().map(ObjectEvent::objectId).toList());
        assertTrue(seen.stream().allMatch(e -> e.kind() == DISSOLVED && e.castId() == 41));
        assertEquals(1, engine.countCast(owner, 42));
        assertEquals(2, engine.clearOwned(owner));
        assertEquals(1, engine.countCast(other, 41));
        for (int i = 0; i < 4; i++) engine.tick();
        assertEquals(0, engine.countCast(other, 41));
        assertEquals(1, seen.stream().filter(e -> e.kind() == EXPIRED && e.castId() == 41).count());
        assertEquals(0, engine.size());
    }

    @Test void reentrantClearDuringSpawnQueuesOneTerminationPerObject() {
        engine = new ObjectEngine(16, 16, event -> {
            seen.add(event);
            if (event.kind() == SPAWNED && event.objectId() == 1)
                assertEquals(3, engine.clearCast(owner, event.castId()));
            if (event.kind() == DISSOLVED) assertEquals(0, engine.clearCast(owner, event.castId()));
        });
        assertTrue(engine.spawn(owner, swords, 3, new Variables(), null, null, null, 11));
        assertEquals(List.of(SPAWNED, SPAWNED, SPAWNED, DISSOLVED, DISSOLVED, DISSOLVED),
                seen.stream().map(ObjectEvent::kind).toList());
        assertTrue(seen.stream().allMatch(e -> e.castId() == 11));
        assertEquals(0, engine.size());
    }

    @Test void recallOnlyAffectsSurvivorsOfTheSameOwnerAndGroupOnceInCreationOrder() {
        assertTrue(engine.spawn(owner, swords, 12));
        assertTrue(engine.spawn(other, swords, 12));
        assertTrue(engine.spawn(owner, new ObjectSpec("orbs", 4, "idle", swords.verbs()), 1));
        assertFalse(engine.dissolve(other, 2));
        for (long id = 2; id <= 10; id++) {
            assertTrue(engine.dissolve(owner, id));
            assertFalse(engine.dissolve(owner, id));
        }
        seen.clear();
        assertTrue(engine.canCommand(owner, "swords", "recall"));
        assertEquals(3, engine.command(owner, "swords", "recall"));
        assertFalse(engine.canCommand(owner, "swords", "recall"));
        assertEquals(0, engine.command(owner, "swords", "recall"));
        assertEquals(List.of(1L, 11L, 12L), seen.stream().map(ObjectEvent::objectId).toList());
        assertTrue(seen.stream().allMatch(e -> e.kind() == STATE_CHANGED && e.verb().equals("recall")
                && e.state().equals("return") && e.owner().equals(owner)));
        assertEquals(3, engine.count(owner, "swords"));
        assertEquals(4, engine.size(owner));
        assertEquals("idle", engine.snapshots(owner, "orbs").getFirst().state());
        assertTrue(engine.snapshots(other, "swords").stream().allMatch(o -> o.state().equals("hover")));
    }

    @Test void capacityIsAtomicAndCountsActualInstancesAcrossGroups() {
        engine = new ObjectEngine(14, 12, seen::add);
        assertTrue(engine.spawn(owner, swords, 12));
        assertFalse(engine.spawn(owner, swords, 1));
        assertFalse(engine.spawn(other, swords, 3));
        assertFalse(engine.spawn(other, swords, Integer.MAX_VALUE));
        assertFalse(engine.spawn(other, swords, 0));
        assertEquals(12, seen.size());
        assertTrue(engine.spawn(other, swords, 2));
        engine.detach(owner);
        assertTrue(engine.canSpawn(owner, 12));
        assertTrue(engine.spawn(owner, swords, 12));
        assertEquals(15L, engine.snapshots(owner, "swords").getFirst().objectId());
        assertEquals(14, engine.size());
    }

    @Test void snapshotIsolationIncludesCapturedVariablesAndEachInstancesPrivateData() {
        var variables = new Variables();
        var power = Variables.Key.parse("var.cast.power");
        var hits = Variables.Key.parse("var.object.hits");
        variables.set(power, 8);
        assertTrue(engine.spawn(owner, swords, 2, variables));
        variables.set(power, 99);
        var before = engine.snapshots(owner, "swords");
        assertTrue(engine.add(owner, 1, hits, 3));
        assertFalse(engine.add(other, 1, hits, 99));
        assertFalse(engine.add(owner, 1, power, 99));
        assertFalse(engine.add(owner, 1, Variables.Key.parse("var.owner.hits"), 1));
        assertTrue(before.getFirst().objectValues().isEmpty());
        var after = engine.snapshots(owner, "swords");
        assertEquals(8d, after.getFirst().values().get("power"));
        assertEquals(3d, after.getFirst().objectValues().get("hits"));
        assertTrue(after.getLast().objectValues().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> after.getFirst().objectValues().clear());
        assertThrows(UnsupportedOperationException.class, after::clear);
        engine.detach(owner);
        assertFalse(engine.add(owner, 1, hits, 1));
    }

    @Test void oldAndNewDefinitionsCoexistAndExpireAtTheSameDeadlineInIdOrder() {
        var verbs = new HashMap<>(swords.verbs());
        engine.spawn(owner, new ObjectSpec("swords", 4, "hover", verbs), 1);
        verbs.clear();
        engine.tick();
        engine.spawn(other, new ObjectSpec("swords", 3, "idle", verbs), 1);
        engine.spawn(owner, new ObjectSpec("swords", 3, "idle", verbs), 1);
        assertEquals(1, engine.command(owner, "swords", "recall"));
        var latest = engine.snapshots(owner, "swords").getLast();
        assertEquals(1, latest.createdTick());
        assertEquals(4, latest.expiresTick());
        assertEquals("idle", latest.state());
        seen.clear();
        engine.tick();
        engine.tick();
        assertEquals(3, engine.size());
        engine.tick();
        engine.close();
        assertEquals(0, engine.size());
        assertEquals(List.of(1L, 2L, 3L), seen.stream().map(ObjectEvent::objectId).toList());
        assertTrue(seen.stream().allMatch(e -> e.kind() == EXPIRED && e.tick() == 4));
    }

    @Test void reentrantCleanupCannotResurrectInstancesOrNotifyTwice() {
        engine = new ObjectEngine(6, 3, e -> {
            seen.add(e);
            if (e.kind() == STATE_CHANGED) {
                engine.tick();
                assertFalse(engine.spawn(other, swords, 1));
                assertEquals(0, engine.command(other, "swords", "recall"));
                engine.detach(owner);
            } else if (e.kind() == DISSOLVED) {
                engine.close();
            }
        });
        engine.spawn(owner, swords, 3);
        engine.spawn(other, swords, 2);
        seen.clear();
        assertEquals(3, engine.command(owner, "swords", "recall"));
        engine.close();
        engine.detach(other);
        assertEquals(0, engine.currentTick());
        assertEquals(0, engine.size());
        assertFalse(engine.canSpawn(owner, 1));
        assertEquals(List.of(1L, 2L, 3L, 1L, 2L, 3L, 4L, 5L), seen.stream().map(ObjectEvent::objectId).toList());
        assertEquals(5, seen.stream().filter(e -> e.kind() == DISSOLVED).count());
    }

    @Test void invalidInputCannotLeakCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new ObjectSpec("x", 0, "idle", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ObjectSpec("x", 72001, "idle", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ObjectSpec("x", 3, "idle", Map.of("bad key", "x")));
        var verbs = new HashMap<String, String>();
        for (int i = 0; i < 33; i++) verbs.put("v" + i, "idle");
        assertThrows(IllegalArgumentException.class, () -> new ObjectSpec("x", 1, "idle", verbs));
        assertThrows(IllegalArgumentException.class, () -> engine.spawn(owner, swords, 1, Map.of("x", Double.NaN)));
        assertEquals(0, engine.size());
        assertTrue(seen.isEmpty());
    }
}
