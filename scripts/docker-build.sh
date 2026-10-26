#!/usr/bin/env sh
# Portable context excludes macOS metadata and local-only artifacts.
set -eu
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT HUP INT TERM
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$work/context.tgz" \
    --exclude='./.git' --exclude='./target' --exclude='./samples' --exclude='./docs' \
    --exclude='./.env*' --exclude='./.idea' --exclude='./.vscode' --exclude='./reports' \
    --exclude='*.hprof' --exclude='*.class' --exclude='.DS_Store' .
${DOCKER:-docker} build -t "${IMAGE:-faultsignal:latest}" - < "$work/context.tgz"
