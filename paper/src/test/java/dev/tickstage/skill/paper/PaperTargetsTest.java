package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.combat.Attributes;
import org.bukkit.GameMode;
import org.bukkit.damage.DamageSource;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.SimpleServicesManager;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class PaperTargetsTest {
    private final List<LivingEntity> actors = new ArrayList<>();
    private boolean pvp = true;
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "getPVP" -> pvp;
        case "rayTrace" -> candidates(args[args.length - 1]).stream().findFirst()
                .map(entity -> new RayTraceResult(new Vector(), entity)).orElse(null);
        case "getNearbyEntities", "getNearbyLivingEntities" -> candidates(args[args.length - 1]);
        case "isChunkLoaded" -> true;
        case "rayTraceBlocks" -> null;
        default -> throw new AssertionError(method);
    });
    private final Server server = proxy(Server.class, (p, method, args) -> {
        assertEquals("getEntity", method.getName());
        return actors.stream().filter(entity -> entity.getUniqueId().equals(args[0])).findFirst().orElse(null);
    });
    private final Actor monster = new Actor(Enemy.class, 0);
    private final Actor ally = new Actor(Enemy.class, 1);
    private final Actor player = new Actor(Player.class, 2);
    private final Actor next = new Actor(Player.class, 3);
    private final PaperCombatWorld enabled = new PaperCombatWorld(server, null, null, null, null, null, true);
    private final PaperCombatWorld disabled = new PaperCombatWorld(server, null, null, null, null, null);

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) ->
                method.getName().equals("equals") ? p == args[0] : handler.invoke(p, method, args)));
    }

    @SuppressWarnings("unchecked")
    private List<LivingEntity> candidates(Object predicate) {
        return actors.stream().filter((Predicate<Entity>) predicate).toList();
    }

    private final class Actor {
        final UUID id = UUID.randomUUID();
        final LivingEntity entity;
        World dimension = world;
        Runnable received = () -> fail("Unexpected damage");
        GameMode mode = GameMode.SURVIVAL;
        boolean valid = true, dead, invulnerable, admin, online = true;

        Actor(Class<? extends LivingEntity> type, int z) {
            entity = proxy(type, (p, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getHealth" -> 20d;
                case "getAbsorptionAmount" -> 0d;
                case "getNoDamageTicks", "getMaximumNoDamageTicks" -> 0;
                case "damage" -> { received.run(); yield null; }
                case "getWorld" -> dimension;
                case "getGameMode" -> mode;
                case "isValid" -> valid;
                case "isDead" -> dead;
                case "isOnline" -> online;
                case "isInvulnerable" -> invulnerable;
                case "hasPermission" -> admin && args[0].equals(TickstageSkillPlugin.ADMIN);
                case "getEyeLocation", "getLocation" -> new Location(dimension, 0, 1, z);
                case "getBoundingBox" -> new BoundingBox(-.25, 0, z - .25, .25, 2, z + .25);
                case "hasLineOfSight" -> true;
                default -> throw new AssertionError(method);
            });
            actors.add(entity);
        }
    }

    private List<UUID> area(PaperCombatWorld combat, Actor caster) {
        return combat.areas().select(new AreaQuery.Search(caster.id, caster.id, caster.id, null, null, new AreaShape.Sphere(5), 8, false, AreaTarget.ENEMIES, AreaQuery.Sort.NEAREST, id -> true));
    }

    private UUID trace(PaperCombatWorld combat, Actor caster, Set<UUID> excluded) {
        return combat.projectileWorld().trace(caster.id, new Vec3(0, 1, 0), new Vec3(0, 1, 4), 0, excluded)
                .map(hit -> hit.target()).orElse(null);
    }

    @Test void directAllyTargetingChecksThePartyEvenForAdminsAndDoesNotChangeHostileAim() {
        pvp = false;
        player.admin = true;
        var members = new java.util.HashSet<>(Set.of(next.id));
        var host = new PaperCombatWorld(server, null, null, null, null, null, false,
                source -> candidate -> members.contains(candidate.getUniqueId()));
        assertSame(next.entity, host.aimAlly(player.entity, 5));
        assertFalse(host.canAssist(player.id, player.id, 5));
        assertTrue(host.canAssist(player.id, next.id, 1));
        assertFalse(host.canAssist(player.id, next.id, 0.9));
        assertFalse(host.canTarget(player.id, player.id, next.id, 5));
        assertSame(monster.entity, PaperCombatWorld.aim(player.entity, 5));
        members.clear();
        assertFalse(host.canAssist(player.id, next.id, 5));
        assertNull(host.aimAlly(player.entity, 5));
        assertNull(host.aimAlly(ally.entity, 5));
    }

    @Test void defaultAndOptInAgreeAcrossAllAutomaticQueries() {
        assertSame(ally.entity, PaperCombatWorld.aim(monster.entity, 5));
        assertSame(player.entity, PaperCombatWorld.aim(monster.entity, 5, true));
        assertEquals(List.of(ally.id), area(disabled, monster));
        assertEquals(List.of(player.id, next.id), area(enabled, monster));
        assertEquals(ally.id, trace(disabled, monster, Set.of()));
        assertEquals(player.id, trace(enabled, monster, Set.of()));
        assertEquals(next.id, trace(enabled, monster, Set.of(player.id)));
        assertEquals(ally.id, disabled.nearestEnemy(monster.id, monster.id, 5, Set.of()).orElseThrow());
        assertEquals(next.id, enabled.nearestEnemy(monster.id, player.id, 5, Set.of(player.id)).orElseThrow());
    }

    @Test void nonEnemyLivingCastersContinueToTargetOnlyMonsters() {
        var neutral = new Actor(LivingEntity.class, 4);
        assertSame(monster.entity, PaperCombatWorld.aim(neutral.entity, 5, true));
        assertEquals(List.of(ally.id, monster.id), area(enabled, neutral));
        assertEquals(monster.id, trace(enabled, neutral, Set.of()));
        assertEquals(ally.id, enabled.nearestEnemy(neutral.id, neutral.id, 5, Set.of()).orElseThrow());
    }

    @Test void playerAutoTargetingNeverUsesAdminOverride() {
        assertFalse(enabled.canTarget(player.id, player.id, next.id, 5));
        player.admin = true;
        assertTrue(enabled.canTarget(player.id, player.id, next.id, 5));
        assertSame(monster.entity, PaperCombatWorld.aim(player.entity, 5, true));
        assertEquals(List.of(ally.id, monster.id), area(enabled, player));
        assertEquals(ally.id, trace(enabled, player, Set.of(monster.id)));
        assertTrue(enabled.nearestEnemy(player.id, next.id, 5, Set.of(monster.id, ally.id)).isEmpty());
        pvp = false;
        assertFalse(enabled.canTarget(player.id, player.id, next.id, 5));
        assertEquals(List.of(ally.id, monster.id), area(enabled, player));
    }

    @Test void rejectsStaleOrProtectedPlayersBeforeDamageAndInEverySelectionPath() {
        next.mode = GameMode.SPECTATOR;
        assertTrue(enabled.canTarget(monster.id, monster.id, player.id, 5));
        player.mode = GameMode.ADVENTURE;
        assertEquals(List.of(player.id), area(enabled, monster));
        player.mode = GameMode.CREATIVE;
        assertNoPlayer();
        player.mode = GameMode.SURVIVAL;
        player.invulnerable = true;
        assertNoPlayer();
        player.invulnerable = false;
        player.online = false;
        assertNoPlayer();
        player.online = true;
        player.dead = true;
        assertNoPlayer();
        player.dead = false;
        player.valid = false;
        assertNoPlayer();
        player.valid = true;
        player.dimension = proxy(World.class, (p, method, args) -> fail("other world"));
        assertNoPlayer();
        player.dimension = world;
        pvp = false;
        assertTrue(enabled.canTarget(monster.id, monster.id, player.id, 5));
        assertFalse(disabled.canTarget(monster.id, monster.id, player.id, 5));
        assertSame(player.entity, PaperCombatWorld.aim(monster.entity, 5, true));
        assertEquals(List.of(player.id), area(enabled, monster));
        assertEquals(player.id, trace(enabled, monster, Set.of()));
        assertEquals(player.id, enabled.nearestEnemy(monster.id, monster.id, 5, Set.of()).orElseThrow());
        var neutral = new Actor(LivingEntity.class, 4);
        assertFalse(enabled.canTarget(neutral.id, neutral.id, player.id, 5));
    }

    private void assertNoPlayer() {
        assertFalse(enabled.canTarget(monster.id, monster.id, player.id, 5));
        assertNull(PaperCombatWorld.aim(monster.entity, 5, true));
        assertTrue(area(enabled, monster).isEmpty());
        assertTrue(enabled.nearestEnemy(monster.id, monster.id, 5, Set.of()).isEmpty());
        assertNull(trace(enabled, monster, Set.of()));
        assertEquals(DamageResult.unknown(), enabled.damage(new DamageRequest(monster.id, player.id, "strike", 4, "physical")));
    }

    @Test void disallowsSelfHitsAndRechecksCasterEligibility() {
        assertFalse(disabled.canTarget(monster.id, monster.id, monster.id, 5));
        assertTrue(disabled.canTarget(monster.id, monster.id, ally.id, 5));
        assertFalse(enabled.canTarget(monster.id, monster.id, ally.id, 5));
        assertEquals(DamageResult.unknown(), enabled.damage(new DamageRequest(monster.id, ally.id, "strike", 4, "physical")));
        monster.dead = true;
        assertNoPlayer();
    }

    @Test void mobPlayersIsExplicitAndRespectsProtection() {
        var aim = new Aim(new Vec3(0, 1, 0), new Vec3(0, 0, 1));
        var shape = new AreaShape.Sector(7, 8, 90);
        var query = disabled.areas();
        assertEquals(List.of(ally.id), query.select(aimed(monster.id, aim, shape, AreaTarget.ENEMIES)));
        assertEquals(List.of(player.id, next.id), query.select(aimed(monster.id, aim, shape, AreaTarget.MOB_PLAYERS)));
        player.admin = true;
        assertTrue(query.select(aimed(player.id, aim, shape, AreaTarget.MOB_PLAYERS)).isEmpty());
        player.mode = GameMode.CREATIVE;
        next.invulnerable = true;
        assertTrue(query.select(aimed(monster.id, aim, shape, AreaTarget.MOB_PLAYERS)).isEmpty());
        player.mode = GameMode.ADVENTURE;
        assertEquals(List.of(player.id), query.select(aimed(monster.id, aim, shape, AreaTarget.MOB_PLAYERS)));
        pvp = false;
        assertEquals(List.of(player.id), query.select(aimed(monster.id, aim, shape, AreaTarget.MOB_PLAYERS)));
        assertTrue(query.select(aimed(player.id, aim, shape, AreaTarget.MOB_PLAYERS)).isEmpty());
    }

    @Test void warningFollowsBothEdgesAndArcForEveryFacing() {
        var shape = new AreaShape.Sector(7, 8, 90);
        var zero = new Vec3(0, 0, 0);
        for (var direction : List.of(new Vec3(1, 0, 0), new Vec3(-1, 1, -1), new Vec3(0, 0, 1))) {
            for (int i = 1; i < PaperEffects.RING_POINTS; i++) {
                var point = PaperEffects.sectorOffset(shape, direction, i).multiply(7);
                assertTrue(shape.contains(zero, direction, point.multiply(.999999)));
                if (i >= 8 && i <= 24) assertEquals(7, point.length(), 1e-8);
                else assertEquals(Math.sqrt(.5), (point.x() * direction.x() + point.z() * direction.z())
                        / point.length() / Math.hypot(direction.x(), direction.z()), 1e-8);
            }
        }
    }

    @SuppressWarnings("removal")
    @Test void enemyDamageStillRunsThroughNativeCancellationWithPvpDisabled() {
        pvp = false;
        var logger = java.util.logging.Logger.getAnonymousLogger();
        var bridge = new CombatBridge(new SimpleServicesManager(), logger, AttributeSources.combat("config", ""), null);
        var watch = bridge.watch();
        watch.start(monster.id);
        var source = proxy(DamageSource.class, (p, m, args) -> monster.entity);
        player.received = () -> {
            var event = new EntityDamageByEntityEvent(monster.entity, player.entity,
                    EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 6);
            event.setCancelled(true);
            watch.damage(event);
        };
        for (boolean global : List.of(false, true)) {
            var host = new PaperCombatWorld(server, logger, bridge, null, null, null, global);
            var pipeline = host.damagePipeline(new Attributes((id, key) -> 0));
            pipeline.apply(new DamageRequest(monster.id, player.id, "strike", 6, "raw", 1, 0, !global));
            assertTrue(watch.describe().getLast().contains("MONITOR 观测到取消"));
        }
        assertTrue(watch.describe().getFirst().contains("取消 2"));
        player.received = () -> fail("Unauthorized native damage");
        var host = new PaperCombatWorld(server, logger, bridge, null, null, null);
        assertEquals(DamageResult.unknown(), host.damage(new DamageRequest(monster.id, player.id, "strike", 6, "raw")));
        player.invulnerable = true;
        assertEquals(DamageResult.unknown(), host.damage(new DamageRequest(monster.id, player.id, "strike", 6, "raw", 1, 0, true)));
    }

    private static AreaQuery.Search aimed(UUID owner, Aim aim, AreaShape shape, AreaTarget target) {
        return new AreaQuery.Search(owner, owner, owner, aim, null, shape, 8, true, target, AreaQuery.Sort.NEAREST, id -> true);
    }
}
