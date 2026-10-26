# FaultSignal

**From noisy logs to evidence-backed incidents.**

A Java 21 command-line log analyzer for distributed applications. FaultSignal recognizes mixed log formats, detects infrastructure and latency problems, and groups related observations into explainable incidents. It runs locally without a database, external API, or AI keys.

## Quick start

Prerequisites: a POSIX shell, `make`, `curl` and `tar`. `make setup` detects Java 21 or installs a checksum-verified Corretto JDK in user-local storage on macOS/Linux x64/arm64. Maven 3.9.11 is supplied through the Maven Wrapper. Initial setup needs network access; analysis does not.

```sh
make setup
make check
make demo
```

The build produces `target/faultsignal.jar`. `make check` runs compilation, Checkstyle, all tests, JaCoCo reporting and the **71% minimum line-coverage gate**, then packages the executable JAR. Current measured test/coverage figures are in [Analysis-Report.md](docs/Analysis-Report.md).

Java is now persistent, not dependent on `/tmp`. The Makefile and `./faultsignal` launcher discover `JAVA_HOME`, a compatible system JDK, or `${XDG_DATA_HOME:-$HOME/.local/share}/faultsignal/toolchains/jdk-21`. They do not edit shell profiles or vendor a JDK into the repository.

```sh
export JAVA_HOME="$(sh scripts/java-home.sh)"
export PATH="$JAVA_HOME/bin:$PATH"
make check
make demo
```

The exports above are only necessary for direct `java`/`./mvnw` commands. `make check`, `make run` and `./faultsignal` work without them.

## Features

- Per-line text, JSON and `[timestamp] production.ERROR:` recognition, even within one file.
- Streaming file/stdin ingestion; oversized-record safeguards and explicit parse statistics.
- Historical error-ratio baselines, absolute thresholds and service-specific expectations.
- Measured latency extraction, sampled median/p95/p99 and historical degradation.
- Compiled configurable patterns, explicit ignore rules and dependency graph validation.
- Fingerprint deduplication and dependency/timeline-aware cross-service correlation.
- Bounded fingerprint aliases, compatible group unions, and competing-cause scoring with explicit ambiguity/chronology checks.
- Timestamped root-cause evidence, qualified heuristic confidence and rule-specific actions.
- Severity-ordered console/JSON reports, bounded state and temporary disk alert spools.
- Flushed live JSONL incident lifecycles with bounded input backpressure and idle closure.
- Opt-in bounded multiline stacks/pretty JSON, streamed HTTP input and a loopback POST API.
- Validated Boolean alert conditions over incident measurements, patterns and qualified causes.
- Deterministic fixtures/generator, tested Docker image, Makefile and CI.

## CLI

```sh
# File and default configuration
./faultsignal analyze --file samples/large_test_logs.txt

# Machine-readable report to a file
./faultsignal analyze \
  --file samples/large_test_logs.txt --config config/application.yaml \
  --format json --output /tmp/faultsignal-report.json

# Stdin; JSON stdout remains clean, diagnostics go to stderr
cat examples/cascade-failure.log | ./faultsignal analyze --format json

# Sparse performance and explicit development-noise examples
./faultsignal analyze \
  --file examples/performance-degradation.log --config config/performance.yaml
./faultsignal analyze \
  --file examples/development-noise.log --config config/development.yaml

# Strict parsing fails on malformed, oversized or unsupported records
./faultsignal analyze --file application.log --strict
./faultsignal analyze --help
```

Batch reports finalize at EOF and completed alerts spool to disk in the meantime. `--live` instead flushes OPEN/UPDATED/MERGED/CLOSED incident messages as JSONL without completed-alert spools, so an unending stream delivers notifications without waiting for EOF.

```sh
tail -f application.log | ./faultsignal analyze --live --idle-flush-seconds 60
./faultsignal analyze --file examples/multiline.log --config config/extensions.yaml
./faultsignal analyze --url http://127.0.0.1:9000/logs --format json
./faultsignal serve --port 8080
curl -fsS --data-binary @examples/cascade-failure.log http://127.0.0.1:8080/analyze
```

See [Extensions.md](docs/Extensions.md) for continuation rules, Boolean grammar, lifecycle semantics, HTTP limits and reproducible examples.

