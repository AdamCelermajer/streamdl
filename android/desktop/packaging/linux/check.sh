#!/bin/bash
# Is the package whole, on a computer that has only its system? check.sh <image> <package> [<video>]: installs it in a fresh
# container of ubuntu:..., debian:... or fedora:... with what it asks for and nothing more, looks for each library, starts the app
# on a screen nobody sees, plays the video, puts a "newer version" into the user's folder and takes the package away again.
set -euo pipefail
if [ -z "${INSIDE:-}" ]; then
    [ $# -ge 2 ] || { sed -n '2,4p' "$0"; exit 1; }
    MORE=(); [ -z "${3:-}" ] || MORE=(-v "$(realpath "$3"):/video.mkv:ro")
    exec docker run --rm --init --memory 2g -e INSIDE=1 -v "$(realpath "$0"):/check.sh:ro" -v "$(realpath "$(dirname "$0")/errors.py"):/errors.py:ro" -v "$(realpath "$2"):/package.${2##*.}:ro" "${MORE[@]}" "$1" bash /check.sh
fi
say() { echo "== $(. /etc/os-release; echo "$PRETTY_NAME"): $*"; }
fail() { say "STOP: $*"; exit 1; }
if [ -e /package.deb ]; then
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -qq >/dev/null 2>&1
    get() { apt-get install -y -qq --no-install-recommends "$@" > /tmp/get.txt 2>&1 || { tail -20 /tmp/get.txt; fail "cannot be installed: $*"; }; }
    get /package.deb; SCREEN=xvfb REMOVE="apt-get purge -y -qq streamdl"
else
    get() { dnf install -y -q --setopt=install_weak_deps=False "$@" > /tmp/get.txt 2>&1 || { tail -20 /tmp/get.txt; fail "cannot be installed: $*"; }; }
    get /package.rpm; SCREEN=xorg-x11-server-Xvfb REMOVE="dnf remove -y -q streamdl"
fi
say "installed"
VERSION=$(sed -n 's/.*jpackage.app-version=//p' /opt/StreamDL/lib/app/StreamDL.cfg)
# Every library that the app has or asks for is there. (libva-x11 and the like: mpv asks for them by name.)
find /opt/StreamDL -name '*.so' -print0 | while IFS= read -r -d '' library; do
    lost=$(LD_LIBRARY_PATH=/opt/StreamDL/lib/runtime/lib:/opt/StreamDL/lib/runtime/lib/server ldd -r "$library" 2>&1 | grep -E 'not found|undefined symbol: (mpv|va|pw|wl|Vk|vk)' || true)
    [ -z "$lost" ] || fail "$library: $lost"
done
(cd /opt/StreamDL/lib/app/resources/video-driver && sha256sum -c --quiet SHA256SUMS) || fail "a video part is damaged"
for file in /usr/bin/streamdl /usr/share/applications/streamdl.desktop /usr/share/icons/hicolor/256x256/apps/streamdl.png /opt/StreamDL/lib/app/resources/licenses/SOURCES.txt; do [ -s "$file" ] || fail "no $file"; done
grep -q 'x-scheme-handler/stremio' /usr/share/applications/streamdl.desktop || fail "it does not take stremio:// links"
say "all libraries are there"

get $SCREEN
useradd -m person
Xvfb :9 -screen 0 1600x900x24 >/dev/null 2>&1 &
sleep 1
app() { # <seconds> <options>: as a person starts it
    su person -c "cd; DISPLAY=:9 JAVA_TOOL_OPTIONS='-Dstreamdl.fake=true -Dstreamdl.times=true $2' timeout $1 streamdl home" > /tmp/app.txt 2>&1 || true
    # (Without a graphics card the pages are drawn by the processor, and the log says so.)
    ! grep -aE 'Exception|UnsatisfiedLink|Error:' /tmp/app.txt | grep -v 'RenderException: Cannot create Linux GL context' || fail "errors"
}
app 90 -Dstreamdl.check=screens
grep -aiE 'mpv|bridge' /tmp/app.txt | head -3
[ "$(grep -acE '^TIME' /tmp/app.txt)" -gt 0 ] || { tail -20 /tmp/app.txt; fail "it does not start"; }
say "it starts, and shows its screens"
if [ -e /video.mkv ]; then
    # There is no graphics card here at all: the picture is still there.
    app 20 -Dstreamdl.play=/video.mkv
    grep -aq '^TIME first picture' /tmp/app.txt || { tail -20 /tmp/app.txt; fail "it plays nothing"; }
    DRAWN=$(grep -aoE '^VIDEO .* vo=[a-z0-9-]+' /tmp/app.txt | sed 's/.*vo=//' | tail -1)
    [ -n "$DRAWN" ] && [ "$DRAWN" != "-" ] || { grep -a VIDEO /tmp/app.txt | tail -3; fail "it draws nothing"; }
    say "it plays a video ($DRAWN)"
    get python3
    DISPLAY=:9 timeout 60 python3 -I /errors.py "$(find /opt/StreamDL -name libmpv.so)" /video.mkv > /tmp/app.txt 2>&1 || { tail -5 /tmp/app.txt; fail "an error of the screen after a film ends the app"; }
    say "an error of the screen after a film does not end the app"
fi

# A later version in the user's own folder is started in place of the package's; one that does not start gives way to it.
OWN=/home/person/.local/share/streamdl/app
su person -c "mkdir -p $OWN/99.0/bin; printf '#!/bin/sh\necho newer; touch $OWN/99.0/works\n' > $OWN/99.0/bin/StreamDL; chmod +x $OWN/99.0/bin/StreamDL"
[ "$(su person -c streamdl)" = newer ] || fail "the newer version is not started"
su person -c "rm $OWN/99.0/works; printf '#!/bin/sh\nexit 1\n' > $OWN/99.0/bin/StreamDL"
app 90 -Dstreamdl.check=screens
grep -aq "^TIME" /tmp/app.txt || fail "the package's version is not started after a newer one that is broken"
say "a newer version is taken, a broken one is not ($VERSION)"

$REMOVE >/dev/null 2>&1
[ ! -e /opt/StreamDL ] && [ ! -e /usr/bin/streamdl ] || fail "something stays behind"
say "removed"
