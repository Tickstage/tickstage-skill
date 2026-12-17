package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Trigger;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class SkillInputListener implements Listener {
    private final Supplier<InputBindings> bindings;
    interface Activation {
        boolean cast(Player player, Binding binding, ClassSessions.Session session);
    }
    private final Activation cast;
    private final Function<Player, ClassSessions.Session> select;
    private final Map<Attempt, Outcome> attempts = new HashMap<>();
    private int lastTick;

    private record Attempt(UUID player, Trigger trigger) {}
    private record Outcome(Binding binding, boolean cancelled) {}

    SkillInputListener(Supplier<InputBindings> bindings, Function<Player, ClassSessions.Session> select, Activation cast) {
        this.select = select;
        this.bindings = bindings;
        this.cast = cast;
    }

    // Air clicks start with DENY for the nonexistent block. Check both decisions explicitly.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent event) {
        if (bindings.get().size() == 0 || !event.hasItem()) return;
        Player player = event.getPlayer();
        Trigger trigger = click(event.getHand(), event.getAction(), player.isSneaking(),
                event.useInteractedBlock(), event.useItemInHand());
        if (trigger != null && handle(player, trigger, event.getMaterial().name())) event.setCancelled(true);
    }

    static Trigger click(EquipmentSlot hand, Action action, boolean sneak, Event.Result block, Event.Result item) {
        if (hand != EquipmentSlot.HAND || item == Event.Result.DENY) return null;
        if ((action == Action.RIGHT_CLICK_BLOCK || action == Action.LEFT_CLICK_BLOCK) && block == Event.Result.DENY)
            return null;
        return switch (action) {
            case RIGHT_CLICK_AIR, RIGHT_CLICK_BLOCK -> sneak ? Trigger.SNEAK_RIGHT_CLICK : Trigger.RIGHT_CLICK;
            case LEFT_CLICK_AIR, LEFT_CLICK_BLOCK -> sneak ? Trigger.SNEAK_LEFT_CLICK : Trigger.LEFT_CLICK;
            default -> null;
        };
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void swap(PlayerSwapHandItemsEvent event) {
        if (bindings.get().size() == 0 || event.isCancelled()) return;
        Player player = event.getPlayer();
        var material = player.getInventory().getItemInMainHand().getType();
        if (handle(player, Trigger.SWAP_HAND, material.name())) event.setCancelled(true);
    }

    private boolean handle(Player player, Trigger trigger, String material) {
        var inputs = bindings.get();
        if (!inputs.hasInput(trigger, material) || !player.hasPermission("tickstage.skill.use")) return false;
        var session = select.apply(player);
        if (session == null) return false;
        Binding binding = inputs.lookup(trigger, material, session.id());
        if (binding == null) return false;
        return attempt(player.getUniqueId(), trigger, binding, player.getServer().getCurrentTick(),
                () -> cast.cast(player, binding, session));
    }

    boolean attempt(UUID player, Trigger trigger, Binding binding, int tick, BooleanSupplier release) {
        if (tick != lastTick) {
            attempts.clear();
            lastTick = tick;
        }
        var key = new Attempt(player, trigger);
        // Reserve before casting in case a skill callback triggers another interaction.
        Outcome previous = attempts.putIfAbsent(key, new Outcome(binding, false));
        if (previous != null) return previous.cancelled && previous.binding.equals(binding);
        boolean cancel = release.getAsBoolean() && binding.cancel();
        if (cancel) attempts.put(key, new Outcome(binding, true));
        return cancel;
    }
}
