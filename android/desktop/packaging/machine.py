"""What the checks of the finished app (smoke.py, play.py) need of the computer they run on: machine.py is no program."""
import atexit, ctypes, functools, hashlib, json, os, re, subprocess, sys, tempfile, urllib.request, zipfile
from pathlib import Path

if not os.environ.get("CI") and "--here" not in sys.argv:
    sys.exit("On this computer? It installs and removes StreamDL, ends every StreamDL that runs, moves the mouse, takes pictures of the "
             "screen and changes the time zone for a while. With --here at the end it does.")

system = sys.argv[1]
windows = system.startswith("windows")
# Only what breaks most easily (desktop.yml): a version is checked completely.
quick = os.environ.get("QUICK") == "true"
work = Path(tempfile.mkdtemp())
sys.stdout.reconfigure(encoding="utf-8", errors="replace", line_buffering=True)

# ffmpeg, only for these checks, from the packages of imageio-ffmpeg 0.8.2.
WHEELS = {
    "windows-x64": ("win_amd64", "c5d528e1daa9c17c71d7a600c31e1a0983ca739a20dd014159b2b7431b0b1ea7"),
    "macos-arm64": ("macosx_12_0_arm64", "113f7c0b6ea4bbc67005ddb0d8b63ed27a35b01c13c79ea9c459442f627aa4f3"),
    "macos-x64": ("macosx_10_13_x86_64", "f9cbd6416cf0238f0e94167d91b3326b22d4588eeae1fd788c2e7cac9fc0c7c5"),
}


@functools.cache
def ffmpeg():
    tag, wanted = WHEELS[system]
    name = f"imageio_ffmpeg-0.8.2-py3-none-{tag}.whl"
    files = json.load(urllib.request.urlopen("https://pypi.org/pypi/imageio-ffmpeg/0.8.2/json", timeout=60))["urls"]
    data = urllib.request.urlopen(next(f["url"] for f in files if f["filename"] == name), timeout=120).read()
    assert hashlib.sha256(data).hexdigest() == wanted, "not the ffmpeg that was chosen"
    (work / name).write_bytes(data)
    with zipfile.ZipFile(work / name) as wheel:
        inside = next(n for n in wheel.namelist() if "/binaries/ffmpeg" in n)
        program = Path(wheel.extract(inside, work))
    program.chmod(0o755)
    return program


def ask(*command):
    return subprocess.run(command, capture_output=True, text=True, errors="replace", timeout=60).stdout


def processes():
    """The app's (on Windows the launcher starts itself once more, and that one is the app)."""
    if not windows:
        return ask("pgrep", "-f", "Contents/MacOS/StreamDL").split()
    return re.findall(r'^"StreamDL.exe","(\d+)"', ask("tasklist", "/FI", "IMAGENAME eq StreamDL.exe", "/FO", "CSV", "/NH"), re.M)


def another_time_zone():
    """Until the program ends."""
    before = ask("tzutil", "/g").strip()
    atexit.register(ask, "tzutil", "/s", before)
    subprocess.run(["tzutil", "/s", "Tokyo Standard Time"], check=True)


def start(launcher, log, options, *args):
    """Starts the app with these options of Java, as Finder does it on a Mac."""
    if windows:
        with open(log, "wb") as file:
            subprocess.Popen([str(launcher), *args], env=dict(os.environ, JAVA_TOOL_OPTIONS=options), stdout=file, stderr=subprocess.STDOUT)
    else:
        subprocess.run(["open", "-n", "-a", launcher.parent.parent.parent, "--env", f"JAVA_TOOL_OPTIONS={options}", "--stdout", log, "--stderr", log, "--args", *args], check=True)


def stop():
    if windows:
        ask("taskkill", "/F", "/IM", "StreamDL.exe")
    else:
        ask("pkill", "-9", "-f", "Contents/MacOS/StreamDL")


def screenshot(file):
    if windows:
        subprocess.run([ffmpeg(), "-v", "error", "-y", "-f", "gdigrab", "-i", "desktop", "-frames:v", "1", file], timeout=30)
    else:
        subprocess.run(["screencapture", "-x", file], timeout=30)


def memory():
    if not windows:
        found = re.search(r"Footprint: (.+?) \(", ask("footprint", *processes()))
        return found[1] if found else "?"
    from ctypes import wintypes

    class Counters(ctypes.Structure):
        _fields_ = [("cb", wintypes.DWORD), ("faults", wintypes.DWORD)] + [(name, ctypes.c_size_t) for name in
            ("peak", "working", "p1", "p2", "p3", "p4", "pagefile", "peak_pagefile", "private")]

    kernel = ctypes.WinDLL("kernel32")
    kernel.OpenProcess.restype = wintypes.HANDLE
    most = (0, 0)
    for process in processes():
        handle, c = wintypes.HANDLE(kernel.OpenProcess(0x1000, False, int(process))), Counters()
        kernel.K32GetProcessMemoryInfo(handle, ctypes.byref(c), ctypes.sizeof(c))
        kernel.CloseHandle(handle)
        most = max(most, (c.working, c.private))
    return f"{most[1] >> 20} MB private, {most[0] >> 20} MB working set"
