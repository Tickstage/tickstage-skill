package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.control.Control;
import io.papermc.paper.event.entity.EntityMoveEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.IntSupplier;

/** Main-thread vanilla input restrictions. Skill casts and forced motion are handled by the engine. */
final class ControlListener implements Listener, AutoCloseable {
    private final BiPredicate<UUID, Control> controlled;
    private final IntSupplier movementControls;
    private final MobMoves mobMoves = new MobMoves();
    private boolean listening, closed;

    ControlListener(SkillEngine engine) {
        this(engine::controlled, engine::movementControls);
    }

    ControlListener(BiPredicate<UUID, Control> controlled, IntSupplier movementControls) {
        this.controlled = controlled;
        this.movementControls = movementControls;
    }

    /** Paper can skip constructing EntityMoveEvent when no listeners are registered. */
    void sync(Plugin plugin) {
        if (closed || listening == (movementControls.getAsInt() > 0)) return;
        if (listening) EntityMoveEvent.getHandlerList().unregister(mobMoves);
        else plugin.getServer().getPluginManager().registerEvents(mobMoves, plugin);
        listening = !listening;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        HandlerList.unregisterAll(this);
        if (listening) EntityMoveEvent.getHandlerList().unregister(mobMoves);
        listening = false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent || movementControls.getAsInt() == 0) return;
        Location to = restrict(event.getPlayer().getUniqueId(), event.getFrom(), event.getTo());
        if (to != null) event.setTo(to);
    }

    private final class MobMoves implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void move(EntityMoveEvent event) {
            if (event.getEntity() instanceof Player) return;
            Location to = restrict(event.getEntity().getUniqueId(), event.getFrom(), event.getTo());
            if (to != null) event.setTo(to);
        }
    }

    /** Return null to leave the original destination untouched. Keep falling, jumping and looking. */
    Location restrict(UUID actor, Location from, Location to) {
        if (closed || to == null || (from.getX() == to.getX() && from.getZ() == to.getZ())) return null;
        if (!controlled.test(actor, Control.ROOT) && !controlled.test(actor, Control.STUN)) return null;
        if (from.getWorld() != to.getWorld()) return null;
        var result = to.clone();
        result.setX(from.getX());
        result.setZ(from.getZ());
        return result;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void attack(PrePlayerAttackEntityEvent event) {
        if (event.willAttack() && blocksAttack(event.getPlayer().getUniqueId(), DamageCause.ENTITY_ATTACK,
                PaperCombatWorld.skillDamageActive())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof LivingEntity attacker
                && blocksAttack(attacker.getUniqueId(), event.getCause(), PaperCombatWorld.skillDamageActive()))
            event.setCancelled(true);
    }

    boolean blocksAttack(UUID actor, DamageCause cause, boolean skillDamage) {
        return !closed && !skillDamage && (cause == DamageCause.ENTITY_ATTACK || cause == DamageCause.ENTITY_SWEEP_ATTACK)
                && controlled.test(actor, Control.STUN);
    }
}
