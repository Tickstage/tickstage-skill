package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Small arithmetic language. Compilation binds the read side and attribute name once. */
public final class Formula {
    /** Additional live reads available to skill expressions. */
    public interface Context extends Attributes.Base {
        int stacks(UUID source, UUID target, String id);
        double resource(UUID actor, String id);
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

    private Formula(Value root, Parser parser) {
        this.root = root;
        this.slots = parser.repeated ? parser.slots.size() : 0;
        this.attributes = Set.copyOf(parser.attributes);
        this.statuses = Set.copyOf(parser.statuses);
        this.resources = Set.copyOf(parser.resources);
    }

    public static Formula compile(String expression) {
        return compile(expression, false);
    }

    /** Skill formulas may read skill.level, status stacks and resource balances. */
    public static Formula compileSkill(String expression) {
        return compile(expression, true);
    }

    private static Formula compile(String expression, boolean skill) {
        if (expression.length() > 256) throw new IllegalArgumentException("Formula exceeds 256 characters");
        Parser parser = new Parser(expression, skill);
        Value root = parser.expression(0);
        parser.space();
        if (parser.at != expression.length()) throw parser.error("Unexpected token");
        return new Formula(root, parser);
    }

    public Set<String> attributes() {
        return attributes;
    }

    public Set<String> statuses() {
        return statuses;
    }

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
        throw new IllegalStateException("Status and resource reads require Formula.Context");
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new ArithmeticException("Non-finite arithmetic expression");
        return value;
    }

    private static final class Parser {
        final String text;
        final boolean skill;
        final Set<String> attributes = new HashSet<>();
        final Map<String, Integer> slots = new HashMap<>();
        boolean repeated;
        final Set<String> statuses = new HashSet<>();
        final Set<String> resources = new HashSet<>();
        int at;

        Parser(String text, boolean skill) {
            this.text = text;
            this.skill = skill;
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

        Value attribute(String token, boolean caster, String key) {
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
                        statuses.add(id);
                        return (w, c, t, level, saved) -> context(w).stacks(c, caster ? c : t, id);
                    }
                    resources.add(id);
                    return (w, c, t, level, saved) -> finite(context(w).resource(caster ? c : t, id));
                }
                attributes.add(key);
                return attribute(token, caster, key);
            }
            if (!token.matches("[0-9]+(\\.[0-9]+)?")) throw error("Expected number or attribute");
            double number = Double.parseDouble(token);
            return (w, c, t, level, saved) -> number;
        }
    }
}
