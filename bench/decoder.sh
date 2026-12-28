#!/bin/bash
# Decoding of 10-bit HEVC with one thread, before and after
. bench/get.sh
with asm bench/asm9.patch
sudo apt-get update -qq && sudo apt-get install -yqq ffmpeg >/dev/null &
(curl -fsSL -o s.zip https://download.blender.org/demo/movies/ToS/ToS-4k-1920.mov.zip && unzip -p s.zip '*.mov' > src.mov) &
for v in base asm; do (cd $v && ./configure --disable-doc --disable-everything --disable-autodetect --enable-decoder=hevc,wrapped_avframe,rawvideo --enable-parser=hevc --enable-demuxer=hevc --enable-muxer=null,md5 --enable-encoder=wrapped_avframe,rawvideo --enable-protocol=file,pipe --enable-filter=scale,format,null >/dev/null && make -s -j$J ffmpeg >/dev/null 2>&1) & done
wait
lscpu | grep 'Model name'; cc --version | head -1
E="ffmpeg -v error -ss 60 -i src.mov -t 8 -an -sn -c:v libx265 -preset medium -pix_fmt yuv420p10le"
$E -b:v 5M -x265-params log-level=error film.hevc &
$E -b:v 15M -vf noise=alls=8:allf=t -x265-params log-level=error grain.hevc &
$E -b:v 5M -x265-params log-level=error:rect=1:amp=1:weightb=1 amp.hevc &
wait
for c in film grain amp; do
  a=$(asm/ffmpeg -v error -i $c.hevc -f md5 -); b=$(base/ffmpeg -v error -cpuflags 0 -i $c.hevc -f md5 -)
  [ "$a" = "$b" ] && echo "$c: the same pictures" || echo "$c: DIFFERENT pictures"
  for r in 1 2 3 4 5; do for v in base asm; do echo "DECODE,$c,$v,$($v/ffmpeg -hide_banner -benchmark -threads 1 -i $c.hevc -f null - 2>&1 | grep -o 'utime=[0-9.]*')"; done; done
done
