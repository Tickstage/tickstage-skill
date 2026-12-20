package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Husk;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.bukkit.event.entity.EntityRemoveEvent.Cause.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorRemovalListenerTest {
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    @Test void ignoresPlayersDisplaysAndAlreadyHandledDeathsBeforeReadingAnId() {
        var listener = new ActorRemovalListener(id -> fail("Unexpected removal " + id), id -> fail("Unexpected detach " + id));
        InvocationHandler unexpected = (p, method, args) -> fail(method.toString());
        for (var type : List.of(Player.class, ItemDisplay.class, Projectile.class)) {
            Entity entity = proxy(type, unexpected);
            listener.removed(new EntityRemoveEvent(entity, PLUGIN));
        }
        for (var cause : List.of(DEATH, PLAYER_QUIT)) {
            listener.removed(new EntityRemoveEvent(proxy(Husk.class, unexpected), cause));
        }
    }

    @Test void permanentRemovalForgetsNonRegeneratingResourcesCooldownsAndPendingCasts() {
        var world = proxy(CombatWorld.class, (p, method, args) -> {
            if (method.isDefault()) return InvocationHandler.invokeDefault(p, method, args);
            if (method.getName().equals("active")) return true;
            return fail(method.toString());
        });
        var pool = new ResourcePool(Map.of("mana", new ResourceDefinition(50, 25, 0)));
        var skill = new Skill("test", "Test", 8, new Skill.Preparation(0, true, null, null), 100,
                List.of(new Action.Delay(10), new Action.Fx("spark")), Map.of("mana", 5d), Skill.Target.SELF, 0, 1);
        try (var engine = new SkillEngine(world, pool)) {
            var listener = new ActorRemovalListener(engine::forget, engine::detach);
            for (var cause : List.of(PLUGIN, DESPAWN, OUT_OF_WORLD, TRANSFORMATION, DISCARD, EXPLODE)) {
                var id = UUID.randomUUID();
                var mob = proxy(Husk.class, (p, method, args) -> {
                    assertEquals("getUniqueId", method.getName());
                    return id;
                });
                assertEquals(CastResult.ACCEPTED, engine.cast(id, null, skill));
                listener.removed(new EntityRemoveEvent(mob, UNLOAD));
                assertEquals(20, engine.balance(id, "mana"));
                assertEquals(100, engine.cooldownRemaining(id, "test"));
                assertEquals(0, engine.activeCasts());
                assertEquals(0, engine.pendingTasks());
                listener.removed(new EntityRemoveEvent(mob, cause));
                assertEquals(25, engine.balance(id, "mana"));
                assertEquals(0, engine.cooldownRemaining(id, "test"));
                assertEquals(0, engine.activeCasts());
                assertEquals(0, engine.pendingTasks());
            }
        }
    }
}
