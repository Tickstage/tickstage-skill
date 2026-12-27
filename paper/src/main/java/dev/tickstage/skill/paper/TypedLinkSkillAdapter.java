package dev.tickstage.skill.paper;

import dev.tickstage.link.api.*;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.TickstageSkillApi.Result;
import java.util.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;

final class TypedLinkSkillAdapter implements LinkBridge.Adapter {
    private final TickstageLinkApi api;
    private final LinkUiService ui;
    private final LinkBridge.Context context;
    private final TypedLinkCombatNumbers numbers;
    private final TypedLinkVfx vfx;
    private final Map<UUID, Snapshot> sent = new HashMap<>();
    private boolean warned;

    private record Snapshot(boolean prediction, List<SkillLoadout.Slot> slots) {}

    static LinkBridge.Adapter bind(Object provider, LinkBridge.Context context) {
        return new TypedLinkSkillAdapter((TickstageLinkApi) provider, context);
    }

    private TypedLinkSkillAdapter(TickstageLinkApi api, LinkBridge.Context context) {
        this.context = context;
        this.api = api;
        ui = api.ui();
        numbers = new TypedLinkCombatNumbers(api.overlays());
        vfx = new TypedLinkVfx(api.vfx(), api.camera());
    }

    @Override public Runnable play(String id,dev.tickstage.skill.core.CastHandle handle,UUID target) {
        try {
            var server=context.plugin().getServer();
            var markers=new HashMap<String,Integer>();
            markers.put("release",handle.windupTicks());
            if (handle.hitTick()>=0) markers.put("hit",handle.hitTick());
            else if (handle.animation()==null) markers.put("hit",handle.windupTicks());
            if (handle.endTick()>0) markers.put("end",handle.endTick());
            var run=api.timelines().play(id,server.getEntity(handle.owner()),
                    target==null?null:server.getEntity(target),markers,e->{});
            return run::close;
        } catch (RuntimeException | LinkageError failure) { warn(failure); return null; }
    }

    @Override public TickstageLinkApi provider() { return api; }
    @Override public LinkBridge.Numbers numbers() { return numbers; }
    @Override public LinkVfxBridge vfx() { return vfx; }

    @EventHandler public void changed(LinkPlayerStateEvent event) { sync(event.getPlayer(), true); }

    private boolean capable(Player player) {
        try { return ui.canRenderHud(player); }
        catch (RuntimeException | LinkageError failure) { warn(failure); return false; }
    }

    private void warn(Throwable failure) {
        if (warned) return;
        warned = true;
        context.plugin().getLogger().log(java.util.logging.Level.WARNING, "Link skill HUD unavailable", failure);
    }

    @Override public boolean active(Player player) {
        return sent.containsKey(player.getUniqueId()) && capable(player);
    }

    @Override public void sync(Player player, boolean force) {
        var engine = context.engine();
        UUID id = player.getUniqueId();
        if (!capable(player)) {
            sent.remove(id);
            return;
        }
        try {
            var skills = context.loadout().apply(player);
            if (skills.isEmpty()) {
                clear(player);
                return;
            }
            boolean predict = ui.supportsPrediction(player);
            var slots = skills.stream().map(skill -> SkillLoadout.describe(engine, id, skill)).toList();
            var snapshot = new Snapshot(predict, slots);
            var previous = sent.get(id);
            if (!force && snapshot.equals(previous)) return;
            var bar = new ArrayList<SkillBarSpec.Slot>();
            // Replacing bindings closes the client remap screen. Cooldowns only change the bar.
            boolean updateKeys = force || previous == null || !bindings(previous).equals(bindings(snapshot));
            var keys = new ArrayList<KeybindSpec>();
            for (int i = 0; i < slots.size(); i++) {
                var slot = slots.get(i);
                bar.add(slotSpec(slot, i, engine.currentTick(), predict));
                // M6a matches remaps to slots by exact skill ID, including predicted slots.
                if (updateKeys)
                    keys.add(new KeybindSpec(slot.id(), slot.label(),
                            SkillLoadout.KEYS.charAt(i), slot.charge()));
            }
            if ((!updateKeys || ui.syncKeybinds(player, keys)) && ui.syncSkillBar(player, new SkillBarSpec(true, bar)))
                sent.put(id, snapshot);
            else clear(player);
        } catch (RuntimeException | LinkageError failure) {
            clear(player);
            warn(failure);
        }
    }

