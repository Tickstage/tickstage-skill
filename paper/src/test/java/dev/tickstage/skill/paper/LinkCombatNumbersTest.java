package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LinkCombatNumbersTest {
    private String style(String skill, String type, boolean critical) {
        return LinkCombatNumbers.style(new DamageRequest(UUID.randomUUID(), UUID.randomUUID(),
                skill, 12, type, 1, 2, false, critical));
    }

    @Test void honorsCritRollAndElementBeforeGenericMagic() {
        assertEquals("CRIT", style("solar", "magic", true));
        assertEquals("CRIT", style("heavy_swing", "physical", false));
        assertEquals("FIRE", style("solar", "magic", false));
        assertEquals("FROST", style("shard", "cold", false));
        assertEquals("ARCANE", style("void", "physical", false));
        assertEquals("PHYSICAL", style("slice", "physical", false));
        assertEquals("FROST", style("frozen:icebolt", "magic", false));
    }

    @Test void formatsOnlyActualDeltas() {
        assertEquals("128!", LinkCombatNumbers.text("CRIT", 128));
        assertEquals("+4.5", LinkCombatNumbers.text("HEAL", 4.500001));
        assertEquals("-2", LinkCombatNumbers.text("SHIELD", 2));
        assertEquals("", LinkCombatNumbers.text("HEAL", 0));
        assertEquals("", LinkCombatNumbers.text("PHYSICAL", Double.NaN));
        assertNull(LinkCombatNumbers.bind(Object.class, new Object()));
    }
}
