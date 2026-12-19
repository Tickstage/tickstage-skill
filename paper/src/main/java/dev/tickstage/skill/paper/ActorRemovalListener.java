package dev.tickstage.skill.paper;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;

import java.util.UUID;
import java.util.function.Consumer;

final class ActorRemovalListener implements Listener {
    private final Consumer<UUID> forget, detach;

    ActorRemovalListener(Consumer<UUID> forget, Consumer<UUID> detach) {
        this.detach = detach;
        this.forget = forget;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void removed(EntityRemoveEvent event) {
        if (!(event.getEntity() instanceof LivingEntity actor) || actor instanceof Player) return;
        switch (event.getCause()) {
            case DEATH, PLAYER_QUIT -> { }
            case UNLOAD -> detach.accept(actor.getUniqueId());
            case DESPAWN, PLUGIN, TRANSFORMATION, OUT_OF_WORLD, DISCARD, EXPLODE,
                    ENTER_BLOCK, DROP, HIT, MERGE, PICKUP -> forget.accept(actor.getUniqueId());
        }
    }
}