Exit codes: `0` successful analysis, `2` invalid CLI/configuration, `1` IO failure or strict parsing rejection. Output may not overwrite the input/config, including existing filesystem aliases.

`make run FILE=/path/to/log CONFIG=config/application.yaml` and `make demo` use the measured small-memory launcher. Bare `java -jar` uses JVM defaults and may exceed the process-memory target.

## Supported formats

```text
2024-01-10 10:15:23.456 ERROR [api-gateway] RequestID:abc123 Connection timeout to payment-service
```

```json
{"timestamp":"2024-01-10T10:15:25Z","level":"ERROR","service":"payment-service","message":"Database connection pool exhausted","details":{"active_connections":100,"max_connections":100}}
```

```text
[2024-01-10 10:15:26] production.ERROR: Unhandled exception {"service":"order-service"}
```

Timezone-free timestamps use configurable UTC by default. JSON aliases include `time/@timestamp/ts`, `severity/log_level`, `service_name/app/logger`, `msg`, and `requestId/trace_id/correlation_id`. Unknown severity, bad dates, malformed JSON and missing mandatory fields are counted, not silently discarded. Application records without service metadata become `unknown`. Physical-line analysis remains the default; `--multiline` or `parsing.multiline: true` enables bounded stack/JSON assembly with physical and logical counts reported separately.

## Design

The pipeline is `bounded reader -> mixed parser -> immutable event -> rules/rolling metrics -> correlator -> alert spool -> report`.

Detection is independent from correlation, so several detector matches count as one eligible event. Length-prefixed grouping keys avoid delimiter/null collisions and preserve numbered resources. Incidents retain bounded aliases, so stronger later evidence can merge compatible pending groups exactly once. Independent resources remain separate; generic symptoms matching incompatible upstreams remain inconclusive.

Historical error windows do not include current-window records. Error rates use **error log count / all accepted nonignored, nonlate service log count**, not failed requests. Latency statistics use bounded samples rather than exact population quantiles. Root confidence is an uncalibrated evidence-strength score, not a probability.

Batch completed alerts spool to disk to keep heap use bounded independently of input length. This trades disk growth and EOF-only batch output for low process memory. Live mode uses a bounded 16-line queue and lifecycle output instead of disk spools. Small-heap/C1-only JVM settings trade long-running JIT throughput for low cold-process overhead.

See [Design.md](docs/Design.md) for window boundaries, root scoring, parser/error policy, cardinality limits, correlation trade-offs and a distinct production scaling path.

## Configuration

YAML properties are **camelCase** and invalid/unknown properties fail startup. Each file is a complete configuration, with omitted properties taking explicit defaults; files are not merged.

| Section | Key settings |
| --- | --- |
| `windows` | `baselineSeconds` 300, `detectionSeconds` 30, inactivity `groupingSeconds` 60, `allowedLatenessSeconds` 2 |
| `thresholds` | `errorRateMultiplier` 3, `absoluteErrorRate` 0.05, `absoluteErrorCount` 20, `minOccurrences` 3 |
| `thresholds` | `performanceMs` 1000, `latencyMultiplier` 2, `minimumDegradationMs` 400, `minimumConfidence` 0.65, `minimumCauseMargin` 0.10 |
| `retention` | `maxSamples` 3, `maxServices` 128, `maxActiveIncidents` 512 |
| `retention` | `maxBucketsPerService` 600, `maxLatencySamplesPerBucket` 16, `maxPatternsPerIncident` 32 |
| `retention` | `maxRootCandidates` 16, `maxFingerprintsPerIncident` 64 |
| `parsing` | `defaultTimezone` UTC, `maxLineLength` 65536 characters, `maxDiagnostics` 10, `strictErrorLimit` -1 (disabled) |
| `parsing` | `multiline` false, `maxContinuationLines` 64; length limit applies to the complete logical record |
| `services` | Unique `name`, `critical`, ratio `expectedErrorRate`, optional `performanceMs`, declared `dependencies` |
| `patterns` | Unique `name`, `regex`, `severity`, optional `target/targetGroup`, `targetExplicit`, `rootCauseWeight`, `thresholdMs`, `minOccurrences`, `dependencyFailure/rootCause`, `groupBy`, `actions` |
| `ignorePatterns` | Regexes evaluated against `LEVEL [service] message`; defaults exclude explicit DEBUG dev services and routine INFO health/metrics |
| `alertRules` | Optional pattern match plus `minAffectedServices`, Boolean `condition`, escalation `severity`, additional `actions` |

