# Completed Extensions

These optional capabilities extend the original batch CLI without requiring an API key, framework, database, broker, or web dashboard.

## Multiline Records

```sh
./faultsignal analyze --file examples/multiline.log --config config/extensions.yaml
# Or enable assembly with the standard rules:
./faultsignal analyze --file app.log --multiline --format json
```

`parsing.multiline` defaults to false for backward-compatible physical-line analysis. With it enabled:

- A timestamped text/application header starts a record. Another timestamped header always starts a new record, even when indented.
- Indented nonblank lines, `at `, `Caused by:`, `Suppressed:`, and `... N more` attach to the pending record.
- A complete single-line JSON payload without a timestamp field can attach to an application header and supply service/measurement metadata.
- A standalone `{` starts a pretty-printed JSON event, not an application payload. JSON continuation uses brace/bracket balancing that respects quoted strings and escapes.
- Blank lines and unrelated, unindented text remain separate records; stray continuations without a header remain unsupported.
- EOF flushes the pending record. Live mode also flushes a pending record after its one-second input poll expires.
- `maxLineLength` bounds the entire logical record; `maxContinuationLines` defaults to 64. Excess input is drained and the whole record is counted as oversized, not silently truncated into a valid event.

`statistics.total_records` counts physical input lines; parsed/ignored/healthy/error counts refer to logical events. `metrics.logical_records` and `metrics.continuation_lines` expose the difference. Samples remain bounded and redacted; one stack trace does not inflate error or noise-reduction counts.

Message fingerprints use the first-line headline, so attaching stack frames does not split repetitions of the same error. Detectors and samples still receive the bounded multiline message; service and resource distinctions remain part of the configured grouping key.

Associated application payloads must be complete single-line JSON objects. Arbitrary multiline message reconstruction is intentionally not guessed.

## Boolean Alert Conditions

Rules can retain their existing `pattern` and `minAffectedServices` filters, add a `condition`, or use a condition alone:

```yaml
alertRules:
  - name: confirmed-cascade
    condition: "root_known AND affected_services >= 3 AND confidence >= 0.8"
    severity: CRITICAL
    actions:
      - Inspect the leading root resource and linked dependent services.
  - name: repeated-validation-failures
    condition: "has_pattern('repeated_error') AND error_count >= 3 AND NOT root_known"
    severity: HIGH
```

Supported grammar:

- Parentheses; `NOT`/`!`, `AND`/`&&`, `OR`/`||`, in that precedence order.
- Boolean literals `true`, `false`; `root_known`; `has_pattern('pattern_name')` with single or double quotes.
- Numeric comparisons `>`, `>=`, `<`, `<=`, `==`, `!=` against nonnegative finite literals.
- Fields: `signal_events`, `error_count`, `affected_services`, `pattern_count`, `confidence`, `duration_seconds`.

Conditions compile at startup. Unknown fields/patterns, syntax errors, expressions over 2048 characters or 256 tokens, and nesting over 32 levels fail configuration validation. This is a Boolean condition language over documented incident fields, not an arbitrary scripting or arithmetic engine. No reflection, shell, JavaScript, or external expression evaluator is used.

Rules apply only to incidents meeting detector minimum counts. Severity is escalation-only and remains raised for the incident lifecycle. `root_known` excludes inconclusive causes, even if a competing candidate has a high score.

## Live Notifications

```sh
tail -f application.log | ./faultsignal analyze --live --idle-flush-seconds 60
./faultsignal analyze --file examples/cascade-failure.log --live
./faultsignal analyze --file examples/multiline.log --config config/extensions.yaml --live
```

`--live` selects flushed JSONL output regardless of the batch `--format` setting:

```json
{"type":"incident","status":"OPEN","alert":{"alert_id":"ALR-..."}}
{"type":"incident","status":"UPDATED","alert":{"alert_id":"ALR-..."}}
{"type":"incident","status":"MERGED","merged_into":"ALR-survivor","alert":{"alert_id":"ALR-retired"}}
{"type":"incident","status":"CLOSED","alert":{"alert_id":"ALR-survivor"}}
{"type":"summary","analysis_period":{},"statistics":{},"metrics":{}}
```

