package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.paper.api.TickstageSkillApi.Result;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;

/** One service selection for input, HUD, combat feedback and effects. */
final class LinkBridge implements Listener {
    private static final String API = "dev.tickstage.link.api.TickstageLinkApi";
    private final Context context;
    private final PaperEffects effects;
    private Adapter link;

    record Context(Plugin plugin, SkillEngine engine, PaperSkillService service,
                   Function<Player, List<Skill>> loadout, BiFunction<Player, Skill, Result> cast) {}

    interface Numbers {
        void damage(LivingEntity target, DamageRequest request, DamageResult result, double absorbed);
        void heal(LivingEntity target, double amount);
    }

    interface Adapter extends Listener {
        Object provider();
        Numbers numbers();
        Runnable play(String id,dev.tickstage.skill.core.CastHandle handle,java.util.UUID target);
        LinkVfxBridge vfx();
        boolean active(Player player);
        void sync(Player player, boolean force);
        void clear(Player player);
        void transition(dev.tickstage.skill.core.CastStatus event);
    }

    LinkBridge(Context context, PaperEffects effects) {
        this.context = context;
        this.effects = effects;
        var server = context.plugin.getServer();
        server.getPluginManager().registerEvents(this, context.plugin);
        for (var type : server.getServicesManager().getKnownServices()) select(type);
    }

    @EventHandler public void registered(ServiceRegisterEvent event) { select(event.getProvider().getService()); }
    @EventHandler public void removed(ServiceUnregisterEvent event) { select(event.getProvider().getService()); }

    private void select(Class<?> type) {
        if (!type.getName().equals(API)) return;
        var server = context.plugin.getServer();
        var provider = server.getServicesManager().load(type);
        if (link != null && link.provider() == provider) return;
        detach();
        if (provider == null) return;
        try {
            link = TypedLinkSkillAdapter.bind(provider, context);
            server.getPluginManager().registerEvents(link, context.plugin);
            effects.attachLink(link.vfx());
            refresh(true);
            context.plugin.getLogger().info("TickstageLink skill HUD, input, VFX and combat numbers enabled");
        } catch (RuntimeException | LinkageError failure) {
            detach();
            context.plugin.getLogger().warning("TickstageLink unavailable: " + failure);
        }
    }

    Runnable play(String id,dev.tickstage.skill.core.CastHandle handle,java.util.UUID target) {
        return link==null ? null : link.play(id,handle,target);
    }

    void transition(dev.tickstage.skill.core.CastStatus event) { if (link != null) link.transition(event); }
    Numbers numbers() { return link == null ? null : link.numbers(); }
    boolean active(Player player) { return link != null && link.active(player); }
    void sync(Player player, boolean force) { if (link != null) link.sync(player, force); }
    void clear(Player player) { if (link != null) link.clear(player); }
    void refresh(boolean force) {
        if (link != null) for (var player : context.plugin.getServer().getOnlinePlayers()) link.sync(player, force);
    }

    private void detach() {
        if (link == null) return;
        HandlerList.unregisterAll(link);
        context.plugin.getServer().getOnlinePlayers().forEach(link::clear);
        effects.attachLink(LinkVfxBridge.NONE);
        link = null;
    }

    void close() {
        HandlerList.unregisterAll(this);
        detach();
    }
}
