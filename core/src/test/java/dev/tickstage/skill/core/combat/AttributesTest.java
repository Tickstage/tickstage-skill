package dev.tickstage.skill.core.combat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AttributesTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private double base = 10;
    private final Attributes attributes = new Attributes((id, key) -> base);

    @Test void stacksAllAdditionsBeforeMultipliersAndAlwaysReadsLiveBase() {
        var gear = new ArrayList<>(List.of(new Modifier("attack", 3, 2), new Modifier("attack", -1, .5)));
        attributes.replace(actor, "gear", gear);
        gear.clear();
        attributes.replace(actor, "buff", List.of(new Modifier("attack", 4, 3)));
        assertEquals(48, attributes.get(actor, "attack"));
        base = 20;
        assertEquals(78, attributes.get(actor, "attack"));
        assertEquals(20, attributes.get(other, "attack"));
        assertEquals(20, attributes.get(actor, "health"));
    }

    @Test void inspectionReadsTheProviderExactlyOnceAndNeverReusesItsLastResult() {
        var values = new Attributes((id, key) -> base++);
        assertEquals(new Attributes.Reading(10, 0, 1, 10), values.inspect(actor, "attack"));
        values.replace(actor, "buff", List.of(new Modifier("attack", -1, 2)));
        assertEquals(new Attributes.Reading(11, -1, 2, 20), values.inspect(actor, "attack"));
        values.replace(actor, "second", List.of(new Modifier("attack", 1, 1.5)));
        assertEquals(new Attributes.Reading(12, 0, 3, 36), values.inspect(actor, "attack"));
        assertEquals(39, values.get(actor, "attack"));
        assertEquals(14, base);
        base = Double.NaN;
        assertThrows(ArithmeticException.class, () -> values.inspect(actor, "attack"));
    }

    @Test void replacementInvalidatesOldAndNewKeysAndPreservesOtherSources() {
        var boost = new Modifier("attack", 2, 1);
        attributes.replace(actor, "a", List.of(boost));
        attributes.replace(actor, "b", List.of(boost));
        assertEquals(14, attributes.get(actor, "attack"));
        attributes.replace(actor, "a", List.of(new Modifier("health", 0, 0)));
        assertEquals(0, attributes.get(actor, "health"));
        assertEquals(12, attributes.get(actor, "attack"));
        attributes.remove(actor, "a");
        attributes.remove(actor, "a");
        assertEquals(10, attributes.get(actor, "health"));
        attributes.replace(actor, "b", List.of());
        assertEquals(10, attributes.get(actor, "attack"));
    }

    @Test void actorAndGlobalCleanupAreIndependent() {
        for (UUID id : List.of(actor, other))
            attributes.replace(id, "buff", List.of(new Modifier("attack", 1, 1)));
        attributes.clearActor(actor);
        assertEquals(10, attributes.get(actor, "attack"));
        assertEquals(11, attributes.get(other, "attack"));
        attributes.clear();
        assertEquals(10, attributes.get(other, "attack"));
    }

    @Test void badReplacementLeavesPriorValuesUntouched() {
        var boost = new Modifier("attack", 2, 1);
        attributes.replace(actor, "s", List.of(boost));
        assertThrows(NullPointerException.class, () -> attributes.replace(actor, "s", Arrays.asList(boost, null)));
        assertThrows(IllegalArgumentException.class, () -> attributes.replace(actor, " ", List.of(boost)));
        assertEquals(12, attributes.get(actor, "attack"));
        assertThrows(IllegalArgumentException.class, () -> new Modifier("", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Modifier("x", 0, -1));
        assertThrows(IllegalArgumentException.class, () -> new Modifier("x", Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new Modifier("x", 0, Double.POSITIVE_INFINITY));
    }

    @Test void rejectsInvalidBaseAggregateAndResult() {
        base = Double.NaN;
        assertThrows(ArithmeticException.class, () -> attributes.get(actor, "attack"));
        base = 10;
        var huge = new Modifier("attack", 0, Double.MAX_VALUE);
        attributes.replace(actor, "s", List.of(huge, huge));
        assertThrows(ArithmeticException.class, () -> attributes.get(actor, "attack"));
        attributes.replace(actor, "s", List.of(huge));
        assertThrows(ArithmeticException.class, () -> attributes.get(actor, "attack"));
    }
}
