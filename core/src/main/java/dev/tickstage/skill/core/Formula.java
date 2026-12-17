package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Small arithmetic language. Compilation binds the read side and attribute name once. */
public final class Formula {
    @FunctionalInterface
    private interface Value {
        double read(Attributes.Base world, UUID caster, UUID target);
    }

    private final Value root;
    private final Set<String> attributes;

    private Formula(Value root, Set<String> attributes) {
        this.root = root;
        this.attributes = Set.copyOf(attributes);
    }

    public static Formula compile(String expression) {
        if (expression.length() > 256) throw new IllegalArgumentException("Formula exceeds 256 characters");
        Parser parser = new Parser(expression);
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
        return Math.max(0, number(attributes, caster, target));
    }

    /** Signed arithmetic result before applying the damage floor. */
    public double number(Attributes.Base attributes, UUID caster, UUID target) {
        return finite(root.read(attributes, caster, target));
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new ArithmeticException("Non-finite arithmetic expression");
        return value;
    }

    private static final class Parser {
        final String text;
        final Set<String> attributes = new HashSet<>();
        int at;

        Parser(String text) { this.text = text; }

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
                    value = (w, c, t) -> finite(left.read(w,c,t) + right.read(w,c,t));
                } else if (take('-')) {
                    Value right = product(depth);
                    value = (w, c, t) -> finite(left.read(w,c,t) - right.read(w,c,t));
                } else return value;
            }
        }

        Value product(int depth) {
            Value value = atom(depth);
            while (true) {
                Value left = value;
                if (take('*')) {
                    Value right = atom(depth);
                    value = (w, c, t) -> finite(left.read(w,c,t) * right.read(w,c,t));
                } else if (take('/')) {
                    Value right = atom(depth);
                    value = (w, c, t) -> finite(left.read(w,c,t) / right.read(w,c,t));
                } else return value;
            }
        }

        Value atom(int depth) {
            if (depth > 24) throw error("Nesting limit exceeded");
            if (take('-')) {
                Value child = atom(depth + 1);
                return (w,c,t) -> -child.read(w,c,t);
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
            if (token.matches("(caster|target)\\.[a-z][a-z0-9_]*")) {
                boolean caster = token.startsWith("caster.");
                String key = token.substring(7);
                attributes.add(key);
                return (w,c,t) -> finite(w.get(caster ? c : t, key));
            }
            if (!token.matches("[0-9]+(\\.[0-9]+)?")) throw error("Expected number or attribute");
            double number = Double.parseDouble(token);
            return (w,c,t) -> number;
        }
    }
}
