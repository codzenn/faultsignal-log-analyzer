# Requirements and Verification

This is the final implementation-to-test map for the master brief and assignment PDF. Test counts include parameterized invocations. Verified locally on 2026-10-26.

## Acceptance map

| Requirement | Implementation / evidence | Verification |
| --- | --- | --- |
| Java 21, Maven executable CLI | `pom.xml`, Maven Wrapper, `cli.Main` | `make check`, packaged JAR |
| Three per-line formats / mixed input | `parser.MixedLogParser` | `ParserTest`, generated volume test |
| File and stdin input | `cli.Main`, `BoundedLineReader` | CLI tests; host/container file and stdin invocations |
| Bounded multiline stacks and JSON payloads | `RecordAssembler`, opt-in parser mode | continuation boundaries, pretty JSON, cap/drain and stray-line tests |
| Immediate live notifications and idle closure | `StreamLines`, lifecycle sink, `AnalysisRunner` | before-EOF OPEN, idle CLOSED, update/merge, stable identity and sink-failure tests |
| HTTP downloads and local POST API | `HttpInput`, `HttpApi`, `serve` | loopback download, redirect rejection, POST/health, byte caps, strict errors and shutdown |
| Boolean alert conditions | `AlertCondition` compiled grammar | precedence/comparison, bounds, unknown names, configuration rejection and escalation tests |
| Large input without raw event list | bounded reader, rolling buckets, disk alert spools | 100,000-record test; both benchmarks |
| Canonical fields and severity aliases | immutable `Event`; alias parsing | parser field/alias tests |
| ISO/local timestamps and timezone policy | explicit UTC/IANA timezone; DST rejection | parser timezone/DST tests |
| Malformed/empty/unknown/oversized policy | parse statuses, bounded stderr, strict mode | parser/engine/strict CLI tests |
| Structured nested measurements | whitelisted pool/duration/query attributes | nested JSON and execution-time tests |
| Decimal duration/unit handling; reject ID durations | recognized phrases and ms/s/us units | parameterized duration tests |
| YAML configuration / validation | `Configuration`, default and three scenario YAML files | invalid configuration parameter tests |
| Duration/rate/regex/service/dependency validation | startup checks, acyclic declared graph | zero/range/regex/duplicate/cycle tests |
| Historical error-rate baseline, multiplier, absolute trigger | disjoint bucket windows in `RollingDetector` | three-times, zero-baseline, absolute and normal-traffic tests |
| Service-specific thresholds and criticality | configured expected ratio / performance limit | service-specific latency test; default critical services |
| Slow operations / gradual degradation before timeout | duration extraction and median comparison | performance fixture test; query tests |
| Infrastructure/common application patterns | compiled YAML patterns and `RuleDetector` | pool, DB connectivity, exception, memory and timeout fixtures/tests |
| Configurable graph and dependency failure correlation | explicit target or graph with chronology/window conditions | database cascade and provider cascade tests |
| Fingerprinting / bounded grouping | normalized IDs/numbers; inactivity windows | early generic events, repeat/window tests |
| Independent incidents preserved | incompatible cause/target/window groups stay separate | independent memory/pool tests; generated two-incident fixture |
| Root hypotheses / evidence / qualified confidence | ranked candidates, configurable weights, margin/resource/chronology gates | competing-cause, ambiguity, cap and late-arrival regression tests |
| Unavailable failed-request estimate | null, never inferred from log counts | cascade schema test; saved JSON |
| Stable IDs and bounded sample/state cardinality | SHA-256 + deterministic ordinal, caps and counted evictions | stable ID, capacity collision, sample/cardinality tests |
| Out-of-order policy | max-observed watermark, configured lateness cutoff | bounded late/too-late tests |
| Explicit ignore rules preserve production failures | level/service-aware compiled regexes | development noise and production ERROR tests |
| Actionable console and valid JSON | `ReportWriter`, full alert schema | output round-trip tests; real CLI invocations |
| Meaningful reduction denominator | signal-only eligibility; separate suppression/dedup metrics | accounting assertions, generated >=95% tests, full-file report |
| Actual duration/throughput/heap/RSS measurements | MXBeans and OS time | raw `Benchmark-Results.txt` |
| Comprehensive tests >70% line coverage | 130 passing invocations; JaCoCo gate 71% | measured **96.20%** line coverage |
| Code-quality checks | Checkstyle structural checks at Maven validate | `make lint`, `make check` |
| Four assignment scenarios | three small fixtures + deterministic generator | unit/integration/100,000-record tests |
| Original 99,998-record file analyzed unchanged | `samples/large_test_logs.txt`; matching SHA-256 | `provided-analysis.json`, `Analysis-Report.md` |
| Deterministic >=100,000 benchmark | `scripts/generate-test-logs.sh`, `benchmark.sh` | 3 cold JVM runs, 100,000 records each |
| Under-five-second high-volume processing | 1.196s median analysis | all three generated benchmark runs |
| Under-100MB high-volume process memory | peak RSS maximum 92.90 MB decimal | OS `/usr/bin/time -l`, not inferred heap |
| >=95% high-volume noise reduction | 15,000 eligible events -> 2 alerts, no suppressed signals | **99.9867%** both reduction measures |
| Makefile developer workflows | setup/build/test/coverage/lint/check/run/demo/benchmark/docker targets | local Make commands with JDK 21 and applicable Docker config |
| Secure multi-stage container | Java 21 build/test; non-root Alpine runtime | image build, stdin and mounted file/config runs |
| CI checks and artifacts | `.github/workflows/ci.yml` | actual GitHub Actions passed; run/artifact evidence in `CI-Verification.md` |
| Professional docs and reproducible demo | README, Design, Analysis, fixtures | documented commands tested |
| Local analysis without API/network | packaged JAR, deterministic detectors | file/stdin runs; no external service/API keys |

