# Requirements and Verification

This is the final implementation-to-test map for the master brief and assignment PDF. Test counts include parameterized invocations. Verified locally on 2026-10-26.

## Acceptance map

| Requirement | Implementation / evidence | Verification |
| --- | --- | --- |
| Java 21, Maven executable CLI | `pom.xml`, Maven Wrapper, `cli.Main` | `make check`, packaged JAR |
| Three per-line formats / mixed input | `parser.MixedLogParser` | `ParserTest`, generated volume test |
| File and stdin input | `cli.Main`, `BoundedLineReader` | CLI tests; host/container file and stdin invocations |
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
| Comprehensive tests >70% line coverage | 93 passing invocations; JaCoCo gate 71% | measured **95.89%** line coverage |
| Code-quality checks | Checkstyle structural checks at Maven validate | `make lint`, `make check` |
| Four assignment scenarios | three small fixtures + deterministic generator | unit/integration/100,000-record tests |
| Original 99,998-record file analyzed unchanged | `samples/large_test_logs.txt`; matching SHA-256 | `provided-analysis.json`, `Analysis-Report.md` |
| Deterministic >=100,000 benchmark | `scripts/generate-test-logs.sh`, `benchmark.sh` | 3 cold JVM runs, 100,000 records each |
| Under-five-second high-volume processing | 1.153s median analysis | all three generated benchmark runs |
| Under-100MB high-volume process memory | peak RSS maximum 92.32 MB decimal | OS `/usr/bin/time -l`, not inferred heap |
| >=95% high-volume noise reduction | 15,000 eligible events -> 2 alerts, no suppressed signals | **99.9867%** both reduction measures |
| Makefile developer workflows | setup/build/test/coverage/lint/check/run/demo/benchmark/docker targets | local Make commands with JDK 21 and applicable Docker config |
| Secure multi-stage container | Java 21 build/test; non-root Alpine runtime | image build, stdin and mounted file/config runs |
| CI checks and artifacts | `.github/workflows/ci.yml` | actual GitHub Actions passed; run/artifact evidence in `CI-Verification.md` |
| Professional docs and reproducible demo | README, Design, Analysis, fixtures | documented commands tested |
| Local analysis without API/network | packaged JAR, deterministic detectors | file/stdin runs; no external service/API keys |

## Measured outcomes

- Original input: **99,998 parsed**, zero parse failures/late records; **434 incidents**.
- Original overall alert reduction: **90.57%**; deduplication-only reduction: **73.46%**. Of 4,603 eligible events, 1,635 are represented and 2,968 fall below minimum.
- Original benchmark: **1.661s median**, **60,198 records/s**, **11.53 MB max sampled heap**, **97.67 MB max process RSS**.
- Generated input: **100,000 parsed**, 5,000 ignored, 15,000 eligible signals, **two independent incidents**.
- Generated benchmark: **1.153s median**, **86,728 records/s**, **7.06 MB max sampled heap**, **92.32 MB max process RSS**.
- The observed provider cascade in the original file groups **40 errors into one HIGH incident**, with **97.5% local reduction** and **0.95 leading evidence score**, not a probability.

## Explicit limitations / unmet outcomes

1. **The full supplied file does not achieve 90/95% pure deduplication.** Its measured deduplication-only reduction is 73.46%; many eligible errors are sparse/high-cardinality, and many records lack service identity. Minimum-count suppression is separately disclosed, not counted as successful grouping.
2. **Remote publication and CI are complete.** The authorized private repository is `codzenn/faultsignal-log-analyzer`; the actual GitHub Actions run passed all checks, including Docker. Evidence is recorded in `CI-Verification.md`.
3. **Direct Documents-folder Docker mounts are permission-blocked on this machine.** Identical staged inputs under `/tmp` validate mounted-file/config behavior; `make docker-run` uses stdin. Docker builds required an isolated temporary public-image CLI configuration because macOS credential-helper access was denied.
4. **System JDK installation was sandbox-blocked, but persistent user-local setup is complete.** `make setup` detects or checksum-verifies and installs Java 21 under user-local storage; the Makefile/launcher discover it automatically. Initial setup and Maven dependency downloads require network; analysis does not.
5. **No live dashboard/immediate notification output.** Stdin is incremental, but the complete console/JSON report finalizes at EOF. Completed groups use bounded-heap disk spooling.
6. **Multiline reconstruction and arbitrary Boolean rule DSL are not implemented.** Physical continuation lines are classified independently as unsupported or malformed when they lack a complete recognized event; alert rules use pattern plus minimum affected-service count. API input was optional and is omitted.
7. **Confidence is not calibrated causal probability.** Resource targets may be configuration assumptions; uncertain symptoms remain inconclusive. Best-effort sample redaction is not a complete PII guarantee.
8. **Memory/time results are environment-specific.** Larger retention settings, different JVMs or workloads need new benchmarks. Bounded memory does not mean bounded temporary disk use for an endless stream.

No benchmark numbers, failed-request counts, supplied-data service identities or observed root-cause facts were invented. The illustrative assignment scenario results are kept separate from real supplied-data findings.
