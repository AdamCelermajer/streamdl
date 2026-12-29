#!/bin/bash
# libmpv for Linux: libmpv.sh <folder>. Runs in the image of the Dockerfile beside it (natives.sh does that): everything of parts.txt is
# fetched and built into one library that needs only what each desktop has, from glibc 2.35 (Ubuntu 22.04, Debian 12) on.
# The driver of the graphics card, Vulkan, VA-API, Wayland, X11 and the sound servers are always the system's own.
set -euo pipefail
HERE=$(dirname "$(realpath "$0")"); W=$(realpath "$1"); S=$W/src; P=$W/prefix; O=$W/obj; mkdir -p $S $P $O $W/done; J=${J:-$(nproc)}
export PKG_CONFIG_PATH=$P/lib/pkgconfig:$P/share/pkgconfig:$P/lib/x86_64-linux-gnu/pkgconfig PATH=$P/bin:$PATH
export LIBRARY_PATH=$P/lib
export CFLAGS="-O2 -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -I$P/include" CXXFLAGS="-O2 -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -I$P/include" LDFLAGS="-L$P/lib"
git config --global --add safe.directory '*'
step(){ [ -e $W/done/$1 ] && return 0; echo "=== $1 $(date +%T)"; shift 0; "do_$1" > $O/$1.log 2>&1 && touch $W/done/$1 || { echo "FAILED $1"; tail -40 $O/$1.log; exit 1; }; }
ms(){ n=$1; shift; rm -rf $O/$n; meson setup $O/$n $S/$n --prefix=$P --libdir=lib --buildtype=release -Doptimization=2 --default-library=static -Db_staticpic=true --wrap-mode=nodownload "$@" && ninja -j$J -C $O/$n install; }
cm(){ n=$1; shift; rm -rf $O/$n; cmake -G Ninja -S $S/$n -B $O/$n -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_INSTALL_LIBDIR=lib -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON "$@" && ninja -j$J -C $O/$n install; }
do_vkh(){ cm vkh; }
# (Only to link with: what runs is the system's own.)
do_wayland(){ rm -rf $O/wayland; meson setup $O/wayland $S/wayland --prefix=$P --libdir=lib --buildtype=release -Dtests=false -Ddocumentation=false -Ddtd_validation=false -Dlibraries=true && ninja -j$J -C $O/wayland install; }
do_waylandp(){ ms waylandp -Dtests=false; }
do_vkl(){ rm -rf $O/vkl; cmake -G Ninja -S $S/vkl -B $O/vkl -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_INSTALL_LIBDIR=lib -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTS=OFF -DVULKAN_HEADERS_INSTALL_DIR=$P -DBUILD_WSI_DIRECTFB_SUPPORT=OFF && ninja -j$J -C $O/vkl install; }
do_pipewire(){ rm -rf $O/pipewire; meson setup $O/pipewire $S/pipewire --prefix=$P --libdir=lib --buildtype=release --auto-features=disabled -Dsession-managers= -Dspa-plugins=enabled -Dsupport=enabled -Dexamples=disabled -Dtests=disabled -Dlegacy-rtkit=false -Dflatpak=disabled -Ddbus=disabled && ninja -j$J -C $O/pipewire install; }
do_nvh(){ make -C $S/nvh PREFIX=$P install; }
do_freetype(){ ms freetype -Dbrotli=disabled -Dbzip2=disabled -Dharfbuzz=disabled -Dpng=disabled -Dzlib=system; }
do_fribidi(){ ms fribidi -Ddocs=false -Dbin=false -Dtests=false; }
do_harfbuzz(){ ms harfbuzz -Dfreetype=enabled -Dglib=disabled -Dgobject=disabled -Dcairo=disabled -Dicu=disabled -Dtests=disabled -Ddocs=disabled -Dutilities=disabled; }
do_unibreak(){ cd $S/unibreak; NOCONFIGURE=1 ./autogen.sh || autoreconf -fi; ./configure --prefix=$P --disable-shared --enable-static --with-pic; make -j$J install; }
do_libass(){ ms libass -Dfontconfig=enabled -Dasm=enabled -Dlibunibreak=enabled -Drequire-system-font-provider=true; }
do_lcms(){ ms lcms -Dtests=disabled -Dutils=false; }
do_openssl(){ rm -rf $O/openssl; mkdir $O/openssl; cd $O/openssl; $S/openssl/Configure linux-x86_64 --prefix=$P --libdir=lib --openssldir=/etc/ssl no-shared no-tests no-apps no-docs no-legacy no-engine no-module no-ssl3 no-weak-ssl-ciphers no-comp no-cmp no-cms no-ts no-srp no-psk no-idea no-seed no-camellia no-aria no-whirlpool no-md4 -fPIC -ffunction-sections -fdata-sections; make -j$J build_libs; make install_dev; }
do_libxml2(){ cm libxml2 -DLIBXML2_WITH_PYTHON=OFF -DLIBXML2_WITH_TESTS=OFF -DLIBXML2_WITH_PROGRAMS=OFF -DLIBXML2_WITH_ICONV=ON -DLIBXML2_WITH_ZLIB=OFF; }
do_uchardet(){ cm uchardet -DBUILD_BINARY=OFF -DCMAKE_POLICY_VERSION_MINIMUM=3.5; }
do_dav1d(){ ms dav1d -Denable_tools=false -Denable_tests=false; }
do_glslang(){ cm glslang -DENABLE_OPT=OFF -DENABLE_GLSLANG_BINARIES=OFF -DGLSLANG_TESTS=OFF -DENABLE_HLSL=OFF -DBUILD_EXTERNAL=OFF; }
do_libplacebo(){ ms libplacebo -Dvulkan=enabled -Dvulkan-registry=$P/share/vulkan/registry/vk.xml -Dopengl=enabled -Dglslang=enabled -Dshaderc=disabled -Dlcms=enabled -Ddovi=enabled -Dlibdovi=disabled -Ddemos=false -Dunwind=disabled -Dxxhash=disabled && sed -i 's/ -ldl$/ -ldl -l:libstdc++.a -lm/' $P/lib/pkgconfig/libplacebo.pc; }
do_ffmpeg(){ rm -rf $O/ffmpeg; mkdir $O/ffmpeg; cd $O/ffmpeg; $S/ffmpeg/configure --prefix=$P --cc=gcc --enable-pic --disable-debug --disable-programs --disable-doc --disable-avdevice --enable-static --disable-shared --pkg-config-flags=--static \
  --extra-cflags="-I$P/include -ffunction-sections -fdata-sections" --extra-ldflags="-L$P/lib" \
  --enable-version3 --enable-openssl --enable-libxml2 --enable-libdav1d --enable-zlib --disable-bzlib --disable-lzma --enable-vulkan --enable-libdrm --enable-vaapi --enable-ffnvcodec --enable-nvdec --enable-cuvid --disable-nvenc --disable-vdpau --disable-libxcb --disable-xlib --disable-sdl2 --disable-alsa \
  --disable-encoders --enable-encoder=ac3,png,mjpeg --disable-muxers --enable-muxer=spdif,matroska,null --disable-filters --enable-filter=scale,format,aformat,aresample,atempo,pan,volume,yadif,bwdif,bwdif_vulkan,deinterlace_vaapi,scale_vaapi,hwdownload,hwupload,hwmap,anull,null,copy,crop,loudnorm,dynaudnorm,acompressor,alimiter,equalizer,buffer,buffersink,abuffer,abuffersink --disable-indevs --disable-outdevs; make -j$J install; }
