package io.faultsignal.parser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.faultsignal.config.Configuration;
import io.faultsignal.model.Event;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MixedLogParser implements LogParser {
    private static final Pattern TEXT = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})?)\\s+(\\w+)\\s+\\[([^]]+)]\\s*(.*)$",
            Pattern.DOTALL);
    private static final Pattern APPLICATION = Pattern.compile("^\\[([^]]+)]\\s+([\\w.-]+)\\.(\\w+):\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern REQUEST = Pattern.compile("^RequestID:([^\\s]+)\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern DURATION = Pattern.compile(
            "(?i)\\b(?:processed in|completed in|executed in|took|degraded to|timeout after|timeout to [\\w.-]+ after|time[:=])\\s+(\\d+(?:\\.\\d+)?)\\s*(ms|milliseconds|s|seconds|us|µs)\\b");
    private static final DateTimeFormatter LOCAL = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .toFormatter().withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final Map<String, Double> MEASUREMENTS = Map.of(
            "duration_ms", 1.0, "latency_ms", 1.0, "response_time_ms", 1.0, "execution_time_ms", 1.0,
            "duration_seconds", 1000.0, "duration_us", 0.001);
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final ZoneId zone;
    private final int maxLine;
    private final boolean multiline;

    public MixedLogParser(Configuration config) {
        zone = ZoneId.of(config.parsing.defaultTimezone);
        maxLine = config.parsing.maxLineLength;
        multiline = config.parsing.multiline;
    }

    @Override
    public ParseResult parse(String raw) {
        if (raw.length() > maxLine) {
            return failure(ParseResult.Status.OVERSIZED, "Record exceeds maxLineLength");
        }
        String line = raw.strip();
        if (line.isEmpty()) {
            return failure(ParseResult.Status.EMPTY, "Empty record");
        }
        try {
            if (line.startsWith("{")) {
                return success(json(mapper.readTree(line)));
            }
            Matcher text = TEXT.matcher(line);
            if (text.matches()) {
                String message = text.group(4);
                Matcher request = REQUEST.matcher(message);
                String requestId = null;
                if (request.matches()) {
                    requestId = request.group(1);
                    message = request.group(2);
                }
                return success(new Event(timestamp(text.group(1)), Event.Level.parse(text.group(2)),
                        bounded(text.group(3)), requestId, bounded(message), duration(message), Map.of(), "text"));
            }
            Matcher application = APPLICATION.matcher(line);
            if (application.matches()) {
                String message = application.group(4);
                String service = "unknown";
                String requestId = null;
                Map<String, Double> attributes = Map.of();
                Double duration = duration(message);
                int payload = message.indexOf('{');
                if (payload >= 0) {
                    int end = message.lastIndexOf('}');
                    String suffix = end < payload ? "" : message.substring(end + 1);
                    if (!suffix.isBlank() && !(multiline && suffix.startsWith("\n"))) {
                        throw new IllegalArgumentException("Trailing application payload content");
                    }
                    JsonNode details = mapper.readTree(message.substring(payload,
                            !multiline || end < payload ? message.length() : end + 1));
                    service = field(details, false, "service", "service_name", "app");
                    requestId = field(details, false, "request_id", "requestId", "trace_id");
                    attributes = numeric(details);
                    Double structured = structuredDuration(attributes);
                    if (structured != null) {
                        duration = structured;
                    }
                    if (service == null) {
                        service = "unknown";
                    }
                }
                return success(new Event(timestamp(application.group(1)), Event.Level.parse(application.group(3)),
                        bounded(service), requestId, bounded(message), duration, attributes, "application"));
            }
            return failure(line.startsWith("[") || line.matches("^\\d{4}-.*")
                    ? ParseResult.Status.MALFORMED : ParseResult.Status.UNSUPPORTED, "Unrecognized record structure");
        } catch (JsonProcessingException | IllegalArgumentException | java.time.DateTimeException ex) {
            return failure(ParseResult.Status.MALFORMED, ex.getClass().getSimpleName() + ": invalid fields or syntax");
        }
    }

    private Event json(JsonNode node) {
        String time = field(node, true, "timestamp", "time", "@timestamp", "ts");
        String level = field(node, true, "level", "severity", "log_level");
        String service = field(node, false, "service", "service_name", "app", "logger");
        String message = field(node, true, "message", "msg");
        Map<String, Double> attributes = numeric(node);
        Double measured = structuredDuration(attributes);
        return new Event(timestamp(time), Event.Level.parse(level), service == null ? "unknown" : bounded(service),
                field(node, false, "request_id", "requestId", "trace_id", "correlation_id"),
                bounded(message), measured == null ? duration(message) : measured, attributes, "json");
    }

    private static String field(JsonNode node, boolean required, String... names) {
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        if (required) {
            throw new IllegalArgumentException("Missing " + names[0]);
        }
        return null;
    }

    private static Map<String, Double> numeric(JsonNode node) {
        Map<String, Double> values = new LinkedHashMap<>();
        collect(node, values, 0);
        return Map.copyOf(values);
    }

    private static void collect(JsonNode node, Map<String, Double> values, int depth) {
        if (!node.isObject() || depth > 4) {
            return;
        }
        node.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if ((MEASUREMENTS.containsKey(key) || java.util.Set.of("active_connections", "max_connections",
                    "waiting_requests").contains(key)) && value.isNumber()
                    && Double.isFinite(value.doubleValue()) && value.doubleValue() >= 0) {
                values.putIfAbsent(key, value.doubleValue());
            } else if (value.isObject()) {
                collect(value, values, depth + 1);
            }
        });
    }

    private static Double structuredDuration(Map<String, Double> values) {
        for (String key : java.util.List.of("duration_ms", "latency_ms", "response_time_ms",
                "execution_time_ms", "duration_seconds", "duration_us")) {
            if (values.containsKey(key)) {
                double converted = values.get(key) * MEASUREMENTS.get(key);
                return Double.isFinite(converted) ? converted : null;
            }
        }
        return null;
    }

    public static Double duration(String message) {
        Matcher matcher = DURATION.matcher(message);
        if (!matcher.find()) {
            return null;
        }
        double value = Double.parseDouble(matcher.group(1));
        double factor = switch (matcher.group(2).toLowerCase(java.util.Locale.ROOT)) {
            case "s", "seconds" -> 1000;
            case "us", "µs" -> 0.001;
            default -> 1;
        };
        double converted = value * factor;
        return Double.isFinite(converted) ? converted : null;
    }

    private Instant timestamp(String value) {
        if (value.endsWith("Z") || value.matches(".*[+-]\\d{2}:\\d{2}$")) {
            return OffsetDateTime.parse(value.replace(' ', 'T')).toInstant();
        }
        LocalDateTime local = LocalDateTime.parse(value.replace('T', ' '), LOCAL);
        if (zone.getRules().getValidOffsets(local).size() != 1) {
            throw new IllegalArgumentException("Ambiguous or nonexistent local timestamp");
        }
        return local.atZone(zone).toInstant();
    }

    private static String bounded(String value) {
        return value.length() <= 2048 ? value : value.substring(0, 2048);
    }

    private static ParseResult success(Event event) {
        return new ParseResult(event, ParseResult.Status.PARSED, null);
    }

    private static ParseResult failure(ParseResult.Status status, String diagnostic) {
        return new ParseResult(null, status, diagnostic);
    }
}
