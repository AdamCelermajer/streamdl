ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
export NATIVES=$D/natives/macos-arm64
JOPT="-Dstreamdl.play=$PWD/clip.mkv"
export MPV_OPTS="profile=fast"
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
note() { echo "--- $1" >>"$OUT/log.txt"; }
app; sleep 9
key 'tell process "java" to set size of window 1 to {800, 600}'; key 'tell process "java" to set position of window 1 to {100, 60}'; sleep 1; shot 01-smaller
cliclick c:600,400; sleep 1; cliclick c:600,400
note hide; touch hide; sleep 1; cliclick m:500,300 m:510,310 c:520,320; sleep 0.5; key 'key code 124'; sleep 1; shot 02-hidden
note "full while hidden"; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 03-hidden-full; cliclick m:400,300 m:420,310
note show; rm hide; sleep 1; shot 04-shown-full
note back; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 05-back
note minimize; key 'keystroke "m" using {command down}'; sleep 3; shot 06-minimized
key 'tell process "Dock" to click UI element "java" of list 1'; sleep 3; shot 07-dock
key 'tell process "java" to set value of attribute "AXMinimized" of window 1 to false'; sleep 2;  shot 08-again
note "other app"; open -a TextEdit; sleep 3; shot 09-other
key 'tell process "java" to set frontmost to true'; sleep 2; shot 10-front
note escape; key 'key code 53'; sleep 2; shot 11-closed
note quit; key 'keystroke "q" using command down'; sleep 3; ps -p $APP && echo "still there"
grep -v "mvk\|VK_\|GPU\|WARN" "$OUT/log.txt" | tail -150; ls ~/Library/Logs/DiagnosticReports 2>/dev/null
