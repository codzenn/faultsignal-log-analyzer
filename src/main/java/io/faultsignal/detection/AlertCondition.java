package io.faultsignal.detection;

import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Compiled, bounded expression grammar; no reflection, scripting, or external evaluation. */
public final class AlertCondition {
    public record Context(Map<String, Double> measurements, Set<String> patterns, boolean rootKnown) { }

    private static final Set<String> FIELDS = Set.of("signal_events", "error_count", "affected_services",
            "pattern_count", "confidence", "duration_seconds");
    private static final Pattern TOKEN = Pattern.compile(
            "\\s*(>=|<=|==|!=|&&|\\|\\||[()!<>]|[A-Za-z_][A-Za-z_0-9]*|\\d+(?:\\.\\d+)?|'[\\w.-]+'|\"[\\w.-]+\")");
    private final java.util.List<String> tokens = new java.util.ArrayList<>();
    private final Set<String> knownPatterns;
    private int position;

    private AlertCondition(String expression, Set<String> knownPatterns) {
        this.knownPatterns = knownPatterns;
        if (expression.length() > 2048 || expression.isBlank()) {
            throw new IllegalArgumentException("Alert condition must contain 1-2048 characters");
        }
        var matcher = TOKEN.matcher(expression.strip());
        int end = 0;
        while (matcher.find()) {
            if (matcher.start() != end || tokens.size() >= 256) {
                throw invalid();
            }
            tokens.add(matcher.group(1));
            end = matcher.end();
        }
        if (end != expression.strip().length()) {
            throw invalid();
        }
    }

    public static Predicate<Context> compile(String expression) {
        return compile(expression, null);
    }

    public static Predicate<Context> compile(String expression, Set<String> knownPatterns) {
        AlertCondition parser = new AlertCondition(expression, knownPatterns);
        Predicate<Context> condition = parser.or(0);
        if (parser.position != parser.tokens.size()) {
            throw parser.invalid();
        }
        return condition;
    }

    private Predicate<Context> or(int depth) {
        Predicate<Context> result = and(depth);
        while (take("OR") || take("||")) {
            result = result.or(and(depth));
        }
        return result;
    }

    private Predicate<Context> and(int depth) {
        Predicate<Context> result = unary(depth);
        while (take("AND") || take("&&")) {
            result = result.and(unary(depth));
        }
        return result;
    }

    private Predicate<Context> unary(int depth) {
        if (depth > 32) {
            throw invalid();
        }
        if (take("NOT") || take("!")) {
            return unary(depth + 1).negate();
        }
        if (take("(")) {
            Predicate<Context> result = or(depth + 1);
            expect(")");
            return result;
        }
        String name = next();
        if (name.equals("true") || name.equals("false")) {
            return context -> Boolean.parseBoolean(name);
        }
        if (name.equals("root_known")) {
            return Context::rootKnown;
        }
        if (name.equals("has_pattern")) {
            expect("(");
            String literal = next();
            if (!(literal.startsWith("'") || literal.startsWith("\""))) {
                throw invalid();
            }
            expect(")");
            String pattern = literal.substring(1, literal.length() - 1);
            if (knownPatterns != null && !knownPatterns.contains(pattern)) {
                throw new IllegalArgumentException("Unknown alert condition pattern: " + pattern);
            }
            return context -> context.patterns().contains(pattern);
        }
        if (!FIELDS.contains(name)) {
            throw new IllegalArgumentException("Unknown alert condition field: " + name);
        }
        String operator = next();
        if (!Set.of(">", ">=", "<", "<=", "==", "!=").contains(operator)) {
            throw invalid();
        }
        String literal = next();
        if (!literal.matches("\\d+(?:\\.\\d+)?")) {
            throw invalid();
        }
        double threshold = Double.parseDouble(literal);
        if (!Double.isFinite(threshold)) {
            throw invalid();
        }
        return context -> {
            double value = context.measurements().getOrDefault(name, 0.0);
            return switch (operator) {
                case ">" -> value > threshold;
                case ">=" -> value >= threshold;
                case "<" -> value < threshold;
                case "<=" -> value <= threshold;
                case "==" -> value == threshold;
                default -> value != threshold;
            };
        };
    }

    private boolean take(String token) {
        if (position < tokens.size() && tokens.get(position).equals(token)) {
            position++;
            return true;
        }
        return false;
    }

    private void expect(String token) {
        if (!take(token)) {
            throw invalid();
        }
    }

    private String next() {
        if (position >= tokens.size()) {
            throw invalid();
        }
        return tokens.get(position++);
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid alert condition near token " + position);
    }
}
