#!/usr/bin/env python3
"""The licence texts and the sources of what the app contains (sources.txt).

    sources.py notices                  writes licenses/NOTICES.txt, after a change of sources.txt
    sources.py rust <target> <file>     the licence texts of the Rust libraries (pack.py calls it)
    sources.py collect <folder>         the exact sources of all parts under a GPL, LGPL or MPL licence, to go with a release. For Linux
                                        of all parts: libmpv is one library under the GPL there. With the scripts that build them
"""
import hashlib, io, json, re, subprocess, sys, tarfile, tempfile, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

packaging = Path(__file__).resolve().parent
root = packaging.parent.parent.parent
TEXT = re.compile(r"(licen[cs]e|copying|copyright|notice|patents|unlicense|\bftl)", re.I)
NO_TEXT = re.compile(r"\.(py|sh|h|c|rs|json|toml|ya?ml|png|spdx)$", re.I)


def parts():
    for line in (packaging / "sources.txt").read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.startswith("#"):
            yield [field.strip() for field in line.split("|")]


def git(folder, *command):
    return subprocess.run(["git", "-C", str(folder), *command], check=True, capture_output=True).stdout


def fetch(address, version, folder, *options):
    """The files of [version] in [folder], as a git repository without a checkout. Its commit."""
    git(folder, "init", "-q")
    git(folder, "remote", "add", "origin", address)
    try:
        git(folder, "fetch", "-q", "--depth", "1", *options, "origin", version)
        return "FETCH_HEAD"
    except subprocess.CalledProcessError:  # a server that gives only what has a name
        git(folder, "fetch", "-q", *options, "--tags", "origin", "+refs/heads/*:refs/remotes/origin/*")
        return version


def archive(address, version):
    """The bytes of a source that is given out as an archive; [version] is its checksum."""
    data = urllib.request.urlopen(address).read()
    if hashlib.sha256(data).hexdigest() != version.removeprefix("sha256:"):
        sys.exit("wrong checksum: " + address)
    return data


def write(file, head, texts):
    """[texts]: (part, text). The same text comes once, under all its parts."""
    by_text = {}
    for part, text in texts:
        text = "\n".join(line.rstrip() for line in text.replace("\r", "").replace("\f", "").strip("\n").split("\n"))
        names = by_text.setdefault(re.sub(r"\s+", " ", text), (text, []))[1]
        if part not in names:
            names.append(part)
    line = "=" * 100
    file.write_text(head + "".join(f"\n{line}\n{', '.join(names)}\n{line}\n\n{text}\n" for text, names in by_text.values()), encoding="utf-8", newline="\n")
    print(f"{file}: {len(by_text)} texts, {file.stat().st_size / 1e3:.0f} kB")


def notices():
    def texts(part):
        system, name, licence, address, version = part
        if name == "Java":  # (Its texts are in the runtime.)
            return []
        if address.endswith(".tar.gz"):
            with tarfile.open(fileobj=io.BytesIO(archive(address, version))) as files:
                return [(name, files.extractfile(f).read().decode("utf-8", "replace")) for f in files if f.isfile() and f.name.count("/") == 1 and TEXT.search(f.name.split("/")[1])
                        and not NO_TEXT.search(f.name)]
        with tempfile.TemporaryDirectory() as folder:
            commit = fetch(address, version, folder, "--filter=blob:none")
            files = [f for f in git(folder, "ls-tree", "--name-only", commit).decode().splitlines() if TEXT.search(f) and not NO_TEXT.search(f)]
            found = []
            for file in files:
                kind = git(folder, "ls-tree", commit, "--", file).split()[1]
                inside = [file] if kind == b"blob" else git(folder, "ls-tree", "-r", "--name-only", commit, file + "/").decode().splitlines()
                found += [(f"{name} {version}", git(folder, "show", f"{commit}:{f}").decode("utf-8", "replace")) for f in inside if not NO_TEXT.search(f)]
            print(f"{name} {version}: {', '.join(files) or 'NOTHING'}", flush=True)
            return found

    with ThreadPoolExecutor(6) as pool:
        all_texts = [text for found in pool.map(texts, parts()) for text in found]
    write(packaging / "licenses/NOTICES.txt", "The licences of what is inside libmpv, and of stremio-core, JNA and Skia. The exact versions and where\ntheir sources are: SOURCES.txt.\n", all_texts)


