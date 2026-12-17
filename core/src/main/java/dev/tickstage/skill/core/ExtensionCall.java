package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.GroundPoint;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Snapshot at the instant of an effect. The origin is the current chain hop or area center.
 * For a fixed area, origin is the source actor and pointOrigin is the actual center. Otherwise pointOrigin is null.
 * Numeric arguments are signed and unscaled. The provider decides where chargeScale applies.
 */
public record ExtensionCall(ExtensionSignature signature, UUID caster, UUID origin, UUID target,
                            String skillId, long tick, int level, double chargeScale,
                            Map<String, Double> args, Map<String, String> options, GroundPoint pointOrigin) {
    public ExtensionCall(ExtensionSignature signature, UUID caster, UUID origin, UUID target,
                         String skillId, long tick, int level, double chargeScale,
                         Map<String, Double> args, Map<String, String> options) {
        this(signature, caster, origin, target, skillId, tick, level, chargeScale, args, options, null);
    }

    public ExtensionCall {
        Objects.requireNonNull(caster);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(target);
        Objects.requireNonNull(skillId);
        Formula.checkLevel(level);
        if (tick < 0 || !(chargeScale >= 1 && chargeScale <= 16))
            throw new IllegalArgumentException("Invalid extension context");
        args = Map.copyOf(args);
        options = Map.copyOf(options);
        if (!args.keySet().equals(signature.args()) || !options.keySet().equals(signature.options()))
            throw new IllegalArgumentException("Extension signature mismatch");
        for (double value : args.values())
            if (!Double.isFinite(value)) throw new IllegalArgumentException("Nonfinite extension argument");
    }
}
