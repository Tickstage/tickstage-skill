package dev.tickstage.example;

import dev.tickstage.skill.core.CastHandle;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CastStatus;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result.ACCEPTED;
import static dev.tickstage.skill.core.CastStatus.Phase;

/** An opt-in encounter in an isolated world. Only the temporary entities participate. */
final class BossProbe implements Listener, AutoCloseable {
    private final BridgePlugin plugin;
    private final BridgeAccounts accounts;
    private final TickstageSkillApi api;
    private final Runnable finished;
    private final List<Mob> spawned = new ArrayList<>();
    private final List<CastStatus> events = new ArrayList<>();
    private TickstageSkillApi.Subscription subscription;
    private Chunk ticket;
    private Cow boss, neighbor;
    private Slime target;
    private CastHandle windup, deathField;
    private int phase = 1, cancellations;
    private boolean closed, died, preventDamage;

    BossProbe(BridgePlugin plugin, BridgeAccounts accounts, TickstageSkillApi api, Runnable finished) {
        this.plugin = plugin;
        this.accounts = accounts;
        this.api = api;
        this.finished = finished;
    }

    private void run(Runnable task) {
        if (closed) return;
        try { task.run(); }
        catch (RuntimeException | LinkageError error) {
            plugin.getLogger().log(Level.SEVERE, "BOSS_VERIFY FAIL", error);
            close();
        }
    }

