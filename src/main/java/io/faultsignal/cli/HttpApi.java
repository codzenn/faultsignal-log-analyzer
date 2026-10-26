package io.faultsignal.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.faultsignal.config.Configuration;
import io.faultsignal.output.AnalysisRunner;
import io.faultsignal.output.ReportWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Local, bounded batch API. No cloud service or framework is required. */
public final class HttpApi implements AutoCloseable {
    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    private final com.fasterxml.jackson.databind.ObjectMapper configMapper = new com.fasterxml.jackson.databind.ObjectMapper();
    private final byte[] configSnapshot;
    private final int maxBytes;

    public HttpApi(Configuration config, InetSocketAddress address, int maxBytes) throws IOException {
        if (address.getAddress() == null || !address.getAddress().isLoopbackAddress()) {
            throw new IllegalArgumentException("HTTP API must bind a loopback address");
        }
        if (maxBytes < 128 || maxBytes > 100_000_000) {
            throw new IllegalArgumentException("API request limit must be 128-100000000 bytes");
        }
        configSnapshot = configMapper.writeValueAsBytes(config.validate());
        this.maxBytes = maxBytes;
        executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
        server = HttpServer.create(address, 8);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/health") && exchange.getRequestMethod().equals("GET")) {
                respond(exchange, 200, Map.of("status", "ok"));
                return;
            }
            if (!path.equals("/analyze") || exchange.getRequestURI().getQuery() != null) {
                respond(exchange, 404, Map.of("error", "Use POST /analyze or GET /health"));
                return;
            }
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.getResponseHeaders().set("Allow", "POST");
                respond(exchange, 405, Map.of("error", "POST required"));
                return;
            }
            analyze(exchange);
        }
    }

    private void analyze(HttpExchange exchange) throws IOException {
        Path input = Files.createTempFile("faultsignal-api-input-", ".log");
        Path output = null;
        boolean responseStarted = false;
        try {
            try (var body = exchange.getRequestBody(); var file = Files.newOutputStream(input)) {
                byte[] buffer = new byte[8192];
                long bytes = 0;
                int count;
                while ((count = body.read(buffer)) != -1) {
                    bytes += count;
                    if (bytes > maxBytes) {
                        respond(exchange, 413, Map.of("error", "Request exceeds configured byte limit"));
                        return;
                    }
                    file.write(buffer, 0, count);
                }
            }
            output = Files.createTempFile("faultsignal-api-output-", ".json");
            // Each request owns a fresh validated config; compiled predicates are not shared mutable state.
            Configuration requestConfig = configMapper.readValue(configSnapshot, Configuration.class);
            try (var reader = Files.newBufferedReader(input); var writer = Files.newBufferedWriter(output)) {
                AnalysisRunner.run(requestConfig, reader, writer, true, false,
                        requestConfig.windows.groupingSeconds, new PrintWriter(System.err, true));
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            responseStarted = true;
            exchange.sendResponseHeaders(200, Files.size(output));
            Files.copy(output, exchange.getResponseBody());
        } catch (IllegalArgumentException ex) {
            respond(exchange, 400, Map.of("error", "Invalid analysis configuration"));
        } catch (IOException ex) {
            if (responseStarted) {
                throw ex;
            }
            respond(exchange, 400, Map.of("error", "Request analysis failed"));
        } finally {
            Files.deleteIfExists(input);
            if (output != null) {
                Files.deleteIfExists(output);
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, Map<String, String> message) throws IOException {
        byte[] bytes = ReportWriter.mapper().writeValueAsBytes(message);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var writer = new OutputStreamWriter(exchange.getResponseBody(), StandardCharsets.UTF_8)) {
            writer.write(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
