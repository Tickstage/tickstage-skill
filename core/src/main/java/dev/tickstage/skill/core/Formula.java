package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.variable.Variables;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Small arithmetic language. Compilation binds the read side and attribute name once. */
public final class Formula {
    /** Additional live reads available to skill expressions. */
    public interface Context extends Attributes.Base {
        int stacks(UUID source, UUID target, String id);
        double resource(UUID actor, String id);

        default double variable(Variables.Key key) {
            throw new IllegalStateException("Missing variable context for " + key);
        }
    }

    @FunctionalInterface
    private interface Value {
        double read(Attributes.Base world, UUID caster, UUID target, int level, double[] saved);
    }

    private final Value root;
    private final int slots;
    private final Set<String> attributes;
    private final Set<String> statuses;
    private final Set<String> resources;
    private final Set<Variables.Key> variables;

    private Formula(Value root, Bindings bindings) {
        this.root = root;
        this.variables = Set.copyOf(bindings.variables);
        this.slots = bindings.repeated ? bindings.slots.size() : 0;
        this.attributes = Set.copyOf(bindings.attributes);
        this.statuses = Set.copyOf(bindings.statuses);
        this.resources = Set.copyOf(bindings.resources);
    }

    private static final Pattern PARAMETER = Pattern.compile("[a-z][a-z0-9_]{0,31}");

    /** A validated argument with the lexical scope of its call site. Only used during compilation. */
    public static final class Argument {
        private final String expression;
        private final Map<String, Argument> params;
        private final Compiled compiled;

        public Argument(String expression, Map<String, Argument> params) {
            this.expression = expression;
            this.params = scope(params);
            this.compiled = compileOperand(expression, this.params, 0);
        }

        public Formula formula() { return compiled.formula(); }
    }

    static Map<String, Argument> scope(Map<String, Argument> params) {
        if (params.isEmpty()) return Map.of();
        params.forEach((name, value) -> {
            if (name == null || !PARAMETER.matcher(name).matches() || value == null)
                throw new IllegalArgumentException("Invalid parameter param." + name);
        });
        return Map.copyOf(params);
    }

    public static Formula compile(String expression) {
        return new Parser(expression, false, Map.of(), new Bindings()).compile(0).formula();
    }

    /** Skill formulas may read skill.level, status stacks and resource balances. */
    public static Formula compileSkill(String expression) {
        return compileSkill(expression, Map.of());
    }

    /** Each param.name atom is bound at compile time as a parenthesized skill expression. */
    public static Formula compileSkill(String expression, Map<String, Argument> params) {
        return compileOperand(expression, scope(params), 0).formula();
    }

    // Conditions also account for the combined expanded length of all their operands.
    record Compiled(Formula formula, int length, String parameter) {}

    static Compiled compileOperand(String expression, Map<String, Argument> params, int conditionDepth) {
        return new Parser(expression, true, params, new Bindings()).compile(conditionDepth);
    }

    public Set<String> attributes() {
        return attributes;
    }

    public Set<String> statuses() {
        return statuses;
    }

    public Set<Variables.Key> variables() { return variables; }

    public Set<String> resources() {
        return resources;
    }

    public double evaluate(CombatWorld world, UUID caster, UUID target) {
        return evaluateWith((actor, key) -> world.attribute(actor, key), caster, target);
    }

    public double evaluateWith(Attributes.Base attributes, UUID caster, UUID target) {
        return evaluateWith(attributes, caster, target, 1);
    }

    public double evaluateWith(Attributes.Base attributes, UUID caster, UUID target, int level) {
        return Math.max(0, number(attributes, caster, target, level));
    }

    /** Signed arithmetic result before applying the damage floor. */
    public double number(Attributes.Base attributes, UUID caster, UUID target) {
        return number(attributes, caster, target, 1);
    }

    public double number(Attributes.Base attributes, UUID caster, UUID target, int level) {
        checkLevel(level);
        double[] saved = slots == 0 ? null : new double[slots];
        return finite(root.read(attributes, caster, target, level, saved));
    }

    static void checkLevel(int level) {
        if (level < 1 || level > 1000) throw new IllegalArgumentException("Expected skill level in 1..1000");
    }

    private static Context context(Attributes.Base attributes) {
        if (attributes instanceof Context context) return context;
        throw new IllegalStateException("Status, resource and variable reads require Formula.Context");
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new ArithmeticException("Non-finite arithmetic expression");
        return value;
    }

    /** Every inlined operand shares a single dependency set and left-to-right attribute slot order. */
    private static final class Bindings {
        final Set<String> attributes = new HashSet<>();
        final Map<String, Integer> slots = new HashMap<>();
        boolean repeated;
        final Set<String> statuses = new HashSet<>();
        final Set<String> resources = new HashSet<>();
        final Set<Variables.Key> variables = new HashSet<>();

        Value attribute(String token, boolean caster, String key) {
            attributes.add(key);
            // Arithmetic evaluates operands eagerly from left to right, in parse order.
            // The first occurrence always writes its slot before a later occurrence reads it.
            int slot = slots.size();
            Integer previous = slots.putIfAbsent(token, slot);
            if (previous != null) {
                repeated = true;
                int index = previous;
                return (w, c, t, level, saved) -> saved[index];
            }
            return (w, c, t, level, saved) -> {
                double value = finite(w.get(caster ? c : t, key));
                if (saved != null) saved[slot] = value;
                return value;
            };
        }
    }

