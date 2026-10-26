package io.faultsignal.output;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.faultsignal.model.Alert;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public final class ReportWriter implements AlertFormatter {
    public static ObjectMapper mapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    private final ObjectMapper mapper = mapper();

    public void write(Report report, List<Path> spoolFiles, Writer writer, boolean json) throws IOException {
        if (json) {
            JsonGenerator generator = mapper.getFactory().createGenerator(writer);
            generator.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
            generator.writeStartObject();
            generator.writeObjectField("analysis_period", report.analysisPeriod());
            generator.writeObjectField("statistics", report.statistics());
            generator.writeObjectField("metrics", report.metrics());
            generator.writeArrayFieldStart("alerts");
            for (Path file : spoolFiles) {
                try (BufferedReader reader = Files.newBufferedReader(file)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        generator.writeRawValue(line);
                    }
                }
            }
            generator.writeEndArray();
            generator.writeEndObject();
            generator.flush();
        } else {
            writer.write("FAULTSIGNAL | From noisy logs to evidence-backed incidents.\n");
            writer.write("Analysis period: " + report.analysisPeriod().start() + " to " + report.analysisPeriod().end() + "\n");
            summary(report, writer);
            for (Path file : spoolFiles) {
                try (BufferedReader reader = Files.newBufferedReader(file)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        format(mapper.readValue(line, Alert.class), writer);
                    }
                }
            }
        }
        writer.flush();
    }

    @Override
    public void format(Alert alert, Writer writer) throws IOException {
        writer.write("[" + alert.severity() + "] " + alert.title() + "\n");
        writer.write("  " + alert.timeline().firstOccurrence() + " to " + alert.timeline().lastOccurrence()
                + " (" + alert.timeline().totalDurationSeconds() + "s)\n");
        writer.write("  " + alert.summary() + "\n");
        writer.write("  Impact: " + alert.impact().errorCount() + " ERROR/FATAL logs, "
                + alert.impact().signalEvents() + " eligible events; services "
                + String.join(", ", alert.impact().affectedServices()) + "\n");
        writer.write("  Cause: " + alert.rootCauseAnalysis().probableCause()
                + "; leading evidence score " + alert.rootCauseAnalysis().confidence() + "\n");
        for (String evidence : alert.rootCauseAnalysis().evidence()) {
            writer.write("  Evidence: " + evidence + "\n");
        }
        if (alert.rootCauseAnalysis().candidates() != null) {
            for (Alert.CauseCandidate candidate : alert.rootCauseAnalysis().candidates()) {
                writer.write(String.format(Locale.ROOT, "  Candidate: %-28s score %.2f | %s | first %s%n",
                        candidate.pattern(), candidate.score(), candidate.resource(), candidate.firstOccurrence()));
            }
        }
        for (Map<String, Object> evidence : alert.detectionEvidence()) {
            if (evidence.containsKey("duration_ms")) {
                writer.write(String.format(Locale.ROOT,
                        "  Latency (sampled ms): observed %.2f | median %.2f | p95 %.2f | p99 %.2f | n %.0f%n",
                        number(evidence, "duration_ms"), number(evidence, "median_ms"),
                        number(evidence, "p95_ms"), number(evidence, "p99_ms"), number(evidence, "sample_count")));
                writer.write(String.format(Locale.ROOT, "  Latency baseline: median %.2f ms | n %.0f | trigger %s%n",
                        number(evidence, "baseline_median_ms"), number(evidence, "baseline_sample_count"),
                        evidence.get("trigger")));
            } else if (evidence.containsKey("observed_error_ratio")) {
                writer.write(String.format(Locale.ROOT,
                        "  Error ratio: %.2f%% | baseline %.2f%% | %.0f/%.0f logs | trigger %s%n",
                        100 * number(evidence, "observed_error_ratio"), 100 * number(evidence, "baseline_error_ratio"),
                        number(evidence, "current_errors"), number(evidence, "current_logs"), evidence.get("trigger")));
            } else if (evidence.containsKey("correlation_context")) {
                writer.write("  Correlation: " + evidence.get("correlation_context") + "\n");
            } else if (evidence.containsKey("rule")) {
                writer.write("  Rule: " + evidence.get("rule") + " at " + evidence.get("timestamp")
                        + "; target " + evidence.get("target") + "\n");
            }
        }
        for (String action : alert.suggestedActions()) {
            writer.write("  Action: " + action + "\n");
        }
        for (String sample : alert.sampleLogs()) {
            writer.write("  Sample: " + sample.replace("\n", "\n          ") + "\n");
        }
        writer.write("\n");
    }

    private static void summary(Report report, Writer writer) throws IOException {
        Report.Statistics stats = report.statistics();
        writer.write(String.format(Locale.ROOT, "Records: %,d | parsed %,d | ignored %,d | routine %,d%n",
                stats.totalRecords(), stats.parsed(), stats.ignored(), stats.healthy()));
        writer.write(String.format(Locale.ROOT, "Logical records: %.0f | continuation lines: %.0f%n",
                number(report.metrics(), "logical_records"), number(report.metrics(), "continuation_lines")));
        writer.write(String.format(Locale.ROOT,
                "Parse issues: malformed %,d | unsupported %,d | empty %,d | oversized %,d | late %,d%n",
                stats.malformed(), stats.unsupported(), stats.empty(), stats.oversized(), stats.lateRecords()));
        writer.write(String.format(Locale.ROOT, "Errors: %,d | warnings %,d | incidents %,d | eligible signals %,d%n",
                stats.errorsFound(), stats.warningsFound(), stats.alertsGenerated(), stats.eligibleSignalEvents()));
        writer.write("Alert reduction: " + percent(stats.noiseReductionPercent())
                + " | deduplication only: " + percent(stats.deduplicationOnlyReductionPercent())
                + " | below minimum: " + stats.signalsBelowMinimum() + "\n");
        writer.write(String.format(Locale.ROOT,
                "Processing: %.2f ms | %.0f records/s | sampled JVM heap %.2f MB (not process RSS)%n",
                number(report.metrics(), "processing_time_ms"), number(report.metrics(), "records_per_second"),
                number(report.metrics(), "sampled_heap_used_bytes") / 1_000_000));
        writer.write("Formats: " + new TreeMap<>(stats.formats()) + "\n\n");
        writer.write(String.format(Locale.ROOT, "%-28s %10s %10s %10s %10s%n",
                "SERVICE", "RECORDS", "ERRORS", "WARNINGS", "SIGNALS"));
        for (Map.Entry<String, Long> entry : new TreeMap<>(stats.serviceRecords()).entrySet()) {
            writer.write(String.format(Locale.ROOT, "%-28.28s %,10d %,10d %,10d %,10d%n", entry.getKey(),
                    entry.getValue(), stats.serviceErrors().getOrDefault(entry.getKey(), 0L),
                    stats.serviceWarnings().getOrDefault(entry.getKey(), 0L),
                    stats.serviceSignals().getOrDefault(entry.getKey(), 0L)));
        }
        writer.write("\n");
    }

    private static double number(Map<String, Object> values, String name) {
        Object value = values.get(name);
        return value instanceof Number measured ? measured.doubleValue() : 0;
    }

    private static String percent(Double value) {
        return value == null ? "unavailable (empty denominator)" : String.format(Locale.ROOT, "%.2f%%", value);
    }
}
