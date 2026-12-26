ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
export NATIVES=$D/natives/macos-arm64
JOPT="-Dstreamdl.play=$PWD/clip.mkv"
export MPV_OPTS="profile=fast"
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
note() { echo "--- $1" >>"$OUT/log.txt"; }
app; sleep 9
W='window "StreamDL" of process "java"'
key "set size of $W to {800, 600}"; key "set position of $W to {100, 60}"; sleep 1; shot 01-smaller-hidden
cliclick m:500,300 m:510,310; sleep 1; shot 02-moved-mouse
key "set size of $W to {700, 500}"; key "set position of $W to {200, 100}"; sleep 1; shot 03-smaller-shown
note space; key 'key code 49'; sleep 1; shot 04-space; key 'key code 49'; sleep 4
note full; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 05-full
note right; key 'key code 124'; sleep 1; shot 06-full-shown
note back; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 07-back
[ "$(./windows | grep -c -- ' 0,0 1024x768')" -gt 0 ] && { note native; touch toggle; sleep 4; shot 08-native-back; }
note f; key 'keystroke "f"'; sleep 4; shot 09-f; key 'key code 53'; sleep 4; shot 10-esc
note minimize; key 'keystroke "m" using {command down}'; sleep 3; shot 11-minimized
key "set value of attribute \"AXMinimized\" of $W to false"; sleep 2;  shot 12-again
note "other app"; open -a TextEdit; sleep 3; shot 13-other
key 'set frontmost of process "java" to true'; sleep 2; shot 14-front
note escape; key 'key code 53'; sleep 2; shot 15-closed
note quit; key 'keystroke "q" using command down'; sleep 3; ps -p $APP && echo "still there"
grep -v "mvk\|VK_\|GPU\|WARN\|MOUSE" "$OUT/log.txt" | tail -150; ls ~/Library/Logs/DiagnosticReports 2>/dev/null
