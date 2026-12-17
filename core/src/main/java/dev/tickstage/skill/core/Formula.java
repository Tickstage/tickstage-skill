package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Small arithmetic language. Compilation binds the read side and attribute name once. */
public final class Formula {
    @FunctionalInterface
    private interface Value {
        double read(Attributes.Base world, UUID caster, UUID target, int level);
    }

    private final Value root;
    private final Set<String> attributes;

    private Formula(Value root, Set<String> attributes) {
        this.root = root;
        this.attributes = Set.copyOf(attributes);
    }

    public static Formula compile(String expression) {
        return compile(expression, false);
    }

    /** Only formulas evaluated in a skill context may reference skill.level. */
    public static Formula compileSkill(String expression) {
        return compile(expression, true);
    }

    private static Formula compile(String expression, boolean allowLevel) {
        if (expression.length() > 256) throw new IllegalArgumentException("Formula exceeds 256 characters");
        Parser parser = new Parser(expression, allowLevel);
        Value root = parser.expression(0);
        parser.space();
        if (parser.at != expression.length()) throw parser.error("Unexpected token");
        return new Formula(root, parser.attributes);
    }

    public Set<String> attributes() {
        return attributes;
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
        return finite(root.read(attributes, caster, target, level));
    }

    static void checkLevel(int level) {
        if (level < 1 || level > 1000) throw new IllegalArgumentException("Expected skill level in 1..1000");
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new ArithmeticException("Non-finite arithmetic expression");
        return value;
    }

    private static final class Parser {
        final String text;
        final boolean allowLevel;
        final Set<String> attributes = new HashSet<>();
        int at;

        Parser(String text, boolean allowLevel) {
            this.text = text;
            this.allowLevel = allowLevel;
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
                    value = (w, c, t, level) -> finite(left.read(w, c, t, level) + right.read(w, c, t, level));
                } else if (take('-')) {
                    Value right = product(depth);
                    value = (w, c, t, level) -> finite(left.read(w, c, t, level) - right.read(w, c, t, level));
                } else return value;
            }
        }

        Value product(int depth) {
            Value value = atom(depth);
            while (true) {
                Value left = value;
                if (take('*')) {
                    Value right = atom(depth);
                    value = (w, c, t, level) -> finite(left.read(w, c, t, level) * right.read(w, c, t, level));
                } else if (take('/')) {
                    Value right = atom(depth);
                    value = (w, c, t, level) -> finite(left.read(w, c, t, level) / right.read(w, c, t, level));
                } else return value;
            }
        }

        Value atom(int depth) {
            if (depth > 24) throw error("Nesting limit exceeded");
            if (take('-')) {
                Value child = atom(depth + 1);
                return (w, c, t, level) -> -child.read(w, c, t, level);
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
                if (!allowLevel) throw error("skill.level requires a skill formula");
                return (w, c, t, level) -> level;
            }
            if (token.matches("(caster|target)\\.[a-z][a-z0-9_]*")) {
                boolean caster = token.startsWith("caster.");
                String key = token.substring(7);
                attributes.add(key);
                return (w, c, t, level) -> finite(w.get(caster ? c : t, key));
            }
            if (!token.matches("[0-9]+(\\.[0-9]+)?")) throw error("Expected number or attribute");
            double number = Double.parseDouble(token);
            return (w, c, t, level) -> number;
        }
    }
}
