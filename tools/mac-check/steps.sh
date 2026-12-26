ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=30 -f lavfi -i sine -t 120 -c:v h264_videotoolbox -b:v 8M -c:a aac clip.mkv
ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=3840x2160:r=24 -t 20 -pix_fmt yuv420p10le -c:v libx265 -preset ultrafast -b:v 60M -x265-params "log-level=none:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50):max-cll=1000,400" -tag:v hvc1 hdr.mkv; ls -la *.mkv
export NATIVES=$D/natives/macos-arm64
M="-Dstreamdl.mpv=log-file=$OUT/mpv.txt;msg-level=all=v;profile=fast"
key() { osascript -e "tell application \"System Events\" to $1" 2>&1; }
note() { echo "--- $1" >>"$OUT/log$N.txt"; }
W='window "StreamDL" of process "java"'
full() { key 'keystroke "f" using {control down, command down}'; sleep 4; }
N=0; JOPT=""; app; sleep 6
key "set size of $W to {700, 500}"; key "set position of $W to {200, 100}"; sleep 1; note full; full; note back; full; shot 01-no-player; key 'keystroke "q" using command down'; sleep 3; sed -n '/^---/,$p' "$OUT/log0.txt" | cut -c1-140
N=1; JOPT="-Dstreamdl.play=$PWD/clip.mkv $M"; app; sleep 9
key "set size of $W to {700, 500}"; key "set position of $W to {200, 100}"; sleep 1
note full; full; note back; full; shot 07-back
note minimize; key 'keystroke "m" using {command down}'; sleep 4; shot 11-minimized
key "set value of attribute \"AXMinimized\" of $W to false"; sleep 2;  shot 12-again; key 'key code 124'; sleep 0.5; shot 13-again-shown
note escape-in-full; key 'keystroke "f"'; sleep 4; cliclick m:500,300 m:520,310; sleep 0.5; cliclick c:22,30;  sleep 4; shot 15-closed-by-button
note close; key 'keystroke "w" using command down'; sleep 3; ps -p $APP && { echo "still there"; kill -9 $APP; }
grep "NOTE\|---\|KEYS" "$OUT/log1.txt" | tail -80
n=2
try() { N=$n; n=$((n+1)); app; sleep 10; echo "#### $1: $(grep -c "first picture" "$OUT/log$N.txt")"; if kill -0 $APP 2>/dev/null; then shot 2$N-hdr; grep VIDEO "$OUT/log$N.txt" | tail -2;  grep -E "Metal layer|HDR|Colorspace|Picked" "$OUT/mpv.txt" | grep -v VK_COLOR | tail -8; kill $APP; sleep 1; else tail -5 "$OUT/mpv.txt"; fi 2>&1; }
JOPT="-Dstreamdl.play=$PWD/hdr.mkv $M;tone-mapping=clip;gamut-mapping-mode=clip"; try "sdr"
JOPT="$JOPT;target-colorspace-hint=yes"; try "hint"
for u in expired self-signed wrong.host; do for o in no yes; do N=$n; n=$((n+1)); JOPT="-Dstreamdl.play=https://$u.badssl.com/ $M;tls-verify=$o"; app; sleep 7; kill $APP; echo "$u tls-verify $o"; grep -iE "tls|certif|recogn|failed to open|http:" "$OUT/mpv.txt" | tail -3; done; done
ls ~/Library/Logs/DiagnosticReports 2>/dev/null
