package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaShape;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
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

import static org.junit.jupiter.api.Assertions.*;

class PaperPartyTest {
    private final Map<UUID, LivingEntity> entities = new LinkedHashMap<>();
    private final Map<UUID, Team> membership = new LinkedHashMap<>();
    private int teamReads, traces;
    private final Scoreboard board = proxy(Scoreboard.class, (p, method, args) -> {
        assertEquals("getEntityTeam", method.getName());
        teamReads++;
        return membership.get(((Entity) args[0]).getUniqueId());
    });
    private final ScoreboardManager manager = proxy(ScoreboardManager.class, (p, method, args) -> {
        assertEquals("getMainScoreboard", method.getName());
        return board;
    });
    private final Server server = proxy(Server.class, (p, method, args) -> switch (method.getName()) {
        case "getEntity" -> entities.get(args[0]);
        case "getScoreboardManager" -> manager;
        default -> throw new AssertionError(method);
    });
    private final World world = proxy(World.class, (p, method, args) -> switch (method.getName()) {
        case "getNearbyEntities" -> nearby(args[1]);
        case "isChunkLoaded" -> true;
        case "rayTraceBlocks" -> {
            traces++;
            yield ((Vector) args[1]).getX() > 0 ? new RayTraceResult(new Vector(1, 1, 0)) : null;
        }
        default -> throw new AssertionError(method);
    });
    private final PaperCombatWorld combat = new PaperCombatWorld(server, null, null, null, null, null);
    private final PaperAreas areas = combat.areas();
    private final Actor caster = new Actor(Player.class, 0);
    private final Actor target = new Actor(Player.class, 2);
    private final AreaShape shape = new AreaShape.Sphere(5);

