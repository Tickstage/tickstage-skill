package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Formula;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A fragment has its own lexical scope. Only explicit arguments see the caller's bindings. */
record FragmentTemplate(String id, YamlValue effects, Map<String, Formula.Argument> defaults, Set<String> required) {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,31}");
    // Used only to validate an uncalled template. Never eligible as a default for a real invocation.
    private static final Formula.Argument PROBE = new Formula.Argument("0", Map.of());

    record Call(String id, YamlValue at, Map<String, YamlValue> args) {
        static Call parse(YamlValue value) {
            if (!value.isMapping()) return new Call(SkillCompiler.identifier(value), value, Map.of());
            var fields = value.fields("id", "args");
            var id = SkillCompiler.identifier(fields.require("id"));
            var args = fields.get("args");
            return new Call(id, value, args == null ? Map.of() : entries(args));
        }
    }

    static FragmentTemplate shared(String source, String yaml, SkillCompiler compiler, SkillValidation validation) {
        var fields = YamlValue.parse(source, yaml).fields("id", "params", "effects");
        return parse(SkillCompiler.identifier(fields.require("id")), fields.get("params"),
                fields.require("effects"), compiler, validation);
    }

    static FragmentTemplate local(String id, YamlValue body, SkillCompiler compiler, SkillValidation validation) {
        if (!body.isMapping()) return new FragmentTemplate(id, body, Map.of(), Set.of());
        var fields = body.fields("params", "effects");
        return parse(id, fields.require("params"), fields.require("effects"), compiler, validation);
    }

    private static FragmentTemplate parse(String id, YamlValue params, YamlValue effects,
                                          SkillCompiler compiler, SkillValidation validation) {
        if (params == null) return new FragmentTemplate(id, effects, Map.of(), Set.of());
        var defaults = new LinkedHashMap<String, Formula.Argument>();
        var required = new LinkedHashSet<String>();
        entries(params).forEach((name, value) -> {
            if (value.isString() && value.string().equals("required")) {
                required.add(name);
                defaults.put(name, PROBE);
            } else {
                defaults.put(name, compiler.argument(value, Map.of(), validation));
            }
        });
        return new FragmentTemplate(id, effects, Map.copyOf(defaults), java.util.Collections.unmodifiableSet(required));
    }

    private static Map<String, YamlValue> entries(YamlValue value) {
        var fields = value.fields(key -> {
            if (!NAME.matcher(key.string()).matches()) throw key.error("expected parameter name [a-z][a-z0-9_]{0,31}");
        }).values();
        if (fields.isEmpty() || fields.size() > 16) throw value.error("expected 1..16 fragment parameters");
        return fields;
    }

    Map<String, Formula.Argument> bind(Call call, Map<String, Formula.Argument> caller,
                                       SkillCompiler compiler, SkillValidation validation) {
        for (var entry : call.args().entrySet())
            if (!defaults.containsKey(entry.getKey()))
                throw entry.getValue().error("unknown argument " + entry.getKey() + " for fragment " + id);
        for (String name : required)
            if (!call.args().containsKey(name)) throw call.at().error("missing required argument " + name + " for fragment " + id);
        if (call.args().isEmpty()) return defaults;
        var bound = new LinkedHashMap<>(defaults);
        call.args().forEach((key, value) -> bound.put(key, compiler.argument(value, caller, validation)));
        return Map.copyOf(bound);
    }
}
