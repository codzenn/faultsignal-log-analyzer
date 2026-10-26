package io.faultsignal.cli;

import io.faultsignal.config.Configuration;
import io.faultsignal.correlation.Correlator;
import io.faultsignal.ingestion.Analyzer;
import io.faultsignal.output.Report;
import io.faultsignal.output.ReportWriter;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;

@CommandLine.Command(name = "faultsignal", mixinStandardHelpOptions = true, version = "FaultSignal 1.0.0",
        description = "From noisy logs to evidence-backed incidents.", subcommands = Main.Analyze.class)
public final class Main {
    public static void main(String[] args) {
        System.exit(new CommandLine(new Main()).execute(args));
    }

    @CommandLine.Command(name = "analyze", mixinStandardHelpOptions = true,
            description = "Analyze files or UTF-8 stdin incrementally; emit report at EOF.")
    public static final class Analyze implements Callable<Integer> {
        @CommandLine.Option(names = "--file", description = "Input file; omit for stdin")
        private Path file;
        @CommandLine.Option(names = "--config", defaultValue = "config/application.yaml")
        private Path configFile;
        @CommandLine.Option(names = "--format", defaultValue = "console")
        private Format format;
        @CommandLine.Option(names = "--output", description = "Report destination; omit for stdout")
        private Path output;
        @CommandLine.Option(names = "--strict", description = "Fail on any unsupported/malformed/oversized record")
        private boolean strict;
        @CommandLine.Spec
        private CommandLine.Model.CommandSpec spec;

        public enum Format { console, json }

        @Override
        public Integer call() {
            List<Path> paths = new ArrayList<>();
            List<BufferedWriter> spool = new ArrayList<>();
            PrintWriter diagnostics = spec.commandLine().getErr();
            try {
                Configuration config = Configuration.load(configFile);
                if (strict) {
                    config.parsing.strictErrorLimit = 0;
                }
                if (output != null && (sameFile(output, configFile) || file != null && sameFile(output, file))) {
                    throw new IllegalArgumentException("Output must not overwrite input or configuration");
                }
                for (int i = 0; i < 4; i++) {
                    Path path = Files.createTempFile("faultsignal-alerts-", ".jsonl");
                    paths.add(path);
                    spool.add(Files.newBufferedWriter(path));
                }
                var mapper = ReportWriter.mapper();
                Analyzer analyzer = new Analyzer(config, alert -> {
                    BufferedWriter writer = spool.get(Correlator.rank(alert.severity()));
                    writer.write(mapper.writeValueAsString(alert));
                    writer.newLine();
                });
                Reader reader = file == null ? new InputStreamReader(System.in, StandardCharsets.UTF_8)
                        : Files.newBufferedReader(file, StandardCharsets.UTF_8);
                Report report = analyzer.analyze(reader, diagnostics);
                for (BufferedWriter writer : spool) {
                    writer.close();
                }
                Writer writer = output == null ? new OutputStreamWriter(System.out, StandardCharsets.UTF_8)
                        : Files.newBufferedWriter(output, StandardCharsets.UTF_8);
                new ReportWriter().write(report, paths, writer, format == Format.json);
                if (output != null) {
                    writer.close();
                }
                return 0;
            } catch (IllegalArgumentException | java.time.DateTimeException | com.fasterxml.jackson.core.JacksonException ex) {
                diagnostics.println("Invalid configuration or input: " + ex.getMessage());
                return 2;
            } catch (IOException ex) {
                diagnostics.println("Analysis failed: " + ex.getMessage());
                return 1;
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
                        diagnostics.println("Cannot remove temporary spool: " + ex.getMessage());
                    }
                }
            }
        }

        private static boolean sameFile(Path first, Path second) throws IOException {
            return first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize())
                    || Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second);
        }
    }
}
