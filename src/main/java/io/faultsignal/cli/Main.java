package io.faultsignal.cli;

import io.faultsignal.config.Configuration;
import io.faultsignal.ingestion.HttpInput;
import io.faultsignal.output.AnalysisRunner;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine;

@CommandLine.Command(name = "faultsignal", mixinStandardHelpOptions = true, version = "FaultSignal 1.0.0",
        description = "From noisy logs to evidence-backed incidents.", subcommands = {Main.Analyze.class, Main.Serve.class})
public final class Main {
    public static void main(String[] args) {
        System.exit(new CommandLine(new Main()).execute(args));
    }

    @CommandLine.Command(name = "analyze", mixinStandardHelpOptions = true,
            description = "Analyze file, HTTP(S), or stdin; emit a batch report or live JSONL incidents.")
    public static final class Analyze implements Callable<Integer> {
        @CommandLine.Option(names = "--file", description = "Input file; omit for stdin")
        private Path file;
        @CommandLine.Option(names = "--url", description = "Stream newline-delimited logs from HTTP(S), no redirects")
        private java.net.URI url;
        @CommandLine.Option(names = "--config", defaultValue = "config/application.yaml")
        private Path configFile;
        @CommandLine.Option(names = "--format", defaultValue = "console")
        private Format format;
        @CommandLine.Option(names = "--output", description = "Report destination; omit for stdout")
        private Path output;
        @CommandLine.Option(names = "--strict", description = "Fail on any unsupported/malformed/oversized record")
        private boolean strict;
        @CommandLine.Option(names = "--multiline", description = "Assemble bounded stack traces and associated JSON")
        private boolean multiline;
        @CommandLine.Option(names = "--live", description = "Flush incident lifecycle notifications as JSONL, without disk spools")
        private boolean live;
        @CommandLine.Option(names = "--idle-flush-seconds", description = "Live inactivity timeout; defaults to grouping window")
        private Integer idleSeconds;
        @CommandLine.Spec
        private CommandLine.Model.CommandSpec spec;

        public enum Format { console, json }

        @Override
        public Integer call() {
            PrintWriter diagnostics = spec.commandLine().getErr();
            try {
                if (file != null && url != null || idleSeconds != null && !live) {
                    throw new IllegalArgumentException("--file/--url are exclusive; idle timeout requires --live");
                }
                Configuration config = Configuration.load(configFile);
                if (strict) {
                    config.parsing.strictErrorLimit = 0;
                }
                if (multiline) {
                    config.parsing.multiline = true;
                }
                int idle = idleSeconds == null ? config.windows.groupingSeconds : idleSeconds;
                if (idle < 1 || idle > 86400) {
                    throw new IllegalArgumentException("Idle flush must be 1-86400 seconds");
                }
                if (output != null && (sameFile(output, configFile) || file != null && sameFile(output, file))) {
                    throw new IllegalArgumentException("Output must not overwrite input or configuration");
                }
                Reader reader = url != null ? HttpInput.open(url) : file == null
                        ? new InputStreamReader(System.in, StandardCharsets.UTF_8) : Files.newBufferedReader(file, StandardCharsets.UTF_8);
                Writer writer = null;
                try {
                    writer = output == null ? new OutputStreamWriter(System.out, StandardCharsets.UTF_8)
                            : Files.newBufferedWriter(output, StandardCharsets.UTF_8);
                    AnalysisRunner.run(config, reader, writer, format == Format.json, live, idle, diagnostics);
                } finally {
                    if (writer == null || !live) {
                        reader.close();
                    }
                    if (output != null && writer != null) {
                        writer.close();
                    }
                }
                return 0;
            } catch (IllegalArgumentException | java.time.DateTimeException | com.fasterxml.jackson.core.JacksonException ex) {
                diagnostics.println("Invalid configuration or input: " + ex.getMessage());
                return 2;
            } catch (IOException ex) {
                diagnostics.println("Analysis failed: " + ex.getMessage());
                return 1;
            }
        }

        private static boolean sameFile(Path first, Path second) throws IOException {
            return first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize())
                    || Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second);
        }
    }

    @CommandLine.Command(name = "serve", mixinStandardHelpOptions = true,
            description = "Run a loopback-only HTTP API: POST /analyze logs, GET /health.")
    public static final class Serve implements Callable<Integer> {
        @CommandLine.Option(names = "--port", defaultValue = "8080")
        private int port;
        @CommandLine.Option(names = "--config", defaultValue = "config/application.yaml")
        private Path config;
        @CommandLine.Option(names = "--max-request-bytes", defaultValue = "16777216")
        private int maxBytes;
        @CommandLine.Spec
        private CommandLine.Model.CommandSpec spec;

        @Override
        public Integer call() {
            if (port < 1 || port > 65535) {
                spec.commandLine().getErr().println("Port must be 1-65535");
                return 2;
            }
            try (HttpApi api = new HttpApi(Configuration.load(config),
                    new java.net.InetSocketAddress("127.0.0.1", port), maxBytes)) {
                Runtime.getRuntime().addShutdownHook(new Thread(api::close, "faultsignal-api-shutdown"));
                api.start();
                spec.commandLine().getErr().println("FaultSignal API: http://127.0.0.1:" + api.port());
                new java.util.concurrent.CountDownLatch(1).await();
                return 0;
            } catch (IllegalArgumentException | java.time.DateTimeException | com.fasterxml.jackson.core.JacksonException ex) {
                spec.commandLine().getErr().println("Invalid API configuration: " + ex.getMessage());
                return 2;
            } catch (IOException ex) {
                spec.commandLine().getErr().println("Cannot start API: " + ex.getMessage());
                return 1;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return 0;
            }
        }
    }
}
