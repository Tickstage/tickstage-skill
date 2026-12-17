package dev.tickstage.skill.compiler;

import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Parse the attribute-sources section independently of the host's other configuration options. */
public final class AttributeSources {
    private static final Pattern ALIAS = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern TOKEN = Pattern.compile("%[A-Za-z0-9][A-Za-z0-9.-]*_[\\p{L}\\p{N}_.:-]+%");
    private static final Pattern MYTHIC_KEY = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Pattern AURA_KEY = Pattern.compile("[a-z0-9_][a-z0-9_.-]*/[a-z0-9_][a-z0-9_.-]*");
    private static final Pattern BUKKIT_KEY = Pattern.compile("[a-z0-9._-]+:[a-z0-9/._-]+");

    private AttributeSources() {}

    public enum Kind { SERVICE, PLACEHOLDER, BUKKIT, AURASKILLS, MYTHICLIB }

    public record Source(Kind kind, String provider, String key, double scale, double offset, Double nonPlayer) {}

    public static Map<String, Source> compile(String source, String yaml) {
        return sources(section(root(source, yaml), "attribute-sources"));
    }

    /** Merge only active legacy mappings. Built-in attributes can still be explicitly overridden. */
    public static Set<String> aliases(Map<String, Source> sources, Set<String> legacy) {
        return aliases(sources, legacy, Map.of());
    }

    private static Set<String> aliases(Map<String, Source> sources, Set<String> legacy, Map<String, YamlValue> locations) {
        var names = new HashSet<>(legacy);
        for (String name : sources.keySet()) {
            if (names.add(name)) continue;
            String message = "attribute-sources 和 attribute-mapping 重复定义属性 " + name;
            var at = locations.get(name);
            throw at == null ? new IllegalArgumentException(message) : at.error(message);
        }
        return Set.copyOf(names);
    }

    /** Read the formula-visible aliases without consulting a server or any provider. */
    public static Set<String> configuredAliases(String source, String yaml) {
        var root = root(source, yaml);
        var sources = sources(section(root, "attribute-sources"));
        var mode = section(root, "damage-mode");
        if (mode == null || !Set.of("mapped", "delegated", "placeholder").contains(mode.string()))
            return sources.keySet();
        var mapping = section(root, "attribute-mapping");
        boolean placeholder = mode.string().equals("placeholder");
        var legacy = mapping == null ? Map.<String, YamlValue>of() : mapping.fields(AttributeSources::alias).values();
        if (placeholder && legacy.isEmpty()) throw mode.error("placeholder 模式需要 attribute-mapping");
        for (var value : legacy.values()) {
            if (placeholder) token(value);
            else if (!value.string().equals(value.string().strip())) throw value.error("unexpected surrounding whitespace");
        }
        return aliases(sources, legacy.keySet(), legacy);
    }

    private static YamlValue root(String source, String yaml) {
        // Bukkit accepts existing empty and comment-only config files.
        if (yaml != null && yaml.lines().allMatch(line -> line.isBlank() || line.stripLeading().startsWith("#")))
            yaml = "{}";
        return YamlValue.parse(source, yaml);
    }

    private static YamlValue section(YamlValue root, String field) {
        if (!(root.node() instanceof MappingNode mapping) || !Tag.MAP.equals(mapping.getTag()))
            throw root.error("expected mapping");
        YamlValue section = null;
        for (var entry : mapping.getValue()) {
            if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getValue().equals(field)) continue;
            var name = new YamlValue(root.source(), "$." + field, key);
            name.string();
            if (section != null) throw name.error("duplicate field");
            section = new YamlValue(root.source(), name.path(), entry.getValueNode());
        }
        return section;
    }

    private static void alias(YamlValue alias) {
        if (!ALIAS.matcher(alias.string()).matches()) throw alias.error("invalid attribute alias");
    }

    private static Map<String, Source> sources(YamlValue section) {
        if (section == null) return Map.of();
        Map<String, Source> result = new LinkedHashMap<>();
        section.fields(AttributeSources::alias).values().forEach((alias, value) -> result.put(alias, parse(value)));
        return Map.copyOf(result);
    }

    private static String token(YamlValue value) {
        String token = key(value);
        if (!TOKEN.matcher(token).matches()) throw value.error("expected one %expansion_param% token");
        return token;
    }

    private static Source parse(YamlValue value) {
        var fields = value.fields("service", "key", "placeholder", "bukkit", "auraskills", "mythiclib", "scale", "offset", "non-player");
        var service = fields.get("service");
        var placeholder = fields.get("placeholder");
        var bukkit = fields.get("bukkit");
        var aura = fields.get("auraskills");
        var mythic = fields.get("mythiclib");
        int count = (service == null ? 0 : 1) + (placeholder == null ? 0 : 1)
                + (bukkit == null ? 0 : 1) + (aura == null ? 0 : 1) + (mythic == null ? 0 : 1);
        if (count != 1) throw value.error("expected exactly one of service, placeholder, bukkit, auraskills or mythiclib");
        if (service == null && fields.get("key") != null) throw fields.get("key").error("key requires service");
        var fallback = fields.get("non-player");
        if (placeholder == null && aura == null && mythic == null && fallback != null)
            throw fallback.error("non-player requires placeholder, auraskills or mythiclib");

        double scale = fields.get("scale") == null ? 1 : number(fields.get("scale"));
        double offset = fields.get("offset") == null ? 0 : number(fields.get("offset"));
        if (service != null) {
            String provider = SkillCompiler.identifier(service);
            return new Source(Kind.SERVICE, provider, key(fields.require("key")), scale, offset, null);
        }
        if (placeholder != null) {
            return new Source(Kind.PLACEHOLDER, null, token(placeholder), scale, offset,
                    fallback == null ? null : number(fallback));
        }
        if (mythic != null) {
            String id = key(mythic);
            if (!MYTHIC_KEY.matcher(id).matches()) throw mythic.error("expected MythicLib stat ID such as ATTACK_DAMAGE");
            return new Source(Kind.MYTHICLIB, null, id, scale, offset, fallback == null ? null : number(fallback));
        }
        if (aura != null) {
            String id = key(aura);
            if (!AURA_KEY.matcher(id).matches()) throw aura.error("expected AuraSkills namespace/stat");
            return new Source(Kind.AURASKILLS, null, id, scale, offset, fallback == null ? null : number(fallback));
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
