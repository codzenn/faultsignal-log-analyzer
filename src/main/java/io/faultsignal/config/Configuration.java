package io.faultsignal.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.faultsignal.detection.AlertCondition;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Error rates are ratios, not percentages. Unknown YAML properties are rejected. */
public final class Configuration {
    public Windows windows = new Windows();
    public Thresholds thresholds = new Thresholds();
    public Retention retention = new Retention();
    public Parsing parsing = new Parsing();
    public List<Service> services = new ArrayList<>();
    public List<Rule> patterns = new ArrayList<>();
    public List<String> ignorePatterns = new ArrayList<>();
    public List<AlertRule> alertRules = new ArrayList<>();

    public static final class Windows {
        public int baselineSeconds = 300;
        public int detectionSeconds = 30;
        public int groupingSeconds = 60;
        public int allowedLatenessSeconds = 2;
    }

    public static final class Thresholds {
        public double errorRateMultiplier = 3;
        public double absoluteErrorRate = 0.05;
        public int absoluteErrorCount = 20;
        public int minOccurrences = 3;
        public double performanceMs = 1000;
        public double latencyMultiplier = 2;
        public double minimumDegradationMs = 400;
        public double minimumConfidence = 0.65;
        public double minimumCauseMargin = 0.10;
    }

    public static final class Retention {
        public int maxSamples = 3;
        public int maxServices = 128;
        public int maxActiveIncidents = 512;
        public int maxBucketsPerService = 600;
        public int maxLatencySamplesPerBucket = 16;
        public int maxPatternsPerIncident = 32;
        public int maxRootCandidates = 16;
        public int maxFingerprintsPerIncident = 64;
    }

    public static final class Parsing {
        public String defaultTimezone = "UTC";
        public int maxLineLength = 65536;
        public int maxDiagnostics = 10;
        public int strictErrorLimit = -1;
        public boolean multiline;
        public int maxContinuationLines = 64;
    }

    public static final class Service {
        public String name;
        public boolean critical;
        public double expectedErrorRate = 0.001;
        public Double performanceMs;
        public List<String> dependencies = new ArrayList<>();
    }

    public static final class Rule {
        public String name;
        public String regex;
        public String severity = "HIGH";
        public String target;
        public int targetGroup;
        public double thresholdMs;
        public int minOccurrences = 3;
        public boolean dependencyFailure;
        public boolean rootCause;
        public double rootCauseWeight = 0.65;
        public boolean targetExplicit;
        public List<String> groupBy = List.of("service", "target", "message");
        public List<String> actions = new ArrayList<>();
    }

    public static final class AlertRule {
        public String name;
        public String pattern;
        public String condition;
        public int minAffectedServices = 1;
        public String severity = "CRITICAL";
        public List<String> actions = new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonIgnore
        public java.util.function.Predicate<AlertCondition.Context> compiledCondition;
    }

    public static Configuration load(Path path) throws IOException {
        Configuration config = new ObjectMapper(new YAMLFactory()).readValue(path.toFile(), Configuration.class);
        if (config == null) {
            throw new IllegalArgumentException("Configuration must be a YAML object");
        }
        config.validate();
        return config;
    }

