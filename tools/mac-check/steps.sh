ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=3840x2160:r=24 -t 30 -pix_fmt yuv420p10le -c:v libx265 -preset ultrafast -b:v 60M -x265-params "log-level=none:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50):max-cll=1000,400" -tag:v hvc1 hdr.mkv; ls -la *.mkv
export NATIVES=$D/natives/macos-arm64
export MPV_OPTS="profile=fast"
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
note() { echo "--- $1" >>"$OUT/log.txt"; }
JOPT="-Dstreamdl.play=$PWD/clip.mkv"
app; sleep 9
W='window "StreamDL" of process "java"'
key "set size of $W to {700, 500}"; key "set position of $W to {200, 100}"; sleep 1; shot 03-smaller
note full; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 05-full
note right; key 'key code 124'; sleep 1; shot 06-full-shown
note back; key 'keystroke "f" using {control down, command down}'; sleep 4; shot 07-back
note f; key 'keystroke "f"'; sleep 4; shot 09-f; key 'key code 53'; sleep 4; shot 10-esc
note minimize; key 'keystroke "m" using {command down}'; sleep 3; shot 11-minimized
key "set value of attribute \"AXMinimized\" of $W to false"; sleep 2;  shot 12-again; key 'key code 124'; sleep 0.5; shot 13-again-shown
note escape-in-full; key 'keystroke "f"'; sleep 4; cliclick m:500,300 m:520,310; sleep 0.5; cliclick c:22,30;  sleep 4; shot 15-closed-by-button
note close; key 'keystroke "w" using command down'; sleep 3; ps -p $APP && echo "still there"
grep -v "mvk\|VK_\|GPU\|WARN\|MOUSE\|VIDEO\|EVENT" "$OUT/log.txt" | tail -80
N=2; JOPT="-Dstreamdl.play=$PWD/hdr.mkv"; app; sleep 14; shot 20-hdr; key 'keystroke "q" using command down'; sleep 3; ps -p $APP && kill $APP
grep "VIDEO\|TIME" "$OUT/log2.txt"; grep -E "Metal layer|HDR|Colorspace|hardware|target|swapchain" "$OUT/mpv.txt" | tail -40
N=3; URL=https://raw.githubusercontent.com/mdn/learning-area/main/html/multimedia-and-embedding/video-and-audio-content/rabbit320.mp4
for o in no yes "yes tls-ca-file=/etc/ssl/cert.pem"; do export MPV_OPTS="profile=fast tls-verify=$o"; JOPT="-Dstreamdl.play=$URL"; app; sleep 9; kill $APP; echo "tls-verify $o: $(grep -c "first picture" "$OUT/log3.txt")"; grep -iE "tls|certif" "$OUT/mpv.txt" | tail -4; done
ls ~/Library/Logs/DiagnosticReports 2>/dev/null
