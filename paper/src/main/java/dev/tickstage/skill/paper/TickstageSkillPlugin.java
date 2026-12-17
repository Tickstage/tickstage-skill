package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.PassiveCompiler;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.combo.ComboEngine;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.core.resource.ResourcePort;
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
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import studio.fx.player.bukkit.EmbeddedFx;
import studio.fx.player.bukkit.PlaybackLibrary;
import studio.fx.player.format.Playback;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;

public final class TickstageSkillPlugin extends JavaPlugin implements Listener {
    static final String ADMIN = "tickstage.skill.admin";
    private static final String USE = "tickstage.skill.use";
    private Catalog catalog = Catalog.EMPTY;
    private Set<String> items;
    private SkillEngine engine;
    private final ComboEngine combos = new ComboEngine();
    private PaperSkillService service;
    private PaperFxService fxService;
    private SkillFeedback feedback;
    private PassiveListener passives;
    private PlayerSkillLevels levels;
    private ControlListener controls;
    private CombatBridge bridge;
    private boolean enemyCastersTargetPlayers;
    private PaperEffects effects;
    private PlaybackLibrary library;
    private EmbeddedFx playback;
    private static final int SAMPLE_WINDOW = 1200;
    private final TickSamples samples = new TickSamples(SAMPLE_WINDOW);
    private CastMetrics casts;
    private Set<String> mapped;
    private BukkitTask ticker;
    private Path directory;
    private Map<String, ResourceDefinition> resources;
    private PendingReload reload;

    private record PendingReload(CommandSender sender, FutureTask<Catalog> task) {}

    // Publish skills and the inputs referring to them in a single main-thread swap.
    record Catalog(Map<String, Skill> skills, InputBindings bindings, Map<String, Playback> effects,
                   Map<String, Combo> combos, List<Passive> passives) {
        static final Catalog EMPTY = new Catalog(Map.of(), InputBindings.EMPTY, Map.of(), Map.of(), List.of());

        static Catalog load(Path folder, Map<String, ResourceDefinition> resources, Set<String> items) throws IOException {
            return load(folder, resources, items, Set.of(), null);
        }

        static Catalog load(Path folder, Map<String, ResourceDefinition> resources, Set<String> items,
                            Set<String> mapped, PlaybackLibrary library) throws IOException {
            Map<String, Playback> effects = library == null ? Map.of() : library.load(folder.resolveSibling("effects"));
            var skills = SkillFiles.load(folder, folder.resolveSibling("statuses"), resources, mapped, effects);
            var combos = SkillFiles.combos(folder.resolveSibling("combos"), skills.keySet());
            var bindings = InputBindings.load(folder.resolveSibling("bindings.yml"), skills.keySet(), items, combos.keySet());
            Path file = folder.resolveSibling("passives.yml");
            List<Passive> rules = Files.notExists(file) ? List.of()
                    : new PassiveCompiler().compile(file.toString(), DefinitionFiles.read(file), skills);
            return new Catalog(skills, bindings, effects, combos, rules);
        }
    }