## Measured outcomes

- Original input: **99,998 parsed**, zero parse failures/late records; **434 incidents**.
- Original overall alert reduction: **90.57%**; deduplication-only reduction: **73.46%**. Of 4,603 eligible events, 1,635 are represented and 2,968 fall below minimum.
- Original benchmark: **1.736s median**, **57,610 records/s**, **11.61 MB max sampled heap**, **98.55 MB max process RSS**.
- Generated input: **100,000 parsed**, 5,000 ignored, 15,000 eligible signals, **two independent incidents**.
- Generated benchmark: **1.196s median**, **83,608 records/s**, **7.35 MB max sampled heap**, **92.90 MB max process RSS**.
- The observed provider cascade in the original file groups **40 errors into one HIGH incident**, with **97.5% local reduction** and **0.95 leading evidence score**, not a probability.

## Acceptance And Scope

1. **All mandatory master-brief acceptance criteria are implemented and verified.** The 95% requirement applies to the generated high-volume scenario, which achieved 99.9867%. The full supplied file separately measures 73.46% pure deduplication and 90.57% overall reduction. Missing service/resource identity and sparse independent failures are not invented or forcibly merged to raise a percentage.
2. **Remote publication and CI are complete.** The authorized private repository is `codzenn/faultsignal-log-analyzer`; the actual GitHub Actions run passed all checks, including Docker. Evidence is recorded in `CI-Verification.md`.
3. **Portable Docker file/config input is complete.** `make docker-run-file` automatically stages read-only copies outside protected folders and cleans up; stdin remains available. Direct Documents mounts still require an OS grant, which is not an application permission to override.
4. **System JDK installation was sandbox-blocked, but persistent user-local setup is complete.** `make setup` detects or checksum-verifies and installs Java 21 under user-local storage; the Makefile/launcher discover it automatically. Initial setup and Maven dependency downloads require network; analysis does not.
5. **Live notification delivery is complete.** `--live` emits flushed JSONL OPEN/UPDATED/MERGED/CLOSED messages before EOF, with wall-clock idle closure and no completed-alert disk growth. Batch reports still use bounded-heap spooling and finalize at EOF. A web dashboard is outside the requested CLI scope.
6. **Multiline, Boolean conditions and API input are complete.** Exact continuation/grammar rules, request bounds, local-only API scope and examples are in `Extensions.md`. These are validated extension mechanisms, not arbitrary code execution or guessed event reconstruction.
7. **Confidence is not calibrated causal probability.** Resource targets may be configuration assumptions; uncertain symptoms remain inconclusive. Best-effort sample redaction is not a complete PII guarantee.
8. **Memory/time results are environment-specific.** Larger retention settings, different JVMs or workloads need new benchmarks. Bounded memory does not mean bounded temporary disk use for an endless stream.

No benchmark numbers, failed-request counts, supplied-data service identities or observed root-cause facts were invented. The illustrative assignment scenario results are kept separate from real supplied-data findings.
