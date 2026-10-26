package io.faultsignal.output;

import io.faultsignal.config.Configuration;
import io.faultsignal.correlation.Correlator;
import io.faultsignal.ingestion.Analyzer;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shared CLI/API execution; live mode never accumulates completed-alert spools. */
public final class AnalysisRunner {
    private AnalysisRunner() { }

    public static Report run(Configuration config, Reader input, Writer output, boolean json,
            boolean live, int idleSeconds, PrintWriter diagnostics) throws IOException {
        var mapper = ReportWriter.mapper();
        if (live) {
            Correlator.LifecycleSink notifications = (status, alert, mergedInto) -> {
                var message = new java.util.LinkedHashMap<String, Object>();
                message.put("type", "incident");
                message.put("status", status);
                message.put("alert", alert);
                if (mergedInto != null) {
                    message.put("merged_into", mergedInto);
                }
                output.write(mapper.writeValueAsString(message));
                output.write("\n");
                output.flush();
            };
            Report report = new Analyzer(config, alert -> {
                // Completed alerts are delivered by the CLOSED lifecycle message, not retained.
            }, notifications, idleSeconds).analyze(input, diagnostics);
            output.write(mapper.writeValueAsString(Map.of("type", "summary",
                    "analysis_period", report.analysisPeriod(), "statistics", report.statistics(), "metrics", report.metrics())));
            output.write("\n");
            output.flush();
            return report;
        }
        List<Path> paths = new ArrayList<>();
        List<BufferedWriter> spool = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                Path path = Files.createTempFile("faultsignal-alerts-", ".jsonl");
                paths.add(path);
                spool.add(Files.newBufferedWriter(path));
            }
            Report report = new Analyzer(config, alert -> {
                BufferedWriter writer = spool.get(Correlator.rank(alert.severity()));
                writer.write(mapper.writeValueAsString(alert));
                writer.newLine();
            }).analyze(input, diagnostics);
            for (BufferedWriter writer : spool) {
                writer.close();
            }
            new ReportWriter().write(report, paths, output, json);
            return report;
        } finally {
            for (BufferedWriter writer : spool) {
                try {
                    writer.close();
                } catch (IOException ex) {
                    diagnostics.println("Cannot close spool: " + ex.getMessage());
                }
            }
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ex) {
                    diagnostics.println("Cannot remove spool: " + ex.getMessage());
                }
            }
        }
    }
}
