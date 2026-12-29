#!/bin/bash
# Gets the Java that the app is built with and that is packed into it: java.sh windows-x64 | macos-arm64 | macos-x64 | linux-x64
# One fixed version, checked by its sha256 -> build/java/jdk.zip or jdk.tar.gz. (Another one: here and in sources.txt.)
set -euo pipefail
cd "$(dirname "$0")/.."
FROM=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2
case $1 in
windows-x64) NAME=x64_windows_hotspot_25.0.5.1_2.zip SUM=849d380ab0a64d9098e7d3a2de28beb73841c3b255c8284f019ccd8748c5eb5b ;;
macos-arm64) NAME=aarch64_mac_hotspot_25.0.5.1_2.tar.gz SUM=248353ea41be39d5d2c1c67c7ce0ae4d1668966aacd0c5308464bc1be42f677b ;;
macos-x64) NAME=x64_mac_hotspot_25.0.5.1_2.tar.gz SUM=b4b96fb7b9babd1b4faab1238e1835d0d7dd77b0690d220643c749a9ac00db36 ;;
linux-x64) NAME=x64_linux_hotspot_25.0.5.1_2.tar.gz SUM=760f91b22c3efc9bd1b64ff950598231be82928cc807e30691a0e7a2995a62c0 ;;
*) echo "unknown system: $1" >&2; exit 1 ;;
esac
case $NAME in *.zip) FILE=build/java/jdk.zip ;; *) FILE=build/java/jdk.tar.gz ;; esac
mkdir -p build/java
curl -fsSL --retry 5 --retry-all-errors -o "$FILE" "$FROM/OpenJDK25U-jdk_$NAME"
echo "$SUM  $FILE" | { sha256sum -c - 2>/dev/null || shasum -a 256 -c -; } || { rm -f "$FILE"; echo "wrong checksum: $NAME" >&2; exit 1; }
[ -z "${GITHUB_OUTPUT:-}" ] || echo "file=android/desktop/$FILE" >> "$GITHUB_OUTPUT"
