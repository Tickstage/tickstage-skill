package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.tickstage.skill.compiler.BindingCompiler.Trigger.*;
import static org.bukkit.event.Event.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class SkillInputListenerTest {
    private final SkillInputListener listener = new SkillInputListener(() -> InputBindings.EMPTY, p -> fail(), (p, b, s) -> fail());
    private final UUID player = UUID.randomUUID();

    @Test void materialSnapshotLoadsWithoutServerAndDefaultConfigurationIsEmpty(@TempDir Path dir) throws Exception {
        var skills = Set.of("arc");
        var items = Set.of("STICK");
        var defaults = getClass().getResource("/bindings.yml");
        assertNotNull(defaults);
        assertEquals(0, InputBindings.load(Path.of(defaults.toURI()), skills, items).size());
        Path config = Files.writeString(dir.resolve("bindings.yml"),
                "- {trigger: swap_hand, material: STICK, skill: arc}");
        var bindings = InputBindings.load(config, skills, items);
        assertEquals(new Binding("arc", false), bindings.lookup(SWAP_HAND, "STICK"));
        assertNull(bindings.lookup(LEFT_CLICK, "STICK"));
        assertNull(bindings.lookup(SWAP_HAND, "BLAZE_ROD"));
        assertThrows(IllegalArgumentException.class, () -> InputBindings.load(config, Set.of(), items));
        assertThrows(IllegalArgumentException.class, () -> InputBindings.load(config, skills, Set.of()));
        assertThrows(IOException.class, () -> InputBindings.load(dir.resolve("missing.yml"), skills, items));
    }

    @Test void classBindingTakesPriorityAndOnlyMissingKeysUseSharedFallback() {
        var keys = new dev.tickstage.skill.compiler.BindingCompiler().compileOffline("inputs", """
                - {trigger: right_click, material: iron_sword, class: ember, skill: flame}
                - {trigger: right_click, material: iron_sword, class: frost, skill: ice}
                - {trigger: right_click, material: iron_sword, skill: basic}
                - {trigger: swap_hand, material: iron_sword, class: ember, action: release}
                """, Set.of("flame", "ice", "basic"), Set.of());
        var inputs = new InputBindings(keys);
        assertTrue(inputs.hasInput(SWAP_HAND, "IRON_SWORD"));
        assertFalse(inputs.hasInput(LEFT_CLICK, "IRON_SWORD"));
        assertEquals("flame", inputs.lookup(RIGHT_CLICK, "IRON_SWORD", "ember").skill());
        assertEquals("ice", inputs.lookup(RIGHT_CLICK, "IRON_SWORD", "frost").skill());
        assertEquals("basic", inputs.lookup(RIGHT_CLICK, "IRON_SWORD", "unknown").skill());
        assertEquals("basic", inputs.lookup(RIGHT_CLICK, "IRON_SWORD", null).skill());
        assertNull(inputs.lookup(SWAP_HAND, "IRON_SWORD", "frost"));
        assertThrows(IllegalArgumentException.class, () -> new SkillCatalog(java.util.Map.of(), inputs,
                java.util.Map.of(), java.util.Map.of(), java.util.List.of()));
    }

    @Test void airClicksIgnoreAbsentBlockButRespectDeniedItemAndMainHandOnly() {
        var hand = EquipmentSlot.HAND;
        assertEquals(LEFT_CLICK, SkillInputListener.click(hand, Action.LEFT_CLICK_AIR, false, DENY, DEFAULT));
        assertEquals(SNEAK_RIGHT_CLICK, SkillInputListener.click(hand, Action.RIGHT_CLICK_AIR, true, DENY, DEFAULT));
        assertEquals(SNEAK_LEFT_CLICK, SkillInputListener.click(hand, Action.LEFT_CLICK_BLOCK, true, DEFAULT, ALLOW));
        assertEquals(RIGHT_CLICK, SkillInputListener.click(hand, Action.RIGHT_CLICK_BLOCK, false, ALLOW, DEFAULT));
        assertNull(SkillInputListener.click(hand, Action.RIGHT_CLICK_AIR, true, DENY, DENY));
        assertNull(SkillInputListener.click(hand, Action.LEFT_CLICK_BLOCK, true, DENY, DEFAULT));
        assertNull(SkillInputListener.click(hand, Action.RIGHT_CLICK_BLOCK, false, ALLOW, DENY));
        assertNull(SkillInputListener.click(EquipmentSlot.OFF_HAND, Action.RIGHT_CLICK_AIR, false, DENY, ALLOW));
        assertNull(SkillInputListener.click(null, Action.PHYSICAL, false, ALLOW, ALLOW));
    }

    @Test void repeatsOnlyCancelWhenTheOriginalCastWasAcceptedWithCancellationEnabled() {
        var binding = new Binding("arc", true);
        assertFalse(listener.attempt(player, LEFT_CLICK, binding, 1, () -> false));
        assertFalse(listener.attempt(player, LEFT_CLICK, binding, 1, () -> fail("duplicate rejected cast")));
        assertTrue(listener.attempt(player, LEFT_CLICK, binding, 2, () -> true));
        assertTrue(listener.attempt(player, LEFT_CLICK, binding, 2, () -> fail("duplicate accepted cast")));
        assertFalse(listener.attempt(player, LEFT_CLICK, new Binding("other", false), 2, () -> fail("changed item")));
        assertTrue(listener.attempt(player, RIGHT_CLICK, binding, 2, () -> true));
        assertTrue(listener.attempt(UUID.randomUUID(), LEFT_CLICK, binding, 2, () -> true));
        var count = new AtomicInteger();
        assertFalse(listener.attempt(player, SWAP_HAND, new Binding("arc", false), 2, () -> count.incrementAndGet() == 1));
        assertEquals(1, count.get());
    }

    @Test void reservesTheAttemptBeforeCallingTheEngine() {
        var binding = new Binding("arc", true);
        assertTrue(listener.attempt(player, RIGHT_CLICK, binding, 1, () -> {
            assertFalse(listener.attempt(player, RIGHT_CLICK, binding, 1, () -> fail("recursive cast")));
            return true;
        }));
    }
}
