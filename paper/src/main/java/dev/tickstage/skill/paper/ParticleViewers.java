package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Lazily sample online players once per combat tick, without querying nearby mobs or displays. */
final class ParticleViewers implements Listener {
    record Viewer(Player player, Vec3 position) {}
    private static final Comparator<Viewer> BY_X = Comparator.comparingDouble(v -> v.position.x());
    private final Server server;
    private final Map<World, List<Viewer>> worlds = new IdentityHashMap<>();
    private int sampledTick;
    private boolean ready;

    ParticleViewers(Server server) { this.server = server; }

    void invalidate() {
        ready = false;
        worlds.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) { invalidate(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) { invalidate(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void changedWorld(PlayerChangedWorldEvent event) { invalidate(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent event) { invalidate(); }

    boolean any() {
        int tick = server.getCurrentTick();
        if (!ready || tick != sampledTick) {
            worlds.clear();
            for (var player : server.getOnlinePlayers()) {
                if (!player.isOnline()) continue;
                var location = player.getLocation();
                var position = new Vec3(location.getX(), location.getY(), location.getZ());
                worlds.computeIfAbsent(location.getWorld(), ignored -> new ArrayList<>()).add(new Viewer(player, position));
            }
            for (var viewers : worlds.values()) viewers.sort(BY_X);
            sampledTick = tick;
            ready = true;
        }
        return !worlds.isEmpty();
    }

    /** Same audience as the particle renderer, including spectators. A world identity and
     * X interval narrow the search before the exact sphere test; stop at the first viewer. */
    boolean nearby(World world, Vec3 position, int range) {
        if (!any()) return false;
        var players = worlds.get(world);
        if (players == null) return false;
        int first = bound(players, position.x() - range, false);
        double max = position.x() + range;
        for (int i = first; i < players.size(); i++) {
            var eye = players.get(i).position;
            if (eye.x() > max) break;
            double dx = eye.x() - position.x(), dy = eye.y() - position.y(), dz = eye.z() - position.z();
            if (dx * dx + dy * dy + dz * dz <= (double) range * range) return true;
        }
        return false;
    }

    /** Conservative X bounds. Each effect still applies its full 3D distance test. */
    List<Viewer> candidates(World world, double min, double max) {
        if (!any()) return List.of();
        var players = worlds.get(world);
        if (players == null) return List.of();
        int start = bound(players, min, false), end = bound(players, max, true);
        if (start == end) return List.of();
        if (start == 0 && end == players.size()) return players;
        return players.subList(start, end);
    }

    private static int bound(List<Viewer> players, double x, boolean upper) {
        int low = 0, high = players.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            double current = players.get(mid).position.x();
            if (current < x || upper && current == x) low = mid + 1;
            else high = mid;
        }
        return low;
    }
}
