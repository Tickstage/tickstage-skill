package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.Skill;

import java.util.Map;

/** Immutable program retained by each instance even when its originating skill is reloaded. */
public record ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs) {
    public ObjectSpec {
        Skill.checkId(group);
        if (lifetimeTicks < 1 || lifetimeTicks > 72000)
            throw new IllegalArgumentException("Object lifetime must be in 1..72000 ticks");
        Skill.checkId(initial);
        if (verbs.size() > 32) throw new IllegalArgumentException("At most 32 object verbs");
        verbs = Map.copyOf(verbs);
        verbs.forEach((verb, state) -> {
            Skill.checkId(verb);
            Skill.checkId(state);
        });
    }
}
