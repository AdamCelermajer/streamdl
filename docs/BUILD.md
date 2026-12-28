# Building StreamDL

Everything below was run on Windows 11 with Git Bash. The API between Rust and Kotlin is in
[CONTRACT.md](CONTRACT.md).

## Toolchain (verified together)

| Tool | Version | Notes |
|---|---|---|
| JDK | 25 (Android Studio JBR) | `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`. The build uses no `jvmToolchain`, bytecode target is 17. |
| Gradle | 9.6.0 (wrapper, `android/gradlew`) | |
| Android Gradle Plugin | 9.5.3 | Kotlin is built in (no `kotlin-android` plugin). |
| Kotlin | 2.5.0 | Raised from AGP's bundled 2.2.10 with a `buildscript` classpath entry in `android/build.gradle.kts`; Compose compiler plugin 2.5.0. |
| Compose BOM | 2026.12.00 | Needs compileSdk >= 37.1. |
| compileSdk | 37.2 (`platforms;android-37.2`) | Installed with sdkmanager; 37.0 is too old for the current Compose. targetSdk 37, minSdk 26. |
| NDK | 29.0.14206865 | |
| Rust | 1.100.1, targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` | |
| UniFFI | 0.33.0 (proc-macros, library-mode bindgen) | `rust/uniffi-bindgen` is the in-workspace bindgen binary (same version as the bridge). |
| librqbit | 9.1.0, in the repo (`rust/librqbit`), changed | The torrent engine, Android only (`target_os = "ios"` leaves it out). Pure Rust: no OpenSSL, no aws-lc. What was changed: `rust/librqbit/CHANGES.md`. |
| stremio-core | git `e0b1862fd4b5a1f5714dba4d824ead0f580e9372` (tag `stremio-core-web-v0.72.0`) | Not on crates.io. Features `env-future-send`, `derive`. |
| Android cmdline-tools | 24.0 in `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest` | |

Libraries: Navigation Compose 2.10.2, Lifecycle 2.11.1, Activity Compose 1.13.0, Coil 3.7.0
(+ OkHttp network), kotlinx-coroutines 1.11.0, DataStore 1.3.0, JNA 5.19.1 (`@aar`),
AndroidX Media3 1.11.1 (`media3-exoplayer`, `-exoplayer-hls`, `-exoplayer-dash`, `-ui`,
`-session`, `-datasource-okhttp`: OkHttp 4.12.1, which Coil brings anyway, is the HTTP stack of
streams that come with request headers) and `io.github.anilbeesetti:nextlib-media3ext:1.11.1-0.19.0` (FFmpeg audio and video
decoders for Media3, GPL-3.0; the AAR contains `libmedia3ext.so`, `libavcodec.so`,
`libavformat.so`, `libavutil.so`, `libswresample.so`, `libswscale.so` and `libass.so` for
arm64-v8a, armeabi-v7a, x86, x86_64, all aligned for 16 KB pages; classes in package
`io.github.anilbeesetti.nextlib.media3ext`). The first part of its version is the Media3
version it was built against: change the two together. The app packages only the ABIs the Rust
library is built for (`abiFilters`): arm64-v8a + x86_64, a release arm64-v8a only. For ARM, the app's own build of FFmpeg
takes the place of the five FFmpeg libraries in it, see "FFmpeg" below. FFmpeg also decodes for `src/main/cpp/film.cpp`,
which Gradle builds with the NDK's clang (`buildFilm-<abi>`) against the headers in `src/main/cpp/ffmpeg`. With another
major version of `libavcodec` those headers must change too: until then the app falls back to nextlib's own video renderer.

`org.jellyfin.media3:media3-ffmpeg-decoder` (audio only, about 1.5 MB per ABI) would be the
smaller choice, but its newest version on Maven Central is 1.9.0+1, built against Media3 1.9.0.

`android/local.properties` (gitignored) must contain the SDK path:

```
sdk.dir=C\:/Users/<you>/AppData/Local/Android/Sdk
```

## Build the app

Git Bash, from the repo root:

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"
cd android

# Full build: Rust (both ABIs) + Kotlin bindings + APK
./gradlew assembleDebug

# UI work, no Rust toolchain needed: no cargo, no .so; the app runs on FakeCore
./gradlew assembleDebug -PskipRust

# Faster Rust iteration: only the emulator's ABI
./gradlew assembleDebug -PrustAbis=x86_64

# Kotlin only, quick check
./gradlew :app:compileDebugKotlin -PskipRust

# Host tests of the player's rules (plain Kotlin, JUnit 4, no device): app/src/test
./gradlew :app:testDebugUnitTest -PskipRust
```