    @SuppressWarnings("unchecked")
    private List<LivingEntity> nearby(Object filter) {
        return entities.values().stream().filter((Predicate<Entity>) filter).toList();
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) ->
                method.getName().equals("equals") ? p == args[0] : handler.invoke(p, method, args)));
    }

    private void team(Actor... actors) {
        Team group = proxy(Team.class, (p, method, args) -> {
            assertEquals("hasEntity", method.getName());
            return membership.get(((Entity) args[0]).getUniqueId()) == p;
        });
        for (Actor actor : actors) membership.put(actor.id, group);
    }

    private final class Actor {
        final UUID id = new UUID(0, entities.size() + 1);
        World dimension = world;
        GameMode mode = GameMode.SURVIVAL;
        boolean valid = true, online = true, dead;

        Actor(Class<? extends LivingEntity> type, int x) {
            entities.put(id, proxy(type, (p, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getServer" -> server;
                case "getWorld" -> dimension;
                case "getGameMode" -> mode;
                case "isValid" -> valid;
                case "isDead" -> dead;
                case "isOnline" -> online;
                case "isInvulnerable" -> false;
                case "getBoundingBox" -> new BoundingBox(x - .25, 0, -.25, x + .25, 2, .25);
                default -> throw new AssertionError(method);
            }));
        }
    }

    private List<UUID> allies(boolean self) {
        return areas.select(search(caster.id, caster.id, caster.id, shape, 8, false, self ? AreaTarget.PARTY : AreaTarget.ALLIES));
    }

    @Test void unavailablePartyNeverFallsBackToScoreboardOrGrantsSelfBenefits() {
        team(caster, target);
        var offline = new PaperParty() {
            @Override public Predicate<Player> members(Player source) { return fail("Unavailable"); }
            @Override public boolean available() { return false; }
        };
        var query = new PaperCombatWorld(server, null, null, null, null, null, false, offline).areas();
        assertFalse(query.allied(caster.id, target.id));
        assertFalse(query.allied(caster.id, caster.id));
        assertTrue(query.select(search(caster.id, caster.id, caster.id, shape, 5, false, AreaTarget.PARTY)).isEmpty());
        assertEquals(0, teamReads);
    }

    @Test void unteamedPlayersOnlySeeThemselvesWhenRequested() {
        assertFalse(areas.allied(caster.id, target.id));
        assertTrue(areas.allied(caster.id, caster.id));
        assertTrue(allies(false).isEmpty());
        assertEquals(List.of(caster.id), allies(true));
        assertTrue(areas.select(search(caster.id, target.id, target.id, new AreaShape.Sphere(1), 8, false, AreaTarget.PARTY)).isEmpty());
    }

    @Test void mainScoreboardIsReadOncePerSelectionAndRecheckedAtDelivery() {
        var stranger = new Actor(Player.class, 1);
        var distant = new Actor(Player.class, 10);
        var mob = new Actor(Enemy.class, 3);
        team(caster, target, distant, mob);
        team(stranger);
        target.mode = GameMode.ADVENTURE;
        assertEquals(List.of(target.id), allies(false));
        assertEquals(1, teamReads);
        assertTrue(areas.allied(caster.id, target.id));
        assertTrue(areas.allied(caster.id, distant.id));
        assertFalse(areas.allied(caster.id, mob.id));
        assertFalse(areas.allied(mob.id, caster.id));
        assertTrue(areas.select(search(mob.id, mob.id, mob.id, shape, 8, false, AreaTarget.PARTY)).isEmpty());
        team(target, stranger);
        assertFalse(areas.allied(caster.id, target.id));
        assertEquals(List.of(caster.id), allies(true));
        assertEquals(List.of(mob.id), areas.select(search(caster.id, caster.id, caster.id, shape, 8, false, AreaTarget.ENEMIES)));
    }

    @Test void eligibilityIsSymmetricForOnlineLivingSurvivalAndAdventurePlayers() {
        team(caster, target);
        for (Actor participant : List.of(caster, target)) {
            participant.mode = GameMode.CREATIVE;
            assertExcluded();
            participant.mode = GameMode.SPECTATOR;
            assertExcluded();
            participant.mode = GameMode.ADVENTURE;
            assertTrue(areas.allied(caster.id, target.id));
            participant.online = false;
            assertExcluded();
            participant.online = true;
            participant.dead = true;
            assertExcluded();
            participant.dead = false;
            participant.valid = false;
            assertExcluded();
            participant.valid = true;
        }
        target.dimension = proxy(World.class, (p, method, args) -> fail("unexpected world access"));
        assertExcluded();
        assertTrue(areas.select(search(caster.id, target.id, target.id, shape, 8, false, AreaTarget.PARTY)).isEmpty());
        caster.mode = GameMode.CREATIVE;
        assertFalse(areas.allied(caster.id, caster.id));
    }

    private void assertExcluded() {
        assertFalse(areas.allied(caster.id, target.id));
        assertTrue(allies(false).isEmpty());
    }

    @Test void sameShapeOrderingLimitAndLineOfSightRulesApplyToAllies() {
        var farther = new Actor(Player.class, -4);
        var tie = new Actor(Player.class, -2);
        team(caster, target, farther, tie);
        assertEquals(List.of(caster.id, target.id, tie.id, farther.id), allies(true));
        assertEquals(List.of(target.id), areas.select(search(caster.id, caster.id, caster.id, shape, 1, false, AreaTarget.ALLIES)));
        assertEquals(List.of(tie.id), areas.select(search(caster.id, caster.id, caster.id, shape, 1, true, AreaTarget.ALLIES)));
        assertEquals(2, traces);
        assertEquals(List.of(caster.id, tie.id), areas.select(search(caster.id, caster.id, caster.id, shape, 2, true, AreaTarget.PARTY)));
        assertEquals(List.of(target.id), areas.select(search(caster.id, caster.id, target.id, new AreaShape.Sector(5, 2, 90), 8, false, AreaTarget.ALLIES)));
    }

    private static AreaQuery.Search search(UUID caster, UUID center, UUID aim, AreaShape shape,
                                           int limit, boolean sight, AreaTarget target) {
        return new AreaQuery.Search(caster, center, aim, null, null, shape, limit, sight, target, AreaQuery.Sort.NEAREST, id -> true);
    }
}
