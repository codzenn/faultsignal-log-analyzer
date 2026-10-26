# CI Verification

Repository: [codzenn/faultsignal-log-analyzer](https://github.com/codzenn/faultsignal-log-analyzer), private.

## Local Verification

Verified 2026-10-26 with persistent Corretto Java 21.0.13:

- `make check`: 130 tests passed, Checkstyle passed, 96.20% JaCoCo line coverage (1393/1448); enforced minimum 71%.
- Three cold runs per dataset: supplied 99,998 records in 1.736s median, maximum RSS 98.55 MB; generated 100,000 records in 1.196s median, maximum RSS 92.90 MB.
- Packaged CLI API: GET health 200, POST cascade 200 with one CRITICAL incident, graceful SIGTERM shutdown.
- Live tests verify before-EOF OPEN, inactivity CLOSED, compatible MERGED groups, stable IDs, updates, bounded queues and IO failures. Multiline and Boolean rules have explicit boundary/validation tests.
- Final Docker image built successfully and runs as a non-root user. Stdin produced one CRITICAL cascade incident; staged full-file/config analysis exited successfully. Direct Documents-folder mounts require OS permission; stdin and staged-file workflows avoid this restriction.
- A fresh Git checkout with no `target` artifacts passed `make check` and the packaged launcher cascade test.
- The extension checkout also passed all 130 tests and its multiline/live fixture. `make docker-build` succeeded with the metadata-free context; `make docker-run-file` parsed 99,998 records and generated 434 incidents with a staged custom config. Container live stdin closed one final cascade incident.

## Remote Verification

Published commit: `d612378d7a2b3a695540837545a65dd991be9d84`.

The [first GitHub Actions run](https://github.com/codzenn/faultsignal-log-analyzer/actions/runs/40289695634) **completed successfully on 2026-10-26**. All checks passed: Maven tests/lint/coverage, actual supplied-data ingestion, cascade JSON, uploaded JAR/coverage/report artifacts, and Docker build/stdin.

Initial CI artifacts confirmed 95.89% line coverage. Remote supplied-data statistics and all 434 alerts exactly matched the initial committed local report; performance metrics vary by runner and are not compared as deterministic values.

The [extension CI run](https://github.com/codzenn/faultsignal-log-analyzer/actions/runs/40293474421) for commit `32f3c0f` **completed successfully on 2026-10-26**, including Docker and live stdin. The upgraded workflow uses maintained actions and adds multiline/live fixture assertions alongside build/test/coverage/actual-data checks.

Downloaded extension artifacts confirm **96.20% line coverage**, exact equality of supplied-data statistics and all 434 alerts with the saved local report, and five parsed logical events/two incidents in the multiline/live fixture. The portable build helper is also used by CI.

Timing and RSS remain independently measured local benchmarks, not flaky remote CI assertions.
