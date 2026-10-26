package io.faultsignal.correlation;

import io.faultsignal.config.Configuration;
import io.faultsignal.detection.PatternDetector.Signal;
import io.faultsignal.model.Alert;
import io.faultsignal.model.Event;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded cause candidates compete on observed evidence, not parser/rule order. */
public final class RootCauseEngine {
    private final Configuration config;
    private final Map<String, Candidate> candidates = new LinkedHashMap<>();
    private final Map<String, Symptom> symptoms = new LinkedHashMap<>();
    private boolean capped;

    private static final class Candidate {
        private final String pattern;
        private final String resource;
        private final Set<String> sources = new LinkedHashSet<>();
        private Instant first;
        private Instant last;
        private Instant saturation;
        private long count;
        private double weight;
        private boolean confirmed;

        private Candidate(Event event, Signal signal, boolean confirmed) {
            pattern = signal.pattern();
            resource = signal.target() == null ? event.service() : signal.target();
            first = event.timestamp();
            last = first;
            this.confirmed = confirmed;
        }
    }

    private record Symptom(String service, String target, Instant timestamp) { }

    public RootCauseEngine(Configuration config) {
        this.config = config;
    }

    public void observe(Event event, Signal signal) {
        if (signal.rootCause()) {
            boolean confirmed = confirmed(event, signal);
            String key = signal.pattern() + "|" + (signal.target() == null ? event.service() : signal.target())
                    + (confirmed ? "" : "|" + event.service());
            if (!candidates.containsKey(key) && candidates.size() >= config.retention.maxRootCandidates) {
                capped = true;
                return;
            }
            Candidate candidate = candidates.computeIfAbsent(key, ignored -> new Candidate(event, signal, confirmed));
            candidate.sources.add(event.service());
            candidate.count++;
            candidate.weight = Math.max(candidate.weight,
                    ((Number) signal.evidence().getOrDefault("root_weight", 0.65)).doubleValue());
            candidate.first = earlier(candidate.first, event.timestamp());
            candidate.last = later(candidate.last, event.timestamp());
            if (event.attributes().getOrDefault("max_connections", 0.0) > 0
                    && event.attributes().getOrDefault("active_connections", 0.0)
                    >= event.attributes().get("max_connections")) {
                candidate.saturation = earlier(candidate.saturation, event.timestamp());
            }
        } else if (signal.dependencyFailure()) {
            String key = event.service() + "|" + signal.target();
            if (symptoms.containsKey(key) || symptoms.size() < config.retention.maxPatternsPerIncident) {
                Symptom value = new Symptom(event.service(), signal.target(), event.timestamp());
                symptoms.merge(key, value, (left, right) -> left.timestamp().isBefore(right.timestamp()) ? left : right);
            } else {
                capped = true;
            }
        }
    }

    public boolean acceptsDependency(Event event, Signal signal, Instant groupLast, Set<String> services) {
        if (!signal.dependencyFailure()) {
            return false;
        }
        Symptom symptom = new Symptom(event.service(), signal.target(), event.timestamp());
        for (Candidate candidate : candidates.values()) {
            boolean nearby = Math.abs(Duration.between(candidate.last, event.timestamp()).getSeconds())
                    <= config.windows.detectionSeconds;
            boolean continuing = services.contains(event.service())
                    && Math.abs(Duration.between(groupLast, event.timestamp()).getSeconds())
                    <= config.windows.detectionSeconds;
            if ((nearby || continuing) && related(symptom, candidate)) {
                return true;
            }
        }
        return false;
    }

    public boolean acceptsRoot(Event event, Signal signal) {
        if (!signal.rootCause()) {
            return false;
        }
        String resource = signal.target() == null ? event.service() : signal.target();
        boolean confirmed = confirmed(event, signal);
        for (Candidate candidate : candidates.values()) {
            if (candidate.confirmed && confirmed && resource.equals(candidate.resource)
                    && Math.abs(Duration.between(candidate.last, event.timestamp()).getSeconds())
                    <= config.windows.detectionSeconds) {
                return true;
            }
        }
        if (!candidates.isEmpty()) {
            return false;
        }
        Candidate incoming = new Candidate(event, signal, confirmed);
        incoming.sources.add(event.service());
        return symptoms.values().stream().anyMatch(symptom -> related(symptom, incoming)
                && Math.abs(Duration.between(symptom.timestamp(), event.timestamp()).getSeconds())
                <= config.windows.detectionSeconds);
    }

    public boolean compatibleWith(RootCauseEngine other) {
        if (candidates.isEmpty() || other.candidates.isEmpty()) {
            return true;
        }
        return candidates.values().stream().anyMatch(left -> other.candidates.values().stream()
                .anyMatch(right -> left.confirmed && right.confirmed && left.resource.equals(right.resource)));
    }

    public void merge(RootCauseEngine other) {
        capped |= other.capped;
        for (Map.Entry<String, Candidate> entry : other.candidates.entrySet()) {
            Candidate right = entry.getValue();
            Candidate left = candidates.get(entry.getKey());
            if (left == null) {
                if (candidates.size() < config.retention.maxRootCandidates) {
                    candidates.put(entry.getKey(), right);
                } else {
                    capped = true;
                }
            } else {
                left.first = earlier(left.first, right.first);
                left.last = later(left.last, right.last);
                left.sources.addAll(right.sources);
                left.count += right.count;
                left.weight = Math.max(left.weight, right.weight);
                left.saturation = earlier(left.saturation, right.saturation);
                left.confirmed |= right.confirmed;
            }
        }
        for (Map.Entry<String, Symptom> entry : other.symptoms.entrySet()) {
            if (symptoms.containsKey(entry.getKey()) || symptoms.size() < config.retention.maxPatternsPerIncident) {
                symptoms.merge(entry.getKey(), entry.getValue(),
                        (left, right) -> left.timestamp().isBefore(right.timestamp()) ? left : right);
            }
        }
    }

