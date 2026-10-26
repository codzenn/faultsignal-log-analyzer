package io.faultsignal;

import io.faultsignal.config.Configuration;
import io.faultsignal.correlation.Correlator;
import io.faultsignal.detection.PatternDetector.Signal;
import io.faultsignal.detection.RollingDetector;
import io.faultsignal.detection.RuleDetector;
import io.faultsignal.ingestion.Analyzer;
import io.faultsignal.model.Alert;
import io.faultsignal.model.Event;
import io.faultsignal.output.Report;
import io.faultsignal.output.ReportWriter;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineTest {
    private Configuration defaults() throws Exception {
        return Configuration.load(Path.of("config/application.yaml"));
    }

    private record Result(Report report, List<Alert> alerts) { }

    private Result analyze(String input, Configuration config) throws Exception {
        List<Alert> alerts = new ArrayList<>();
        Report report = new Analyzer(config, alerts::add).analyze(new StringReader(input), new PrintWriter(new StringWriter()));
        return new Result(report, alerts);
    }

    @Test
    void cascadeIsOneEvidenceBackedIncident() throws Exception {
        Result result = analyze(Files.readString(Path.of("examples/cascade-failure.log")), defaults());
        assertEquals(1, result.alerts.size());
        Alert alert = result.alerts.getFirst();
        assertEquals("CRITICAL", alert.severity());
        assertTrue(alert.rootCauseAnalysis().probableCause().contains("database"));
        assertTrue(alert.rootCauseAnalysis().confidence() >= 0.85);
        assertEquals(4, alert.impact().affectedServices().size());
        assertEquals(6, alert.impact().signalEvents());
        assertNull(alert.impact().estimatedFailedRequests());
    }

    @Test
    void degradationBeforeTimeout() throws Exception {
        Result result = analyze(Files.readString(Path.of("examples/performance-degradation.log")), defaults());
        assertEquals("MEDIUM", result.alerts.getFirst().severity());
        assertTrue(result.alerts.getFirst().timeline().firstOccurrence().isBefore(Instant.parse("2024-01-10T09:25:00Z")));
        assertTrue(result.alerts.getFirst().detectionEvidence().toString().contains("historical_degradation"));
    }

    @Test
    void developmentNoiseDoesNotHideProduction() throws Exception {
        Result result = analyze(Files.readString(Path.of("examples/development-noise.log")), defaults());
        assertEquals(3, result.report.statistics().ignored());
        assertEquals(1, result.alerts.size());
        assertEquals(List.of("production-api"), result.alerts.getFirst().impact().affectedServices());
        Result production = analyze("2024-01-10 10:00:00 ERROR [dev-server] OutOfMemoryError development", defaults());
        assertEquals(0, production.report.statistics().ignored());
        assertEquals(1, production.alerts.size());
    }

    @Test
    void independentFailuresAndWindows() throws Exception {
        String logs = "2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n"
                + "2024-01-10 00:00:01 ERROR [other] OutOfMemoryError\n"
                + "2024-01-10 00:02:00 ERROR [payment-service] Connection pool exhausted\n";
        Result result = analyze(logs, defaults());
        assertEquals(3, result.alerts.size());
        assertNotEquals(result.alerts.get(0).alertId(), result.alerts.get(2).alertId());
        assertEquals(result.alerts.get(0).alertId(), analyze(logs, defaults()).alerts.get(0).alertId());
    }

    @Test
    void continuingCascadeAndGenericErrorsKeepEarlyEvents() throws Exception {
        StringBuilder logs = new StringBuilder("2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n");
        for (int second = 1; second <= 240; second += 10) {
            logs.append(event(second, Event.Level.ERROR, null).timestamp())
                    .append(" ERROR [api-gateway] Connection timeout to payment-service\n");
        }
        Result cascade = analyze(logs.toString(), defaults());
        assertEquals(1, cascade.alerts.size());
        assertEquals(25, cascade.alerts.getFirst().impact().signalEvents());
        Result generic = analyze("2024-01-10 00:00:00 ERROR [api] Failed order ord_1\n"
                + "2024-01-10 00:00:01 ERROR [api] Failed order ord_2\n"
                + "2024-01-10 00:00:02 ERROR [api] Failed order ord_3\n", defaults());
        assertEquals(1, generic.alerts.size());
        assertEquals(3, generic.alerts.getFirst().impact().errorCount());
        assertTrue(generic.alerts.getFirst().detectionEvidence().toString().contains("observed_error_ratio"));
    }

    @Test
    void explicitProviderFailureExplainsConfiguredDownstreamSymptoms() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [payment-service] Payment provider unavailable: connection refused\n"
                + "2024-01-10 00:00:01 ERROR [order-service] Cannot process order: payment service unavailable\n"
                + "2024-01-10 00:00:02 ERROR [api-gateway] Order processing failed: downstream service error\n", defaults());
        assertEquals(1, result.alerts.size());
        assertEquals(3, result.alerts.getFirst().impact().signalEvents());
        assertTrue(result.alerts.getFirst().rootCauseAnalysis().probableCause().contains("payment-provider-api"));
    }

    @Test
    void outOfOrderPolicyAndSamples() throws Exception {
        String logs = "2024-01-10 00:00:02 ERROR [api] OutOfMemoryError\n"
                + "2024-01-10 00:00:01 ERROR [api] OutOfMemoryError\n"
                + "2024-01-09 23:59:00 ERROR [api] OutOfMemoryError\n"
                + "2024-01-10 00:00:03 ERROR [api] OutOfMemoryError\n"
                + "2024-01-10 00:00:04 ERROR [api] OutOfMemoryError\n";
        Result result = analyze(logs, defaults());
        assertEquals(1, result.report.statistics().lateRecords());
        assertEquals(3, result.alerts.getFirst().sampleLogs().size());
        assertEquals(Instant.parse("2024-01-10T00:00:01Z"), result.alerts.getFirst().timeline().firstOccurrence());
    }

    @Test
    void insufficientCauseAndEmptyDenominator() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [api] Query took 1500ms", defaults());
        assertEquals("Unknown / inconclusive", result.alerts.getFirst().rootCauseAnalysis().probableCause());
        assertNull(analyze("", defaults()).report.statistics().noiseReductionPercent());
    }

    @Test
    void parseStatisticsAndStrictMode() throws Exception {
        String logs = "\nunknown\n{oops\n" + "x".repeat(65537) + "\n";
        Result result = analyze(logs, defaults());
        assertEquals(4, result.report.statistics().totalRecords());
        assertEquals(1, result.report.statistics().empty());
        assertEquals(1, result.report.statistics().unsupported());
        assertEquals(1, result.report.statistics().malformed());
        assertEquals(1, result.report.statistics().oversized());
        Configuration config = defaults();
        config.parsing.strictErrorLimit = 0;
        assertThrows(java.io.IOException.class, () -> analyze(logs, config));
    }

    private Event event(int second, Event.Level level, Double duration) {
        return new Event(Instant.parse("2024-01-10T00:00:00Z").plusSeconds(second), level,
                "api", null, "operation", duration, Map.of(), "text");
    }

    @Test
    void baselineNotContaminatedAndThreeTimesTrigger() {
        Configuration config = new Configuration();
        config.thresholds.absoluteErrorRate = 1;
        config.thresholds.absoluteErrorCount = 1000;
        RollingDetector detector = new RollingDetector(config);
        for (int i = 0; i < 100; i++) {
            detector.detect(event(0, i < 1 ? Event.Level.ERROR : Event.Level.INFO, null));
        }
        for (int i = 0; i < 97; i++) {
            detector.detect(event(31, Event.Level.INFO, null));
        }
        detector.detect(event(31, Event.Level.ERROR, null));
        detector.detect(event(31, Event.Level.ERROR, null));
        Signal signal = detector.detect(event(31, Event.Level.ERROR, null)).getFirst();
        assertEquals("relative", signal.evidence().get("trigger"));
        assertEquals(0.01, signal.evidence().get("baseline_error_ratio"));
        assertEquals(0.03, signal.evidence().get("observed_error_ratio"));
    }

    @Test
    void zeroBaselineAbsoluteTriggerAndNormalTraffic() {
        Configuration config = new Configuration();
        RollingDetector detector = new RollingDetector(config);
        assertTrue(detector.detect(event(0, Event.Level.INFO, 100.0)).isEmpty());
        detector.detect(event(31, Event.Level.ERROR, null));
        detector.detect(event(31, Event.Level.ERROR, null));
        assertEquals("absolute", detector.detect(event(31, Event.Level.ERROR, null)).getFirst().evidence().get("trigger"));
    }

    @Test
    void serviceSpecificLatencyThreshold() {
        Configuration config = new Configuration();
        Configuration.Service service = new Configuration.Service();
        service.name = "api";
        service.performanceMs = 50.0;
        config.services.add(service);
        assertFalse(new RollingDetector(config).detect(event(0, Event.Level.INFO, 100.0)).isEmpty());
    }

    @Test
    void boundedCardinalityAndIncidentCapacity() throws Exception {
        Configuration config = defaults();
        config.retention.maxServices = 1;
        config.retention.maxActiveIncidents = 1;
        Result result = analyze("2024-01-10 00:00:00 ERROR [one] OutOfMemoryError\n"
                + "2024-01-10 00:00:01 ERROR [two] OutOfMemoryError\n", config);
        assertEquals(2, result.alerts.size());
        assertEquals(1L, result.report.metrics().get("incident_capacity_flushes"));
        assertEquals(1L, result.report.metrics().get("rolling_state_evictions"));
    }

    @Test
    void fingerprintNormalizationPreservesServices() {
        assertEquals(RuleDetector.normalize("order ord_123 failed 500"),
                RuleDetector.normalize("order ord_456 failed 501"));
        assertNotEquals(RuleDetector.normalize("timeout payment-service"), RuleDetector.normalize("timeout auth-service"));
        assertTrue(Correlator.redact("password=abc token:xyz user=a@b.com").contains("<redacted>"));
        assertFalse(Correlator.redact("password=abc").contains("abc"));
    }

    @Test
    void syntheticTargetsAreNotInventedServices() throws Exception {
        Event event = new Event(Instant.parse("2024-01-10T00:00:00Z"), Event.Level.ERROR,
                "api", null, "Connection timeout to ord_123 after 2000ms", 2000.0, Map.of(), "text");
        assertNull(new RuleDetector(defaults()).detect(event).getFirst().target());
    }

    @Test
    void capacitySplitsCannotReuseAlertIds() throws Exception {
        Configuration config = defaults();
        config.retention.maxActiveIncidents = 1;
        Result result = analyze("2024-01-10 00:00:00 ERROR [one] OutOfMemoryError\n"
                + "2024-01-10 00:00:00 ERROR [two] OutOfMemoryError\n"
                + "2024-01-10 00:00:00 ERROR [one] OutOfMemoryError\n", config);
        assertEquals(3, result.alerts.stream().map(Alert::alertId).distinct().count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"windows: {baselineSeconds: 0}", "thresholds: {absoluteErrorRate: 2}",
        "parsing: {defaultTimezone: BAD_ZONE}", "services: [{name: api}, {name: api}]",
        "services: [{name: api, dependencies: [missing]}]",
        "services: [{name: a, dependencies: [b]}, {name: b, dependencies: [a]}]",
        "patterns: [{name: bad, regex: '[', severity: HIGH}]", "unknownProperty: true",
        "retention: {maxSamples: -1}", "patterns: [{name: bad, regex: ok, groupBy: [bad]}]",
        "patterns: [{name: bad, regex: ok, targetGroup: 1}]", "alertRules: [{name: bad, pattern: missing}]",
        "ignorePatterns: [null]", "patterns: [{name: bad, severity: null}]", "windows: null",
        "thresholds: {minimumCauseMargin: 2}", "patterns: [{name: bad, regex: ok, rootCauseWeight: -1}]",
        "patterns: [{name: bad, regex: ok, groupBy: [null]}]",
        "patterns: [{name: bad, regex: ok, actions: [null]}]", "parsing: {defaultTimezone: null}"})
    void invalidConfigurationRejected(String yaml) throws Exception {
        Path file = Files.createTempFile("faultsignal-config-", ".yaml");
        try {
            Files.writeString(file, yaml);
            assertThrows(Exception.class, () -> Configuration.load(file));
        } finally {
            Files.delete(file);
        }
    }

    @Test
    void consoleAndJsonReports() throws Exception {
        Result result = analyze(Files.readString(Path.of("examples/cascade-failure.log")), defaults());
        Path spool = Files.createTempFile("faultsignal-test-", ".jsonl");
        try {
            Files.writeString(spool, ReportWriter.mapper().writeValueAsString(result.alerts.getFirst()) + "\n");
            StringWriter json = new StringWriter();
            new ReportWriter().write(result.report, List.of(spool), json, true);
            assertEquals(1, ReportWriter.mapper().readTree(json.toString()).get("alerts").size());
            StringWriter console = new StringWriter();
            new ReportWriter().write(result.report, List.of(spool), console, false);
            assertTrue(console.toString().contains("[CRITICAL]"));
            assertTrue(console.toString().contains("Evidence:"));
        } finally {
            Files.delete(spool);
        }
    }
}
