package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.status.StatusDefinition;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

public final class SkillValidation {
    private final Map<String, ResourceDefinition> resources;
    private final Predicate<String> attribute;
    private final Predicate<String> damageType;
    private final Predicate<String> fx;
    private final ActionCatalog actions;

    public SkillValidation(Map<String, ResourceDefinition> resources, Predicate<String> attribute,
                           Predicate<String> damageType, Predicate<String> fx) {
        this(Map.copyOf(resources), attribute, damageType, fx, null);
    }

    private SkillValidation(Map<String, ResourceDefinition> resources, Predicate<String> attribute,
                            Predicate<String> damageType, Predicate<String> fx, ActionCatalog actions) {
        this.resources = resources;
        this.actions = actions;
        this.attribute = attribute;
        this.damageType = damageType;
        this.fx = fx;
    }

    public static SkillValidation effectsOnly(Predicate<String> fx) {
        return new SkillValidation(null, key -> true, type -> true, fx, null);
    }

    public SkillValidation withAttributes(Predicate<String> supported) {
        return new SkillValidation(resources, java.util.Objects.requireNonNull(supported), damageType, fx, actions);
    }

    public SkillValidation withActions(ActionCatalog catalog) {
        return new SkillValidation(resources, attribute, damageType, fx, java.util.Objects.requireNonNull(catalog));
    }

    public void check(String source, Skill skill) {
        if (resources != null) skill.cost().forEach((id, price) -> {
            var resource = resources.get(id);
            if (resource == null) throw new IllegalArgumentException(source + " 未定义的资源 " + id);
            if (price > resource.max()) throw new IllegalArgumentException(source + " 消耗超过资源上限 " + id);
        });
        if (skill.preparation().fx() != null) checkActions(source, List.of(skill.preparation().fx()));
        checkActions(source, skill.release());
    }

    public void check(String source, StatusDefinition status) {
        for (var modifier : status.modifiers()) checkAttribute(source, modifier.key());
        if (status.periodic() != null) checkActions(source, List.of(status.periodic()));
        if (status.onFull() != null) checkActions(source, List.of(status.onFull()));
    }

    void checkReferences(String source, Set<String> attributes, Set<String> balances) {
        attributes.forEach(key -> checkAttribute(source, key));
        if (resources != null) {
            for (String id : balances)
                if (!resources.containsKey(id)) throw new IllegalArgumentException(source + " 未定义的资源 " + id);
        }
    }

    private void checkAttribute(String source, String key) {
        if (!attribute.test(key)) throw new IllegalArgumentException(source + " 不支持的属性 " + key);
    }

    void checkActions(String source, List<Action> actions) {
        for (var action : actions) {
            switch (action) {
                case Action.Branch branch -> {
                    checkReferences(source, branch.condition().attributes(), branch.condition().resources());
                    checkActions(source, branch.thenActions());
                    checkActions(source, branch.elseActions());
                }
                case Action.Zone zone -> {
                    var spec = zone.spec();
                    if (spec.selection().where() != null)
                        checkReferences(source, spec.selection().where().attributes(), spec.selection().where().resources());
                    if (spec.fx() != null && !spec.fx().id().equals(Action.Fx.BOUNDARY) && !fx.test(spec.fx().id()))
                        throw new IllegalArgumentException(source + " zone.fx 不支持的特效 " + spec.fx().id());
                    checkActions(source, spec.onEnter());
                    checkActions(source, spec.onExit());
                    checkActions(source, spec.onPulse());
                    checkActions(source, spec.onExpire());
                    if (spec.onResolve() != null) {
                        checkActions(source, spec.onResolve().members());
                        if (spec.onResolve().otherwise() != null) checkActions(source, List.of(spec.onResolve().otherwise()));
                    }
                }
                case Action.Area area -> {
                    if (area.selection().where() != null)
                        checkReferences(source, area.selection().where().attributes(), area.selection().where().resources());
                    checkActions(source, area.effects());
                }
                case Action.Projectile p -> {
                    if (p.flightFx() != null) checkActions(source, List.of(p.flightFx()));
                    checkActions(source, p.onHit());
                }
                case Action.Chain chain -> checkActions(source, chain.effects());
                case Action.Repeat repeat -> checkActions(source, repeat.effects());
                case Action.Resource change -> {
                    if (resources != null && !resources.containsKey(change.id()))
                        throw new IllegalArgumentException(source + " 未定义的资源 " + change.id());
                }
                case Action.Write write -> checkReferences(source, write.value().attributes(), write.value().resources());
                case Action.Spawn spawn -> {
                    checkActions(source, spawn.spec().onDamage());
                    if (spawn.spec().motion() != null && spawn.spec().motion().damage() > 0 && !damageType.test("physical"))
                        throw new IllegalArgumentException(source + " 不支持的伤害类型 physical");
                }
                case Action.Command ignored -> {}
                case Action.EndZone ignored -> {}
                case Action.Motion ignored -> {}
                case Action.Delay ignored -> {}
                case Action.Telegraph ignored -> {}
                case Action.Status ignored -> {}
                case Action.RemoveStatus ignored -> {}
                case Action.Fx effect -> {
                    if (!fx.test(effect.id())) throw new IllegalArgumentException(source + " 不支持的特效 " + effect.id());
                }
                case Action.Extension extension -> {
                    if (this.actions != null) this.actions.check(source, extension.signature());
                    extension.args().forEach((key, formula) ->
                            checkReferences(source + " extension " + extension.id() + ".args." + key,
                                    formula.attributes(), formula.resources()));
                }
                case Action.Heal heal -> checkReferences(source, heal.amount().attributes(), heal.amount().resources());
                case Action.Damage damage -> {
                    if (!damageType.test(damage.type()))
                        throw new IllegalArgumentException(source + " 不支持的伤害类型 " + damage.type());
                    checkReferences(source, damage.amount().attributes(), damage.amount().resources());
                    checkActions(source, damage.onDamage());
                }
            }
        }
    }
}
