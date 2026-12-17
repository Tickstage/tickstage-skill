package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillLevelProvider;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.ServicesManager;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread player progression lookup. The trusted cast API supplies its own level. */
final class PlayerSkillLevels implements Listener {
    private final NamedService<SkillLevelProvider> service;
    private final Logger logger;
    private final String providerId;
    private final LongSupplier nanos;
    private boolean closed, reading, reentered, warned;
    private long lastWarning;

    PlayerSkillLevels(ServicesManager services, Logger logger, String providerId) {
        this(services, logger, providerId, System::nanoTime);
    }

    PlayerSkillLevels(ServicesManager services, Logger logger, String providerId, LongSupplier nanos) {
        this.logger = logger;
        this.providerId = providerId;
        this.nanos = nanos;
        service = providerId == null || providerId.isBlank() ? null
                : new NamedService<>(services, logger, SkillLevelProvider.class, providerId, SkillLevelProvider::id);
    }

    /** 0 means locked. -1 means the requested level could not be verified. */
    int level(UUID player, Skill skill) {
        if (closed) return -1;
        if (service == null) return 1;
        if (reading) {
            reentered = true;
            return -1;
        }
        reading = true;
        reentered = false;
        try {
            if (!service.available()) return -1;
            var provider = service.require();
            int level = provider.level(player, skill.id());
            if (closed || !service.available() || service.require() != provider) return -1;
            if (reentered || level < 0 || level > skill.maxLevel()) {
                warn(skill, reentered ? "发生重入" : "返回无效等级 " + level, null);
                return -1;
            }
            return level;
        } catch (RuntimeException | LinkageError error) {
            warn(skill, "等级查询失败", error);
            return -1;
        } finally {
            reading = false;
        }
    }

    private void warn(Skill skill, String reason, Throwable error) {
        long now = nanos.getAsLong();
        if (warned && now - lastWarning < TimeUnit.SECONDS.toNanos(30)) return;
        warned = true;
        lastWarning = now;
        logger.log(Level.WARNING, "技能等级服务 " + providerId + " " + reason + "，拒绝施放 " + skill.id(), error);
    }

    @EventHandler
    public void registered(ServiceRegisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    @EventHandler
    public void unregistered(ServiceUnregisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    void serviceChanged(Class<?> type, boolean asynchronous) {
        if (service != null) service.serviceChanged(type, asynchronous);
    }

    void close() {
        closed = true;
        if (service != null) service.close();
    }
}
