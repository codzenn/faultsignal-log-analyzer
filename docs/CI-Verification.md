# CI Verification

Repository: [codzenn/faultsignal-log-analyzer](https://github.com/codzenn/faultsignal-log-analyzer), private.

## Local Verification

Verified 2026-10-26 with persistent Corretto Java 21.0.13:

- `make check`: 93 tests passed, Checkstyle passed, 95.89% JaCoCo line coverage (1003/1046); enforced minimum 71%.
- Three cold runs per dataset: supplied 99,998 records in 1.661s median, maximum RSS 97.67 MB; generated 100,000 records in 1.153s median, maximum RSS 92.32 MB.
- Final Docker image built successfully and runs as a non-root user. Stdin produced one CRITICAL cascade incident; staged full-file/config analysis exited successfully. Direct Documents-folder mounts require OS permission; stdin and staged-file workflows avoid this restriction.
- A fresh Git checkout with no `target` artifacts passed `make check` and the packaged launcher cascade test.

## Remote Verification

Published commit: `d612378d7a2b3a695540837545a65dd991be9d84`.

The [first GitHub Actions run](https://github.com/codzenn/faultsignal-log-analyzer/actions/runs/40289695634) **completed successfully on 2026-10-26**. All checks passed: Maven tests/lint/coverage, actual supplied-data ingestion, cascade JSON, uploaded JAR/coverage/report artifacts, and Docker build/stdin.

Downloaded CI artifacts confirm 95.89% line coverage. Remote supplied-data statistics and all 434 alerts exactly match the committed local report; performance metrics vary by runner and are not compared as deterministic values.

Timing and RSS remain independently measured local benchmarks, not flaky remote CI assertions.
