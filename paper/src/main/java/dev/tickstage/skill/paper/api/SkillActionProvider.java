package dev.tickstage.skill.paper.api;

import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;

/**
 * One trusted action per registration. Depend on TickstageSkill, compile against its JAR
 * without shading it, and register this service through Bukkit's ServicesManager on the
 * main thread. For example, the action below takes one signed number and one string:
 * <pre>{@code
 * public ExtensionSignature signature() {
 *     return new ExtensionSignature("demo:mark", Set.of("power"), Set.of("element"));
 * }
 * public void execute(ExtensionCall call) {
 *     mark(call.caster(), call.target(), call.args().get("power"), call.options().get("element"));
 * }
 * }</pre>
 * All parameters are required. Only one provider may own an ID. To change the contract,
 * unregister first. Reuse the same plugin name or choose a new ID.
 */
public interface SkillActionProvider {
    /** Stable, side-effect-free declaration. Read when registrations change. */
    ExtensionSignature signature();

    /**
     * Synchronous on the primary thread. Honor protections, do not block, and resolve UUIDs
     * at use time. The engine supplies the current recipient, including real impact targets.
     * Damage is subject to your own event handling. No automatic retry or refund on failure.
     * Separate hits, victims and zone pulses are distinct calls.
     */
    void execute(ExtensionCall call);
}