    private void later(int ticks, Runnable task) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> run(task), ticks);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private <T extends Mob> T spawn(Location at, Class<T> type) {
        T mob = at.getWorld().spawn(at, type, actor -> {
            actor.setAI(false);
            actor.setGravity(false);
            actor.setPersistent(false);
            actor.setSilent(true);
            actor.setInvulnerable(type != Slime.class);
            actor.setRemoveWhenFarAway(false);
        });
        spawned.add(mob);
        check(mob.isValid(), "Cannot spawn " + type.getSimpleName());
        accounts.grant(mob.getUniqueId(), 2);
        return mob;
    }

    void start() {
        run(() -> {
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            var world = plugin.getServer().getWorlds().getFirst();
            var chunk = world.getSpawnLocation().getChunk();
            if (chunk.addPluginChunkTicket(plugin)) ticket = chunk;
            var at = new Location(world, chunk.getX() * 16 + 7.5, world.getMaxHeight() - 12, chunk.getZ() * 16 + 7.5);
            boss = spawn(at, Cow.class);
            neighbor = spawn(at.clone().add(0, 0, 4), Cow.class);
            UUID owner = boss.getUniqueId();
            subscription = api.subscribeCasts(owner, events::add);
            int authorizedPhase = phase;
            var cast = api.castTracked(owner, null, BridgeAccounts.EXTERNAL, 2,
                    () -> !closed && phase == authorizedPhase && boss.isValid());
            check(cast.result() == ACCEPTED, "Windup " + cast.result());
            windup = cast.handle();
            check(api.status(windup).phase() == Phase.PREPARING, "Expected preparing");
            later(3, () -> {
                phase++;
                later(10, this::resetEncounter);
            });
        });
    }

    private CastHandle field(Cow actor) {
        var request = api.castTracked(actor.getUniqueId(), null, "bridge:field", 1);
        check(request.result() == ACCEPTED, "Field " + request.result());
        var handle = request.handle();
        check(handle.owner().equals(actor.getUniqueId()), "Wrong owner");
        checkField(handle);
        return handle;
    }

    private void checkField(CastHandle handle) {
        var state = api.status(handle);
        check(state != null && state.objects() == 2 && state.zones() == 1, "Lost independent field " + state);
    }

    private void checkGone(CastHandle handle) {
        CastStatus state = api.status(handle);
        check(state == null || state.objects() + state.zones() + state.projectiles() + state.effects() == 0,
                "Derived instances leaked " + state);
        check(!api.clearCast(handle), "Cleanup was not idempotent");
    }

    private void resetEncounter() {
        UUID owner = boss.getUniqueId();
        var failed = api.status(windup);
        check(failed.phase() == Phase.FAILED && failed.result() == CastResult.NOT_AUTHORIZED, "Revocation " + failed);
        check(api.cooldownRemaining(owner, BridgeAccounts.EXTERNAL) == 0 && api.balance(owner, "mana") == 40
                && accounts.snapshot(owner).marks() == 0, "Revocation spent resources");
        plugin.getLogger().info("BOSS_PHASE_REVOKED " + failed.result());
        phases(windup, Phase.PREPARING, Phase.FAILED);
        check(events.getLast().result() == CastResult.NOT_AUTHORIZED, "Missing failure reason");
        var first = field(boss);
        phases(first, Phase.PREPARING, Phase.RELEASED, Phase.ENDED);
        var ended = events.getLast();
        check(ended.objects() == 2 && ended.zones() == 1, "Timeline ended without derived counts");
        var second = field(boss);
        int beforeNeighbor = events.size();
        var other = field(neighbor);
        check(events.size() == beforeNeighbor, "Subscription observed another owner");
        check(first != second && api.clearCast(first), "First field not cleared");
        checkGone(first);
        check(ended.objects() == 2 && ended.zones() == 1, "Prior snapshot changed after cleanup");
        checkField(second);
        checkField(other);
        check(api.clearOwned(owner) == 3, "Expected reset of two objects and one zone");
        checkGone(second);
        check(api.clearOwned(owner) == 0, "Repeated reset");
        checkField(other);
        plugin.getLogger().info("BOSS_ISOLATION PASS first=" + first.id() + " sibling=" + second.id()
                + " neighbor=" + other.id());
        deathField = other;

        target = spawn(boss.getLocation().add(3, 0, 0), Slime.class);
        target.setSize(4);
        // No console watch: two same-tick casts must retain separate receipts, including
        // the first synchronous commit that occurs before castTracked returns.
        double initial = target.getHealth();
        var firstHit = strike(owner);
        phases(firstHit, Phase.PREPARING, Phase.RELEASED, Phase.ENDED);
        int beforeClose = events.size();
        subscription.close();
        var receipt = single(firstHit);
        double loss = initial - target.getHealth();
        check(loss > 0 && receipt.result().outcome() == DamageResult.Outcome.APPLIED
                && receipt.result().healthLost() == loss, "Missing confirmed loss " + receipt);
        var repeated = strike(owner);
        check(events.size() == beforeClose, "Listener invoked after unsubscribe");
        plugin.getLogger().info("BOSS_LIFECYCLE PASS revocation instant owner-filter derived-counts unsubscribe");
        var protectedHit = single(repeated);
        check(protectedHit.result().outcome() == DamageResult.Outcome.UNKNOWN && protectedHit.possibleFrames()
                && target.getHealth() == initial - loss, "Expected protected target " + protectedHit);
        check(api.damageHistory(windup).entries().isEmpty(), "Revoked cast received damage");
        check(single(firstHit).equals(receipt), "Receipt changed after repeated hit");
        plugin.getLogger().info("BOSS_HISTORY PASS applied=" + loss + " suspectedFrames=true ids="
                + firstHit.id() + "," + repeated.id());
        // Reset the temporary victim only, so the cancellation listener sees a fresh event.
        target.setNoDamageTicks(0);
        preventDamage = true;
        double before = target.getHealth();
        var server = plugin.getServer();
        check(server.dispatchCommand(server.getConsoleSender(), "tskill damage watch " + owner), "Watch command failed");
        double funds = api.balance(owner, "mana");
        var cancelled = strike(owner);
        check(single(cancelled).result().outcome() == DamageResult.Outcome.CANCELLED, "Cancellation lost");
        check(single(firstHit).equals(receipt), "Console watch reset tracked history");
        check(cancellations == 1 && target.getHealth() == before && api.balance(owner, "mana") == funds - 1,
                "Cancelled damage or onDamage leaked, events=" + cancellations);
        check(server.dispatchCommand(server.getConsoleSender(), "tskill damage"), "Damage report failed");
        plugin.getLogger().info("BOSS_DAMAGE_CANCELLED castId=" + cancelled.id() + " events=1 hp=" + before + " mana=" + api.balance(owner, "mana"));
        neighbor.setInvulnerable(false);
        neighbor.setHealth(0);
        later(2, () -> {
            check(died, "Missing death event");
            checkGone(deathField);
            check(api.clearOwned(neighbor.getUniqueId()) == 0, "Unexpected live encounter after death");
            close();
            plugin.getLogger().info("BOSS_VERIFY PASS phase reset isolation damage-cancel death");
        });
    }

    private void phases(CastHandle handle, Phase... expected) {
        var actual = events.stream().filter(e -> e.handle() == handle).map(CastStatus::phase).toList();
        check(actual.equals(List.of(expected)), "Unexpected event order " + actual);
    }

    private CastHandle strike(UUID owner) {
        var cast = api.castTracked(owner, target.getUniqueId(), "bridge:strike", 1);
        check(cast.result() == ACCEPTED, "Strike " + cast.result());
        return cast.handle();
    }

    private TickstageSkillApi.DamageEntry single(CastHandle handle) {
        var history = api.damageHistory(handle);
        check(history != null && history.total() == 1 && !history.expired() && !history.truncated(),
                "Invalid history " + history);
        var entry = history.entries().getFirst();
        check(entry.request().castId() == handle.id() && entry.request().target().equals(target.getUniqueId()),
                "Cross-cast receipt " + entry);
        return entry;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void preventProbeDamage(EntityDamageByEntityEvent event) {
        if (preventDamage && target != null && event.getEntity().equals(target) && event.getDamager().equals(boss)) {
            cancellations++;
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void suppressProbeDrops(EntityDeathEvent event) {
        if (neighbor != null && event.getEntity().equals(neighbor)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
            died = true;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (subscription != null) subscription.close();
        HandlerList.unregisterAll(this);
        try {
            for (var mob : spawned) {
                accounts.remove(mob.getUniqueId());
                mob.remove();
            }
            if (ticket != null) ticket.removePluginChunkTicket(plugin);
        } finally { finished.run(); }
    }
}
