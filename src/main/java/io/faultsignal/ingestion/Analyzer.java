package io.faultsignal.ingestion;

import io.faultsignal.config.Configuration;
import io.faultsignal.correlation.Correlator;
import io.faultsignal.detection.PatternDetector.Signal;
import io.faultsignal.detection.RollingDetector;
import io.faultsignal.detection.RuleDetector;
import io.faultsignal.model.Event;
import io.faultsignal.output.Report;
import io.faultsignal.parser.LogParser;
import io.faultsignal.parser.MixedLogParser;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class Analyzer {
    private final Configuration config;
    private final LogParser parser;
    private final RuleDetector rules;
    private final RollingDetector rolling;
    private final Correlator correlator;
    private final List<Pattern> ignores;
    private final boolean live;
    private final int idleSeconds;

    public Analyzer(Configuration config, Correlator.Sink sink) {
        this(config, sink, null, config.windows.groupingSeconds);
    }

    public Analyzer(Configuration config, Correlator.Sink sink, Correlator.LifecycleSink lifecycle, int idleSeconds) {
        if (idleSeconds < 1 || idleSeconds > 86400) {
            throw new IllegalArgumentException("Idle flush must be 1-86400 seconds");
        }
        this.config = config.validate();
        parser = new MixedLogParser(config);
        rules = new RuleDetector(config);
        rolling = new RollingDetector(config);
        correlator = new Correlator(config, sink, lifecycle);
        live = lifecycle != null;
        this.idleSeconds = idleSeconds;
        ignores = config.ignorePatterns.stream().map(Pattern::compile).toList();
    }

    public Report analyze(Reader source, PrintWriter diagnostics) throws IOException {
        long start = System.nanoTime();
        long total = 0;
        long parsed = 0;
        long ignored = 0;
        long healthy = 0;
        long malformed = 0;
        long unsupported = 0;
        long empty = 0;
        long oversized = 0;
        long errors = 0;
        long warnings = 0;
        long late = 0;
        long signals = 0;
        int diagnosticCount = 0;
        Instant first = null;
        Instant last = null;
        Map<String, Long> formats = new LinkedHashMap<>();
        Map<String, Long> levels = new LinkedHashMap<>();
        Map<String, Long> services = new LinkedHashMap<>();
        Map<String, Long> serviceErrors = new LinkedHashMap<>();
        Map<String, Long> serviceWarnings = new LinkedHashMap<>();
        Map<String, Long> serviceSignals = new LinkedHashMap<>();
        long sampledHeap = 0;
        long continuationLines = 0;
        long logicalRecords = 0;
        RecordAssembler assembler = new RecordAssembler(config.parsing);
        try (StreamLines reader = new StreamLines(source, config.parsing.maxLineLength, live)) {
            boolean ended = false;
            while (!ended) {
                StreamLines.Result input = reader.next();
                ended = input != null && input.eof();
                RecordAssembler.Record record = input == null || ended ? assembler.finish() : assembler.accept(input.line());
                if (record == null) {
                    if (input == null) {
                        correlator.expireIdle(System.nanoTime(), idleSeconds);
                    }
                    continue;
                }
                total += record.physicalLines();
                continuationLines += record.continuations();
                logicalRecords++;
                if (total % 1024 == 0) {
                    sampledHeap = Math.max(sampledHeap, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                }
                LogParser.ParseResult result = record.oversized()
                        ? new LogParser.ParseResult(null, LogParser.ParseResult.Status.OVERSIZED,
                                "Record exceeds length or continuation limit") : parser.parse(record.text());
                if (result.status() != LogParser.ParseResult.Status.PARSED) {
                    switch (result.status()) {
                        case EMPTY -> empty++;
                        case MALFORMED -> malformed++;
                        case UNSUPPORTED -> unsupported++;
                        case OVERSIZED -> oversized++;
                        default -> throw new IllegalStateException("Unexpected parse state");
                    }
                    if (diagnosticCount++ < config.parsing.maxDiagnostics) {
                        diagnostics.println("Record " + total + ": " + result.status() + " (" + result.diagnostic() + ")");
                    }
                    if (config.parsing.strictErrorLimit >= 0 && malformed + unsupported + oversized > config.parsing.strictErrorLimit) {
                        throw new IOException("Strict parsing error limit exceeded at record " + total);
                    }
                    continue;
                }
                parsed++;
                Event event = result.event();
                formats.merge(event.sourceFormat(), 1L, Long::sum);
                levels.merge(event.level().name(), 1L, Long::sum);
                String service = services.containsKey(event.service()) || services.size() < config.retention.maxServices
                        ? event.service() : "<other>";
                services.merge(service, 1L, Long::sum);
                if (event.level().error()) {
                    errors++;
                    serviceErrors.merge(service, 1L, Long::sum);
                }
                if (event.level() == Event.Level.WARN) {
                    warnings++;
                    serviceWarnings.merge(service, 1L, Long::sum);
                }
                if (first == null || event.timestamp().isBefore(first)) {
                    first = event.timestamp();
                }
                if (last == null || event.timestamp().isAfter(last)) {
                    last = event.timestamp();
                }
                correlator.advance(last.minusSeconds(config.windows.allowedLatenessSeconds));
                if (ignores.stream().anyMatch(pattern -> pattern.matcher(
                        event.level() + " [" + event.service() + "] " + event.message()).find())) {
                    ignored++;
                    continue;
                }
                if (event.timestamp().isBefore(last.minusSeconds(config.windows.allowedLatenessSeconds))) {
                    late++;
                    continue;
                }
                List<Signal> detected = new ArrayList<>(rules.detect(event));
                List<Signal> metricSignals = rolling.detect(event);
                // Generic errors remain eligible even before a statistical spike qualifies.
                if (detected.isEmpty() && event.level().error()
                        && metricSignals.stream().noneMatch(signal -> signal.pattern().equals("performance_degradation"))) {
                    detected.add(new Signal("repeated_error", null,
                            RuleDetector.fingerprint("repeated_error", event.service(), RuleDetector.normalize(event.message())),
                            "MEDIUM", config.thresholds.minOccurrences, false, false,
                            Map.of("timestamp", event.timestamp().toString(), "reason", "Repeated unmatched error"),
                            List.of("Inspect the error and associated service deployment.")));
                }
                detected.addAll(metricSignals);
                if (detected.isEmpty()) {
                    healthy++;
                } else {
                    signals++;
                    serviceSignals.merge(service, 1L, Long::sum);
                    correlator.accept(event, detected);
                }
                if (input == null) {
                    correlator.expireIdle(System.nanoTime(), idleSeconds);
                }
            }
        }
        correlator.finish();
        sampledHeap = Math.max(sampledHeap, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        double seconds = (System.nanoTime() - start) / 1_000_000_000.0;
        long poolPeak = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(pool -> pool.getType() == java.lang.management.MemoryType.HEAP)
                .mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
        Double reduction = signals == 0 ? null : 100 * (1 - (double) correlator.emitted() / signals);
        Double deduplication = correlator.groupedSignals() == 0 ? null
                : 100 * (1 - (double) correlator.emitted() / correlator.groupedSignals());
        diagnostics.flush();
        Map<String, Object> metrics = new LinkedHashMap<>(Map.of(
                "processing_time_ms", seconds * 1000, "records_per_second", total / seconds,
                "sampled_heap_used_bytes", sampledHeap, "heap_pool_peak_sum_bytes", poolPeak,
                "heap_max_bytes", Runtime.getRuntime().maxMemory(),
                "memory_method", "MXBean sampled heap and sum of pool peaks; not process RSS",
                "rolling_state_evictions", rolling.evictions(),
                "incident_capacity_flushes", correlator.capacityFlushes(),
                "incident_groups_merged", correlator.groupsMerged()));
        metrics.put("logical_records", logicalRecords);
        metrics.put("continuation_lines", continuationLines);
        return new Report(new Report.AnalysisPeriod(first, last),
                new Report.Statistics(total, parsed, ignored, healthy, malformed, unsupported, empty, oversized,
                        errors, warnings, late, signals, correlator.emitted(), correlator.groupedSignals(),
                        signals - correlator.groupedSignals(), reduction,
                        deduplication, Map.copyOf(formats), Map.copyOf(levels), Map.copyOf(services),
                        Map.copyOf(serviceErrors), Map.copyOf(serviceWarnings), Map.copyOf(serviceSignals)),
                Map.copyOf(metrics));
    }
}
