package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.combo.ComboEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.core.resource.ResourcePort;
import dev.tickstage.skill.paper.api.EncounterAccess;
import dev.tickstage.skill.paper.api.TickstageFxApi;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import dev.tickstage.skill.embedded.fx.bukkit.EmbeddedFx;
import dev.tickstage.skill.embedded.fx.bukkit.PlaybackLibrary;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.function.LongPredicate;

public final class TickstageSkillPlugin extends JavaPlugin implements Listener {
    static final String ADMIN = "tickstage.skill.admin";
    private static final List<String> DEBUG = List.of("performance", "damage", "attributes", "actions", "effects", "passives", "reload");
    private static final String USE = "tickstage.skill.use";
    private SkillCatalog catalog = SkillCatalog.EMPTY;
    private SkillCatalog.Loader loader;
    private PackCatalog packs;
    private ResourcePort accounts;
    private Map<String, ObjectStyle> hostStyles = Map.of();
    private SkillEngine engine;
    private PaperCombatWorld combat;
    private final ComboEngine combos = new ComboEngine();
    private final BufferedBindings buffered = new BufferedBindings(combos);
    private PaperSkillService service;
    private PaperFxService fxService;
    private SkillFeedback feedback;
    private LinkBridge link;
    private PassiveListener passives;
    private PlayerSkillLevels levels;
    private ExternalParty externalParty;
    private ExternalActions actions;
    private ControlListener controls;
    private CombatBridge bridge;
    private boolean enemyCastersTargetPlayers;
    private PaperEffects effects;
    private EmbeddedFx playback;
    private ObjectDisplays displays;
    private static final int SAMPLE_WINDOW = 1200;
    private final TickSamples samples = new TickSamples(SAMPLE_WINDOW);
    private CastMetrics casts;
    private BukkitTask ticker;
    private Map<String, ResourceDefinition> resources;
    private PendingReload reload;
    private PendingExport export;
    private record PendingExport(CommandSender sender, FutureTask<String> task) {}

    private record PendingReload(CommandSender sender, String id, boolean unload, FutureTask<PackCatalog> task) {}

