package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.combo.Combo;

import java.util.ArrayList;
import java.util.Set;

import static dev.tickstage.skill.compiler.SkillCompiler.identifier;
import static dev.tickstage.skill.compiler.SkillCompiler.ticks;

public final class ComboCompiler {
    public Combo compile(String source, String yaml, Set<String> skillIds) {
        var root = YamlValue.parse(source, yaml).fields("id", "steps");
        String id = identifier(root.require("id"));
        var entries = root.require("steps");
        var steps = new ArrayList<Combo.Step>();
        for (var entry : entries.sequence(16)) {
            var fields = entry.fields("skill", "window");
            var reference = fields.require("skill");
            String skill = identifier(reference);
            if (!skillIds.contains(skill)) throw reference.error("unknown skill: " + skill);
            var window = fields.get("window");
            int duration = window == null ? 15 : ticks(window, 0);
            if (duration < 1 || duration > 1200) throw window.error("expected combo window in [1, 1200] ticks");
            steps.add(new Combo.Step(skill, duration));
        }
        if (steps.size() < 2) throw entries.error("expected 2..16 combo steps");
        return new Combo(id, steps);
    }
}