PowerShell: `$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'; cd android; .\gradlew.bat assembleDebug`

APK: `android/app/build/outputs/apk/debug/app-debug.apk` (release: see "Release build" below)

What the full build does (`android/app/build.gradle.kts`):

1. `buildRust-<abi>`: `cargo rustc -p bridge --lib --crate-type cdylib` in `rust/`, for all ABIs side by side (each has its
   own folder in `rust/target`), with the clang of the SDK's NDK 29. (Only the `cdylib`: with a second crate type cargo leaves the link-time optimization out.)
   `copyRust` puts the libraries into `android/app/src/main/jniLibs/<abi>/libstremio_bridge.so` (gitignored).
2. `generateUniffiBindings`: uniffi-bindgen writes the Kotlin bindings from the library to `build/generated/uniffi`, and
   `:bridgeapi:splitUniffiBindings` splits them into the **committed** files of `:bridgeapi` and `:corebridge`, so
   `-PskipRust` builds compile with no Rust toolchain. Package and library name come from `rust/bridge/uniffi.toml`.
3. The normal Android build. A debug build waits for the two steps above. A release build compiles the committed bindings
   while Rust is built, changes no source file, and fails if they are not those of the finished library.

`-PskipRust` also sets `BuildConfig.FAKE_CORE = true`: `CoreProvider` then returns `FakeCore`
(in-memory sample data) instead of loading the Rust library. An APK built with `-PskipRust`
after a full build still contains the old `.so` files from `jniLibs` but does not use them.

The Cargo profile `android` (in `rust/Cargo.toml`): optimized (`opt-level = 2`), no LTO, 16
codegen units, incremental, `strip = "debuginfo"`. Do **not** set `strip = true`: uniffi-bindgen
reads the API metadata from the library's symbol table and fails with "No UniFFI metadata
found". The Android Gradle plugin strips the `.so` when it packages the APK.

## FFmpeg

`android/ffmpeg/build.sh` builds FFmpeg 9.1 for arm64-v8a and armeabi-v7a into `android/ffmpeg/out` (gitignored), with the
patches of `android/ffmpeg/patches`: films with 10-bit colours in HEVC and H.264, which many devices have no video chip for,
are decoded much faster. `copyRust` packs what is there in place of nextlib's libraries; without it the app has nextlib's and
does the same, slower. It needs Linux or macOS, an NDK, make, meson and ninja (`pipx install meson`, `pipx install ninja`) and
takes a few minutes. Run it again when the script or a patch has changed. GitHub keeps the result in its cache.

- The addresses and checksums of FFmpeg and dav1d are in the script. Only the decoders nextlib has are built in; no demuxers,
  parsers or protocols, because Media3 reads the files.
- The libraries must have the major versions nextlib was built with (libavcodec 63). A new nextlib: look at its FFmpeg first.
- The patches give exactly the pictures of FFmpeg's C code. To check a change: FFmpeg's own `tests/checkasm/checkasm`
  (`--test=hevc_pel`, `hevc_deblock`, `hevc_sao`, `hevc_pred`, `hevc_idct`, `hevc_dequant`, `h264dsp`, `h264qpel`, `h264chroma`)
  for both processors, and `-f framemd5` of whole films with and without `-cpuflags 0`.

## Release build

```bash
cd android
./gradlew assembleRelease    # android/app/build/outputs/apk/release/app-release.apk
```

Differences from the debug build:

- **ABI**: only arm64-v8a (every phone of the last years), which makes the APK half as large. It
  does not start on the x86_64 emulator: build it there with
  `./gradlew assembleRelease -PrustAbis=x86_64`. With more than one, `-PrustAbis=arm64-v8a,armeabi-v7a`, one run makes
  an APK for each (`app-<abi>-release.apk`); many televisions run 32-bit apps only.
