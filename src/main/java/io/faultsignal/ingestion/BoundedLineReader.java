package io.faultsignal.ingestion;

import java.io.IOException;
import java.io.Reader;

/** Oversized lines are drained, retaining only limit+1 characters to signal rejection. */
public final class BoundedLineReader implements AutoCloseable {
    private final Reader reader;
    private final int limit;
    private final char[] buffer = new char[8192];
    private int position;
    private int length;

    public BoundedLineReader(Reader reader, int limit) {
        this.reader = reader;
        this.limit = limit;
    }

    public String readLine() throws IOException {
        StringBuilder line = new StringBuilder(Math.min(limit, 256));
        boolean seen = false;
        int value;
        while ((value = next()) >= 0) {
            seen = true;
            if (value == '\n') {
                break;
            }
            if (line.length() <= limit) {
                line.append((char) value);
            }
        }
        if (!seen) {
            return null;
        }
        if (line.length() <= limit && !line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
            line.setLength(line.length() - 1);
        }
        return line.toString();
    }

    private int next() throws IOException {
        if (length < 0) {
            return -1;
        }
        if (position == length) {
            length = reader.read(buffer);
            position = 0;
            if (length < 0) {
                return -1;
            }
        }
        return buffer[position++];
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }
}
