#!/bin/bash
# Puts libmpv for the desktop app into natives/<system>: natives.sh windows-x64 | macos-arm64 | macos-x64 | linux-x64
# Every download is a fixed version, checked by its sha256.
#
# Windows: the build of the media_kit project: LGPL, and only what plays films (no encoders, scripts, discs or filters).
#          Its recipe and the commit of each part: build-x86_64.json beside it.
# macOS:   MPVKit's static libraries (LGPL build, macOS 12 and newer), linked here into one libmpv.dylib
#          that needs nothing but what comes with the system.
# Linux:   built from source by linux/libmpv.sh, and linux/drivers.sh the parts that decode where the system's driver does not, in a container of the oldest system it is for. Needs Docker.
set -euo pipefail
cd "$(dirname "$0")/.."
SYSTEM=$1; OUT=build/libmpv/$SYSTEM; WORK=build/libmpv-parts/$SYSTEM
finish() { mkdir -p "natives/$SYSTEM"; cp -R "$OUT/." "natives/$SYSTEM/"; ls -la "natives/$SYSTEM"; exit 0; }
# (Made once, until this script or the list changes.)
MORE=(); [ "$SYSTEM" != linux-x64 ] || MORE=(packaging/linux/{Dockerfile,fetch.sh,libmpv.sh,older.c,drivers.sh,noencode.cpp,parts.txt})
MADE_OF=$(cat packaging/natives.sh packaging/mpvkit.txt ${MORE[@]+"${MORE[@]}"} | { sha256sum 2>/dev/null || shasum -a 256; })
[ "$(cat "$OUT.complete" 2>/dev/null)" != "$MADE_OF" ] || finish
rm -rf "$OUT" "$OUT.complete" "$WORK"; mkdir -p "$OUT" "$WORK"

fetch() { # <address> <sha256>: the file, in $WORK
    local file; file="$WORK/$(basename "$1")"
    [ -f "$file" ] || curl -fsSL --retry 5 --retry-all-errors -o "$file" "$1"
    echo "$2  $file" | { sha256sum -c - 2>/dev/null || shasum -a 256 -c -; } >/dev/null || { rm -f "$file"; echo "wrong checksum: $1" >&2; exit 1; }
}

case $SYSTEM in
windows-x64)
    fetch https://github.com/media-kit/libmpv-win32-video-cmake/releases/download/20261123/mpv-dev-x86_64-20261123-git-b0841e8c4d.7z \
        437191bc801cd6f9f87c24e79a7f4afd117d07f609d196184a031634bcc1dcd3
    7z e -y -o"$OUT" "$WORK"/mpv-dev-*.7z libmpv-2.dll >/dev/null
    # Parts of ZVBI are under the GPL version 2 only, which does not go with the GPL-3.0.
    if grep -qaE 'enable-libzvbi|enable-nonfree|zvbi version' "$OUT/libmpv-2.dll"; then echo "a part whose licence does not fit" >&2; exit 1; fi
    ;;
macos-arm64 | macos-x64)
    ARCH=${SYSTEM#macos-}; [ "$ARCH" = x64 ] && ARCH=x86_64
    sed 's|^\([^ ]*\) .*|https://github.com/mpvkit/\1.xcframework.zip|' packaging/mpvkit.txt | (cd "$WORK" && xargs -P 8 -n 1 curl -fsSLO --retry 5 --retry-all-errors)
    while read -r address sum; do
        fetch "https://github.com/mpvkit/$address.xcframework.zip" "$sum"
        unzip -qo "$WORK/$(basename "$address").xcframework.zip" -d "$WORK"
    done < packaging/mpvkit.txt
    ARGS=()
    for kit in "$WORK"/*.xcframework; do
        slice=$(ls -d "$kit"/macos-*)
        lib=$(find "$slice" -type f \( -name '*.a' -o -path "*/Versions/*/$(basename "$kit" .xcframework)" -o -path "*.framework/$(basename "$kit" .xcframework)" \) | head -1)
        thin="$WORK/$(basename "$kit" .xcframework).a"
        lipo "$lib" -thin "$ARCH" -output "$thin" 2>/dev/null || cp "$lib" "$thin"
        # All of mpv: nothing in here asks for it. Of the others only what mpv needs.
        case $(basename "$kit") in Libmpv.*) ARGS+=("-Wl,-force_load,$thin") ;; *) ARGS+=("$thin") ;; esac
    done
    FRAMEWORKS=(AVFoundation AppKit AudioToolbox AudioUnit Carbon Cocoa CoreAudio CoreFoundation CoreGraphics CoreMedia CoreServices CoreText CoreVideo
        Foundation IOKit IOSurface MediaPlayer Metal OpenGL QuartzCore Security SystemConfiguration UniformTypeIdentifiers VideoToolbox)
    # shellcheck disable=SC2068
    xcrun clang -arch "$ARCH" -mmacosx-version-min=12.0 -dynamiclib -o "$OUT/libmpv.dylib" -install_name @rpath/libmpv.dylib \
        -Wl,-exported_symbol,'_mpv_*' -Wl,-dead_strip -Wl,-x "${ARGS[@]}" ${FRAMEWORKS[@]/#/-framework } \
        -L"$(xcrun --show-sdk-path)/usr/lib/swift" -L"$(dirname "$(xcrun --find swiftc)")/../lib/swift/macosx" \
        -lbz2 -liconv -lexpat -lresolv -lxml2 -lz -lc++
    otool -L "$OUT/libmpv.dylib"
    if otool -L "$OUT/libmpv.dylib" | tail -n +3 | grep -vE '^\s+(/usr/lib/|/System/Library/)'; then echo "it needs more than the system has" >&2; exit 1; fi
    ;;
linux-x64)
    docker build -q -t streamdl-libmpv - < packaging/linux/Dockerfile
    inside() { docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD/packaging/linux:/recipe:ro" -v "$PWD/$WORK:/work" streamdl-libmpv bash "/recipe/$1" /work ${2:-}; }
    inside libmpv.sh; inside drivers.sh amd; inside drivers.sh intel
    cp -R "$WORK/libmpv.so" "$WORK/video-driver" "$OUT/"
    (cd "$OUT/video-driver" && sha256sum -- *.so > SHA256SUMS)
    ;;
*) echo "unknown system: $SYSTEM" >&2; exit 1 ;;
esac
echo "$MADE_OF" > "$OUT.complete"
finish
