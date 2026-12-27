OUT=$1; mkdir -p "$OUT"; REPORTS=~/Library/Logs/DiagnosticReports
(HOMEBREW_NO_AUTO_UPDATE=1 HOMEBREW_NO_INSTALL_CLEANUP=1 perl -e 'alarm 1200; exec @ARGV' brew install --quiet mpv >"$OUT/brew.txt" 2>&1; echo "brew $?" >>"$OUT/brew.txt") &
echo "=== the machine"; sw_vers; sysctl -n machdep.cpu.brand_string; system_profiler SPDisplaysDataType
cat >"$RUNNER_TEMP/metal.swift" <<'S'
import Metal
let all = MTLCopyAllDevices(); print("devices", all.count)
for d in all {
  print(d.name, "headless", d.isHeadless, "low", d.isLowPower, "removable", d.isRemovable, "unified", d.hasUnifiedMemory, "id", d.registryID)
  let f: [(String, MTLGPUFamily)] = [("common1", .common1), ("common2", .common2), ("common3", .common3), ("mac2", .mac2), ("metal3", .metal3), ("apple1", .apple1), ("apple5", .apple5), ("apple7", .apple7)]
  print("families", f.filter { d.supportsFamily($0.1) }.map { $0.0 })
  print("argument buffers", d.argumentBuffersSupport.rawValue, "max buffer", d.maxBufferLength, "raster order", d.areRasterOrderGroupsSupported, "samplers", d.maxArgumentBufferSamplerCount)
}
print("default", MTLCreateSystemDefaultDevice()?.name ?? "none")
S
swiftc -o "$RUNNER_TEMP/metal" "$RUNNER_TEMP/metal.swift" 2>&1 | grep error; echo "=== metal"; "$RUNNER_TEMP/metal"
F=$(python3 -c "import sys;sys.argv=['x','macos-x64'];sys.path.insert(0,'android/desktop/packaging');import machine;print(machine.ffmpeg())")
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
app "as it is" clip.mkv ""
app "profile=fast" clip.mkv "profile=fast"
app "fast, clip" clip.mkv "profile=fast;tone-mapping=clip;gamut-mapping-mode=clip"
app "no hwdec" clip.mkv "profile=fast;hwdec=no"
app "h264, no hwdec" h264.mkv "profile=fast;hwdec=no"
app "vo=gpu" clip.mkv "vo=gpu;profile=fast;hwdec=no"
EXTRA="MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS=0" app "no argument buffers" clip.mkv "profile=fast"
EXTRA="MVK_CONFIG_USE_MTLHEAP=0 MVK_CONFIG_SYNCHRONOUS_QUEUE_SUBMITS=1 MVK_CONFIG_PREFILL_METAL_COMMAND_BUFFERS=0" app "no heaps" clip.mkv "profile=fast"
app "force-window only, no video" nothing.mkv "profile=fast"
echo; echo "=== waiting for brew"; wait %1; tail -4 "$OUT/brew.txt"
if which mpv; then mpv --version | head -3; brew list --versions molten-vk mpv libplacebo vulkan-loader
  plain() { N=$((N+1)); echo; echo "=== $N plain mpv: $*"; mpv --no-config --msg-level=all=v --log-file="$OUT/$N.mpv.txt" --length=6 "$@" clip.mkv >"$OUT/$N.txt" 2>&1 & local pid=$!
    sleep 7; screencapture -x "$OUT/$N.png"; for i in $(seq 1 12); do kill -0 $pid 2>/dev/null || break; sleep 1; done; kill -0 $pid 2>/dev/null && { echo "still there"; kill -9 $pid; }
    wait $pid; local c=$?; echo "exit $c"; grep -aE "VO: |hwdec|Exiting|Device Name|error" "$OUT/$N.mpv.txt" | tail -8 | cut -c1-200; [ $c -lt 128 ] || report "$N"; }
  plain; plain --profile=fast; plain --profile=fast --hwdec=no; plain --profile=fast --vo=gpu --hwdec=no; plain --profile=fast --hwdec=auto-safe; plain --vo=gpu --gpu-context=cocoa --gpu-api=opengl
fi
true
