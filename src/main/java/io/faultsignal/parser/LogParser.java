package io.faultsignal.parser;

import io.faultsignal.model.Event;

public interface LogParser {
    ParseResult parse(String line);

    record ParseResult(Event event, Status status, String diagnostic) {
        public enum Status { PARSED, EMPTY, MALFORMED, UNSUPPORTED, OVERSIZED }
    }
}