    public Alert.RootCauseAnalysis evaluate(Instant incidentFirst) {
        List<Alert.CauseCandidate> ranked = candidates.values().stream().map(this::score)
                .sorted(Comparator.comparingDouble(Alert.CauseCandidate::score).reversed()
                        .thenComparing(Alert.CauseCandidate::firstOccurrence)
                        .thenComparing(Alert.CauseCandidate::pattern)
                        .thenComparing(Alert.CauseCandidate::resource)).toList();
        if (ranked.isEmpty()) {
            return new Alert.RootCauseAnalysis("Unknown / inconclusive", 0,
                    "Uncalibrated evidence-strength heuristic",
                    List.of("No root-capable observation; symptoms first seen at " + incidentFirst), List.of());
        }
        Alert.CauseCandidate best = ranked.getFirst();
        List<String> reasons = new ArrayList<>(best.evidence());
        boolean ambiguous = ranked.size() > 1
                && best.score() - ranked.get(1).score() + 1e-9 < config.thresholds.minimumCauseMargin;
        boolean eligible = best.score() >= config.thresholds.minimumConfidence
                && !best.temporalContradiction() && best.resourceConfirmed() && !ambiguous && !capped;
        if (ambiguous) {
            reasons.add("Competing causes differ by less than the configured score margin "
                    + config.thresholds.minimumCauseMargin + "; no unique explanation established.");
        }
        if (capped) {
            reasons.add("Root-cause evidence retention limit reached; omitted alternatives prevent classification.");
        }
        if (best.temporalContradiction()) {
            reasons.add("The leading cause was observed after related dependent failures; chronology is inconclusive.");
        }
        if (best.score() < config.thresholds.minimumConfidence) {
            reasons.add("Evidence score is below minimumConfidence " + config.thresholds.minimumConfidence);
        }
        String cause = eligible ? best.pattern().replace('_', ' ') + " in " + best.resource()
                : "Unknown / inconclusive";
        return new Alert.RootCauseAnalysis(cause, best.score(),
                "Uncalibrated evidence-strength heuristic; candidates ranked, not probabilities",
                List.copyOf(reasons), ranked);
    }

    private Alert.CauseCandidate score(Candidate candidate) {
        double score = candidate.weight;
        List<String> evidence = new ArrayList<>();
        evidence.add("Explicit " + candidate.pattern + " in " + candidate.sources + " at " + candidate.first
                + "; " + candidate.count + " observations through " + candidate.last);
        if (!candidate.confirmed) {
            score -= 0.20;
            evidence.add("Configured resource " + candidate.resource + " is unverified for " + candidate.sources);
        }
        if (candidate.sources.stream().anyMatch(source -> config.dependsOn(source, candidate.resource)
                || source.equals(candidate.resource))) {
            score += 0.10;
            evidence.add("Configured dependency/direct resource identity supports " + candidate.resource);
        }
        Set<String> dependents = new LinkedHashSet<>();
        boolean temporalContradiction = false;
        for (Symptom symptom : symptoms.values()) {
            if (related(symptom, candidate)) {
                if (symptom.timestamp().isBefore(candidate.first)) {
                    temporalContradiction = true;
                    evidence.add("Related failure in " + symptom.service() + " at " + symptom.timestamp()
                            + " precedes candidate at " + candidate.first);
                } else {
                    dependents.add(symptom.service());
                }
            }
        }
        if (!dependents.isEmpty() || candidate.sources.size() > 1) {
            score += 0.15;
            evidence.add("Later linked dependents " + dependents + "; reporting origins " + candidate.sources);
        }
        if (candidate.saturation != null) {
            score += 0.05;
            evidence.add("Structured active connections reached positive maximum at " + candidate.saturation);
        }
        if (temporalContradiction) {
            score -= 0.25;
        }
        return new Alert.CauseCandidate(candidate.pattern, candidate.resource, List.copyOf(candidate.sources),
                candidate.first, candidate.last, candidate.count, Math.max(0, Math.min(0.95, score)),
                temporalContradiction, candidate.confirmed, List.copyOf(evidence));
    }

    private boolean related(Symptom symptom, Candidate candidate) {
        if (candidate.sources.contains(symptom.target())) {
            return true;
        }
        if (symptom.target() != null && !symptom.target().equals(candidate.resource)) {
            return false;
        }
        return candidate.confirmed && (candidate.resource.equals(symptom.target())
                || config.dependsOn(symptom.service(), candidate.resource))
                || candidate.sources.stream().anyMatch(source -> config.dependsOn(symptom.service(), source));
    }

    private boolean confirmed(Event event, Signal signal) {
        return signal.target() == null || signal.target().equals(event.service())
                || Boolean.TRUE.equals(signal.evidence().get("target_explicit"))
                || config.dependsOn(event.service(), signal.target());
    }

    private static Instant earlier(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        return right == null || left.isBefore(right) ? left : right;
    }

    private static Instant later(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }
}
