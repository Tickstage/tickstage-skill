package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Formula;
import dev.tickstage.skill.core.Skill;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Each load or skill compilation owns its graph traversal. Only the sealed catalog is shared. */
final class FragmentLibrary {
    record Fragment(List<Action> actions, Set<String> topLevelKeys, int depth, int cost) {}
    record Catalog(Map<String, Fragment> ready, Map<String, FragmentTemplate> templates, SkillValidation validation) {
        static final Catalog EMPTY = new Catalog(Map.of(), Map.of(), null);
    }

    private final SkillCompiler compiler;
    private final SkillValidation validation;
    private final Map<String, FragmentTemplate> definitions;
    private final Map<String, Fragment> compiled;
    private final boolean loading;
    private final List<String> active = new ArrayList<>();

    FragmentLibrary(SkillCompiler compiler, Path directory, SkillValidation validation) throws IOException {
        this.compiler = compiler;
        this.validation = validation;
        compiled = new HashMap<>();
        loading = true;
        definitions = DefinitionFiles.load(directory, "共享片段",
                (source, yaml) -> FragmentTemplate.shared(source, yaml, compiler, validation), FragmentTemplate::id);
    }

    FragmentLibrary(SkillCompiler compiler, Catalog catalog, SkillValidation validation) {
        this.compiler = compiler;
        this.validation = validation != null ? validation : catalog.validation();
        loading = false;
        compiled = catalog.ready();
        definitions = catalog.templates();
    }

    Catalog load() {
        var templates = new HashMap<String, FragmentTemplate>();
        definitions.forEach((id, definition) -> {
            if (!definition.defaults().isEmpty()) templates.put(id, definition);
            if (!compiled.containsKey(id)) {
                var result = compile(definition, definition.effects(), definition.defaults());
                if (definition.required().isEmpty()) compiled.put(id, result);
            }
        });
        return new Catalog(Map.copyOf(compiled), Map.copyOf(templates), validation);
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

    Fragment resolve(FragmentTemplate.Call call, Map<String, Formula.Argument> caller) {
        String id = call.id();
        var cached = compiled.get(id);
        if (cached != null && call.args().isEmpty()) return cached;
        var definition = definitions.get(id);
        if (definition == null) {
            if (cached != null) {
                var arg = call.args().entrySet().iterator().next();
                throw arg.getValue().error("unknown argument " + arg.getKey() + " for fragment " + id);
            }
            throw call.at().error("unknown shared fragment: " + id);
        }
        var bound = definition.bind(call, caller, compiler, validation);
        var result = compile(definition, call.at(), bound);
        // Only the initial graph walk can discover an uncached no-argument dependency.
        if (loading && call.args().isEmpty()) compiled.put(id, result);
        return result;
    }

    private Fragment compile(FragmentTemplate definition, YamlValue reference, Map<String, Formula.Argument> params) {
        String id = definition.id();
        if (active.contains(id))
            throw reference.error("shared fragment cycle: " + String.join(" -> ", active) + " -> " + id);
        if (active.size() >= 16) throw reference.error("fragment call depth exceeds 16");
        active.add(id);
        try {
            var effects = definition.effects();
            var fragment = compiler.compileShared(effects, this, params);
            validate(effects, "共享片段 " + id, fragment.actions(), validation);
            return fragment;
        } finally {
            active.removeLast();
        }
    }
}
