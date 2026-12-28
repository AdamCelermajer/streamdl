#!/bin/bash
# The app's own build of FFmpeg: the decoders for what a device cannot decode itself, with the patches of the folder patches.
#
#   android/ffmpeg/build.sh [abi ...]     (default: arm64-v8a armeabi-v7a)
#
# It makes the five libraries nextlib brings, with the same names and the same interface, in android/ffmpeg/out/<abi>. Gradle
# packs them in place of nextlib's when they are there. Needs Linux or macOS with an NDK, make, meson and ninja (pipx install meson;
# pipx install ninja). ANDROID_NDK_HOME: which NDK. JOBS: how many compilers at a time.
#
# A new version of FFmpeg: change VERSION and SHA256, and see that the patches still apply. Its major versions must be those
# nextlib was built with (libavcodec 63); film.cpp checks that too.
set -euo pipefail

VERSION=9.1
SHA256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
DAV1D=1.5.4
DAV1D_SHA256=686616b7c69eb88d44459391ab25cac13b6647a3b288835c5784e71c1514a5c5
API=26

# What nextlib has. (No demuxers, parsers and protocols: the app's player reads the files.)
DECODERS=vorbis,opus,flac,alac,pcm_mulaw,pcm_alaw,mp3,amrnb,amrwb,aac,ac3,eac3,dca,mlp,truehd
DECODERS+=,h264,hevc,mpeg2video,mpegvideo,vp8,vp9,libdav1d,pgssub,dvdsub,dvbsub

cd "$(dirname "$0")"
HERE=$PWD WORK=$PWD/build OUT=$PWD/out
JOBS=${JOBS:-$(getconf _NPROCESSORS_ONLN)}
[ $# -gt 0 ] || set -- arm64-v8a armeabi-v7a

NDK=${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_HOME:?ANDROID_HOME or ANDROID_NDK_HOME is needed}"/ndk/* | sort -V | tail -n 1)}
BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
[ -x "$BIN/clang" ] || { echo "No NDK in $NDK" >&2; exit 1; }

checksum() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
source_of() { # <folder> <sha256> <address>
    local file=$WORK/${3##*/}
    if [ ! -f "$file" ]; then
        curl -fsSL --retry 5 --retry-all-errors -o "$file.part" "$3" || { echo "No $3" >&2; exit 1; }
        mv "$file.part" "$file"
    fi
    [ "$(checksum "$file")" = "$2" ] || { echo "$file is not what it should be" >&2; rm -f "$file"; exit 1; }
    rm -rf "${WORK:?}/$1"
    tar -xf "$file" -C "$WORK"
}

for tool in meson ninja make patch curl; do
    command -v $tool >/dev/null || { echo "$tool is missing" >&2; exit 1; }
done
# (Nothing old is left for the app when this fails.)
for abi in "$@"; do rm -rf "${OUT:?}/$abi"; done

mkdir -p "$WORK"
source_of "ffmpeg-$VERSION" $SHA256 "https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz"
source_of "dav1d-$DAV1D" $DAV1D_SHA256 "https://downloads.videolan.org/pub/videolan/dav1d/$DAV1D/dav1d-$DAV1D.tar.xz"
for patch in "$HERE"/patches/*.patch; do
    patch -d "$WORK/ffmpeg-$VERSION" -p1 -s --no-backup-if-mismatch < "$patch"
done

for abi in "$@"; do
    case $abi in
        arm64-v8a)   clang=aarch64-linux-android$API;   family=aarch64; cpu=armv8-a ;;
        armeabi-v7a) clang=armv7a-linux-androideabi$API; family=arm;     cpu=armv7-a ;;
        *) echo "Only for ARM: $abi" >&2; exit 1 ;;
    esac
    lib=$WORK/$abi/lib
    rm -rf "${WORK:?}/$abi"
    mkdir -p "$lib/pkgconfig"

    # AV1. Inside libavcodec, not a library of its own.
    cat > "$WORK/$abi/cross.txt" <<END
[binaries]
c = '$BIN/$clang-clang'
ar = '$BIN/llvm-ar'
strip = '$BIN/llvm-strip'
[host_machine]
system = 'android'
cpu_family = '$family'
cpu = '$family'
endian = 'little'
END
    meson setup "$WORK/$abi/dav1d" "$WORK/dav1d-$DAV1D" --cross-file "$WORK/$abi/cross.txt" --prefix "$WORK/$abi" --libdir lib \
        --buildtype release --default-library static -Db_staticpic=true -Denable_tools=false -Denable_tests=false >/dev/null
    ninja -C "$WORK/$abi/dav1d" -j "$JOBS" install >/dev/null

    mkdir "$WORK/$abi/ffmpeg"
    cd "$WORK/$abi/ffmpeg"
    # (pkg-config is not on every machine, and there is one library to find.)
    printf '#!/bin/bash\ncase "$*" in *--exists*) ;; *--cflags*) echo "-I%s/include" ;; *--libs*) echo "-L%s/lib -ldav1d -lm" ;; esac\n' \
        "$WORK/$abi" "$WORK/$abi" > pkg-config
    chmod +x pkg-config
    "../../ffmpeg-$VERSION/configure" --prefix="$WORK/$abi" --extra-version=streamdl \
        --enable-cross-compile --target-os=android --arch=$family --cpu=$cpu \
        --cc="$BIN/$clang-clang" --cxx="$BIN/$clang-clang++" --nm="$BIN/llvm-nm" --ar="$BIN/llvm-ar" --ranlib="$BIN/llvm-ranlib" \
        --strip="$BIN/llvm-strip" --pkg-config="$PWD/pkg-config" \
        --extra-cflags="-O3" --extra-ldflags="-Wl,-z,max-page-size=16384" \
        --enable-shared --disable-static --disable-doc --disable-programs --disable-debug --disable-symver --disable-everything \
        --disable-avdevice --disable-avfilter --disable-network --disable-vulkan --disable-mediacodec --disable-jni \
        --enable-libdav1d --enable-decoder=$DECODERS > configure.txt || { tail -n 30 configure.txt ffbuild/config.log; exit 1; }
    # (The configuration is written into the libraries: without the folders of who built them.)
    sed -i.old 's|^#define FFMPEG_CONFIGURATION .*|#define FFMPEG_CONFIGURATION "android/ffmpeg/build.sh"|' config.h
    make -s -j "$JOBS" 2> make.txt || { grep -B 2 -A 5 'error' make.txt; exit 1; }
    make -s install >/dev/null
    mkdir "$WORK/$abi/out"
    for name in avcodec avformat avutil swresample swscale; do
        "$BIN/llvm-strip" --strip-unneeded -o "$WORK/$abi/out/lib$name.so" "$lib/lib$name.so"
    done
    cd "$HERE"
done
mkdir -p "$OUT"
for abi in "$@"; do mv "$WORK/$abi/out" "$OUT/$abi"; done
ls -l "$OUT"/*