def rust(target, file):
    command = ["cargo", "metadata", "--locked", "--format-version", "1", "--filter-platform", target, "--manifest-path", str(root / "rust/bridge/Cargo.toml")]
    data = json.loads(subprocess.run(command, check=True, capture_output=True).stdout)
    packages, nodes = {p["id"]: p for p in data["packages"]}, {n["id"]: n for n in data["resolve"]["nodes"]}
    # What is linked in: no tools of the build or of the tests.
    used, todo = set(), [data["resolve"]["root"]]
    while todo:
        package = todo.pop()
        if package not in used:
            used.add(package)
            todo += [d["pkg"] for d in nodes[package]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]
    texts, names = [], []
    for package in sorted((packages[p] for p in used), key=lambda p: (p["name"], p["version"])):
        folder, name = Path(package["manifest_path"]).parent, f"{package['name']} {package['version']}"
        if not package["source"] and package["name"] != "librqbit":
            continue
        # (One of several in a repository, as stremio-core's: the licence lies at the top.)
        places = [folder, *folder.parents[:2]] if (package["source"] or "").startswith("git+") else [folder]
        found = next(filter(None, ([f for f in sorted(p.iterdir()) if f.is_file() and TEXT.search(f.name) and not NO_TEXT.search(f.name)] for p in places)), [])
        source = package["repository"] or f"https://crates.io/crates/{package['name']}"
        names.append(f"{name}: {package['license'] or package['license_file'] or 'see below'}. {source}" + ("" if found else " (without a text of its own)"))
        texts += [(name, f.read_text(encoding="utf-8", errors="replace")) for f in found]
    write(Path(file), "The Rust libraries inside the app, with their licences:\n\n" + "\n".join(names) + "\n", texts)


def collect(folder):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    listed = list(parts())
    # (Also what the Linux build only takes headers or generated code from.)
    lines = [line.split() for line in (packaging / "linux/parts.txt").read_text(encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")]
    known = {part[4] for part in listed if part[0] == "linux"}
    listed += [["linux", address.rsplit("/", 1)[1].removesuffix(".git"), "", address, commit] for _, address, commit in lines if commit not in known]
    for system, name, licence, address, version in listed:
        # (With what they are built by. JNA is taken under the Apache licence.)
        if system != "linux" and not re.search("GPL|MPL", licence) and not re.search("-build$|-cmake$", name) or name == "JNA":
            continue
        file = folder / (re.sub(r"[^A-Za-z0-9.]+", "-", f"{name}-{version.split(':')[-1][:40]}") + ".tar.gz")
        if address.endswith(".tar.gz"):
            file = folder / address.rsplit("/", 1)[1]
        if file.exists():
            continue
        new = file.with_suffix(".new")
        if address.endswith(".tar.gz"):
            new.write_bytes(archive(address, version))
        else:
            with tempfile.TemporaryDirectory(dir=folder) as temp:
                source = Path(temp) / file.name.removesuffix(".tar.gz")
                source.mkdir()
                git(source, "checkout", "-q", fetch(address, version, source))
                if name != "OpenSSL":  # (Its submodules are for its tests only.)
                    git(source, "-c", "url.https://github.com/.insteadOf=git://github.com/", "submodule", "update", "-q", "--init", "--recursive", "--depth", "1")
                with tarfile.open(new, "w:gz") as out:
                    out.add(source, source.name, filter=lambda entry: None if entry.name.endswith("/.git") else entry)
        new.rename(file)
        print(f"{file.stat().st_size / 1e6:8.1f} MB  {file.name}", flush=True)
    recipe = git(root, "log", "-1", "--format=%H", "--", "android/desktop/packaging/linux", "android/desktop/packaging/natives.sh").decode().strip()
    file = folder / f"libmpv-linux-build-{recipe}.tar.gz"
    git(root, "archive", f"--prefix={file.name.removesuffix('.tar.gz')}/", "-o", str(file.resolve()), recipe, "LICENSE", "android/desktop/packaging")
    print(f"{file.stat().st_size / 1e6:8.1f} MB  {file.name}", flush=True)


{"notices": notices, "rust": rust, "collect": collect}[sys.argv[1]](*sys.argv[2:])
