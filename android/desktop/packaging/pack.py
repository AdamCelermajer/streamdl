#!/usr/bin/env python3
"""Turns the app that Gradle's `createReleaseDistributable` made into what is given to people.

    pack.py windows-x64 | macos-arm64 | macos-x64 | linux-x64      (linux only to try it: no installer)

In build/dist: StreamDL-<version>-<system>.dmg, or -setup.exe and .zip; the finished app itself in build/dist/app.
Nothing is signed with a certificate. On a Mac the app gets an ad hoc signature: without one it does not start there.
"""
import hashlib, os, plistlib, re, shutil, subprocess, sys, tempfile, time, zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

system = sys.argv[1]
desktop = Path(__file__).resolve().parent.parent
root = desktop.parent.parent
packaging = desktop / "packaging"
version = re.search(r'versionName = "(.+)"', (desktop.parent / "app/build.gradle.kts").read_text(encoding="utf-8"))[1]
mac, windows = system.startswith("macos"), system.startswith("windows")
dist = desktop / "build/dist"
# The date of all jars (seconds, even: zips count in steps of two).
DATE = 1_767_225_600


def run(*command, **options):
    print("+", *command, flush=True)
    return subprocess.run([str(c) for c in command], check=True, **options)


def size(path):
    return sum(f.stat().st_size for f in path.rglob("*") if f.is_file() and not f.is_symlink())


shutil.rmtree(dist, ignore_errors=True)
name = "StreamDL.app" if mac else "StreamDL"
app = dist / "app" / name
shutil.copytree(desktop / "build/compose/binaries/main-release/app" / name, app, symlinks=True)
if mac:
    jars, launcher = app / "Contents/app", app / "Contents/MacOS/StreamDL"
elif windows:
    jars, launcher = app / "app", app / "StreamDL.exe"
else:
    jars, launcher = app / "lib/app", app / "bin/StreamDL"
resources = jars / "resources"

# The jars without compression: they load faster, and the installer packs them all together, much smaller.
# JNA's own library beside the others, for this system only: it is not unpacked at each start.
jna = {"windows-x64": "win32-x86-64/jnidispatch.dll", "macos-arm64": "darwin-aarch64/libjnidispatch.jnilib",
       "macos-x64": "darwin-x86-64/libjnidispatch.jnilib", "linux-x64": "linux-x86-64/libjnidispatch.so"}[system]
for jar in jars.glob("*.jar"):
    new = jar.with_suffix(".new")
    with zipfile.ZipFile(jar) as old, zipfile.ZipFile(new, "w", zipfile.ZIP_STORED) as out:
        for entry in {e.filename: e for e in old.infolist() if not e.is_dir()}.values():
            if entry.filename == "com/sun/jna/" + jna:
                (resources / Path(jna).name).write_bytes(old.read(entry))
            if "jnidispatch" in entry.filename or entry.filename.endswith(".kotlin_module"):
                continue
            out.writestr(zipfile.ZipInfo(entry.filename), old.read(entry))
    os.replace(new, jar)
    os.utime(jar, (DATE, DATE))

licenses = resources / "licenses"
shutil.copytree(packaging / "licenses", licenses, dirs_exist_ok=True)
shutil.copy(root / "LICENSE", licenses / "StreamDL-GPL-3.0.txt")
shutil.copy(packaging / "sources.txt", licenses / "SOURCES.txt")
if mac or windows:
    target = {"windows-x64": "x86_64-pc-windows-msvc", "macos-arm64": "aarch64-apple-darwin", "macos-x64": "x86_64-apple-darwin"}[system]
    run(sys.executable, packaging / "sources.py", "rust", target, licenses / "NOTICES-RUST.txt")
