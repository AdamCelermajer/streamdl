#!/usr/bin/env python3
"""Writes what the app looks for to bring itself up to date: desktop.json, and desktop.json.sig with the maker's signature.

    update.py <folder with the files of a release> <key file>

tools/release.sh calls it: the files StreamDL-<version>-windows-x64-setup.exe, -macos-arm64.dmg, -macos-x64.dmg and
-linux-x64.deb lie in the folder (a system without a file gets no update; the .deb is the update for every Linux), and both new
files go to the release beside them. The key (Ed25519, PEM) never goes to a server that builds. Its other half is in Updater.kt.
"""
import base64, hashlib, json, re, subprocess, sys
from pathlib import Path

folder, key = Path(sys.argv[1]), sys.argv[2]
desktop = Path(__file__).resolve().parent.parent
version = re.search(r'versionName = "(.+)"', (desktop.parent / "app/build.gradle.kts").read_text(encoding="utf-8"))[1]
names = {"windows-x64": f"StreamDL-{version}-windows-x64-setup.exe", "mac-arm64": f"StreamDL-{version}-macos-arm64.dmg", "mac-x64": f"StreamDL-{version}-macos-x64.dmg",
         "linux-x64": f"StreamDL-{version}-linux-x64.deb"}
found = {system: folder / name for system, name in names.items() if (folder / name).is_file()}
if not found:
    sys.exit(f"No file of version {version} in {folder}")

listed = {"version": version}
for system, file in found.items():
    listed[system] = {"name": file.name, "size": file.stat().st_size, "sha256": hashlib.sha256(file.read_bytes()).hexdigest()}
text, signature = folder / "desktop.json", folder / "desktop.json.sig"
text.write_bytes((json.dumps(listed, indent=2) + "\n").encode())
subprocess.run(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", key, "-in", str(text), "-out", str(signature)], check=True)

# The key is the one the app knows: with another one no app would take the update.
public = subprocess.run(["openssl", "pkey", "-in", key, "-pubout", "-outform", "DER"], check=True, capture_output=True).stdout
known = re.search(r'KEY = "(.+)"', (desktop / "src/main/kotlin/dev/streamdl/app/desktop/update/Updater.kt").read_text(encoding="utf-8"))[1]
if base64.b64encode(public).decode() != known:
    text.unlink()
    signature.unlink()
    sys.exit("This is not the key the app knows (Updater.kt)")
assert signature.stat().st_size == 64
print(text.read_text())
for system in names.keys() - found.keys():
    print(f"Nothing for {system}")
