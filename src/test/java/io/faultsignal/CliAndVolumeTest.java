package io.faultsignal;

import io.faultsignal.cli.Main;
import io.faultsignal.config.Configuration;
import io.faultsignal.ingestion.Analyzer;
import io.faultsignal.model.Alert;
import io.faultsignal.output.ReportWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliAndVolumeTest {
    @Test
    void fileJsonCliAndExitCodes() throws Exception {
        CommandLine command = new CommandLine(new Main());
        StringWriter errors = new StringWriter();
        command.setErr(new PrintWriter(errors));
        Path output = Files.createTempFile("faultsignal-cli-", ".json");
        try {
            assertEquals(0, command.execute("analyze", "--file", "examples/cascade-failure.log",
                    "--format", "json", "--output", output.toString()));
            assertEquals(1, ReportWriter.mapper().readTree(Files.readString(output)).get("alerts").size());
            assertEquals(1, command.execute("analyze", "--file", "nonexistent"));
            assertEquals(2, command.execute("analyze", "--format", "invalid"));
            assertEquals(2, command.execute("analyze", "--file", "examples/cascade-failure.log",
                    "--output", "examples/cascade-failure.log"));
            assertEquals(0, command.execute("--help"));
        } finally {
            Files.delete(output);
        }
    }

    @Test
    void strictCliRejectsBadInput() throws Exception {
        Path input = Files.createTempFile("faultsignal-bad-", ".log");
        try {
            Files.writeString(input, "{broken");
            assertEquals(1, new CommandLine(new Main()).execute("analyze", "--file", input.toString(), "--strict"));
        } finally {
            Files.delete(input);
        }
    }

    @Test
    void deterministicHundredThousandRecords() throws Exception {
        Process generator = new ProcessBuilder("sh", "scripts/generate-test-logs.sh", "100000").start();
        List<Alert> alerts = new ArrayList<>();
        var report = new Analyzer(Configuration.load(Path.of("config/application.yaml")), alerts::add)
                .analyze(generator.inputReader(), new PrintWriter(new StringWriter()));
        assertEquals(0, generator.waitFor());
        assertEquals(100000, report.statistics().totalRecords());
        assertEquals(100000, report.statistics().parsed());
        assertEquals(5000, report.statistics().ignored());
        assertEquals(0, report.statistics().malformed());
        assertEquals(0, report.statistics().lateRecords());
        assertTrue(report.statistics().noiseReductionPercent() >= 95);
        assertTrue(report.statistics().deduplicationOnlyReductionPercent() >= 95);
        assertTrue(alerts.stream().anyMatch(alert -> alert.impact().affectedServices().contains("api-gateway")
                && alert.rootCauseAnalysis().probableCause().contains("database")));
        assertTrue(alerts.stream().anyMatch(alert -> alert.title().contains("slow database query")));
        assertTrue(alerts.stream().allMatch(alert -> alert.sampleLogs().size() <= 3));
        assertEquals(0L, report.metrics().get("incident_capacity_flushes"));
        assertFalse(report.statistics().formats().isEmpty());
    }
}
