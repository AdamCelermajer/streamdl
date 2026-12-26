ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
export NATIVES=$D/natives/macos-arm64
JOPT="-Dstreamdl.play=$PWD/clip.mkv"
export MPV_OPTS="profile=fast"
app
for i in 1 2 3 4 5 6 7 8; do sleep 1; ./windows | tr '\n' ';'; echo; done
shot 1-playing; sleep 3; shot 2-later
cliclick m:600,500; sleep 0.5; shot 3-mouse
cliclick kp:space; sleep 1; shot 4-space
cliclick kd:ctrl,cmd t:f ku:ctrl,cmd; sleep 4; shot 5-full
cliclick kd:ctrl,cmd t:f ku:ctrl,cmd; sleep 4; shot 6-back
cliclick kp:esc; sleep 2; shot 7-closed
cliclick kd:cmd t:q ku:cmd; sleep 3; ps -p $APP && echo "still there"
tail -40 "$OUT/log.txt"; ls ~/Library/Logs/DiagnosticReports 2>/dev/null
grep -E "hwdec|hardware|Metal layer|HDR|Drop|VO:" "$OUT/mpv.txt" | tail -20
