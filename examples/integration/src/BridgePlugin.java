package dev.tickstage.example;

import dev.tickstage.skill.paper.api.*;
import org.bukkit.Chunk;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.UUID;
import java.util.logging.Level;
import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result;

/** Standalone companion for an isolated server. Never automatically runs the verification. */
public final class BridgePlugin extends JavaPlugin implements Listener {
    private BridgeAccounts accounts;
    private ArmorStand probe;
    private BossProbe boss;
    private Chunk ticket;

    @Override public void onEnable() {
        accounts = new BridgeAccounts();
        var registry = getServer().getServicesManager();
        registry.register(SkillLevelProvider.class, accounts, this, ServicePriority.Normal);
        registry.register(SkillResourceProvider.class, accounts, this, ServicePriority.Normal);
        registry.register(SkillActionProvider.class, accounts, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("BRIDGE_READY level/resource bridge:local, action bridge:mark");
    }

    @Override public void onDisable() {
        getServer().getScheduler().cancelTasks(this);
        if (boss != null) boss.close();
        if (accounts != null) accounts.close();
        getServer().getServicesManager().unregisterAll(this);
        cleanup();
        getLogger().info("BRIDGE_CLOSED");
    }

    @EventHandler public void quit(PlayerQuitEvent event) { accounts.remove(event.getPlayer().getUniqueId()); }

    private TickstageSkillApi api() {
        var api = getServer().getServicesManager().load(TickstageSkillApi.class);
        if (api == null) throw new IllegalStateException("TickstageSkill unavailable");
        return api;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equals("boss")) {
            if (!sender.hasPermission("tickstage.skill.admin")) sender.sendMessage("Missing tickstage.skill.admin");
            else if (probe != null || boss != null) sender.sendMessage("Verification already running");
            else {
                boss = new BossProbe(this, accounts, api(), () -> boss = null);
                boss.start();
            }
            return true;
        }
        if (args.length == 1 && args[0].equals("verify")) {
            if (probe != null || boss != null) sender.sendMessage("Verification already running");
            else attempt(this::begin);
            return true;
        }
        if (args.length < 2) return false;
        var player = getServer().getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage("Player must be online");
            return true;
        }
        UUID actor = player.getUniqueId();
        try {
            switch (args[0]) {
                case "grant" -> {
                    if (args.length != 3 || !args[2].matches("[0-3]")) return false;
                    accounts.grant(actor, Integer.parseInt(args[2]));
                }
                case "cast" -> {
                    if (args.length != 2) return false;
                    sender.sendMessage("BRIDGE_CAST " + accounts.cast(api(), actor));
                    return true;
                }
                case "status" -> { if (args.length != 2) return false; }
                default -> { return false; }
            }
            sender.sendMessage("BRIDGE_ACCOUNT " + accounts.snapshot(actor));
        } catch (RuntimeException failure) {
            sender.sendMessage("BRIDGE_ERROR " + failure.getMessage());
        }
        return true;
    }

    private void attempt(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException | LinkageError failure) {
            getLogger().log(Level.SEVERE, "BRIDGE_VERIFY FAIL", failure);
            cleanup();
        }
    }

    private void later(long ticks, Runnable task) {
        getServer().getScheduler().runTaskLater(this, () -> attempt(task), ticks);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private void begin() {
        var world = getServer().getWorlds().getFirst();
        var spawn = world.getSpawnLocation();
        var chunk = spawn.getChunk();
        if (chunk.addPluginChunkTicket(this)) ticket = chunk;
        probe = world.spawn(spawn, ArmorStand.class, stand -> {
            stand.setInvisible(true);
            stand.setInvulnerable(true);
            stand.setGravity(false);
            stand.setPersistent(false);
            stand.setMarker(true);
        });
        var actor = probe.getUniqueId();
        require(probe.isValid(), "Verification actor not available");
        accounts.grant(actor, 2);
        var api = api();
        require(api.balance(actor, "mana") == 40 && api.balance(actor, "focus") == 5, "Initial resources");
        require(accounts.cast(api, actor) == Result.ACCEPTED, "Initial admission");
        later(3, () -> {
            accounts.grant(actor, 0);
            later(10, () -> checkRevoked(actor));
        });
    }

    private void checkRevoked(UUID actor) {
        var api = api();
        var state = accounts.snapshot(actor);
        require(state.equals(new BridgeAccounts.Snapshot(0, 40, 5, 0, 0, 0))
                && api.cooldownRemaining(actor, BridgeAccounts.EXTERNAL) == 0, "Revoked " + state);
        require(accounts.cast(api, actor) == Result.NOT_AUTHORIZED, "Locked cast");
        getLogger().info("BRIDGE_REVOKED " + state);
        accounts.grant(actor, 2);
        require(accounts.cast(api, actor) == Result.ACCEPTED, "Authorized admission");
        later(13, () -> checkPaid(actor));
    }

    private void checkPaid(UUID actor) {
        var api = api();
        var state = accounts.snapshot(actor);
        require(state.equals(new BridgeAccounts.Snapshot(2, 32, 4, 1, 1, 6))
                && api.balance(actor, "mana") == 32 && api.balance(actor, "focus") == 4, "Payment " + state);
        require(api.cooldownRemaining(actor, BridgeAccounts.EXTERNAL) > 0
                && accounts.cast(api, actor) == Result.COOLDOWN && state.equals(accounts.snapshot(actor)), "Cooldown");
        cleanup();
        getLogger().info("BRIDGE_VERIFY PASS " + state);
    }

    private void cleanup() {
        if (probe != null) {
            accounts.remove(probe.getUniqueId());
            probe.remove();
            probe = null;
        }
        if (ticket != null) {
            ticket.removePluginChunkTicket(this);
            ticket = null;
        }
    }
}
