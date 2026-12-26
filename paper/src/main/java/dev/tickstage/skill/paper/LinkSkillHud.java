package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.paper.api.TickstageSkillApi.Result;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Optional HUD service. Never resolve a Link class through the skill plugin's class loader. */
final class LinkSkillHud implements Listener {
    private static final String API = "dev.tickstage.link.api.TickstageLinkApi";
    private final Plugin plugin;
    private final SkillEngine engine;
    private final PaperSkillService service;
    private final Function<Player, List<Skill>> loadout;
    private final BiFunction<Player, Skill, Result> cast;
    private final Listener inputs = new Listener() {};
    private final Map<UUID, Snapshot> sent = new HashMap<>();
    private Binding link;
    private LinkCombatNumbers numbers;
    private boolean warned;

    private record Snapshot(boolean prediction, List<SkillLoadout.Slot> slots) {}

    LinkSkillHud(Plugin plugin, SkillEngine engine, PaperSkillService service, Function<Player, List<Skill>> loadout,
                 BiFunction<Player, Skill, Result> cast) {
        this.plugin = plugin;
        this.engine = engine;
        this.service = service;
        this.loadout = loadout;
        this.cast = cast;
        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        var services = server.getServicesManager();
        for (var type : services.getKnownServices())
            if (type.getName().equals(API)) bind(type, services.load(type));
    }

    @EventHandler public void registered(ServiceRegisterEvent event) {
        var entry = event.getProvider();
        if (entry.getService().getName().equals(API)) bind(entry.getService(), entry.getProvider());
    }

    @EventHandler public void removed(ServiceUnregisterEvent event) {
        if (link != null && link.api == event.getProvider().getProvider()) close();
    }

    private void bind(Class<?> type, Object api) {
        if (api == null || link != null && link.api == api) return;
        close();
        try {
            numbers = LinkCombatNumbers.bind(type, api);
            link = new Binding(type, api);
            listen(link.state, player -> sync(player.getPlayer(), true));
            listen(link.request, this::request);
            listen(link.key, this::key);
            refresh(true);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            close();
            warn(failure);
        }
    }

    private interface Handler { void handle(PlayerEvent event) throws ReflectiveOperationException; }

