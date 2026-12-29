#!/bin/bash
# The parts that decode films where the system's driver leaves that out although the card can: drivers.sh <folder> amd|intel.
# Runs in the image of the Dockerfile beside it (natives.sh does that). Each is one file for libva, with nothing else in it than
# decoders: no encoders, no other programs for the card, no LLVM. Both need only the C library.
set -euo pipefail
HERE=$(dirname "$(realpath "$0")"); W=$(realpath "$1"); S=$W/src; P=$W/prefix-$2; O=$W/obj-$2; mkdir -p "$S" "$P" "$O" "$W/video-driver"; J=${J:-$(nproc)}
export PKG_CONFIG_PATH=$P/lib/pkgconfig PATH=$P/bin:$PATH LIBRARY_PATH=$P/lib
git config --global --add safe.directory '*'
. "$HERE/fetch.sh"
quietly() { "$@" > "$O/log.txt" 2>&1 || { tail -40 "$O/log.txt" | cut -c1-400; exit 1; }; }

amd() { # Mesa's radeonsi
    fetch mesa drm
    # (Both have a table of handles with functions of the same names.)
    [ -e "$P/lib/libdrm_amdgpu.a" ] || { quietly meson setup $O/drm $S/drm --prefix=$P --libdir=lib --buildtype=release --default-library=static -Db_staticpic=true \
        -Damdgpu=enabled -Dradeon=enabled -Dintel=disabled -Dnouveau=disabled -Dvmwgfx=disabled -Dcairo-tests=disabled -Dman-pages=disabled -Dtests=false \
        "-Dc_args=['-Dhandle_table_insert=drm_handle_table_insert','-Dhandle_table_remove=drm_handle_table_remove','-Dhandle_table_lookup=drm_handle_table_lookup','-Dhandle_table_fini=drm_handle_table_fini']"
        quietly ninja -C $O/drm install; }
    local sections="'-ffunction-sections','-fdata-sections'" link="'-static-libgcc','-static-libstdc++','-Wl,--gc-sections'"
    [ -e "$O/mesa/build.ninja" ] || quietly meson setup $O/mesa $S/mesa --prefix=$P --libdir=lib --buildtype=release -Doptimization=s -Db_ndebug=true --wrap-mode=nodownload \
        -Dgallium-drivers=radeonsi -Dvulkan-drivers= -Dplatforms= -Dllvm=disabled -Dgallium-va=enabled -Dvideo-codecs=h264dec,h265dec,av1dec,vp9dec \
        -Dglx=disabled -Degl=disabled -Dgbm=disabled -Dopengl=false -Dgles1=disabled -Dgles2=disabled -Dshader-cache=disabled -Dzstd=disabled -Dlibunwind=disabled \
        -Dvalgrind=disabled -Dlmsensors=disabled -Dgallium-extra-hud=false -Dbuild-tests=false -Dtools= \
        "-Dc_args=[$sections]" "-Dcpp_args=[$sections]" "-Dc_link_args=[$link]" "-Dcpp_link_args=[$link]"
    quietly ninja -j$J -C $O/mesa
    finish radeonsi_drv_video.so "$(find $O/mesa/src/gallium/targets -name 'libgallium_drv_video.so*' -type f | head -1)"
}

