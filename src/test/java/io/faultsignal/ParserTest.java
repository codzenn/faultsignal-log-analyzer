package io.faultsignal;

import io.faultsignal.config.Configuration;
import io.faultsignal.ingestion.BoundedLineReader;
import io.faultsignal.model.Event;
import io.faultsignal.parser.LogParser.ParseResult.Status;
import io.faultsignal.parser.MixedLogParser;
import java.io.StringReader;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParserTest {
    private final Configuration config = new Configuration();
    private final MixedLogParser parser = new MixedLogParser(config);

    @Test
    void textFields() {
        Event event = parser.parse("2024-01-10 10:15:23.456 ERROR [api-gateway] RequestID:abc123 Connection timeout to payment-service after 30000ms").event();
        assertEquals(Instant.parse("2024-01-10T10:15:23.456Z"), event.timestamp());
        assertEquals("abc123", event.requestId());
        assertEquals("api-gateway", event.service());
        assertEquals(Event.Level.ERROR, event.level());
        assertEquals(30000.0, event.durationMs());
    }

    @Test
    void nestedJsonAndAliases() {
        Event event = parser.parse("{\"time\":\"2024-01-10T10:15:23+02:00\",\"severity\":\"warning\",\"app\":\"api\",\"msg\":\"hello\",\"requestId\":\"r\",\"details\":{\"duration_seconds\":1.25,\"active_connections\":100,\"max_connections\":100,\"user_id\":33}}").event();
        assertEquals(Instant.parse("2024-01-10T08:15:23Z"), event.timestamp());
        assertEquals(1250.0, event.durationMs());
        assertEquals(3, event.attributes().size());
        assertEquals("r", event.requestId());
    }

    @Test
    void applicationPayload() {
        Event event = parser.parse("[2024-01-10 10:15:26] production.ERROR: exception {\"service\":\"order-service\",\"duration_ms\":12}").event();
        assertEquals("application", event.sourceFormat());
        assertEquals("order-service", event.service());
        assertEquals(12.0, event.durationMs());
        assertEquals("unknown", parser.parse("[2024-01-10 10:15:26] production.INFO: ok").event().service());
    }

    @ParameterizedTest
    @CsvSource({"Request processed in 145ms,145", "Query took 1.834s,1834",
        "Response time degraded to 1570ms,1570", "Request timeout after 1000ms,1000",
        "Query took 1500us,1.5", "Request completed in 12.25ms,12.25", "time: 2 seconds,2000",
        "Connection timeout to payment-service after 30000ms,30000",
        "Connection timeout to database after 1.25s,1250"})
    void validDurations(String message, double expected) {
        assertEquals(expected, MixedLogParser.duration(message), 0.00001);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Request processed in ord_63438ms", "Query took -5ms", "user 123ms",
        "Request processed in 42", "Query took NaNms", "Request processed in key_999ms",
        "Connection timeout to database after ord_63438ms"})
    void invalidDurations(String message) {
        assertNull(MixedLogParser.duration(message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{oops", "{}", "{\"timestamp\":\"nope\"}",
        "2024-02-30 10:00:00 ERROR [api] bad", "2024-01-10 10:00:00 BANANA [api] bad",
        "[2024-01-10 10:00:00] production.ERROR: failed {oops",
        "{\"timestamp\":\"2024-01-10T00:00:00Z\",\"level\":\"INFO\",\"message\":\"ok\"} {\"extra\":1}",
        "{\"timestamp\":\"2024-01-10T00:00:00Z\",\"level\":\"INFO\",\"message\":\"ok\"} junk"})
    void malformed(String line) {
        assertEquals(Status.MALFORMED, parser.parse(line).status());
    }

    @Test
    void emptyUnknownAndOversized() {
        assertEquals(Status.EMPTY, parser.parse(" ").status());
        assertEquals(Status.UNSUPPORTED, parser.parse("stack trace continuation").status());
        assertEquals(Status.OVERSIZED, parser.parse("x".repeat(65537)).status());
    }

    @Test
    void timezoneAndDst() {
        config.parsing.defaultTimezone = "Asia/Kolkata";
        assertEquals(Instant.parse("2024-01-10T04:30:00Z"),
                new MixedLogParser(config).parse("2024-01-10 10:00:00 INFO [api] ok").event().timestamp());
        config.parsing.defaultTimezone = "America/New_York";
        assertEquals(Status.MALFORMED,
                new MixedLogParser(config).parse("2024-03-10 02:30:00 INFO [api] gap").status());
    }

    @ParameterizedTest
    @CsvSource({"CRITICAL,FATAL", "SEVERE,ERROR", "warning,WARN", "trace,TRACE", "debug,DEBUG", "INFORMATION,INFO"})
    void severityAliases(String text, Event.Level expected) {
        assertEquals(expected, Event.Level.parse(text));
    }

    @Test
    void boundedReaderDrainsLine() throws Exception {
        try (BoundedLineReader reader = new BoundedLineReader(new StringReader("x".repeat(100000) + "\nhi\r\nend"), 128)) {
            assertEquals(129, reader.readLine().length());
            assertEquals("hi", reader.readLine());
            assertEquals("end", reader.readLine());
            assertNull(reader.readLine());
        }
    }

    @Test
    void structuredInvalidNumbersAreNotMeasurements() {
        Event event = parser.parse("{\"timestamp\":\"2024-01-10T00:00:00Z\",\"level\":\"INFO\",\"message\":\"ok\",\"duration_ms\":-1,\"id\":42}").event();
        assertNull(event.durationMs());
        assertTrue(event.attributes().isEmpty());
    }

    @Test
    void structuredQueryExecutionTime() {
        Event event = parser.parse("{\"timestamp\":\"2024-01-10T00:00:00Z\",\"level\":\"WARN\",\"service\":\"database\",\"message\":\"Slow query detected\",\"execution_time_ms\":1834,\"rows_examined\":10000}").event();
        assertEquals(1834.0, event.durationMs());
        assertEquals(1, event.attributes().size());
    }
}
