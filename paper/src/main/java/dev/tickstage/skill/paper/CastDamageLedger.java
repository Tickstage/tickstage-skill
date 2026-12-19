package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CastHandle;
import dev.tickstage.skill.paper.api.TickstageSkillApi.DamageEntry;
import dev.tickstage.skill.paper.api.TickstageSkillApi.DamageHistory;
import dev.tickstage.skill.paper.api.TickstageSkillApi.TrackedCast;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Supplier;

/** Primary-thread journal. Neither reads nor command-watch operations extend retention. */
final class CastDamageLedger {
    static final int CASTS = 512, ENTRIES = 64, RETENTION = 1200;
    private static final class Window {
        final ArrayDeque<DamageEntry> entries = new ArrayDeque<>(4);
        long lastWrite, total;
    }

    private final LinkedHashMap<Long, Window> windows = new LinkedHashMap<>();
    private long now;
    private Supplier<CastHandle> admitting;

    // Instant effects can settle before castTracked returns. SkillEngine publishes the handle
    // before dispatch; only an exact source-ID match can join this tentative admission.
    TrackedCast track(Supplier<CastHandle> latest, Supplier<TrackedCast> cast) {
        var outer = admitting;
        var prior = latest.get();
        admitting = () -> {
            var candidate = latest.get();
            return candidate == prior ? null : candidate;
        };
        try {
            var accepted = cast.get();
            if (accepted.handle() != null && !windows.containsKey(accepted.handle().id()))
                retain(accepted.handle().id(), new Window());
            return accepted;
        } finally {
            admitting = outer;
        }
    }

    boolean tracks(long id) {
        if (id <= 0) return false;
        if (windows.containsKey(id)) return true;
        var current = admitting == null ? null : admitting.get();
        return current != null && current.id() == id;
    }

    void append(DamageEntry entry) {
        long id = entry.request().castId();
        Window window = windows.get(id);
        if (window == null) {
            if (!tracks(id)) return;
            window = new Window();
        }
        if (window.entries.size() == ENTRIES) window.entries.removeFirst();
        window.entries.addLast(entry);
        window.total++;
        retain(id, window);
    }

    private void retain(long id, Window window) {
        window.lastWrite = now;
        windows.putLast(id, window);
        if (windows.size() > CASTS) windows.pollFirstEntry();
    }

    DamageHistory snapshot(long id) {
        var window = windows.get(id);
        return window == null ? new DamageHistory(0, true, List.of())
                : new DamageHistory(window.total, false, List.copyOf(window.entries));
    }

    void tick() {
        now++;
        while (!windows.isEmpty() && now - windows.firstEntry().getValue().lastWrite >= RETENTION)
            windows.pollFirstEntry();
    }

    void clear() { windows.clear(); }
}