    private void listen(Class<? extends PlayerEvent> type, Handler handler) {
        plugin.getServer().getPluginManager().registerEvent(type, inputs, EventPriority.NORMAL, (listener, event) -> {
            try { handler.handle(type.cast(event)); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { warn(failure); }
        }, plugin);
    }

    private void warn(Throwable failure) {
        if (warned) return;
        warned = true;
        plugin.getLogger().log(java.util.logging.Level.WARNING, "Link skill HUD unavailable", failure);
    }

    LinkCombatNumbers numbers() { return numbers; }

    boolean active(Player player) {
        return link != null && sent.containsKey(player.getUniqueId()) && link.capable(player);
    }

    void refresh(boolean force) {
        if (link != null) for (Player player : plugin.getServer().getOnlinePlayers()) sync(player, force);
    }

    void sync(Player player, boolean force) {
        if (link == null) return;
        UUID id = player.getUniqueId();
        if (!link.capable(player)) {
            sent.remove(id);
            return;
        }
        try {
            var skills = loadout.apply(player);
            if (skills.isEmpty()) {
                clear(player);
                return;
            }
            boolean predict = link.predicts(player);
            var slots = skills.stream().map(skill -> SkillLoadout.describe(engine, id, skill)).toList();
            var snapshot = new Snapshot(predict, slots);
            var previous = sent.get(id);
            if (!force && snapshot.equals(previous)) return;
            var bar = new ArrayList<>();
            // Replacing bindings closes the client remap screen. Cooldowns only change the bar.
            boolean updateKeys = force || previous == null || !bindings(previous).equals(bindings(snapshot));
            var keys = new ArrayList<>();
            for (int i = 0; i < slots.size(); i++) {
                var slot = slots.get(i);
                bar.add(link.slot.newInstance(slot.fields(i, engine.currentTick(), predict)));
                // M6a matches remaps to slots by exact skill ID, including predicted slots.
                if (updateKeys)
                    keys.add(link.keybind.newInstance(slot.id(), slot.label(),
                            (int) SkillLoadout.KEYS.charAt(i), slot.charge()));
            }
            if (link.send(player, bar, keys))
                sent.put(id, snapshot);
            else clear(player);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            clear(player);
            warn(failure);
        }
    }

    private record Key(String id, String label, boolean charge) {}

    private static List<Key> bindings(Snapshot bar) {
        return bar.slots.stream().map(s -> new Key(s.id(), s.label(), s.charge())).toList();
    }

    private void key(PlayerEvent event) throws ReflectiveOperationException {
        Player player = event.getPlayer();
        if (!active(player)) return;
        String id = (String) link.keyId.invoke(event);
        boolean press = link.phase.invoke(event).toString().equals("PRESS");
        if (press && link.predicts(player)) return;
        for (var skill : loadout.apply(player)) {
            if (!skill.id().equals(id)) continue;
            if (press) cast.apply(player, skill);
            else if (skill.charge() != null && engine.preparing(player.getUniqueId(), skill.id()))
                service.release(player.getUniqueId());
            else return;
            sync(player, false);
            return;
        }
    }

    private void request(PlayerEvent event) throws ReflectiveOperationException {
        Player player = event.getPlayer();
        if (!link.predicts(player)) return;
        int seq = (int) link.sequence.invoke(event);
        int index = (int) link.index.invoke(event);
        String id = (String) link.skillId.invoke(event);
        var previous = sent.get(player.getUniqueId());
        if (previous == null || index < 0 || index >= previous.slots.size()
                || !previous.slots.get(index).id().equals(id)) return;
        var skills = loadout.apply(player);
        Skill skill = index < skills.size() && skills.get(index).id().equals(id) ? skills.get(index) : null;
        Result result = skill == null ? Result.NOT_AUTHORIZED : cast.apply(player, skill);
        int remaining = (int) engine.cooldownRemaining(player.getUniqueId(), id);
        if (result == Result.ACCEPTED)
            link.confirm.invoke(link.ui, player, seq, remaining > 0 ? remaining : skill.cooldownTicks(), skill.windupTicks());
        else link.reject.invoke(link.ui, player, seq, reason(result), remaining);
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

    void clear(Player player) {
        var previous = sent.remove(player.getUniqueId());
        if (link == null || previous == null) return;
        try {
            link.clear.invoke(link.ui, player);
            link.keys.invoke(link.ui, player, List.of());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { warn(failure); }
    }

    void close() {
        HandlerList.unregisterAll(inputs);
        if (link != null) plugin.getServer().getOnlinePlayers().forEach(this::clear);
        sent.clear();
        numbers = null;
        link = null;
    }

    private static final class Binding {
        final Object api, ui;
        final Method hud, prediction, sync, clear, keys, confirm, reject, sequence, skillId, index, keyId, phase;
        final Constructor<?> bar, slot, keybind;
        final Class<? extends PlayerEvent> state, request, key;

        Binding(Class<?> type, Object api) throws ReflectiveOperationException {
            this.api = api;
            var service = type.getMethod("ui");
            ui = service.invoke(api);
            var contract = service.getReturnType();
            var loader = type.getClassLoader();
            String prefix = type.getPackageName() + ".";
            bar = loader.loadClass(prefix + "SkillBarSpec").getConstructor(boolean.class, List.class);
            slot = loader.loadClass(prefix + "SkillBarSpec$Slot").getConstructor(int.class, String.class,
                    String.class, String.class, int.class, int.class, int.class, int.class, int.class,
                    int.class, String.class, boolean.class, boolean.class, int.class);
            keybind = loader.loadClass(prefix + "KeybindSpec").getConstructor(String.class, String.class, int.class, boolean.class);
            hud = contract.getMethod("canRenderHud", Player.class);
            prediction = contract.getMethod("supportsPrediction", Player.class);
            sync = contract.getMethod("syncSkillBar", Player.class, bar.getDeclaringClass());
            clear = contract.getMethod("clearSkillBar", Player.class);
            keys = contract.getMethod("syncKeybinds", Player.class, List.class);
            confirm = contract.getMethod("confirmCast", Player.class, int.class, int.class, int.class);
            reject = contract.getMethod("rejectCast", Player.class, int.class, String.class, int.class);
            state = loader.loadClass(prefix + "LinkPlayerStateEvent").asSubclass(PlayerEvent.class);
            request = loader.loadClass(prefix + "LinkSkillCastRequestEvent").asSubclass(PlayerEvent.class);
            key = loader.loadClass(prefix + "LinkKeybindEvent").asSubclass(PlayerEvent.class);
            sequence = request.getMethod("castSeq");
            skillId = request.getMethod("skillId");
            index = request.getMethod("slotIndex");
            keyId = key.getMethod("keybindId");
            phase = key.getMethod("phase");
        }

        boolean capable(Player player) {
            try { return (boolean) hud.invoke(ui, player); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { return false; }
        }

        boolean predicts(Player player) throws ReflectiveOperationException {
            return (boolean) prediction.invoke(ui, player);
        }

        boolean send(Player player, List<?> slots, List<?> bindings) throws ReflectiveOperationException {
            if (!bindings.isEmpty() && !(boolean) keys.invoke(ui, player, bindings)) return false;
            return (boolean) sync.invoke(ui, player, bar.newInstance(true, slots));
        }
    }
}
