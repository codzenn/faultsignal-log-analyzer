package io.faultsignal.detection;

import io.faultsignal.config.Configuration;
import io.faultsignal.model.Event;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Fixed-width event-time buckets; historical windows never overlap current buckets. */
public final class RollingDetector implements PatternDetector {
    private final Configuration config;
    private final Map<String, TreeMap<Long, Bucket>> services = new LinkedHashMap<>();
    private final int width;
    private long evictions;

    private static final class Bucket {
        private long total;
        private long errors;
        private final List<Double> latency = new ArrayList<>();
    }

    public RollingDetector(Configuration config) {
        this.config = config;
        width = Math.max(1, (int) Math.ceil((config.windows.baselineSeconds + config.windows.detectionSeconds + 1.0)
                / config.retention.maxBucketsPerService));
    }

    @Override
    public List<Signal> detect(Event event) {
        if (!services.containsKey(event.service()) && services.size() >= config.retention.maxServices) {
            services.remove(services.keySet().iterator().next());
            evictions++;
        }
        TreeMap<Long, Bucket> buckets = services.computeIfAbsent(event.service(), key -> new TreeMap<>());
        long now = Math.floorDiv(event.timestamp().getEpochSecond(), width) * width;
        long cutoff = now - config.windows.detectionSeconds;
        long oldest = cutoff - config.windows.baselineSeconds;
        buckets.headMap(oldest, false).clear();
        Bucket bucket = buckets.computeIfAbsent(now, key -> new Bucket());
        bucket.total++;
        if (event.level().error()) {
            bucket.errors++;
        }
        if (event.durationMs() != null && bucket.latency.size() < config.retention.maxLatencySamplesPerBucket) {
            bucket.latency.add(event.durationMs());
        }
        while (buckets.size() > config.retention.maxBucketsPerService) {
            buckets.pollFirstEntry();
            evictions++;
        }
        long currentTotal = 0;
        long currentErrors = 0;
        long historicalTotal = 0;
        long historicalErrors = 0;
        List<Double> currentLatency = new ArrayList<>();
        List<Double> baselineLatency = new ArrayList<>();
        for (Map.Entry<Long, Bucket> entry : buckets.entrySet()) {
            Bucket value = entry.getValue();
            if (entry.getKey() > cutoff) {
                currentTotal += value.total;
                currentErrors += value.errors;
                currentLatency.addAll(value.latency);
            } else {
                historicalTotal += value.total;
                historicalErrors += value.errors;
                baselineLatency.addAll(value.latency);
            }
        }
        Configuration.Service service = config.service(event.service());
        double rate = currentTotal == 0 ? 0 : (double) currentErrors / currentTotal;
        double baseline = historicalTotal == 0 ? (service == null ? 0 : service.expectedErrorRate)
                : (double) historicalErrors / historicalTotal;
        List<Signal> signals = new ArrayList<>();
        if (event.level().error() && currentErrors >= config.thresholds.minOccurrences) {
            boolean relative = baseline > 0 && rate >= baseline * config.thresholds.errorRateMultiplier;
            boolean absolute = rate >= config.thresholds.absoluteErrorRate
                    || currentErrors >= config.thresholds.absoluteErrorCount;
            if (relative || absolute) {
                signals.add(new Signal("error_rate_spike", null, "error_rate_spike|" + event.service(),
                        service != null && service.critical ? "HIGH" : "MEDIUM", 1, false, false,
                        Map.of("observed_error_ratio", rate, "baseline_error_ratio", baseline,
                                "baseline_source", historicalTotal == 0 ? "configured_expected_rate" : "historical_logs",
                                "current_logs", currentTotal, "current_errors", currentErrors,
                                "historical_logs", historicalTotal, "window_seconds", config.windows.detectionSeconds,
                                "multiplier", config.thresholds.errorRateMultiplier,
                                "absolute_ratio_threshold", config.thresholds.absoluteErrorRate,
                                "trigger", relative && absolute ? "relative_and_absolute" : relative ? "relative" : "absolute"),
                        List.of("Inspect the service's error samples and recent deployments.")));
            }
        }
        if (event.durationMs() != null) {
            currentLatency.sort(Double::compareTo);
            baselineLatency.sort(Double::compareTo);
            double historicalMedian = percentile(baselineLatency, 0.5);
            double median = percentile(currentLatency, 0.5);
            double threshold = service != null && service.performanceMs != null
                    ? service.performanceMs : config.thresholds.performanceMs;
            boolean gradual = !baselineLatency.isEmpty() && median >= config.thresholds.minimumDegradationMs
                    && median >= historicalMedian * config.thresholds.latencyMultiplier;
            if (event.durationMs() >= threshold || gradual) {
                signals.addFirst(new Signal("performance_degradation", null, "performance_degradation|" + event.service(),
                        "MEDIUM", 1, false, false,
                        Map.of("duration_ms", event.durationMs(), "median_ms", median,
                                "p95_ms", percentile(currentLatency, 0.95), "p99_ms", percentile(currentLatency, 0.99),
                                "sample_count", currentLatency.size(), "baseline_median_ms", historicalMedian,
                                "baseline_sample_count", baselineLatency.size(), "threshold_ms", threshold,
                                "trigger", gradual ? "historical_degradation" : "absolute_latency"),
                        List.of("Review latency trends, slow queries, and upstream response times.")));
            }
        }
        return signals;
    }

    private static double percentile(List<Double> values, double fraction) {
        return values.isEmpty() ? 0 : values.get(Math.max(0, (int) Math.ceil(values.size() * fraction) - 1));
    }

    public long evictions() {
        return evictions;
    }

    public int retainedServices() {
        return services.size();
    }
}
