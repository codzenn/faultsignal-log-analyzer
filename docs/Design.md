# FaultSignal Design

## Scope and decisions

FaultSignal is a single-process Java 21, Maven CLI. It deliberately uses deterministic rules, explicit dependency configuration, and bounded statistics rather than an LLM, database, broker, or application framework. All analysis is local after Maven dependencies are installed. JSON/YAML use Jackson; Picocli handles CLI validation.

The assignment's cascade example requires more than message deduplication. The design therefore separates detection from correlation: a log can match several detectors, but contributes at most **one eligible signal event and one incident occurrence**. An unmatched error is still eligible, with a minimum-count rule. Healthy INFO logs never inflate the alert-reduction denominator. Slow INFO operations are eligible because of their measured latency.

## Pipeline and modules

1. `cli.Main`: loads configuration, handles exit codes, opens file/stdin, and manages temporary alert spools.
2. `ingestion.BoundedLineReader`: incremental UTF-8 character ingestion; drains oversized lines with only `maxLineLength + 1` characters retained.
3. `parser.MixedLogParser`: chooses JSON, standard text, or application parser per line, using compiled recognizers.
4. `model.Event`: immutable timestamp, severity, service, request ID, message, duration in milliseconds, whitelisted numerical attributes, and source format.
5. `detection.RuleDetector`: compiled configured regexes produce pattern evidence, grouping keys, targets, and remediation.
6. `detection.RollingDetector`: bounded service statistics produce error-spike and latency evidence.
7. `correlation.Correlator`: fingerprint matching and causal checks aggregate incidents; completed groups become immutable `Alert` records.
8. `output.AnalysisRunner` / `ReportWriter`: batch severity-partitioned disk spools and console/JSON output, or immediately flushed JSONL lifecycle messages.
9. `ingestion.RecordAssembler` / `StreamLines`: optional bounded multiline assembly and a 16-line live input queue, with single-owner inactivity expiration.
10. `cli.HttpApi` / `ingestion.HttpInput`: loopback bounded POST ingestion and streamed HTTP(S) downloads, using only Java's standard library.

`LogParser`, `PatternDetector`, `AlertFormatter`, and the checked-IO alert sink provide small extension points. Constructors supply dependencies. No global mutable analyzer state is shared between runs.

## Parsing policy

Standard records support space or `T` date/time separators, optional fractional seconds and timezone offsets, bracketed service names, and optional `RequestID:` prefixes. Structured records support common field aliases; numeric timestamp epochs are intentionally unsupported because their units are ambiguous.

Application records such as `[timestamp] production.ERROR: message` cannot identify their service from the environment name. They normalize to `unknown` unless an inline JSON payload identifies the service. This avoids inventing an `order-service` from a controller name.

Local timestamps use the configured IANA timezone (UTC by default). Offset-bearing timestamps retain their actual instant. Ambiguous/nonexistent DST local times and invalid dates are malformed. Unknown levels are malformed; documented aliases normalize to the severity enum. Physical-line analysis is the default. Opt-in multiline assembly attaches explicit stack continuations and single-line application JSON payloads, and supports balanced pretty JSON events. The complete record and continuation count are bounded; overflow drains input and marks the logical record oversized. See `Extensions.md` for exact boundaries. Stray stack lines stay unsupported.

Numerical attributes are explicitly whitelisted: duration/latency fields and connection-pool measurements. Nested objects are searched to depth four. Numeric IDs are not measurements. Structured durations take precedence over message durations; duration units convert to milliseconds. Message extraction requires a recognized phrase followed directly by an unsigned numerical measurement and units. `ord_63438ms`, negative values, missing units, and arbitrary `user 123ms` do not qualify.

Canonical service/message strings are capped at 2,048 characters to bound retained data. Samples contain normalized timestamp, level, service and a bounded message rather than the raw record. Password/token/secret/API-key values and emails receive best-effort redaction. This is not a complete PII scrubber; production deployments should supply sanitized inputs.

## Historical windows and latency

The detector uses event-time buckets. Bucket width is:

`max(1, ceil((baselineSeconds + detectionSeconds + 1) / maxBucketsPerService))`.

For a bucket timestamp `t`, current buckets are `(t - detectionSeconds, t]`; baseline buckets are `[t - detectionSeconds - baselineSeconds, t - detectionSeconds]`. These sets do not overlap. Low retention settings increase bucket width and reduce temporal precision. Evidence reports nominal window duration; actual boundaries are bucket-aligned.

The error ratio is **ERROR/FATAL log records divided by all nonignored, nonlate parsed records for that service**. It is not a failed-request ratio. If historical logs are available, their ratio is the baseline; otherwise, the configured service expected ratio is used (zero for an unconfigured service).

On an error event, after the minimum error count, a trigger fires when:

- baseline > 0 and current ratio >= baseline x multiplier; or
- current ratio >= absolute ratio threshold; or
- current error count >= absolute count threshold.

