package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.ActionCatalog;
import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.paper.api.SkillActionProvider;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One main-thread snapshot for all action IDs. No service scans or declaration calls per hit. */
final class ExternalActions implements Listener {
    private record Entry(ExtensionSignature signature, RegisteredServiceProvider<SkillActionProvider> service,
                         Stats stats) {}

    /** Cheap per-registration totals. The percentile ring is shared by all actions. */
    private static final class Stats {
        long calls, failures, nanos, max;

        void record(long elapsed, boolean failed) {
            calls++;
            if (failed) failures++;
            nanos += elapsed;
            max = Math.max(max, elapsed);
        }

        String describe() {
            return String.format(Locale.ROOT, "本次注册调用 %d  异常 %d  平均 %.3f 微秒  最大 %.3f 微秒",
                    calls, failures, calls == 0 ? 0 : nanos / 1e3 / calls, max / 1e3);
        }
    }

    private final TickSamples samples = new TickSamples(1200);
    TickSamples.Snapshot timings() { return samples.snapshot(); }

    static String timing(TickSamples.Snapshot stats) {
        return String.format(Locale.ROOT,
                "扩展回调（已计入施法或引擎推进，最近 %d 次，微秒） P50 %.3f  P95 %.3f  P99 %.3f  最大 %.3f",
                stats.count(), stats.p50() * 1000, stats.p95() * 1000, stats.p99() * 1000, stats.max() * 1000);
    }

    private final ServicesManager services;
    private final Logger logger;
    private final Map<String, String> owners = new HashMap<>();
    private Map<String, Entry> active = Map.of();
    private Set<String> conflicts = Set.of();
    private volatile boolean dirty = true;
    private boolean refreshing, executing, closed;
    private long delivered, failures;
    private final Set<String> warned = new HashSet<>();

    ExternalActions(ServicesManager services, Logger logger) {
        this.services = services;
        this.logger = logger;
    }

    @EventHandler public void registered(ServiceRegisterEvent event) {
        changed(event.getProvider().getService(), event.isAsynchronous());
    }

    @EventHandler public void unregistered(ServiceUnregisterEvent event) {
        changed(event.getProvider().getService(), event.isAsynchronous());
    }

    void changed(Class<?> type, boolean asynchronous) {
        if (type != SkillActionProvider.class) return;
        dirty = true;
        if (!asynchronous) refresh();
    }

    void refresh() {
        if (!dirty || closed || refreshing) return;
        refreshing = true;
        dirty = false;
        var previous = active;
        active = Map.of();
        conflicts = Set.of();
        try {
            var next = new HashMap<String, Entry>();
            var blocked = new HashSet<String>();
            for (var service : services.getRegistrations(SkillActionProvider.class)) {
                try {
                    var signature = Objects.requireNonNull(service.getProvider().signature());
                    String id = signature.id();
                    String owner = service.getPlugin().getName();
                    var prior = previous.get(id);
                    var stats = prior != null && prior.service == service && signature.equals(prior.signature)
                            ? prior.stats : new Stats();
                    if (!owner.equals(owners.getOrDefault(id, owner))
                            || next.putIfAbsent(id, new Entry(signature, service, stats)) != null) blocked.add(id);
                } catch (RuntimeException | LinkageError error) {
                    logger.log(Level.WARNING, "无法读取技能扩展声明 " + service.getPlugin().getName(), error);
                }
                if (dirty || closed) return;
            }
            blocked.forEach(next::remove);
            next.forEach((id, entry) -> owners.putIfAbsent(id, entry.service.getPlugin().getName()));
            if (dirty || closed) return;
            active = Map.copyOf(next);
            conflicts = Set.copyOf(blocked);
            warned.retainAll(active.keySet());
        } catch (RuntimeException | LinkageError error) {
            logger.log(Level.WARNING, "读取技能扩展注册表失败，等待下次服务变更", error);
        } finally {
            refreshing = false;
        }
    }

    private Entry current(ExtensionSignature signature) {
        if (closed || executing || refreshing) return null;
        refresh();
        var entry = active.get(signature.id());
        if (entry == null || !signature.equals(entry.signature)) return null;
        if (!entry.service.getPlugin().isEnabled() || dirty || active.get(signature.id()) != entry) return null;
        return entry;
    }

    boolean available(ExtensionSignature signature) { return current(signature) != null; }

    void execute(ExtensionCall call) {
        var entry = current(call.signature());
        if (entry == null) return;
        var provider = entry.service.getProvider();
        executing = true;
        Throwable failure = null;
        long start = System.nanoTime();
        try {
            provider.execute(call);
            delivered++;
        } catch (RuntimeException | LinkageError error) {
            failure = error;
            failures++;
        } finally {
            long elapsed = System.nanoTime() - start;
            executing = false;
            samples.record(elapsed);
            entry.stats.record(elapsed, failure != null);
        }
        if (failure != null) {
            String id = call.signature().id();
            if (warned.add(id)) logger.log(Level.WARNING, "技能扩展执行异常，未重试 " + id + " 技能 " + call.skillId(), failure);
        }
    }

    ActionCatalog snapshot() {
        refresh();
        var entries = active;
        var available = new ArrayList<ExtensionSignature>();
        for (var entry : entries.values()) {
            if (available(entry.signature)) available.add(entry.signature);
        }
        if (dirty || refreshing || executing || closed || entries != active)
            throw new IllegalStateException("扩展服务正在变更，请重试");
        return new ActionCatalog(available);
    }

    List<String> describe(Collection<Skill> skills) {
        refresh();
        var lines = new ArrayList<String>();
        int ready = 0;
        for (var entry : new TreeMap<>(active).values()) {
            var signature = entry.signature;
            boolean enabled = available(signature);
            if (enabled) ready++;
            lines.add(signature.id() + "  " + owners.get(signature.id()) + (enabled ? "" : "  已停用")
                    + "  args " + signature.args() + "  options " + signature.options() + "  " + entry.stats.describe());
        }
        lines.addFirst("技能扩展可用 " + ready + "  冲突 " + conflicts.size()
                + "  累计执行成功 " + delivered + "  异常 " + failures);
        for (var id : new TreeSet<>(conflicts)) lines.add(id + "  注册冲突或所有者已变更");
        for (var skill : skills) {
            for (var required : skill.extensions()) {
                if (available(required)) continue;
                String reason = conflicts.contains(required.id()) ? "注册冲突"
                        : active.containsKey(required.id()) ? "参数不匹配或服务已禁用" : "未注册";
                lines.add(skill.id() + "  " + required.id() + "  " + reason
                        + "  所需 args " + required.args() + "  options " + required.options());
            }
        }
        return lines;
    }

    void close() {
        closed = true;
        active = Map.of();
        conflicts = Set.of();
        owners.clear();
        warned.clear();
    }
}
