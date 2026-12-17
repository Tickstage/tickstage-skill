package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;

import java.util.Objects;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Main-thread selection by exact ID. The first unique registration pins the owning plugin name. */
final class NamedService<T> implements Listener {
    private final ServicesManager services;
    private final Logger logger;
    private final Class<T> type;
    private final String id;
    private final Function<T, String> identify;
    private RegisteredServiceProvider<T> selected;
    private String owner;
    private String problem;
    private volatile boolean dirty;
    private boolean refreshing;
    private boolean closed;

    NamedService(ServicesManager services, Logger logger, Class<T> type, String id, Function<T, String> identify) {
        this.services = Objects.requireNonNull(services);
        this.logger = Objects.requireNonNull(logger);
        this.type = Objects.requireNonNull(type);
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少服务 ID " + type.getSimpleName());
        Skill.checkId(id);
        this.id = id;
        this.identify = Objects.requireNonNull(identify);
        refresh();
    }

    boolean available() {
        return current() != null;
    }

    String status() {
        if (closed) return "已关闭";
        if (current() != null) return "就绪 " + owner;
        if (dirty || refreshing) return "变更中";
        return problem == null ? "插件已禁用" : problem;
    }

    T require() {
        return requireRegistration().getProvider();
    }

    RegisteredServiceProvider<T> requireRegistration() {
        var registration = current();
        if (registration == null) throw new IllegalStateException(type.getSimpleName() + " 服务不可用 " + id);
        return registration;
    }

    private RegisteredServiceProvider<T> current() {
        if (closed || refreshing) return null;
        if (dirty) refresh();
        var match = selected;
        if (match == null || !match.getPlugin().isEnabled() || selected != match || dirty) return null;
        return match;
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
        if (service != type) return;
        if (asynchronous) {
            dirty = true;
        } else if (!closed) {
            if (refreshing) dirty = true;
            else refresh();
        }
    }

    private void refresh() {
        dirty = false;
        selected = null;
        problem = "未注册";
        refreshing = true;
        try {
            RegisteredServiceProvider<T> match = null;
            for (var registration : services.getRegistrations(type)) {
                try {
                    if (!id.equals(identify.apply(registration.getProvider()))) continue;
                } catch (RuntimeException | LinkageError failure) {
                    logger.log(Level.WARNING, "无法读取 " + type.getSimpleName() + " 服务 ID "
                            + registration.getPlugin().getName(), failure);
                    continue;
                }
                if (match != null) {
                    problem = "同名冲突";
                    logger.warning(type.getSimpleName() + " 服务 ID 冲突，暂停使用 " + id);
                    return;
                }
                match = registration;
            }
            if (match == null) {
                logger.warning("等待 " + type.getSimpleName() + " 服务注册 " + id);
                return;
            }
            String name = match.getPlugin().getName();
            if (owner != null && !owner.equals(name)) {
                problem = "所有者已变更";
                logger.warning(type.getSimpleName() + " 服务 " + id + " 拒绝从 " + owner + " 切换到 " + name);
                return;
            }
            // An external ID callback may change registrations or close this selector.
            if (closed || dirty) return;
            owner = name;
            problem = null;
            selected = match;
        } finally {
            refreshing = false;
        }
    }

    void close() {
        closed = true;
        selected = null;
    }
}