    @Override
    public void onEnable() {
        directory = getDataFolder().toPath().resolve("skills");
        if (Files.notExists(directory)) {
            saveResource("skills/chain_lightning.yml", false);
            saveResource("skills/ember_mark.yml", false);
            saveResource("skills/ember_bolt.yml", false);
            saveResource("skills/ember_wave.yml", false);
            if (Files.notExists(directory.resolveSibling("fragments/ember_hit.yml")))
                saveResource("fragments/ember_hit.yml", false);
            saveResource("skills/storm_lance.yml", false);
            saveResource("skills/sweeping_arc.yml", false);
            saveResource("skills/thunder_echo.yml", false);
            saveResource("skills/storm_field.yml", false);
            saveResource("skills/charged_lance.yml", false);
            saveResource("skills/flash_cut.yml", false);
            saveResource("skills/mirror_guard.yml", false);
            if (Files.notExists(directory.resolveSibling("statuses/mirror_guard.yml")))
                saveResource("statuses/mirror_guard.yml", false);
            if (Files.notExists(directory.resolveSibling("combos/thunder_style.yml")))
                saveResource("combos/thunder_style.yml", false);
            if (Files.notExists(directory.resolveSibling("statuses/ember.yml")))
                saveResource("statuses/ember.yml", false);
        }
        Path resourceFile = directory.resolveSibling("resources.yml");
        if (Files.notExists(resourceFile)) saveResource("resources.yml", false);
        try {
            resources = new ResourceCompiler().compile("resources.yml", DefinitionFiles.read(resourceFile));
        } catch (IOException error) {
            throw new IllegalStateException("无法读取资源定义", error);
        }
        if (Files.notExists(directory.resolveSibling("bindings.yml"))) saveResource("bindings.yml", false);
        if (Files.notExists(directory.resolveSibling("passives.yml"))) saveResource("passives.yml", false);
        items = InputBindings.items();
        saveDefaultConfig();
        String mode = getConfig().getString("damage-mode", "vanilla");
        var mapping = new java.util.LinkedHashMap<String, String>();
        var section = getConfig().getConfigurationSection("attribute-mapping");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                if (!section.isString(key)) throw new IllegalArgumentException("无效的属性映射 " + key);
                mapping.put(key, section.getString(key));
            }
        }
        mapped = switch (mode) {
            case "mapped", "delegated", "placeholder" -> Set.copyOf(mapping.keySet());
            default -> Set.of();
        };
        bridge = new CombatBridge(getServer().getServicesManager(), getLogger(), mode,
                getConfig().getString("combat-provider", ""), Map.copyOf(mapping), getServer());
        if (bridge.placeholders() != null)
            getServer().getPluginManager().registerEvents(bridge.placeholders(), this);
        if (bridge.selector() != null) getServer().getPluginManager().registerEvents(bridge.selector(), this);
        library = PlaybackLibrary.capture(getServer().getMinecraftVersion(),
                getConfig().getString("resource-pack.sha1", "").trim());
        playback = new EmbeddedFx(this, getConfig().getInt("limits.fx-instances", 128),
                getConfig().getInt("limits.fx-per-anchor", 8), getConfig().getInt("limits.fx-displays", 512));
        try {
            catalog = Catalog.load(directory, resources, items, mapped, library);
            getLogger().info("已加载技能 " + catalog.skills().keySet());
        } catch (IOException | RuntimeException error) {
            getLogger().severe("技能加载失败，修复后可执行 /tskill reload。 " + error.getMessage());
        }
        var limits = new CombatLimits(getConfig().getInt("limits.casts", CombatLimits.DEFAULT.casts()),
                getConfig().getInt("limits.projectiles", CombatLimits.DEFAULT.projectiles()),
                getConfig().getInt("limits.zones", CombatLimits.DEFAULT.zones()));
        effects = new PaperEffects(getServer(), getConfig().getInt("limits.particles-per-viewer", 256),
                getConfig().getInt("limits.particles-total", 8192));
        ResourcePort accounts;
        String resourceProvider = getConfig().getString("resource-provider", "");
        if (resourceProvider.isBlank()) accounts = new ResourcePool(resources);
        else {
            var external = new ExternalResources(getServer().getServicesManager(), getLogger(), resourceProvider, resources);
            getServer().getPluginManager().registerEvents(external.selector(), this);
            accounts = external;
        }
        enemyCastersTargetPlayers = getConfig().getBoolean("enemy-casters-target-players", false);
        engine = new SkillEngine(new PaperCombatWorld(getServer(), getLogger(), bridge, effects,
                playback::play, this::syncControls, enemyCastersTargetPlayers),
                accounts, limits);
        casts = new CastMetrics(engine, SAMPLE_WINDOW);
        feedback = new SkillFeedback(getServer(), engine, resources.containsKey("mana"),
                getConfig().getBoolean("feedback.action-bar", true));
        levels = new PlayerSkillLevels(getServer().getServicesManager(), getLogger(),
                getConfig().getString("level-provider", ""));
        if (levels.selector() != null) getServer().getPluginManager().registerEvents(levels.selector(), this);
        passives = new PassiveListener(getServer(), casts, PaperCombatWorld::skillDamageActive, levels::level);
        passives.reload(catalog.passives(), catalog.skills());
        getServer().getPluginManager().registerEvents(passives, this);
        controls = new ControlListener(engine);
        getServer().getPluginManager().registerEvents(controls, this);
        fxService = new PaperFxService(playback, () -> catalog.effects(), getServer()::isPrimaryThread);
        getServer().getServicesManager().register(TickstageFxApi.class, fxService, this, ServicePriority.Normal);
        service = new PaperSkillService(engine, () -> catalog.skills(), getServer()::isPrimaryThread, casts);
        getServer().getServicesManager().register(TickstageSkillApi.class, service, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new SkillInputListener(
                () -> catalog.bindings(), this::activate), this);
        ticker = getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
    }

    @Override
    public void onDisable() {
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
        if (passives != null) passives.close();
        if (levels != null) levels.close();
        if (controls != null) {
            controls.close();
            controls = null;
        }
        if (engine != null) engine.close();
        if (playback != null) playback.close();
        if (bridge != null) bridge.close();
        combos.clear();
        catalog = Catalog.EMPTY;
        if (reload != null) reload.task().cancel(false);
        reload = null;
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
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

    private void detach(LivingEntity entity) {
        UUID id = entity.getUniqueId();
        passives.forget(id);
        if (entity instanceof Player) {
            engine.detach(id);
            combos.forget(id);
            feedback.forget(id);
        } else {
            engine.forget(id);
        }
        playback.detach(id);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        boolean adminCommand = action.equals("castas") || action.equals("reload") || action.equals("performance");
        if (!sender.hasPermission(adminCommand ? ADMIN : USE)) {
            sender.sendMessage("没有执行该命令的权限");
            return true;
        }
        switch (action) {
            case "list" -> sender.sendMessage("已加载技能 " + catalog.skills().keySet());
            case "reload" -> reloadSkills(sender);
            case "effects" -> sender.sendMessage("已加载 Studio 特效 " + catalog.effects().keySet());
            case "performance" -> {
                sender.sendMessage("Studio 特效 " + playback.size() + "  已预留展示实体 " + playback.reservedDisplays()
                        + "  累计跳过 " + playback.skipped());
                sender.sendMessage("被动规则 " + catalog.passives().size() + "  累计合并、丢弃或异常 " + passives.dropped());
                sender.sendMessage(timing("引擎推进", "刻", samples.snapshot()));
                sender.sendMessage(timing("施法和手动释放（被动也计入引擎推进）", "次", casts.snapshot()));
                sender.sendMessage("累计受理 " + casts.accepted() + " / " + casts.attempts() + " 次调用");
                sender.sendMessage("施法 " + engine.activeCasts() + "  投射物 " + engine.activeProjectiles()
                        + "  区域 " + engine.activeZones() + "  位移 " + engine.activeMotions()
                        + "  状态 " + engine.activeStatuses() + "  待调度施法 " + engine.pendingTasks());
                sender.sendMessage("累计容量拒绝 " + engine.capacityRejections() + "  粒子投递人次 "
                        + effects.sent() + "  预算跳过 " + effects.skipped());
            }
            case "resources" -> {
                if (!(sender instanceof Player player)) return false;
                for (String key : resources.keySet()) {
                    double value;
                    try {
                        value = engine.balance(player.getUniqueId(), key);
                    } catch (RuntimeException failure) {
                        player.sendMessage("无法查询资源 " + key + "，请联系管理员");
                        break;
                    }
                    player.sendMessage(String.format(Locale.ROOT, "%s %.1f / %.1f", key, value, resources.get(key).max()));
                }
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

    private boolean activate(Player player, Binding input) {
        return switch (input.operation()) {
            case SKILL -> cast(player, player, input.skill(), null, true);
            case COMBO -> combo(player, input.skill(), true);
            case RELEASE -> release(player, true);
            case INTERRUPT -> interrupt(player, true);
        };
    }

    private boolean release(Player player, boolean bound) {
        UUID actor = player.getUniqueId();
        if (bound && engine.chargeTicks(actor) < 0) return false;
        var result = casts.release(actor);
        if (!bound || result != CastResult.ACCEPTED && result != CastResult.TOO_EARLY)
            player.sendMessage(feedback(result, "已释放蓄力技能"));
        return result == CastResult.ACCEPTED;
    }

    private boolean interrupt(Player player, boolean bound) {
        UUID actor = player.getUniqueId();
        if (!engine.interrupt(actor)) {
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
        return combos.trigger(player.getUniqueId(), combo, skill -> cast(player, player, skill, null, boundInput));
    }

    private boolean cast(CommandSender sender, LivingEntity caster, String id, String targetName, boolean boundInput) {
        Skill skill = catalog.skills().get(id);
        if (skill == null) {
            sender.sendMessage("未知技能 " + id);
            return false;
        }
        if (caster == null) {
            sender.sendMessage("找不到施法者");
            return false;
        }
        LivingEntity target = targetName != null ? resolve(targetName)
                : skill.selfTarget() ? caster : PaperCombatWorld.aim(caster, skill.range(), enemyCastersTargetPlayers);
        if (target == null || (target instanceof Player && !skill.selfTarget() && !sender.hasPermission(ADMIN))) {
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
        var result = casts.cast(actor, target.getUniqueId(), skill, level);
        boolean displayed = sender == caster && caster instanceof Player && feedback.show(actor, skill, result);
        if (boundInput && displayed) return result == CastResult.ACCEPTED;
        if (result == CastResult.COOLDOWN) {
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
            case NOT_CHARGING -> "没有正在蓄力的技能";
            case TOO_EARLY -> "尚未达到最短蓄力时间";
            case RECOVERING -> "动作后摇中";
            case INSUFFICIENT_RESOURCE -> "施法资源不足";
            case RESOURCE_UNAVAILABLE -> "资源服务未就绪，请联系管理员";
            case RESOURCE_ERROR -> "无法确认资源扣除，请联系管理员";
            case COMBAT_UNAVAILABLE -> "战斗服务未就绪，请联系管理员";
            case CAPACITY -> "战斗实例已达上限，本次没有消耗资源";
            case CONTROLLED -> "当前状态无法施法";
            case BUSY -> "正在施法";
            case INVALID_TARGET -> "目标不可攻击、被遮挡或超出范围";
            case INVALID_CASTER -> "施法者不可用";
            case CLOSED -> "技能系统已关闭";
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

    private void reloadSkills(CommandSender sender) {
        if (reload != null) {
            sender.sendMessage("技能正在重载");
            return;
        }
        Path path = directory;
        var definitions = resources;
        var materials = items;
        var attributes = mapped;
        var loader = library;
        var read = new FutureTask<>(() -> Catalog.load(path, definitions, materials, attributes, loader));
        reload = new PendingReload(sender, read);
        getServer().getScheduler().runTaskAsynchronously(this, read);
    }

    private void syncControls() {
        if (controls != null && isEnabled()) controls.sync(this);
    }

    private void tick() {
        if (reload != null && reload.task().isDone()) {
            var ready = reload;
            reload = null;
            if (ready.task().state() == FutureTask.State.SUCCESS) {
                catalog = ready.task().resultNow();
                passives.reload(catalog.passives(), catalog.skills());
                combos.clear();
                ready.sender().sendMessage("已重载技能 " + catalog.skills().keySet());
            } else {
                ready.sender().sendMessage("重载失败，保留原技能。 " + ready.task().exceptionNow().getMessage());
            }
        }
        long started = System.nanoTime();
        combos.tick();
        engine.tick();
        passives.tick();
        syncControls();
        feedback.tick();
        playback.tick();
        samples.record(System.nanoTime() - started);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission(ADMIN);
        if (!sender.hasPermission(USE)) return List.of();
        var choices = switch (args.length) {
            case 1 -> admin ? List.of("list", "effects", "combo", "cast", "release", "interrupt", "resources", "reload", "castas", "performance")
                            : List.of("list", "effects", "combo", "cast", "release", "interrupt", "resources");
            case 2 -> switch (args[0].toLowerCase(Locale.ROOT)) {
                case "combo" -> catalog.combos().keySet();
                case "cast" -> catalog.skills().keySet();
                default -> List.<String>of();
            };
            case 3 -> admin && args[0].equalsIgnoreCase("castas") ? catalog.skills().keySet() : List.<String>of();
            default -> List.<String>of();
        };
        return choices.stream().filter(s -> s.startsWith(args[args.length - 1])).toList();
    }
}
