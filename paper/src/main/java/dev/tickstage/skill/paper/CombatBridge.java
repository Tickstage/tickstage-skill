package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.plugin.ServicesManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/** Main-thread bridge. Resolve registrations only at startup and when this service changes. */
final class CombatBridge {
    private enum Mode { VANILLA, INTERNAL, PLACEHOLDER, MAPPED, DELEGATED }

    private final Mode mode;
    private final DamageWatch watch = new DamageWatch();

    DamageWatch watch() { return watch; }
    private final AttributeRoutes routes;
    private final String providerId;
    private final NamedService<SkillCombatProvider> provider;
    private final PlaceholderAttributes placeholders;
    private final Map<String, String> mapping;
    private boolean closed;

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping) {
        this(services, logger, mode, providerId, mapping, null);
    }

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping,
                 Server server) {
        this(services, logger, mode, providerId, mapping, server, Map.of());
    }

    CombatBridge(ServicesManager services, Logger logger, String mode, String providerId, Map<String, String> mapping,
                 Server server, Map<String, AttributeSources.Source> sources) {
        this.providerId = providerId;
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
        this.mapping = external() || placeholders != null ? Map.copyOf(mapping) : Map.of();
        if (external()) {
            this.mapping.forEach((key, value) -> {
                if (!key.matches("[a-z][a-z0-9_]*") || value.isBlank() || !value.equals(value.strip()))
                    throw new IllegalArgumentException("无效的属性映射 " + key + " -> " + value);
            });
            provider = new NamedService<>(services, logger, SkillCombatProvider.class, providerId, SkillCombatProvider::id);
        } else {
            provider = null;
        }
        routes = new AttributeRoutes(services, logger, server, sources, providerId, provider);
    }

    AttributeRoutes routes() { return routes; }

    private boolean builtin() {
        return mode == Mode.INTERNAL || mode == Mode.MAPPED || mode == Mode.PLACEHOLDER;
    }

    boolean available(Skill skill) {
        return available(skill, null, null);
    }

    boolean available(Skill skill, UUID caster, UUID target) {
        return available() && routes.available(skill.requiredAttributes(builtin()), caster, target);
    }

    Set<String> keys() {
        var keys = new TreeSet<>(PaperCombatWorld.ATTRIBUTES);
        keys.addAll(DamagePipeline.DEFAULTS.keySet());
        keys.addAll(mapping.keySet());
        keys.addAll(routes.keys());
        return keys;
    }

    String origin(String key) {
        if (routes.source(key) != null) return routes.origin(key);
        if (!mapping.containsKey(key)) return "内置";
        return (placeholders != null ? "PlaceholderAPI" : providerId) + " " + mapping.get(key);
    }

    List<String> describe(Collection<Skill> skills) {
        var lines = new ArrayList<String>();
        String service = provider != null ? providerId + " " + provider.status()
                : placeholders != null ? "PlaceholderAPI " + (available() ? "就绪" : "未就绪") : "本地";
        lines.add("伤害模式 " + mode.name().toLowerCase(Locale.ROOT) + "  战斗服务 " + service);
        if (!available()) lines.add("基础战斗服务未就绪，暂停所有施法");
        for (String key : new TreeSet<>(mapping.keySet())) lines.add(key + "  " + origin(key));
        lines.addAll(routes.describe(skills, builtin()));
        return lines;
    }

    PlaceholderAttributes placeholders() { return placeholders; }

    private boolean external() { return mode == Mode.MAPPED || delegated(); }

    boolean delegated() { return mode == Mode.DELEGATED; }

    boolean available() {
        if (closed) return false;
        if (placeholders != null) return placeholders.available();
        return provider == null || provider.available();
    }

    NamedService<?> selector() { return provider; }

    double attribute(UUID actor, String key, Attributes.Base local) {
        var source = routes.source(key);
        if (source != null) return routes.read(actor, key, source, local);
        if (placeholders != null) return placeholders.attribute(actor, key, local);
        String mapped = mapping.get(key);
        if (mapped == null) return local.get(actor, key);
        return AttributeRoutes.serviceValue(provider, actor, mapped);
    }

    /** The host's committer rechecks targeting before routing delegated hits to submit. */
    DamagePipeline pipeline(Attributes attributes, DamagePipeline.Committer commit) {
        DamagePipeline.Committer checked = request -> {
            if (!available()) throw new IllegalStateException("战斗服务不可用");
            return commit.commit(request);
        };
        var resolver = builtin() ? DamagePipeline.builtin(attributes, () -> ThreadLocalRandom.current().nextDouble())
                : (DamagePipeline.Resolver) DamageRequest::amount;
        return new DamagePipeline(resolver, checked, watch);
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
        watch.clear();
        routes.close();
        if (placeholders != null) placeholders.close();
        if (provider != null) provider.close();
    }
}
