package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.link.api.DamageNumberSpec.Style;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LinkCombatNumbersTest {
    private Style style(String skill, String type, boolean critical) {
        return TypedLinkCombatNumbers.style(new DamageRequest(UUID.randomUUID(), UUID.randomUUID(),
                skill, 12, type, 1, 2, false, critical));
    }

    @Test void honorsCritRollAndElementBeforeGenericMagic() {
        assertEquals(Style.CRIT, style("solar", "magic", true));
        assertEquals(Style.CRIT, style("heavy_swing", "physical", false));
        assertEquals(Style.FIRE, style("solar", "magic", false));
        assertEquals(Style.FROST, style("shard", "cold", false));
        assertEquals(Style.ARCANE, style("void", "physical", false));
        assertEquals(Style.PHYSICAL, style("slice", "physical", false));
        assertEquals(Style.FROST, style("frozen:icebolt", "magic", false));
    }

    @Test void formatsOnlyActualDeltas() {
        assertEquals("128!", TypedLinkCombatNumbers.text(Style.CRIT, 128));
        assertEquals("+4.5", TypedLinkCombatNumbers.text(Style.HEAL, 4.500001));
        assertEquals("-2", TypedLinkCombatNumbers.text(Style.SHIELD, 2));
        assertEquals("", TypedLinkCombatNumbers.text(Style.HEAL, 0));
        assertEquals("", TypedLinkCombatNumbers.text(Style.PHYSICAL, Double.NaN));
        assertEquals("<0.001!", TypedLinkCombatNumbers.text(Style.CRIT, .0001));
    }
}
