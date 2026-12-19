package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.resource.ResourcePort;
import dev.tickstage.skill.paper.api.SkillResourceProvider;
import org.bukkit.plugin.ServicesManager;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;

/** One provider owns the whole ledger. Server ticks never regenerate a second balance locally. */
final class ExternalResources implements ResourcePort {
    private final NamedService<SkillResourceProvider> service;
    private Map<String, ResourceDefinition> definitions;
    private boolean busy;

    ExternalResources(ServicesManager services, Logger logger, String providerId,
                      Map<String, ResourceDefinition> definitions) {
        reconfigure(definitions);
        service = new NamedService<>(services, logger, SkillResourceProvider.class, providerId,
                SkillResourceProvider::id);
    }

    /** Only update the validation schema. The service continues to own every account. */
    void reconfigure(Map<String, ResourceDefinition> definitions) {
        if (busy) throw new IllegalStateException("Resource provider call in progress");
        var next = Map.copyOf(definitions);
        next.keySet().forEach(Skill::checkId);
        this.definitions = next;
    }

    NamedService<?> selector() { return service; }

    @Override
    public boolean available() {
        return !busy && service.available();
    }

    @Override
    public double amount(UUID actor, String resource, long now) {
        enter(actor);
        try {
            double max = maximum(resource);
            return balance(resource, max, service.require().amount(actor, resource));
        } finally {
            busy = false;
        }
    }

    @Override
    public boolean canPay(UUID actor, Map<String, Double> cost, long now) {
        return purchase(actor, cost, false);
    }

    @Override
    public boolean pay(UUID actor, Map<String, Double> cost, long now) {
        return purchase(actor, cost, true);
    }

    private boolean purchase(UUID actor, Map<String, Double> cost, boolean commit) {
        enter(actor);
        try {
            var snapshot = Map.copyOf(cost);
            boolean exceedsMax = false;
            for (var entry : snapshot.entrySet()) {
                double price = entry.getValue();
                if (!Double.isFinite(price) || price < 0) throw new IllegalArgumentException("Invalid resource cost");
                if (price > maximum(entry.getKey())) exceedsMax = true;
            }
            var provider = service.require();
            if (exceedsMax) return false;
            return commit ? provider.pay(actor, snapshot) : provider.canPay(actor, snapshot);
        } finally {
            busy = false;
        }
    }

    @Override
    public double add(UUID actor, String resource, double delta, long now) {
        enter(actor);
        try {
            if (!Double.isFinite(delta)) throw new IllegalArgumentException("Invalid resource change");
            double max = maximum(resource);
            return balance(resource, max, service.require().add(actor, resource, delta));
        } finally {
            busy = false;
        }
    }

    private void enter(UUID actor) {
        Objects.requireNonNull(actor);
        if (busy) throw new IllegalStateException("Recursive resource provider call");
        busy = true;
    }

    private double maximum(String resource) {
        var definition = definitions.get(resource);
        if (definition == null) throw new IllegalArgumentException("Unknown resource: " + resource);
        return definition.max();
    }

    private static double balance(String resource, double max, double value) {
        if (!(value >= 0 && value <= max)) throw new IllegalStateException("Invalid balance for " + resource);
        return value;
    }

    /** Release only our service reference. Provider accounts survive disconnects and shutdown. */
    @Override
    public void clear() {
        service.close();
    }
}
