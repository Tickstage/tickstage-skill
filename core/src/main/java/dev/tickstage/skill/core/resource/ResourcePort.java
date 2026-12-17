package dev.tickstage.skill.core.resource;

import java.util.Map;
import java.util.UUID;

/** Engine-thread resource backend. All times are absolute, nondecreasing server ticks. */
public interface ResourcePort {
    /** Checked before preparation and before release, even for skills that only grant resources. */
    default boolean available() { return true; }

    double amount(UUID actor, String resource, long now);

    /** Checks the entire cost without reserving or charging it. */
    boolean canPay(UUID actor, Map<String, Double> cost, long now);

    /**
     * Recheck and debit all entries atomically. Each invocation represents one purchase.
     * Call once per release, without retrying an ambiguous backend failure.
     */
    boolean pay(UUID actor, Map<String, Double> cost, long now);

    /** Apply a signed change, clamp to the configured range and return the new balance. */
    double add(UUID actor, String resource, double delta, long now);

    /** Explicitly discard an account. Temporary disconnects should retain it. */
    default void forget(UUID actor) {}
    default void tick(long now) {}
    default void clear() {}
}
