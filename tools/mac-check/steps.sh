ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
export NATIVES=$D/natives/macos-arm64
JOPT="-Dstreamdl.play=$PWD/clip.mkv"
export MPV_OPTS="profile=fast"
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
app; sleep 9
shot 1-playing
key 'key code 49'; sleep 1; shot 2-space
key 'key code 49'; cliclick c:600,400; sleep 1; shot 3-click
cliclick c:600,400; sleep 1
key 'keystroke "f" using {control down, command down}'; sleep 4; shot 4-full
key 'key code 124'; sleep 1; shot 5-full-right
key 'keystroke "f" using {control down, command down}'; sleep 4; shot 6-back
key 'keystroke "m" using {command down}'; sleep 3; shot 7-minimized
open -b com.apple.finder; osascript -e 'tell application "System Events" to tell process "Dock" to click UI element "StreamDL" of list 1' || osascript -e 'tell application "System Events" to tell process "Dock" to name of every UI element of list 1'; sleep 3; shot 8-again
key 'key code 53'; sleep 2; shot 9-closed
key 'keystroke "q" using command down'; sleep 3; ps -p $APP && echo "still there"
grep -v "mvk\|VK_" "$OUT/log.txt" | tail -150; ls ~/Library/Logs/DiagnosticReports 2>/dev/null
grep -E "hwdec|hardware|Drop|VO:" "$OUT/mpv.txt" | tail -20
