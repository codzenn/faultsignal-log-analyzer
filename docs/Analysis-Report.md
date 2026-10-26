# Supplied Dataset Analysis

Generated from the implemented analyzer's actual JSON output and six cold-JVM benchmark runs. This report is not the assignment's illustrative 847-error scenario.

## Reproduction

```sh
make check
./faultsignal analyze --file samples/large_test_logs.txt --config config/application.yaml --format json --output docs/provided-analysis.json
make benchmark
# Optional Node 20+ documentation export, using saved raw benchmark results:
node scripts/write-analysis-report.mjs
```

The original PDF and full file were found in Downloads. The two pasted dataset attachments were identical smaller 9,998-record files. The unchanged full dataset has **99,998 records**, 11,958,828 bytes, SHA-256 `61350c7a68ec962c351bbbb321b394b4875489a5153bc16be0ca87daf3e39511`.

## Data Profile

Period: **2025-10-07T14:08:01Z to 2025-10-07T20:34:04.324Z**. The file spans hours, not one five-minute outage.

| Record category | Count |
| --- | ---: |
| Parsed | 99,998 |
| Ignored | 13,406 |
| Routine/non-signal | 81,989 |
| Eligible signals | 4,603 |
| Malformed | 0 |
| Unsupported | 0 |
| Empty | 0 |
| Oversized | 0 |
| Late | 0 |

| Format | Count |
| --- | ---: |
| application | 27,337 |
| json | 30,241 |
| text | 42,420 |

| Raw severity before exclusions | Count |
| --- | ---: |
| DEBUG | 2,793 |
| ERROR | 3,251 |
| INFO | 90,768 |
| WARN | 3,186 |

| Service | Count |
| --- | ---: |
| analytics-service | 6,954 |
| api-gateway | 6,982 |
| auth-service | 6,958 |
| database | 46 |
| debug-console | 662 |
| dev-server | 686 |
| inventory-service | 6,971 |
| localhost | 748 |
| notification-service | 6,962 |
| order-service | 6,933 |
| payment-provider | 1 |
| payment-service | 6,966 |
| recommendation-service | 6,969 |
| search-service | 7,004 |
| test-runner | 697 |
| unknown | 27,337 |
| user-service | 7,122 |

Application-format records lacking service identity normalize to `unknown`; no controller-to-service identity is invented. The JSON also contains raw per-service error/warning counts and accepted signal counts.

## Incidents

**434 alerts**, 61 multi-service groups, and **400 inconclusive hypotheses**.

| Alert severity | Count |
| --- | ---: |
| CRITICAL | 250 |
| HIGH | 35 |
| MEDIUM | 149 |

| Primary displayed pattern (not total detector matches) | Count |
| --- | ---: |
| database pool exhaustion | 209 |
| connection timeout | 31 |
| database connection failure | 20 |
| upstream failure | 14 |
| repeated exception | 6 |
| performance degradation | 117 |
| payment provider failure | 1 |
| slow database query | 31 |
| repeated error | 5 |

Every incident's samples, candidate scores, observations, actions and timelines are in [provided-analysis.json](provided-analysis.json). Candidates compete by configured evidence weight, graph/target support, subsequent dependent evidence and measured pool saturation. Earlier dependent symptoms, unverified resources, close scores or capped evidence prevent automatic classification.

## Representative Evidence

### payment provider failure: payment-service, order-service, api-gateway

- ID: `ALR-12452a1ab89b323701462692`; severity: **HIGH**.
- Timeline: **2025-10-07T17:39:47.358Z to 2025-10-07T17:40:18.107Z**, 30.749s.
- Impact: 40 eligible events, 40 ERROR/FATAL logs, services payment-service, order-service, api-gateway.
- Hypothesis: **payment provider failure in payment-provider-api**; leading evidence score **0.95**, not a probability.
- Evidence: Explicit payment_provider_failure in [payment-service] at 2025-10-07T17:39:47.358Z; 10 observations through 2025-10-07T17:40:05.406Z Configured dependency/direct resource identity supports payment-provider-api Later linked dependents [order-service, api-gateway]; reporting origins [payment-service]
- Actions: Verify payment-provider availability and response errors; review circuit-breaker and retry budgets. Inspect the service's error samples and recent deployments. Inspect payment-service and its upstream dependencies. Inspect configured upstream services and recent dependency failures.

