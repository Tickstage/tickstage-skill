import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.paper.api.SkillLevelProvider;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import java.util.UUID;

/** Example for a plugin that owns its input and caches its unlocks locally. */
public record ExternalSkills(TickstageSkillApi api, SkillLevelProvider levels) {
    public TickstageSkillApi.Result activate(UUID actor, UUID target, String skill, GroundPoint point) {
        int maximum = api.maxLevel(skill);
        int level = levels.level(actor, skill);
        if (level < 1 || level > maximum) return TickstageSkillApi.Result.NOT_AUTHORIZED;
        java.util.function.BooleanSupplier permit = () -> {
            int current = levels.level(actor, skill);
            return current >= level && current <= maximum;
        };
        return point == null ? api.cast(actor, target, skill, level, permit)
                             : api.castAt(actor, point, skill, level, permit);
    }
}
