package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import java.util.List;
import java.util.Map;

final class SkillFixture {
    static Skill enemy(String id, String name, double range, List<Action> effects) {
        return new Skill(id, name, range, new Skill.Preparation(0, true, null, null), 0,
                effects, Map.of(), Skill.Target.ENEMY, 0, 1);
    }
}
