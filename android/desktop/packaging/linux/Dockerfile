FROM ubuntu:22.04
RUN apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends \
 build-essential git ca-certificates curl nasm cmake ninja-build pkg-config python3-pip python3-mako python3-yaml bison flex gperf autoconf automake libtool gettext patchelf file \
 libx11-dev libxext-dev libxrandr-dev libxss-dev libxpresent-dev libxfixes-dev libx11-xcb-dev libxcb1-dev libxcb-dri3-dev libxcb-present-dev libxcb-randr0-dev libxcb-shm0-dev libxcb-sync-dev libxcb-xfixes0-dev libxshmfence-dev libxcb-dri2-0-dev libxcb-glx0-dev libxcb-keysyms1-dev \
 libwayland-dev libwayland-bin libxkbcommon-dev libdrm-dev libgbm-dev libegl-dev libgl-dev libpulse-dev libasound2-dev libelf-dev libexpat1-dev zlib1g-dev libffi-dev \
 g++-12 gcc-12 gnupg >/dev/null \
 && apt-get install -y -qq --no-install-recommends libfontconfig-dev libva-dev libexpat1-dev >/dev/null && pip3 install -q meson==1.8.2 packaging jinja2 && update-alternatives --install /usr/bin/gcc gcc /usr/bin/gcc-12 90 --slave /usr/bin/g++ g++ /usr/bin/g++-12