The illustration omits fields for brevity; each incident message contains the complete alert schema.

An incident opens when minimum occurrences are met. Updates are emitted only when severity, probable cause, or affected-service count changes, not for every repeated log. Compatible pending unions retire previously opened IDs with `MERGED`; the surviving ID stays stable when earlier observations change its timeline. `CLOSED` carries final occurrence/evidence counts. Closure means the grouping window ended, not that the external failure was repaired.

Event-time expiration, configured wall-clock inactivity (default grouping seconds), or EOF closes groups. Inactivity is checked by the analyzer owner thread on a one-second poll, not by a concurrent correlator mutation. The producer uses one virtual thread and a 16-line bounded queue with backpressure. Oversized lines are drained before enqueueing.

Live mode does not spool completed alerts to disk. EOF emits a summary; an endless stream delivers notifications without requiring EOF. Notification message count is separate from final incident count, and deduplication statistics count each final represented event once. Open/update counts are provisional, and consumers should use stable IDs and lifecycle statuses rather than count every message as an independent alert.

The stdout/file adapter is local and immediately usable; downstream notification tools can consume JSONL. A dashboard, paging service, and HTTP webhook delivery are not required.

## HTTP Input And API

Download a newline-delimited log response incrementally:

```sh
./faultsignal analyze --url http://127.0.0.1:9000/logs --format json
```

Only HTTP(S) is allowed. Credentials in URLs and fragments are rejected; redirects are not followed. Non-200 responses fail rather than being parsed as logs. Connection/request timeouts are 10/30 seconds. After response headers arrive, an ongoing body can remain open like stdin; use live mode for such streams. File and URL inputs are mutually exclusive. No external endpoint or key is needed for tests.

Start the local batch API:

```sh
./faultsignal serve --port 8080 --config config/application.yaml
curl -fsS http://127.0.0.1:8080/health
curl -fsS --data-binary @examples/cascade-failure.log \
  -H 'Content-Type: text/plain' http://127.0.0.1:8080/analyze
```

`GET /health` returns readiness JSON. `POST /analyze` accepts UTF-8 text/JSONL and returns the normal JSON report. Methods/paths are validated; body overflow returns 413 and analysis failures return sanitized 400 responses. Parsing is tolerant unless the server's configured `strictErrorLimit` enables strict parsing. Query parameters and remote configuration injection are not supported.

The API binds only `127.0.0.1`, permits two workers plus eight queued tasks, and bounds each request to 16,777,216 bytes by default (`--max-request-bytes`, maximum 100,000,000). Request and response files are temporary and deleted after completion; no raw event list is retained in heap. Each request gets isolated analyzer/config state. Shutdown stops the server and its executor.

This is a local development API, not an authenticated Internet-facing service. Idle upload connections occupy a bounded worker until the client closes; use a production reverse proxy with upload deadlines/authentication before any network exposure. Container use should stay local, for example host networking on Linux; no public bind switch is provided.

## Portable Docker File Input

```sh
make docker-build
make docker-run-file FILE=samples/large_test_logs.txt CONFIG=config/application.yaml
```

`scripts/docker-file.sh` stages read-only input/config into a temporary directory outside protected Documents folders and removes it when Docker exits. This supports custom configuration and file-based analysis without changing OS privacy permissions. `make docker-run` remains the zero-copy stdin workflow. Direct Documents mounts still require the user's macOS permission grant.

`make docker-build` uses `scripts/docker-build.sh` to package a metadata-free context, excluding Git history, build outputs, samples, reports and local secrets. This avoids macOS provenance attributes that Linux containers cannot restore. It does not modify source-file attributes or saved Docker credentials.

All extension tests use deterministic fixtures and loopback servers. Live tests assert delivery before EOF and idle closure using latches/queues, not arbitrary sleeps.
