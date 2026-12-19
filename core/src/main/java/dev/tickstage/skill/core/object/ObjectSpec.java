package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.Skill;

import java.util.Map;
import java.util.Set;
import dev.tickstage.skill.core.object.movement.MotionSpec;

/** Immutable program retained by each instance even when its originating skill is reloaded. */
public record ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs, MotionSpec motion) {
    public ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs) {
        this(group, lifetimeTicks, initial, verbs, null);
    }

    public ObjectSpec {
        Skill.checkId(group);
        if (lifetimeTicks < 1 || lifetimeTicks > 72000)
            throw new IllegalArgumentException("Object lifetime must be in 1..72000 ticks");
        Skill.checkId(initial);
        if (verbs.size() > 32) throw new IllegalArgumentException("At most 32 object verbs");
        verbs = Map.copyOf(verbs);
        if (motion != null && (!Set.of("orbit", "guard").contains(initial)
                || !Set.of("orbit", "guard", "formation", "seek", "return").containsAll(verbs.values())))
            throw new IllegalArgumentException("Motion requires initial orbit or guard and known flight states");
        verbs.forEach((verb, state) -> {
            Skill.checkId(verb);
            Skill.checkId(state);
        });
    }
}
