#!/usr/bin/env python3
"""Plays a video in the finished app and uses it as a person would: play.py <system> <the app's program> <folder for logs and screenshots>

With the mouse and the keys of the system itself, so the computer must not be used meanwhile. The clip (HEVC, 10 bits) is
made here. On Windows it also looks at the icon beside the clock and the notification of a finished download.
"""
import ctypes, json, re, shutil, subprocess, sys, time
from pathlib import Path
import machine
from machine import ask, ffmpeg, processes, stop, system, windows, work

launcher, out = Path(sys.argv[2]), Path(sys.argv[3])
out.mkdir(parents=True, exist_ok=True)
failed = []

FFMPEG = ffmpeg()
CLIP = work / "clip.mkv"
subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=24:d=150,format=yuv420p10le", "-f", "lavfi", "-i", "sine=440:d=150",
    "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=48", "-c:a", "aac", CLIP], check=True, timeout=240)
print(f"the clip: {CLIP.stat().st_size / 1e6:.1f} MB", flush=True)


# ---- The app and the system ----------------------------------------------------------------------

def start(name, options, *args):
    log = out / f"{name}.txt"
    machine.start(launcher, log, f"-Dstreamdl.times=true -Dstreamdl.fake=true -Dstreamdl.home={work / name} {options}", *args)
    return lambda: log.read_text(encoding="utf-8", errors="replace") if log.exists() else ""


def until(what, seconds, true):
    """Waits for it, and says how long it took."""
    begun = time.monotonic()
    while time.monotonic() - begun < seconds:
        if true():
            print(f"  ok    {what} ({time.monotonic() - begun:.1f} s)", flush=True)
            return True
        time.sleep(0.1)
    print(f"  FAILS {what}", flush=True)
    failed.append(what)
    return False


def shot(name):
    machine.screenshot(out / f"{name}.png")


def moves():
    """Does the picture move? (Its middle, where none of the controls is.)"""
    left, top, width, height = place()
    middle = []
    for _ in range(2):
        x, y, w, h = left + width // 4, top + height // 5, width // 2 // 2 * 2, height // 5 // 2 * 2
        if windows:
            source = ["-f", "gdigrab", "-offset_x", str(x), "-offset_y", str(y), "-video_size", f"{w}x{h}", "-draw_mouse", "0", "-i", "desktop"]
        else:
            subprocess.run(["screencapture", "-x", "-R", f"{x},{y},{w},{h}", work / "part.png"], timeout=30)
            source = ["-i", work / "part.png"]
        middle.append(subprocess.run([FFMPEG, "-v", "error", *source, "-frames:v", "1", "-vf", "scale=160:90,format=gray", "-f", "rawvideo", "-"], capture_output=True, timeout=30).stdout)
        time.sleep(0.4)
    a, b = middle
    return len(a) == len(b) > 0 and sum(abs(p - q) > 24 for p, q in zip(a, b)) > 20


