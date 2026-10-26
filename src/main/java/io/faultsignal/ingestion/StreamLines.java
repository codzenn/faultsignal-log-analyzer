package io.faultsignal.ingestion;

import java.io.IOException;
import java.io.Reader;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A bounded live-input queue lets the owner thread expire idle incidents safely. */
final class StreamLines implements AutoCloseable {
    record Result(String line, IOException failure, boolean eof) { }

    private final BoundedLineReader reader;
    private final ArrayBlockingQueue<Result> queue;
    private final Thread worker;

    StreamLines(Reader source, int maximum, boolean live) {
        reader = new BoundedLineReader(source, maximum);
        queue = live ? new ArrayBlockingQueue<>(16) : null;
        worker = live ? Thread.ofVirtual().name("faultsignal-input").start(this::produce) : null;
    }

    private void produce() {
        try (reader) {
            String line;
            while ((line = reader.readLine()) != null) {
                queue.put(new Result(line, null, false));
            }
            queue.put(new Result(null, null, true));
        } catch (IOException ex) {
            offerFailure(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void offerFailure(IOException failure) {
        try {
            queue.put(new Result(null, failure, false));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    Result next() throws IOException {
        if (queue == null) {
            String line = reader.readLine();
            return new Result(line, null, line == null);
        }
        try {
            Result result = queue.poll(1, TimeUnit.SECONDS);
            if (result != null && result.failure() != null) {
                throw result.failure();
            }
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Live input interrupted", ex);
        }
    }

    @Override
    public void close() throws IOException {
        if (worker == null) {
            reader.close();
        } else {
            worker.interrupt();
        }
    }
}
