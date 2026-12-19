package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.passive.Passive;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** Shared validation before publishing a server catalog or an offline pack. */
public final class ApiOnly {
    private ApiOnly() {}

    public static Set<String> parse(String source, String yaml) {
        var field = AttributeSources.section(AttributeSources.root(source, yaml), "api-only-skills");
        if (field == null) return Set.of();
        if (field.node() instanceof org.yaml.snakeyaml.nodes.SequenceNode seq && seq.getValue().isEmpty()) return Set.of();
        var ids = new HashSet<String>();
        for (var entry : field.sequence(Integer.MAX_VALUE)) ids.add(SkillCompiler.identifier(entry));
        return Set.copyOf(ids);
    }

    public static void validate(Set<String> exclusive, Set<String> skills, Collection<Combo> combos,
                                Collection<Passive> passives, Collection<BindingCompiler.Binding> bindings) {
        if (exclusive.isEmpty()) return;
        for (String id : exclusive)
            if (!skills.contains(id)) throw new IllegalArgumentException("api-only-skills: unknown skill " + id);
        for (var combo : combos) for (var step : combo.steps())
            check(exclusive, step.skillId(), "combo " + combo.id());
        for (var passive : passives) check(exclusive, passive.skillId(), "passive " + passive.id());
        for (var binding : bindings) if (binding.operation() == BindingCompiler.Operation.SKILL)
            check(exclusive, binding.skill(), "binding");
    }

    private static void check(Set<String> exclusive, String id, String source) {
        if (exclusive.contains(id)) throw new IllegalArgumentException(source + " references api-only-skills: " + id);
    }
}
