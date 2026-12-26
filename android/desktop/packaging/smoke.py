#!/usr/bin/env python3
"""Installs what pack.py made, as a user would, and starts it: smoke.py <system> <folder for logs and screenshots>

Fails when a library does not load, the window does not come, the start-up cache is not taken or the app writes an error.
"""
import os, re, subprocess, sys, tempfile, time, zipfile
from pathlib import Path

system, out = sys.argv[1], Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
dist = Path(__file__).resolve().parent.parent / "build/dist"
work = Path(tempfile.mkdtemp())
failed = []
windows = system.startswith("windows")


def powershell(command):
    return subprocess.run(["powershell", "-NoProfile", "-Command", command], capture_output=True, text=True).stdout


def screenshot(name):
    file = out / f"{name}.png"
    if not windows:
        subprocess.run(["screencapture", "-x", file])
    else:
        powershell("Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $s=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds;"
            "$b=New-Object System.Drawing.Bitmap $s.Width,$s.Height; [System.Drawing.Graphics]::FromImage($b).CopyFromScreen(0,0,0,0,$b.Size);"
            f"$b.Save('{file}')")


def processes():
    """The app's (on Windows the launcher starts itself once more, and that one is the app)."""
    if windows:
        found = powershell("(Get-Process StreamDL -ErrorAction SilentlyContinue).Id")
    else:
        found = subprocess.run(["pgrep", "-f", "Contents/MacOS/StreamDL"], capture_output=True, text=True).stdout
    return found.split()


def memory():
    if windows:
        return powershell("$p=Get-Process StreamDL | Sort-Object WorkingSet64 | Select-Object -Last 1;"
            "'{0} MB private, {1} MB working set' -f [int]($p.PrivateMemorySize64/1MB),[int]($p.WorkingSet64/1MB)").strip()
    text = subprocess.run(["footprint", *processes()], capture_output=True, text=True).stdout
    found = re.search(r"Footprint: (.+?) \(", text)
    return found[1] if found else "?"


def options_of(name, options):
    return f"-Dstreamdl.times=true -Dstreamdl.home={work / name} {options}"


def written(name):
    text = (out / f"{name}.txt").read_text(encoding="utf-8", errors="replace")
    print(f"--- {name}\n{text}", flush=True)
    if re.search(r"Exception|Error", text):
        failed.append(f"{name}: an error in its output")
    return text


def check(launcher, name):
    """Do both libraries load? The app says so and ends."""
    env = dict(os.environ, JAVA_TOOL_OPTIONS=options_of(name, "-Dstreamdl.check=true"))
    with open(out / f"{name}.txt", "wb") as log:
        code = subprocess.run([str(launcher)], env=env, stdout=log, stderr=subprocess.STDOUT, timeout=60).returncode
    text = written(name)
    if code != 0 or "CHECK bridge" not in text or "CHECK mpv-version" not in text:
        failed.append(f"{name}: exit {code}")


def window(launcher, name, options, *args, seconds=10):
    """Does the window come? With a picture of it."""
    log = out / f"{name}.txt"
    env = dict(os.environ, JAVA_TOOL_OPTIONS=options_of(name, options))
    if windows:
        with open(log, "wb") as file:
            subprocess.Popen([str(launcher), *args], env=env, stdout=file, stderr=subprocess.STDOUT)
    else:  # As Finder opens it.
        subprocess.run(["open", "-n", "-a", launcher.parent.parent.parent, "--env", "JAVA_TOOL_OPTIONS=" + env["JAVA_TOOL_OPTIONS"],
            "--stdout", log, "--stderr", log, "--args", *args], check=True)
    time.sleep(seconds)
    runs = processes()
    print(f"{name}: memory {memory() if runs else 'none'}")
    screenshot(name)
    if windows:
        subprocess.run(["taskkill", "/F", "/IM", "StreamDL.exe"], capture_output=True)
    else:
        subprocess.run(["pkill", "-9", "-f", "Contents/MacOS/StreamDL"])
    time.sleep(1)
    text = written(name)
    if not runs or "TIME window" not in text:
        failed.append(f"{name}: no window")
    return text


if not windows:
    disk = work / "disk"
    subprocess.run(["hdiutil", "attach", "-nobrowse", "-mountpoint", disk, next(dist.glob("*.dmg"))], check=True)
    subprocess.run(["ditto", disk / "StreamDL.app", work / "StreamDL.app"], check=True)
    subprocess.run(["hdiutil", "detach", disk])
    subprocess.run(["codesign", "--verify", "--deep", "--strict", work / "StreamDL.app"], check=True)
    apps = {"disk-image": work / "StreamDL.app/Contents/MacOS/StreamDL"}
else:
    # In another time zone than the one it was packed in: the jars must keep their dates.
    subprocess.run(["tzutil", "/s", "Tokyo Standard Time"], check=True)
    installer = next(dist.glob("*-setup.exe"))
    subprocess.run([installer, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", f"/LOG={out / 'install.txt'}"], check=True)
    installed = Path(os.environ["LOCALAPPDATA"]) / "Programs/StreamDL"
    with zipfile.ZipFile(next(dist.glob("*.zip"))) as file:
        file.extractall(work / "portable")
    apps = {"installed": installed / "StreamDL.exe", "portable": work / "portable/StreamDL/StreamDL.exe"}

for name, launcher in apps.items():
    check(launcher, f"{name}-check")
    first = window(launcher, f"{name}-first", "-Dstreamdl.fake=true", "home")
    second = window(launcher, f"{name}-second", "-Dstreamdl.fake=true", "detail/series/fake%3Ashow1")
    # The start-up cache is taken; in an unpacked zip from the second start on (JarDates).
    if "[aot]" in second or ("[aot]" in first and name != "portable"):
        failed.append(f"{name}: the start-up cache is not taken")
name, launcher = next(iter(apps.items()))
window(launcher, f"{name}-real", "", seconds=20)
# What the start-up cache brings.
window(launcher, f"{name}-no-cache", "-Dstreamdl.fake=true -XX:AOTMode=off", "home")

if windows:
    menu = Path(os.environ["APPDATA"]) / "Microsoft/Windows/Start Menu/Programs/StreamDL.lnk"
    if not menu.exists():
        failed.append("no entry in the start menu")
    link = ["reg", "query", r"HKCU\Software\Classes\stremio\shell\open\command", "/ve"]
    if str(launcher) not in subprocess.run(link, capture_output=True, text=True).stdout:
        failed.append("stremio links do not open it")
    subprocess.run([installed / "unins000.exe", "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"], check=True)
    for _ in range(20):
        if not installed.exists():
            break
        time.sleep(1)
    left = [str(p) for p in installed.rglob("*")] if installed.exists() else []
    if left or menu.exists() or subprocess.run(link, capture_output=True).returncode == 0:
        failed.append(f"the uninstaller leaves {left[:10]}")

print("\n".join(failed) or "all well")
sys.exit(1 if failed else 0)
