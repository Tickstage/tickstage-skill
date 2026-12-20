package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.GameMode;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static dev.tickstage.skill.core.geometry.AreaTarget.*;
import static org.junit.jupiter.api.Assertions.*;

class PaperAimedAreasTest {
    private static final Vec3 EYE = new Vec3(2, 2, 2);
    private static final Aim EAST = new Aim(EYE, new Vec3(1, 0, 0));
    private final Map<UUID, LivingEntity> entities = new LinkedHashMap<>();
    private int queries, rays, partyReads;
    private boolean pvp, partyAvailable = true;
    private UUID teammate;
    private final Server server = proxy(Server.class, (p, method, args) -> {
        assertEquals("getEntity", method.getName());
        return entities.get(args[0]);
    });
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "getNearbyEntities" -> nearby((BoundingBox) args[0], args[1]);
        case "getPVP" -> pvp;
        case "isChunkLoaded" -> (int) args[0] == 0;
        case "rayTraceBlocks" -> {
            rays++;
            var start = (Location) args[0];
            assertSame(p, start.getWorld());
            assertEquals(new Vector(EYE.x(), EYE.y(), EYE.z()), start.toVector());
            yield ((Vector) args[1]).getZ() == 0 ? new RayTraceResult(start.toVector()) : null;
        }
        default -> throw new AssertionError(method);
    });
    private final PaperParty party = new PaperParty() {
        @Override public boolean available() { return partyAvailable; }
        @Override public Predicate<Player> members(Player caster) {
            partyReads++;
            return player -> player.getUniqueId().equals(teammate);
        }
    };
    private final PaperAreas areas = new PaperCombatWorld(server, null, null, null, null, null, true, party).areas();
    private final Actor caster = new Actor(Player.class, 2, 1.4, 2);

    @SuppressWarnings("unchecked")
    private List<LivingEntity> nearby(BoundingBox bounds, Object filter) {
        queries++;
        return entities.values().stream().filter((Predicate<Entity>) filter)
                .filter(actor -> bounds.overlaps(actor.getBoundingBox())).toList();
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) ->
                method.getName().equals("equals") ? p == args[0] : handler.invoke(p, method, args)));
    }

    private final class Actor {
        final UUID id = new UUID(0, entities.size() + 1);
        World dimension = world;
        boolean valid = true, online = true, dead, invulnerable;
        GameMode mode = GameMode.SURVIVAL;

        Actor(Class<? extends LivingEntity> type, double x, double y, double z) {
            entities.put(id, proxy(type, (p, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getWorld" -> dimension;
                case "isValid" -> valid;
                case "isDead" -> dead;
                case "isOnline" -> online;
                case "getGameMode" -> mode;
                case "isInvulnerable" -> invulnerable;
                case "getBoundingBox" -> new BoundingBox(x - .25, y - 1, z - .25, x + .25, y + 1, z + .25);
                default -> throw new AssertionError(method);
            }));
        }
    }

    @Test void rankedMobSelectionFiltersBeforeNearestAndFarthestLimit() {
        var boss = new Actor(Enemy.class, 2, 2, 2);
        var low = new Actor(Player.class, 5, 2, 2);
        var far = new Actor(Player.class, 7, 2, 2);
        var denied = new Actor(Player.class, 8, 2, 2);
        caster.mode = GameMode.SPECTATOR;
        var area = new AreaShape.Sphere(12);
        var permission = (Predicate<UUID>) id -> !id.equals(denied.id);
        assertEquals(List.of(far.id), areas.select(new AreaQuery.Search(boss.id, boss.id, boss.id,
                EAST, null, area, 1, false, MOB_PLAYERS, AreaQuery.Sort.FARTHEST, permission)));
        assertEquals(List.of(low.id), areas.select(new AreaQuery.Search(boss.id, boss.id, boss.id,
                EAST, null, area, 1, false, MOB_PLAYERS, AreaQuery.Sort.NEAREST, permission)));
    }

    @Test void sectorUsesCapturedEyeHeightAndDirectionAndTestsCandidateCenters() {
        var front = new Actor(Enemy.class, 5, 2, 2);
        new Actor(Enemy.class, 4, 1.4, 2);
        new Actor(Enemy.class, 1, 2, 2);
        new Actor(Enemy.class, 2, 2, 4);
        var sector = new AreaShape.Sector(3, .25, 60);
        assertEquals(List.of(front.id), aimed(caster.id, EAST, sector, 4, false, ENEMIES));
        var up = new Aim(EYE, new Vec3(0, 1, 0));
        assertTrue(aimed(caster.id, up, sector, 4, false, ENEMIES).isEmpty());
        assertEquals(1, queries);
        assertEquals(0, rays);
    }

    @Test void pitchedConeUsesFullAxisAndFiltersBeforeApplyingTheLimit() {
        var aim = new Aim(EYE, new Vec3(1, 1, 0));
        var shape = new AreaShape.Cone(8, 0.5);
        new Actor(Enemy.class, 3, 2, 2);
        new Actor(Enemy.class, 3, 3, 2).invulnerable = true;
        new Actor(Enemy.class, 3, 3, 2).dead = true;
        new Actor(Enemy.class, 3, 3, 2).dimension = proxy(World.class, (p, m, a) -> fail());
        new Actor(Player.class, 3, 3, 2);
        var far = new Actor(Enemy.class, 6, 6, 2);
        var near = new Actor(Enemy.class, 4, 4, 2);
        assertEquals(List.of(near.id), aimed(caster.id, aim, shape, 1, false, ENEMIES));
        assertEquals(List.of(near.id, far.id), aimed(caster.id, aim, shape, 2, false, ENEMIES));
    }

    @Test void raysStartAtTheEyeSkipUnloadedPathsAndSelectTheNextVisibleTarget() {
        var blocked = new Actor(Enemy.class, 4, 2, 2);
        var visible = new Actor(Enemy.class, 6, 2, 3);
        var unloaded = new Actor(Enemy.class, 20, 2, 3);
        var shape = new AreaShape.Sector(24, 2, 90);
        assertEquals(List.of(visible.id), aimed(caster.id, EAST, shape, 4, true, ENEMIES));
        assertEquals(2, rays);
        assertEquals(List.of(blocked.id, visible.id, unloaded.id), aimed(caster.id, EAST, shape, 4, false, ENEMIES));
        assertEquals(2, rays);
    }

    @Test void aimedFriendlyQueriesRetainPartyEligibilityAndSelfInclusion() {
        var friend = new Actor(Player.class, 4, 2, 2);
        teammate = friend.id;
        new Actor(Player.class, 3, 2, 2);
        new Actor(Enemy.class, 3, 2, 2);
        var shape = new AreaShape.Sphere(5);
        assertEquals(List.of(friend.id), aimed(caster.id, EAST, shape, 4, false, ALLIES));
        assertEquals(List.of(caster.id, friend.id), aimed(caster.id, EAST, shape, 4, false, PARTY));
        assertEquals(2, partyReads);
        friend.mode = GameMode.CREATIVE;
        assertTrue(aimed(caster.id, EAST, shape, 4, false, ALLIES).isEmpty());
        partyAvailable = false;
        assertTrue(aimed(caster.id, EAST, shape, 4, false, PARTY).isEmpty());
        assertEquals(3, partyReads);
    }

    @Test void optedInEnemyCastersRespectPlayerProtectionInBothWorldModes() {
        var monster = new Actor(Enemy.class, 2, 1.4, 2);
        var player = new Actor(Player.class, 4, 2, 2);
        var cone = new AreaShape.Cone(5, 1);
        assertEquals(List.of(player.id), aimed(monster.id, EAST, cone, 4, false, ENEMIES));
        pvp = true;
        assertEquals(List.of(player.id), aimed(monster.id, EAST, cone, 4, false, ENEMIES));
        player.mode = GameMode.CREATIVE;
        assertTrue(aimed(monster.id, EAST, cone, 4, false, ENEMIES).isEmpty());
        assertTrue(aimed(monster.id, EAST, cone, 4, false, ALLIES).isEmpty());
    }

    @Test void missingDeadOfflineOrInvalidSourcesDoNotQueryTheWorld() {
        var shape = new AreaShape.Sphere(4);
        assertTrue(aimed(UUID.randomUUID(), EAST, shape, 4, false, ENEMIES).isEmpty());
        caster.dead = true;
        assertTrue(aimed(caster.id, EAST, shape, 4, false, ENEMIES).isEmpty());
        caster.dead = false;
        caster.online = false;
        assertTrue(aimed(caster.id, EAST, shape, 4, false, PARTY).isEmpty());
        caster.online = true;
        caster.valid = false;
        assertTrue(aimed(caster.id, EAST, shape, 4, false, ENEMIES).isEmpty());
        assertEquals(0, queries);
    }

    private List<UUID> aimed(UUID caster, Aim aim, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        return areas.select(new AreaQuery.Search(caster, caster, caster, aim, null, shape, limit, sight,
                target, AreaQuery.Sort.NEAREST, id -> true));
    }
}
