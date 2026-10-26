# CI Verification

Repository: [codzenn/faultsignal-log-analyzer](https://github.com/codzenn/faultsignal-log-analyzer), private.

## Local Verification

Verified 2026-10-26 with persistent Corretto Java 21.0.13:

- `make check`: 93 tests passed, Checkstyle passed, 95.89% JaCoCo line coverage (1003/1046); enforced minimum 71%.
- Three cold runs per dataset: supplied 99,998 records in 1.661s median, maximum RSS 97.67 MB; generated 100,000 records in 1.153s median, maximum RSS 92.32 MB.
- Final Docker image built successfully and runs as a non-root user. Direct Documents-folder mounts require OS permission; stdin and staged-file workflows avoid this restriction.

## Remote Verification

Publication and the first GitHub Actions run are pending. The workflow verifies Maven tests/lint/coverage, actual supplied-data ingestion, cascade JSON, uploaded JAR/coverage/report artifacts, and Docker stdin.

Timing and RSS remain independently measured local benchmarks, not flaky remote CI assertions.