All rates are **ratios**, so `0.001` means `0.1%`. Dependency nodes must be declared, including external resources; cycles/self/duplicate dependencies fail validation. Regexes compile during startup validation/detector construction and are reused during analysis. Custom regexes are trusted configuration; arbitrary expensive regexes are not sandboxed.

Grouping keys: `service`, `target`, `message`, `requestId`. Default pattern examples cover database pool/connectivity, connection timeout, payment-provider/downstream failures, memory exhaustion, repeated exceptions, slow queries and unavailable upstreams. A latency-thresholded regex requires a successfully extracted duration.

The default pool target `database` and payment-provider name `payment-provider-api` are **configuration assumptions**, not universal facts. Specialize them for your application. Examples: [cascade](config/cascade.yaml), [performance](config/performance.yaml), [development](config/development.yaml).

## Output and noise methodology

The cascade demo produces one CRITICAL incident with six eligible signal events affecting `payment-service`, `api-gateway`, `web-app` and `order-service`. Its pool-exhaustion hypothesis references explicit failure time, dependency configuration and 100/100 structured pool saturation. This is fixture output, not a claim about the supplied file. See the [verified console demo](docs/Demo-Output.txt).

Console output now has aligned service/error/warning/signal columns, latency median/p95/p99, baseline/error-ratio measurements, candidate scores, representative samples and root-specific remediation. JSON has `analysis_period`, `statistics`, `metrics` and `alerts`, including ranked candidates and raw per-service counts.

```json
{
  "eligible_signal_events": 15000,
  "alerts_generated": 2,
  "signals_in_emitted_alerts": 15000,
  "signals_below_minimum": 0,
  "noise_reduction_percent": 99.98666666666666,
  "deduplication_only_reduction_percent": 99.98666666666666
}
```

These statistics were observed in the deterministic 100,000-record benchmark.

- Overall alert reduction: `100 x (1 - alerts / eligible signal events)`, including minimum-count suppression.
- Deduplication-only reduction: `100 x (1 - alerts / signal events represented in emitted alerts)`.
- Healthy/ignored records are excluded from both denominators; empty denominators yield null.

`estimated_failed_requests` is null because log records cannot establish that count. `unique_errors` means distinct detector pattern names, with an explicit cap flag, not distinct request failures.

## Verified benchmarks

Environment: Apple M5, 24 GiB RAM, macOS 27.0.1 arm64, Corretto OpenJDK 21.0.13. Three fresh JVMs per dataset, no timing assertions in CI. Values below use median analysis time/throughput and **maximum observed** heap/RSS. MB means 1,000,000 bytes.

| Input | Records | Analysis median | Throughput | Max sampled heap | Max process RSS | Alerts |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Original supplied file | 99,998 | 1.736s | 57,610/s | 11.61 MB | 98.55 MB | 434 |
| Deterministic generated fixture | 100,000 | 1.196s | 83,608/s | 7.35 MB | 92.90 MB | 2 |

Exact final time/throughput/heap/RSS figures are generated from the saved benchmark in [Analysis-Report.md](docs/Analysis-Report.md). The generated fixture achieved **99.9867%** deduplication-only reduction and contains independent database-cascade and slow-query incidents.

The baseline version produced 532 alerts, **88.44% overall reduction and 47.43% deduplication-only reduction**. The completed engine improves both measures; the current report gives exact counts and suppression separately. The supplied-file overall reduction now exceeds 90%, but that is not a claim of 90/95% pure deduplication. Its payment-provider cascade groups 40 errors into one HIGH incident (97.5% local reduction).

Launcher:

```sh
./faultsignal analyze --file samples/large_test_logs.txt
make benchmark
```

`make benchmark` generates temporary 100,000-record data and runs three cold JVMs for each dataset. `COUNT`/`RUNS` customize it; `JAVA_OPTS` overrides the measured launcher. `/usr/bin/time -l` on macOS or `-v` on Linux measures full-process peak RSS. In-report MXBean heap samples/pool peaks are **not RSS**; processing duration excludes JVM startup and final report rendering.

The initial 80m-heap/default-JIT experiment used only about 15 MB heap but 155-177 MB process RSS. Tuning JVM overhead was necessary; low heap alone is not evidence of meeting a process-memory limit. Results are environment-specific and the provided RSS is close to the threshold.