```text
2025-10-07T17:39:47.358Z ERROR [payment-service] Payment provider unavailable: connection refused
2025-10-07T17:40:06.534Z ERROR [order-service] Cannot process order: payment service unavailable
2025-10-07T17:40:06.611Z ERROR [api-gateway] Order processing failed: downstream service error
```

### database pool exhaustion: search-service

- ID: `ALR-8c23b6e3f79548ea4ac6b647`; severity: **CRITICAL**.
- Timeline: **2025-10-07T14:56:44.760916Z to 2025-10-07T14:57:08.462Z**, 23.701s.
- Impact: 2 eligible events, 0 ERROR/FATAL logs, services search-service.
- Hypothesis: **Unknown / inconclusive**; leading evidence score **0.55**, not a probability.
- Evidence: Explicit database_pool_exhaustion in [search-service] at 2025-10-07T14:56:44.760916Z; 2 observations through 2025-10-07T14:57:08.462Z Configured resource database is unverified for [search-service] Evidence score is below minimumConfidence 0.65 Some symptoms match incompatible upstream resources; a unique incident cause is unresolved.
- Actions: Inspect active/max pool connections and waiting requests. Investigate connection leaks before changing pool limits.

```text
2025-10-07T14:56:44.760916Z WARN [search-service] Too many connections
2025-10-07T14:57:08.462Z WARN [search-service] Too many connections
```

### database connection failure: user-service, inventory-service, order-service, auth-service, api-gateway

- ID: `ALR-50d2fba5ac3320db8ec0ea5b`; severity: **CRITICAL**.
- Timeline: **2025-10-07T14:59:52.448916Z to 2025-10-07T15:01:51.383Z**, 118.934s.
- Impact: 12 eligible events, 6 ERROR/FATAL logs, services user-service, inventory-service, order-service, auth-service, api-gateway.
- Hypothesis: **Unknown / inconclusive**; leading evidence score **0.75**, not a probability.
- Evidence: Explicit database_pool_exhaustion in [order-service, auth-service] at 2025-10-07T15:00:27.337916Z; 5 observations through 2025-10-07T15:01:21.372Z Configured dependency/direct resource identity supports database Related failure in inventory-service at 2025-10-07T15:00:20.857916Z precedes candidate at 2025-10-07T15:00:27.337916Z Later linked dependents [order-service, api-gateway]; reporting origins [order-service, auth-service] Competing causes differ by less than the configured score margin 0.1; no unique explanation established. The leading cause was observed after related dependent failures; chronology is inconclusive.
- Actions: Verify database availability, credentials, network access, and connection limits. Inspect configured upstream services and recent dependency failures. Inspect active/max pool connections and waiting requests. Investigate connection leaks before changing pool limits. Inspect the service's error samples and recent deployments. Verify target availability and network connectivity; review timeout and retry budgets. Review connection-handling changes and downstream retry amplification.

```text
2025-10-07T14:59:52.448916Z ERROR [user-service] Database connection failed: resource_42
2025-10-07T15:00:27.337916Z WARN [order-service] Too many connections
2025-10-07T15:01:00.913916Z ERROR [auth-service] Too many connections
```

### slow database query: auth-service

- ID: `ALR-0693569da7654edbced65e6e`; severity: **MEDIUM**.
- Timeline: **2025-10-07T14:55:22.486Z to 2025-10-07T14:55:22.486Z**, 0s.
- Impact: 1 eligible events, 0 ERROR/FATAL logs, services auth-service.
- Hypothesis: **Unknown / inconclusive**; leading evidence score **0.00**, not a probability.
- Evidence: No root-capable observation; symptoms first seen at 2025-10-07T14:55:22.486Z
- Actions: Inspect query plans, lock contention, and database load. Review latency trends, slow queries, and upstream response times.

```text
2025-10-07T14:55:22.486Z WARN [auth-service] Query timeout after 4846ms
```

### performance degradation: payment-service

- ID: `ALR-06e890f02fffeeaead8b0127`; severity: **HIGH**.
- Timeline: **2025-10-07T15:12:24.143916Z to 2025-10-07T15:12:24.143916Z**, 0s.
- Impact: 1 eligible events, 1 ERROR/FATAL logs, services payment-service.
- Hypothesis: **Unknown / inconclusive**; leading evidence score **0.00**, not a probability.
- Evidence: No root-capable observation; symptoms first seen at 2025-10-07T15:12:24.143916Z
- Actions: Review latency trends, slow queries, and upstream response times. Inspect the service's error samples and recent deployments.

