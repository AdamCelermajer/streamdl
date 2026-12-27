OUT=$1; mkdir -p "$OUT" "$RUNNER_TEMP/mpv"
gh run download 52034340304 -n StreamDL-macos-x64 -D dl; hdiutil attach -nobrowse -quiet -mountpoint "$RUNNER_TEMP/d" dl/*.dmg; ditto "$RUNNER_TEMP/d/StreamDL.app" "$RUNNER_TEMP/StreamDL.app"
curl -fsSL -o "$RUNNER_TEMP/mpv/a.zip" https://github.com/mpv-player/mpv/releases/download/v0.42.0/mpv-v0.42.0-macos-15-intel.zip; echo "2d2f34350ff844b6014c35f21ca142937275e19c0c673150a8564fcd2f3bfa14  $RUNNER_TEMP/mpv/a.zip" | shasum -a 256 -c
(cd "$RUNNER_TEMP/mpv"; unzip -qo a.zip; tar xf mpv.tar.gz); xattr -cr "$RUNNER_TEMP/mpv"; MPV=$(find "$RUNNER_TEMP/mpv" -path "*MacOS/mpv" | head -1)
F=$(python3 -c "import sys;sys.argv=['x','macos-x64'];sys.path.insert(0,'android/desktop/packaging');import machine;print(machine.ffmpeg())")
"$F" -v error -y -f lavfi -i testsrc2=s=1280x720:r=24:d=150,format=yuv420p10le -c:v libx265 -preset ultrafast -x265-params log-level=error clip.mkv
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
FULL='keystroke "f" using {control down, command down}'
list() { osascript -l JavaScript -e "ObjC.import('CoreGraphics'); JSON.stringify(ObjC.deepUnwrap(ObjC.castRefToObject(\$.CGWindowListCopyWindowInfo(1, 0))).filter(w => w.kCGWindowOwnerName == '$1' && w.kCGWindowLayer < 20).map(w => { const b = w.kCGWindowBounds; return [b.X, b.Y, b.Width, b.Height].join(',') }))"; }
# two pictures of the screen: is anything on it still moving? (the clock has no seconds: a small window that counts would be needed for the rest)
look() { screencapture -x "$OUT/$1.png"; sleep 2; screencapture -x "$OUT/$1-2.png"; echo "  $1: windows $(list "$2") $(cmp -s "$OUT/$1.png" "$OUT/$1-2.png" && echo "two equal pictures" || echo "the picture moves")"; }
echo "=== TextEdit"; touch a.txt; open -a TextEdit a.txt; sleep 5; look te-1 TextEdit; key "$FULL"; sleep 6; look te-2-full TextEdit; key "$FULL"; sleep 5; look te-3-back TextEdit; pkill -9 TextEdit; sleep 2
echo "=== mpv"; MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS=0 "$MPV" --no-config --profile=fast --log-file="$OUT/mpv.txt" clip.mkv >/dev/null 2>&1 & sleep 9; look mpv-1 mpv; key 'keystroke "f"'; sleep 6; look mpv-2-full mpv; key 'keystroke "f"'; sleep 5; look mpv-3-back mpv; pkill -9 -x mpv; sleep 3
app() { open -n -a "$RUNNER_TEMP/StreamDL.app" --env "JAVA_TOOL_OPTIONS=-Dstreamdl.fake=true -Dstreamdl.times=true -Dstreamdl.home=$RUNNER_TEMP/$1 $2" --stdout "$OUT/$1.txt" --stderr "$OUT/$1.txt" --args home; sleep 14; }
closing() { key 'keystroke "q" using command down'; for i in $(seq 1 12); do pgrep -f MacOS/StreamDL >/dev/null || { echo "  ended after $i s"; return; }; sleep 1; done; echo "  does not end"; sample "$(pgrep -f MacOS/StreamDL | head -1)" 2 -file "$OUT/$1-end.sample" >/dev/null 2>&1; pkill -9 -f MacOS/StreamDL; sleep 2; }
echo "=== StreamDL, no video"; app novideo ""; look sd-1 StreamDL; key "$FULL"; sleep 6; look sd-2-full StreamDL; key "$FULL"; sleep 5; look sd-3-back StreamDL; closing novideo
echo "=== StreamDL, video"; app video "-Dstreamdl.play=$PWD/clip.mkv"; look sv-1 StreamDL; key 'keystroke "f"'; sleep 6; look sv-2-full StreamDL; sample "$(pgrep -f MacOS/StreamDL | head -1)" 2 -file "$OUT/full.sample" >/dev/null 2>&1; key 'key code 53'; sleep 5; look sv-3-back StreamDL; closing video; grep "^VIDEO" "$OUT/video.txt" | cut -d' ' -f1-7 | tail -5
for f in full video-end novideo-end; do [ -f "$OUT/$f.sample" ] && { echo "=== $f"; grep -A28 "main-thread\|Thread_.*AppKit" "$OUT/$f.sample" | head -60 | cut -c1-170; }; done; ls ~/Library/Logs/DiagnosticReports; true
