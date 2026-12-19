package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.paper.api.TickstageSkillApi.DamageEntry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread fan-out. Registrations change infrequently; the hot path reads immutable lists. */
final class CombatEvents {
    final Channel<ObjectEvent> objects = new Channel<>();
    final Channel<DamageEntry> damage = new Channel<>();
    private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
    private boolean delivering;

    boolean delivering() { return delivering; }

    private static final class Listener<T> {
        final UUID owner;
        final Consumer<T> callback;
        boolean active = true;
        boolean reported;

        Listener(UUID owner, Consumer<T> callback) {
            this.owner = owner;
            this.callback = Objects.requireNonNull(callback);
        }

        boolean matches(UUID id) { return active && (owner == null || owner.equals(id)); }

        void accept(T event) {
            try {
                callback.accept(event);
            } catch (RuntimeException | LinkageError failure) {
                if (!reported) {
                    reported = true;
                    Logger.getLogger("TickstageSkill").log(Level.WARNING, "战斗事件订阅回调异常，同一订阅仅报告一次", failure);
                }
            }
        }
    }

    final class Channel<T> {
        private List<Listener<T>> listeners = List.of();

        Runnable subscribe(UUID owner, Consumer<T> callback) {
            var listener = new Listener<>(owner, callback);
            var copy = new ArrayList<>(listeners);
            copy.add(listener);
            listeners = List.copyOf(copy);
            return () -> {
                listener.active = false;
                var next = new ArrayList<>(listeners);
                next.remove(listener);
                listeners = List.copyOf(next);
            };
        }

        boolean interested(UUID owner) {
            for (var listener : listeners) if (listener.matches(owner)) return true;
            return false;
        }

        void publish(UUID owner, T event) {
            if (listeners.isEmpty()) return;
            var snapshot = listeners;
            // Host-side changes (e.g. a synchronous entity removal) can issue further events.
            // Finish the current snapshot first, and never replay queued events to new observers.
            if (delivering) {
                pending.addLast(() -> send(snapshot, owner, event));
                return;
            }
            delivering = true;
            try {
                send(snapshot, owner, event);
                while (!pending.isEmpty()) pending.removeFirst().run();
            } finally {
                pending.clear();
                delivering = false;
            }
        }

        private void send(List<Listener<T>> snapshot, UUID owner, T event) {
            for (var listener : snapshot) if (listener.matches(owner)) listener.accept(event);
        }
    }
}
