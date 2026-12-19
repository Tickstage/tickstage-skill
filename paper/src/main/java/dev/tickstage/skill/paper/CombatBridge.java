package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources.Combat;
import dev.tickstage.skill.compiler.AttributeSources.Mode;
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
import java.util.Set;
import java.util.TreeSet;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/** Main-thread bridge. Resolve registrations only at startup and when this service changes. */
final class CombatBridge {
    private final Mode mode;
    private final DamageWatch watch = new DamageWatch();

    DamageWatch watch() { return watch; }
    private final AttributeRoutes routes;
    private final String providerId;
    private final NamedService<SkillCombatProvider> provider;
    private final boolean requirePlaceholders;
    private boolean closed;

    CombatBridge(ServicesManager services, Logger logger, Combat settings, Server server) {
        mode = settings.mode();
        providerId = settings.providerId();
        requirePlaceholders = settings.requirePlaceholders();
        provider = providerId == null ? null :
                new NamedService<>(services, logger, SkillCombatProvider.class, providerId, SkillCombatProvider::id);
        routes = new AttributeRoutes(services, logger, server, settings.sources(), providerId, provider);
        if (requirePlaceholders && !routes.placeholderAvailable())
            logger.warning("等待 PlaceholderAPI 启用，暂时无法施法");
    }

    AttributeRoutes routes() { return routes; }

    private boolean builtin() {
        return mode == Mode.INTERNAL;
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
        keys.addAll(routes.keys());
        return keys;
    }

    String origin(String key) {
        return routes.source(key) == null ? "内置" : routes.origin(key);
    }

    List<String> describe(Collection<Skill> skills) {
        var lines = new ArrayList<String>();
        String service = provider != null ? providerId + " " + provider.status()
                : requirePlaceholders ? "PlaceholderAPI " + (available() ? "就绪" : "未就绪") : "本地";
        lines.add("伤害模式 " + mode.name().toLowerCase(Locale.ROOT) + "  战斗服务 " + service);
        if (!available()) lines.add("基础战斗服务未就绪，暂停所有施法");
        lines.addAll(routes.describe(skills, builtin()));
        return lines;
    }

    boolean delegated() { return mode == Mode.DELEGATED; }

    boolean available() {
        if (closed) return false;
        if (requirePlaceholders && !routes.placeholderAvailable()) return false;
        return provider == null || provider.available();
    }

    NamedService<?> selector() { return provider; }

    double attribute(UUID actor, String key, Attributes.Base local) {
        var source = routes.source(key);
        return source == null ? local.get(actor, key) : routes.read(actor, key, source, local);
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
        if (provider != null) provider.close();
    }
}
