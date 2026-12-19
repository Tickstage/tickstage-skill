package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillLevelProvider;
import org.bukkit.plugin.ServicesManager;

import java.util.UUID;
import java.util.Set;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread player progression lookup. The trusted cast API supplies its own level. */
final class PlayerSkillLevels {
    private final NamedService<SkillLevelProvider> service;
    private final Logger logger;
    private final String providerId;
    private final LongSupplier nanos;
    private final Set<String> apiOnly;
    private boolean closed, reading, reentered, warned;
    private long lastWarning;

    PlayerSkillLevels(ServicesManager services, Logger logger, String providerId) {
        this(services, logger, providerId, System::nanoTime);
    }

    PlayerSkillLevels(ServicesManager services, Logger logger, String providerId, LongSupplier nanos) {
        this(services, logger, providerId, nanos, Set.of());
    }

    PlayerSkillLevels(ServicesManager services, Logger logger, String providerId, LongSupplier nanos, Set<String> apiOnly) {
        this.apiOnly = Set.copyOf(apiOnly);
        this.logger = logger;
        this.providerId = providerId;
        this.nanos = nanos;
        service = providerId == null || providerId.isBlank() ? null
                : new NamedService<>(services, logger, SkillLevelProvider.class, providerId, SkillLevelProvider::id);
    }

    static Set<String> apiOnly(Object value) {
        if (!(value instanceof List<?> ids))
            throw new IllegalArgumentException("api-only-skills 必须是技能 ID 列表");
        var result = new java.util.HashSet<String>();
        for (var id : ids) {
            if (!(id instanceof String key))
                throw new IllegalArgumentException("api-only-skills 仅接受字符串 ID");
            Skill.checkId(key);
            result.add(key);
        }
        return Set.copyOf(result);
    }

    boolean apiExclusive(String skillId) {
        return skillId != null && apiOnly.contains(skillId);
    }

    /** 0 means locked. -1 means the requested level could not be verified. */
    int level(UUID player, Skill skill) {
        if (closed) return -1;
        if (apiExclusive(skill.id())) return 0;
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

    NamedService<?> selector() { return service; }

    void close() {
        closed = true;
        if (service != null) service.close();
    }
}
