#!/usr/bin/env python3
"""Installs what pack.py made, as a user would, and starts it: smoke.py <system> <folder for logs and screenshots> [<part>]

A part, for several computers at once: "start" (all but play.py), or "play" or "tray" (this part of play.py).

With QUICK=true in the environment only the installed app is started, once, and plays a video.
Fails when a library does not load, the window or its pictures do not come, the start-up cache is not taken or the app writes an error.
"""
import os, re, subprocess, sys, time, zipfile
from pathlib import Path
from machine import another_time_zone, memory, processes, quick, screenshot, start, stop, system, windows, work

out = Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
dist = Path(__file__).resolve().parent.parent / "build/dist"
failed = []
part = next((word for word in sys.argv[3:] if not word.startswith("--")), "")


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


def shown(log, seconds):
    """Waits for the app's first picture, and [seconds] more."""
    for _ in range(80):
        if log.exists() and "TIME picture" in log.read_text(encoding="utf-8", errors="replace"):
            break
        time.sleep(0.25)
    time.sleep(seconds)


def window(launcher, name, options, *args, seconds=2):
    """Does the window come? With a picture of it, [seconds] after its first picture is shown."""
    log = out / f"{name}.txt"
    start(launcher, log, options_of(name, options), *args)
    shown(log, seconds)
    runs = processes()
    print(f"{name}: memory {memory() if runs else 'none'}")
    screenshot(out / f"{name}.png")
    stop()
    time.sleep(1)
    text = written(name)
    if not runs or "TIME window" not in text:
        failed.append(f"{name}: no window")
    elif "TIME picture" not in text:
        failed.append(f"{name}: no picture is shown")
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
    another_time_zone()
    installer = next(dist.glob("*-setup.exe"))

    def install(name, **more):
        subprocess.run([installer, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", f"/LOG={out / name}.txt"], env=dict(os.environ, **more), check=True, timeout=300)

    install("install")
    installed = Path(os.environ["LOCALAPPDATA"]) / "Programs/StreamDL"
    apps = {"installed": installed / "StreamDL.exe"}
    if part in ("", "start") and not quick:
        with zipfile.ZipFile(next(dist.glob("*.zip"))) as file:
            file.extractall(work / "portable")
        apps["portable"] = work / "portable/StreamDL/StreamDL.exe"

if quick:
    apps = dict([next(iter(apps.items()))])
if part in ("", "start"):
    for name, launcher in apps.items():
        check(launcher, f"{name}-check")
        first = window(launcher, f"{name}-first", "-Dstreamdl.fake=true", "home")
        second = first if quick else window(launcher, f"{name}-second", "-Dstreamdl.fake=true", "detail/series/fake%3Ashow1")
        # The start-up cache is taken; in an unpacked zip from the second start on (JarDates).
        if "[aot]" in second or ("[aot]" in first and name != "portable"):
            failed.append(f"{name}: the start-up cache is not taken")
name, launcher = next(iter(apps.items()))
if part in ("", "start") and not quick:
    window(launcher, f"{name}-real", "", seconds=8)
if part != "start":
    if subprocess.run([sys.executable, Path(__file__).with_name("play.py"), system, launcher, out, *sys.argv[3:]]).returncode != 0:
        failed.append("playing a video: see above")

if windows:
    menu = Path(os.environ["APPDATA"]) / "Microsoft/Windows/Start Menu/Programs/StreamDL.lnk"
    if not menu.exists():
        failed.append("no entry in the start menu")
    link = ["reg", "query", r"HKCU\Software\Classes\stremio\shell\open\command", "/ve"]
    if str(launcher) not in subprocess.run(link, capture_output=True, text=True).stdout:
        failed.append("stremio links do not open it")
if windows and part in ("", "start") and not quick:
    # Once more over a running one, which ends by itself; what an older version had goes, and what is the user's stays.
    listed, old, own = installed / "app/files.txt", installed / "app/old/old.jar", [installed / "mine.txt", installed / "app/mine.txt"]
    old.parent.mkdir()
    for file in [old, *own]:
        file.write_text("x")
    listed.write_text("app\\old\\old.jar\n" + listed.read_text(encoding="utf-8"), encoding="utf-8")
    start(launcher, out / "ended.txt", options_of("ended", "-Dstreamdl.fake=true"), "home")
    shown(out / "ended.txt", 2)
    # (It asks the app with the same folder to end.)
    install("install-again", JAVA_TOOL_OPTIONS=options_of("ended", ""))
    if processes() or "TIME ended" not in written("ended"):
        failed.append("the installer does not end the app as it should")
    if old.parent.exists() or not all(file.exists() for file in own) or not (installed / "StreamDL.exe").exists():
        failed.append("the installer does not leave the right files")
    for file in own:
        file.unlink()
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
