package io.faultsignal.model;

import java.time.Instant;
import java.util.Map;

public record Event(Instant timestamp, Level level, String service, String requestId,
                    String message, Double durationMs, Map<String, Double> attributes, String sourceFormat) {
    public enum Level {
        TRACE, DEBUG, INFO, WARN, ERROR, FATAL;

        public static Level parse(String value) {
            return switch (value.toUpperCase(java.util.Locale.ROOT)) {
                case "WARNING" -> WARN;
                case "CRITICAL", "EMERGENCY", "ALERT" -> FATAL;
                case "SEVERE", "ERR" -> ERROR;
                case "INFORMATION" -> INFO;
                default -> valueOf(value.toUpperCase(java.util.Locale.ROOT));
            };
        }

        public boolean error() {
            return this == ERROR || this == FATAL;
        }
    }
}
