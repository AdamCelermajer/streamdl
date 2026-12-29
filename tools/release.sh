#!/bin/bash
# A release, from the tag to the moment it is public. Run it in a clean checkout of the commit that is released.
#
#   tools/release.sh check   <notes.md>         changes nothing: versions, notes, commit
#   tools/release.sh start   <notes.md>         makes the draft of the release, then the tag: GitHub builds everything
#   tools/release.sh sign    <signing.properties>   when Android is built (minutes): fetches the APK, signs it here, adds it
#   tools/release.sh finish  <key.pem>          when all is built: fetches all files, checks them, signs desktop.json, adds it
#   tools/release.sh publish                    checks all once more, asks, and makes the draft public
#
# Nobody sees the release before "publish"; "releases/latest" stays the version before until then. To give a draft up:
# gh release delete v<version> --cleanup-tag
#
# RELEASE_WORDS: a file with private words the notes are checked for, one extended regular expression a line.
# Needs gh, git, python3, openssl 3, Java (JAVA_HOME), and Android's build tools (ANDROID_HOME).
set -euo pipefail
cd "$(dirname "$0")/.."
PATH=${JAVA_HOME:+$JAVA_HOME/bin:}$PATH

REPO=AdamCelermajer/streamdl
APP=io.github.adamcelermajer.streamdl
# The certificate of every version so far: phones take no update with another one.
CERTIFICATE=6b75ac561dca9cef5a0d42c346381275f1ae575c9a66ef0f2041cb0c9d9affa6
WORKFLOWS=(android.yml ios.yml desktop.yml)

fail() { echo "STOP: $*" >&2; exit 1; }
ok() { echo "  ok  $*"; }
version_in() { sed -n 's/.*versionName = "\(.*\)".*/\1/p'; }
code_in() { sed -n 's/.*versionCode = \([0-9]*\).*/\1/p'; }

GRADLE=android/app/build.gradle.kts
VERSION=$(version_in < $GRADLE)
CODE=$(code_in < $GRADLE)
[[ $VERSION =~ ^[0-9]+(\.[0-9]+){1,3}$ ]] || fail "\"$VERSION\" is no version of a release"
TAG=v$VERSION
COMMIT=$(git rev-parse HEAD)
FOLDER=dist/$TAG
# (One for every phone and television: nobody has to know the processor.)
APK=StreamDL-$VERSION-android.apk
BUILT=("StreamDL-ios-$VERSION.ipa" "StreamDL-$VERSION-windows-x64-setup.exe" "StreamDL-$VERSION-windows-x64.zip"
    "StreamDL-$VERSION-macos-arm64.dmg" "StreamDL-$VERSION-macos-x64.dmg" "StreamDL-$VERSION-linux-x64.deb" "StreamDL-$VERSION-linux-x64.rpm")
SIGNED=(desktop.json desktop.json.sig)

# ---- The page -------------------------------------------------------------------------------------

# What each file is for, in the order of the page: name|device|file type|what to know.
FILES=(
    "$APK|Android phone, tablet or TV|APK|Android 8 or newer. For updates, add this repository to Obtainium."
    "StreamDL-ios-$VERSION.ipa|iPhone or iPad|IPA|iOS 16 or newer. Installs with SideStore, [step by step](https://github.com/$REPO/blob/master/docs/IOS_INSTALL.md). No torrents."
    "StreamDL-$VERSION-windows-x64-setup.exe|Windows|installer|Windows 10 or newer."
    "StreamDL-$VERSION-windows-x64.zip|Windows, without installing|ZIP|Unpack it and start StreamDL."
    "StreamDL-$VERSION-macos-arm64.dmg|Mac with an Apple chip|DMG|[Step by step](https://github.com/$REPO/blob/master/docs/DESKTOP_INSTALL.md)."
    "StreamDL-$VERSION-macos-x64.dmg|Mac with an Intel chip|DMG|[Step by step](https://github.com/$REPO/blob/master/docs/DESKTOP_INSTALL.md)."
    "StreamDL-$VERSION-linux-x64.deb|Ubuntu, Debian or Mint (beta)|DEB|Ubuntu 22.04 or Debian 12, or newer. [How to install](https://github.com/$REPO/blob/master/docs/DESKTOP_INSTALL.md#linux-beta)."
    "StreamDL-$VERSION-linux-x64.rpm|Fedora (beta)|RPM|The two newest versions of Fedora. [How to install](https://github.com/$REPO/blob/master/docs/DESKTOP_INSTALL.md#linux-beta)."
)