do_mpv(){ gcc -O2 -fPIC -fvisibility=hidden -Wall $(pkg-config --cflags libpipewire-0.3 wayland-client) -c "$HERE/older.c" -o $O/older.o; ms mpv --default-library=shared -Dprefer_static=false -Dgpl=true -Dcplayer=false -Dlibmpv=true -Dbuild-date=false -Dcplugins=disabled -Dlua=disabled -Djavascript=disabled -Dlibbluray=disabled -Dlibarchive=disabled -Dlibcurl=disabled -Djpeg=disabled -Dsubrandr=disabled -Duchardet=enabled -Dlcms2=enabled \
  -Drubberband=disabled -Dvapoursynth=disabled -Dzimg=disabled -Dlibavdevice=disabled -Dalsa=enabled -Dpulse=enabled -Dpipewire=${PIPEWIRE:-enabled} -Djack=disabled -Dsndio=disabled -Doss-audio=disabled -Dvulkan=enabled -Dvaapi=enabled -Dwayland=enabled -Dx11=enabled -Dxv=disabled -Dvdpau=disabled -Dcaca=disabled -Dsixel=disabled -Dshaderc=disabled -Dspirv-cross=disabled -Ddrm=disabled -Dgl=enabled -Degl-x11=enabled -Degl-wayland=enabled -Dcuda-hwaccel=enabled -Dcuda-interop=enabled -Dmanpage-build=disabled \
  "-Dc_link_args=['$O/older.o','-static-libgcc','-static-libstdc++','-Wl,--gc-sections','-Wl,--exclude-libs,ALL','-Wl,-Bsymbolic','-L$P/lib']" "-Dcpp_link_args=['-static-libgcc','-static-libstdc++','-L$P/lib']"; }
while read -r name address commit; do
    [[ -z $name || $name = \#* || -e $S/$name/.git/whole ]] && continue
    echo "=== $name"; git init -q "$S/$name"; cd "$S/$name"
    git fetch -q --depth 1 "$address" "$commit"; git checkout -qf FETCH_HEAD
    # (Of the others only their tests need theirs.)
    [ $name != libplacebo ] || git submodule --quiet update --init --depth 1
    touch .git/whole; cd "$W"
done < "$HERE/parts.txt"
for s in vkh vkl wayland waylandp pipewire nvh freetype fribidi harfbuzz unibreak libass lcms openssl libxml2 uchardet dav1d glslang libplacebo ffmpeg mpv; do step $s; done
# (Parts of ZVBI and others under the GPL version 2 only do not go with the LGPL version 3 of FFmpeg here: none is asked for above.)
strip --strip-unneeded -o "$W/libmpv.so" "$(readlink -f $O/mpv/libmpv.so)"