    @Override
    public void onEnable() {
        var root = getDataFolder().toPath();
        saveDefaultConfig();
        var file = root.resolve("config.yml");
        AttributeSources.Combat settings;
        try {
            settings = AttributeSources.combat(file.toString(), DefinitionFiles.read(file));
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取技能配置", failure);
        }
        var mapped = settings.sources().keySet();
        bridge = new CombatBridge(getServer().getServicesManager(), getLogger(), settings, getServer());
        for (var listener : bridge.routes().listeners()) getServer().getPluginManager().registerEvents(listener, this);
        if (bridge.selector() != null) getServer().getPluginManager().registerEvents(bridge.selector(), this);
        var library = PlaybackLibrary.capture(getServer().getMinecraftVersion(),
                getConfig().getString("resource-pack.sha1", "").trim());
        playback = new EmbeddedFx(this, getConfig().getInt("limits.fx-instances", 128),
                getConfig().getInt("limits.fx-per-anchor", 8), getConfig().getInt("limits.fx-displays", 512));
        var apiOnly = PlayerSkillLevels.apiOnly(getConfig().get("api-only-skills", List.of()));
        packs = PackCatalog.startup(new SkillCatalog.Loader(root.resolve("skills"), Map.of(), InputBindings.items(),
                mapped, library, apiOnly), getLogger()::severe);
        loader = packs.loader();
        catalog = packs.catalog();
        resources = packs.resources();
        catalog.warnAboutCombos(getLogger()::warning);
        if (packs.ready()) getLogger().info("已加载技能 " + catalog.skills().keySet());
        var limits = new CombatLimits(getConfig().getInt("limits.casts", CombatLimits.DEFAULT.casts()),
                getConfig().getInt("limits.projectiles", CombatLimits.DEFAULT.projectiles()),
                getConfig().getInt("limits.zones", CombatLimits.DEFAULT.zones()),
                getConfig().getInt("limits.objects", CombatLimits.DEFAULT.objects()),
                getConfig().getInt("limits.objects-per-owner", CombatLimits.DEFAULT.objectsPerOwner()),
                getConfig().getInt("limits.object-work-per-tick", CombatLimits.DEFAULT.objectWorkPerTick()),
                getConfig().getInt("limits.moving-objects", CombatLimits.DEFAULT.movingObjects()));
        effects = new PaperEffects(getServer(), getConfig().getInt("limits.particles-per-viewer", 256),
                getConfig().getInt("limits.particles-total", 8192));
        getServer().getPluginManager().registerEvents(effects.audience(), this);
        String resourceProvider = getConfig().getString("resource-provider", "");
        if (resourceProvider.isBlank()) accounts = new ResourcePool(resources);
        else {
            var external = new ExternalResources(getServer().getServicesManager(), getLogger(), resourceProvider, resources);
            getServer().getPluginManager().registerEvents(external.selector(), this);
            accounts = external;
        }
        PaperParty party = PaperParty::scoreboard;
        String partyProvider = getConfig().getString("party-provider", "");
        if (!partyProvider.isBlank()) {
            externalParty = new ExternalParty(getServer().getServicesManager(), getLogger(), partyProvider);
            getServer().getPluginManager().registerEvents(externalParty.selector(), this);
            party = externalParty;
        }
        enemyCastersTargetPlayers = getConfig().getBoolean("enemy-casters-target-players", false);
        actions = new ExternalActions(getServer().getServicesManager(), getLogger());
        getServer().getPluginManager().registerEvents(actions, this);
        actions.refresh();
        combat = new PaperCombatWorld(getServer(), getLogger(), bridge, effects,
                playback, this::syncControls, enemyCastersTargetPlayers, party, actions);
        hostStyles = ObjectStyle.load(getConfig().getMapList("object-displays.groups"), getLogger()::warning);
        if (getConfig().getBoolean("object-displays.enabled", true)) {
            displays = new ObjectDisplays(getServer(), getLogger(),
                    getConfig().getInt("object-displays.limit", 96),
                    getConfig().getBoolean("object-displays.sounds", true),
                    effects.audience(), getConfig().getInt("object-displays.range", 48), null,
                    styles(),
                    effects, new ObjectDisplays.Attachment() {
                        public UUID start(String key, UUID owner, UUID anchor) {
                            return playback.startFollowing(catalog.effects().get(key), owner, anchor);
                        }
                        public boolean active(UUID id) { return playback.active(id); }
                        public void stop(UUID id) { playback.stop(id); }
                    }, !getConfig().getString("resource-pack.sha1", "").isBlank());
        }
        var damageWatch = bridge.watch();
        getServer().getPluginManager().registerEvents(damageWatch, this);
        engine = new SkillEngine(combat, accounts, limits, event -> {
            damageWatch.contact(event);
            if (displays != null) displays.accept(event);
        });
        getServer().getPluginManager().registerEvents(new ActorRemovalListener(engine::forget, engine::detach), this);
        casts = new CastMetrics(engine, SAMPLE_WINDOW);
        feedback = new SkillFeedback(getServer(), engine, labels(),
                getConfig().getBoolean("feedback.action-bar", true), player -> link != null && link.active(player));
        levels = new PlayerSkillLevels(getServer().getServicesManager(), getLogger(),
                getConfig().getString("level-provider", ""), System::nanoTime, packs.apiOnly());
        if (levels.selector() != null) getServer().getPluginManager().registerEvents(levels.selector(), this);
        passives = new PassiveListener(getServer(), casts, PaperCombatWorld::skillDamageActive, levels::level,
                feedback::passive);
        passives.reload(catalog.passives(), catalog.skills());
        getServer().getPluginManager().registerEvents(passives, this);
        controls = new ControlListener(engine);
        getServer().getPluginManager().registerEvents(controls, this);
        fxService = new PaperFxService(playback, () -> catalog.effects(), getServer()::isPrimaryThread);
        getServer().getServicesManager().register(TickstageFxApi.class, fxService, this, ServicePriority.Normal);
        service = new PaperSkillService(engine, () -> catalog.skills(), getServer()::isPrimaryThread, casts, damageWatch);
        getServer().getServicesManager().register(TickstageSkillApi.class, service, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new SkillInputListener(
                () -> catalog.bindings(), this::activate), this);
        link = new LinkBridge(new LinkBridge.Context(this, engine, service, this::loadout, this::castFromHud), effects);
        combat.attachLink(link);
        service.authorize((id,skill) -> skill.preparation().context() == null
                || getServer().getPlayer(id) != null && authorized(getServer().getPlayer(id),skill));
        engine.observeCasts(null, this::transition);
        ticker = getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
    }

