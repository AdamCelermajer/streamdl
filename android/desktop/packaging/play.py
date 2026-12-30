#!/usr/bin/env python3
"""Plays a video in the finished app and uses it as a person would: play.py <system> <the app's program> <folder for logs and screenshots> [play|tray]

With the mouse and the keys of the system itself, so the computer must not be used meanwhile. The clip (HEVC, 10 bits) is
made by clip.py. On Windows it also looks at the icon beside the clock and the notification of a finished download.
"""
import ctypes, json, re, shutil, subprocess, sys, time
from pathlib import Path
import machine
from clip import clip
from machine import ask, ffmpeg, processes, quick, stop, system, windows, work

launcher, out = Path(sys.argv[2]), Path(sys.argv[3])
out.mkdir(parents=True, exist_ok=True)
failed = []

FFMPEG = ffmpeg()
CLIP = work / "clip.mkv"
shutil.copy(clip(), CLIP)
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
    KEYS = {"space": 0x20, "escape": 0x1B, "f": 0x46, "c": 0x43, "right": 0x27, "m": 0x4D, "p": 0x50}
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
    CODES = {"space": 49, "escape": 53, "f": 3, "c": 8, "right": 124, "m": 46, "p": 35}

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


def framed():
    """Where the window is, and whether it has a title bar, is maximised, or lies over all others."""
    window = main_window()
    style, extra = user.GetWindowLongW(window[1], -16), user.GetWindowLongW(window[1], -20)
    return window[2], style & 0x00C00000 == 0x00C00000, bool(style & 0x01000000), bool(extra & 8)


def fits():
    """The controls lie exactly over the inside of the app's window."""
    window, over = main_window(), next((w for w in shown_windows() if w[0] == "SunAwtDialog"), None)
    inside, corner = wintypes.RECT(), wintypes.POINT(0, 0)
    user.GetClientRect(window[1], ctypes.byref(inside))
    user.ClientToScreen(window[1], ctypes.byref(corner))
    return over is not None and over[2] == (corner.x, corner.y, inside.right, inside.bottom)


def there_and_back(how):
    """The window is after full screen what it was before."""
    before = framed()
    key("f")
    until(f"F makes it full screen, {how}", 5, full)
    time.sleep(1)
    print("  full:", framed())
    until(f"the controls fill the screen, {how}", 1, fits)
    shot(f"play-full-{how}")
    key("f")
    until(f"it comes back as it was, {how}", 5, lambda: framed() == before)
    print("  before:", before, "after:", framed())
    until(f"the controls are over the video, {how}", 1, fits)
    print("  windows:", shown_windows())
    shot(f"play-back-{how}")


def minimised_from_full(name, code):
    """The keys that minimise do that to a film in full screen, too."""
    before = framed()
    key("f")
    until("full screen, to be minimised", 5, full)
    time.sleep(1)
    window = main_window()[1]
    for one, up in ((0x5B, 0), (code, 0), (code, 2), (0x5B, 2)):
        user.keybd_event(one, 0, up | (one == 0x28), 0)  # (1: the arrow, not the 2 of the number pad)
    until(f"Windows + {name} minimises it", 5, lambda: user.IsIconic(window))
    user.ShowWindow(window, 9)
    user.SetForegroundWindow(window)
    until("it comes back in full screen", 5, full)
    time.sleep(1)
    key("f")
    until("it leaves full screen after that", 5, lambda: framed() == before)
    print("  before:", before, "after:", framed())


def is_small():
    """Without a title bar, over all others, in the shape of the film (16:9), and all of it on the screen."""
    (left, top, width, height), title, large, over = framed()
    return not title and not large and over and width < SCREEN[2] // 2 and abs(width / height - 16 / 9) < 0.03 \
        and left >= 0 and top >= 0 and left + width <= SCREEN[2] and top + height <= SCREEN[3]


