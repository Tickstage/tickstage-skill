package dev.tickstage.skill.core.resource;

import java.util.Map;
import java.util.UUID;

public interface ResourcePort {
    default boolean available() { return true; }

    double amount(UUID actor, String resource, long now);

    boolean canPay(UUID actor, Map<String, Double> cost, long now);

    boolean pay(UUID actor, Map<String, Double> cost, long now);

    double add(UUID actor, String resource, double delta, long now);

    default void forget(UUID actor) {}
    default void tick(long now) {}
    default void clear() {}
}
