package dev.tickstage.skill.core;

import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.variable.Variables;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Compiled boolean expression. Comparisons use signed formulas and exact numeric equality. */
public final class Condition {
    @FunctionalInterface
    private interface Predicate {
        boolean test(Attributes.Base attributes, UUID caster, UUID target, int level);
    }

    @FunctionalInterface
    private interface Comparison {
        boolean compare(double left, double right);
    }

    private final Predicate root;
    private final Set<String> attributes;
    private final Set<String> statuses;
    private final Set<String> resources;
    private final Set<Variables.Key> variables;

    private Condition(Predicate root, Parser parser) {
        this.root = root;
        this.variables = Set.copyOf(parser.variables);
        this.attributes = Set.copyOf(parser.attributes);
        this.statuses = Set.copyOf(parser.statuses);
        this.resources = Set.copyOf(parser.resources);
    }

    public static Condition compile(String text) {
        return compile(text, Map.of());
    }

    /** Parameters bind only in arithmetic operands, never to operators or boolean expressions. */
    public static Condition compile(String text, Map<String, Formula.Argument> params) {
        if (text.length() > 512) throw new IllegalArgumentException("Condition exceeds 512 characters");
        var parser = new Parser(text, Formula.scope(params));
        Predicate root = parser.or(0);
        parser.space();
        if (parser.at != text.length()) throw parser.error("Unexpected token");
        if (parser.length > 512)
            throw parser.error("Condition exceeds 512 characters after expanding " + parser.parameter);
        return new Condition(root, parser);
    }

    public boolean test(Attributes.Base attributes, UUID caster, UUID target) {
        return test(attributes, caster, target, 1);
    }

    public boolean test(Attributes.Base attributes, UUID caster, UUID target, int level) {
        Formula.checkLevel(level);
        return root.test(attributes, caster, target, level);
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

    private static final class Parser {
        final String text;
        final Set<String> attributes = new HashSet<>();
        final Set<String> statuses = new HashSet<>();
        final Set<String> resources = new HashSet<>();
        final Set<Variables.Key> variables = new HashSet<>();
        final Map<String, Formula.Argument> params;
        int at;
        int length;
        String parameter;

        Parser(String text, Map<String, Formula.Argument> params) {
            this.text = text;
            this.params = params;
            this.length = text.length();
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at condition column " + (at + 1));
        }

        void space() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }

        boolean take(String token) {
            space();
            if (!text.startsWith(token, at)) return false;
            at += token.length();
            return true;
        }

        Predicate or(int depth) {
            Predicate result = and(depth);
            while (take("||")) {
                Predicate left = result, right = and(depth);
                result = (a, c, t, level) -> left.test(a, c, t, level) || right.test(a, c, t, level);
            }
            return result;
        }

        Predicate and(int depth) {
            Predicate result = atom(depth);
            while (take("&&")) {
                Predicate left = result, right = atom(depth);
                result = (a, c, t, level) -> left.test(a, c, t, level) && right.test(a, c, t, level);
            }
            return result;
        }

        Predicate atom(int depth) {
            if (depth > 24) throw error("Nesting limit exceeded");
            if (take("!")) {
                Predicate child = atom(depth + 1);
                return (a, c, t, level) -> !child.test(a, c, t, level);
            }
            if (take("true")) return (a, c, t, level) -> true;
            if (take("false")) return (a, c, t, level) -> false;

            // A leading parenthesis can group either the left formula or the whole condition.
            int start = at;
            int operator = -1;
            int nested = 0;
            int end = start;
            for (; end < text.length(); end++) {
                char ch = text.charAt(end);
                if (nested == 0) {
                    if (ch == ')' || ch == '&' || ch == '|') break;
                    if (operator < 0 && "<>=!".indexOf(ch) >= 0) operator = end;
                }
                if (ch == '(') nested++;
                if (ch == ')') nested--;
                if (nested + depth > 24) throw error("Nesting limit exceeded");
            }
            if (operator < 0 && take("(")) {
                Predicate child = or(depth + 1);
                if (!take(")")) throw error("Expected ')'");
                return child;
            }
            if (operator < 0) throw error(text.startsWith("param.", start)
                    ? "Expected comparison for " + text.substring(start, end) : "Expected comparison");
            at = operator;
            Formula left = formula(start, operator, depth);
            Comparison comparison = comparison();
            Formula right = formula(at, end, depth);
            at = end;
            return (a, c, t, level) -> comparison.compare(left.number(a, c, t, level), right.number(a, c, t, level));
        }

        Comparison comparison() {
            if (take("<=")) return (x, y) -> x <= y;
            if (take(">=")) return (x, y) -> x >= y;
            if (take("==")) return (x, y) -> x == y;
            if (take("!=")) return (x, y) -> x != y;
            if (take("<")) return (x, y) -> x < y;
            if (take(">")) return (x, y) -> x > y;
            throw error("Invalid comparison");
        }

        Formula formula(int start, int end, int depth) {
            String expression = text.substring(start, end).strip();
            var compiled = Formula.compileOperand(expression, params, depth);
            length += compiled.length() - expression.length();
            if (compiled.parameter() != null) parameter = compiled.parameter();
            if (length - (text.length() - end) > 512)
                throw error("Condition exceeds 512 characters after expanding " + parameter);
            Formula formula = compiled.formula();
            attributes.addAll(formula.attributes());
            statuses.addAll(formula.statuses());
            resources.addAll(formula.resources());
            variables.addAll(formula.variables());
            return formula;
        }
    }
}
