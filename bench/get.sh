# FFmpeg as it is (base) and with each patch of this folder
set -e
C=d65878e7c9faa64797dcbed7d0a9ba478ac559fe
curl -fsSL https://github.com/FFmpeg/FFmpeg/archive/$C.tar.gz | tar xz && mv FFmpeg-$C base
J=$(getconf _NPROCESSORS_ONLN)
with() { cp -R base $1 && patch -s -d $1 -p1 < ${2:-bench/$1.patch}; }
