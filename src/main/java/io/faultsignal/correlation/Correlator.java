package io.faultsignal.correlation;

import io.faultsignal.config.Configuration;
import io.faultsignal.detection.PatternDetector.Signal;
import io.faultsignal.detection.AlertCondition;
import io.faultsignal.model.Alert;
import io.faultsignal.model.Event;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class Correlator {
    @FunctionalInterface
    public interface Sink {
        void emit(Alert alert) throws IOException;
    }

    @FunctionalInterface
    public interface LifecycleSink {
        void emit(String status, Alert alert, String mergedInto) throws IOException;
    }

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|token|authorization|secret|api_key)([\"']?\\s*[:=]\\s*[\"']?)[^\\s,\"'}]+");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w.-]+\\.[a-zA-Z]{2,}");
    private final Configuration config;
    private final Sink sink;
    private final LifecycleSink lifecycle;
    private final List<Group> active = new ArrayList<>();
    private long emitted;
    private long groupedSignals;
    private long capacityFlushes;
    private long groupSequence;
    private long groupsMerged;

    private record Sample(String service, Instant timestamp, String line, boolean root) { }

    private static final class Group {
        private final String fingerprint;
        private final long sequence;
        private final Instant identityTime;
        private final Set<String> services = new LinkedHashSet<>();
        private final Set<String> patterns = new LinkedHashSet<>();
        private final Set<String> actions = new LinkedHashSet<>();
        private final Set<String> fingerprints = new LinkedHashSet<>();
        private final List<Sample> samples = new ArrayList<>();
        private final Map<String, Map<String, Object>> evidence = new LinkedHashMap<>();
        private final RootCauseEngine causes;
        private Instant first;
        private Instant last;
        private String severity;
        private int minimum;
        private long count;
        private long errors;
        private boolean capped;
        private boolean ambiguousContext;
        private long lastReceived;
        private boolean notified;
        private String notificationKey;

        private Group(Signal signal, Event event, long sequence, Configuration config) {
            fingerprint = signal.fingerprint();
            fingerprints.add(fingerprint);
            this.sequence = sequence;
            identityTime = event.timestamp();
            causes = new RootCauseEngine(config);
            first = event.timestamp();
            last = first;
            severity = signal.severity();
            minimum = signal.minimum();
        }
    }

    public Correlator(Configuration config, Sink sink) {
        this(config, sink, null);
    }

    public Correlator(Configuration config, Sink sink, LifecycleSink lifecycle) {
        this.config = config;
        this.sink = sink;
        this.lifecycle = lifecycle;
    }

    public void expireIdle(long now, int seconds) throws IOException {
        var iterator = active.iterator();
        while (iterator.hasNext()) {
            Group group = iterator.next();
            if (now - group.lastReceived >= seconds * 1_000_000_000L) {
                flush(group);
                iterator.remove();
            }
        }
    }

    public void advance(Instant watermark) throws IOException {
        var iterator = active.iterator();
        while (iterator.hasNext()) {
            Group group = iterator.next();
            if (Duration.between(group.last, watermark).getSeconds() > config.windows.groupingSeconds) {
                flush(group);
                iterator.remove();
            }
        }
    }

    public void accept(Event event, List<Signal> signals) throws IOException {
        if (signals.isEmpty()) {
            return;
        }
        Signal primary = signals.getFirst();
        List<Group> matches = new ArrayList<>();
        var iterator = active.iterator();
        while (iterator.hasNext()) {
            Group group = iterator.next();
            if (Math.abs(Duration.between(group.last, event.timestamp()).getSeconds()) > config.windows.groupingSeconds) {
                continue;
            }
            if (!group.services.contains(event.service()) && group.services.size() >= config.retention.maxServices) {
                continue;
            }
            boolean duplicate = group.fingerprints.contains(primary.fingerprint());
            boolean related = signals.stream().anyMatch(signal ->
                    group.causes.acceptsDependency(event, signal, group.last, group.services)
                            || group.causes.acceptsRoot(event, signal));
            if (duplicate || related) {
                matches.add(group);
            }
        }
        boolean ambiguous = matches.stream().anyMatch(left -> matches.stream()
                .anyMatch(right -> !left.causes.compatibleWith(right.causes)));
        Group selected = matches.stream().filter(group -> group.fingerprints.contains(primary.fingerprint()))
                .findFirst().orElse(ambiguous || matches.isEmpty() ? null : matches.getFirst());
        if (selected != null && !ambiguous) {
            for (Group group : matches) {
                if (group != selected && unionSize(selected.services, group.services)
                        + (selected.services.contains(event.service()) || group.services.contains(event.service()) ? 0 : 1)
                        <= config.retention.maxServices) {
                    if (lifecycle != null && group.notified) {
                        lifecycle.emit("MERGED", alert(group), identifier(selected));
                    }
                    merge(selected, group);
                    active.remove(group);
                    groupsMerged++;
                }
            }
        }
        if (selected == null) {
            if (active.size() >= config.retention.maxActiveIncidents) {
                flush(active.removeFirst());
                capacityFlushes++;
            }
            selected = new Group(primary, event, ++groupSequence, config);
            active.add(selected);
        }
        if (ambiguous) {
            selected.ambiguousContext = true;
            putEvidence(selected, "correlation_context",
                    Map.of("correlation_context", "Multiple incompatible upstream resources; no unique causal link",
                            "timestamp", event.timestamp().toString()));
        }
        selected.minimum = Math.min(selected.minimum, primary.minimum());
        selected.lastReceived = System.nanoTime();
        selected.count++;
        if (event.level().error()) {
            selected.errors++;
        }
        selected.services.add(event.service());
        if (event.timestamp().isBefore(selected.first)) {
            selected.first = event.timestamp();
        }
        if (event.timestamp().isAfter(selected.last)) {
            selected.last = event.timestamp();
        }
        for (Signal signal : signals) {
            if (signal == primary || signal.evidence().containsKey("rule")) {
                addBounded(selected.fingerprints, signal.fingerprint(), config.retention.maxFingerprintsPerIncident);
            }
            if (selected.patterns.size() < config.retention.maxPatternsPerIncident
                    || selected.patterns.contains(signal.pattern())) {
                selected.patterns.add(signal.pattern());
            } else {
                selected.capped = true;
            }
            if (rank(signal.severity()) < rank(selected.severity)) {
                selected.severity = signal.severity();
            }
            addActions(selected, signal.actions());
            putEvidence(selected, signal.pattern() + "|" + event.service(), signal.evidence());
            selected.causes.observe(event, signal);
        }
        addSample(selected, new Sample(event.service(), event.timestamp(),
                event.timestamp() + " " + event.level() + " [" + event.service() + "] " + redact(event.message()),
                signals.stream().anyMatch(Signal::rootCause)));
        if (lifecycle != null && selected.count >= selected.minimum) {
            Alert alert = alert(selected);
            String key = alert.severity() + "|" + alert.rootCauseAnalysis().probableCause()
                    + "|" + selected.services.size();
            if (!selected.notified || !key.equals(selected.notificationKey)) {
                lifecycle.emit(selected.notified ? "UPDATED" : "OPEN", alert, null);
                selected.notified = true;
                selected.notificationKey = key;
            }
        }
    }

    public void finish() throws IOException {
        for (Group group : active) {
            flush(group);
        }
        active.clear();
    }

    private void flush(Group group) throws IOException {
        if (group.count < group.minimum) {
            return;
        }
        Alert alert = alert(group);
        sink.emit(alert);
        if (lifecycle != null) {
            lifecycle.emit("CLOSED", alert, null);
        }
        emitted++;
        groupedSignals += group.count;
    }

    private Alert alert(Group group) {
        Alert.RootCauseAnalysis analysis = group.causes.evaluate(group.first);
        if (group.ambiguousContext) {
            List<String> reasons = new ArrayList<>(analysis.evidence());
            reasons.add("Some symptoms match incompatible upstream resources; a unique incident cause is unresolved.");
            analysis = new Alert.RootCauseAnalysis("Unknown / inconclusive", analysis.confidence(),
                    analysis.scoreMeaning(), List.copyOf(reasons), analysis.candidates());
        }
        for (Configuration.AlertRule rule : config.alertRules) {
            AlertCondition.Context context = new AlertCondition.Context(Map.of(
                    "signal_events", (double) group.count, "error_count", (double) group.errors,
                    "affected_services", (double) group.services.size(), "pattern_count", (double) group.patterns.size(),
                    "confidence", analysis.confidence(), "duration_seconds",
                    Duration.between(group.first, group.last).toMillis() / 1000.0),
                    Set.copyOf(group.patterns), !analysis.probableCause().startsWith("Unknown"));
            if ((rule.pattern == null || group.patterns.contains(rule.pattern))
                    && group.services.size() >= rule.minAffectedServices
                    && rule.compiledCondition.test(context)) {
                if (rank(rule.severity) < rank(group.severity)) {
                    group.severity = rule.severity;
                }
                addActions(group, rule.actions);
            }
        }
        if (!analysis.candidates().isEmpty() && !analysis.probableCause().startsWith("Unknown")) {
            Set<String> ordered = new LinkedHashSet<>();
            String causePattern = analysis.candidates().getFirst().pattern();
            config.patterns.stream().filter(rule -> rule.name.equals(causePattern))
                    .forEach(rule -> rule.actions.forEach(action ->
                            addBounded(ordered, action, config.retention.maxPatternsPerIncident)));
            for (String action : group.actions) {
                addBounded(ordered, action, config.retention.maxPatternsPerIncident);
            }
            group.actions.clear();
            group.actions.addAll(ordered);
        }
        double reduction = 100.0 * (1 - 1.0 / group.count);
        return new Alert(identifier(group), group.severity,
                group.patterns.iterator().next().replace('_', ' ') + ": " + String.join(", ", group.services),
                group.count + " signal events grouped; " + group.patterns.size() + " distinct detector patterns.",
                new Alert.Timeline(group.first, group.last, Duration.between(group.first, group.last).toMillis() / 1000.0),
                new Alert.Impact(List.copyOf(group.services), group.errors, group.patterns.size(), null,
                        group.count, group.capped),
                analysis, List.copyOf(group.actions),
                group.samples.stream().sorted(java.util.Comparator.comparing(Sample::timestamp)).map(Sample::line).toList(),
                Map.of("eligible_signal_events", group.count, "logs_grouped", group.count - 1,
                        "noise_reduction_percent", reduction), List.copyOf(group.evidence.values()));
    }

    private static String identifier(Group group) {
        return id(group.fingerprint + "|" + group.identityTime + "|" + group.sequence);
    }

    private void merge(Group left, Group right) {
        left.first = left.first.isBefore(right.first) ? left.first : right.first;
        left.last = left.last.isAfter(right.last) ? left.last : right.last;
        left.count += right.count;
        left.errors += right.errors;
        left.minimum = Math.min(left.minimum, right.minimum);
        left.services.addAll(right.services);
        if (rank(right.severity) < rank(left.severity)) {
            left.severity = right.severity;
        }
        left.capped |= right.capped;
        left.ambiguousContext |= right.ambiguousContext;
        for (String pattern : right.patterns) {
            if (!addBounded(left.patterns, pattern, config.retention.maxPatternsPerIncident)) {
                left.capped = true;
            }
        }
        for (String fingerprint : right.fingerprints) {
            addBounded(left.fingerprints, fingerprint, config.retention.maxFingerprintsPerIncident);
        }
        addActions(left, List.copyOf(right.actions));
        right.evidence.forEach((key, value) -> putEvidence(left, key, value));
        for (Sample sample : right.samples) {
            addSample(left, sample);
        }
        left.causes.merge(right.causes);
    }

    private void addActions(Group group, List<String> actions) {
        for (String action : actions) {
            addBounded(group.actions, action, config.retention.maxPatternsPerIncident);
        }
    }

    private void putEvidence(Group group, String key, Map<String, Object> evidence) {
        if (group.evidence.containsKey(key) || group.evidence.size() < config.retention.maxPatternsPerIncident) {
            group.evidence.put(key, evidence);
        }
    }

    private void addSample(Group group, Sample sample) {
        if (group.samples.size() < config.retention.maxSamples) {
            group.samples.add(sample);
        } else if (group.samples.stream().noneMatch(existing -> existing.service().equals(sample.service()))) {
            for (int i = group.samples.size() - 1; i >= 0; i--) {
                Sample existing = group.samples.get(i);
                if (group.samples.stream().filter(value -> value.service().equals(existing.service())).count() > 1
                        || sample.root() && !existing.root()) {
                    group.samples.set(i, sample);
                    break;
                }
            }
        }
    }

    private static boolean addBounded(Set<String> values, String value, int maximum) {
        if (values.contains(value)) {
            return true;
        }
        return values.size() < maximum && values.add(value);
    }

    private static int unionSize(Set<String> left, Set<String> right) {
        return left.size() + (int) right.stream().filter(value -> !left.contains(value)).count();
    }

    public static String redact(String message) {
        return EMAIL.matcher(SECRET.matcher(message).replaceAll("$1$2<redacted>")).replaceAll("<email>");
    }

    private static String id(String key) {
        try {
            return "ALR-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM lacks mandatory SHA-256 support", ex);
        }
    }

    public static int rank(String severity) {
        return switch (severity) {
            case "CRITICAL" -> 0;
            case "HIGH" -> 1;
            case "MEDIUM" -> 2;
            default -> 3;
        };
    }

    public long emitted() {
        return emitted;
    }

    public long groupedSignals() {
        return groupedSignals;
    }

    public long capacityFlushes() {
        return capacityFlushes;
    }

    public long groupsMerged() {
        return groupsMerged;
    }
}