- **Televisions**: StreamDL TV, an app of its own ([below](#streamdl-tv)). `-PdebugSigned` signs with the debug key,
  `-PndkVersion=<version>` takes another NDK.
- **Rust**: the Cargo profile `android-release` instead of `android` (`opt-level = "s"`, fat LTO,
  1 codegen unit, `strip = "debuginfo"`, `panic = "unwind"`). The Gradle script picks it when a
  requested task name contains "release"; `-PrustProfile=<name>` overrides the choice. A clean
  build of it takes some minutes. `panic` must stay `unwind`:
  UniFFI turns a Rust panic into a Kotlin exception, `abort` would kill the app.
- **R8** minification and resource shrinking, with `android/app/proguard-rules.pro`. The rules
  keep everything in `com.sun.jna`, `dev.streamdl.app.bridge` (the UniFFI bindings) and
  `io.github.anilbeesetti.nextlib.media3ext` (the player's FFmpeg decoders), and the native methods of
  `dev.streamdl.app.player.Film`: these are reached
  by name from native code or by reflection. The JNA AAR ships no rules of its own, and the
  decoder AAR's rules keep only its native method names. Media3 itself ships its own rules. A
  missing rule shows up only at run time (`UnsatisfiedLinkError`, `NoSuchMethodError`), so
  start the release APK after changing them.
- **Signing**: with the key of `android/signing.properties`, see "Signing a release".

Run `assembleDebug` and `assembleRelease` as **separate** Gradle commands. Both read the Rust
library from `src/main/jniLibs`, and one Gradle run builds one profile, so
`./gradlew assembleDebug assembleRelease` puts the release library into both APKs. When the
profile or the ABIs change between runs, `copyRust` replaces what is there.

Sizes measured on 2026-12-15 (both ABIs in one APK):

| | Before | After |
|---|---|---|
| Release APK | 130.2 MB (130,237,337 bytes) | 110.4 MB (110,409,300 bytes) |
| Dex, compressed | 15.1 MB | 1.8 MB |
| `libstremio_bridge.so` arm64-v8a, stripped | 11.66 MB | 9.01 MB |
| `libstremio_bridge.so` x86_64, stripped | 13.01 MB | 9.87 MB |
| Debug APK (unchanged) | 145.3 MB | 145.3 MB |

"Before" is the release build with no minification and the `android` profile. The opt-level was
chosen by size: with the same LTO settings the x86_64 library is 11.60 MB at `opt-level = 3`
and 9.87 MB at `"s"`. Speed was not compared; the library's work is network and disk bound.

Until 0.7.6 cargo left the LTO out, because it built the bridge as a second crate type, too. With it, measured on 2026-12-27:

| arm64-v8a | Without LTO | Fat LTO | Thin LTO |
|---|---|---|---|
| Release APK | 31.8 MB (31,783,776 bytes) | 28.5 MB (28,527,456 bytes) | |
| `libstremio_bridge.so`, stripped | about 14 MB | 10.8 MB | 12.8 MB, and no quicker to build |

The first table is from the time of the libmpv player (about 86 MB of libmpv and ffmpeg for the
two ABIs). With the Media3 player, measured on 2026-12-15 (both ABIs in one APK):

| | libmpv player | Media3 player |
|---|---|---|
| Release APK | 110.4 MB (110,409,300 bytes) | 53.7 MB (53,681,609 bytes) |
| Debug APK | 145.3 MB | 83.5 MB (83,492,443 bytes) |
| Debug APK built with `-PskipRust` | 113.5 MB (113,483,472 bytes) | 58.1 MB (58,080,682 bytes) |

About 30 MB of the APK is the FFmpeg decoder libraries (`nextlib-media3ext`) for the two ABIs,
stored uncompressed. Since version 0.2.4 a release contains arm64-v8a only: 26.3 MB (26,300,299 bytes).

To compare sizes, delete `android/app/build/outputs/apk` first: an incremental build rewrites
the APK in place, and the file does not shrink when libraries are removed.

No baseline profile is recorded: `android/app/src/main/baseline-prof.txt` is written by hand, and names whole packages. (How it
gets onto a television: "StreamDL TV" below.) The final APKs are copied by hand to `dist/` (gitignored).

## StreamDL TV

The app for televisions is an app of its own, from the same source:

```bash
rustup target add armv7-linux-androideabi    # once
cd android
./gradlew assembleRelease -PtvBuild          # android/app/build/outputs/apk/tv/release/app-tv-release.apk
./gradlew assembleDebug -PtvBuild -PskipRust # UI work, without Rust
```

| | The phone's app | StreamDL TV |
|---|---|---|
| Built with | `assembleRelease` | `assembleRelease -PtvBuild` |
| Id | `io.github.adamcelermajer.streamdl` | the same with `.tv`: the two install side by side |
| Version | `defaultConfig` in `android/app/build.gradle.kts` | `create("tv")` in the same file |
| Pages | for a finger | for a remote (`onTv` is true), on any device it is installed on |
| Processors in a release | arm64-v8a | armeabi-v7a and arm64-v8a: many TVs run 32-bit apps only |
| Only in this one | | `android/app/src/tv`: manifest, icon, banner, start picture, name; and the typefaces |

`-PtvBuild` adds a product flavor, so its tasks have `Tv` in their names (`:app:testTvDebugUnitTest`). Without it there
is no flavor, and the phone's tasks and files are called what they always were. The pages of the two are in
`android/shared`, where `onTv` tells them apart.

An app that is installed from its APK alone is interpreted at first, and compiled some night later, which a slow TV shows.
With the profile next to the APK (Android 12 and newer) the system compiles what the profile names while it installs:

```bash
cd android/app/build/outputs/apk/tv/release
cp baselineProfiles/0/app-tv-release.dm .                                 # (of the same build as the APK, or it is ignored)
adb install-multiple -r app-tv-release.apk app-tv-release.dm
adb shell dumpsys package dexopt | grep -A 4 streamdl.tv                   # is to say speed-profile, and install-dm
```

`adb shell cmd package compile -m speed -f io.github.adamcelermajer.streamdl.tv` compiles all of the app instead, and takes more
memory. Which of the two is better has not been measured: a TV that was compiled that way stays so until it has.

`-PrustAbis=armeabi-v7a` makes a smaller file for 32-bit TVs alone. `-PdebugSigned` signs with the debug key,
`-PndkVersion=<version>` takes another NDK.

## Rust only

```bash
cd rust
cargo check -p bridge                       # host (Windows) check of the bridge, fast
cargo test -p fastdl                        # the downloader, against made-up servers
cargo check --workspace                     # everything on the host
cargo test -p fastdl --lib                  # fastdl unit tests (host)
cargo test -p bridge                        # the bridge; its torrent tests make their own seeders
cargo test -p librqbit --lib                # the torrent library (Linux/macOS: `ulimit -n 8192` first)

# With the internet: watches a freely licensed film through the bridge and prints the times
cargo test -p bridge --lib a_real_film -- --ignored --nocapture
# How fast a video starts and jumps, with made-up seeders, the same every time (run it after changes to librqbit)
cargo run --release -p librqbit --example swarm -- phone

# Android: the library alone, with the NDK's compiler
(cd ../android && ./gradlew :app:copyRust -PrustAbis=arm64-v8a)
```

TLS on Android: reqwest 0.13 with `rustls-no-provider`; `fastdl::net::client_builder()` passes a
preconfigured rustls `ClientConfig` (`ring` provider + bundled Mozilla roots from
`webpki-roots`). No aws-lc (hard to cross-build from Windows), no platform verifier (would need
a Kotlin component and JNI init). Every client must start from that builder.

### Without a signature, on GitHub (`.github/workflows/android.yml`)

`./gradlew assembleRelease -Punsigned -PrustAbis=arm64-v8a,armeabi-v7a` on a free Linux runner, for pushes to `master` and
branches `android-**`, for a version's tag, and by hand. Its artifact `StreamDL-android-unsigned` has both APKs. The key is
not there and never goes there: `tools/release.sh sign` signs them (see "A release"). The Kotlin tests
(`:shared:testAndroidHostTest`, `:app:testDebugUnitTest`) and the Rust tests run beside it. The finished Rust libraries are
cached by the Rust code: when it has not changed, cargo does not run (`-PrustIsBuilt`).

## iOS

The iOS app needs macOS and Xcode for its last steps, so they run on CI
(`.github/workflows/ios.yml`). Windows and Linux can build and check everything up to the
framework.

### Modules

| Module | What | Compiles on Windows |
|---|---|---|
| `android/bridgeapi` | The bridge's types (common), the JNA bindings (Android). Split from UniFFI's Kotlin file by `:bridgeapi:splitUniffiBindings` (run by `preBuild`). | yes |
| `android/corebridge` | Kotlin/Native binding: cinterop on UniFFI's C header (`src/nativeInterop/cinterop/stremio_bridgeFFI.h`, committed) and the generated `Bridge`. | linuxX64 only |
| `android/shared` | The UI, view models and player rules (Compose Multiplatform); `iosMain`: the iOS platform (Keychain, NSUserDefaults, NWPathMonitor, background URLSession) and the player screen. | yes (iOS klibs) |
| `android/iosframework` | `StreamDLShared.framework` = `:shared` + `:corebridge` + the Rust static library; the Swift app's entry points. | no (macOS) |
| `ios/` | XcodeGen project, `AppDelegate.swift`, `VlcEngine.swift` (MobileVLCKit), the UI tests. | no (macOS) |

### Checks that run here (Windows) and on the Linux CI job

```bash
cd android
./gradlew :shared:compileKotlinIosArm64 :shared:compileTestKotlinIosSimulatorArm64   # iOS klibs of the UI
./gradlew :corebridge:compileTestKotlinLinuxX64                                     # the Kotlin/Native binding
```

`kotlin.native.enableKlibsCrossCompilation=true` (gradle.properties) makes the iOS klibs
compile off macOS; it is off for a module with cinterop, so `:shared` must not depend on
`:corebridge`.

### When the Rust API changes

1. `./gradlew assembleDebug -PrustAbis=x86_64` regenerates the Android bindings and the split.
2. The C header, from the host library:

```bash
cd rust
cargo build -p bridge
cargo run -p uniffi-bindgen -- generate target/debug/stremio_bridge.dll --language swift --no-format --out-dir /tmp/swift
cp /tmp/swift/stremio_bridgeFFI.h ../android/corebridge/src/nativeInterop/cinterop/
```

The Linux CI job generates both from a Linux build and fails if the committed files differ.

### On a Mac (what CI does)

```bash
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
cd rust && for t in aarch64-apple-ios aarch64-apple-ios-sim; do
  cargo rustc -p bridge --lib --profile android --target $t --crate-type staticlib; done
cd ../android && ./gradlew -PiosOnly :iosframework:linkReleaseFrameworkIosArm64 :iosframework:linkDebugFrameworkIosSimulatorArm64
./gradlew -PiosOnly -PiosSimulator="iPhone 17" :corebridge:iosSimulatorArm64Test :shared:iosSimulatorArm64Test
cd .. && mkdir -p ios/Frameworks ios/Vendor
cp -R android/iosframework/build/bin/iosSimulatorArm64/debugFramework/StreamDLShared.framework ios/Frameworks/
# MobileVLCKit 3.7.5 (VideoLAN, LGPL), sha256 a76f7a6cfcde4209b56f943e6e18400659d8a7a93ff482f8b1d059468d11e6be
curl -LO https://download.videolan.org/pub/cocoapods/prod/MobileVLCKit-3.7.5-a213fd11-6de05adc.tar.xz
tar -xf MobileVLCKit-3.7.5-a213fd11-6de05adc.tar.xz && mv MobileVLCKit-binary/MobileVLCKit.xcframework ios/Vendor/
xcodegen generate --spec ios/project.yml && open ios/StreamDL.xcodeproj
```

### CI (`.github/workflows/ios.yml`)

- **Linux jobs, on every push to `master`:** the Rust tests, the C header and the split bindings
  against a fresh UniFFI run, and the Kotlin/Native and iOS-klib compiles.
- **macOS jobs, side by side:** `Unsigned IPA` (its artifact is there as soon as that job is done), the
  logic tests on the simulator, and the UI tests on an iPhone and on an iPad simulator. By hand
  (Actions -> iOS -> Run workflow). A version's tag (`v*`) runs no tests; pushes to `master` only
  compile, which also fills the caches other branches use.
- **Quick, to try a change** (Run workflow with "quick", or `gh workflow run ios.yml -f quick=true`): the
  Linux jobs, the logic tests and `StreamDL-quick-ipa`, whose Kotlin framework is the debug one: slower on a
  phone, and Settings has the developer card. No UI tests; a release never takes this IPA.
- **A tag builds nothing again** when a complete run by hand of the same commit has passed: it takes that
  IPA. Else it builds the IPA alone.
- **Release job:** only for a version's tag. When everything passed it adds
  `StreamDL-ios-<version>.ipa` to the draft of that release (see "A release"). The tag must be the
  version in `ios/project.yml`.
- **Artifacts:** `StreamDL-ipa` (`StreamDL.ipa`: unsigned, `Payload/StreamDL.app`, release Kotlin
  framework), `ios-screenshots-iPhone` and `-iPad` (each main screen, and the test-clip download and
  offline playback),
  and `ios-build-logs-…` (xcodebuild logs and `StreamDLShared.h`, also after a failure).

## Desktop (Windows and macOS)

`android/desktop` is a Gradle build of its own: no Android SDK, JDK 25. It needs two libraries in
`android/desktop/natives/<system>` (`windows-x64`, `macos-arm64` or `macos-x64`):

```bash
(cd rust && cargo rustc -p bridge --lib --profile desktop --crate-type cdylib)   # copy target/desktop/stremio_bridge.dll or libstremio_bridge.dylib there
android/desktop/packaging/natives.sh macos-arm64                         # libmpv: fixed versions, checked by sha256
cd android && ./gradlew -p desktop run
```

What people get (the installer and a zip for Windows 10 1809 and newer, a disk image for macOS 12 and newer):

```bash
./gradlew -p desktop releaseJars && python3 desktop/packaging/pack.py macos-arm64                  # in desktop/build/dist; JAVA_HOME: a JDK 25
python3 desktop/packaging/smoke.py macos-arm64 /tmp/smoke --here                                   # installs, starts and removes it
```

- `releaseJars` makes the jars, the same for all systems, on any of them. ProGuard takes out what no code uses; what is called by
  its name alone is in `packaging/shrink.pro`.
- libmpv for Windows is a build that only plays. After a change of it, `packaging/formats.py` plays small clips in all usual
  formats with it, and `natives.sh` refuses one with parts under the GPL version 2 only.
- `pack.py` joins all jars into one, `StreamDL.jar`, which is quicker to open, makes the app with `jlink` and `jpackage`, and
  starts it once to make Java's start-up cache (`start.aot`). Java takes it only with the same jar, its date included, and the
  same Java, so it is made for each build. How Java is started is in `packaging/java-options.txt`, also for `run`.
- `smoke.py` and `play.py` are for a computer that is there for it: they end every StreamDL that runs, use the mouse and the
  keys, take pictures of the screen, install and remove the app, and change the time zone while they run. Without `--here`
  (or on CI) they do nothing.
- The installer is made with Inno Setup 6: for one user, without administrator rights. Its `AppId` never changes. It always
  takes a folder named `StreamDL`, ends a running app with `StreamDL.exe --quit`, and deletes only what is in the version
  before's list (`app/files.txt`).
- Everything that is fetched has a fixed version and a checksum: Java in `java.sh`, libmpv in `natives.sh` and `mpvkit.txt`.
  When one changes, change `sources.txt` too and run `sources.py notices`; both go with the app (`licenses`).
- With each release go the sources of the parts under the GPL, LGPL and MPL:
  `python3 desktop/packaging/sources.py collect <folder>`. Attach the files to the release, or keep them at a release of their
  own that its notes link to; they stay the same until `sources.txt` changes.
- Nothing is signed with a certificate: Windows (SmartScreen) and macOS (Privacy & Security, "Open Anyway") ask at the first start.
- **Updates:** the app on Windows and macOS looks for `desktop.json` at the newest release and takes what it names, when the
  signature (Ed25519) fits the key in `Updater.kt`. `tools/release.sh finish` writes and signs it (`packaging/update.py`). The key
  stays on one computer, with a copy in a safe place, and never goes to GitHub: with it lost, nobody gets an update by itself
  any more. A release without the two files offers no update.
- The version is Android's (`versionName`), the icons come from `docs/icon`.
- `.github/workflows/desktop.yml` does this in two ways. A push to `master` or a branch `desktop-**` makes it **quickly**: Windows
  and Macs with an Apple chip, packed fast (larger, no zip), and a short check of the finished app. **Everything**, as people get it
  and with all checks, is made for a version's tag, by hand, and on the branch `desktop-release`. Only what `master` has cached
  is there for tags and new branches. The jars (once, on Linux), both libraries and the tests are made side by side; then each
  system makes its app of them, and fresh computers try it. Both Mac bridges are built on Apple's processor. The bridge is
  built, and the Rust tests run, only when `rust/` changed.

## Emulator

AVD `streamdl_api37`: Pixel 9 profile, `system-images;android-37.0;google_apis_playstore;x86_64`,
4 GB RAM (created with
`avdmanager create avd -n streamdl_api37 -k "system-images;android-37.0;google_apis_playstore;x86_64" -d pixel_9`,
then `hw.ramSize=4096`, `hw.gpu.enabled=yes`, `hw.keyboard=yes` in
`~/.android/avd/streamdl_api37.avd/config.ini`). Acceleration: WHPX.

```bash
SDK="$LOCALAPPDATA/Android/Sdk"

# With a window
"$SDK/emulator/emulator.exe" -avd streamdl_api37 &

# Headless
"$SDK/emulator/emulator.exe" -avd streamdl_api37 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &

# Wait for boot, install, start
"$SDK/platform-tools/adb.exe" wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 1; done'
"$SDK/platform-tools/adb.exe" install -r android/app/build/outputs/apk/debug/app-debug.apk
"$SDK/platform-tools/adb.exe" shell am start -n io.github.adamcelermajer.streamdl/dev.streamdl.app.MainActivity
"$SDK/platform-tools/adb.exe" logcat -s StreamDL streamdl

# Stop
"$SDK/platform-tools/adb.exe" emu kill
```

## Layout

```
rust/
  Cargo.toml            workspace: bridge, fastdl, librqbit, uniffi-bindgen; profiles
  bridge/               the cdylib (libstremio_bridge.so): lib.rs (API), types.rs, ctx.rs,
                        stremio/, downloads/, offline/, torrents/
  fastdl/               the downloader
  librqbit/             the torrent engine (a changed copy, Android only); librqbit-sha1/: its hashing; librqbit-trackers/: its tracker client
  uniffi-bindgen/       host tool for the Kotlin bindings
android/
  app/src/main/java/dev/streamdl/app/
    bridge/             generated UniFFI bindings (committed)
    core/               StreamCore, RustCore, FakeCore, CoreProvider
    ui/ player/ work/ data/
docs/CONTRACT.md        the API between Rust and Kotlin
```

## Signing a release

`assembleRelease` signs with the key named in `android/signing.properties` (not in git):

```
storeFile=/path/outside/the/repo/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without that file it stops; `-PdebugSigned` signs with the Android debug key, to try it only. Keep two copies of the key and its passwords:
without the key nobody can update an installed app.

## A release

One release has the files of all systems: an APK for each kind of processor, the IPA, the Windows installer and zip, both disk images, and
`desktop.json` with its signature, by which the desktop app finds its updates. It is a draft, which nobody else sees, until
all of them are there: `releases/latest` stays the version before until that moment. `tools/release.sh` leads through it; run
it in a clean checkout of the commit, with `JAVA_HOME`, `ANDROID_HOME` and `RELEASE_WORDS` set (see the script).

1. The version: `versionName` and `versionCode` in `android/app/build.gradle.kts`, `MARKETING_VERSION` in `ios/project.yml`.
   Push the commit to `master`, write the notes.
2. `tools/release.sh check <notes.md>` changes nothing: versions, the notes, the commit.
3. `tools/release.sh start <notes.md>` checks the same, makes the draft, then pushes the tag. `android.yml`, `ios.yml` and
   `desktop.yml` build side by side. The last two add their files to the draft. The tag builds without tests.
   For a tested release start `android.yml`, `ios.yml` and `desktop.yml` by hand on the commit first: when a run of the same
   commit has passed, the tag takes its files and builds nothing again (Android is built again, in minutes).
4. `tools/release.sh sign <signing.properties>`, minutes later: fetches the unsigned APKs from GitHub's run of the tag, signs
   them on this computer, checks them, and adds them to the draft. Try them on a device now. The key never leaves the computer.
5. `tools/release.sh finish <key.pem>` fetches all files from the draft, checks them, makes and signs `desktop.json` from
   exactly these, and adds it. A list never comes before its files, and the key never leaves the computer.
6. `tools/release.sh publish` compares everything with GitHub once more, shows the notes, and asks. Only then it is public.

When a build fails: `gh release delete v<version> --cleanup-tag`, repair it, and begin with step 1. As long as it is a draft,
the same version can be used again. A file that is public is never replaced: a mistake there needs a new version.
