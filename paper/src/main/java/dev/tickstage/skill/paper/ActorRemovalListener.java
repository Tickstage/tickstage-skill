package dev.tickstage.skill.paper;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;

import java.util.UUID;
import java.util.function.Consumer;

/** Release non-player accounts on permanent removal, not a temporary absence from the world. */
final class ActorRemovalListener implements Listener {
    private final Consumer<UUID> forget, detach;

    ActorRemovalListener(Consumer<UUID> forget, Consumer<UUID> detach) {
        this.detach = detach;
        this.forget = forget;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void removed(EntityRemoveEvent event) {
        // This also runs inside display removal callbacks. Never enter the engine for those.
        if (!(event.getEntity() instanceof LivingEntity actor) || actor instanceof Player) return;
        switch (event.getCause()) {
            // Death is handled by EntityDeathEvent. Dimension transfer is not a destruction event.
            case DEATH, PLAYER_QUIT -> { }
            case UNLOAD -> detach.accept(actor.getUniqueId());
            case DESPAWN, PLUGIN, TRANSFORMATION, OUT_OF_WORLD, DISCARD, EXPLODE,
                    ENTER_BLOCK, DROP, HIT, MERGE, PICKUP -> forget.accept(actor.getUniqueId());
        }
    }
}
