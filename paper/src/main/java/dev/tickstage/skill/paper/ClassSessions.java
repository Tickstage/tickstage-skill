package dev.tickstage.skill.paper;

import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** Compare fresh reads on use. An observed class change invalidates previous inputs even after switching back. */
final class ClassSessions {
    record Session(String id) {}
    static final Session SHARED = new Session(null);
    private final PlayerClasses source;
    private final Function<UUID, Player> players;
    private final Consumer<UUID> changed;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private boolean enabled;

    ClassSessions(PlayerClasses source, Function<UUID, Player> players, Consumer<UUID> changed) {
        this.source = source;
        this.players = players;
        this.changed = changed;
    }

    void enable(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) sessions.clear();
    }

    /** null signals an unavailable source. A Session with a null id is a valid unassigned player. */
    Session read(Player player) {
        if (!enabled) return SHARED;
        UUID actor = player.getUniqueId();
        var selection = source.read(player);
        Session previous = sessions.get(actor);
        if (previous != null) {
            if (selection.available() && Objects.equals(previous.id(), selection.id())) return previous;
            sessions.remove(actor);
            changed.accept(actor);
        }
        if (!selection.available()) return null;
        Session current = new Session(selection.id());
        sessions.put(actor, current);
        return current;
    }

    /** A queued input was removed from its queue before dispatch, so invalidate that input too. */
    Session resume(Player player) {
        if (!enabled) return SHARED;
        var previous = sessions.get(player.getUniqueId());
        return read(player) == previous ? previous : null;
    }

    BooleanSupplier guard(UUID actor, Session expected) {
        if (expected == SHARED) return null;
        Objects.requireNonNull(expected);
        return () -> {
            var player = players.apply(actor);
            return player != null && read(player) == expected;
        };
    }

    void forget(UUID actor) { sessions.remove(actor); }

    void close() {
        sessions.clear();
        source.close();
    }
}
