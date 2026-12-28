#!/bin/bash
# Speed of the 10-bit HEVC filters by FFmpeg's own checkasm: C, the intrinsics of the app, assembly
. bench/get.sh
curl -fsSL -o app.patch https://raw.githubusercontent.com/AdamCelermajer/streamdl/master/android/ffmpeg/patches/0001-hevc-10-bit-neon.patch
with app app.patch
for p in bench/*.patch; do with $(basename $p .patch); done
V="app $(cd bench; ls *.patch | sed s/.patch//)"
build() { cd $1 && ./configure --cc=$2 --disable-doc --disable-programs --disable-everything --disable-autodetect --enable-decoder=hevc >/dev/null && make -s -j$J tests/checkasm/checkasm >/dev/null 2>&1; }
for v in $V; do (build $v cc) & done; wait
[ $(uname) = Darwin ] && { sysctl -n machdep.cpu.brand_string; S=sudo; } || lscpu | grep 'Model name'
cc --version | head -1
for v in $V; do
  for s in 1 2 3; do $v/tests/checkasm/checkasm --test=hevc_pel $s 2>&1 | tail -1; done
  (cd $v && cc -O2 -w -I. -DHAVE_AV_CONFIG_H ../bench/strict.c -o strict libavcodec/libavcodec.a libavutil/libavutil.a -lm -lpthread && for p in 0 1 2 3; do ./strict 7 10 $p 4 $([ $v = app ] && echo 8) | tail -1 & done; wait
   cc -O2 -w -I. -DHAVE_AV_CONFIG_H ../bench/time.c -o time libavcodec/libavcodec.a libavutil/libavutil.a -lm -lpthread && ./time $v) || true
done
for r in 1 2 3; do for v in $V; do
  [ $r = 1 ] && $S $v/tests/checkasm/checkasm --bench --duration=100 --test=hevc_pel '--function=put_hevc_pel*h4_10' 1 2>&1 | grep -E 'Timing|CPU|nsecs|cycles' | sed 's/^/# /'
  $S $v/tests/checkasm/checkasm --bench --csv --duration=5000 --test=hevc_pel '--function=*_10' 1 2>/dev/null | grep , | sed "s/^/BENCH,$v,$r,/"
done; done
# as checkasm prints it
$S asm/tests/checkasm/checkasm --bench --duration=5000 --test=hevc_pel '--function=*_10' 1 2>/dev/null | grep -E "_(c|neon):" | sed "s/^/RAW /" || true
