#!/usr/bin/env sh
# Deterministic mixed-format traffic; stdout only, no external services.
set -eu
count="${1:-100000}"
case "$count" in *[!0-9]*|'') echo "Record count must be a positive integer" >&2; exit 2;; esac
test "$count" -gt 0
awk -v count="$count" 'BEGIN {
    for (i = 0; i < count; i++) {
        second = int(i / 1000);
        timestamp = sprintf("2024-01-10 00:%02d:%02d", int(second / 60) % 60, second % 60);
        phase = i % 1000;
        if (phase == 700) {
            printf "{\"timestamp\":\"%sZ\",\"level\":\"ERROR\",\"service\":\"payment-service\",\"message\":\"Connection pool exhausted\",\"details\":{\"active_connections\":100,\"max_connections\":100}}\n", iso(timestamp);
        } else if (phase > 700 && phase < 800) {
            printf "%s ERROR [api-gateway] RequestID:req-%d Connection timeout to payment-service\n", timestamp, i;
        } else if (phase >= 800 && phase < 850) {
            printf "%s DEBUG [dev-server] Starting hot reload\n", timestamp;
        } else if (phase >= 850 && phase < 900) {
            printf "%s WARN [report-service] Query took %dms\n", timestamp, 1100 + second * 2;
        } else if (i % 3 == 0) {
            printf "{\"timestamp\":\"%sZ\",\"level\":\"INFO\",\"service\":\"api\",\"message\":\"Request processed\",\"duration_ms\":145}\n", iso(timestamp);
        } else if (i % 3 == 1) {
            printf "[%s] production.INFO: Configuration reloaded\n", timestamp;
        } else {
            printf "%s INFO [api] Request processed in 145ms\n", timestamp;
        }
    }
}
function iso(value) { gsub(/ /, "T", value); return value; }'