    static SkillBarSpec.Slot slotSpec(SkillLoadout.Slot slot, int index, long now, boolean predict) {
        int remaining = slot.remaining(now);
        char key = SkillLoadout.KEYS.charAt(index);
        return new SkillBarSpec.Slot(index, slot.id(), slot.label(), String.valueOf(key), key, slot.color(index),
                remaining, slot.total(), remaining == 0 ? 1 : 0, 1, slot.hint(), slot.available(), predict, 40);
    }

    private record Key(String id, String label, boolean charge) {}

    private static List<Key> bindings(Snapshot bar) {
        return bar.slots.stream().map(s -> new Key(s.id(), s.label(), s.charge())).toList();
    }

    @EventHandler public void onKey(LinkKeybindEvent event) {
        try { key(event); }
        catch (RuntimeException | LinkageError failure) { warn(failure); }
    }

    private void key(LinkKeybindEvent event) {
        var engine = context.engine();
        Player player = event.getPlayer();
        if (!active(player)) return;
        String id = event.keybindId();
        boolean press = event.phase() == KeyPhase.PRESS;
        if (press && ui.supportsPrediction(player)) return;
        for (var skill : context.loadout().apply(player)) {
            if (!skill.id().equals(id)) continue;
            if (press) context.cast().apply(player, skill);
            else if (skill.charge() != null && engine.preparing(player.getUniqueId(), skill.id()))
                context.service().release(player.getUniqueId());
            else return;
            sync(player, false);
            return;
        }
    }

    @EventHandler public void onRequest(LinkSkillCastRequestEvent event) {
        try { request(event); }
        catch (RuntimeException | LinkageError failure) { warn(failure); }
    }

    private void request(LinkSkillCastRequestEvent event) {
        var engine = context.engine();
        Player player = event.getPlayer();
        if (!ui.supportsPrediction(player)) return;
        int seq = event.castSeq();
        int index = event.slotIndex();
        String id = event.skillId();
        var previous = sent.get(player.getUniqueId());
        if (previous == null || index < 0 || index >= previous.slots.size()
                || !previous.slots.get(index).id().equals(id)) return;
        var skills = context.loadout().apply(player);
        Skill skill = index < skills.size() && skills.get(index).id().equals(id) ? skills.get(index) : null;
        Result result = skill == null ? Result.NOT_AUTHORIZED : context.cast().apply(player, skill);
        int remaining = (int) engine.cooldownRemaining(player.getUniqueId(), id);
        if (result == Result.ACCEPTED)
            ui.confirmCast(player, seq, remaining > 0 ? remaining : skill.cooldownTicks(), skill.windupTicks());
        else ui.rejectCast(player, seq, reason(result), remaining);
        sync(player, false);
    }

    private static String reason(Result result) {
        return switch (result) {
            case COOLDOWN -> "技能冷却中";
            case INSUFFICIENT_RESOURCE -> "施法资源不足";
            case RESOURCE_ERROR, RESOURCE_UNAVAILABLE -> "资源服务不可用";
            case CONTROLLED -> "沉默或眩晕中";
            case BUSY -> "正在施法";
            case RECOVERING -> "动作后摇中";
            case INVALID_TARGET -> "目标无效或超出范围";
            case NOT_AUTHORIZED, UNKNOWN_SKILL -> "技能未解锁或无权限";
            default -> "当前无法施放";
        };
    }

    @Override public void clear(Player player) {
        var previous = sent.remove(player.getUniqueId());
        if (previous == null) return;
        try {
            ui.clearSkillBar(player);
            ui.syncKeybinds(player, List.of());
        } catch (RuntimeException | LinkageError failure) { warn(failure); }
    }
}
