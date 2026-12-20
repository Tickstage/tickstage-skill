package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.motion.MotionSpec;
import io.papermc.paper.entity.TeleportFlag;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.SimpleServicesManager;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PaperDisplacementTest {
    private static <T> T stub(Class<T> type, InvocationHandler calls) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) ->
                m.getName().equals("equals") ? p == a[0] : calls.invoke(p, m, a)));
    }

    private final UUID owner = UUID.randomUUID(), target = UUID.randomUUID(), dimension = UUID.randomUUID();
    private boolean invulnerable, dead, offline, wall, cancelled, blockTeleport, unloaded;
    private double health = 20, loss, healed;
    private int teleports, sweeps;
    private GameMode mode = GameMode.SURVIVAL;
    private final WorldBorder border = stub(WorldBorder.class, (p,m,a) -> switch (m.getName()) {
        case "getCenter" -> new Location(null, 0, 0, 0);
        case "getSize" -> 200d;
        default -> fail(m.toString());
    });
    private final World world = stub(World.class, (p,m,a) -> switch (m.getName()) {
        case "getUID" -> dimension;
        case "getPVP" -> false;
        case "getMinHeight" -> -64;
        case "getMaxHeight" -> 320;
        case "getWorldBorder" -> border;
        case "isChunkLoaded" -> !unloaded || (int)a[0] < 1;
        case "getNearbyEntities" -> List.of(this.player);
        case "rayTraceBlocks" -> new org.bukkit.util.RayTraceResult(
                new org.bukkit.util.Vector(6,1,0), org.bukkit.block.BlockFace.UP);
        default -> fail(m.toString());
    });
    private Location at = new Location(world, 6, 1, 0, 45, -13);
    private final Enemy mob = stub(Enemy.class, (p,m,a) -> switch (m.getName()) {
        case "getUniqueId" -> owner;
        case "getServer" -> this.server;
        case "getEyeLocation" -> new Location(world, 0, 2.6, 0);
        case "getLocation" -> new Location(world, 0, 1, 0);
        case "hasLineOfSight" -> !wall;
        case "isDead" -> false;
        case "isValid" -> true;
        case "getWorld" -> world;
        case "getWidth" -> .6;
        case "getBoundingBox" -> new BoundingBox(-.3,1,-.3,.3,2.8,.3);
        case "heal" -> { healed += (double)a[0]; yield null; }
        default -> fail(m.toString());
    });
    private final Player player = stub(Player.class, (p,m,a) -> switch (m.getName()) {
        case "getUniqueId" -> target;
        case "isDead" -> dead;
        case "isValid", "hasPermission" -> true;
        case "isOnline" -> !offline;
        case "isInvulnerable" -> invulnerable;
        case "getGameMode" -> mode;
        case "getWorld" -> at.getWorld();
        case "getLocation" -> at.clone();
        case "getWidth" -> .6;
        case "getBoundingBox" -> new BoundingBox(at.getX()-.3,1,-.3,at.getX()+.3,2.8,.3);
        case "isInsideVehicle" -> false;
        case "getPassengers" -> List.of();
        case "getHealth" -> health;
        case "getAbsorptionAmount" -> 0d;
        case "getNoDamageTicks", "getMaximumNoDamageTicks" -> 0;
        case "damage" -> { receive(); yield null; }
        case "wouldCollideUsing" -> { sweeps++; yield wall; }
        case "teleport" -> {
            assertEquals(PlayerTeleportEvent.TeleportCause.PLUGIN, a[1]);
            assertEquals(Set.of(TeleportFlag.Relative.values()), Set.of((TeleportFlag[])a[2]));
            teleports++;
            if (blockTeleport) yield false;
            at = (Location)a[0];
            yield true;
        }
        default -> fail(m.toString());
    });
    private final Server server = stub(Server.class, (p,m,a) -> switch (m.getName()) {
        case "isPrimaryThread" -> true;
        case "getEntity" -> target.equals(a[0]) ? player : owner.equals(a[0]) ? mob : null;
        default -> fail(m.toString());
    });
    private final Logger logger = Logger.getAnonymousLogger();
    private final CombatBridge bridge = new CombatBridge(new SimpleServicesManager(), logger, AttributeSources.combat("test", ""), server);
    private final PaperCombatWorld combat = new PaperCombatWorld(server, logger, bridge, null, null, () -> {});
    private final SkillEngine engine = new SkillEngine(combat);

    @SuppressWarnings("removal")
    private void receive() {
        var source = stub(DamageSource.class, (p,m,a) -> mob);
        var event = new EntityDamageByEntityEvent(mob, player, EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 10);
        event.setCancelled(cancelled);
        bridge.watch().damage(event);
        health -= loss;
    }

    private void cast(String effects) {
        var skill = new SkillCompiler().compile("wave", """
                id: test:wave
                target: self
                release: [{area: {at: caster, target: mob_players, sight: false, radius: 20, effects: %s}}]
                """.formatted(effects));
        assertEquals(CastResult.ACCEPTED, engine.trigger(owner, owner, null, skill, 1, () -> true, target::equals));
    }

    @AfterEach void close() { engine.close(); }

    @Test void directedMobCounterUsesPaperTargetPolicyAndSameBridgeOnPvpDisabledWorld() {
        var skill = new SkillCompiler().compile("counter", """
                id: test:counter
                target: {type: mob_player, range: 12}
                release: [{damage: 4}]
                """);
        var service = new PaperSkillService(engine, () -> java.util.Map.of(skill.id(), skill), () -> true,
                new CastMetrics(engine, 4), bridge.watch());
        assertEquals("enemy", service.targetType(skill.id()));
        var reject = dev.tickstage.skill.paper.api.TickstageSkillApi.Result.INVALID_TARGET;
        loss = 4;
        assertEquals(reject, service.trigger(owner, target, skill.id(), 1, () -> true, id -> false));
        assertEquals(reject, service.trigger(target, owner, skill.id(), 1, () -> true, owner::equals));
        mode = GameMode.CREATIVE;
        assertEquals(reject, service.trigger(owner, target, skill.id(), 1, () -> true, target::equals));
        mode = GameMode.SURVIVAL;
        wall = true;
        assertEquals(reject, service.trigger(owner, target, skill.id(), 1, () -> true, target::equals));
        wall = false;
        at.setX(13);
        assertEquals(reject, service.trigger(owner, target, skill.id(), 1, () -> true, target::equals));
        at.setX(6);
        assertEquals(20, health);
        assertEquals(dev.tickstage.skill.paper.api.TickstageSkillApi.Result.ACCEPTED,
                service.trigger(owner, target, skill.id(), 1, () -> true, target::equals));
        assertEquals(16, health);
    }

    @Test void cancelledOrZeroHealthLossCannotDriveFollowups() {
        String hit = "{damage: {amount: 10, lifeSteal: 0.5, onDamage: [{knockback: 4}]}}";
        cancelled = true;
        loss = 1;
        cast("[" + hit + "]");
        assertEquals(0, engine.activeMotions());
        assertEquals(0, healed);
        cancelled = false;
        loss = 0;
        cast("[" + hit + "]");
        assertEquals(0, engine.activeMotions());
        assertEquals(0, healed);
        cancelled = true;
        cast("[" + hit + ", {pull: 4}]");
        engine.tick();
        assertEquals(5, at.getX());
        cancelled = false;
        loss = 4;
        cast("[" + hit + "]");
        engine.tick();
        assertEquals(6, at.getX());
        assertEquals(2, healed);
    }

    @Test void preservesCurrentLookAndRejectsAnyNonExplicitPlayerDisplacement() {
        mode = GameMode.ADVENTURE;
        assertTrue(combat.motionWorld().frame(owner, target, MotionSpec.Kind.PULL).isEmpty());
        assertTrue(combat.motionWorld().mobPlayerFrame(target, owner).isEmpty());
        cast("[{pull: 4}]");
        engine.tick();
        at.setYaw(106);
        at.setPitch(15);
        engine.tick();
        assertEquals(4, at.getX());
        assertEquals(106, at.getYaw());
        assertEquals(15, at.getPitch());
        assertEquals(1, at.getY());
        assertEquals(2, teleports);
    }

    @Test void stopsBeforeProtectedOrUnavailableStep() {
        for (int i = 0; i < 7; i++) {
            at = new Location(world, 6, 1, 0);
            mode = GameMode.SURVIVAL;
            dead = offline = invulnerable = wall = false;
            cast("[{pull: 4}]");
            assertEquals(1, engine.activeMotions());
            switch (i) {
                case 0 -> mode = GameMode.CREATIVE;
                case 1 -> mode = GameMode.SPECTATOR;
                case 2 -> dead = true;
                case 3 -> offline = true;
                case 4 -> invulnerable = true;
                case 5 -> wall = true;
                case 6 -> at.setWorld(stub(World.class, (p,m,a) -> fail(m.toString())));
            }
            engine.tick();
            assertEquals(0, engine.activeMotions());
            assertEquals(0, teleports);
        }
    }

    @Test void bothPublicTriggersStopAtFourthStepWhenEitherPolicyFails() {
        var compiler = new SkillCompiler();
        var wave = compiler.compile("wind", """
                id: wind
                target: self
                release: [{area: {at: caster, target: mob_players, radius: 12, sight: false, effects: [{pull: 4}]}}]
                """);
        var pool = compiler.compile("pool", """
                id: pool
                target: point
                release:
                  - zone:
                      at: point
                      target: mob_players
                      sight: false
                      radius: 8
                      duration: 20t
                      interval: 4t
                      onEnter: [{pull: 4}]
                      onPulse: [{pull: 4}]
                """);
        var point = new dev.tickstage.skill.core.geometry.GroundPoint(dimension,
                new dev.tickstage.skill.core.projectile.Vec3(6,1,0), 0);
        dev.tickstage.skill.paper.api.TickstageSkillApi api = new PaperSkillService(engine,
                () -> java.util.Map.of("wind", wave, "pool", pool), () -> true);
        for (boolean field : List.of(false, true)) {
            for (boolean revokeOwner : List.of(false, true)) {
                at.setX(6);
                var valid = new java.util.concurrent.atomic.AtomicBoolean(true);
                java.util.function.BooleanSupplier permit = () -> !revokeOwner || valid.get();
                java.util.function.Predicate<UUID> recipients = id -> {
                    if (!revokeOwner && !valid.get()) throw new IllegalStateException("Protection unavailable");
                    return id.equals(target);
                };
                var result = field ? api.triggerAt(owner, point, "pool", 1, permit, recipients)
                        : api.trigger(owner, owner, "wind", 1, permit, recipients);
                assertEquals("ACCEPTED", result.name());
                for (int i = 0; i < 3; i++) engine.tick();
                assertEquals(3, at.getX());
                valid.set(false);
                for (int i = 0; i < 6; i++) engine.tick();
                assertEquals(3, at.getX());
                assertEquals(0, engine.activeMotions());
                api.resetEncounter(owner);
                assertEquals(0, engine.activeZones());
            }
        }
    }

    @Test void neverLoadsNeighbourChunkOrRetriesCancelledTeleport() {
        at.setX(14);
        unloaded = true;
        cast("[{knockback: 4}]");
        engine.tick();
        assertEquals(0, sweeps);
        assertEquals(0, teleports);
        assertEquals(0, engine.activeMotions());
        unloaded = false;
        blockTeleport = true;
        cast("[{knockback: 4}]");
        engine.tick();
        engine.tick();
        assertEquals(1, teleports);
        assertEquals(0, engine.activeMotions());
    }
}
