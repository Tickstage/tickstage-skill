package dev.tickstage.skill.compiler;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.reader.ReaderException;

/** Retain source marks and scalar tags until the skill schema has validated each value. */
record YamlValue(String source, String path, Node node) {
    private static final int MAX_CODE_POINTS = 65_536;
    private static final Pattern DECIMAL = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?");

    YamlValue {
        if (node.getAnchor() != null) {
            throw error(source, path, node.getStartMark(), "anchors and aliases are disabled");
        }
    }

    static YamlValue parse(String source, String yaml) {
        if (yaml == null || yaml.length() > 2 * MAX_CODE_POINTS
                || yaml.codePointCount(0, yaml.length()) > MAX_CODE_POINTS) {
            throw error(source, "$", null, "expected YAML up to " + MAX_CODE_POINTS + " code points");
        }
        var options = new LoaderOptions();
        options.setCodePointLimit(MAX_CODE_POINTS);
        options.setNestingDepthLimit(40);
        options.setMaxAliasesForCollections(0);
        options.setAllowDuplicateKeys(false);
        try {
            Node root = new Yaml(new SafeConstructor(options)).compose(new StringReader(yaml));
            if (root == null) throw error(source, "$", null, "empty document");
            return new YamlValue(source, "$", root);
        } catch (MarkedYAMLException e) {
            throw error(source, "$", e.getProblemMark(), e.getProblem());
        } catch (ReaderException e) {
            int offset = yaml.offsetByCodePoints(0, Math.clamp(e.getPosition(), 0, yaml.codePointCount(0, yaml.length())));
            String[] lines = yaml.substring(0, offset).split("\\R", -1);
            String last = lines[lines.length - 1];
            int column = last.codePointCount(0, last.length()) + 1;
            throw new IllegalArgumentException(source + ":" + lines.length + ":" + column + " $: " + e.getMessage());
        } catch (NumberFormatException e) {
            // SnakeYAML 2.2 leaks this exception for out-of-range Unicode escapes.
            throw error(source, "$", null, "invalid YAML escape or number");
        } catch (YAMLException e) {
            throw error(source, "$", null, e.getMessage());
        }
    }

    private static IllegalArgumentException error(String source, String path, Mark mark, String reason) {
        int line = mark == null ? 1 : mark.getLine() + 1;
        int column = mark == null ? 1 : mark.getColumn() + 1;
        return new IllegalArgumentException(source + ":" + line + ":" + column + " " + path + ": " + reason);
    }

    IllegalArgumentException error(String reason) {
        return error(source, path, node.getStartMark(), reason);
    }

    record Fields(YamlValue parent, Map<String, YamlValue> values) {
        YamlValue require(String key) {
            YamlValue child = values.get(key);
            if (child == null) {
                throw error(parent.source, parent.path + "." + key, parent.node.getStartMark(), "missing field");
            }
            return child;
        }

        YamlValue get(String key) {
            return values.get(key);
        }
    }

    Fields fields(String... allowed) {
        Set<String> keys = Set.of(allowed);
        return fields(key -> {
            if (!keys.contains(key.string())) throw key.error("unknown field");
        });
    }

    Fields fields(Consumer<YamlValue> validateKey) {
        if (!(node instanceof MappingNode mapping) || !Tag.MAP.equals(node.getTag())) {
            throw error("expected mapping");
        }
        Map<String, YamlValue> values = new LinkedHashMap<>();
        // compose() does not construct a Map, so check duplicates before inserting values.
        for (var entry : mapping.getValue()) {
            Node key = entry.getKeyNode();
            String name = new YamlValue(source, path, key).string();
            String childPath = path + "." + name;
            validateKey.accept(new YamlValue(source, childPath, key));
            if (values.containsKey(name)) throw error(source, childPath, key.getStartMark(), "duplicate field");
            values.put(name, new YamlValue(source, childPath, entry.getValueNode()));
        }
        return new Fields(this, values);
    }

    boolean isMapping() {
        return node instanceof MappingNode;
    }

    List<YamlValue> sequence(int limit) {
        if (!(node instanceof SequenceNode list) || !Tag.SEQ.equals(node.getTag()) || list.getValue().isEmpty()) {
            throw error("expected non-empty sequence");
        }
        if (list.getValue().size() > limit) throw error("expected at most " + limit + " actions");
        var values = new ArrayList<YamlValue>(list.getValue().size());
        for (Node child : list.getValue()) {
            values.add(new YamlValue(source, path + "[" + values.size() + "]", child));
        }
        return values;
    }

    boolean isString() {
        return node instanceof ScalarNode && Tag.STR.equals(node.getTag());
    }

    String string() {
        if (!isString()) throw error("expected string");
        String text = ((ScalarNode) node).getValue();
        if (text.isBlank()) throw error("empty string");
        return text;
    }

    boolean bool() {
        if (node instanceof ScalarNode scalar && Tag.BOOL.equals(node.getTag())) {
            if (scalar.getValue().equals("true")) return true;
            if (scalar.getValue().equals("false")) return false;
        }
        throw error("expected true or false");
    }

    String decimal() {
        if (node instanceof ScalarNode scalar && (Tag.INT.equals(node.getTag()) || Tag.FLOAT.equals(node.getTag()))
                && DECIMAL.matcher(scalar.getValue()).matches()) {
            if (!Tag.INT.equals(node.getTag()) || !scalar.getValue().contains(".")) return scalar.getValue();
        }
        throw error("expected decimal number");
    }

    int integer(int min, int max) {
        if (!Tag.INT.equals(node.getTag())) throw error("expected integer");
        int value;
        try {
            value = Integer.parseInt(decimal());
        } catch (NumberFormatException e) {
            throw error("integer overflow");
        }
        if (value < min || value > max) throw error("expected integer in [" + min + ", " + max + "]");
        return value;
    }
}
