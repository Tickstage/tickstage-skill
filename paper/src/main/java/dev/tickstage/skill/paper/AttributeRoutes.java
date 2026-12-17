package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources.Source;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.event.Listener;
import org.bukkit.plugin.ServicesManager;

import java.util.*;
import java.util.logging.Logger;

/** Resolve each provider once, but never cache live entity values. No route can commit damage. */
final class AttributeRoutes {
    private final Map<String, Source> sources;
    private final Map<String, NamedService<SkillCombatProvider>> providers = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final PlaceholderAttributes placeholders;
    private final BukkitAttributes bukkit;
    private boolean closed;

    AttributeRoutes(ServicesManager services, Logger logger, Server server, Map<String, Source> sources,
                    String primaryId, NamedService<SkillCombatProvider> primary) {
        this.sources = Map.copyOf(sources);
        var tokens = new HashMap<String, String>();
        var keys = new HashSet<String>();
        sources.forEach((alias, spec) -> {
            switch (spec.kind()) {
                case SERVICE -> providers.computeIfAbsent(spec.provider(), id -> {
                    if (primary != null && id.equals(primaryId)) return primary;
                    var service = new NamedService<>(services, logger, SkillCombatProvider.class, id, SkillCombatProvider::id);
                    listeners.add(service);
                    return service;
                });
                case BUKKIT -> keys.add(spec.key());
                case PLACEHOLDER -> tokens.put(alias, spec.key());
            }
        });
        bukkit = keys.isEmpty() ? null : new BukkitAttributes(server, keys);
        placeholders = tokens.isEmpty() ? null : new PlaceholderAttributes(server, tokens);
        if (placeholders != null) listeners.add(placeholders);
    }

    List<Listener> listeners() { return List.copyOf(listeners); }

    boolean available(Set<String> required) {
        if (closed) return false;
        if (sources.isEmpty()) return true;
        boolean checkedPlaceholders = false;
        for (var key : required) {
            var spec = sources.get(key);
            if (spec == null) continue;
            switch (spec.kind()) {
                case SERVICE -> {
                    if (!providers.get(spec.provider()).available()) return false;
                }
                case PLACEHOLDER -> {
                    if (!checkedPlaceholders && !placeholders.available()) return false;
                    checkedPlaceholders = true;
                }
                case BUKKIT -> { /* resolved at startup */ }
            }
        }
        return true;
    }

    Source source(String alias) { return sources.get(alias); }

    double read(UUID actor, String alias, Source spec, Attributes.Base local) {
        if (closed) throw new IllegalStateException("属性来源已关闭");
        double raw = switch (spec.kind()) {
            case SERVICE -> serviceValue(providers.get(spec.provider()), actor, spec.key());
            case BUKKIT -> bukkit.read(actor, spec.key());
            case PLACEHOLDER -> placeholders.attribute(actor, alias, local, spec.nonPlayer());
        };
        double value = raw * spec.scale() + spec.offset();
        if (!Double.isFinite(value)) throw new ArithmeticException("属性换算结果非有限数 " + alias);
        return value;
    }

    static double serviceValue(NamedService<SkillCombatProvider> service, UUID actor, String key) {
        var registration = service.requireRegistration();
        double value;
        try {
            value = registration.getProvider().attribute(actor, key);
        } catch (LinkageError failure) {
            throw new IllegalStateException("战斗服务属性读取失败 " + key, failure);
        }
        // A synchronous callback can unregister and even re-register the same provider object.
        if (service.requireRegistration() != registration)
            throw new IllegalStateException("读取期间属性服务已变更 " + key);
        if (!Double.isFinite(value)) throw new ArithmeticException("战斗服务属性不是有限值 " + key);
        return value;
    }

    void close() {
        closed = true;
        if (placeholders != null) placeholders.close();
        providers.values().forEach(NamedService::close);
    }
}
