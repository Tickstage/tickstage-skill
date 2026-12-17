package dev.tickstage.skill.paper;

import dev.tickstage.skill.paper.api.SkillPartyProvider;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicesManager;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread membership queries. A batch must never cross a provider change. */
final class ExternalParty implements PaperParty {
    private static final Predicate<Player> NONE = ignored -> false;

    private final NamedService<SkillPartyProvider> service;
    private final Logger logger;
    private final String providerId;
    private final LongSupplier nanos;
    private long generation;
    private boolean reading, reentered, warned;
    private long lastWarning;

    ExternalParty(ServicesManager services, Logger logger, String providerId) {
        this(services, logger, providerId, System::nanoTime);
    }

    ExternalParty(ServicesManager services, Logger logger, String providerId, LongSupplier nanos) {
        this.logger = logger;
        this.providerId = providerId;
        this.nanos = nanos;
        service = new NamedService<>(services, logger, SkillPartyProvider.class, providerId, this::identify);
    }

    private String identify(SkillPartyProvider provider) {
        try {
            String id = provider.id();
            // Re-registering the same object also invalidates predicates from the previous registration.
            if (providerId.equals(id)) generation++;
            return id;
        } catch (RuntimeException | LinkageError failure) {
            warn("无法读取服务 ID", failure);
            return null;
        }
    }

    @Override
    public boolean available() {
        if (reading) {
            reentered = true;
            return false;
        }
        try {
            return service.available();
        } catch (RuntimeException | LinkageError failure) {
            warn("服务状态查询失败", failure);
            return false;
        }
    }

    @Override
    public Predicate<Player> members(Player caster) {
        if (!available()) return NONE;
        var source = caster.getUniqueId();
        try {
            // An asynchronous registration change may race the initial availability check.
            var provider = service.require();
            long batch = generation;
            return other -> allied(provider, batch, source, other.getUniqueId());
        } catch (RuntimeException | LinkageError failure) {
            warn("获取队伍服务失败", failure);
            return NONE;
        }
    }

    private boolean allied(SkillPartyProvider provider, long batch, UUID source, UUID other) {
        if (reading) {
            reentered = true;
            return false;
        }
        if (source.equals(other)) return false;
        reading = true;
        reentered = false;
        try {
            if (!service.available() || generation != batch) return false;
            boolean member = provider.allied(source, other);
            if (reentered) {
                warn("发生重入", null);
                return false;
            }
            return member && service.available() && generation == batch;
        } catch (RuntimeException | LinkageError failure) {
            warn("队伍关系查询失败", failure);
            return false;
        } finally {
            reading = false;
        }
    }

    private void warn(String reason, Throwable failure) {
        long now = nanos.getAsLong();
        if (warned && now - lastWarning < TimeUnit.SECONDS.toNanos(30)) return;
        warned = true;
        lastWarning = now;
        logger.log(Level.WARNING, "队伍服务 " + providerId + " " + reason + "，拒绝本次友方判定", failure);
    }

    NamedService<?> selector() { return service; }

    void close() { service.close(); }
}
