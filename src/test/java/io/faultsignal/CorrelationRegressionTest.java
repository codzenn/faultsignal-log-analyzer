package io.faultsignal;

import io.faultsignal.config.Configuration;
import io.faultsignal.ingestion.Analyzer;
import io.faultsignal.detection.RuleDetector;
import io.faultsignal.model.Alert;
import io.faultsignal.output.Report;
import io.faultsignal.output.ReportWriter;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorrelationRegressionTest {
    private record Result(Report report, List<Alert> alerts) { }

    private Configuration defaults() throws Exception {
        return Configuration.load(Path.of("config/application.yaml"));
    }

    private Result analyze(String input, Configuration config) throws Exception {
        List<Alert> alerts = new ArrayList<>();
        Report report = new Analyzer(config, alerts::add).analyze(new StringReader(input), new PrintWriter(new StringWriter()));
        return new Result(report, alerts);
    }

    @Test
    void strongerMechanismBeatsFirstGenericFailure() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [payment-service] Database connection failed\n"
                + "{\"timestamp\":\"2024-01-10T00:00:01Z\",\"level\":\"ERROR\",\"service\":\"payment-service\","
                + "\"message\":\"Connection pool exhausted\",\"details\":{\"active_connections\":100,\"max_connections\":100}}\n"
                + "2024-01-10 00:00:02 ERROR [api-gateway] Connection timeout to payment-service\n", defaults());
        assertEquals(1, result.alerts.size());
        Alert alert = result.alerts.getFirst();
        assertTrue(alert.rootCauseAnalysis().probableCause().contains("pool exhaustion"));
        assertEquals(2, alert.rootCauseAnalysis().candidates().size());
        assertEquals("database_pool_exhaustion", alert.rootCauseAnalysis().candidates().getFirst().pattern());
        assertEquals(3, alert.impact().signalEvents());
        assertTrue(alert.rootCauseAnalysis().evidence().toString().contains("maximum"));
        assertTrue(alert.suggestedActions().getFirst().contains("pool"));
    }

    private Configuration competing() {
        Configuration config = new Configuration();
        for (String name : List.of("cause_a", "cause_b")) {
            Configuration.Rule rule = new Configuration.Rule();
            rule.name = name;
            rule.regex = "boom";
            rule.rootCause = true;
            rule.rootCauseWeight = 0.75;
            rule.minOccurrences = 1;
            config.patterns.add(rule);
        }
        return config;
    }

    @Test
    void equalEvidenceIsInconclusiveAndRuleOrderIndependent() throws Exception {
        Configuration config = competing();
        Alert first = analyze("2024-01-10 00:00:00 ERROR [api] boom", config).alerts.getFirst();
        Collections.reverse(config.patterns);
        Alert reversed = analyze("2024-01-10 00:00:00 ERROR [api] boom", config).alerts.getFirst();
        assertEquals("Unknown / inconclusive", first.rootCauseAnalysis().probableCause());
        assertEquals(first.rootCauseAnalysis(), reversed.rootCauseAnalysis());
        assertTrue(first.rootCauseAnalysis().evidence().toString().contains("score margin"));
    }

    @Test
    void laterCauseCannotExplainEarlierDependentFailures() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [api-gateway] Connection timeout to payment-service\n"
                + "2024-01-10 00:00:01 ERROR [payment-service] Connection pool exhausted\n", defaults());
        assertEquals(1, result.alerts.size());
        Alert alert = result.alerts.getFirst();
        assertEquals("Unknown / inconclusive", alert.rootCauseAnalysis().probableCause());
        assertTrue(alert.rootCauseAnalysis().candidates().getFirst().temporalContradiction());
        assertTrue(alert.rootCauseAnalysis().evidence().toString().contains("preced"));
        assertEquals(2, alert.impact().signalEvents());
    }

    @Test
    void earlierRootArrivingLateMergesPendingGroupsExactlyOnce() throws Exception {
        Result result = analyze("2024-01-10 00:00:01 ERROR [api-gateway] Connection timeout to payment-service\n"
                + "2024-01-10 00:00:01 ERROR [web-app] Payment request failed\n"
                + "2024-01-10 00:00:01 ERROR [order-service] Cannot process order: payment unavailable\n"
                + "2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n", defaults());
        assertEquals(1, result.alerts.size());
        assertEquals(4, result.alerts.getFirst().impact().signalEvents());
        assertEquals(4, result.alerts.getFirst().impact().errorCount());
        assertEquals(2L, result.report.metrics().get("incident_groups_merged"));
        assertEquals(0, result.report.statistics().signalsBelowMinimum());
        assertFalse(result.alerts.getFirst().rootCauseAnalysis().probableCause().startsWith("Unknown"));
        assertTrue(result.alerts.getFirst().sampleLogs().stream().anyMatch(line -> line.contains("pool exhausted")));
    }

    @Test
    void diagnosticRootCanQualifyPreviouslySubthresholdGroup() throws Exception {
        Result result = analyze("2024-01-10 00:00:01 ERROR [api-gateway] Connection timeout to payment-service\n"
                + "2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n", defaults());
        assertEquals(1, result.alerts.size());
        assertEquals(2, result.alerts.getFirst().impact().signalEvents());
    }

    @Test
    void unverifiedPoolTargetsDoNotMergeIndependentServices() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [unknown-a] Connection pool exhausted\n"
                + "2024-01-10 00:00:01 ERROR [unknown-b] Connection pool exhausted\n", defaults());
        assertEquals(2, result.alerts.size());
        assertTrue(result.alerts.stream().allMatch(alert ->
                alert.rootCauseAnalysis().probableCause().equals("Unknown / inconclusive")));
        assertFalse(result.alerts.getFirst().rootCauseAnalysis().candidates().getFirst().resourceConfirmed());
    }

    @Test
    void differentExplicitResourcesRemainIndependent() throws Exception {
        Configuration config = new Configuration();
        for (String name : List.of("database-a", "database-b")) {
            Configuration.Service service = new Configuration.Service();
            service.name = name;
            config.services.add(service);
            Configuration.Rule rule = new Configuration.Rule();
            rule.name = name + "_failure";
            rule.regex = name + " exhausted";
            rule.target = name;
            rule.targetExplicit = true;
            rule.rootCause = true;
            rule.minOccurrences = 1;
            config.patterns.add(rule);
        }
        Result result = analyze("2024-01-10 00:00:00 ERROR [api] database-a exhausted\n"
                + "2024-01-10 00:00:01 ERROR [api] database-b exhausted\n", config);
        assertEquals(2, result.alerts.size());
        assertTrue(result.alerts.get(0).rootCauseAnalysis().probableCause().contains("database-a"));
        assertTrue(result.alerts.get(1).rootCauseAnalysis().probableCause().contains("database-b"));
    }

    @Test
    void candidateCapPreventsFalseCertainty() throws Exception {
        Configuration config = competing();
        config.retention.maxRootCandidates = 1;
        Alert alert = analyze("2024-01-10 00:00:00 ERROR [api] boom", config).alerts.getFirst();
        assertEquals(1, alert.rootCauseAnalysis().candidates().size());
        assertEquals("Unknown / inconclusive", alert.rootCauseAnalysis().probableCause());
        assertTrue(alert.rootCauseAnalysis().evidence().toString().contains("retention limit"));
    }

    @Test
    void spikeDoesNotSplitRepeatedSlowErrors() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [api] Request processed in 1500ms\n"
                + "2024-01-10 00:00:01 ERROR [api] Request processed in 1500ms\n"
                + "2024-01-10 00:00:02 ERROR [api] Request processed in 1500ms\n", defaults());
        assertEquals(1, result.alerts.size());
        assertEquals(3, result.alerts.getFirst().impact().signalEvents());
        assertEquals(2, result.alerts.getFirst().impact().uniqueErrors());
    }

    @Test
    void numberedResourceNamesAreNotNormalizedAway() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [api] Failed shard-1\n"
                + "2024-01-10 00:00:01 ERROR [api] Failed shard-2\n"
                + "2024-01-10 00:00:02 ERROR [api] Failed shard-1\n"
                + "2024-01-10 00:00:03 ERROR [api] Failed shard-2\n"
                + "2024-01-10 00:00:04 ERROR [api] Failed shard-1\n"
                + "2024-01-10 00:00:05 ERROR [api] Failed shard-2\n", defaults());
        assertEquals(2, result.alerts.size());
        assertTrue(result.alerts.stream().allMatch(alert -> alert.impact().signalEvents() == 3));
    }

    @Test
    void consoleDisplaysServiceColumnsLatencyAndCauseCandidates() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [api] Query took 1500ms\n", defaults());
        Path spool = Files.createTempFile("faultsignal-console-", ".jsonl");
        try {
            Files.writeString(spool, ReportWriter.mapper().writeValueAsString(result.alerts.getFirst()));
            StringWriter console = new StringWriter();
            new ReportWriter().write(result.report, List.of(spool), console, false);
            assertTrue(console.toString().contains("SERVICE"));
            assertTrue(console.toString().contains("WARNINGS"));
            assertTrue(console.toString().contains("p99"));
            assertTrue(console.toString().contains("Latency baseline:"));
        } finally {
            Files.delete(spool);
        }
    }

    @Test
    void omittedDependencyEvidencePreventsFalseCertainty() throws Exception {
        Configuration config = defaults();
        config.retention.maxPatternsPerIncident = 1;
        Alert alert = analyze("2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n"
                + "2024-01-10 00:00:01 ERROR [api-gateway] Connection timeout to payment-service\n"
                + "2024-01-10 00:00:02 ERROR [order-service] Cannot process order: payment unavailable\n",
                config).alerts.getFirst();
        assertEquals("Unknown / inconclusive", alert.rootCauseAnalysis().probableCause());
        assertTrue(alert.rootCauseAnalysis().evidence().toString().contains("retention limit"));
        assertTrue(alert.impact().uniqueErrorsCapped());
    }

    @Test
    void unspecifiedUpstreamDoesNotChooseBetweenIndependentResources() throws Exception {
        Result result = analyze("2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n"
                + "2024-01-10 00:00:01 ERROR [payment-service] Payment provider unavailable\n"
                + "2024-01-10 00:00:02 ERROR [payment-service] Upstream service not responding\n"
                + "2024-01-10 00:00:03 ERROR [payment-service] Upstream service not responding\n"
                + "2024-01-10 00:00:04 ERROR [payment-service] Upstream service not responding\n", defaults());
        assertEquals(3, result.alerts.size());
        Alert symptom = result.alerts.stream().filter(alert -> alert.title().startsWith("upstream failure")).findFirst().orElseThrow();
        assertEquals(3, symptom.impact().signalEvents());
        assertEquals("Unknown / inconclusive", symptom.rootCauseAnalysis().probableCause());
        assertTrue(symptom.detectionEvidence().toString().contains("incompatible upstream"));
        assertEquals(5, result.alerts.stream().mapToLong(alert -> alert.impact().signalEvents()).sum());
    }

    @Test
    void fingerprintComponentsCannotCollideThroughDelimitersOrNulls() {
        assertNotEquals(RuleDetector.fingerprint("rule", "api|other", "failed"),
                RuleDetector.fingerprint("rule", "api", "other|failed"));
        assertNotEquals(RuleDetector.fingerprint("rule", null), RuleDetector.fingerprint("rule", "null"));
        assertEquals(RuleDetector.fingerprint("rule", "api"), RuleDetector.fingerprint("rule", "api"));
    }

    @Test
    void explicitlyConfiguredNamesOverrideSyntheticIdentifierHeuristics() throws Exception {
        Configuration config = defaults();
        Configuration.Service service = new Configuration.Service();
        service.name = "prod_api";
        config.services.add(service);
        var event = new io.faultsignal.parser.MixedLogParser(config)
                .parse("2024-01-10 00:00:00 ERROR [api] Connection timeout to prod_api after 3000ms").event();
        assertEquals("prod_api", new RuleDetector(config).detect(event).getFirst().target());
    }
}