    private static final class Parser {
        final String text;
        final boolean skill;
        final Map<String, Argument> params;
        final Bindings bindings;
        int at;
        int length;
        int conditionDepth;
        String parameter;

        Parser(String text, boolean skill, Map<String, Argument> params, Bindings bindings) {
            if (text.length() > 256) throw new IllegalArgumentException("Formula exceeds 256 characters");
            this.text = text;
            this.skill = skill;
            this.params = params;
            this.bindings = bindings;
            this.length = text.length();
        }

        Compiled compile(int conditionDepth) {
            this.conditionDepth = conditionDepth;
            Value root = parse(0);
            return new Compiled(new Formula(root, bindings), length, parameter);
        }

        Value parse(int depth) {
            Value root = expression(depth);
            space();
            if (at != text.length()) throw error(parameter == null ? "Unexpected token" : "Unexpected token after " + parameter);
            if (length > 256) throw error("Formula exceeds 256 characters after expanding " + parameter);
            return root;
        }

        Value inline(String token, int depth) {
            String name = token.substring("param.".length());
            if (!skill || !PARAMETER.matcher(name).matches()) throw error("Invalid parameter " + token);
            var arg = params.get(name);
            if (arg == null) throw error("Unknown parameter " + token);
            parameter = token;
            // Check the already expanded prefix before descending. The remaining tokens may shrink.
            length += arg.compiled.length() + 2 - token.length();
            if (length - (text.length() - at) > 256)
                throw error("Formula exceeds 256 characters after expanding " + token);
            try {
                // One implicit pair of parentheses. A child cannot consume any of the caller's tokens.
                return new Parser(arg.expression, true, arg.params, bindings).parse(conditionDepth + depth + 1);
            } catch (IllegalArgumentException invalid) {
                throw error("Invalid " + token + ": " + invalid.getMessage());
            }
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at formula column " + (at + 1));
        }

        void space() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }

        boolean take(char token) {
            space();
            if (at == text.length() || text.charAt(at) != token) return false;
            at++;
            return true;
        }

        Value expression(int depth) {
            Value value = product(depth);
            while (true) {
                Value left = value;
                if (take('+')) {
                    Value right = product(depth);
                    value = (w, c, t, level, saved) -> finite(left.read(w, c, t, level, saved) + right.read(w, c, t, level, saved));
                } else if (take('-')) {
                    Value right = product(depth);
                    value = (w, c, t, level, saved) -> finite(left.read(w, c, t, level, saved) - right.read(w, c, t, level, saved));
                } else return value;
            }
        }

        Value product(int depth) {
            Value value = atom(depth);
            while (true) {
                Value left = value;
                if (take('*')) {
                    Value right = atom(depth);
                    value = (w, c, t, level, saved) -> finite(left.read(w, c, t, level, saved) * right.read(w, c, t, level, saved));
                } else if (take('/')) {
                    Value right = atom(depth);
                    value = (w, c, t, level, saved) -> finite(left.read(w, c, t, level, saved) / right.read(w, c, t, level, saved));
                } else return value;
            }
        }

        String argument() {
            space();
            int end = text.indexOf(')', at);
            if (end < 0) throw error("Expected ')'");
            String id = text.substring(at, end).stripTrailing();
            try {
                Skill.checkId(id);
            } catch (IllegalArgumentException invalid) {
                throw error("Expected a status or resource identifier");
            }
            at = end + 1;
            return id;
        }

        Value atom(int depth) {
            if (depth > 24) throw error("Nesting limit exceeded");
            if (take('-')) {
                Value child = atom(depth + 1);
                return (w, c, t, level, saved) -> -child.read(w, c, t, level, saved);
            }
            if (take('(')) {
                Value child = expression(depth + 1);
                if (!take(')')) throw error("Expected ')'");
                return child;
            }
            int start = at;
            while (at < text.length()) {
                char ch = text.charAt(at);
                if (ch != '.' && ch != '_' && !Character.isLetterOrDigit(ch)) break;
                at++;
            }
            String token = text.substring(start, at);
            if (token.startsWith("param.")) return inline(token, depth);
            if (token.startsWith("var.")) {
                if (!skill) throw error(token + " requires a skill formula");
                Variables.Key key;
                try {
                    key = Variables.Key.parse(token);
                } catch (IllegalArgumentException invalid) {
                    throw error(invalid.getMessage());
                }
                bindings.variables.add(key);
                return (w, c, t, level, saved) -> finite(context(w).variable(key));
            }
            if (token.equals("skill.level")) {
                if (!skill) throw error("skill.level requires a skill formula");
                return (w, c, t, level, saved) -> level;
            }
            if (token.matches("(caster|target)\\.[a-z][a-z0-9_]*")) {
                boolean caster = token.startsWith("caster.");
                String key = token.substring(7);
                if ((key.equals("stacks") || key.equals("resource")) && take('(')) {
                    if (!skill) throw error(token + " requires a skill formula");
                    if (depth >= 24) throw error("Nesting limit exceeded");
                    String id = argument();
                    if (key.equals("stacks")) {
                        bindings.statuses.add(id);
                        return (w, c, t, level, saved) -> context(w).stacks(c, caster ? c : t, id);
                    }
                    bindings.resources.add(id);
                    return (w, c, t, level, saved) -> finite(context(w).resource(caster ? c : t, id));
                }
                return bindings.attribute(token, caster, key);
            }
            if (!token.matches("[0-9]+(\\.[0-9]+)?")) throw error("Expected number or attribute");
            double number = Double.parseDouble(token);
            return (w, c, t, level, saved) -> number;
        }
    }
}