intel() { # Intel's media driver
    fetch media-driver gmmlib libva
    local driver=$S/media-driver/media_driver
    # Of the programs for the card only the one that puts the film grain of AV1 back (MIT, as all of it): without it Intel's
    # "free kernels" build, which Ubuntu and Debian have, decodes no AV1 on the 12th to 14th generation at all.
    git -C $S/media-driver checkout -qf HEAD; git -C $S/gmmlib checkout -qf HEAD
    sed -i 's/\(\.adv[01]Decoding *= \)SET_STATUS_BY_FULL_OPEN_SOURCE(1, 0)/\11/' $driver/linux/gen12/ddi/media_sku_wa_g12.cpp $driver/linux/Xe_M/ddi/media_sku_wa_xe.cpp
    sed -i 's/^if(ENABLE_NONFREE_KERNELS)$/if(TRUE)/; /kernelisa/d' $driver/agnostic/gen12/codec/media_srcs.cmake
    sed -i '/GetFilmGrainKernelInfo/,/^}/s/^#if defined(ENABLE_KERNELS).*/#if 1/; 0,/^#include/s/^#include/#include "igcodeckrn_g12.h"\n#include/' $driver/agnostic/gen12/codec/hal/codechal_hw_g12_X.cpp
    sed -i '/^MOS_STATUS CodecHalGetKernelBinaryAndSize/,/^}/s/^#ifdef ENABLE_KERNELS/#if 1/' $driver/agnostic/common/codec/hal/codechal_utilities.cpp
    # Newer headers than the base has. The driver answers to the name that every libva since 2.14 asks for, too.
    [ -e $P/include/va/va.h ] || { quietly meson setup $O/libva $S/libva --prefix=$P --libdir=lib -Dwith_x11=no -Dwith_glx=no -Dwith_wayland=no -Ddisable_drm=false; quietly ninja -C $O/libva install; }
    local minor; minor=$(sed -n 's/^#define VA_MINOR_VERSION *//p' $P/include/va/va_version.h)
    export CXXFLAGS="-I$P/include" CFLAGS="-I$P/include"
    sed -i 's/add_library( ${GMM_LIB_DLL_NAME} SHARED/add_library( ${GMM_LIB_DLL_NAME} STATIC/' $S/gmmlib/Source/GmmLib/CMakeLists.txt
    [ -e $P/lib/libigdgmm.a ] || { quietly cmake -G Ninja -S $S/gmmlib -B $O/gmmlib -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_INSTALL_LIBDIR=lib -DCMAKE_BUILD_TYPE=Release -DRUN_TEST_SUITE=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        quietly ninja -j$J -C $O/gmmlib igfx_gmmumd_dll; quietly cmake --install $O/gmmlib; }
    # (muldefs: without the encoders two files are named twice in its own lists.)
    g++ -O2 -fPIC -c "$HERE/noencode.cpp" -o $O/noencode.o
    sed -i "s#set(MEDIA_LINK_FLAGS \"-Wl,--no-as-needed #set(MEDIA_LINK_FLAGS \"-static-libgcc -static-libstdc++ -Wl,--as-needed -Wl,--exclude-libs,ALL $O/noencode.o -Wl,-z,muldefs -Wl,--defsym=__vaDriverInit_1_14=__vaDriverInit_1_$minor #" $driver/media_top_cmake.cmake
    quietly cmake -G Ninja -S $S/media-driver -B $O/media -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_BUILD_TYPE=Release -DMEDIA_BUILD_FATAL_WARNINGS=OFF -DMEDIA_RUN_TEST_SUITE=OFF -DBUILD_CMRTLIB=OFF \
        -DBS_DIR_GMMLIB=$S/gmmlib/Source/GmmLib -DBS_DIR_COMMON=$S/gmmlib/Source/Common -DBS_DIR_INC=$S/gmmlib/Source/inc -DBS_DIR_MEDIA=$S/media-driver \
        -DENABLE_KERNELS=OFF -DENABLE_NONFREE_KERNELS=OFF -DCommon_Encode_Supported=no -DEncode_VDEnc_Supported=no -DEncode_VME_Supported=no
    # (A few of its files need 2 GB each to compile: where all at once are too many for the memory, one after the other.)
    ninja -k 0 -j$J -C $O/media iHD_drv_video > $O/log.txt 2>&1 || quietly ninja -j1 -C $O/media iHD_drv_video
    finish iHD_drv_video.so $O/media/media_driver/iHD_drv_video.so
}

finish() { # <name> <file>
    strip --strip-unneeded -o "$W/video-driver/$1" "$2"
    # What every system has, and nothing else.
    if readelf -d "$W/video-driver/$1" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | grep -vE '^(libc|libm|libz|libexpat|ld-linux-x86-64|libdl|libpthread)\.so'; then echo "$1 needs more than it may" >&2; exit 1; fi
    nm -D "$W/video-driver/$1" | grep -q ' T __vaDriverInit_1_14$' || { echo "$1 does not answer to older versions of libva" >&2; exit 1; }
    ls -l "$W/video-driver/$1"
}
"$2"
