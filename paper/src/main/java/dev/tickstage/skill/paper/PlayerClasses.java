package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillClassProvider;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicesManager;

import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Created and queried on the server thread. Never cache a player's selection. */
final class PlayerClasses {
    record Selection(String id, boolean available) {}

    private static final String PREFIX = "tskill.class.";
    private static final Selection NONE = new Selection(null, true);
    private static final Selection UNAVAILABLE = new Selection(null, false);
    private final Thread owner = Thread.currentThread();
    private final NamedService<SkillClassProvider> service;
    private final Logger logger;
    private final String providerId;
    private boolean closed, reading, reentered, warned;
    private long lastWarning;

    PlayerClasses(ServicesManager services, Logger logger, String providerId) {
        this.logger = logger;
        this.providerId = providerId;
        service = providerId == null || providerId.isBlank() ? null
                : new NamedService<>(services, logger, SkillClassProvider.class, providerId, SkillClassProvider::id);
    }

    Selection read(Player player) {
        if (Thread.currentThread() != owner || closed) return UNAVAILABLE;
        if (reading) {
            reentered = true;
            return UNAVAILABLE;
        }
        reading = true;
        reentered = false;
        try {
            String id;
            if (service == null) {
                id = null;
                for (String tag : player.getScoreboardTags()) {
                    if (!tag.startsWith(PREFIX)) continue;
                    if (id != null) return UNAVAILABLE;
                    id = tag.substring(PREFIX.length());
                }
            } else {
                if (!service.available()) return UNAVAILABLE;
                var registration = service.requireRegistration();
                id = registration.getProvider().currentClass(player.getUniqueId());
                if (closed || !service.available() || service.requireRegistration() != registration) return UNAVAILABLE;
            }
            if (closed || reentered) return UNAVAILABLE;
            if (id == null) return NONE;
            Skill.checkId(id);
            return new Selection(id, true);
        } catch (RuntimeException | LinkageError failure) {
            long now = System.nanoTime();
            if (!warned || now - lastWarning >= TimeUnit.SECONDS.toNanos(30)) {
                warned = true;
                lastWarning = now;
                String source = service == null ? "记分板标签" : "职业服务 " + providerId;
                logger.log(Level.WARNING, source + " 无法读取有效职业，拒绝本次职业输入", failure);
            }
            return UNAVAILABLE;
        } finally {
            reading = false;
        }
    }

    NamedService<?> selector() { return service; }

    void close() {
        closed = true;
        if (service != null) service.close();
    }
}