page() { # <notes.md>: the table of the files, then what is new
    local line file device kind text
    printf '| Your device | Download | |\n|---|---|---|\n'
    for line in "${FILES[@]}"; do
        IFS='|' read -r file device kind text <<< "$line"
        echo "| **$device** | [Download the $kind](https://github.com/$REPO/releases/download/$TAG/$file) | $text |"
    done
    echo
    cat "$1"
}

name_files() { # the names the page shows at its files; the files and their addresses stay as they are
    local id name line file device
    while IFS=$'\t' read -r id name; do
        device="For updates in the app"
        for line in "${FILES[@]}"; do [ "${line%%|*}" != "$name" ] || { IFS='|' read -r file device _ <<< "$line"; }; done
        gh api -X PATCH "repos/$REPO/releases/assets/$id" -f "name=$name" -f "label=$device: $name" >/dev/null
    done < <(gh api "repos/$REPO/releases" --jq ".[] | select(.tag_name == \"$TAG\") | .assets[] | [.id, .name] | @tsv")
    ok "the names of the files"
}

# ---- Checks --------------------------------------------------------------------------------------

check_commit() {
    [ -z "$(git status --porcelain)" ] || fail "there are changes that are not committed"
    local ios; ios=$(sed -n 's/.*MARKETING_VERSION: "\(.*\)".*/\1/p' ios/project.yml)
    [ "$ios" = "$VERSION" ] || fail "Android has version $VERSION, the iPhone $ios (ios/project.yml)"
    git fetch -q origin master
    git merge-base --is-ancestor "$COMMIT" FETCH_HEAD || fail "this commit is not on GitHub's master"
    local before; before=$(gh api "repos/$REPO/releases/latest" --jq .tag_name)
    [ "$before" != "$TAG" ] || fail "$TAG is public already"
    [ "$(printf '%s\n' "${before#v}" "$VERSION" | sort -V | tail -1)" = "$VERSION" ] || fail "$VERSION is not higher than $before"
    git fetch -q origin "refs/tags/$before"
    local code; code=$(git show "FETCH_HEAD:$GRADLE" | code_in)
    [ "$CODE" -gt "$code" ] || fail "versionCode $CODE is not higher than the $code of $before"
    ok "version $VERSION ($CODE) after $before ($code), commit ${COMMIT:0:7} on master"
}

check_apk() {
    local tools about signed
    tools=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | sort -V | tail -1)
    about=$("$tools/aapt2" dump badging "$FOLDER/$APK")
    grep -q "^package: name='$APP' versionCode='$CODE' versionName='$VERSION'" <<< "$about" || fail "not this version: $(head -1 <<< "$about")"
    ! grep -q '^application-debuggable' <<< "$about" || fail "the APK is a debug build"
    grep -qxF "native-code: 'arm64-v8a' 'armeabi-v7a'" <<< "$about" || fail "the APK is not for both processors: $(grep '^native-code' <<< "$about")"
    signed=$("$tools/apksigner" -J-enable-native-access=ALL-UNNAMED verify --print-certs "$FOLDER/$APK") || fail "the signature of the APK could not be verified"
    [ "$(sed -n 's/.*certificate SHA-256 digest: //p' <<< "$signed" | sort -u)" = "$CERTIFICATE" ] || fail "the APK is signed with another key"
    ok "the APK: $APP $VERSION ($CODE), signed with the usual key"
}

# The unsigned APK, signed as Gradle would do it. The passwords go neither to a command line nor to the output.
sign_apk() ( # <unsigned> <signed> <signing.properties>
    properties=$3
    key() { sed -n "s/^[[:space:]]*$1[[:space:]]*[=:][[:space:]]*//p" "$properties" | tr -d '\r' | sed 's/\\\(.\)/\1/g'; }
    store=$(key storeFile); [[ $store = /* ]] || store=android/app/$store
    [ -f "$store" ] || fail "$3 names no key that is there"
    STORE_PASSWORD=$(key storePassword) KEY_PASSWORD=$(key keyPassword)
    export STORE_PASSWORD KEY_PASSWORD
    tools=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | sort -V | tail -1)
    "$tools/zipalign" -c -P 16 4 "$1" || fail "$1 is not aligned"
    "$tools/apksigner" -J-enable-native-access=ALL-UNNAMED sign --ks "$store" --ks-key-alias "$(key keyAlias)" \
        --ks-pass env:STORE_PASSWORD --key-pass env:KEY_PASSWORD --v4-signing-enabled false --out "$2" "$1"
)

check_notes() { # <text>
    local words=${RELEASE_WORDS:?a file with the words that must not be in the notes} found status=0
    grep -q '[^[:space:]]' "$words" || fail "$words is empty"
    [[ $1 = *[![:space:]]* ]] || fail "the notes are empty"
    found=$(grep -niE -f <(grep '[^[:space:]]' "$words") <<< "$1") || status=$?
    [ $status != 0 ] || fail $'words that must not be in the notes:\n'"$found"
    [ $status = 1 ] || fail "$words has an expression that is not valid"
    # Paths of a computer, and e-mail addresses.
    ! grep -nE '/home/|/Users/|[A-Za-z]:\\|[[:alnum:]._-]+@[[:alnum:]-]+\.[[:alpha:]]' <<< "$1" || fail "a path or an e-mail address in the notes"
    ok "the notes"
}

# The tag is on this commit, and its release is a draft.
check_draft() {
    [ -z "$(git status --porcelain)" ] || fail "there are changes that are not committed"
    [ "$(git ls-remote origin "refs/tags/$TAG" | cut -f1)" = "$COMMIT" ] || fail "$TAG on GitHub is not this commit"
    [ "$(gh release view "$TAG" -R $REPO --json isDraft --jq .isDraft)" = true ] || fail "the release $TAG is not a draft"
}

check_runs() {
    local workflow state bad=
    for workflow in "${WORKFLOWS[@]}"; do
        state=$(gh run list -R $REPO --workflow "$workflow" --branch "$TAG" --commit "$COMMIT" --event push --limit 1 \
            --json status,conclusion,url --jq '.[] | "\(.status) \(.conclusion) \(.url)"')
        case $state in "completed success "*) ok "$workflow" ;; *) echo "      $workflow: ${state:-has not begun}"; bad=1 ;; esac
    done
    [ -z "$bad" ] || fail "GitHub has not built everything (yet)"
}

# The draft has these files, whole, and they are those in $FOLDER.
check_same() { # <names>
    local there name sum more
    there=$(gh api "repos/$REPO/releases?per_page=20" --jq ".[] | select(.tag_name == \"$TAG\") | .assets[] | \"\(.digest | ltrimstr(\"sha256:\"))  \(.name)\"")
    for name in "$@"; do
        [ -s "$FOLDER/$name" ] || fail "$name is missing"
        sum=$(sha256sum < "$FOLDER/$name" | cut -c1-64)
        grep -qxF "$sum  $name" <<< "$there" || fail "$name in the draft is not the one in $FOLDER"
    done
    ok "$# files, the same on GitHub and in $FOLDER"
    more=$(cut -c67- <<< "$there" | grep -vxF -f <(printf '%s\n' "$@") || true)
    [ -z "$more" ] || echo "      also in the draft, not checked: ${more//$'\n'/, }"
}

# They are what GitHub has built: its job that puts them into the draft says the sum of each. (The draft alone can be changed by
# whoever may write to it.)
check_made() {
    local workflow job sums= name
    for workflow in ios.yml desktop.yml; do
        job=$(gh run list -R $REPO --workflow "$workflow" --branch "$TAG" --commit "$COMMIT" --event push --limit 1 --json databaseId --jq '.[].databaseId')
        job=$(gh run view "$job" -R $REPO --json jobs --jq '.jobs[] | select(.name | endswith(" into the release")) | .databaseId')
        sums+=$(gh api "repos/$REPO/actions/jobs/$job/logs" | tr -d '\r' | sed -nE 's|^[^ ]+ ([0-9a-f]{64})  (.*/)?([^/]+)$|\1  \3|p')$'\n'
    done
    for name in "$@"; do
        grep -qxF "$(sha256sum < "$FOLDER/$name" | cut -c1-64)  $name" <<< "$sums" || fail "$name is not the file GitHub has built"
    done
    ok "$# files, as GitHub has built them"
}

check_built() {
    python3 -I - "$FOLDER" "$VERSION" "$COMMIT" <<'PYTHON'
import io, plistlib, sys, tarfile, zipfile
from pathlib import Path
folder, version, commit = Path(sys.argv[1]), *sys.argv[2:]


def check(what, right):
    if not right:
        sys.exit(f"STOP: {what}")


for name in (f"StreamDL-ios-{version}.ipa", f"StreamDL-{version}-windows-x64.zip"):
    check(f"{name} is damaged", zipfile.is_zipfile(folder / name) and zipfile.ZipFile(folder / name).testzip() is None)
with zipfile.ZipFile(folder / f"StreamDL-ios-{version}.ipa") as ipa:
    check("the IPA is another version", plistlib.loads(ipa.read("Payload/StreamDL.app/Info.plist"))["CFBundleShortVersionString"] == version)
with zipfile.ZipFile(folder / f"StreamDL-{version}-windows-x64.zip") as app:
    check("the zip is another version", f"-Djpackage.app-version={version}\n" in app.read("StreamDL/app/StreamDL.cfg").decode())
    # What the app says it was made of, if it does.
    made = next((n for n in app.namelist() if n.endswith("licenses/BUILD.txt")), None)
    check("the zip is of another commit", made is None or f"commit {commit}" in app.read(made).decode())
setup = (folder / f"StreamDL-{version}-windows-x64-setup.exe").read_bytes()
check("the installer is no program, or another version", setup[:2] == b"MZ" and version.encode("utf-16le") in setup)
for system in ("macos-arm64", "macos-x64"):
    check(f"the disk image for {system} is not whole", (folder / f"StreamDL-{version}-{system}.dmg").read_bytes()[-512:-508] == b"koly")
# The .deb is also the update for every Linux: it has to be what the app can unpack (LinuxInstallation).
deb = (folder / f"StreamDL-{version}-linux-x64.deb").read_bytes()
check("the .deb is no package", deb[:8] == b"!<arch>\n")
parts, at = {}, 8
while at + 60 <= len(deb):
    size = int(deb[at + 48:at + 58])
    parts[deb[at:at + 16].decode().strip().rstrip("/")] = deb[at + 60:at + 60 + size]
    at += 60 + size + size % 2
check("the .deb is not whole", at in (len(deb), len(deb) + 1) and {"control.tar.xz", "data.tar.xz"} <= parts.keys())
with tarfile.open(fileobj=io.BytesIO(parts["control.tar.xz"])) as control:
    check("the .deb is another version", f"\nVersion: {version}\n" in control.extractfile("./control").read().decode())
with tarfile.open(fileobj=io.BytesIO(parts["data.tar.xz"])) as files:
    check("the .deb has no program", files.getmember("./opt/StreamDL/bin/StreamDL").mode & 0o111)
    check("the .deb is of another commit", f"commit {commit}" in files.extractfile("./opt/StreamDL/lib/app/resources/licenses/BUILD.txt").read().decode())
rpm = (folder / f"StreamDL-{version}-linux-x64.rpm").read_bytes()
check("the .rpm is no package, or another version", rpm[:4] == b"\xed\xab\xee\xdb" and rpm[10:76].startswith(f"streamdl-{version}-1".encode()))
PYTHON
    ok "the files are whole and of this version"
}

# As the app does it: the signature with the key it knows, then each file against the list.
check_signed() {
    python3 -I - "$FOLDER" "$VERSION" android/desktop/src/main/kotlin/dev/streamdl/app/desktop/update/Updater.kt <<'PYTHON'
import base64, hashlib, json, re, subprocess, sys, tempfile
from pathlib import Path
folder, version = Path(sys.argv[1]), sys.argv[2]
key = re.search(r'\bKEY = "(.+)"', Path(sys.argv[3]).read_text(encoding="utf-8"))[1]
with tempfile.NamedTemporaryFile(suffix=".der") as public:
    public.write(base64.b64decode(key))
    public.flush()
    if subprocess.run(["openssl", "pkeyutl", "-verify", "-rawin", "-pubin", "-keyform", "DER", "-inkey", public.name,
                       "-in", folder / "desktop.json", "-sigfile", folder / "desktop.json.sig"], stdout=subprocess.DEVNULL).returncode:
        sys.exit("STOP: desktop.json is not signed with the key the app knows")
wanted = {"version": version}
for system, end in {"windows-x64": "windows-x64-setup.exe", "mac-arm64": "macos-arm64.dmg", "mac-x64": "macos-x64.dmg", "linux-x64": "linux-x64.deb"}.items():
    data = (folder / f"StreamDL-{version}-{end}").read_bytes()
    wanted[system] = {"name": f"StreamDL-{version}-{end}", "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
if json.loads((folder / "desktop.json").read_bytes()) != wanted:
    sys.exit("STOP: desktop.json does not describe these files")
PYTHON
    ok "desktop.json: signed, and it describes these files"
}

# ---- Steps ---------------------------------------------------------------------------------------

check() { # <notes>
    [ $# = 1 ] && [ -f "$1" ] || fail "which notes?"
    check_commit
    check_notes "$(cat "$1")"
}

start() {
    check "$@"
    [ -z "$(git ls-remote origin "refs/tags/$TAG")" ] || fail "the tag $TAG is there already"
    mkdir -p "$FOLDER"
    page "$1" > "$FOLDER/page.md"
    if [ "$(gh release view "$TAG" -R $REPO --json isDraft --jq .isDraft 2>/dev/null)" = true ]; then
        gh release edit "$TAG" -R $REPO --target "$COMMIT" --title "StreamDL $VERSION" --notes-file "$FOLDER/page.md" >/dev/null
    else
        gh release create "$TAG" -R $REPO --draft --target "$COMMIT" --title "StreamDL $VERSION" --notes-file "$FOLDER/page.md" >/dev/null
    fi
    ok "the draft"
    # Only now: the builds add their files to the draft.
    git push -q origin "$COMMIT:refs/tags/$TAG"
    ok "the tag"
    echo "GitHub builds now. In some minutes: tools/release.sh sign <signing.properties>, then finish <key.pem>"
}

sign() { # <signing.properties>
    [ -f "${1:-}" ] || fail "which signing.properties?"
    check_draft
    local run made name
    run=$(gh run list -R $REPO --workflow android.yml --branch "$TAG" --commit "$COMMIT" --event push --status success --limit 1 --json databaseId --jq '.[].databaseId')
    [ -n "$run" ] || fail "GitHub has not built Android (yet)"
    mkdir -p "$FOLDER"
    made=$(mktemp -d)
    gh run download "$run" -R $REPO -n StreamDL-android-unsigned -D "$made"
    sign_apk "$made/${APK%.apk}-unsigned.apk" "$FOLDER/$APK" "$1"
    rm -r "$made"
    check_apk
    gh release upload "$TAG" -R $REPO "$FOLDER/$APK" --clobber
    check_same "$APK"
}

finish() { # <key>
    [ -f "${1:-}" ] || fail "which key?"
    check_draft
    check_runs
    mkdir -p "$FOLDER"
    # Side by side; one that does not come, or is not whole, is found by check_same. The APK stays the one that was signed here.
    local file
    [ -f "$FOLDER/$APK" ] || gh release download "$TAG" -R $REPO -D "$FOLDER" -p "$APK"
    for file in "${BUILT[@]}"; do gh release download "$TAG" -R $REPO -D "$FOLDER" -p "$file" --clobber & done
    wait
    # A list from an earlier try goes: it may describe other files.
    for file in "${SIGNED[@]}"; do gh release delete-asset "$TAG" "$file" -R $REPO --yes 2>/dev/null || true; done
    check_apk
    check_same "$APK" "${BUILT[@]}"
    check_made "${BUILT[@]}"
    check_built
    python3 android/desktop/packaging/update.py "$FOLDER" "$1" >/dev/null
    check_signed
    gh release upload "$TAG" -R $REPO "${SIGNED[@]/#/$FOLDER/}"
    check_same "$APK" "${BUILT[@]}" "${SIGNED[@]}"
    name_files
    echo "All is there, and nobody sees it yet: $(gh release view "$TAG" -R $REPO --json url --jq .url)"
    echo "To make it public: tools/release.sh publish"
}

publish() {
    check_draft
    check_commit
    check_runs
    check_same "$APK" "${BUILT[@]}" "${SIGNED[@]}"
    check_apk
    check_made "${BUILT[@]}"
    check_built
    check_signed
    # (The notes may have been changed on GitHub since.)
    local notes; notes=$(gh release view "$TAG" -R $REPO --json body --jq .body)
    check_notes "$notes"
    printf '\n%s\n\n' "$notes"
    # Only a person at a terminal can say yes.
    local answer name _
    read -r -p "Everybody gets this. Type $VERSION to make it public: " answer < /dev/tty || fail "nobody to ask"
    [ "$answer" = "$VERSION" ] || fail "it stays a draft"
    gh release edit "$TAG" -R $REPO --draft=false --latest
    # What the apps out there see now.
    for name in "${SIGNED[@]}"; do
        for _ in 1 2 3 4 5; do
            curl -fsSL "https://github.com/$REPO/releases/latest/download/$name" | cmp -s - "$FOLDER/$name" && { ok "public: $name"; continue 2; }
            sleep 3
        done
        fail "the release is public, but releases/latest/download/$name is not the new one"
    done
}

case ${1:-} in
check | start | sign | finish | publish) "$@" ;;
*) sed -n '2,/^set /p' "$0" | sed '$d;s/^# \{0,1\}//'; exit 1 ;;
esac
