#!/usr/bin/env sh
# Install a persistent user-local JDK only when no compatible Java exists.
set -eu
here="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
if home="$(sh "$here/java-home.sh" 2>/dev/null)"; then
    printf 'Java 21: %s\n' "$home"
    exit 0
fi
case "$(uname -m)" in arm64|aarch64) arch=aarch64;; x86_64) arch=x64;; *) echo "Unsupported CPU" >&2; exit 1;; esac
case "$(uname -s)" in Darwin) os=macos;; Linux) os=linux;; *) echo "Install JDK 21 and set JAVA_HOME on this OS" >&2; exit 1;; esac
parent="${XDG_DATA_HOME:-$HOME/.local/share}/faultsignal/toolchains"
destination="$parent/jdk-21"
if [ -e "$destination" ]; then
    echo "Existing $destination is not a valid Java 21 JDK; set JAVA_HOME or repair it." >&2
    exit 1
fi
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT HUP INT TERM
url="https://corretto.aws/downloads/latest/amazon-corretto-21-$arch-$os-jdk.tar.gz"
curl -fL "$url" -o "$work/jdk.tar.gz"
curl -fsSL "https://corretto.aws/downloads/latest_sha256/amazon-corretto-21-$arch-$os-jdk.tar.gz" -o "$work/checksum"
expected="$(awk '{print $1; exit}' "$work/checksum")"
if command -v sha256sum >/dev/null 2>&1; then
    actual="$(sha256sum "$work/jdk.tar.gz" | awk '{print $1}')"
else
    actual="$(shasum -a 256 "$work/jdk.tar.gz" | awk '{print $1}')"
fi
[ "$actual" = "$expected" ] || { echo "JDK checksum mismatch" >&2; exit 1; }
tar -xzf "$work/jdk.tar.gz" -C "$work"
for candidate in "$work"/*; do
    if [ -d "$candidate" ] && { [ -x "$candidate/bin/java" ] || [ -x "$candidate/Contents/Home/bin/java" ]; }; then
        mkdir -p "$parent"
        mv "$candidate" "$destination"
        home="$(sh "$here/java-home.sh")"
        printf 'Installed verified Java 21: %s\n' "$home"
        exit 0
    fi
done
echo "Downloaded archive did not contain a JDK" >&2
exit 1
