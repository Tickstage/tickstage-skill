package dev.tickstage.skill.core.combat;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;

import java.util.Map;
import java.util.Objects;
import java.util.function.DoubleSupplier;

/** Resolves an amount before handing the hit to exactly one damage backend. */
public final class DamagePipeline {
    /** Base providers can explicitly supply these defaults for supported combat keys. */
    public static final Map<String, Double> DEFAULTS = Map.of(
            "physical_defense", 0d, "magic_defense", 0d,
            "physical_penetration", 0d, "magic_penetration", 0d,
            "crit_chance", 0d, "crit_multiplier", 1.5,
            "damage_multiplier", 1d, "damage_reduction", 0d);

    @FunctionalInterface
    public interface Resolver {
        /** Pure calculation. Zero means immunity. Never apply damage here. */
        double resolve(DamageRequest request);
    }

    @FunctionalInterface
    public interface Committer {
        DamageResult commit(DamageRequest request);
    }

    private final Resolver resolver;
    private final Committer committer;

    public DamagePipeline(Committer committer) {
        this(DamageRequest::amount, committer);
    }

    public DamagePipeline(Resolver resolver, Committer committer) {
        this.resolver = Objects.requireNonNull(resolver);
        this.committer = Objects.requireNonNull(committer);
    }

    /** No fallback or retry, even if the backend throws or returns UNKNOWN. */
    public DamageResult apply(DamageRequest request) {
        Objects.requireNonNull(request);
        double amount = resolver.resolve(request);
        if (amount == 0) return new DamageResult(DamageResult.Outcome.IMMUNE, 0);
        var resolved = amount == request.amount() ? request : new DamageRequest(
                request.caster(), request.target(), request.skillId(), amount, request.type());
        return Objects.requireNonNull(committer.commit(resolved));
    }

    /**
     * Physical and magic hits use flat penetration and 100 / (100 + remaining defense).
     * Chance and reduction are fractions clamped to [0, 1]. Other types pass through.
     * The backend may still apply its own mitigation. Missing attribute errors propagate.
     */
    public static Resolver builtin(Attributes attributes, DoubleSupplier random) {
        Objects.requireNonNull(attributes);
        Objects.requireNonNull(random);
        return request -> {
            String type = request.type();
            if (!type.equals("physical") && !type.equals("magic")) return request.amount();
            var caster = request.caster();
            var target = request.target();
            double defense = attributes.get(target, type + "_defense");
            double penetration = Math.max(0, attributes.get(caster, type + "_penetration"));
            double remaining = Math.max(0, defense - penetration);
            double multiplier = Math.max(0, attributes.get(caster, "damage_multiplier"));
            double reduction = Math.clamp(attributes.get(target, "damage_reduction"), 0, 1);
            double chance = Math.clamp(attributes.get(caster, "crit_chance"), 0, 1);
            double amount = request.amount() * (100 / (100 + remaining)) * (1 - reduction) * multiplier;
            if (amount > 0 && chance > 0 && (chance == 1 || roll(random) < chance))
                amount *= Math.max(1, attributes.get(caster, "crit_multiplier"));
            return amount;
        };
    }

    private static double roll(DoubleSupplier random) {
        double value = random.getAsDouble();
        if (!(value >= 0 && value < 1)) throw new IllegalArgumentException("Expected roll in [0, 1)");
        return value;
    }
}