if windows:
    from ctypes import wintypes
    user = ctypes.windll.user32
    user.SetProcessDPIAware()
    SCREEN = (0, 0, user.GetSystemMetrics(0), user.GetSystemMetrics(1))
    KEYS = {"space": 0x20, "escape": 0x1B, "f": 0x46, "c": 0x43, "right": 0x27, "m": 0x4D}
    EACH = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)

    def shown_windows():
        """The app's windows that are shown: [(class, handle, place)]."""
        ids, found = set(map(int, processes())), []

        def each(window, _):
            owner = wintypes.DWORD()
            user.GetWindowThreadProcessId(window, ctypes.byref(owner))
            if owner.value in ids and user.IsWindowVisible(window):
                name, rect = ctypes.create_unicode_buffer(99), wintypes.RECT()
                user.GetClassNameW(window, name, 99)
                user.GetWindowRect(window, ctypes.byref(rect))
                found.append((name.value, window, (rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)))
            return True

        user.EnumWindows(EACH(each), 0)
        return found

    def main_window():
        return next((w for w in shown_windows() if w[0] == "SunAwtFrame"), None)

    def controls():
        return any(w[0] == "SunAwtDialog" for w in shown_windows())

    def key(name):
        code = KEYS[name]
        for up in (0, 2):
            user.keybd_event(code, user.MapVirtualKeyW(code, 0), up | (1 if name == "right" else 0), 0)
            time.sleep(0.05)

    def mouse(x, y):
        user.mouse_event(0x8001, x * 65535 // (SCREEN[2] - 1), y * 65535 // (SCREEN[3] - 1), 0, 0)

    def click(times=1):
        for _ in range(times):
            user.mouse_event(2, 0, 0, 0, 0)
            time.sleep(0.03)
            user.mouse_event(4, 0, 0, 0, 0)
            time.sleep(0.08)

    def in_front():
        window = main_window()
        return window is not None and user.GetForegroundWindow() == window[1]
else:
    LIST = """ObjC.import('CoreGraphics'); ObjC.import('Foundation');
        const all = ObjC.deepUnwrap(ObjC.castRefToObject($.CGWindowListCopyWindowInfo(1, 0)));
        const b = $.CGDisplayBounds($.CGMainDisplayID());
        JSON.stringify({screen: [0, 0, b.size.width, b.size.height], windows: all.filter(w => w.kCGWindowOwnerName == 'StreamDL' && w.kCGWindowLayer < 20)
            .map(w => [w.kCGWindowLayer, w.kCGWindowNumber, [w.kCGWindowBounds.X, w.kCGWindowBounds.Y, w.kCGWindowBounds.Width, w.kCGWindowBounds.Height]])})"""
    CODES = {"space": 49, "escape": 53, "f": 3, "c": 8, "right": 124, "m": 46}

    def look():
        text = ask("osascript", "-l", "JavaScript", "-e", LIST)
        return json.loads(text) if text.strip() else {"screen": [0, 0, 1, 1], "windows": []}

    SCREEN = tuple(look()["screen"])

    def shown_windows():
        return [(str(layer), number, tuple(map(int, at))) for layer, number, at in look()["windows"]]

    def main_window():
        return max(shown_windows(), key=lambda w: w[2][2] * w[2][3], default=None)

    # (The app's window, mpv's, and the one of the controls.)
    def controls():
        return len(shown_windows()) >= 3

    def key(name):
        ask("osascript", "-e", f'tell application "System Events" to key code {CODES[name]}')


def place():
    window = main_window()
    return window[2] if window else (0, 0, 640, 480)


def full():
    """The whole screen, and nothing of a frame."""
    if windows:
        window, inside = main_window(), wintypes.RECT()
        return bool(window) and user.GetClientRect(window[1], ctypes.byref(inside)) and inside.right >= SCREEN[2] and inside.bottom >= SCREEN[3]
    left, top, width, height = place()
    return width >= SCREEN[2] and height >= SCREEN[3]


# ---- What a person does --------------------------------------------------------------------------

def hidden():
    return until("the controls go away", 8, lambda: not controls())


def player():
    log = start("play", f"-Dstreamdl.play={CLIP}" + ("" if windows else " -Dstreamdl.mpv=profile=fast"), "home")
    if not until("the video begins", 40, lambda: "TIME first picture" in log()):
        shot("play-0")
        return
    print("  windows:", shown_windows())
    shot("play-1-begins")
    if windows:
        print("  in front by itself:", in_front())
        left, top, width, height = place()
        x, y = left + width // 2, top + height // 2
        mouse(x, y)
        if not in_front():
            click(2)  # (twice: full screen, and back)
            time.sleep(1)
            click(2)
            time.sleep(1)
    hidden()
    print("  windows:", shown_windows())
    shot("play-2-controls-hidden")
    until("the picture moves", 5, moves)

    if windows:
        for step in range(1, 6):
            mouse(x + 12 * step, y)
            time.sleep(0.03)
        until("the mouse brings the controls", 2, controls)
        shot("play-3-mouse")
        hidden()
        user.mouse_event(0x0800, 0, 0, -120 & 0xFFFFFFFF, 0)
        until("the wheel brings the controls", 2, controls)
        shot("play-4-wheel")
        hidden()

    key("space")
    until("a key brings the controls", 3, controls)
    time.sleep(0.5)
    until("the space bar pauses", 5, lambda: not moves())
    shot("play-5-paused")
    key("space")
    until("the space bar plays on", 5, moves)
    hidden()

    key("f")
    until("F makes it full screen", 8, full)
    time.sleep(1)
    shot("play-6-full")
    print("  windows:", shown_windows())
    if windows:
        hidden()
    else:  # (macOS has windows of its own there, which cannot be told from the controls.)
        time.sleep(4)
    shot("play-7-full-hidden")
    until("the picture moves in full screen", 5, moves)
    key("escape")
    until("Escape leaves full screen", 8, lambda: not full())
    until("the video plays on", 5, moves)
    time.sleep(1)
    shot("play-8-back")

    if windows:
        hidden()
        click()
        until("a click pauses", 5, lambda: not moves())
        click()
        until("a click plays on", 5, moves)
        hidden()
        click(2)
        until("two clicks make it full screen", 5, full)
        hidden()
        click(2)
        until("two clicks bring it back", 5, lambda: not full())
        until("the video still plays", 5, moves)
    hidden()
    key("c")
    time.sleep(1)
    shot("play-9-menu")
    key("escape")
    time.sleep(1)
    until("Escape closes only the menu", 5, lambda: main_window() is not None and moves())
    key("escape")
    time.sleep(2)
    until("Escape ends the video", 5, lambda: not controls() and not moves())
    shot("play-10-ended")
    states(log())


def states(text):
    print("\n".join(line for line in text.splitlines() if line.startswith("GPU")))
    said = [line for line in text.splitlines() if line.startswith("VIDEO") and "codec=-" not in line]
    print("\n".join(said[:1] + said[-2:]))
    if len(said) < 3 or "codec=hevc" not in said[-1] or "yuv420p10" not in said[-1] and "p010" not in said[-1]:
        failed.append("the state of the video")
    if system == "macos-arm64" and "hwdec=videotoolbox" not in said[-1]:
        failed.append("the video is not decoded by the graphics chip")


def close_window():
    user.PostMessageW(main_window()[1], 0x0112, 0xF060, 0)  # WM_SYSCOMMAND, SC_CLOSE: what the button sends


def close(what, seconds=12):
    """The window's own close button (Windows), or Cmd+Q."""
    if windows:
        close_window()
    else:
        ask("osascript", "-e", 'tell application "System Events" to keystroke "q" using command down')
    return until(what, seconds, lambda: not processes())


def clean(name):
    text = (out / f"{name}.txt").read_text(encoding="utf-8", errors="replace")
    if re.search(r"Exception|Error", text):
        failed.append(f"{name}: an error in its output")
        print(text[-4000:])
    for file in (work / name).rglob("errors.txt"):
        print(f"--- {file.name}\n{file.read_text(errors='replace')[:3000]}")
        failed.append(f"{name}: {file.name}")


PARTS = """Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes; $a=[System.Windows.Automation.AutomationElement]
$c=[System.Windows.Automation.PropertyCondition]; foreach ($n in 'Shell_TrayWnd','TopLevelWindowForOverflowXamlIsland') {
$t=$a::RootElement.FindFirst('Children',(New-Object $c($a::ClassNameProperty,$n)))
if ($t) { $t.FindAll('Descendants',[System.Windows.Automation.Condition]::TrueCondition) | % { $r=$_.Current.BoundingRectangle
if ($_.Current.Name -and -not $r.IsEmpty) { '{0}|{1}|{2}' -f [int]($r.X+$r.Width/2),[int]($r.Y+$r.Height/2),($_.Current.Name -replace '\\s+',' ') } } } }"""


def bar():
    """What lies in the bar at the bottom, and among the hidden icons when those are open: [(x, y, name)]."""
    lines = ask("powershell", "-NoProfile", "-Command", PARTS).splitlines()
    return [(int(x), int(y), name) for x, y, name in (line.split("|", 2) for line in lines if line.count("|") >= 2)]


def tray():
    """Closed while something downloads, the app goes on beside the clock, tells of the end, and ends by itself."""
    parts = bar()
    print("  the bar:", parts)
    more = next((p for p in parts if "hidden icons" in p[2].lower()), None)
    clock = next((p for p in parts if p[2].startswith("Clock")), None)
    if clock and any("do not disturb" in p[2].lower() for p in parts):
        mouse(*clock[:2])
        click()
        time.sleep(2)
        mouse(SCREEN[2] - 42, SCREEN[3] - 380)  # its button above the calendar, on the small screen of a GitHub runner
        click()
        time.sleep(1)
        shot("tray-0-disturb")
        key("escape")
    start("tray", "", "detail/series/fake%3Ashow1")
    until("the window comes", 20, lambda: main_window() is not None)
    time.sleep(5)
    left, top, width, height = place()
    shot("tray-1-page")
    # Two episodes, one after the other.
    for y in (134, 134 + 116):
        mouse(left + width - 44, top + y)
        time.sleep(0.2)
        click()
        time.sleep(4)
    shot("tray-2-downloads")
    close_window()
    until("the window goes", 5, lambda: main_window() is None)
    time.sleep(1)
    if not until("the app goes on without a window", 1, processes):
        return
    if more:
        mouse(*more[:2])
        click()
        time.sleep(1)
    shot("tray-3-icon")
    until("its icon is beside the clock", 20, lambda: any("StreamDL" in p[2] for p in bar()))
    begun = time.monotonic()
    for number in range(90):
        if not processes():
            break
        shot(f"tray-4-{number:02}")
        time.sleep(1)
    if clock:  # The list of notifications.
        mouse(*clock[:2])
        click()
        time.sleep(2)
        shot("tray-5-list")
    print(f"  the app ended {time.monotonic() - begun:.0f} s after that")
    if processes():
        failed.append("the app does not end after the download")


for part in (player,) + ((tray,) if windows else ()):
    print(f"--- {part.__name__}", flush=True)
    try:
        part()
        if part is player:
            close("closing the window ends the app")
            log = start("play-close", f"-Dstreamdl.play={CLIP}" + ("" if windows else " -Dstreamdl.mpv=profile=fast"), "home")
            until("the video begins again", 40, lambda: "TIME first picture" in log())
            time.sleep(3)
            close("closing the window ends a playing app")
            clean("play-close")
        clean("play" if part is player else "tray")
    except Exception as error:  # (The rest is tried, too.)
        failed.append(f"{part.__name__}: {error!r}")
        print(repr(error))
        shot(f"{part.__name__}-error")
    stop()
    time.sleep(1)
shutil.rmtree(work, ignore_errors=True)
print("\n".join(["FAILED:", *failed]) if failed else "all well")
sys.exit(1 if failed else 0)
