package io.faultsignal;

import com.sun.net.httpserver.HttpServer;
import io.faultsignal.cli.HttpApi;
import io.faultsignal.cli.Main;
import io.faultsignal.config.Configuration;
import io.faultsignal.correlation.Correlator;
import io.faultsignal.detection.AlertCondition;
import io.faultsignal.ingestion.Analyzer;
import io.faultsignal.ingestion.HttpInput;
import io.faultsignal.ingestion.RecordAssembler;
import io.faultsignal.model.Alert;
import io.faultsignal.output.AnalysisRunner;
import io.faultsignal.output.ReportWriter;
import java.io.IOException;
import java.io.PipedReader;
import java.io.PipedWriter;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtensionsTest {
    private static final String ERROR = "2024-01-10T10:00:00Z ERROR [api] Invalid request format\n";

    private static PrintWriter diagnostics() {
        return new PrintWriter(new StringWriter());
    }

    private static Configuration config() throws IOException {
        return Configuration.load(Path.of("config/application.yaml"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "signal_events >= 3 AND (root_known OR NOT has_pattern('memory_exhaustion'))",
        "error_count == 3 && affected_services != 2",
        "duration_seconds <= 0 || false",
        "confidence < 1 AND pattern_count > 0",
        "!(false) AND true"
    })
    void booleanExpressionsCompileAndEvaluate(String expression) {
        var context = new AlertCondition.Context(Map.of("signal_events", 3.0, "error_count", 3.0,
                "affected_services", 1.0, "duration_seconds", 0.0, "confidence", 0.5, "pattern_count", 1.0),
                Set.of("repeated_error"), false);
        assertTrue(AlertCondition.compile(expression).test(context));
        assertFalse(AlertCondition.compile("false AND root_known OR NOT true").test(context));
        assertTrue(AlertCondition.compile("has_pattern(\"repeated_error\")").test(context));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "unknown > 1", "signal_events", "signal_events + 2", "true garbage",
        "has_pattern(memory)", "has_pattern('pool'", "(true", "true)", "signal_events > -1",
        "signal_events >= true", "true OR", "true ; Runtime.exec('x')", "error_count 3"})
    void invalidConditionsFailAtStartup(String expression) throws Exception {
        Configuration configuration = config();
        var rule = new Configuration.AlertRule();
        rule.name = "invalid";
        rule.condition = expression;
        configuration.alertRules.add(rule);
        assertThrows(IllegalArgumentException.class, configuration::validate);
    }

    @Test
    void conditionSizeAndDepthAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> AlertCondition.compile("true ".repeat(500)));
        assertThrows(IllegalArgumentException.class, () -> AlertCondition.compile("true OR ".repeat(130) + "true"));
        assertThrows(IllegalArgumentException.class, () -> AlertCondition.compile("NOT ".repeat(34) + "true"));
        assertThrows(IllegalArgumentException.class, () -> AlertCondition.compile("error_count > " + "9".repeat(400)));
    }

    @Test
    void booleanRuleEscalatesOnlyMatchingIncidents() throws Exception {
        Configuration configuration = config();
        var rule = new Configuration.AlertRule();
        rule.name = "frequent-errors";
        rule.condition = "error_count >= 4 AND NOT root_known AND has_pattern('repeated_error')";
        rule.actions = List.of("Check request validation deployments.");
        configuration.alertRules.add(rule);
        List<Alert> alerts = new ArrayList<>();
        new Analyzer(configuration, alerts::add).analyze(new StringReader(ERROR.repeat(4)), diagnostics());
        assertEquals("CRITICAL", alerts.getFirst().severity());
        assertTrue(alerts.getFirst().suggestedActions().contains(rule.actions.getFirst()));
        alerts.clear();
        new Analyzer(configuration, alerts::add).analyze(new StringReader(ERROR.repeat(3)), diagnostics());
        assertEquals("MEDIUM", alerts.getFirst().severity());
    }

    @Test
    void multilineStacksAssociatedPayloadAndPrettyJson() throws Exception {
        Configuration configuration = config();
        configuration.parsing.multiline = true;
        String input = """
                [2024-01-10 10:00:00] production.ERROR: OutOfMemoryError
                {"service":"worker","details":{"duration_ms":1700}}
                    at app.Worker.run(Worker.java:12)
                Caused by: java.lang.IllegalStateException
                    ... 2 more
                {
                  "timestamp": "2024-01-10T10:00:01Z",
                  "level": "INFO",
                  "service": "api",
                  "message": "healthy"
                }
                2024-01-10T10:00:02Z ERROR [api] RequestID:r-1 OutOfMemoryError
                    at app.Api.run(Api.java:1)
                garbage
                """;
        List<Alert> alerts = new ArrayList<>();
        var report = new Analyzer(configuration, alerts::add).analyze(new StringReader(input), diagnostics());
        assertEquals(14, report.statistics().totalRecords());
        assertEquals(3, report.statistics().parsed());
        assertEquals(1, report.statistics().unsupported());
        assertEquals(10L, report.metrics().get("continuation_lines"));
        assertEquals(4L, report.metrics().get("logical_records"));
        assertTrue(alerts.stream().anyMatch(alert -> alert.impact().affectedServices().contains("worker")
                && alert.sampleLogs().getFirst().contains("Worker.run")));
        assertTrue(alerts.stream().anyMatch(alert -> alert.sampleLogs().getFirst().contains("RequestID:") == false
                && alert.impact().affectedServices().contains("api")));
    }

    @Test
    void multilineCapsDrainWithoutConsumingNextHeader() throws Exception {
        Configuration configuration = config();
        configuration.parsing.multiline = true;
        configuration.parsing.maxContinuationLines = 1;
        configuration.parsing.maxLineLength = 128;
        var report = new Analyzer(configuration, alert -> { }).analyze(
                new StringReader(ERROR + "    stack\n".repeat(4) + ERROR), diagnostics());
        assertEquals(6, report.statistics().totalRecords());
        assertEquals(1, report.statistics().oversized());
        assertEquals(1, report.statistics().parsed());
        var assembler = new RecordAssembler(configuration.parsing);
        assembler.accept(ERROR.strip());
        assembler.accept(" ".repeat(200));
        var record = assembler.finish();
        assertTrue(record.oversized());
        assertTrue(record.text().length() <= 129);
        assertEquals(null, assembler.finish());
    }

    @Test
    void multilineBlankAndStrayContinuationsStayVisible() throws Exception {
        Configuration configuration = config();
        configuration.parsing.multiline = true;
        var report = new Analyzer(configuration, alert -> { }).analyze(
                new StringReader("    stray\n\n" + ERROR + "not a continuation\n"), diagnostics());
        assertEquals(4, report.statistics().totalRecords());
        assertEquals(1, report.statistics().empty());
        assertEquals(2, report.statistics().unsupported());
        assertEquals(1, report.statistics().parsed());
    }

    @Test
    void liveNotificationsAreFlushedBeforeEofAndClosedOnIdle() throws Exception {
        var lifecycle = new LinkedBlockingQueue<String>();
        var completed = new LinkedBlockingQueue<Alert>();
        try (var input = new PipedReader(); var producer = new PipedWriter(input);
                var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var future = executor.submit(() -> new Analyzer(config(), completed::add,
                    (status, alert, merged) -> lifecycle.add(status), 1).analyze(input, diagnostics()));
            producer.write(ERROR.repeat(3));
            producer.flush();
            assertEquals("OPEN", lifecycle.poll(5, TimeUnit.SECONDS));
            assertFalse(future.isDone(), "OPEN must be emitted before EOF");
            assertEquals("CLOSED", lifecycle.poll(5, TimeUnit.SECONDS));
            assertNotNull(completed.poll(1, TimeUnit.SECONDS));
            producer.close();
            assertEquals(1, future.get(5, TimeUnit.SECONDS).statistics().alertsGenerated());
        }
    }

    @Test
    void liveJsonlCountsFinalIncidentsNotLifecycleMessages() throws Exception {
        StringWriter writer = new StringWriter();
        var report = AnalysisRunner.run(config(), new StringReader(ERROR.repeat(100)), writer,
                true, true, 60, diagnostics());
        List<String> lines = writer.toString().lines().toList();
        assertEquals(3, lines.size());
        var mapper = ReportWriter.mapper();
        assertEquals("OPEN", mapper.readTree(lines.getFirst()).get("status").asText());
        assertEquals("CLOSED", mapper.readTree(lines.get(1)).get("status").asText());
        assertEquals("summary", mapper.readTree(lines.getLast()).get("type").asText());
        assertEquals(mapper.readTree(lines.getFirst()).at("/alert/alert_id"),
                mapper.readTree(lines.get(1)).at("/alert/alert_id"));
        assertEquals(1, report.statistics().alertsGenerated());
        assertEquals(100, report.statistics().signalsInEmittedAlerts());
    }

    @Test
    void liveCauseAndServiceChangesProduceUpdates() throws Exception {
        StringWriter writer = new StringWriter();
        AnalysisRunner.run(config(), Files.newBufferedReader(Path.of("examples/cascade-failure.log")),
                writer, true, true, 60, diagnostics());
        var lines = writer.toString().lines().map(line -> {
            try {
                return ReportWriter.mapper().readTree(line);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }).toList();
        assertTrue(lines.stream().anyMatch(line -> line.path("status").asText().equals("UPDATED")));
        assertEquals(1, lines.stream().filter(line -> line.path("status").asText().equals("CLOSED")).count());
    }

    @Test
    void livePendingUnionsRetireAliasesAndKeepIdentity() throws Exception {
        var configuration = config();
        configuration.patterns.forEach(pattern -> pattern.minOccurrences = 1);
        String input = "2024-01-10 00:00:01 ERROR [api-gateway] Connection timeout to payment-service\n"
                + "2024-01-10 00:00:01 ERROR [web-app] Payment request failed\n"
                + "2024-01-10 00:00:01 ERROR [order-service] Cannot process order: payment unavailable\n"
                + "2024-01-10 00:00:00 ERROR [payment-service] Connection pool exhausted\n";
        StringWriter writer = new StringWriter();
        var report = AnalysisRunner.run(configuration, new StringReader(input), writer, true, true, 60, diagnostics());
        var mapper = ReportWriter.mapper();
        List<com.fasterxml.jackson.databind.JsonNode> messages = new ArrayList<>();
        for (String line : writer.toString().lines().toList()) {
            messages.add(mapper.readTree(line));
        }
        var closed = messages.stream().filter(message -> message.path("status").asText().equals("CLOSED"))
                .findFirst().orElseThrow();
        String survivor = closed.at("/alert/alert_id").asText();
        assertEquals(messages.getFirst().at("/alert/alert_id").asText(), survivor);
        assertTrue(messages.stream().anyMatch(message -> message.path("status").asText().equals("MERGED")
                && message.path("merged_into").asText().equals(survivor)));
        assertEquals(1, report.statistics().alertsGenerated());
        assertEquals(4, report.statistics().signalsInEmittedAlerts());
        assertEquals("2024-01-10T00:00:00Z", closed.at("/alert/timeline/first_occurrence").asText());
    }

    @Test
    void invalidLiveOptionsAndMissingSourcesFailCleanly() {
        var command = new CommandLine(new Main()).setErr(diagnostics());
        assertEquals(2, command.execute("analyze", "--file", "x", "--url", "http://localhost/x"));
        assertEquals(2, command.execute("analyze", "--idle-flush-seconds", "1"));
        assertEquals(2, command.execute("analyze", "--live", "--idle-flush-seconds", "0"));
        assertEquals(2, command.execute("analyze", "--url", "file:///tmp/log"));
        assertEquals(2, command.execute("serve", "--port", "0"));
        assertEquals(2, command.execute("serve", "--max-request-bytes", "1"));
        assertEquals(1, command.execute("serve", "--config", "/nonexistent/faultsignal.yaml"));
        assertThrows(IllegalArgumentException.class, () -> new Analyzer(new Configuration(), alert -> { }, null, 0));
    }

    @Test
    void executableOptionsCombineMultilineAndLiveOutput() throws Exception {
        Path output = Files.createTempFile("faultsignal-live-cli-", ".jsonl");
        try {
            assertEquals(0, new CommandLine(new Main()).execute("analyze", "--file", "examples/multiline.log",
                    "--multiline", "--live", "--output", output.toString()));
            var lines = Files.readAllLines(output);
            var summary = ReportWriter.mapper().readTree(lines.getLast());
            assertEquals("summary", summary.path("type").asText());
            assertEquals(5, summary.at("/statistics/parsed").asInt());
            assertEquals(2, summary.at("/statistics/alerts_generated").asInt());
            assertEquals(10, summary.at("/metrics/continuation_lines").asInt());
        } finally {
            Files.delete(output);
        }
    }

    @Test
    void serveCommandStartsAndStopsOnInterrupt() throws Exception {
        int port;
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        var ready = new java.util.concurrent.CountDownLatch(1);
        var done = new java.util.concurrent.CountDownLatch(1);
        var result = new java.util.concurrent.atomic.AtomicInteger(-1);
        var command = new CommandLine(new Main()).setErr(new PrintWriter(new StringWriter() {
            @Override
            public void write(String text, int offset, int length) {
                super.write(text, offset, length);
                if (toString().contains("FaultSignal API:")) {
                    ready.countDown();
                }
            }
        }));
        Thread thread = Thread.ofVirtual().start(() -> {
            try {
                result.set(command.execute("serve", "--port", Integer.toString(port)));
            } finally {
                done.countDown();
            }
        });
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            try (var client = HttpClient.newHttpClient()) {
                assertEquals(200, send(client, URI.create("http://127.0.0.1:" + port + "/health"), "GET", "").statusCode());
            }
        } finally {
            thread.interrupt();
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }
        assertEquals(0, result.get());
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            assertEquals(1, new CommandLine(new Main()).setErr(diagnostics())
                    .execute("serve", "--port", Integer.toString(socket.getLocalPort())));
        }
    }

    @Test
    void unknownPatternConditionsAndContinuationSettingsAreRejected() throws Exception {
        var configuration = config();
        var rule = new Configuration.AlertRule();
        rule.name = "typo";
        rule.condition = "has_pattern('nonexistent')";
        configuration.alertRules.add(rule);
        assertThrows(IllegalArgumentException.class, configuration::validate);
        configuration.alertRules.clear();
        configuration.parsing.maxContinuationLines = 0;
        assertThrows(IllegalArgumentException.class, configuration::validate);
    }

    @Test
    void liveIoFailuresDoNotReturnSuccessOrDeadlock() throws Exception {
        var source = new java.io.Reader() {
            @Override
            public int read(char[] buffer, int offset, int length) throws IOException {
                throw new IOException("source failed");
            }

            @Override
            public void close() { }
        };
        assertThrows(IOException.class, () -> AnalysisRunner.run(config(), source, new StringWriter(),
                true, true, 60, diagnostics()));
        var output = new java.io.Writer() {
            @Override
            public void write(char[] buffer, int offset, int length) throws IOException {
                throw new IOException("sink failed");
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        assertThrows(IOException.class, () -> AnalysisRunner.run(config(), new StringReader(ERROR.repeat(1000)),
                output, true, true, 60, diagnostics()));
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            executor.submit(() -> {
                Thread.currentThread().interrupt();
                assertThrows(IOException.class, () -> AnalysisRunner.run(config(), new StringReader(ERROR),
                        new StringWriter(), true, true, 60, diagnostics()));
                assertTrue(Thread.currentThread().isInterrupted());
            }).get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void localHttpApiAnalyzesActualLogsAndEnforcesLimits() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new HttpApi(config(), new InetSocketAddress("0.0.0.0", 8080), 1024));
        assertThrows(IllegalArgumentException.class,
                () -> new HttpApi(config(), new InetSocketAddress("127.0.0.1", 0), 1));
        try (var api = new HttpApi(config(), new InetSocketAddress("127.0.0.1", 0), 4096);
                var client = HttpClient.newHttpClient()) {
            api.start();
            URI endpoint = URI.create("http://127.0.0.1:" + api.port());
            assertEquals(200, send(client, endpoint.resolve("/health"), "GET", "").statusCode());
            assertEquals(405, send(client, endpoint.resolve("/analyze"), "GET", "").statusCode());
            assertEquals(404, send(client, endpoint.resolve("/analyze?x=1"), "POST", "").statusCode());
            assertEquals(404, send(client, endpoint.resolve("/missing"), "POST", "").statusCode());
            var response = send(client, endpoint.resolve("/analyze"), "POST", Files.readString(Path.of("examples/cascade-failure.log")));
            assertEquals(200, response.statusCode());
            assertEquals(1, ReportWriter.mapper().readTree(response.body()).get("alerts").size());
            assertEquals(413, send(client, endpoint.resolve("/analyze"), "POST", "x".repeat(5000)).statusCode());
        }
    }

    @Test
    void strictApiErrorsAreSanitized() throws Exception {
        var configuration = config();
        configuration.parsing.strictErrorLimit = 0;
        try (var api = new HttpApi(configuration, new InetSocketAddress("127.0.0.1", 0), 4096);
                var client = HttpClient.newHttpClient()) {
            api.start();
            var response = send(client, URI.create("http://127.0.0.1:" + api.port() + "/analyze"), "POST", "token=secret");
            assertEquals(400, response.statusCode());
            assertFalse(response.body().contains("secret"));
        }
    }

    private static HttpResponse<String> send(HttpClient client, URI uri, String method, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void httpDownloadStreamsLogsAndRejectsRedirectsAndCredentials() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/logs", exchange -> {
            byte[] body = ERROR.repeat(3).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/logs");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            try (var input = HttpInput.open(endpoint.resolve("/logs"))) {
                var report = new Analyzer(config(), alert -> { }).analyze(input, diagnostics());
                assertEquals(3, report.statistics().parsed());
            }
            assertThrows(IOException.class, () -> HttpInput.open(endpoint.resolve("/redirect")));
            assertThrows(IllegalArgumentException.class, () -> HttpInput.open(URI.create("relative")));
            assertThrows(IllegalArgumentException.class, () -> HttpInput.open(URI.create("http://user:pass@localhost/logs")));
            assertThrows(IllegalArgumentException.class, () -> HttpInput.open(endpoint.resolve("/logs#fragment")));
            try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                executor.submit(() -> {
                    Thread.currentThread().interrupt();
                    assertThrows(IOException.class, () -> HttpInput.open(endpoint.resolve("/logs")));
                    assertTrue(Thread.currentThread().isInterrupted());
                }).get(5, TimeUnit.SECONDS);
            }
            Path output = Files.createTempFile("faultsignal-url-", ".json");
            try {
                assertEquals(0, new CommandLine(new Main()).execute("analyze", "--url",
                        endpoint.resolve("/logs").toString(), "--output", output.toString(), "--format", "json"));
                assertEquals(1, ReportWriter.mapper().readTree(Files.readString(output)).get("alerts").size());
            } finally {
                Files.delete(output);
            }
        } finally {
            server.stop(0);
        }
    }
}
