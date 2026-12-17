package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.resource.ResourceDefinition;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ResourceCompiler {
    public Map<String, ResourceDefinition> compile(String sourceName, String yaml) {
        var entries = YamlValue.parse(sourceName, yaml).fields(SkillCompiler::identifier).values();
        Map<String, ResourceDefinition> definitions = new LinkedHashMap<>();
        entries.forEach((id, body) -> {
            var fields = body.fields("max", "initial", "regenPerSecond", "name");
            var max = amount(fields.require("max"), false);
            var initial = fields.get("initial") == null ? max : amount(fields.get("initial"), true);
            if (initial.compareTo(max) > 0) throw fields.get("initial").error("initial exceeds max");
            var regen = fields.get("regenPerSecond");
            double rate = regen == null ? 0 : amount(regen, true).doubleValue();
            var name = fields.get("name");
            String display = name == null ? null : name.string();
            try {
                definitions.put(id, new ResourceDefinition(max.doubleValue(), initial.doubleValue(), rate, display));
            } catch (IllegalArgumentException error) {
                throw (name == null ? body : name).error(error.getMessage());
            }
        });
        return Map.copyOf(definitions);
    }

    static BigDecimal amount(YamlValue value, boolean allowZero) {
        var decimal = new BigDecimal(value.decimal());
        double number = decimal.doubleValue();
        if (!Double.isFinite(number) || (number == 0 && decimal.signum() != 0))
            throw value.error("number outside supported range");
        if (number < 0 || (!allowZero && number == 0))
            throw value.error(allowZero ? "expected non-negative amount" : "expected positive amount");
        return decimal;
    }
}
