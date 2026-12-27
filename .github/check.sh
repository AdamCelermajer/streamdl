OUT=$1; SYSTEM=$2; mkdir -p "$OUT"; REPORTS=~/Library/Logs/DiagnosticReports
echo "=== the machine"; sw_vers; sysctl -n machdep.cpu.brand_string; system_profiler SPDisplaysDataType
cat >"$RUNNER_TEMP/metal.swift" <<'S'
import Metal
import Foundation
let all = MTLCopyAllDevices(); print("devices", all.count)
for d in all {
  print(d.name, "headless", d.isHeadless, "low", d.isLowPower, "removable", d.isRemovable, "unified", d.hasUnifiedMemory, "id", d.registryID)
  let f: [(String, MTLGPUFamily)] = [("common1", .common1), ("common2", .common2), ("common3", .common3), ("mac2", .mac2), ("metal3", .metal3), ("apple1", .apple1), ("apple5", .apple5), ("apple7", .apple7)]
  print("families", f.filter { d.supportsFamily($0.1) }.map { $0.0 })
  print("argument buffers", d.argumentBuffersSupport.rawValue, "max buffer", d.maxBufferLength, "raster order", d.areRasterOrderGroupsSupported, "samplers", d.maxArgumentBufferSamplerCount)
}
if CommandLine.arguments.count > 1, let d = all.first {
  let a = MTLArgumentDescriptor(); a.dataType = .pointer; a.index = 0; a.access = .readOnly
  setbuf(stdout, nil); print("making an argument encoder"); let e = d.makeArgumentEncoder(arguments: [a]); print("made, length", e?.encodedLength ?? -1)
}
print("default", MTLCreateSystemDefaultDevice()?.name ?? "none")
S
swiftc -o "$RUNNER_TEMP/metal" "$RUNNER_TEMP/metal.swift" 2>&1 | grep error; echo "=== metal"; "$RUNNER_TEMP/metal"; "$RUNNER_TEMP/metal" x; echo "exit $?"
F=$(python3 -c "import sys;sys.argv=['x','$SYSTEM'];sys.path.insert(0,'android/desktop/packaging');import machine;print(machine.ffmpeg())")
"$F" -v error -y -f lavfi -i testsrc2=s=1280x720:r=24:d=60,format=yuv420p10le -c:v libx265 -preset ultrafast -x265-params log-level=error clip.mkv
"$F" -v error -y -f lavfi -i testsrc2=s=1280x720:r=24:d=60,format=yuv420p -c:v libx264 -preset ultrafast h264.mkv; ls -la *.mkv
(cd android; bash ./gradlew -p desktop --console=plain -q createDistributable) 2>&1 | grep -v "^w:"
APP=$PWD/android/desktop/build/compose/binaries/main/app/StreamDL.app/Contents/MacOS/StreamDL
report() { # the newest crash report, in short
  sleep 4; local f; f=$(ls -t $REPORTS/*.ips 2>/dev/null | head -1); [ -n "$f" ] || { echo "no report"; return; }
  cp "$f" "$OUT/$1.ips"; mv "$f" "$RUNNER_TEMP/"; python3 - "$OUT/$1.ips" <<'P'
import json,sys
t=open(sys.argv[1]).read().split('\n',1); d=json.loads(t[1]); im=d['usedImages']
print(d.get('exception'), d.get('termination'), d.get('asi'))
th=d['threads'][d['faultingThread']]; print('thread', d['faultingThread'], th.get('name'), th.get('queue'))
for f in th['frames'][:24]: print('   ', im[f['imageIndex']].get('name'), f.get('symbol'), f.get('symbolLocation'), hex(f['imageOffset']))
P
}
N=0
app() { # name, clip, options of mpv; EXTRA=environment
  N=$((N+1)); echo; echo "=== $N app: $1"; local log="$OUT/$N.txt"
  env $EXTRA JAVA_TOOL_OPTIONS="-Dstreamdl.fake=true -Dstreamdl.times=true -Dstreamdl.home=$RUNNER_TEMP/h$N -Dstreamdl.play=$PWD/$2 -Dstreamdl.mpv=log-file=$OUT/$N.mpv.txt;msg-level=all=v;$3" "$APP" home >"$log" 2>&1 & local pid=$!
  for i in $(seq 1 25); do sleep 1; kill -0 $pid 2>/dev/null || break; grep -q "^VIDEO" "$log" && break; done
  if kill -0 $pid 2>/dev/null; then screencapture -x "$OUT/$N.png"; grep "first picture" "$log"; grep "^VIDEO" "$log" | tail -1 | cut -c1-200; kill -9 $pid; else wait $pid; echo "CRASHED, exit $?"; grep -v "VK_" "$log" | tail -4 | cut -c1-300; tail -6 "$OUT/$N.mpv.txt" | cut -c1-200; report "$N"; fi
}
"$F" -v error -y -f lavfi -i testsrc2=s=3840x2160:r=24:d=12,format=yuv420p10le -c:v libx265 -preset ultrafast -x265-params "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:max-cll=1000,400" hdr.mkv
app "as a user has it" clip.mkv ""
app "HDR as a user has it" hdr.mkv ""
echo; echo "=== mpv's own release"
case $(uname -m) in x86_64) Z=macos-15-intel S=2d2f34350ff844b6014c35f21ca142937275e19c0c673150a8564fcd2f3bfa14 ;; *) Z=macos-26-arm S=81bffbda01d69eec566ee3f576a2d0089447ba4b21dece3954f08109d5435ce1 ;; esac
mkdir -p "$RUNNER_TEMP/mpv"; curl -fsSL -o "$RUNNER_TEMP/mpv/a.zip" https://github.com/mpv-player/mpv/releases/download/v0.42.0/mpv-v0.42.0-$Z.zip; echo "$S  $RUNNER_TEMP/mpv/a.zip" | shasum -a 256 -c
(cd "$RUNNER_TEMP/mpv"; unzip -qo a.zip; for t in *.tar*; do [ -f "$t" ] && tar xf "$t"; done; ls); MPV=$(find "$RUNNER_TEMP/mpv" -path "*MacOS/mpv" | head -1); xattr -cr "$RUNNER_TEMP/mpv"; "$MPV" --version | head -2
plain() { N=$((N+1)); echo; echo "=== $N plain mpv: $EXTRA $*"; env $EXTRA "$MPV" --no-config --msg-level=all=v --log-file="$OUT/$N.mpv.txt" --length=6 "$@" >"$OUT/$N.txt" 2>&1 & local pid=$!
  sleep 8; screencapture -x "$OUT/$N.png"; for i in $(seq 1 15); do kill -0 $pid 2>/dev/null || break; sleep 1; done; kill -0 $pid 2>/dev/null && { echo "still there"; kill -9 $pid; }
  wait $pid; local c=$?; echo "exit $c"; grep -aE "VO: \[|Using hardware|Exiting" "$OUT/$N.mpv.txt" | tail -4 | cut -c1-200; [ $c -lt 128 ] || report "$N"; }
plain clip.mkv; plain --profile=fast clip.mkv
export EXTRA=MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS=0; plain clip.mkv; plain hdr.mkv; EXTRA=
if [ "$SYSTEM" = macos-arm64 ]; then echo; echo "=== without Metal"
  sed -i '' 's/invokePointer(emptyArray()) ?: return@lazy null/invokePointer(emptyArray()).let { return@lazy null }/' android/desktop/src/main/kotlin/dev/streamdl/app/desktop/player/mac/MpvWindowSurface.kt; git diff --stat
  (cd android; bash ./gradlew -p desktop --console=plain -q createDistributable) 2>&1 | grep -v "^w:"; app "no Metal device" clip.mkv ""; fi
true
