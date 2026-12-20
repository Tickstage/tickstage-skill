package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import dev.tickstage.skill.paper.api.SkillCombatProvider.DamageOutcome;
import dev.tickstage.skill.paper.api.SkillCombatProvider.Outcome;
import org.bukkit.Server;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.SimpleServicesManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class CombatBridgeTest {
    private final UUID caster = UUID.randomUUID(), target = UUID.randomUUID();
    private final DamageRequest request = new DamageRequest(caster, target, "hit", 100, "physical");
    private final List<RegisteredServiceProvider<SkillCombatProvider>> registrations = new ArrayList<>();
    private final List<DamageRequest> paper = new ArrayList<>();
    private boolean enabled = true;
    private int scans;
    private final ServicesManager services = new SimpleServicesManager() {
        @Override @SuppressWarnings("unchecked")
        public <T> List<RegisteredServiceProvider<T>> getRegistrations(Class<T> service) {
            assertEquals(SkillCombatProvider.class, service);
            scans++;
            return (List<RegisteredServiceProvider<T>>) (List<?>) List.copyOf(registrations);
        }
    };

    private static final class Provider implements SkillCombatProvider {
        final String id;
        final List<DamageRequest> hits = new ArrayList<>();
        DamageOutcome outcome = DamageOutcome.unknown();
        RuntimeException failure;
        double defense = 100;
        Runnable onRead = () -> {};

        Provider(String id) { this.id = id; }
        @Override public String id() { return id; }
        @Override public double attribute(UUID actor, String key) {
            if (failure != null) throw failure;
            assertEquals("stats.Defense", key);
            onRead.run();
            return defense;
        }
        @Override public DamageOutcome damage(UUID caster, UUID target, String skillId, double amount, String type) {
            hits.add(new DamageRequest(caster, target, skillId, amount, type));
            if (failure != null) throw failure;
            return outcome;
        }
    }

    private RegisteredServiceProvider<SkillCombatProvider> register(String owner, Provider provider) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> owner;
                    case "isEnabled" -> enabled;
                    default -> throw new AssertionError(method);
                });
        var registration = new RegisteredServiceProvider<>(SkillCombatProvider.class, provider, ServicePriority.Normal, plugin);
        registrations.add(registration);
        return registration;
    }

    private CombatBridge bridge(String mode) {
        return mixed(mode, "attribute-mapping: {physical_defense: stats.Defense}");
    }

    private DamagePipeline pipeline(CombatBridge bridge) {
        var attrs = new Attributes((id, key) -> bridge.attribute(id, key,
                (actor, name) -> name.equals("physical_defense") ? 300 : DamagePipeline.DEFAULTS.get(name)));
        return bridge.pipeline(attrs, hit -> {
            if (bridge.delegated()) return bridge.submit(hit);
            paper.add(hit);
            return DamageResult.unknown();
        });
    }

    private CombatBridge mixed(String mode, String config) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        return new CombatBridge(services, logger, AttributeSources.combat("config",
                "damage-mode: " + mode + "\ncombat-provider: combat\n" + config), null);
    }

    private static Skill spell(String expression, String type) {
        return SkillFixture.enemy("hit", "Hit", 8, List.of(new Action.Damage(Formula.compileSkill(expression), type)));
    }

    private void refresh(CombatBridge bridge) {
        for (var listener : bridge.routes().listeners())
            ((NamedService<?>) listener).serviceChanged(SkillCombatProvider.class, false);
    }

    @Test void independentValuesAreLiveAndOnlyTheDelegatedServiceCanCommit() {
        var damage = new Provider("combat");
        var gear = new Provider("gear");
        var talent = new Provider("talent");
        register("Damage", damage);
        register("Gear", gear);
        register("Tree", talent);
        var bridge = mixed("delegated", """
                attribute-sources:
                  gear: {service: gear, key: stats.Defense, scale: 0.01, offset: 1}
                  talent: {service: talent, key: stats.Defense}
                  unused: {service: missing, key: stats.Defense}
                  physical_defense: {service: missing, key: stats.Defense}
                """);
        var skill = spell("caster.gear + target.talent", "physical");
        assertTrue(bridge.available(skill));
        assertFalse(bridge.available(spell("caster.unused", "physical")));
        var formula = ((Action.Damage) skill.release().getFirst()).amount();
        var attributes = new Attributes((id, key) -> bridge.attribute(id, key, (a, k) -> fail("No local fallback")));
        var pipeline = pipeline(bridge);
        for (int i = 0; i < 100; i++) {
            talent.defense = i;
            double amount = formula.evaluateWith(attributes::get, caster, target);
            assertEquals(2 + i, amount);
            pipeline.apply(new DamageRequest(caster, target, skill.id(), amount, "physical"));
        }
        assertEquals(100, damage.hits.size());
        assertEquals(101, damage.hits.getLast().amount());
        assertTrue(gear.hits.isEmpty());
        assertTrue(talent.hits.isEmpty());
        assertTrue(paper.isEmpty());
        assertEquals(4, scans);
        assertEquals(3, bridge.routes().listeners().size());
        var duplicate = register("Duplicate", new Provider("talent"));
        refresh(bridge);
        assertFalse(bridge.available(skill));
        assertTrue(bridge.available(spell("target.gear", "magic")));
        registrations.remove(duplicate);
        refresh(bridge);
        assertTrue(bridge.available(skill));
        bridge.close();
        assertFalse(bridge.available(skill));
        assertThrows(IllegalStateException.class, () -> formula.evaluateWith(attributes::get, caster, target));
    }

    @Test void builtinMitigationOnlyDependsOnTheSelectedSchoolAndScalesBeforeModifiers() {
        var bridge = mixed("internal", """
                attribute-sources:
                  physical_defense: {service: gear, key: stats.Defense, scale: 2, offset: 50}
                """);
        var physical = spell("5", "physical");
        assertFalse(bridge.available(physical));
        assertTrue(bridge.available(spell("5", "magic")));
        var provider = new Provider("gear");
        register("Gear", provider);
        refresh(bridge);
        assertTrue(bridge.available(physical));
        var attrs = new Attributes((id, key) -> bridge.attribute(id, key, (a, k) -> DamagePipeline.DEFAULTS.get(k)));
        attrs.replace(target, "buff", List.of(new dev.tickstage.skill.core.combat.Modifier("physical_defense", 50, 1)));
        bridge.pipeline(attrs, hit -> {
            assertEquals(25, hit.amount());
            return DamageResult.unknown();
        }).apply(request);
        assertTrue(provider.hits.isEmpty());
        provider.defense = Double.MAX_VALUE;
        assertThrows(ArithmeticException.class, () -> attrs.get(target, "physical_defense"));
    }

    @Test void aServiceCannotReturnAValueAcrossUnregisterEvenIfTheSameObjectIsReregistered() {
        var gear = new Provider("gear");
        register("Gear", gear);
        var bridge = mixed("vanilla", "attribute-sources: {power: {service: gear, key: stats.Defense}}");
        gear.onRead = () -> {
            registrations.clear();
            register("Gear", gear);
            refresh(bridge);
        };
        assertThrows(IllegalStateException.class, () -> bridge.attribute(caster, "power", (id, key) -> fail()));
        gear.onRead = () -> { throw new NoClassDefFoundError("missing dependency"); };
        assertThrows(IllegalStateException.class, () -> bridge.attribute(caster, "power", (id, key) -> fail()));
        gear.onRead = () -> {};
        assertEquals(100, bridge.attribute(caster, "power", (id, key) -> fail()));
    }

    @Test void diagnosticsReportOnlyAffectedSkillsAndTrackFailuresWithoutReadingAnyValue() {
        var gear = new Provider("gear");
        gear.onRead = () -> fail("Listing routes must not read values");
        register("Equipment", gear);
        var bridge = mixed("internal", """
                attribute-sources:
                  power: {service: gear, key: stats.Defense, scale: 2, offset: 1}
                  magic_defense: {service: tank, key: stats.Defense}
                """);
        var primary = spell("caster.power", "physical");
        var magic = SkillFixture.enemy("magic", "Magic", 8, List.of(new Action.Damage(Formula.compile("1"), "magic")));
        var spells = List.of(magic, primary);
        var report = bridge.describe(spells);
        assertTrue(report.stream().anyMatch(line -> line.contains("未注册") && line.contains("tank")));
        assertTrue(report.contains("依赖 magic_defense 的技能 [magic]"));
        assertTrue(report.stream().anyMatch(line -> line.contains("就绪 Equipment") && line.contains("读取 0")));
        assertTrue(bridge.keys().containsAll(List.of("power", "attack", "magic_defense")));
        var values = new Attributes((id, key) -> bridge.attribute(id, key, (a, k) -> fail()));
        gear.onRead = () -> values.get(caster, "power");
        assertThrows(IllegalStateException.class, () -> values.inspect(caster, "power"));
        gear.onRead = () -> {};
        values.replace(caster, "buff", List.of(new dev.tickstage.skill.core.combat.Modifier("power", 3, 1.5)));
        assertEquals(new Attributes.Reading(201, 3, 1.5, 306), values.inspect(caster, "power"));
        register("Other", new Provider("gear"));
        refresh(bridge);
        report = bridge.describe(spells);
        assertTrue(report.stream().anyMatch(line -> line.contains("同名冲突") && line.contains("读取 2  异常 1")));
        assertTrue(report.contains("依赖 power 的技能 [hit]"));
    }

    @Test void selectingTheExistingProviderReusesItsSingleRegistration() {
        register("Stats", new Provider("combat"));
        var bridge = mixed("mapped", "attribute-sources: {power: {service: combat, key: stats.Defense}}");
        assertTrue(bridge.routes().listeners().isEmpty());
        assertEquals(100, bridge.attribute(caster, "power", (id, key) -> fail()));
        assertEquals(1, scans);
    }

    @Test void localModesIgnoreServicesAndOnlyInternalResolvesDefense() {
        pipeline(bridge("vanilla")).apply(request);
        pipeline(bridge("internal")).apply(request);
        assertEquals(0, scans);
        assertEquals(request, paper.getFirst());
        assertEquals(25, paper.getLast().amount());
        assertEquals(2, paper.size());
    }

    @Test void placeholderModeRequiresMappingsAndNeverCommitsWithoutItsPlugin() {
        var logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        var plugins = (PluginManager) Proxy.newProxyInstance(PluginManager.class.getClassLoader(),
                new Class<?>[]{PluginManager.class}, (proxy, method, args) -> {
                    assertEquals("getPlugin", method.getName());
                    assertEquals("PlaceholderAPI", args[0]);
                    return null;
                });
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
                new Class<?>[]{Server.class}, (proxy, method, args) -> {
                    assertEquals("getPluginManager", method.getName());
                    return plugins;
                });
        assertThrows(IllegalArgumentException.class,
                () -> AttributeSources.combat("config", "damage-mode: placeholder"));
        var bridge = new CombatBridge(services, logger, AttributeSources.combat("config",
                "damage-mode: placeholder\nattribute-mapping: {attack: '%stats_attack%'}"), server);
        assertFalse(bridge.available());
        assertFalse(bridge.delegated());
        assertThrows(IllegalStateException.class, () -> pipeline(bridge).apply(request));
        assertTrue(paper.isEmpty());
        assertEquals(0, scans);
        bridge.close();
        assertFalse(bridge.available());
    }

    @Test void mappedReadsLiveKeysAndCommitsResolvedAmountToPaperOnly() {
        var provider = new Provider("combat");
        register("Stats", provider);
        var bridge = bridge("mapped");
        var pipeline = pipeline(bridge);
        pipeline.apply(request);
        bridge.selector().serviceChanged(Runnable.class, false);
        assertEquals(50, paper.getFirst().amount());
        provider.defense = 0;
        pipeline.apply(request);
        assertEquals(100, paper.getLast().amount());
        assertEquals(7, bridge.attribute(caster, "health", (id, key) -> 7));
        provider.defense = Double.NaN;
        assertThrows(ArithmeticException.class, () -> pipeline.apply(request));
        provider.failure = new IllegalStateException("missing attribute");
        assertSame(provider.failure, assertThrows(IllegalStateException.class, () -> pipeline.apply(request)));
        assertEquals(2, paper.size());
        assertTrue(provider.hits.isEmpty());
        assertEquals(1, scans);
    }

    @Test void delegatedEclipseReceivesEachScaledHitExactlyOnce(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        var folder = java.nio.file.Files.createDirectories(root.resolve("packs")).resolve("eclipse");
        var sample = java.nio.file.Path.of("../examples/eclipse");
        try (var files = java.nio.file.Files.walk(sample)) {
            for (var file : files.toList()) java.nio.file.Files.copy(file, folder.resolve(sample.relativize(file)));
        }
        var packs = PackCatalog.load(new SkillCatalog.Loader(root.resolve("skills"), java.util.Map.of(),
                java.util.Set.of(), java.util.Set.of(), null, java.util.Set.of()));
        assertEquals(9, packs.apiOnly().size());
        var provider = new Provider("combat");
        register("Stats", provider);
        var delegated = pipeline(bridge("delegated"));
        var world = new RecipientPermitTest() {
            @Override public DamagePipeline damagePipeline(Attributes unused) { return delegated; }
            @Override public List<UUID> select(Search search) { return List.of(target); }
            @Override public boolean pointActive(UUID owner, dev.tickstage.skill.core.geometry.GroundPoint point) { return true; }
            @Override public boolean canReachGround(UUID owner, dev.tickstage.skill.core.geometry.GroundPoint point, double range) { return true; }
        };
        var point = new dev.tickstage.skill.core.geometry.GroundPoint(UUID.randomUUID(),
                new dev.tickstage.skill.core.projectile.Vec3(0, 0, 0), 0);
        try (var engine = new dev.tickstage.skill.core.SkillEngine(world)) {
            var api = new PaperSkillService(engine, () -> packs.catalog().skills(), () -> true);
            for (int level = 0; level <= 3; level++) {
                if (level > 0) for (int i = 0; i < 70; i++) {
                    engine.tick();
                    engine.tick();
                    assertEquals("ACCEPTED", api.trigger(caster, caster, "eclipse:miasma_pulse", 1,
                            () -> true, target::equals).name());
                }
                assertEquals(level, api.stacks(caster, target, "eclipse:erosion"));
                for (var entry : java.util.Map.of("afterglow",10, "brand",10, "comet",7, "lance",11,
                        "scythe",11, "totality",24, "undertow",14).entrySet()) {
                    var id = "eclipse:" + entry.getKey();
                    var cast = api.targetType(id).equals("point")
                            ? api.castAtTracked(caster, point, id, 1, () -> true, target::equals)
                            : api.castTracked(caster, null, id, 1, () -> true, target::equals);
                    assertNotNull(cast.handle(), id);
                    for (int i = 0; i < cast.handle().windupTicks() + 10; i++) engine.tick();
                    assertEquals(id, provider.hits.getLast().skillId());
                    assertEquals(entry.getValue() * (1 + .5 * level), provider.hits.getLast().amount());
                }
            }
            assertEquals(28, provider.hits.size());
            assertTrue(paper.isEmpty());
        }
    }

    @Test void delegatedPassesBaseHitAndAllOutcomesWithoutFallbackOrRetry() {
        var provider = new Provider("combat");
        register("Stats", provider);
        var pipeline = pipeline(bridge("delegated"));
        for (var outcome : List.of(DamageOutcome.unknown(), new DamageOutcome(Outcome.APPLIED, 4),
                new DamageOutcome(Outcome.CANCELLED, 0), new DamageOutcome(Outcome.IMMUNE, 0))) {
            provider.outcome = outcome;
            var result = pipeline.apply(request);
            assertEquals(outcome.outcome().name(), result.outcome().name());
            assertEquals(outcome.healthLost(), result.healthLost());
        }
        provider.outcome = null;
        assertThrows(NullPointerException.class, () -> pipeline.apply(request));
        provider.failure = new IllegalStateException("already applied");
        assertSame(provider.failure, assertThrows(IllegalStateException.class, () -> pipeline.apply(request)));
        assertEquals(6, provider.hits.size());
        assertTrue(provider.hits.stream().allMatch(request::equals));
        assertTrue(paper.isEmpty());
        assertEquals(1, scans);
    }

    @Test void refreshesOnRegistrationAndNeverSwitchesToAnotherOwner() {
        register("Unrelated", new Provider("other"));
        var bridge = bridge("delegated");
        var pipeline = pipeline(bridge);
        assertFalse(bridge.available());
        assertThrows(IllegalStateException.class, () -> pipeline.apply(request));
        var provider = new Provider("combat");
        var first = register("Stats", provider);
        bridge.selector().serviceChanged(first.getService(), true);
        assertEquals(1, scans);
        assertTrue(bridge.available());
        enabled = false;
        assertFalse(bridge.available());
        assertThrows(IllegalStateException.class, () -> pipeline.apply(request));
        enabled = true;
        var duplicate = register("Other", new Provider("combat"));
        bridge.selector().serviceChanged(duplicate.getService(), false);
        assertFalse(bridge.available());
        registrations.remove(first);
        bridge.selector().serviceChanged(first.getService(), false);
        assertFalse(bridge.available());
        assertThrows(IllegalStateException.class, () -> pipeline.apply(request));
        registrations.remove(duplicate);
        bridge.selector().serviceChanged(duplicate.getService(), false);
        assertFalse(bridge.available());
        var replacement = register("Stats", provider);
        bridge.selector().serviceChanged(replacement.getService(), false);
        assertTrue(bridge.available());
        pipeline.apply(request);
        assertEquals(List.of(request), provider.hits);
        bridge.close();
        bridge.selector().serviceChanged(replacement.getService(), false);
        assertFalse(bridge.available());
        assertThrows(IllegalStateException.class, () -> pipeline.apply(request));
        assertTrue(paper.isEmpty());
    }

    @Test void mappedReadsFollowSameOwnerReplacementsAndFailClosedAfterDisable() {
        register("Stats", new Provider("combat"));
        var bridge = bridge("mapped");
        assertEquals(100, bridge.attribute(target, "physical_defense", (id, key) -> fail()));
        registrations.clear();
        bridge.selector().serviceChanged(SkillCombatProvider.class, false);
        assertEquals(2, scans);
        assertThrows(IllegalStateException.class, () -> bridge.attribute(target, "physical_defense", (id, key) -> fail()));
        var changed = new Provider("combat");
        changed.defense = 45;
        register("Stats", changed);
        bridge.selector().serviceChanged(SkillCombatProvider.class, true);
        assertEquals(2, scans);
        assertEquals(45, bridge.attribute(target, "physical_defense", (id, key) -> fail()));
        bridge.close();
        assertThrows(IllegalStateException.class, () -> bridge.attribute(target, "physical_defense", (id, key) -> fail()));
    }

    @Test void missingProviderCannotSubstituteLocalMappedValuesOrCommitDirectly() {
        var bridge = bridge("mapped");
        assertThrows(IllegalStateException.class, () -> bridge.attribute(target, "physical_defense", (a, k) -> 10));
        assertEquals(10, bridge.attribute(target, "health", (a, k) -> 10));
        var foreign = new DamageRequest(caster, target, "hit", 5, "custom");
        assertThrows(IllegalStateException.class, () -> pipeline(bridge).apply(foreign));
        assertThrows(IllegalStateException.class, () -> bridge.submit(request));
        assertTrue(paper.isEmpty());
    }

    @Test void rejectsInvalidConfigurationAndInconsistentProviderResults() {
        assertThrows(IllegalArgumentException.class, () -> bridge("missing"));
        assertThrows(IllegalArgumentException.class, () -> new DamageOutcome(Outcome.APPLIED, -1));
        assertThrows(IllegalArgumentException.class, () -> new DamageOutcome(Outcome.CANCELLED, 1));
        assertThrows(IllegalArgumentException.class, () -> new DamageOutcome(Outcome.UNKNOWN, 0));
    }
}
