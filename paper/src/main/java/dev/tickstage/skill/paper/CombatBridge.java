package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.ServicesManager;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/** Main-thread bridge. Resolve registrations only at startup and when this service changes. */
final class CombatBridge implements Listener {
    private enum Mode { VANILLA, INTERNAL, PLACEHOLDER, MAPPED, DELEGATED }

    private final Mode mode;
    private final NamedService<SkillCombatProvider> provider;
    private final PlaceholderAttributes placeholders;
    private final Map<String, String> mapping;
    private boolean closed;

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping) {
        this(services, logger, mode, providerId, mapping, null);
    }

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping,
                 Server server) {
        Objects.requireNonNull(services);
        Objects.requireNonNull(logger);
        this.mode = switch (mode) {
            case "vanilla" -> Mode.VANILLA;
            case "internal" -> Mode.INTERNAL;
            case "mapped" -> Mode.MAPPED;
            case "placeholder" -> Mode.PLACEHOLDER;
            case "delegated" -> Mode.DELEGATED;
            default -> throw new IllegalArgumentException("未知伤害模式 " + mode);
        };
        if (this.mode == Mode.PLACEHOLDER) {
            if (mapping.isEmpty()) throw new IllegalArgumentException("placeholder 模式需要 attribute-mapping");
            placeholders = new PlaceholderAttributes(Objects.requireNonNull(server), mapping);
            if (!placeholders.available()) logger.warning("等待 PlaceholderAPI 启用，暂时无法施法");
        } else {
            placeholders = null;
        }
        this.mapping = external() ? Map.copyOf(mapping) : Map.of();
        if (external()) {
            this.mapping.forEach((key, value) -> {
                if (!key.matches("[a-z][a-z0-9_]*") || value.isBlank() || !value.equals(value.strip()))
                    throw new IllegalArgumentException("无效的属性映射 " + key + " -> " + value);
            });
            provider = new NamedService<>(services, logger, SkillCombatProvider.class, providerId, SkillCombatProvider::id);
        } else {
            provider = null;
        }
    }

    PlaceholderAttributes placeholders() { return placeholders; }

    private boolean external() { return mode == Mode.MAPPED || delegated(); }

    boolean delegated() { return mode == Mode.DELEGATED; }

    boolean available() {
        if (closed) return false;
        if (placeholders != null) return placeholders.available();
        return provider == null || provider.available();
    }

    @EventHandler
    public void registered(ServiceRegisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    @EventHandler
    public void unregistered(ServiceUnregisterEvent event) {
        serviceChanged(event.getProvider().getService(), event.isAsynchronous());
    }

    void serviceChanged(Class<?> service, boolean asynchronous) {
        if (provider != null) provider.serviceChanged(service, asynchronous);
    }

    double attribute(UUID actor, String key, Attributes.Base local) {
        if (placeholders != null) return placeholders.attribute(actor, key, local);
        String mapped = mapping.get(key);
        if (mapped == null) return local.get(actor, key);
        double value = provider.require().attribute(actor, mapped);
        if (!Double.isFinite(value)) throw new ArithmeticException("战斗服务属性不是有限值 " + mapped);
        return value;
    }

    /** The host's committer rechecks targeting before routing delegated hits to submit. */
    DamagePipeline pipeline(Attributes attributes, DamagePipeline.Committer commit) {
        DamagePipeline.Committer checked = request -> {
            if (!available()) throw new IllegalStateException("战斗服务不可用");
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
        var result = Objects.requireNonNull(provider.require().damage(request.caster(), request.target(),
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
        if (provider != null) provider.close();
    }
}
