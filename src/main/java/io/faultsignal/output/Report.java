package io.faultsignal.output;

import java.time.Instant;
import java.util.Map;

public record Report(AnalysisPeriod analysisPeriod, Statistics statistics, Map<String, Object> metrics) {
    public record AnalysisPeriod(Instant start, Instant end) { }
    public record Statistics(long totalRecords, long parsed, long ignored, long healthy,
                             long malformed, long unsupported, long empty, long oversized,
                             long errorsFound, long warningsFound, long lateRecords,
                             long eligibleSignalEvents, long alertsGenerated, long signalsInEmittedAlerts,
                             long signalsBelowMinimum, Double noiseReductionPercent,
                             Double deduplicationOnlyReductionPercent, Map<String, Long> formats,
                             Map<String, Long> levels, Map<String, Long> serviceRecords,
                             Map<String, Long> serviceErrors, Map<String, Long> serviceWarnings,
                             Map<String, Long> serviceSignals) { }
}
