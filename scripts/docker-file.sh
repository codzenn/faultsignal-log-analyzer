#!/usr/bin/env sh
# Stage inputs outside protected folders; remove the copy when the container exits.
set -eu
input="${1:-samples/large_test_logs.txt}"
config="${2:-config/application.yaml}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT HUP INT TERM
cp "$input" "$work/input.log"
cp "$config" "$work/application.yaml"
chmod 755 "$work"
chmod 644 "$work/input.log" "$work/application.yaml"
${DOCKER:-docker} run --rm -v "$work:/data:ro" faultsignal:latest analyze \
    --file /data/input.log --config /data/application.yaml --format json
