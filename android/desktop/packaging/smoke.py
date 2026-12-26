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


def screenshot(name):
    file = out / f"{name}.png"
    if system.startswith("macos"):
        subprocess.run(["screencapture", "-x", file])
    else:
        subprocess.run(["powershell", "-NoProfile", "-Command",
            "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $s=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds;"
            "$b=New-Object System.Drawing.Bitmap $s.Width,$s.Height; [System.Drawing.Graphics]::FromImage($b).CopyFromScreen(0,0,0,0,$b.Size);"
            f"$b.Save('{file}')"])


def memory(pid):
    if system.startswith("macos"):
        text = subprocess.run(["footprint", str(pid)], capture_output=True, text=True).stdout
        found = re.search(r"Footprint: (.+?) \(", text) or re.search(r"phys_footprint: (.+)", text)
        return found[1] if found else "?"
    get = f"$p=Get-Process -Id {pid}; '{{0}} MB private, {{1}} MB working set' -f [int]($p.PrivateMemorySize64/1MB),[int]($p.WorkingSet64/1MB)"
    return subprocess.run(["powershell", "-NoProfile", "-Command", get], capture_output=True, text=True).stdout.strip()


def start(launcher, name, options, seconds):
    """Starts it, takes a picture after [seconds] and ends it. Returns what it wrote."""
    log = out / f"{name}.txt"
    env = dict(os.environ, JAVA_TOOL_OPTIONS=f"-Dstreamdl.times=true -Dstreamdl.home={work / name} {options}")
    with open(log, "wb") as file:
        app = subprocess.Popen([str(launcher)], env=env, stdout=file, stderr=subprocess.STDOUT)
        try:
            code = app.wait(timeout=seconds)
        except subprocess.TimeoutExpired:
            code = None
            print(f"{name}: memory {memory(app.pid)}")
            screenshot(name)
            app.kill()
            app.wait()
    text = log.read_text(encoding="utf-8", errors="replace")
    print(f"--- {name}, {'still running' if code is None else f'exit {code}'}\n{text}", flush=True)
    if re.search(r"Exception|Error|Unable to (map|use)", text):
        failed.append(f"{name}: an error in its output")
    return code, text


def check(launcher, name):
    code, text = start(launcher, f"{name}-check", "-Dstreamdl.check=true -Xlog:aot*=warning,class+path=off", 60)
    if code != 0 or "CHECK bridge" not in text or "CHECK mpv-version" not in text:
        failed.append(f"{name}: the check of the libraries")


def window(launcher, name, options, seconds=12):
    code, text = start(launcher, name, options, seconds)
    if code is not None or "TIME window" not in text:
        failed.append(f"{name}: no window")


if system.startswith("macos"):
    disk = work / "disk"
    subprocess.run(["hdiutil", "attach", "-nobrowse", "-mountpoint", disk, next(dist.glob("*.dmg"))], check=True)
    subprocess.run(["ditto", disk / "StreamDL.app", work / "StreamDL.app"], check=True)
    subprocess.run(["hdiutil", "detach", disk])
    subprocess.run(["codesign", "--verify", "--deep", "--strict", work / "StreamDL.app"], check=True)
    apps = {"disk-image": work / "StreamDL.app/Contents/MacOS/StreamDL"}
else:
    installer = next(dist.glob("*-setup.exe"))
    subprocess.run([installer, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", f"/LOG={out / 'install.txt'}"], check=True)
    installed = Path(os.environ["LOCALAPPDATA"]) / "Programs/StreamDL"
    with zipfile.ZipFile(next(dist.glob("*.zip"))) as file:
        file.extractall(work / "portable")
    apps = {"installed": installed / "StreamDL.exe", "portable": work / "portable/StreamDL/StreamDL.exe"}

for name, launcher in apps.items():
    check(launcher, name)
    # Twice: the first start of a program is checked by the system's virus scanner.
    window(launcher, f"{name}-fake-1", "-Dstreamdl.fake=true")
    window(launcher, f"{name}-fake-2", "-Dstreamdl.fake=true")
name, launcher = next(iter(apps.items()))
window(launcher, f"{name}-real", "", 20)
# What the start-up cache brings.
window(launcher, f"{name}-no-cache", "-Dstreamdl.fake=true -XX:AOTMode=off")
window(launcher, f"{name}-no-move", "-Dstreamdl.fake=true -XX:+UnlockDiagnosticVMOptions -XX:ArchiveRelocationMode=0")

if system.startswith("windows"):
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