Zero baselines never cause division by zero or an automatic infinite-ratio trigger. Alert evidence distinguishes relative, absolute, and combined triggers, with supporting counts. Generic errors keep their normalized-message fingerprint when a spike becomes additional evidence, preserving their early occurrences.

For latency, each bucket retains the first configurable number of valid measurements. Current and historical bounded samples produce nearest-rank median/p95/p99. These are **sample percentiles**, not exact population quantiles; first-N sampling may bias bursty traffic. A single measured duration above the service/global threshold qualifies. Gradual degradation qualifies when the current sampled median exceeds the configured minimum degradation floor and the historical median multiplied by the configured latency multiplier. This catches the assignment's 567ms warning before its 1000ms timeout. Sparse data is explainable but less reliable than dense traffic; sample counts are exposed.

## Fingerprints and correlation

Configured `groupBy` keys may include service, target, normalized message, or request ID. Request-ID grouping is an explicit choice that can reduce deduplication. Length-prefixed components distinguish delimiters and null values. Default fingerprints normalize common request/order/user/product/key identifiers, UUIDs, and standalone numerical literals while preserving numbered resource names such as `shard-1`.

Incidents expire after **inactivity**, not a fixed calendar interval: the grouping window is the maximum permitted gap between observations. Continued errors can extend an incident across several minutes. A fingerprint duplicate within the gap joins its existing group.

Incidents retain bounded fingerprint aliases. Compatible pending groups can merge when stronger evidence arrives, counting each event once; `incident_groups_merged` reports unions. Earlier root observations arriving within allowed lateness can join pending later symptom groups.

Cross-service correlation additionally requires:

- a configured root-capable failure already observed;
- a later dependency-failure observation;
- an explicit target pointing at the failing origin, or a configured transitive dependency;
- a compatible target resource and detection-window proximity.

After a dependent has joined a failure chain, continuing nearby observations can extend that chain past its original root timestamp. A newly affected dependent still requires recent explicit root evidence. Repeated explicit failures of the same pattern/resource may merge only when **both originating services have configured dependencies on that resource**, and chronology/window checks pass.

Numeric and synthetic ID-shaped connection targets are unavailable, not invented service names; explicitly configured service names take precedence over these heuristics. Unknown targets can form local repeated-pattern groups, but cannot establish an explicit service link. An explicit `Failed to connect to user-service` observation can establish that link even when `user-service` is absent from the configuration. Generic symptoms matching incompatible upstream resources remain separate and inconclusive.

Unrelated memory errors, different targets, incompatible dependencies, and expired windows remain separate. Capacity overflow flushes a group rather than silently growing memory; the report counts these flushes. This can split incidents or suppress partial groups below their minimum, and is a disclosed correctness trade-off.

Alert IDs use 96 bits of SHA-256 over the fingerprint, immutable creation-event timestamp and deterministic group-creation ordinal. Identical input/config/order yields identical IDs; the ordinal prevents IDs colliding when capacity splits otherwise identical groups. An earlier observation can change the first-occurrence timeline without changing an already published live ID. IDs are not invariant under insertion/reordering of unrelated input.

## Root-cause evidence

Confidence is an **uncalibrated heuristic**, not a probability:

| Evidence | Contribution |
| --- | ---: |
| Configured root-capable rule weight | default 0.65 |
| Configured dependency or direct resource identity | +0.10 |
| Later linked dependents or multiple reporting origins | +0.15 |
| Structured active connections >= positive maximum | +0.05 |
| Unverified mapped resource | -0.20 |
| Related dependent failure predates candidate | -0.25 |

`RootCauseEngine` ranks bounded competing pattern/resource candidates. Scores are clamped to 0-0.95. Classification requires `minimumConfidence`, confirmed resource identity, a lead of at least `minimumCauseMargin` over alternatives, no contradictory chronology and no capped candidate/symptom evidence. Otherwise the cause is `Unknown / inconclusive`, while rankings and observations remain visible. A regex matching a symptom alone does not establish a cause. No failed-request count is inferred from log counts; it remains null.

Rule-provided targets are **configuration assumptions**. In particular, the default config maps pool exhaustion to `database`; the logs alone may not prove which pool exhausted. Users should specialize that mapping for HTTP or other pools. Root hypotheses describe plausible explanations, not causal proof. Arrival-order correction is allowed only for pending groups within retention windows; a root timestamp later than related symptoms remains contradictory. Qualified root-specific actions are ordered first.

Severity and actions come from matched rules and service criticality. Configured alert rules can escalate by detected pattern, minimum affected-service count and compiled Boolean conditions over counts, duration, confidence, qualified cause status and pattern membership. `NOT`/`AND`/`OR`, parentheses and comparisons are supported without scripting or reflection. Expression length, token count and depth are bounded, and unknown fields/patterns fail startup. Escalation persists for the incident lifecycle.