Full evidence: [Benchmark-Results.txt](docs/Benchmark-Results.txt), [Analysis-Report.md](docs/Analysis-Report.md), [all supplied-data alerts](docs/provided-analysis.json).

## Docker and CI

Docker uses a Java 21 Maven build stage that executes tests and coverage, then an Alpine JRE runtime with a non-root user and only application/config artifacts.

`make docker-build` packages a context without macOS extended attributes, Git history, local secrets or build outputs. It leaves source-file metadata and saved Docker credentials unchanged.

```sh
make docker-build
make docker-run
make docker-run-file FILE=samples/large_test_logs.txt CONFIG=config/application.yaml

# Mounted file and custom configuration
docker run --rm -v "$PWD/samples:/data:ro" -v "$PWD/config:/config:ro" \
  faultsignal:latest analyze --file /data/large_test_logs.txt --config /config/application.yaml

# Stdin
docker run --rm -i faultsignal:latest analyze --format json < examples/cascade-failure.log
```

The entrypoint is Java; pass `analyze` exactly as above. To persist output, mount a writable destination owned by the runtime user, or redirect JSON stdout on the host. Container tests and both mounted-file/stdin workflows were verified locally. macOS credential-helper access required an isolated temporary Docker configuration for public-image pulls; saved credentials were not changed.

Docker Desktop could not mount this protected Documents workspace on the supplied machine. The mounted-file/config workflow was verified with identical temporary copies instead:

```sh
mkdir -p /tmp/faultsignal-input
cp samples/large_test_logs.txt config/application.yaml /tmp/faultsignal-input/
docker run --rm -v /tmp/faultsignal-input:/data:ro faultsignal:latest \
  analyze --file /data/large_test_logs.txt --config /data/application.yaml --format json
```

Direct workspace volume mounts require granting Docker Desktop access to that folder. `make docker-run` uses stdin; `make docker-run-file` automatically stages read-only input and custom configuration in a temporary directory and cleans up afterward. Neither requires granting access to Documents. For isolated Docker CLI settings, the Makefile also accepts `DOCKER="docker --config /path/to/config"`.

The approved private repository is [codzenn/faultsignal-log-analyzer](https://github.com/codzenn/faultsignal-log-analyzer). GitHub Actions provisions Java 21, enforces tests/coverage/lint, analyzes the actual supplied dataset, uploads reports/JAR/coverage and validates Docker stdin. Remote execution evidence is tracked in [CI-Verification.md](docs/CI-Verification.md).

## Tests and limitations

Tests cover mixed formats, nested fields, malformed data, timestamps/DST, decimals/unit conversion, false duration IDs, baseline isolation/zero baseline, latency thresholds, gradual degradation, development exclusions, cascades, independent windows, uncertain causes, late events, sample bounds, stable IDs/capacity splits, JSON/console, CLI exit codes and deterministic 100,000-record ingestion.

The full supplied file is preserved unchanged in `samples/large_test_logs.txt`. The two pasted dataset attachments are identical smaller 9,998-line samples; the original PDF and full file were found in Downloads. [Requirements.md](docs/Requirements.md) maps acceptance criteria to implementation/tests.

Known limits: no calibrated probabilities, distributed state, Internet-facing authenticated API or arbitrary scripting. Boolean conditions support the documented grammar; multiline assembly follows explicit bounded continuation rules. Bounded first-N latency samples may overstate trends on heterogeneous `unknown` service logs. Missing service/target identity and synthetic measurements limit correlation. Configured state caps can cause counted evictions/splits; raising caps needs a larger heap and new measurements. Batch disk spooling grows with emitted alerts on unbounded streams; live mode avoids that spool growth. Redaction is best-effort, not a complete privacy guarantee.

Dependencies are pinned in `pom.xml`. For direct Maven commands, use `JAVA_HOME="$(sh scripts/java-home.sh)" ./mvnw dependency:tree` or `JAVA_HOME="$(sh scripts/java-home.sh)" ./mvnw -o verify`. The packaged CLI is offline-capable after setup.

The optional Node 20+ exporter `scripts/write-analysis-report.mjs` regenerates documentation from saved JSON, coverage and benchmark evidence without third-party packages. Node is not required for building, testing or analyzing logs.
