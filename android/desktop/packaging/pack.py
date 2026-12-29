#!/usr/bin/env python3
"""Makes the finished app of the jars that Gradle's `releaseJars` made (on any system), and what is given to people.

    pack.py windows-x64 | macos-arm64 | macos-x64 | linux-x64

In build/dist: StreamDL-<version>-<system>.dmg, or -setup.exe and .zip, or .deb and .rpm; the finished app itself in build/dist/app.
Needs the libraries in natives/<system>, and the Java that goes with it in JAVA_HOME.
With QUICK=true in the environment it is packed fast and larger, and without the .zip.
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
quick = os.environ.get("QUICK") == "true"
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
if mac:
    jars, launcher = app / "Contents/app", app / "Contents/MacOS/StreamDL"
elif windows:
    jars, launcher = app / "app", app / "StreamDL.exe"
else:
    jars, launcher = app / "lib/app", app / "bin/StreamDL"
resources = jars / "resources"
JAVA_HOME = Path(os.environ["JAVA_HOME"])
JAVA = int(re.search(r'JAVA_VERSION="(\d+)', (JAVA_HOME / "release").read_text(encoding="utf-8"))[1])

# What exactly the app is made of. (The program itself first: Java takes the first class of a name.)
made_of = sorted((desktop / "build/jars").glob("*.jar"), key=lambda jar: (not jar.name.startswith("StreamDL-"), jar.name))
sums = [f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}" for f in made_of]
# The libraries inside the jars that this system needs lie beside them: nothing is unpacked at a start.
skia = {"windows-x64": ["skiko-windows-x64.dll", "icudtl.dat"], "linux-x64": ["libskiko-linux-x64.so"]}.get(system, [f"libskiko-{system}.dylib"])
jna = {"windows-x64": "win32-x86-64/jnidispatch.dll", "macos-arm64": "darwin-aarch64/libjnidispatch.jnilib",
       "macos-x64": "darwin-x86-64/libjnidispatch.jnilib", "linux-x64": "linux-x86-64/libjnidispatch.so"}[system]
BESIDE = {name: name for name in (*skia, skia[0] + ".sha256")} | {"com/sun/jna/" + jna: "resources/" + Path(jna).name}
OF_A_SYSTEM = re.compile(r"(lib)?skiko-[^/]+$|icudtl\.dat$|com/sun/jna/.*jnidispatch")


def join(parts, out):
    """[parts], in the order Java looks through them, as one jar without compression: at a start Java opens one file in place of
    75 (a virus scanner reads each), nothing has to be unpacked, and the installer packs it all together, much smaller."""
    seen, services, beside = set(), {}, dict(BESIDE)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as whole:
        for part in parts:
            with zipfile.ZipFile(part) as jar:
                files = {e.filename: e for e in jar.infolist() if not e.is_dir()}
                # Classes for newer versions of Java take the place of the others.
                newest = {}
                for name in files:
                    if (m := re.match(r"META-INF/versions/(\d+)/(.+)", name)) and int(m[1]) <= JAVA:
                        newest[m[2]] = max(newest.get(m[2], (0, "")), (int(m[1]), name))
                for name in dict.fromkeys([*files, *newest]):
                    if name in beside:
                        (out.parent / beside.pop(name)).write_bytes(jar.read(files[name]))
                    if name in seen or name.startswith("META-INF/versions/") or OF_A_SYSTEM.match(name) or \
                            name.endswith((".kotlin_module", "module-info.class", "META-INF/MANIFEST.MF", ".SF", ".RSA", ".DSA")):
                        continue
                    data = jar.read(files[newest[name][1]] if name in newest else files[name])
                    if name.startswith("META-INF/services/"):
                        services[name] = services.get(name, b"") + data + b"\n"
                        continue
                    seen.add(name)
                    whole.writestr(zipfile.ZipInfo(name), data)
        for name, data in services.items():
            # What is found by its name alone, and was taken for unused (shrink.pro).
            wanted = [line.split("#")[0].strip() for line in data.decode().splitlines()]
            lost = [one for one in wanted if one and one.replace(".", "/") + ".class" not in seen]
            assert not lost, f"{name} names what is not in the app: {lost}"
            whole.writestr(zipfile.ZipInfo(name), data)
    assert not beside, f"not in the jars: {beside}"


def make_app(temp):
    """The program that starts it, a Java with only the modules that are used, and the jars."""
    inside = temp / "inside"
    (inside / "resources").mkdir(parents=True)
    join(made_of, inside / "StreamDL.jar")
    shutil.copytree(desktop / "natives" / system, inside / "resources", dirs_exist_ok=True)
    # (jdk.accessibility: where a screen reader is set up, Java on Windows does not start without it.
    # java.management: what is measured with -Dstreamdl.times=true.)
    run(JAVA_HOME / "bin/jlink", "--add-modules", "java.desktop,java.logging,jdk.crypto.ec,jdk.unsupported,jdk.accessibility,java.management",
        "--strip-debug", "--no-header-files", "--no-man-pages", "--strip-native-commands", "--exclude-files=glob:/java.desktop/lib/fonts/**", "--output", temp / "runtime")
    fixed = [line for line in (packaging / "java-options.txt").read_text(encoding="utf-8").splitlines() if line.startswith("-")]
    options = [f"-Dcompose.application.resources.dir=$APPDIR{os.sep}resources", "-Dcompose.application.configure.swing.globals=true", *fixed,
               "-Djna.boot.library.path=$APPDIR/resources", "-Dskiko.library.path=$APPDIR", *(["-Xdock:name=StreamDL"] if mac else []),
               f"-Dstreamdl.jarDate={DATE * 1000}"]
    more = ["--icon", packaging / ("StreamDL.icns" if mac else "StreamDL.ico" if windows else "linux/StreamDL.png")]
    if mac:
        more += ["--mac-package-identifier", "io.github.adamcelermajer.streamdl"]
    # (A version of macOS apps may not begin with 0 when jpackage makes them: it is set right below.)
    run(JAVA_HOME / "bin/jpackage", "--type", "app-image", "--name", "StreamDL", "--input", inside, "--runtime-image", temp / "runtime",
        "--main-jar", "StreamDL.jar", "--main-class", "dev.streamdl.app.desktop.MainKt", "--copyright", "GPL-3.0",
        "--app-version", "1.0.0" if mac and version.startswith("0.") else version, "--dest", app.parent, *more,
        *(word for option in options for word in ("--java-options", option)))


with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as temp:
    make_app(Path(temp))
os.utime(jars / "StreamDL.jar", (DATE, DATE))
cfg = jars / "StreamDL.cfg"
settings = re.sub(r"(java-options=-Djpackage.app-version=).*", rf"\g<1>{version}", cfg.read_text(encoding="utf-8")).rstrip("\n") + "\n"
cfg.write_text(settings, encoding="utf-8", newline="\n")
if mac:
    # Java's own libraries: without the signature of who built them, and signed anew where macOS starts nothing without (Apple's chips).
    java_code = [*app.rglob("runtime/**/*.dylib"), *app.rglob("jspawnhelper"), *resources.glob("*.jnilib")]
    run("codesign", "--remove-signature", *java_code, launcher)
    shutil.rmtree(app / "Contents/runtime/Contents/_CodeSignature", ignore_errors=True)
    if system == "macos-arm64":
        run("codesign", "--force", "--sign", "-", *java_code, app / "Contents/runtime")
    (app / "Contents/Info.plist").write_bytes(plistlib.dumps({
        "CFBundleName": "StreamDL", "CFBundleExecutable": "StreamDL", "CFBundleIconFile": "StreamDL.icns", "CFBundlePackageType": "APPL",
        "CFBundleIdentifier": "io.github.adamcelermajer.streamdl", "CFBundleInfoDictionaryVersion": "6.0",
        "CFBundleShortVersionString": version, "CFBundleVersion": version, "NSHumanReadableCopyright": "GPL-3.0",
        "CFBundleDevelopmentRegion": "English", "CFBundleAllowMixedLocalizations": "true",
        "LSApplicationCategoryType": "public.app-category.entertainment", "LSMinimumSystemVersion": "12.0",
        "NSHighResolutionCapable": "true", "NSSupportsAutomaticGraphicsSwitching": "true",
        "CFBundleURLTypes": [{"CFBundleURLName": "Addon links", "CFBundleURLSchemes": ["stremio"]}],
    }))

licenses = resources / "licenses"
shutil.copytree(packaging / "licenses", licenses, dirs_exist_ok=True)
shutil.copy(root / "LICENSE", licenses / "StreamDL-GPL-3.0.txt")
shutil.copy(packaging / "sources.txt", licenses / "SOURCES.txt")
target = {"windows-x64": "x86_64-pc-windows-msvc", "macos-arm64": "aarch64-apple-darwin", "macos-x64": "x86_64-apple-darwin", "linux-x64": "x86_64-unknown-linux-gnu"}[system]
# (Made with the bridge and kept with it, desktop.yml: cargo fetches all sources for it.)
if (notices := desktop / "build/notices" / f"{system}.txt").exists():
    shutil.copy(notices, licenses / "NOTICES-RUST.txt")
else:
    run(sys.executable, packaging / "sources.py", "rust", target, licenses / "NOTICES-RUST.txt")
java = next(app.rglob("release")).read_text(encoding="utf-8")
fixed = re.search(r"/jdk-([\d.]+)%2B", (packaging / "java.sh").read_text(encoding="utf-8"))[1]
assert f'JAVA_VERSION="{fixed}"' in java, f"another Java than {fixed}: {java}"
commit = os.environ.get("GITHUB_SHA") or subprocess.run(["git", "-C", str(root), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
sums += [f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}" for f in sorted([*resources.glob("*"), *resources.glob("video-driver/*.so")]) if f.is_file()]
fetched = [f"{address} {sum_}" for address, sum_ in re.findall(r"fetch (https://\S+) \\\n\s+(\w{64})", (packaging / "natives.sh").read_text(encoding="utf-8"))] if windows else \
    (packaging / ("mpvkit.txt" if mac else "linux/parts.txt")).read_text(encoding="utf-8").splitlines()
(licenses / "BUILD.txt").write_text("\n".join([f"StreamDL {version} for {system}, commit {commit}", "", "Java:", java.strip(), "",
    "Fetched for libmpv (sha256):", *fetched, "", "Files (sha256):", *sums, ""]), encoding="utf-8", newline="\n")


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
    run("hdiutil", "convert", plain, "-format", "ULFO" if quick else "ULMO", "-ov", "-o", f"{base}.dmg")
    plain.unlink()
    shutil.rmtree(disk)
elif windows:
    inside = sorted(app.rglob("*"))
    # (By this list the next version finds what it has no more use for. Not in the zip: that is unpacked anew.)
    files = [str(file.relative_to(app)) for file in inside if file.is_file()]
    (jars / "files.txt").write_text("\n".join([*files, str((jars / "files.txt").relative_to(app))]), encoding="utf-8")
    # Both at once: each of them uses one processor. (More make the .deb larger, and need gigabytes of memory.)
    inno = Path(os.environ["ProgramFiles(x86)"]) / "Inno Setup 6/ISCC.exe"
    with ThreadPoolExecutor() as side:
        installer = side.submit(run, inno, "/Qp", f"/DVersion={version}", f"/DApp={app}", f"/O{dist}", f"/F{base.name}-setup", *(["/DQuick"] if quick else []), packaging / "StreamDL.iss")
        if not quick:
            with zipfile.ZipFile(f"{base}.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
                for file in inside:
                    out.write(file, file.relative_to(app.parent))
        installer.result()
else:
    # For Debian and Ubuntu, and for Fedora: the same files. The libraries they need are those every desktop has; what draws, and
    # mostly what decodes, is the system's own driver.
    box = dist / "box"
    shutil.copytree(app, box / "opt/StreamDL", symlinks=True)
    for file, to in (("streamdl.desktop", "usr/share/applications"), ("StreamDL.png", "usr/share/icons/hicolor/256x256/apps"), ("streamdl", "usr/bin")):
        (box / to).mkdir(parents=True, exist_ok=True)
        shutil.copy(packaging / "linux" / file, box / to / file.replace("StreamDL", "streamdl"))
    starter = box / "usr/bin/streamdl"
    starter.write_text(starter.read_text(encoding="utf-8").replace("VERSION", version), encoding="utf-8")
    for one in box.rglob("*"):
        if not one.is_symlink():
            one.chmod(0o755 if one.is_dir() or os.access(one, os.X_OK) else 0o644)
    control = (packaging / "linux/control").read_text(encoding="utf-8").replace("VERSION", version).replace("SIZE", str(size(box) // 1024))
    shutil.copytree(box, dist / "deb", symlinks=True)
    (dist / "deb/DEBIAN").mkdir()
    (dist / "deb/DEBIAN/control").write_text(control, encoding="utf-8")
    level = 1 if quick else 9
    rpm = {"version": version, "box": box, "_topdir": dist / "rpm", "_rpmdir": dist, "_dbpath": dist / "rpm/db", "_build_name_fmt": f"{base.name}.rpm", "_binary_payload": f"w{level}.xzdio",
           "__os_install_post": "%{nil}", "_build_id_links": "none", "debug_package": "%{nil}"}
    # Both at once: each of them uses one processor. (More make the .deb larger, and need gigabytes of memory.)
    with ThreadPoolExecutor() as side:
        other = side.submit(run, "rpmbuild", "--quiet", "-bb", "--target", "x86_64-linux", *(word for k, v in rpm.items() for word in ("--define", f"{k} {v}")), packaging / "linux/streamdl.spec")
        run("dpkg-deb", "--root-owner-group", "-Zxz", f"-z{level}", "--build", dist / "deb", f"{base}.deb", env={**os.environ, "DPKG_DEB_THREADS_MAX": "1"})
        other.result()
    for one in ("box", "deb", "rpm"):
        shutil.rmtree(dist / one)
for file in sorted(dist.glob("StreamDL-*")):
    print(f"{file.stat().st_size / 1e6:8.1f} MB  {file.name}")
