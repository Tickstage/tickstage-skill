package dev.tickstage.skill.paper.api;

import java.util.Map;
import java.util.UUID;

/**
 * Register through Bukkit's ServicesManager using TickstageSkill's API classes.
 * All calls are synchronous on the primary server thread. Never block on storage,
 * network I/O or another thread, and do not call back into the skill resource API.
 *
 * <p>The selected provider owns all configured resources, including account creation,
 * initial balances, regeneration, persistence and eviction. It must use the same keys
 * and maxima as resources.yml. Missing accounts or uncertain results must throw.
 * TickstageSkill never retries a failed operation or falls back to a local account.
 */
public interface SkillResourceProvider {
    /** Stable lowercase identifier. Duplicate registrations with this ID disable selection. */
    String id();

    /** Return the current finite balance between zero and the resource maximum, inclusive. */
    double amount(UUID actor, String resource);

    /** Check the entire immutable cost without reserving or deducting anything. */
    boolean canPay(UUID actor, Map<String, Double> cost);

    /**
     * Atomically recheck and debit the entire immutable cost once. A prior canPay call is
     * optional and never guarantees payment. Return false for insufficient funds with no
     * partial debit. Each invocation is a distinct purchase.
     */
    boolean pay(UUID actor, Map<String, Double> cost);

    /** Apply one finite signed delta, clamp to [0, max] and return the new balance. */
    double add(UUID actor, String resource, double delta);
}
