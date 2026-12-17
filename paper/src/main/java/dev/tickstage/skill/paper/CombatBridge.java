package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread bridge. Resolve registrations only at startup and when this service changes. */
final class CombatBridge implements Listener {
    private enum Mode { VANILLA, INTERNAL, PLACEHOLDER, MAPPED, DELEGATED }

    private final ServicesManager services;
    private final Logger logger;
    private final Mode mode;
    private final String providerId;
    private final PlaceholderAttributes placeholders;
    private final Map<String, String> mapping;
    private RegisteredServiceProvider<SkillCombatProvider> selected;
    private String owner;
    private boolean closed;
    private volatile boolean dirty;

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping) {
        this(services, logger, mode, providerId, mapping, null);
    }

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping,
                 Server server) {
        this.services = Objects.requireNonNull(services);
        this.logger = Objects.requireNonNull(logger);
        this.mode = switch (mode) {
            case "vanilla" -> Mode.VANILLA;
            case "internal" -> Mode.INTERNAL;
            case "mapped" -> Mode.MAPPED;
            case "placeholder" -> Mode.PLACEHOLDER;
            case "delegated" -> Mode.DELEGATED;
            default -> throw new IllegalArgumentException("未知伤害模式 " + mode);
        };
        this.providerId = providerId;
        if (this.mode == Mode.PLACEHOLDER) {
            if (mapping.isEmpty()) throw new IllegalArgumentException("placeholder 模式需要 attribute-mapping");
            placeholders = new PlaceholderAttributes(Objects.requireNonNull(server), mapping);
            if (!placeholders.available()) logger.warning("等待 PlaceholderAPI 启用，暂时无法施法");
        } else {
            placeholders = null;
        }
        this.mapping = external() ? Map.copyOf(mapping) : Map.of();
        if (external()) {
            if (providerId == null || providerId.isBlank()) throw new IllegalArgumentException("缺少战斗服务 ID");
            Skill.checkId(providerId);
            this.mapping.forEach((key, value) -> {
                if (!key.matches("[a-z][a-z0-9_]*") || value.isBlank() || !value.equals(value.strip()))
                    throw new IllegalArgumentException("无效的属性映射 " + key + " -> " + value);
            });
            refresh();
        }
    }

    PlaceholderAttributes placeholders() { return placeholders; }

    private boolean external() { return mode == Mode.MAPPED || delegated(); }

    boolean delegated() { return mode == Mode.DELEGATED; }

    boolean available() {
        if (closed) return false;
        if (placeholders != null) return placeholders.available();
        if (!external()) return true;
        if (dirty) refresh();
        return selected != null && selected.getPlugin().isEnabled();
    }

    @EventHandler
    public void registered(ServiceRegisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    @EventHandler
    public void unregistered(ServiceUnregisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    // Only defer off-thread events. Main-thread removal releases the old plugin immediately.
    void serviceChanged(Class<?> service, boolean asynchronous) {
        if (service != SkillCombatProvider.class || !external()) return;
        if (asynchronous) dirty = true;
        else if (!closed) refresh();
    }

    private void refresh() {
        dirty = false;
        selected = null;
        RegisteredServiceProvider<SkillCombatProvider> match = null;
        for (var registration : services.getRegistrations(SkillCombatProvider.class)) {
            try {
                if (!providerId.equals(registration.getProvider().id())) continue;
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "无法读取战斗服务 ID " + registration.getPlugin().getName(), failure);
                continue;
            }
            if (match != null) {
                logger.warning("多个战斗服务使用相同 ID，已暂停施法 " + providerId);
                return;
            }
            match = registration;
        }
        if (match == null) {
            logger.warning("等待战斗服务注册 " + providerId);
            return;
        }
        String name = match.getPlugin().getName();
        if (owner != null && !owner.equals(name)) {
            logger.warning("战斗服务 " + providerId + " 注册插件发生变化，拒绝从 " + owner + " 切换到 " + name);
            return;
        }
        owner = name;
        selected = match;
    }

    private void requireAvailable() {
        if (!available()) throw new IllegalStateException("战斗服务不可用 " + providerId);
    }

    double attribute(UUID actor, String key, Attributes.Base local) {
        if (placeholders != null) return placeholders.attribute(actor, key, local);
        String mapped = mapping.get(key);
        if (mapped == null) return local.get(actor, key);
        requireAvailable();
        double value = selected.getProvider().attribute(actor, mapped);
        if (!Double.isFinite(value)) throw new ArithmeticException("战斗服务属性不是有限值 " + mapped);
        return value;
    }

    /** The host's committer rechecks targeting before routing delegated hits to submit. */
    DamagePipeline pipeline(Attributes attributes, DamagePipeline.Committer commit) {
        DamagePipeline.Committer checked = request -> {
            requireAvailable();
            return commit.commit(request);
        };
        return switch (mode) {
            case VANILLA, DELEGATED -> new DamagePipeline(checked);
            case INTERNAL, MAPPED, PLACEHOLDER -> new DamagePipeline(DamagePipeline.builtin(attributes,
                    () -> ThreadLocalRandom.current().nextDouble()), checked);
        };
    }

    DamageResult submit(DamageRequest request) {
        if (!delegated()) throw new IllegalStateException("未启用委托伤害");
        requireAvailable();
        var result = Objects.requireNonNull(selected.getProvider().damage(request.caster(), request.target(),
                request.skillId(), request.amount(), request.type()), "战斗服务未返回伤害结果");
        var outcome = switch (result.outcome()) {
            case APPLIED -> DamageResult.Outcome.APPLIED;
            case IMMUNE -> DamageResult.Outcome.IMMUNE;
            case CANCELLED -> DamageResult.Outcome.CANCELLED;
            case UNKNOWN -> DamageResult.Outcome.UNKNOWN;
        };
        return new DamageResult(outcome, result.healthLost());
    }

    void close() {
        closed = true;
        if (placeholders != null) placeholders.close();
        selected = null;
    }
}