## Noise metrics

`noise_reduction_percent = 100 x (1 - alerts_generated / eligible_signal_events)`.

This is end-to-end **alert reduction**, including minimum-count suppression. `signals_below_minimum` exposes that suppression. It does not prove every eligible signal reached an alert.

`deduplication_only_reduction_percent = 100 x (1 - alerts_generated / signals_in_emitted_alerts)`.

This second metric describes only events actually represented by emitted groups. Each alert reports its own signal count and `count - 1` grouped notifications. Empty denominators produce JSON null. Ignore filtering is reported separately; healthy and ignored logs do not inflate either denominator.

`unique_errors` counts distinct detector pattern names, not unique error texts or failed requests. Counts are capped with an explicit `unique_errors_capped` flag.

## Time and memory bounds

The maximum observed event timestamp is a watermark. Events older than `watermark - allowedLatenessSeconds` are parsed and counted as late but excluded from ignore-independent detection/correlation. In-order records and bounded late arrivals are processed in arrival order; this is not a reorder buffer. Increasing allowed lateness delays expiration but does not reconstruct the ideal chronological analysis.

Rolling storage is bounded by `maxServices x maxBucketsPerService`, with `maxLatencySamplesPerBucket` doubles per bucket plus counters. Service overflow evicts the oldest inserted service state and records the eviction. Summary service cardinality uses `<other>` once its cap is reached. Active groups, distinct affected services, pattern/evidence/action sets, aliases, root candidates, symptom evidence and samples have explicit caps. Actions are bounded by capped pattern count with up to eight actions per accepted batch. Samples diversify reporting services while retaining root observations where capacity permits.

Batch completed alerts are written to four temporary JSONL files, one per severity. This permits deterministic severity ordering and a complete report with bounded heap, at the cost of **disk use proportional to emitted incidents**. Files are deleted on normal completion and handled exceptions; abrupt process termination can leave temporary files. Batch unbounded stdin therefore does not imply finite disk use.

Live mode has no completed-alert spools. A virtual producer reads bounded lines into a 16-element queue; the analyzer remains the sole owner of rolling/correlation state. One-second input polling permits monotonic-clock inactivity closure without concurrent state mutation. Minimum-qualified groups emit OPEN; severity/cause/service-count changes emit UPDATED; union retires previously opened groups with MERGED; expiration/EOF emits CLOSED. EOF emits a summary, but notifications do not require EOF. Final incident accounting excludes provisional lifecycle messages. Closure is an analysis boundary, not proof of recovery.

HTTP downloads stream through the same reader and parser. The local HTTP API binds loopback, limits workers/queue/request bytes, and spools each batch upload and response to temporary files; each request gets isolated analyzer state. It does not expose remote config mutation or require API keys. Authentication/upload deadlines belong at a reverse proxy before any production network exposure. The normal process benchmark covers the CLI, not simultaneous API workloads.

MXBean sampled heap is sampled every 1,024 records and at completion, so it is not a continuous maximum. The sum of heap pool peaks is a conservative pool-level diagnostic whose peaks may occur at different times. OS `/usr/bin/time` peak RSS is separately measured and includes heap, metaspace, native memory, code cache and shared pages. Processing duration includes reading, parsing, detection, and alert-spool serialization, but not startup/config loading or final report rendering. External wall time covers the full CLI.

## Error handling and alternatives

Malformed, empty, oversized and unsupported records are tracked separately, with bounded stderr diagnostics that never echo raw sensitive input. Invalid YAML and configuration values fail startup; strict mode fails when parsing errors exceed the configured limit. Exit codes are 0 success, 2 arguments/configuration, and 1 IO/strict-analysis failure.

A full event list would simplify retrospective correlation but violate streaming memory requirements. Exact latency percentiles would require larger sample storage; bounded samples were chosen for predictable memory. A sophisticated graph inference system could overmerge independent outages without stronger telemetry, so the implemented causal checks favor conservative grouping.

The small-heap launcher uses Serial GC, C1-only compilation, limited code cache and smaller thread stacks. This sacrifices peak long-running JIT throughput to meet the take-home's cold-process RSS target. Default JVM settings were measured too and exceeded that target despite low heap usage. Larger retention settings need a larger heap and a fresh benchmark.

## Production scaling path

This implementation is not distributed. For millions of records per minute, first profile and partition by service/tenant, replace object-heavy buckets with compact arrays, and use bounded quantile sketches. A production pipeline would need an event-time reorder/watermark layer, durable checkpointed state, versioned rule/config management, tenant/cardinality quotas, spool backpressure and immediate incident lifecycle updates.

Cross-partition dependency correlation would require exchanging compact incident summaries and defining ownership/idempotency. Transport/storage infrastructure should be introduced only once durability and measured scale require it. Tests here establish local correctness and bounded-state behavior, not distributed scalability or statistical calibration.
