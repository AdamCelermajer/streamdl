Name: streamdl
Version: %{version}
Release: 1
Summary: Films and series from your addons, with real downloads
License: GPL-3.0-only
URL: https://github.com/AdamCelermajer/streamdl
# (By the names of the libraries, not of the packages: those differ. tar and xz unpack a new version, linux/streamdl.)
AutoReqProv: no
Requires: libc.so.6(GLIBC_2.35)(64bit) tar xz
Requires: libva.so.2()(64bit) libva-drm.so.2()(64bit) libva-x11.so.2()(64bit) libva-wayland.so.2()(64bit) libvulkan.so.1()(64bit) libdrm.so.2()(64bit)
Requires: libEGL.so.1()(64bit) libGL.so.1()(64bit) libpulse.so.0()(64bit) libasound.so.2()(64bit) libpipewire-0.3.so.0()(64bit)
Requires: libwayland-client.so.0()(64bit) libwayland-cursor.so.0()(64bit) libwayland-egl.so.1()(64bit) libxkbcommon.so.0()(64bit)
Requires: libX11.so.6()(64bit) libXext.so.6()(64bit) libXfixes.so.3()(64bit) libXi.so.6()(64bit) libXpresent.so.1()(64bit) libXrandr.so.2()(64bit)
Requires: libXrender.so.1()(64bit) libXss.so.1()(64bit) libXtst.so.6()(64bit) libfontconfig.so.1()(64bit) libz.so.1()(64bit)
Recommends: mesa-vulkan-drivers mesa-va-drivers

%description
Films and series from your addons, with real downloads

%install
cp -a %{box}/. %{buildroot}/

%files
/opt/StreamDL
/usr/bin/streamdl
/usr/share/applications/streamdl.desktop
/usr/share/icons/hicolor/256x256/apps/streamdl.png
