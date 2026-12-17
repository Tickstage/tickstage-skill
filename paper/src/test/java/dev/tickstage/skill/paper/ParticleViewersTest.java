package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class ParticleViewersTest {
    private static World world() {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (p, method, args) -> { throw new AssertionError("No entity scan: " + method); });
    }

    private final World first = world(), second = world();
    private int tick, scans, reads;
    private final List<Player> online = new ArrayList<>();
    private final Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
            new Class<?>[]{Server.class}, (p, method, args) -> switch (method.getName()) {
                case "getCurrentTick" -> tick;
                case "getOnlinePlayers" -> { scans++; yield online; }
                default -> throw new AssertionError(method);
            });
    private final ParticleViewers viewers = new ParticleViewers(server);

    private Player add(Supplier<Location> location) {
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "isOnline" -> true;
                    case "getLocation" -> { reads++; yield location.get(); }
                    default -> throw new AssertionError(method);
                });
        online.add(player);
        return player;
    }

    @Test void emptyServerAvoidsWorldAndEntityQueriesEvenForThousandsOfTrails() {
        var effects = new PaperEffects(server, 256, 8192);
        var start = new Vec3(1, 2, 3);
        var end = new Vec3(4, 5, 6);
        var id = UUID.randomUUID();
        for (int i = 0; i < 10_000; i++) effects.trail(id, start, end);
        effects.lightning(id, id);
        effects.guardRing(id);
        effects.groundRing(first, end);
        assertEquals(1, scans);
        assertEquals(0, reads);
        assertEquals(0, effects.sent());
        assertEquals(0, effects.skipped());
    }

    @Test void worldAndInclusiveBoundsFilterCandidatesWithoutResamplingTheSameTick() {
        add(() -> new Location(first, 60, 0, 0));
        var right = add(() -> new Location(first, 48, 0, 0));
        add(() -> new Location(second, 0, 0, 0));
        var left = add(() -> new Location(first, -48, 0, 0));
        var tied = add(() -> new Location(first, -48, 0, 8));
        for (int i = 0; i < 1000; i++) {
            var candidates = viewers.candidates(first, -48, 48);
            assertEquals(3, candidates.size());
            assertSame(left, candidates.get(0).player());
            assertSame(tied, candidates.get(1).player());
            assertSame(right, candidates.get(2).player());
        }
        assertEquals(1, viewers.candidates(second, -1, 1).size());
        assertEquals(0, viewers.candidates(first, -47.99, 47.99).size());
        assertEquals(1, scans);
        assertEquals(5, reads);
    }

    @Test void newTickAndSameTickTeleportOrDisconnectDiscardOldPositions() {
        var location = new Location(first, 0, 0, 0);
        add(() -> location);
        assertEquals(1, viewers.candidates(first, -1, 1).size());
        location.setX(100);
        tick++;
        assertTrue(viewers.candidates(first, -1, 1).isEmpty());
        location.setWorld(second);
        viewers.invalidate();
        assertTrue(viewers.candidates(first, 95, 105).isEmpty());
        assertEquals(1, viewers.candidates(second, 95, 105).size());
        online.clear();
        viewers.invalidate();
        assertFalse(viewers.any());
        assertEquals(4, scans);
        assertEquals(3, reads);
    }
}
