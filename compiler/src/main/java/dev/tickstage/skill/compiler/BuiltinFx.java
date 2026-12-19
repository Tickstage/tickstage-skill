package dev.tickstage.skill.compiler;

import java.util.Set;

/** Only the reserved identifiers belong to the compiler. Paper owns the drawings. */
public final class BuiltinFx {
    private BuiltinFx() {}
    private static final Set<String> SHAPES = Set.of("tickstage:vortex", "tickstage:solar", "tickstage:aegis",
            "tickstage:bloom", "tickstage:thunder", "tickstage:wind");
    public static boolean shape(String id) { return SHAPES.contains(id); }
}