# What exactly this build is made of.
java = next(app.rglob("release")).read_text(encoding="utf-8")
fixed = re.search(r"/jdk-([\d.]+)%2B", (packaging / "java.sh").read_text(encoding="utf-8"))[1]
assert not (mac or windows) or f'JAVA_VERSION="{fixed}"' in java, f"another Java than {fixed}: {java}"
commit = os.environ.get("GITHUB_SHA") or subprocess.run(["git", "-C", str(root), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
sums = [f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}" for f in sorted([*jars.glob("*.jar"), *resources.glob("*")]) if f.is_file()]
fetched = [f"{address} {sum_}" for address, sum_ in re.findall(r"fetch (https://\S+) \\\n\s+(\w{64})", (packaging / "natives.sh").read_text(encoding="utf-8"))] if windows else \
    (packaging / "mpvkit.txt").read_text(encoding="utf-8").splitlines() if mac else []
(licenses / "BUILD.txt").write_text("\n".join([f"StreamDL {version} for {system}, commit {commit}", "", "Java:", java.strip(), "",
    "Fetched for libmpv (sha256):", *fetched, "", "Files (sha256):", *sums, ""]), encoding="utf-8", newline="\n")

cfg = jars / "StreamDL.cfg"
settings = cfg.read_text(encoding="utf-8")
settings = re.sub(r"(java-options=-Djpackage.app-version=).*", rf"\g<1>{version}", settings)
settings = settings.rstrip("\n") + f"\njava-options=-Dstreamdl.jarDate={DATE * 1000}\n"
cfg.write_text(settings, encoding="utf-8", newline="\n")
if mac:
    info = app / "Contents/Info.plist"
    plist = plistlib.loads(info.read_bytes())
    plist["CFBundleShortVersionString"] = plist["CFBundleVersion"] = version
    info.write_bytes(plistlib.dumps(plist))


def sign():
    if mac:
        run("codesign", "--force", "--deep", "--sign", "-", app)
        run("codesign", "--verify", "--deep", "--strict", app)


# Java's start-up cache (JEP 483, 514): the app shows its screens once, Java notes what it loads, and keeps it in a form
# that is only mapped into memory at the next start.
sign()
cache = jars / "start.aot"
with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as temp:
    notes = Path(temp) / "start.aotconf"

    def java(options, seconds):
        env = dict(os.environ, JAVA_TOOL_OPTIONS=f"-Dstreamdl.home={Path(temp) / 'home'} -Dstreamdl.fake=true {options}")
        run(launcher, env=env, timeout=seconds)

    java(f"-Dstreamdl.check=screens -XX:AOTMode=record -XX:AOTConfiguration={notes}", 180)
    java(f"-XX:AOTMode=create -XX:AOTConfiguration={notes} -XX:AOTCache={cache}", 180)
assert cache.stat().st_size > 20_000_000, "no start-up cache"
os.utime(cache, (DATE, DATE))
cfg.write_text(settings + "java-options=-XX:AOTCache=$APPDIR/start.aot\n", encoding="utf-8", newline="\n")
sign()

print(f"\nThe app, {size(app) / 1e6:.0f} MB:")
parts = [(size(p) if p.is_dir() else p.stat().st_size, p) for p in [*jars.glob("*"), *resources.glob("*"), *app.rglob("lib/modules"), *app.rglob("*jvm.*")] if p != resources]
for bytes_, part in sorted(parts, reverse=True)[:14]:
    print(f"{bytes_ / 1e6:8.1f} MB  {part.relative_to(app)}")

base = dist / f"StreamDL-{version}-{system}"
if mac:
    disk, plain = dist / "disk", dist / "plain.dmg"
    disk.mkdir()
    run("ditto", app, disk / name)
    (disk / "Applications").symlink_to("/Applications")
    # Finder's view of it: the two icons side by side (written with Python's ds_store).
    shutil.copy(packaging / "disk.DS_Store", disk / ".DS_Store")
    for attempt in range(5):
        try:
            run("hdiutil", "create", "-volname", "StreamDL", "-srcfolder", disk, "-fs", "HFS+", "-format", "UDRO", "-ov", plain)
            break
        except subprocess.CalledProcessError:  # "Resource busy": the runner's Spotlight looks at it
            if attempt == 4:
                raise
            time.sleep(5)
    # (A step of its own: only so it is packed with all processors.)
    run("hdiutil", "convert", plain, "-format", "ULMO", "-ov", "-o", f"{base}.dmg")
    plain.unlink()
    shutil.rmtree(disk)
elif windows:
    inside = sorted(app.rglob("*"))
    # (By this list the next version finds what it has no more use for. Not in the zip: that is unpacked anew.)
    files = [str(file.relative_to(app)) for file in inside if file.is_file()]
    (jars / "files.txt").write_text("\n".join([*files, str((jars / "files.txt").relative_to(app))]), encoding="utf-8")
    # Both at once: each of them uses one processor.
    inno = Path(os.environ["ProgramFiles(x86)"]) / "Inno Setup 6/ISCC.exe"
    with ThreadPoolExecutor() as side:
        installer = side.submit(run, inno, "/Qp", f"/DVersion={version}", f"/DApp={app}", f"/O{dist}", f"/F{base.name}-setup", packaging / "StreamDL.iss")
        with zipfile.ZipFile(f"{base}.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
            for file in inside:
                out.write(file, file.relative_to(app.parent))
        installer.result()
for file in sorted(dist.glob("StreamDL-*")):
    print(f"{file.stat().st_size / 1e6:8.1f} MB  {file.name}")
