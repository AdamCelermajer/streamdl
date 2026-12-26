#!/bin/bash
# Starts the app with a video on the runner's screen and takes pictures: run.sh <steps file>
OUT=$RUNNER_TEMP/out; mkdir -p "$OUT"; cd "$RUNNER_TEMP"
D=$GITHUB_WORKSPACE/android/desktop
[ -x windows ] || swiftc -O -o windows "$GITHUB_WORKSPACE/tools/mac-check/windows.swift"
shot() { screencapture -x "$OUT/$1.png" || echo "no picture"; sips -Z 1400 "$OUT/$1.png" >/dev/null; echo "== $1"; ./windows java; }
app() { java -Dstreamdl.fake=true -Dstreamdl.home="$RUNNER_TEMP/home" -Dstreamdl.times=true -Dstreamdl.natives="$NATIVES" $JOPT -cp "$D/build/app/*" dev.streamdl.app.desktop.MainKt "$@" >"$OUT/log$N.txt" 2>&1 & APP=$!; }
. "$1"
