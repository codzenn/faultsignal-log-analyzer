package io.faultsignal.ingestion;

import io.faultsignal.config.Configuration;
import java.util.regex.Pattern;

/** Holds at most one bounded record; non-continuations always start a separate record. */
public final class RecordAssembler {
    public record Record(String text, long physicalLines, long continuations, boolean oversized) { }

    private static final Pattern HEADER = Pattern.compile(
            "^(?:\\d{4}-\\d{2}-\\d{2}[ T]|\\[\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern TIME_FIELD = Pattern.compile("\"(?:timestamp|time|@timestamp|ts)\"\\s*:");
    private final Configuration.Parsing config;
    private StringBuilder pending;
    private long lines;
    private boolean oversized;
    private boolean application;
    private boolean json;
    private int braces;
    private boolean quoted;
    private boolean escaped;

    public RecordAssembler(Configuration.Parsing config) {
        this.config = config;
    }

    public Record accept(String line) {
        if (!config.multiline) {
            return new Record(line, 1, 0, line.length() > config.maxLineLength);
        }
        Record ready = null;
        if (pending != null && !continuation(line)) {
            ready = finish();
        }
        if (pending == null) {
            pending = new StringBuilder();
            application = line.startsWith("[");
            json = line.stripLeading().startsWith("{");
        } else {
            append("\n");
        }
        lines++;
        oversized |= lines > config.maxContinuationLines + 1L;
        append(line);
        if (json) {
            balance(line);
        }
        return ready;
    }

    private boolean continuation(String line) {
        String stripped = line.stripLeading();
        if (json && braces > 0) {
            return !HEADER.matcher(stripped).find();
        }
        if (HEADER.matcher(stripped).find()) {
            return false;
        }
        if (stripped.startsWith("{")) {
            return application && !stripped.equals("{") && !TIME_FIELD.matcher(stripped).find();
        }
        return !line.isBlank() && (Character.isWhitespace(line.charAt(0))
                || stripped.startsWith("Caused by:") || stripped.startsWith("Suppressed:")
                || stripped.startsWith("at ") || stripped.matches("\\.\\.\\. \\d+ more"));
    }

    private void append(String value) {
        int available = config.maxLineLength + 1 - pending.length();
        if (available > 0) {
            pending.append(value, 0, Math.min(value.length(), available));
        }
        oversized |= value.length() > available;
    }

    private void balance(String line) {
        for (int i = 0; i < line.length(); i++) {
            char value = line.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (quoted && value == '\\') {
                escaped = true;
            } else if (value == '"') {
                quoted = !quoted;
            } else if (!quoted && (value == '{' || value == '[')) {
                braces++;
            } else if (!quoted && (value == '}' || value == ']')) {
                braces--;
            }
        }
    }

    public Record finish() {
        if (pending == null) {
            return null;
        }
        Record result = new Record(pending.toString(), lines, lines - 1, oversized);
        pending = null;
        lines = 0;
        oversized = false;
        braces = 0;
        quoted = false;
        escaped = false;
        return result;
    }
}
