package dev.tickstage.skill.paper;

import dev.tickstage.link.api.SkillBarSpec;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LinkBridgeTest {
    @Test void cooldownAndPredictionUseTheTypedSlotContract() {
        var slot = new SkillLoadout.Slot("ice", "Ice", 30, 110, "5 MP", false, true);
        assertEquals(new SkillBarSpec.Slot(1, "ice", "Ice", "Z", 'Z', 0xffffb44f,
                10, 30, 0, 1, "5 MP", false, true, 40),
                TypedLinkSkillAdapter.slotSpec(slot, 1, 100, true));
        var ready = TypedLinkSkillAdapter.slotSpec(slot, 1, 120, false);
        assertEquals(1, ready.charges());
        assertFalse(ready.predictionEnabled());
    }

    @Test void losingLinkCancelsTheOldDecalAndRestoresVanillaEffects() {
        var cancelled = new AtomicInteger();
        var effects = LinkVfxBridge.NONE;
        assertNull(effects.reconcile(cancelled::incrementAndGet, null, null, null, true, 60, 4, -1));
        assertEquals(1, cancelled.get());
        assertFalse(effects.burst(null, null, 0, 0, 1, 10));
    }
}