def drag(x, y, by_x, by_y):
    mouse(x, y)
    time.sleep(0.2)
    user.mouse_event(2, 0, 0, 0, 0)
    for step in range(1, 11):
        mouse(x + by_x * step // 10, y + by_y * step // 10)
        time.sleep(0.03)
    user.mouse_event(4, 0, 0, 0, 0)
    time.sleep(0.7)


def small(how):
    """The small window and back: the window is after it what it was before, and the film goes on."""
    before = framed()
    key("p")
    until(f"P makes it small, {how}", 5, is_small)
    until(f"the picture moves in the small window, {how}", 5, moves)
    print("  small:", framed())
    left, top, width, height = place()
    drag(left + width // 2, top + height // 3, -40, -30)
    until(f"the mouse moves the small window, {how}", 2, lambda: is_small() and place() == (left - 40, top - 30, width, height))
    shot(f"play-small-{how}")
    key("p")
    until(f"the small window becomes what it was, {how}", 5, lambda: framed() == before)
    print("  before:", before, "after:", framed())
    until(f"the picture moves after the small window, {how}", 5, moves)
    shot(f"play-small-back-{how}")


def small_with_the_mouse():
    """Moved, pulled at a corner, over another program that is used, and made large by two clicks."""
    before = framed()
    key("p")
    until("P makes it small, for the mouse", 5, is_small)
    left, top, width, height = place()
    mouse(left + width // 2, top + height // 3)
    until("the mouse brings the controls of the small window", 3, controls)
    until("they lie exactly over it", 1, fits)
    shot("play-small-controls")
    drag(left + width // 2, top + height // 3, -300, -200)
    until("the mouse moves it", 2, lambda: place() == (left - 300, top - 200, width, height))
    print("  moved:", framed(), "from", (left, top, width, height))
    left, top, width, height = place()
    drag(left + 5, top + 5, -160, -90)
    until("a corner makes it larger, the other one stays", 2, lambda: is_small() and place()[2] > width + 100 and abs(sum(place()[::2]) - left - width) < 3 and abs(sum(place()[1::2]) - top - height) < 3)
    until("the controls lie exactly over the larger one", 2, fits)
    print("  larger:", framed())
    shot("play-small-larger")
    until("the film goes on after that", 5, moves)
    left, top, width, height = place()
    other = subprocess.Popen(["notepad.exe"])
    until("another program is in front of the small window's", 10, lambda: not in_front())
    time.sleep(1)
    user.MoveWindow(user.GetForegroundWindow(), left - 100, top - 100, width + 200, height + 200, True)
    time.sleep(0.5)
    until("it lies over that program", 5, lambda: moves() and not in_front())
    shot("play-small-over-another")
    mouse(left + width // 2, top + height // 3)
    click(2)
    until("two clicks make it what it was", 5, lambda: framed() == before)
    until("the app is in front again", 3, in_front)
    other.kill()
    print("  before:", before, "after:", framed())
    key("p")
    until("it has its last place and size", 5, lambda: place() == (left, top, width, height))
    key("escape")
    until("Escape makes it large again", 5, lambda: framed() == before)


def clicked_from_behind():
    """A click on the video brings the app to the front, also while the controls are over it."""
    other = subprocess.Popen(["notepad.exe"])
    until("another program is in front", 10, lambda: not in_front())
    time.sleep(1)
    front = user.GetForegroundWindow()
    left, top, width, height = place()
    user.MoveWindow(front, 0, 0, 300, 200, True)
    x, y = left + width * 2 // 3, top + height * 2 // 3
    for step in range(5):
        mouse(x + 12 * step, y)
        time.sleep(0.03)
    until("the controls come up behind", 3, controls)
    click()
    until("a click brings the app to the front", 3, in_front)
    time.sleep(1)  # (else the two are a double click)
    click()
    other.kill()


# ---- What a person does --------------------------------------------------------------------------

def hidden():
    return until("the controls go away", 8, lambda: not controls())


def player():
    log = start("play", f"-Dstreamdl.play={CLIP}", "home")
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

    if windows and not quick:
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

    if not windows:
        before = place()
        key("p")
        until("P makes it small", 5, lambda: place()[2] < before[2] // 2)
        until("the picture moves in the small window", 5, moves)
        shot("play-small")
        key("p")
        until("P brings it back as it was", 5, lambda: place() == before)
        until("the picture moves after the small window", 5, moves)

    if windows and not quick:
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
        there_and_back("normal")
        small("normal")
        small_with_the_mouse()
        normal = framed()
        user.ShowWindow(main_window()[1], 3)
        time.sleep(1)
        there_and_back("maximised")
        small("maximised")
        key("f")
        until("full screen, to be made small", 5, full)
        time.sleep(1)
        small("full")
        until("it is full screen again", 3, full)
        key("f")
        until("it leaves full screen after the small window", 5, lambda: not full())
        minimised_from_full("Down", 0x28)
        user.ShowWindow(main_window()[1], 9)
        time.sleep(1)
        until("it is no longer maximised", 1, lambda: framed() == normal)
        minimised_from_full("M", 0x4D)
        clicked_from_behind()
        until("the video plays after all that", 5, moves)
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


def again():
    """One film after the other in the same run, each opened as soon as the one before is closed. The keys still go to the app."""
    log = start("again", f"-Dstreamdl.play={'|'.join([str(CLIP)] * 4)}", "home")
    for number in range(1, 5):
        if not until(f"video {number} begins", 40 if number == 1 else 15, lambda: log().count("TIME first picture") == number):
            shot(f"again-{number}")
            print(log()[-2000:])
            return
        until(f"video {number} moves", 5, moves)
        if number in (2, 4):
            key("space")
            until(f"the space bar pauses video {number}", 5, lambda: not moves())
            shot(f"again-{number}")
        if number == 2:
            key("space")
            until("video 2 plays on", 5, moves)
            key("f")
            until("F makes video 2 full screen", 8, full)
            time.sleep(2)
            key("escape")
            until("Escape leaves full screen with video 2", 8, lambda: not full())
            time.sleep(1)
        key("escape")
    until("the last video is closed", 5, lambda: not controls() and not moves())
    until("the app is still there", 1, processes)


def states(text):
    print("\n".join(line for line in text.splitlines() if line.startswith("GPU")))
    said = [line for line in text.splitlines() if line.startswith("VIDEO") and "codec=-" not in line]
    print("\n".join(said[:1] + said[-2:]))
    if len(said) < 3 or "codec=hevc" not in said[-1] or "yuv420p10" not in said[-1] and "p010" not in said[-1]:
        failed.append("the state of the video")
    if not windows and "hwdec=videotoolbox" not in said[-1]:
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
    # (Not what FFmpeg says of graphics that cannot decode: "[hevc @ 0000012a] Error ...".)
    if re.search(r"Exception|Error", re.sub(r"(?m)^\[\S+ @ \w+\].*$", "", text)):
        failed.append(f"{name}: an error in its output")
        print(text[-4000:])
    for file in (work / name).rglob("errors.txt"):
        print(f"--- {file.name}\n{file.read_text(errors='replace')[:3000]}")
        failed.append(f"{name}: {file.name}")


def has_icon():
    """Windows keeps a list of the programs that had an icon beside the clock."""
    return "StreamDL.exe" in ask("reg", "query", r"HKCU\Control Panel\NotifyIconSettings", "/s", "/v", "ExecutablePath")


def tray():
    """Closed while something downloads, the app goes on beside the clock, tells of the end, and ends by itself."""
    # Places in the bar at the bottom, as it is on a GitHub runner; what is there is only looked at in the pictures.
    more, clock = (SCREEN[2] - 218, SCREEN[3] - 24), (SCREEN[2] - 77, SCREEN[3] - 24)
    # Notifications are off there: the button above the calendar.
    for at in (clock, (SCREEN[2] - 42, SCREEN[3] - 380)):
        mouse(*at)
        click()
        time.sleep(2)
    shot("tray-0-disturb")
    key("escape")
    start("tray", "", "detail/series/fake%3Ashow1")
    until("the window comes", 20, lambda: main_window() is not None)
    time.sleep(5)
    left, top, width, height = place()
    shot("tray-1-page")
    # The arrows of two episodes, one after the other.
    for y in (204, 204 + 103):
        mouse(left + width - 53, top + y)
        time.sleep(0.2)
        click()
        time.sleep(4)
    shot("tray-2-downloads")
    close_window()
    until("the window goes", 5, lambda: main_window() is None)
    time.sleep(1)
    if not until("the app goes on without a window", 1, processes):
        return
    until("its icon is beside the clock", 10, has_icon)
    mouse(*more)
    click()
    time.sleep(1)
    shot("tray-3-icon")
    begun = time.monotonic()
    for number in range(90):
        if not processes():
            break
        shot(f"tray-4-{number:02}")
        time.sleep(1)
    mouse(*clock)  # The list of notifications.
    click()
    time.sleep(2)
    shot("tray-5-list")
    print(f"  the app ended {time.monotonic() - begun:.0f} s after that")
    if processes():
        failed.append("the app does not end after the download")


wanted = {"play": (player,), "tray": (tray,)}.get(next(iter(sys.argv[4:]), ""), (player,) + ((tray,) if windows and not quick else ()))
for part in wanted:
    print(f"--- {part.__name__}", flush=True)
    try:
        part()
        if part is player:
            close("closing the window ends the app")
            if not quick:
                log = start("play-close", f"-Dstreamdl.play={CLIP}", "home")
                until("the video begins again", 40, lambda: "TIME first picture" in log())
                time.sleep(3)
                close("closing the window ends a playing app")
                clean("play-close")
        clean("play" if part is player else "tray")
        if part is player:
            stop()
            time.sleep(1)
            again()
            close("closing the window ends the app after several videos")
            clean("again")
    except Exception as error:  # (The rest is tried, too.)
        failed.append(f"{part.__name__}: {error!r}")
        print(repr(error))
        shot(f"{part.__name__}-error")
    stop()
    time.sleep(1)
shutil.rmtree(work, ignore_errors=True)
print("\n".join(["FAILED:", *failed]) if failed else "all well")
sys.exit(1 if failed else 0)