```text
2025-10-07T15:12:24.143916Z ERROR [payment-service] Request took 4125ms to complete
```

### repeated error: order-service

- ID: `ALR-4da0822085602470fb41d0b8`; severity: **MEDIUM**.
- Timeline: **2025-10-07T15:05:54.370916Z to 2025-10-07T15:07:09.477916Z**, 75.107s.
- Impact: 3 eligible events, 3 ERROR/FATAL logs, services order-service.
- Hypothesis: **Unknown / inconclusive**; leading evidence score **0.00**, not a probability.
- Evidence: No root-capable observation; symptoms first seen at 2025-10-07T15:05:54.370916Z
- Actions: Inspect the error and associated service deployment.

```text
2025-10-07T15:05:54.370916Z ERROR [order-service] Invalid request format
2025-10-07T15:06:53.500916Z ERROR [order-service] Invalid request format
2025-10-07T15:07:09.477916Z ERROR [order-service] Invalid request format
```

## Reduction Accounting

- Eligible signal events: **4,603**.
- Events represented in emitted incidents: **1,635**.
- Below-minimum signals: **2,968**, not successfully grouped events.
- Emitted notifications: **434**.
- Duplicates removed within emitted groups: **1,201**.

Overall alert reduction: `100 x (1 - 434/4603) = 90.5714%`.

Deduplication-only reduction: `100 x (1 - 434/1635) = 73.4557%`.

Healthy/ignored records do not inflate either denominator. Overall reduction includes minimum-count suppression, which remains separately disclosed. Previously the same supplied file produced 532 alerts, 88.44% overall reduction and 47.43% deduplication-only reduction. The improved engine retains bounded aliases, merges compatible groups when stronger evidence arrives, and does not force unrelated resource failures into one incident.

## Verified Performance

Environment recorded with the benchmark:

```text
openjdk version "21.0.13" 2026-10-20 LTS
OpenJDK Runtime Environment Corretto-21.0.13.0.10 (build 21.0.13+10-LTS)
OpenJDK 64-Bit Server VM Corretto-21.0.13.0.10 (build 21.0.13+10-LTS, mixed mode, sharing)
Darwin arm64
JVM options: -Xms4m -Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=16m -Xss256k
```

Raw evidence is in [Benchmark-Results.txt](Benchmark-Results.txt). MB is decimal. Values below are median analysis time/throughput and maximum observed sampled heap/process RSS across three fresh JVMs per input.

| Input | Records | Analysis median | Throughput | Max sampled heap | Max process RSS | Alerts |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Supplied | 99,998 | 1.736s | 57,610/s | 11.61 MB | 98.55 MB | 434 |
| Generated | 100,000 | 1.196s | 83,608/s | 7.35 MB | 92.90 MB | 2 |

MXBean heap is not OS process RSS. External OS time covers the full CLI, while internal processing time excludes startup/configuration and final rendering. These are local measurements, not portable guarantees or flaky CI timing assertions.

## Acceptance and Limits

- **130 passing test invocations; 96.20% line coverage** (1393 covered / 1448 executable lines).
- Four assignment scenarios are tested separately. Generated high volume has 100,000 records, 2 independent incidents and 99.9867% reduction.
- Missing service/target identity limits correlation. Numeric/ID-shaped targets and durations are not inferred.
- First-N bounded latency sampling can overstate trends for heterogeneous `unknown` workloads. Latency alerts are observations, not proof of an upstream mechanism.
- Explicit pool/provider target mappings remain customer configuration assumptions; unverified mappings are now inconclusive.
- Confidence is an uncalibrated leading-candidate score. An inconclusive result can retain a high score when equally strong alternatives or contradictory context exist.
- The complete supplied file is not guaranteed 90/95% deduplication-only reduction; sparse independent failures remain independently actionable. The generated high-volume 95% requirement is evaluated separately.
- Optional extensions are implemented and tested: bounded multiline stack/JSON assembly, HTTP download/local POST ingestion, validated Boolean alert conditions and live JSONL incident lifecycles. Batch reports finalize at EOF; live notifications do not require EOF. See [Extensions.md](Extensions.md).
- No failed-request estimate, absent pool measurement, benchmark number or assignment illustration is presented as an observed supplied-file fact.
