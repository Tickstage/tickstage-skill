package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.AttributeSources.Source;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.paper.api.SkillCombatProvider;
import org.bukkit.Server;
import org.bukkit.event.Listener;
import org.bukkit.plugin.ServicesManager;

import java.util.*;
import java.util.logging.Logger;

/** Resolve each provider once, but never cache live entity values. No route can commit damage. */
final class AttributeRoutes {
    private final Map<String, Route> sources = new HashMap<>();
    static final class Route {
        final Source spec;
        boolean reading;
        long calls, errors, nanos, max;

        Route(Source spec) { this.spec = spec; }

        String statistics() {
            return String.format(Locale.ROOT, "读取 %d  异常 %d  平均 %.3f 微秒  最大 %.3f 微秒",
                    calls, errors, calls == 0 ? 0 : nanos / 1e3 / calls, max / 1e3);
        }
    }
    private final Map<String, NamedService<SkillCombatProvider>> providers = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final PlaceholderAttributes placeholders;
    private final BukkitAttributes bukkit;
    private final NativeAttributes aura, mythic;
    private boolean closed;

    AttributeRoutes(ServicesManager services, Logger logger, Server server, Map<String, Source> sources,
                    String primaryId, NamedService<SkillCombatProvider> primary) {
        PlaceholderAttributes placeholder = null;
        var keys = new HashSet<String>();
        var auraKeys = new HashSet<String>();
        var mythicKeys = new HashSet<String>();
        for (var entry : sources.entrySet()) {
            var alias = entry.getKey();
            var spec = entry.getValue();
            this.sources.put(alias, new Route(spec));
            switch (spec.kind()) {
                case SERVICE -> providers.computeIfAbsent(spec.provider(), id -> {
                    if (primary != null && id.equals(primaryId)) return primary;
                    var service = new NamedService<>(services, logger, SkillCombatProvider.class, id, SkillCombatProvider::id);
                    listeners.add(service);
                    return service;
                });
                case BUKKIT -> keys.add(spec.key());
                case AURASKILLS -> auraKeys.add(spec.key());
                case MYTHICLIB -> mythicKeys.add(spec.key());
                case PLACEHOLDER -> {
                    if (placeholder == null) placeholder = new PlaceholderAttributes(server);
                }
            }
        }
        aura = auraKeys.isEmpty() ? null : new NativeAttributes(server, "AuraSkills", auraKeys, AuraSkillsStats::new);
        if (aura != null) listeners.add(aura);
        mythic = mythicKeys.isEmpty() ? null : new NativeAttributes(server, "MythicLib", mythicKeys, MythicLibStats::new);
        if (mythic != null) listeners.add(mythic);
        bukkit = keys.isEmpty() ? null : new BukkitAttributes(server, keys);
        placeholders = placeholder;
        if (placeholders != null) listeners.add(placeholders);
    }

    boolean placeholderAvailable() { return placeholders != null && placeholders.available(); }

    List<Listener> listeners() { return List.copyOf(listeners); }

    boolean available(Set<String> required) {
        return available(required, null, null);
    }

    boolean available(Set<String> required, UUID caster, UUID target) {
        if (closed) return false;
        if (sources.isEmpty()) return true;
        boolean checkedPlaceholders = false, checkedAura = false, checkedMythic = false;
        for (var key : required) {
            var route = sources.get(key);
            if (route == null) continue;
            var spec = route.spec;
            switch (spec.kind()) {
                case SERVICE -> {
                    if (!providers.get(spec.provider()).available()) return false;
                }
                case PLACEHOLDER -> {
                    if (!checkedPlaceholders && !placeholders.available()) return false;
                    checkedPlaceholders = true;
                }
                case AURASKILLS -> {
                    if (!aura.available(spec.key(), checkedAura ? null : caster, checkedAura ? null : target)) return false;
                    checkedAura = true;
                }
                case MYTHICLIB -> {
                    if (!mythic.available(spec.key(), checkedMythic ? null : caster, checkedMythic ? null : target)) return false;
                    checkedMythic = true;
                }
                case BUKKIT -> { /* resolved at startup */ }
            }
        }
        return true;
    }

    Route source(String alias) { return sources.get(alias); }
    Set<String> keys() { return Set.copyOf(sources.keySet()); }

    double read(UUID actor, String alias, Route route, Attributes.Base local) {
        if (closed) throw new IllegalStateException("属性来源已关闭");
        if (route.reading) throw new IllegalStateException("属性读取重入 " + alias);
        route.reading = true;
        long start = System.nanoTime();
        try {
            Source spec = route.spec;
            double raw = switch (spec.kind()) {
                case SERVICE -> serviceValue(providers.get(spec.provider()), actor, spec.key());
                case BUKKIT -> bukkit.read(actor, spec.key());
                case AURASKILLS -> aura.read(actor, alias, spec, local);
                case MYTHICLIB -> mythic.read(actor, alias, spec, local);
                case PLACEHOLDER -> placeholders.read(actor, alias, spec, local);
            };
            double value = raw * spec.scale() + spec.offset();
            if (!Double.isFinite(value)) throw new ArithmeticException("属性换算结果非有限数 " + alias);
            return value;
        } catch (RuntimeException failure) {
            route.errors++;
            throw failure;
        } finally {
            route.reading = false;
            long elapsed = System.nanoTime() - start;
            route.calls++;
            route.nanos += elapsed;
            route.max = Math.max(route.max, elapsed);
        }
    }

    String origin(String alias) {
        var spec = sources.get(alias).spec;
        String source = switch (spec.kind()) {
            case SERVICE -> spec.provider();
            case PLACEHOLDER -> "PlaceholderAPI";
            case BUKKIT -> "Bukkit";
            case AURASKILLS -> "AuraSkills";
            case MYTHICLIB -> "MythicLib";
        };
        return source + " " + spec.key() + "  × " + spec.scale() + " + " + spec.offset()
                + (spec.nonPlayer() == null ? "" : "  非玩家原值 " + spec.nonPlayer());
    }

    /** Reading service availability must not invoke attribute callbacks or expand placeholders. */
    List<String> describe(Collection<Skill> skills, boolean builtin) {
        var lines = new ArrayList<String>();
        for (String key : new TreeSet<>(sources.keySet())) {
            var route = sources.get(key);
            var spec = route.spec;
            String status = switch (spec.kind()) {
                case SERVICE -> providers.get(spec.provider()).status();
                case PLACEHOLDER -> placeholders.available() ? "插件就绪" : "插件未就绪";
                case BUKKIT -> "已注册";
                case AURASKILLS -> aura.status(spec.key());
                case MYTHICLIB -> mythic.status(spec.key());
            };
            lines.add(key + "  " + origin(key) + "  " + status + "  " + route.statistics());
            if (!available(Set.of(key))) {
                var affected = skills.stream().filter(skill -> skill.requiredAttributes(builtin).contains(key))
                        .map(Skill::id).sorted().toList();
                if (!affected.isEmpty()) lines.add("依赖 " + key + " 的技能 " + affected);
            }
        }
        return lines;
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
        if (aura != null) aura.close();
        if (mythic != null) mythic.close();
        if (placeholders != null) placeholders.close();
        providers.values().forEach(NamedService::close);
    }
}
