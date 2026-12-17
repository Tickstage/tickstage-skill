package dev.tickstage.skill.compiler;

import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Parse the attribute-sources section independently of the host's other configuration options. */
public final class AttributeSources {
    private static final Pattern ALIAS = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern TOKEN = Pattern.compile("%[A-Za-z0-9][A-Za-z0-9.-]*_[\\p{L}\\p{N}_.:-]+%");
    private static final Pattern BUKKIT_KEY = Pattern.compile("[a-z0-9._-]+:[a-z0-9/._-]+");

    private AttributeSources() {}

    public enum Kind { SERVICE, PLACEHOLDER, BUKKIT }

    public record Source(Kind kind, String provider, String key, double scale, double offset, Double nonPlayer) {}

    public static Map<String, Source> compile(String source, String yaml) {
        var root = YamlValue.parse(source, yaml);
        if (!(root.node() instanceof MappingNode mapping) || !Tag.MAP.equals(mapping.getTag()))
            throw root.error("expected mapping");
        YamlValue section = null;
        for (var entry : mapping.getValue()) {
            if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getValue().equals("attribute-sources")) continue;
            var name = new YamlValue(source, "$.attribute-sources", key);
            name.string();
            if (section != null) throw name.error("duplicate field");
            section = new YamlValue(source, name.path(), entry.getValueNode());
        }
        if (section == null) return Map.of();
        var aliases = section.fields(alias -> {
            if (!ALIAS.matcher(alias.string()).matches()) throw alias.error("invalid attribute alias");
        });
        Map<String, Source> result = new LinkedHashMap<>();
        aliases.values().forEach((alias, value) -> result.put(alias, parse(value)));
        return Map.copyOf(result);
    }

    private static Source parse(YamlValue value) {
        var fields = value.fields("service", "key", "placeholder", "bukkit", "scale", "offset", "non-player");
        var service = fields.get("service");
        var placeholder = fields.get("placeholder");
        var bukkit = fields.get("bukkit");
        int count = (service == null ? 0 : 1) + (placeholder == null ? 0 : 1) + (bukkit == null ? 0 : 1);
        if (count != 1) throw value.error("expected exactly one of service, placeholder or bukkit");
        if (service == null && fields.get("key") != null) throw fields.get("key").error("key requires service");
        var fallback = fields.get("non-player");
        if (placeholder == null && fallback != null) throw fallback.error("non-player requires placeholder");

        double scale = fields.get("scale") == null ? 1 : number(fields.get("scale"));
        double offset = fields.get("offset") == null ? 0 : number(fields.get("offset"));
        if (service != null) {
            String provider = SkillCompiler.identifier(service);
            return new Source(Kind.SERVICE, provider, key(fields.require("key")), scale, offset, null);
        }
        if (placeholder != null) {
            String token = key(placeholder);
            if (!TOKEN.matcher(token).matches()) throw placeholder.error("expected one %expansion_param% token");
            return new Source(Kind.PLACEHOLDER, null, token, scale, offset, fallback == null ? null : number(fallback));
        }
        String id = key(bukkit);
        if (!BUKKIT_KEY.matcher(id).matches()) throw bukkit.error("expected namespaced Bukkit key");
        return new Source(Kind.BUKKIT, null, id, scale, offset, null);
    }

    private static String key(YamlValue value) {
        String key = value.string();
        if (key.length() > 128 || !key.equals(key.strip()) || Character.isSpaceChar(key.charAt(0))
                || Character.isSpaceChar(key.charAt(key.length() - 1)) || key.chars().anyMatch(Character::isISOControl))
            throw value.error("expected up to 128 characters without controls or surrounding whitespace");
        return key;
    }

    private static double number(YamlValue value) {
        var decimal = new BigDecimal(value.decimal());
        double number = decimal.doubleValue();
        if (!Double.isFinite(number) || (number == 0 && decimal.signum() != 0))
            throw value.error("number outside supported range");
        return number;
    }
}
