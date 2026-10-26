package io.faultsignal.detection;

import io.faultsignal.config.Configuration;
import io.faultsignal.model.Event;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RuleDetector implements PatternDetector {
    private static final Pattern IDENTIFIERS = Pattern.compile(
            "(?i)\\b(?:req[-_:][\\w-]+|[a-f0-9]{8}-[a-f0-9-]{27,}|(?:ord|usr|prod|key|file|resource)_\\w+(?:\\.txt)?)\\b");
    private static final Pattern NUMBERS = Pattern.compile("(?<![\\w.-])\\d+(?:\\.\\d+)?(?=(?:ms|s|us)?\\b)");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private final List<Compiled> rules;
    private final Set<String> knownServices;

    private record Compiled(Configuration.Rule rule, Pattern regex) { }

    public RuleDetector(Configuration config) {
        knownServices = Set.copyOf(config.services.stream().map(service -> service.name).toList());
        rules = config.patterns.stream()
                .map(rule -> new Compiled(rule, Pattern.compile(rule.regex, Pattern.CASE_INSENSITIVE))).toList();
    }

    @Override
    public List<Signal> detect(Event event) {
        List<Signal> signals = new ArrayList<>();
        for (Compiled compiled : rules) {
            Configuration.Rule rule = compiled.rule();
            Matcher match = compiled.regex().matcher(event.message());
            if (!match.find() || (rule.thresholdMs > 0
                    && (event.durationMs() == null || event.durationMs() < rule.thresholdMs))) {
                continue;
            }
            String target = rule.target;
            if (rule.targetGroup > 0 && match.group(rule.targetGroup) != null) {
                target = match.group(rule.targetGroup);
            }
            if (target != null && !knownServices.contains(target) && (!target.matches("[a-zA-Z][\\w.-]*")
                    || target.matches("(?i)(?:ord|usr|prod|key|file|resource)_.*"))) {
                target = null;
            }
            StringBuilder key = new StringBuilder();
            appendComponent(key, rule.name);
            for (String group : rule.groupBy) {
                appendComponent(key, switch (group) {
                    case "service" -> event.service();
                    case "target" -> target;
                    case "requestId" -> event.requestId();
                    default -> normalize(event.message());
                });
            }
            signals.add(new Signal(rule.name, target, key.toString(), rule.severity, rule.minOccurrences,
                    rule.dependencyFailure, rule.rootCause,
                    Map.of("rule", rule.name, "timestamp", event.timestamp().toString(),
                            "root_weight", rule.rootCauseWeight,
                            "target_explicit", target != null && (rule.targetExplicit || rule.targetGroup > 0),
                            "target", target == null ? "unavailable" : target,
                            "measurements", event.attributes()), rule.actions));
        }
        return signals;
    }

    public static String normalize(String message) {
        int continuation = message.indexOf('\n');
        if (continuation >= 0) {
            message = message.substring(0, continuation);
        }
        return WHITESPACE.matcher(NUMBERS.matcher(IDENTIFIERS.matcher(message.toLowerCase(java.util.Locale.ROOT))
                .replaceAll("<id>")).replaceAll("<n>")).replaceAll(" ").strip();
    }

    public static String fingerprint(String... components) {
        StringBuilder key = new StringBuilder();
        for (String component : components) {
            appendComponent(key, component);
        }
        return key.toString();
    }

    private static void appendComponent(StringBuilder key, String component) {
        if (component == null) {
            key.append("-1:");
        } else {
            key.append(component.length()).append(':').append(component);
        }
    }
}