    public Configuration validate() {
        require(windows != null && thresholds != null && retention != null && parsing != null,
                "Configuration sections cannot be null");
        require(services != null && patterns != null && ignorePatterns != null && alertRules != null,
                "Configuration lists cannot be null");
        require(windows.baselineSeconds > 0 && windows.detectionSeconds > 0 && windows.groupingSeconds > 0
                && windows.allowedLatenessSeconds >= 0, "Windows must be positive; lateness must be nonnegative");
        require(windows.baselineSeconds <= 86400 && windows.detectionSeconds <= 86400
                && windows.groupingSeconds <= 86400 && windows.allowedLatenessSeconds <= 3600,
                "Windows exceed supported retention horizon");
        require(finitePositive(thresholds.errorRateMultiplier) && finitePositive(thresholds.performanceMs)
                && finitePositive(thresholds.latencyMultiplier) && finitePositive(thresholds.minimumDegradationMs),
                "Multipliers and latency thresholds must be finite and positive");
        require(ratio(thresholds.absoluteErrorRate) && ratio(thresholds.minimumConfidence)
                && ratio(thresholds.minimumCauseMargin)
                && thresholds.absoluteErrorCount > 0 && thresholds.minOccurrences > 0,
                "Rates/confidence must be ratios [0,1]; counts must be positive");
        require(retention.maxSamples >= 0 && retention.maxSamples <= 100 && retention.maxServices > 0
                && retention.maxActiveIncidents > 0 && retention.maxBucketsPerService > 0
                && retention.maxLatencySamplesPerBucket > 0 && retention.maxPatternsPerIncident > 0
                && retention.maxRootCandidates > 0 && retention.maxRootCandidates <= 128
                && retention.maxFingerprintsPerIncident > 0,
                "Retention limits must be positive (sample limit may be zero, maximum 100)");
        require(parsing.maxLineLength >= 128 && parsing.maxDiagnostics >= 0 && parsing.strictErrorLimit >= -1
                && parsing.maxContinuationLines > 0 && parsing.maxContinuationLines <= 1024,
                "Invalid parsing limits");
        require(parsing.defaultTimezone != null, "defaultTimezone cannot be null");
        ZoneId.of(parsing.defaultTimezone);
        Set<String> names = new HashSet<>();
        for (Service service : services) {
            require(service != null && service.name != null && service.name.matches("[\\w.-]+")
                    && names.add(service.name), "Invalid or duplicate service name");
            require(ratio(service.expectedErrorRate), "Expected error rate must be a ratio [0,1]");
            require(service.performanceMs == null || finitePositive(service.performanceMs),
                    "Service latency threshold must be positive");
        }
        for (Service service : services) {
            require(service.dependencies != null, "Dependencies cannot be null");
            Set<String> unique = new HashSet<>();
            for (String dependency : service.dependencies) {
                require(names.contains(dependency) && !dependency.equals(service.name) && unique.add(dependency),
                        "Unknown, duplicate, or self dependency for " + service.name + ": " + dependency);
            }
            validateAcyclic(service.name, new HashSet<>());
        }
        Set<String> rules = new HashSet<>();
        for (Rule rule : patterns) {
            require(rule != null && rule.name != null && !rule.name.isBlank() && rules.add(rule.name),
                    "Pattern names must be nonempty and unique");
            require(rule.regex != null && !rule.regex.isBlank() && rule.severity != null,
                    "Pattern regex and severity are required");
            Pattern compiled = Pattern.compile(rule.regex, Pattern.CASE_INSENSITIVE);
            require(Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW").contains(rule.severity), "Invalid rule severity");
            require(rule.targetGroup >= 0 && rule.targetGroup <= compiled.matcher("").groupCount(),
                    "Invalid target capture group in " + rule.name);
            require(Double.isFinite(rule.thresholdMs) && rule.thresholdMs >= 0 && rule.minOccurrences > 0,
                    "Invalid rule threshold or minimum count");
            require(ratio(rule.rootCauseWeight), "Root cause weight must be a ratio [0,1]");
            require(rule.groupBy != null && !rule.groupBy.isEmpty()
                    && rule.groupBy.stream().allMatch(java.util.Objects::nonNull)
                    && Set.of("service", "target", "message", "requestId").containsAll(rule.groupBy),
                    "Unsupported grouping key in " + rule.name);
            require(rule.actions != null && rule.actions.stream().allMatch(java.util.Objects::nonNull)
                    && (rule.target == null || names.contains(rule.target)),
                    "Unknown rule target or null actions in " + rule.name);
        }
        for (String ignore : ignorePatterns) {
            require(ignore != null, "Ignore regex cannot be null");
            Pattern.compile(ignore);
        }
        Set<String> alertNames = new HashSet<>();
        Set<String> detectable = new HashSet<>(rules);
        detectable.addAll(List.of("repeated_error", "error_rate_spike", "performance_degradation"));
        for (AlertRule rule : alertRules) {
            require(rule != null && rule.name != null && !rule.name.isBlank() && rule.severity != null
                    && alertNames.add(rule.name)
                    && (rule.pattern == null ? rule.condition != null : rules.contains(rule.pattern))
                    && rule.minAffectedServices > 0 && rule.actions != null
                    && rule.actions.stream().allMatch(java.util.Objects::nonNull)
                    && Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW").contains(rule.severity),
                    "Invalid alert rule");
            rule.compiledCondition = rule.condition == null ? context -> true : AlertCondition.compile(rule.condition, detectable);
        }
        return this;
    }

    private void validateAcyclic(String name, Set<String> visiting) {
        require(visiting.add(name), "Dependency cycle involving " + name);
        for (String dependency : service(name).dependencies) {
            validateAcyclic(dependency, visiting);
        }
        visiting.remove(name);
    }

    public Service service(String name) {
        return services.stream().filter(s -> s.name.equals(name)).findFirst().orElse(null);
    }

    public boolean dependsOn(String origin, String target) {
        Service service = service(origin);
        return service != null && (service.dependencies.contains(target)
                || service.dependencies.stream().anyMatch(next -> dependsOn(next, target)));
    }

    private static boolean ratio(double value) {
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }

    private static boolean finitePositive(double value) {
        return Double.isFinite(value) && value > 0;
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }
}