    @Override
    public void onDisable() {
        if (link != null) link.close();
        if (fxService != null) {
            fxService.close();
            getServer().getServicesManager().unregister(TickstageFxApi.class, fxService);
            fxService = null;
        }
        if (service != null) {
            service.close();
            getServer().getServicesManager().unregister(TickstageSkillApi.class, service);
            service = null;
        }
        if (ticker != null) ticker.cancel();
        if (feedback != null) feedback.close();
        if (effects != null) effects.audience().invalidate();
        if (passives != null) passives.close();
        if (levels != null) levels.close();
        if (actions != null) actions.close();
        if (externalParty != null) {
            externalParty.close();
            externalParty = null;
        }
        if (controls != null) {
            controls.close();
            controls = null;
        }
        if (displays != null) {
            displays.close();
            displays = null;
        }
        if (engine != null) engine.close();
        if (playback != null) playback.close();
        if (bridge != null) bridge.close();
        combos.clear();
        buffered.clear();
        catalog = SkillCatalog.EMPTY;
        loader = null;
        packs = null;
        accounts = null;
        if (export != null) export.task().cancel(false);
        export = null;
        if (reload != null) reload.task().cancel(false);
        reload = null;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void switchSlot(PlayerItemHeldEvent event) {
        buffered.forget(event.getPlayer().getUniqueId());
        if (holds.containsKey(event.getPlayer().getUniqueId())) engine.cancel(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void swapHands(PlayerSwapHandItemsEvent event) {
        buffered.forget(event.getPlayer().getUniqueId());
        if (holds.containsKey(event.getPlayer().getUniqueId())) engine.cancel(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        bars.remove(event.getPlayer().getUniqueId());
        holds.remove(event.getPlayer().getUniqueId());
        link.clear(event.getPlayer());
        detach(event.getPlayer());
    }

    @EventHandler
    public void changedWorld(PlayerChangedWorldEvent event) {
        detach(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(EntityDeathEvent event) {
        detach(event.getEntity());
    }

    private void resetInputs(UUID id) {
        combos.forget(id);
        buffered.forget(id);
        feedback.forget(id);
        passives.forget(id);
    }

    private void detach(LivingEntity entity) {
        UUID id = entity.getUniqueId();
        if (entity instanceof Player) {
            engine.detach(id);
            resetInputs(id);
        } else {
            passives.forget(id);
            engine.forget(id);
        }
        playback.detach(id);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage("TickstageSkill " + getPluginMeta().getVersion());
            sender.sendMessage("/tskill list · cast <技能> · combo <连招> · release · interrupt · resources");
            if (sender.hasPermission(ADMIN)) sender.sendMessage("/tskill packs · reload [包名] · unload <包名> · castas <实体> <技能> [目标] · debug");
            return true;
        }
        if (args[0].equalsIgnoreCase("debug")) {
            if (!sender.hasPermission(ADMIN)) { sender.sendMessage("没有执行该命令的权限"); return true; }
            if (args.length == 1 || !DEBUG.contains(args[1].toLowerCase(Locale.ROOT))) {
                sender.sendMessage("/tskill debug " + String.join(" | ", DEBUG));
                return true;
            }
            if (args[1].equalsIgnoreCase("reload")) {
                reloadScope(sender);
                return true;
            }
            args = java.util.Arrays.copyOfRange(args, 1, args.length);
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        boolean adminCommand = action.equals("passives") || action.equals("packs") || action.equals("unload") || action.equals("damage") || action.equals("castas") || action.equals("reload") || action.equals("performance")
                || action.equals("actions") || action.equals("attributes");
        if (!sender.hasPermission(adminCommand ? ADMIN : USE)) {
            sender.sendMessage("没有执行该命令的权限");
            return true;
        }
        switch (action) {
            case "list" -> sender.sendMessage("已加载技能 " + catalog.visibleSkills(levels,
                    sender instanceof Player player ? player.getUniqueId() : null, ""));
            case "passives" -> {
                Player player = args.length == 2 ? getServer().getPlayerExact(args[1])
                        : args.length == 1 && sender instanceof Player self ? self : null;
                if (player == null) sender.sendMessage("/tskill debug passives <在线玩家>");
                else passives.diagnose(player).forEach(sender::sendMessage);
            }
            case "packs" -> {
                if (!packs.ready()) sender.sendMessage("技能目录未就绪，修复后执行 /tskill reload");
                else if (packs.packs().isEmpty()) sender.sendMessage("没有已加载的独立技能包");
                else packs.packs().forEach((id, manifest) -> sender.sendMessage(id + " · "
                        + packs.skillIds(id).size() + " 个技能 · 依赖 " + manifest.depends()));
            }
            case "reload", "unload" -> {
                boolean uninstall = action.equals("unload");
                if (args.length > 2 || uninstall && args.length != 2) return false;
                reloadSkills(sender, args.length > 1 ? args[1] : null, uninstall);
            }
            case "effects" -> sender.sendMessage("已加载 Studio 特效 " + catalog.effects().keySet());
            case "damage" -> {
                if (args.length == 1) bridge.watch().describe().forEach(sender::sendMessage);
                else if (args.length == 2 && args[1].equalsIgnoreCase("clear")) {
                    bridge.watch().clear();
                    sender.sendMessage("已清除伤害记录");
                } else if (args.length == 3 && args[1].equalsIgnoreCase("watch")) {
                    var actor = resolve(args[2]);
                    if (!PaperTargets.usable(actor)) sender.sendMessage("找不到可用的实体 " + args[2]);
                    else sender.sendMessage(bridge.watch().start(actor.getUniqueId()));
                } else return false;
            }
            case "attributes" -> {
                if (args.length == 1) bridge.describe(catalog.skills().values()).forEach(sender::sendMessage);
                else if (args.length == 3) inspectAttribute(sender, args[1], args[2]);
                else return false;
            }
            case "actions" -> {
                if (args.length == 1) actions.describe(catalog.skills().values()).forEach(sender::sendMessage);
                else if (args.length == 2 && args[1].equalsIgnoreCase("export")) exportActions(sender);
                else return false;
            }
            case "performance" -> {
                sender.sendMessage("Studio 特效 " + playback.size() + "  已预留展示实体 " + playback.reservedDisplays()
                        + "  累计跳过 " + playback.skipped());
                if (displays != null) sender.sendMessage("运动展示实体 " + displays.size()
                        + " / " + displays.limit() + "  可见半径 " + displays.range()
                        + "  本刻距离剔除 " + displays.culled() + "  超额 " + displays.overflow()
                        + "  累计创建 " + displays.created() + "  回收 " + displays.removed()
                        + "  关联 FXP " + displays.attached() + "  降级 " + displays.degraded()
                        + "  异常 " + displays.failures());
                sender.sendMessage("被动规则 " + catalog.passives().size() + "  累计合并、丢弃或异常 " + passives.dropped());
                sender.sendMessage(timing("引擎推进", "刻", samples.snapshot()));
                sender.sendMessage(ExternalActions.timing(actions.timings()));
                sender.sendMessage(timing("施法和手动释放（被动也计入引擎推进）", "次", casts.snapshot()));
                sender.sendMessage("累计受理 " + casts.accepted() + " / " + casts.attempts() + " 次调用，实际释放 " + engine.releases() + " 次");
                sender.sendMessage(casts.castSummary());
                sender.sendMessage(casts.releaseSummary());
                sender.sendMessage("施法 " + engine.activeCasts() + "  投射物 " + engine.activeProjectiles()
                        + "  对象 " + engine.activeObjects() + "  区域 " + engine.activeZones() + "  位移 " + engine.activeMotions()
                        + "  状态 " + engine.activeStatuses() + "  待调度施法 " + engine.pendingTasks());
                sender.sendMessage("待执行预输入 " + buffered.size());
                sender.sendMessage("累计容量拒绝 " + engine.capacityRejections() + "  粒子投递人次 "
                        + effects.sent() + "  预算跳过 " + effects.skipped());
            }
            case "resources" -> {
                if (!(sender instanceof Player player)) return false;
                boolean any = false;
                for (String key : resources.keySet()) {
                    any = true;
                    double value;
                    try {
                        value = engine.balance(player.getUniqueId(), key);
                    } catch (RuntimeException failure) {
                        player.sendMessage("无法查询资源 " + key + "，请联系管理员");
                        break;
                    }
                    var definition = resources.get(key);
                    String resourceName = definition.name() == null ? key : definition.name() + " (" + key + ")";
                    player.sendMessage(String.format(Locale.ROOT, "%s %.1f / %.1f", resourceName, value, definition.max()));
                }
                if (!any) player.sendMessage("当前没有可显示的资源");
            }
            case "release" -> {
                if (!(sender instanceof Player player)) return false;
                release(player, false);
            }
            case "interrupt" -> {
                if (!(sender instanceof Player player)) sender.sendMessage("仅玩家可打断自己的施法");
                else interrupt(player, false);
            }
            case "combo" -> {
                if (!(sender instanceof Player player) || args.length != 2) return false;
                combo(player, args[1], false);
            }
            case "cast" -> {
                if (args.length < 2 || args.length > 3) return false;
                if (sender instanceof Player player) cast(sender, player, args[1], args.length == 3 ? args[2] : null, false);
                else sender.sendMessage("控制台请使用 /tskill castas <施法者> <技能ID> <目标>");
            }
            case "castas" -> {
                if (args.length < 3 || args.length > 4) return false;
                cast(sender, resolve(args[1]), args[2], args.length == 4 ? args[3] : null, false);
            }
            default -> { return false; }
        }
        return true;
    }

    private static String timing(String name, String unit, TickSamples.Snapshot stats) {
        return String.format(Locale.ROOT, "%s耗时（最近 %d %s，毫秒） P50 %.3f  P95 %.3f  P99 %.3f  最大 %.3f",
                name, stats.count(), unit, stats.p50(), stats.p95(), stats.p99(), stats.max());
    }

    private record Hold(Skill skill, org.bukkit.Location start, org.bukkit.inventory.ItemStack item) {}
    private final Map<UUID,Hold> holds = new java.util.HashMap<>();
    private final Map<UUID,List<String>> bars = new java.util.HashMap<>();
    private static final org.bukkit.NamespacedKey WEAPON = new org.bukkit.NamespacedKey("tickstage","weapon");

    private void trace(String event, Player player, String detail) {
        if (Boolean.getBoolean("tickstage.traceCombat")) getLogger().info(event + " tick=" + org.bukkit.Bukkit.getCurrentTick()
                + " player=" + player.getName() + " " + detail);
    }

    private EncounterAccess encounters() { return getServer().getServicesManager().load(EncounterAccess.class); }

    private boolean matches(Player p, Skill skill) {
        var ctx = skill.preparation().context();
        var hand = p.getInventory().getItemInMainHand();
        var access = encounters();
        return ctx.matches(hand.getType().name(), hand.getPersistentDataContainer().getOrDefault(WEAPON,
                org.bukkit.persistence.PersistentDataType.STRING,""),
                ctx.boss().isEmpty() || access == null ? "" : access.phase(p,ctx.boss()));
    }

    private boolean authorized(Player p, Skill skill) {
        var ctx = skill.preparation().context();
        return ctx == null || loadout(p).contains(skill) && (ctx.summon().isEmpty()
                || encounters() != null && encounters().canSummon(p,ctx.boss(),ctx.summon()));
    }

    private void transition(dev.tickstage.skill.core.CastStatus status) {
        var h = status.handle();
        link.transition(status);
        var p = getServer().getPlayer(h.owner());
        var skill = catalog.skills().get(h.skillId());
        if (p == null || skill == null) return;
        if (skill.charge() != null) {
            if (status.phase() == dev.tickstage.skill.core.CastStatus.Phase.PREPARING) {
                holds.put(h.owner(),new Hold(skill,p.getLocation(),p.getInventory().getItemInMainHand().clone()));
                trace("charge_start",p,"skill="+skill.id());
            } else if (holds.remove(h.owner()) != null) {
                trace(status.releasedAt() < 0 ? "charge_cancel" : "charge_release",p,
                        "skill="+skill.id()+" held="+(engine.currentTick()-h.startedAt()-h.windupTicks())+" status="+status.phase());
            }
        }
        var ctx = skill.preparation().context();
        if (status.phase() == dev.tickstage.skill.core.CastStatus.Phase.RELEASED && ctx != null && !ctx.summon().isEmpty()
                && encounters() != null) encounters().summon(p,ctx.boss(),ctx.summon());
    }

    private void checkHolds() {
        for (var id : List.copyOf(holds.keySet())) {
            var hold = holds.get(id);
            var p = getServer().getPlayer(id);
            if (hold == null) continue;
            if (p == null || !engine.preparing(id,hold.skill.id())) { holds.remove(id); continue; }
            boolean shortfall;
            try {
                shortfall = hold.skill.cost().entrySet().stream().anyMatch(cost -> !(engine.balance(id,cost.getKey()) >= cost.getValue()));
            } catch (RuntimeException unavailable) { shortfall = true; }
            if (shortfall || !hold.item.isSimilar(p.getInventory().getItemInMainHand()) || !authorized(p,hold.skill)
                    || hold.start.getWorld() != p.getWorld() || hold.skill.charge().stationary()
                    && hold.start.distanceSquared(p.getLocation()) > 0.04) engine.cancel(id);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void knockback(io.papermc.paper.event.entity.EntityKnockbackEvent event) {
        if (holds.containsKey(event.getEntity().getUniqueId())) engine.cancel(event.getEntity().getUniqueId());
    }

    private void refreshBars() {
        for (var p : getServer().getOnlinePlayers()) {
            var ids = loadout(p).stream().map(Skill::id).toList();
            var prior = bars.put(p.getUniqueId(),ids);
            if (!ids.equals(prior)) {
                trace("bar_switch",p,"slots="+ids);
                if (prior != null && !link.active(p)) p.sendActionBar(net.kyori.adventure.text.Component.text(
                        ids.isEmpty() ? "技能栏已收起" : String.join("  ·  ",ids)));
            }
        }
    }

    private List<Skill> loadout(Player player) {
        if (!player.isOnline() || !player.hasPermission(USE)) return List.of();
        var selected = SkillLoadout.contextual(catalog.skills().values(),
                skill -> levels.level(player.getUniqueId(),skill) > 0 && matches(player,skill));
        if (!selected.isEmpty()) return selected;
        return SkillLoadout.select(catalog, player.getInventory().getItemInMainHand().getType().name(),
                skill -> skill.preparation().context() == null && levels.level(player.getUniqueId(), skill) > 0);
    }

    private LivingEntity aim(LivingEntity caster, Skill skill) {
        return switch (skill.target()) {
            case AIM, POINT -> null;
            case SELF -> caster;
            case ALLY -> combat.aimAlly(caster, skill.range());
            case MOB_PLAYER -> PaperCombatWorld.aim(caster, skill.range(), true);
            case ENEMY -> PaperCombatWorld.aim(caster, skill.range(), enemyCastersTargetPlayers);
        };
    }

    private TickstageSkillApi.Result castFromHud(Player player, Skill skill) {
        UUID actor = player.getUniqueId();
        int level = levels.level(actor, skill);
        if (level <= 0 || !player.hasPermission(USE)) return TickstageSkillApi.Result.NOT_AUTHORIZED;
        // Resolve aim from the authoritative world. Never trust client-provided entity IDs or positions.
        LivingEntity target = aim(player, skill);
        if (target instanceof Player && (skill.target() == Skill.Target.ENEMY || skill.target() == Skill.Target.MOB_PLAYER)
                && !player.hasPermission(ADMIN)) return TickstageSkillApi.Result.INVALID_TARGET;
        trace("cast_request",player,"skill="+skill.id());
        return service.cast(actor, target == null ? null : target.getUniqueId(), skill.id(), level,
                () -> player.isOnline() && player.hasPermission(USE) && levels.level(actor, skill) >= level);
    }

    private boolean activate(Player player, Binding input) {
        if (input.bufferTicks() == 0) return dispatch(player, input);
        var inventory = player.getInventory();
        return buffered.press(player.getUniqueId(), input, inventory.getHeldItemSlot(),
                inventory.getItemInMainHand().getType().name(),
                input.combo() ? catalog.combos().get(input.skill()) : null,
                (id, offer) -> cast(player, player, id, null, true, offer));
    }

    private void replay(UUID actor, BufferedBindings.Intent intent) {
        try {
            Player player = getServer().getPlayer(actor);
            if (player == null || !player.isOnline() || player.isDead() || !player.hasPermission(USE)) return;
            var inventory = player.getInventory();
            var input = intent.binding();
            int step = input.combo() ? combos.pendingStep(actor, catalog.combos().get(input.skill()), 0) : 0;
            if (intent.matches(inventory.getHeldItemSlot(), inventory.getItemInMainHand().getType().name(), step))
                dispatch(player, input);
        } catch (RuntimeException error) {
            getLogger().log(java.util.logging.Level.WARNING, "预输入执行失败，已丢弃 " + actor, error);
        }
    }

    private boolean dispatch(Player player, Binding input) {
        return switch (input.operation()) {
            case SKILL -> cast(player, player, input.skill(), null, true, null);
            case COMBO -> combo(player, input.skill(), true);
            case RELEASE -> release(player, true);
            case INTERRUPT -> interrupt(player, true);
        };
    }

    private boolean release(Player player, boolean bound) {
        UUID actor = player.getUniqueId();
        if (levels.apiExclusive(engine.activeSkillId(actor))) {
            if (!bound) player.sendMessage("该技能由外部插件控制");
            return false;
        }
        if (bound && engine.chargeTicks(actor) < 0) return false;
        var result = CastResult.valueOf(service.release(actor).name());
        if (!bound || result != CastResult.ACCEPTED && result != CastResult.TOO_EARLY)
            player.sendMessage(feedback(result, "已释放蓄力技能"));
        return result == CastResult.ACCEPTED;
    }

    private boolean interrupt(Player player, boolean bound) {
        UUID actor = player.getUniqueId();
        if (levels.apiExclusive(engine.activeSkillId(actor)) || !engine.interrupt(actor)) {
            if (!bound) player.sendMessage("没有可打断的施法");
            return false;
        }
        if (!feedback.interrupted(actor) || !bound) player.sendMessage("已打断");
        return true;
    }

    private boolean combo(Player player, String id, boolean boundInput) {
        var combo = catalog.combos().get(id);
        if (combo == null) {
            player.sendMessage("未知连招 " + id);
            return false;
        }
        return combos.trigger(player.getUniqueId(), combo,
                skill -> cast(player, player, skill, null, boundInput, null));
    }

    private boolean cast(CommandSender sender, LivingEntity caster, String id, String targetName, boolean boundInput) {
        return cast(sender, caster, id, targetName, boundInput, null);
    }

    private boolean cast(CommandSender sender, LivingEntity caster, String id, String targetName,
                         boolean boundInput, LongPredicate offer) {
        Skill skill = catalog.skills().get(id);
        if (skill == null) {
            sender.sendMessage("未知技能 " + id);
            return false;
        }
        if (caster == null) {
            sender.sendMessage("找不到施法者");
            return false;
        }
        if (levels.apiExclusive(skill.id())) {
            sender.sendMessage("该技能由外部插件控制");
            return false;
        }
        if (skill.needsNoEntity() && targetName != null) {
            sender.sendMessage("此技能按视线方向施放，请省略目标");
            return false;
        }
        LivingEntity target = targetName != null ? resolve(targetName) : aim(caster, skill);
        if (skill.allyTarget() && target == null) {
            sender.sendMessage("请瞄准或指定范围内的另一名队友");
            return false;
        }
        if ((!skill.needsNoEntity() && target == null) || (target instanceof Player && (skill.target() == Skill.Target.ENEMY || skill.target() == Skill.Target.MOB_PLAYER) && !sender.hasPermission(ADMIN))) {
            sender.sendMessage(enemyCastersTargetPlayers && caster instanceof org.bukkit.entity.Enemy
                    ? "没有可选的玩家目标" : "没有可选目标，请瞄准怪物");
            return false;
        }
        UUID actor = caster.getUniqueId();
        int level = caster instanceof Player ? levels.level(actor, skill) : 1;
        if (level <= 0) {
            sender.sendMessage(level == 0 ? "尚未解锁 " + skill.name() : "暂时无法确认技能等级");
            return false;
        }
        if (caster instanceof Player p) trace("cast_request",p,"skill="+skill.id());
        var result = casts.cast(actor, target == null ? null : target.getUniqueId(), skill, level,
                caster instanceof Player player ? () -> player.isOnline()
                        && sender.hasPermission(sender == caster ? USE : ADMIN)
                        && levels.level(actor, skill) >= level && authorized(player,skill) : () -> sender.hasPermission(ADMIN));
        if (caster instanceof Player p) trace(result == CastResult.ACCEPTED ? "cast_admit" : "cast_reject",p,
                "skill="+id+" result="+result);
        if (result == CastResult.RECOVERING && offer != null && offer.test(engine.recoveryRemaining(actor)))
            return false;
        if (caster instanceof Player player) link.sync(player, false);
        boolean displayed = sender == caster && caster instanceof Player && feedback.show(actor, skill, result);
        if (boundInput && displayed) return result == CastResult.ACCEPTED;
        if (result == CastResult.INVALID_TARGET && skill.pointTarget()) {
            sender.sendMessage("请瞄准范围内无遮挡的地面");
        } else if (result == CastResult.INVALID_TARGET && skill.aimTarget()) {
            sender.sendMessage("无法按当前朝向施放，请调整方向或检查移动状态");
        } else if (result == CastResult.INVALID_TARGET && skill.allyTarget()) {
            sender.sendMessage("目标不在同一队伍、被遮挡或超出范围");
        } else if (result == CastResult.COOLDOWN) {
            sender.sendMessage("冷却剩余 " + engine.cooldownRemaining(actor, id) + " tick");
        } else {
            sender.sendMessage(feedback(result, "开始施放 " + id + (skill.maxLevel() > 1 ? " 等级 " + level : "")));
        }
        return result == CastResult.ACCEPTED;
    }

    private static String feedback(CastResult result, String success) {
        return switch (result) {
            case ACCEPTED -> success;
            case COOLDOWN -> "技能冷却中";
            case VARIABLE_ERROR -> "变量写入失败，请检查数值和变量数量";
            case NO_OBJECT -> "没有可控制的技能对象";
            case NO_ZONE -> "没有可结束的区域";
            case NOT_CHARGING -> "没有正在蓄力的技能";
            case TOO_EARLY -> "尚未达到最短蓄力时间";
            case RECOVERING -> "动作后摇中";
            case INSUFFICIENT_RESOURCE -> "施法资源不足";
            case RESOURCE_UNAVAILABLE -> "资源服务未就绪，请联系管理员";
            case RESOURCE_ERROR -> "无法确认资源扣除，请联系管理员";
            case PARTY_UNAVAILABLE -> "当前无法使用队伍技能";
            case MODEL_UNAVAILABLE -> "技能所需的模型、动画或挂点不可用，请检查控制台";
            case EXTENSION_UNAVAILABLE -> "技能扩展未就绪或参数不匹配";
            case COMBAT_UNAVAILABLE -> "战斗服务未就绪，请联系管理员";
            case CAPACITY -> "战斗实例已达上限，本次没有消耗资源";
            case CONTROLLED -> "当前状态无法施法";
            case BUSY -> "正在施法";
            case INVALID_TARGET -> "目标不可攻击、被遮挡或超出范围";
            case INVALID_CASTER -> "施法者不可用";
            case CLOSED -> "技能系统已关闭";
            case NOT_AUTHORIZED -> "当前无法使用该技能";
        };
    }

    private LivingEntity resolve(String name) {
        if (name.length() != 36) return getServer().getPlayerExact(name);
        try {
            Entity entity = getServer().getEntity(UUID.fromString(name));
            return entity instanceof LivingEntity living ? living : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void inspectAttribute(CommandSender sender, String name, String key) {
        if (!bridge.keys().contains(key)) {
            sender.sendMessage("未知属性 " + key);
            return;
        }
        var actor = resolve(name);
        if (!PaperTargets.usable(actor)) {
            sender.sendMessage("找不到可用的实体 " + name);
            return;
        }
        try {
            var reading = engine.attributes().inspect(actor.getUniqueId(), key);
            sender.sendMessage(name + "  " + key + "  " + bridge.origin(key));
            sender.sendMessage("换算后基础值 " + reading.base() + "  状态加成 " + reading.addition()
                    + "  状态倍率 " + reading.multiplier() + "  最终值 " + reading.value());
        } catch (RuntimeException | LinkageError failure) {
            sender.sendMessage("无法读取属性 " + key + "，请检查服务、占位符或实体属性");
        }
    }

    private void exportActions(CommandSender sender) {
        if (export != null) {
            sender.sendMessage("正在导出扩展动作清单");
            return;
        }
        try {
            var snapshot = actions.snapshot();
            var root = getDataFolder().toPath();
            var task = new FutureTask<>(() -> "已导出 " + snapshot.size() + " 个可用扩展动作至 "
                    + ActionExport.write(root, snapshot));
            getServer().getScheduler().runTaskAsynchronously(this, task);
            export = new PendingExport(sender, task);
        } catch (IllegalStateException failure) {
            sender.sendMessage(failure.getMessage());
        }
    }

    private Map<String, String> labels() {
        var labels = new java.util.HashMap<String, String>();
        resources.forEach((id, definition) -> labels.put(id, definition.name() == null ? id : definition.name()));
        return labels;
    }

    private Map<String, ObjectStyle> styles() {
        if (packs == null || packs.styles().isEmpty()) return hostStyles;
        var merged = new java.util.HashMap<>(packs.styles());
        merged.putAll(hostStyles);
        return Map.copyOf(merged);
    }

    private static void reloadScope(CommandSender sender) {
        sender.sendMessage("reload <包名> 只重读指定包，受影响的技能实例会清理，依赖包会重新校验。");
        sender.sendMessage("reload 全量重读技能、资源、绑定、被动、连招、特效、包内外观、api-only-skills 和 resource-pack.sha1。");
        sender.sendMessage("战斗与属性映射、外部服务、目标策略、上限、全局外观和反馈设置需重启。");
        sender.sendMessage("技能 ID、目标类型、等级、射程或特效 ID 变化后，请同步检查 Mobs 配置和其他调用方。");
    }

    private void reloadSkills(CommandSender sender, String id, boolean unload) {
        if (reload != null) {
            sender.sendMessage("技能正在重载");
            return;
        }
        var current = packs;
        var base = loader;
        if (id != null && !current.ready()) {
            sender.sendMessage("启动时目录未加载，请修复配置后先执行 /tskill reload");
            return;
        }
        var candidate = base;
        if (id == null) {
            var config = new org.bukkit.configuration.file.YamlConfiguration();
            try {
                config.load(getDataFolder().toPath().resolve("config.yml").toFile());
                var library = PlaybackLibrary.capture(getServer().getMinecraftVersion(),
                        config.getString("resource-pack.sha1", "").trim());
                var apiOnly = PlayerSkillLevels.apiOnly(config.get("api-only-skills", List.of()));
                candidate = new SkillCatalog.Loader(base.folder(), base.resources(), base.items(),
                        base.mapped(), library, apiOnly, base.history());
            } catch (IOException | org.bukkit.configuration.InvalidConfigurationException | IllegalArgumentException failure) {
                sender.sendMessage("技能配置未更新：" + failure.getMessage());
                return;
            }
        }
        var validated = candidate;
        var read = new FutureTask<PackCatalog>(() -> {
            if (id == null) return PackCatalog.loadRoot(validated);
            return unload ? current.unload(id) : current.reload(id);
        });
        reload = new PendingReload(sender, id, unload, read);
        getServer().getScheduler().runTaskAsynchronously(this, read);
    }

    private void publish(PendingReload request) {
        var next = request.task().resultNow();
        var id = request.id();
        var retired = packs.affectedSkillIds(id);
        var retiredCombos = new java.util.HashSet<String>();
        catalog.combos().forEach((key, combo) -> {
            if (combo.steps().stream().anyMatch(step -> retired.contains(step.skillId()))) retiredCombos.add(key);
        });
        int removed = retired.isEmpty() ? 0 : engine.retireSkills(retired);
        removed += fxService.retireReplaced(next.catalog().effects());
        resources = next.resources();
        if (accounts instanceof ResourcePool pool) pool.reconfigure(resources);
        else if (accounts instanceof ExternalResources external) external.reconfigure(resources);
        packs = next;
        loader = next.loader();
        levels.updateApiOnly(packs.apiOnly());
        if (displays != null) displays.packConfigured(loader.library().packConfigured());
        catalog = next.catalog();
        service.published(retired);
        if (displays != null) displays.replaceStyles(styles());
        feedback.refresh(labels(), retired);
        link.refresh(true);
        passives.reload(catalog.passives(), catalog.skills(), retired);
        combos.clearCombos(retiredCombos);
        buffered.retire(retired, retiredCombos);
        catalog.warnAboutCombos(getLogger()::warning);
        request.sender().sendMessage("已更新受影响技能版本，请核对 Mobs 等调用方。重载与重启范围见 /tskill debug reload");
        request.sender().sendMessage((request.unload() ? "已卸载 " : "已重载 ") + (id == null ? "全部技能" : id)
                + " · 当前 " + catalog.skills().size() + " 个技能 · 清理 " + removed + " 个实例");
    }

    private void syncControls() {
        if (controls != null && isEnabled()) controls.sync(this);
    }

    private void tick() {
        if (export != null && export.task().isDone()) {
            var ready = export;
            export = null;
            ready.sender().sendMessage(ready.task().state() == FutureTask.State.SUCCESS
                    ? ready.task().resultNow() : "扩展动作清单导出失败 " + ready.task().exceptionNow().getMessage());
        }
        if (reload != null && reload.task().isDone()) {
            var ready = reload;
            try {
                if (ready.task().state() == FutureTask.State.SUCCESS) publish(ready);
                else ready.sender().sendMessage("目录校验失败，保留原技能。 " + ready.task().exceptionNow().getMessage());
            } finally { reload = null; }
        }
        long started = System.nanoTime();
        actions.refresh();
        combos.tick();
        checkHolds();
        engine.tick();
        if (engine.currentTick() % 4 == 0) refreshBars();
        for (var id : holds.keySet()) {
            var player = getServer().getPlayer(id);
            if (player != null) link.sync(player,false);
        }
        effects.tick();
        buffered.tick(this::replay);
        passives.tick();
        syncControls();
        if (engine.currentTick() % 4 == 0) link.refresh(false);
        feedback.tick();
        bridge.watch().tick();
        if (displays != null) displays.tick(engine);
        playback.tick();
        samples.record(System.nanoTime() - started);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission(ADMIN);
        if (!sender.hasPermission(USE)) return List.of();
        if (admin && args.length >= 2 && args[0].equalsIgnoreCase("debug")) {
            if (args.length > 2 && args[1].equalsIgnoreCase("reload")) return List.of();
            if (args.length == 2) return DEBUG.stream().filter(id -> id.startsWith(args[1])).toList();
            return onTabComplete(sender, command, alias, java.util.Arrays.copyOfRange(args, 1, args.length));
        }
        UUID actor = sender instanceof Player player ? player.getUniqueId() : null;
        var choices = switch (args.length) {
            case 1 -> admin ? List.of("help", "list", "combo", "cast", "release", "interrupt", "resources", "packs", "reload", "unload", "castas", "debug")
                            : List.of("help", "list", "combo", "cast", "release", "interrupt", "resources");
            case 2 -> switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reload", "unload" -> admin && packs != null ? packs.packs().keySet() : Set.<String>of();
                case "passives" -> admin ? getServer().getOnlinePlayers().stream().map(Player::getName).toList() : List.<String>of();
                case "damage" -> admin ? List.of("watch", "clear") : List.<String>of();
                case "actions" -> admin ? List.of("export") : List.<String>of();
                case "combo" -> catalog.visibleCombos(levels, actor, args[1]);
                case "cast" -> catalog.visibleSkills(levels, actor, args[1]);
                default -> List.<String>of();
            };
            case 3 -> switch (args[0].toLowerCase(Locale.ROOT)) {
                case "attributes" -> admin ? bridge.keys() : List.<String>of();
                case "castas" -> admin ? catalog.visibleSkills(levels, null, args[2]) : List.<String>of();
                default -> List.<String>of();
            };
            default -> List.<String>of();
        };
        return choices.stream().filter(s -> s.startsWith(args[args.length - 1])).toList();
    }
}
