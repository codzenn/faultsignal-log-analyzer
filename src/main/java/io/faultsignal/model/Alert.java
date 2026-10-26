package io.faultsignal.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record Alert(String alertId, String severity, String title, String summary,
                    Timeline timeline, Impact impact, RootCauseAnalysis rootCauseAnalysis,
                    List<String> suggestedActions, List<String> sampleLogs,
                    Map<String, Object> deduplicationStats, List<Map<String, Object>> detectionEvidence) {
    public record Timeline(Instant firstOccurrence, Instant lastOccurrence, double totalDurationSeconds) { }
    public record Impact(List<String> affectedServices, long errorCount, int uniqueErrors,
                         Long estimatedFailedRequests, long signalEvents, boolean uniqueErrorsCapped) { }
    public record RootCauseAnalysis(String probableCause, double confidence,
                                   String scoreMeaning, List<String> evidence,
                                   List<CauseCandidate> candidates) { }
    public record CauseCandidate(String pattern, String resource, List<String> originatingServices,
                                 Instant firstOccurrence, Instant lastOccurrence, long observations,
                                 double score, boolean temporalContradiction, boolean resourceConfirmed,
                                 List<String> evidence) { }
}
