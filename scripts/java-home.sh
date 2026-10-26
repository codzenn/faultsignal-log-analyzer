#!/usr/bin/env sh
# Resolve Java 21 without changing the user's shell profile.
set -eu
valid() {
    [ -x "$1/bin/java" ] || return 1
    version="$("$1/bin/java" -version 2>&1)" || return 1
    case "$version" in *'version "21.'*|*'version "21"'*) return 0;; *) return 1;; esac
}
if [ -n "${JAVA_HOME:-}" ] && valid "$JAVA_HOME"; then
    printf '%s\n' "$JAVA_HOME"
    exit 0
fi
if [ "$(uname -s)" = Darwin ]; then
    system_home="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    if [ -n "$system_home" ] && valid "$system_home"; then
        printf '%s\n' "$system_home"
        exit 0
    fi
else
    executable="$(command -v java || true)"
    if [ -n "$executable" ]; then
        system_home="$(dirname "$(dirname "$(readlink -f "$executable")")")"
        if valid "$system_home"; then
            printf '%s\n' "$system_home"
            exit 0
        fi
    fi
fi
root="${XDG_DATA_HOME:-$HOME/.local/share}/faultsignal/toolchains/jdk-21"
for home in "$root/Contents/Home" "$root"; do
    if valid "$home"; then
        printf '%s\n' "$home"
        exit 0
    fi
done
echo "Java 21 not found. Run 'make setup' or set JAVA_HOME to a Java 21 JDK." >&2
exit 1
