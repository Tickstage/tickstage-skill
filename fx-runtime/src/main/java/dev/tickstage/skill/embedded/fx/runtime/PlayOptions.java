package dev.tickstage.skill.embedded.fx.runtime;

public record PlayOptions(boolean untilStopped, Integer timeoutTicks, boolean stopOnCasterDeath, String tag) {
    public static final PlayOptions DEFAULT = new PlayOptions(false, null, true, null);
    public static final PlayOptions HOLD = new PlayOptions(true, null, true, null);

    public PlayOptions {
        if (timeoutTicks != null && (timeoutTicks < 1 || timeoutTicks > 72_000)) {
            throw new IllegalArgumentException("timeoutTicks 须在 1..72000");
        }
    }

    public PlayOptions withTag(String v) { return new PlayOptions(untilStopped, timeoutTicks, stopOnCasterDeath, v); }
}
