package dev.tickstage.skill.core.object;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.variable.Variables;

import java.util.Map;
import java.util.List;
import dev.tickstage.skill.core.Action;
import java.util.Set;
import dev.tickstage.skill.core.object.movement.MotionSpec;

/** Immutable program retained by each instance even when its originating skill is reloaded. */
public record ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs, MotionSpec motion,
                         List<Action> onDamage, int maxTargets, boolean retarget) {
    public ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs, MotionSpec motion,
                      List<Action> onDamage) {
        this(group, lifetimeTicks, initial, verbs, motion, onDamage, 1, false);
    }

    public ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs, MotionSpec motion) {
        this(group, lifetimeTicks, initial, verbs, motion, List.of());
    }

    private static int budget(List<Action> actions, int depth) {
        int total = 0;
        for (var action : actions) {
            total++;
            if (action instanceof Action.Branch b) {
                if (depth >= 4) throw new IllegalArgumentException("onDamage exceeds 4 branches in depth");
                total += budget(b.thenActions(), depth+1) + budget(b.elseActions(), depth+1);
            } else if (action instanceof Action.Write write) {
                if (write.key().scope() != Variables.Scope.OBJECT)
                    throw new IllegalArgumentException("spawn.onDamage writes require var.object.*");
            } else if (!(action instanceof Action.Fx fx && fx.at() != Action.Fx.Anchor.POINT
                    || action instanceof Action.Status || action instanceof Action.RemoveStatus
                    || action instanceof Action.Resource || action instanceof Action.Heal
                    || action instanceof Action.Extension))
                throw new IllegalArgumentException("Unsupported object onDamage action");
            if (total > 16) throw new IllegalArgumentException("onDamage exceeds 16 nodes");
        }
        return total;
    }

    public ObjectSpec(String group, int lifetimeTicks, String initial, Map<String, String> verbs) {
        this(group, lifetimeTicks, initial, verbs, null);
    }

    public ObjectSpec {
        Skill.checkId(group);
        if (maxTargets < 1 || maxTargets > 8) throw new IllegalArgumentException("Expected maxTargets in [1,8]");
        if (motion == null && (maxTargets != 1 || retarget))
            throw new IllegalArgumentException("maxTargets and retarget require motion");
        onDamage = List.copyOf(onDamage);
        if (!onDamage.isEmpty()) {
            if (motion == null || motion.damage() <= 0 || onDamage.size() > 8)
                throw new IllegalArgumentException("onDamage requires damaging motion and 1..8 actions");
            budget(onDamage, 0);
        }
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
