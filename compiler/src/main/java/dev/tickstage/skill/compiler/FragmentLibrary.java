package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Load-time graph traversal. Only the immutable compiled fragments survive loading. */
final class FragmentLibrary {
    record Fragment(List<Action> actions, Set<String> topLevelKeys, int depth, int cost) {}

    private record Definition(String id, YamlValue effects) {
        static Definition parse(String source, String yaml) {
            var root = YamlValue.parse(source, yaml).fields("id", "effects");
            return new Definition(SkillCompiler.identifier(root.require("id")), root.require("effects"));
        }
    }

    private final SkillCompiler compiler;
    private final SkillValidation validation;
    private final Map<String, Definition> definitions;
    private final Map<String, Fragment> compiled = new HashMap<>();
    private final List<String> active = new ArrayList<>();

    FragmentLibrary(SkillCompiler compiler, Path directory, SkillValidation validation) throws IOException {
        this.compiler = compiler;
        this.validation = validation;
        definitions = DefinitionFiles.load(directory, "共享片段", Definition::parse, Definition::id);
    }

    Map<String, Fragment> load() {
        definitions.forEach((id, definition) -> resolve(id, definition.effects()));
        return Map.copyOf(compiled);
    }

    /** Check a definition in isolation. Target restrictions belong to the receiving skill. */
    static void validate(YamlValue at, String label, List<Action> actions, SkillValidation validation) {
        try {
            Skill.checkRelease(actions);
            if (validation != null) validation.checkActions(label, actions);
        } catch (IllegalArgumentException error) {
            throw at.error(error.getMessage());
        }
    }

    Fragment resolve(String id, YamlValue reference) {
        var cached = compiled.get(id);
        if (cached != null) return cached;
        var definition = definitions.get(id);
        if (definition == null) throw reference.error("unknown shared fragment: " + id);
        if (active.contains(id))
            throw reference.error("shared fragment cycle: " + String.join(" -> ", active) + " -> " + id);
        if (active.size() >= 16) throw reference.error("fragment call depth exceeds 16");
        active.add(id);
        try {
            var effects = definition.effects();
            var fragment = compiler.compileShared(effects, this);
            validate(effects, "共享片段 " + id, fragment.actions(), validation);
            compiled.put(id, fragment);
            return fragment;
        } finally {
            active.removeLast();
        }
    }
}
