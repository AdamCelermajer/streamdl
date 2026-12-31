# StreamDL for iOS: design

How the iPhone and iPad app is built from the same code as the Android app. Sections 1 to 9 are the
plan it was built from; section 10 says what became different.

Decisions:

- **UI:** Compose Multiplatform. The UI and view models leave `android/app` for a Kotlin
  Multiplatform module, `:shared`, with targets Android, `iosArm64` and `iosSimulatorArm64`.
  Android behaviour stays identical.
- **Core:** the same Rust core (`rust/bridge`, `rust/fastdl`), built for iOS as static
  libraries for `aarch64-apple-ios` and `aarch64-apple-ios-sim`.
- **Player:** VLCKit.
- **Downloads:** links are resolved in Rust. The final transfer goes through a background
  `URLSession`.
- **Storage:** `Documents/`, visible in the Files app.
- **Key storage:** the Keychain.
- **Distribution:** an unsigned IPA built on GitHub Actions and installed with SideStore and a
  free Apple ID.

## 1. Module layout

```
android/                      Gradle root (name kept, so Android paths do not move)
  app/                        Android application: Activity, Media3 player, services, JNA bindings
  shared/                     KMP + Compose Multiplatform: UI, view models, core seams
    src/commonMain/           screens, theme, view models, StreamCore, FakeCore, player rules/menus,
                              the bridge's data types (dev.streamdl.app.bridge.*, see 2.3)
    src/androidMain/          actuals for Android (they delegate to :app's platform code or live here)
    src/iosMain/              actuals for iOS; MainViewController (ComposeUIViewController)
  corebridge/                 Kotlin/Native binding of the Rust bridge (cinterop), iOS (+ linuxX64)
ios/
  project.yml                 XcodeGen spec of the iOS app (the .xcodeproj is generated, not committed)
  StreamDL/                   Swift: app entry, VLCKit player, URLSession transfers, Keychain
rust/                         unchanged layout; built for iOS by CI (cargo rustc --crate-type staticlib)
```

`:app` will depend on `:shared` (`implementation(project(":shared"))`). `MainActivity` keeps
calling one root composable (`StreamDlRoot`), which then comes from `:shared`.

### 1.1 Where each Kotlin file goes

From the imports of every file in `android/app/src/main/java/dev/streamdl/app`. "Blocker" is
what has to change before the file compiles in `commonMain`.

| File | Goes to | Blocker / change |
|---|---|---|
| `ui/theme/Theme.kt` | commonMain | none |
| `ui/common/Components.kt` | commonMain | `java.io.File` (local poster) -> path string or okio `Path`; Coil 3 is multiplatform |
| `ui/common/Format.kt` | commonMain | `java.util.Locale` / `String.format` -> small common formatter |
| `ui/AppRoot.kt` | commonMain | `android.net.Uri.encode` -> common URL encoder; Navigation and Lifecycle from the JetBrains KMP artifacts (`org.jetbrains.androidx.navigation`, `...lifecycle`), which are the AndroidX ones on Android; Coil disk cache directory from a platform `expect`; `Connectivity` -> expect |
| `ui/AppViewModel.kt` | commonMain | `AndroidViewModel(Application)` -> `ViewModel` and `CoreProvider.await()` with no `Context`; `SystemClock` -> `TimeSource.Monotonic`; `DownloadWork` / `DownloadNotifications` -> expect `BackgroundDownloads` |
| `ui/home`, `discover`, `search`, `library`, `detail`, `downloads`, `settings`, `streams/*` | commonMain | the same `AndroidViewModel` change; `LifecycleResumeEffect` and `collectAsStateWithLifecycle` exist in KMP Lifecycle; `BuildConfig` -> expect `AppInfo`; `SecureStore` -> expect |
| `core/StreamCore.kt` | commonMain | `java.util.concurrent.AtomicLong` -> atomicfu |
| `core/FakeCore.kt` | commonMain | none (lets iOS UI work start without Rust) |
| `core/CoreProvider.kt` | commonMain object + expect `platformCoreConfig()` | `Context`, `Build`, `File`, `BuildConfig` move into the actuals |
| `core/RustCore.kt` | androidMain (JNA) / iosMain (`:corebridge`) | one per platform |
| `player/PlayerRules.kt` | commonMain | `java.util.Locale` -> common lowercase/compare |
| `player/PlayerMenus.kt` | commonMain | `androidx.activity.compose.BackHandler` -> Compose Multiplatform's `BackHandler` |
| `player/PlayerPrefs.kt` | commonMain over expect settings store | `Context` prefs -> `NSUserDefaults` on iOS |
| `player/PlayerLauncher.kt` (`PlayRequest`, `PlayerLauncher`) | `PlayRequest` commonMain; `PlayerLauncher` expect object | Intent/Bundle stay in the Android actual |
| `player/PlayerActivity.kt`, `PlayerEngine.kt`, `PlayerScreen.kt` | stays in `:app` | Media3, nextlib, Activity, PiP |
| `work/*` (DownloadWork, DownloadService, DownloadJobService, DownloadMonitor, DownloadNotifications, DownloadActionReceiver) | stays in `:app` | JobScheduler, foreground service, notifications |
| `data/SecureStore.kt` | expect object (commonMain), Android actual stays | iOS actual: Keychain (section 5) |
| `data/Connectivity.kt` | expect object | iOS actual: `NWPathMonitor` |
| `data/AppStartup.kt`, `StreamDlApp.kt`, `MainActivity.kt` | stay in `:app` | iOS has its own start-up (section 6) |
| `bridge/stremio_bridge.kt` (generated) | split, see 2.3 | |

Frozen seams such as `DownloadWork.ensureRunning`, `PlayerLauncher.play`, `SecureStore` and
`Connectivity` keep their names. They become `expect` declarations in commonMain, and the
current Android code becomes their `actual`. The UI calls them as it does today.

Libraries for commonMain:

- **Compose and Material 3:** Compose Multiplatform 1.13.0. Its Android artifacts resolve to the
  AndroidX ones of BOM 2026.12.00.
- **Navigation and Lifecycle:** the KMP artifacts.
- **Images:** Coil 3. Android keeps OkHttp; iOS uses `coil-network-ktor3` with the Darwin engine.
- **Coroutines:** kotlinx-coroutines.
- **Icons:** Material Icons Extended is not maintained for Compose Multiplatform. Copy the ~20
  icons the app uses into commonMain as `ImageVector`s.

## 2. The Rust binding for Kotlin/Native

### 2.1 Options considered

| Option | Verdict |
|---|---|
| **Gobley** (UniFFI KMP bindings + Gradle plugin) | **Rejected for now.** Its `main` pins `uniffi = "=0.29.5"`. The PRs for UniFFI 0.30 (#260) and 0.31 (#289) have been open for months. Nothing supports 0.33, which the bridge uses. Its AGP KMP-library support (#280) is also unmerged, and AGP 9 needs it. Using it would mean downgrading UniFFI under the Android app, which conflicts with "Android must not regress" and the frozen contract. Revisit if Gobley supports UniFFI >= 0.33 and AGP 9. |
| **UniFFI Swift bindings + a Kotlin interface the Swift side implements** | **Rejected.** Every one of ~35 records, ~10 enums and ~50 methods would need glue written by hand in Swift: Swift struct <-> Kotlin class exported through Objective-C. That glue compiles only on macOS, at 10x minutes. Typed `CoreException`s do not survive the trip through Objective-C errors, and suspend functions become completion handlers on both sides. The glue would drift from the API with every change. |
| **cinterop on UniFFI's C header** | **Chosen.** The header comes from the same `uniffi-bindgen` 0.33 binary as the Android bindings (`--language swift`; only `stremio_bridgeFFI.h` is used), so it matches the library's ABI exactly. Every type crosses as bytes in UniFFI's serialized form. Converting those bytes is plain Kotlin, the same code for every platform. The native part is a small, fixed-size runtime that does not grow with the API. |

### 2.2 How it works (`android/corebridge`)

- **The header:** `corebridge/src/nativeInterop/cinterop/stremio_bridgeFFI.h` is committed, like
  the Kotlin bindings. CI regenerates it on Linux from the built bridge and fails if the
  committed copy differs.
- **The cinterop definition** is `stremio_bridge.def`. The Rust static library is passed per
  target with `-staticLibrary`/`-libraryPath` and is embedded in the klib. Every binary that uses
  the klib (test executable, framework) links it. iOS also links Security, CoreFoundation and
  SystemConfiguration.
- **The runtime** is `UniffiRuntime.kt`. It provides:
  - `RustCallStatus` handling: a `CoreError` gives a variant and a reason; a panic gives a message.
  - RustBuffer alloc, copy and free.
  - Big-endian readers and writers.
  - Handle maps: odd handles from 1, as in the JVM bindings.
- **Async calls** match the JVM bindings exactly. `rust_future_poll_*` is called with a
  `staticCFunction` continuation. A `HandleMap` of `CancellableContinuation`s is resumed from
  Rust's threads. Then `rust_future_complete_*` and `rust_future_free_*` run.
- **Callback interface (`EventListener`):** Kotlin/Native's `staticCFunction` cannot take a C
  struct by value, and `on_event` receives a `RustBuffer` by value. A five-line C trampoline in
  the `.def` takes the struct and hands Kotlin a pointer. It also fills the process-lifetime
  vtable and calls `uniffi_..._init_callback_vtable_eventlistener`. Each callback method that
  takes a struct by value gets one such trampoline. Today there is one.
- **Integrity:** the contract version (33) and the checksums of the functions used are checked
  before the first call, as the JVM bindings do.
- **Objects:** a method call passes a cloned handle (`uniffi_..._fn_clone_bridge`), because Rust
  consumes it. `free_bridge` releases the handle.
- **`linuxX64`** is an extra target of `:corebridge`. The binding compiles on Windows and Linux
  without a Mac, and it may run on Linux (section 8).

### 2.3 One set of types for both platforms

The UI in commonMain uses the generated types: `MetaPreview`, `StreamItem`, `CoreEvent`,
`CoreException`, `BridgeInterface` and the others, package `dev.streamdl.app.bridge`. They must
be the same classes on Android and iOS. Mechanism:

1. **Split the generated JVM file.** A Gradle task runs after `generateUniffiBindings` and splits
   `stremio_bridge.kt` in two:
   - **Declarations** go to `shared/src/commonMain/.../bridge/stremio_bridge_types.kt`: data
     classes, enums, sealed classes, `CoreException`, `BridgeInterface`, `EventListener` and
     `Disposable`. They are plain Kotlin.
   - **Everything that uses JNA** goes to `shared/src/androidMain/.../bridge/stremio_bridge.kt`:
     `UniffiLib`, the FfiConverters, the `Bridge` class and the callback vtable.

   The only rewrite is `CoreException`'s `companion object ErrorHandler`, which uses
   `RustBuffer.ByValue`. It becomes an empty `companion object`, plus a top-level
   `CoreExceptionErrorHandler` in the Android part; the references to it are renamed. Android
   then compiles the same declarations and the same JNA code as today, only from two files, so
   its behaviour does not change. **Cost:** a ~100-line text splitter that has to follow
   UniFFI's output format. A UniFFI upgrade may need a change to it, and the build fails loudly
   if it does not match.
2. **Generate the iOS bindings.** A small generator writes
   `corebridge/src/nativeMain/.../stremio_bridge_native.kt`: the FfiConverters, a
   `Bridge : BridgeInterface` built on that runtime, and the C trampolines of the
   callback methods. It is a `uniffi_bindgen::BindingGenerator` in `rust/uniffi-bindgen` (a
   `kn` language) and reads the same library metadata as the Kotlin generator. The
   FfiConverters can follow the JVM ones line by line: they only use
   `getInt/putInt/getLong/get/put` on a `ByteBuffer`, which the runtime provides as a small
   class. Gobley's Kotlin/Native templates (Apache-2.0) are a starting point if they help.
   **Cost:** about 1-2k lines, written once. The hand-written `CoreBridge.kt` shows the
   exact code to emit for each kind of function (sync, async, constructor, callback).
3. **`RustCore`:** iOS gets its own (`iosMain`) over the generated `Bridge`. `StreamCore`,
   `FakeCore` and `CoreProvider` are common.

Until step 2 exists, iOS screens can be built against `FakeCore`, which is pure Kotlin.

### 2.4 Rust changes for iOS (contract change log entries when they land)

The bridge builds for iOS unchanged. Before release:

- **`init_logging`** logs to logcat on Android and does nothing on iOS. Add an `os_log` sink, or
  stderr, under `#[cfg(target_os = "ios")]`.
- **User agent:** `Ctx::new` sets `StreamDL/<v> (Android)`. Take the platform from `cfg`.
- **Comments and errors that name Android** (Keystore, `Context.filesDir`, "logcat") should name
  both platforms.
- **New API for URLSession transfers:** section 4.
- **New API for streams with request headers** (section 3.2): a loopback HTTP proxy in Rust.
- **Cargo profiles:** CI uses the non-LTO `android` profile for iOS today. Add `ios` and
  `ios-release` profiles that inherit from the `android` ones. They are needed only if the
  sizes or settings must differ.

New API is additive. Android regenerates its bindings and does not call it.

## 3. Player: VLCKit

### 3.1 Shape

- **Library:** VLCKit 4 (`VLCKitSPM`, LGPL-2.1, Swift Package) if it is stable by then, else
  MobileVLCKit 3.x. Both are dynamic frameworks. LGPL is met by dynamic linking and a notice in
  Settings, at the end.
- **Kotlin side, commonMain:**
  - `PlayRequest`, `PlayerRules`, `PlayerMenus` (the subtitle, audio and speed menus in Compose)
    and the progress-report logic (`ProgressReports`: STARTED, PROGRESS every 10 s, PAUSED,
    STOPPED, ENDED).
  - Common to both platforms: resume position, last stream, and asking the subtitle addons
    (`player/AddonSubtitles.kt`).
  - `expect object PlayerLauncher { fun play(request: PlayRequest) }`.
- **iOS screen:** `PlayerLauncher.play` presents a full-screen `UIViewController` from Swift.
  - A `VLCMediaPlayer` draws into a plain `UIView`.
  - The controls are Compose (`ComposeUIViewController`) on top, so they and the menus look the
    same as on Android.
  - The two talk through a Kotlin interface that Swift implements: `PlayerEngine` with `play`,
    `pause`, `seek`, `setRate`, `selectAudio`, `selectSubtitle`, `addSubtitle(url)`, and
    state/track listeners.
- **What VLCKit provides:**

  | Feature | VLCKit API |
  |---|---|
  | Audio tracks | `audioTracks` / `selectTrack` (4.x) or `audioTrackIndexes` (3.x) |
  | Embedded subtitles | `textTracks` (4.x) / `videoSubTitlesIndexes` (3.x) |
  | Addon subtitle URLs | `addPlaybackSlave(url, type: .subtitle, enforce: false)`; http(s) URLs work, but the core gets the addon's files (`subtitle_text`): VLC does not unpack them and shows old encodings with the wrong letters |
  | Speed | `rate` (0.25 to 4) |
  | Seek | `time` / `position`; the 10 s jumps are `jumpForward`/`jumpBackward` |
  | Placeholder clip, decoder fallback | Android's rules (`isPlaceholderClip`, `DecoderBans`) do not apply to VLC's own demuxers and decoders. The placeholder rule moves to the Rust proxy below (it knows the size). `DecoderBans` is Android-only. |

- **Background audio and PiP:**
  - Audio keeps playing in the background with `AVAudioSession` category `.playback` and the
    `audio` background mode.
  - Picture in Picture: VLCKit 3 has none; the app shows the pictures itself for it (section 10).
- **Downloaded files** are opened as `file://` URLs from `Documents/`.

### 3.2 Request headers (the Android rule, and VLC's gap)

Android sends an addon's request headers (Authorization, Cookie, Referer, ...) only to the
stream's own server: same host, scheme and port, plus http -> https on the same host. That
covers redirects and what an HLS or DASH playlist names (`PlayerRules.addonHeadersGoTo`).

VLC's HTTP module accepts only `:http-user-agent`, `:http-referrer` and cookies as media
options. It has no way to send an arbitrary header, and no way to say where a header may go on a
redirect.

**Design:** streams that come with headers play through a **loopback proxy in Rust**, a new
bridge call:

```
fn open_proxy(url, headers) -> String   // returns http://127.0.0.1:<port>/<token>
```

- **Where headers go:** the proxy follows redirects itself and adds the headers only where
  fastdl's `same_server` rule allows; the rule already exists in Rust.
- **Playlists:** it rewrites the URIs inside HLS/DASH playlists so they come back through it,
  and judges each one the same way.
- **Placeholder clips:** it applies the check before the first byte goes to the player.

Streams without headers go straight to VLC. The proxy only runs while the player is open. Rust
tests cover it, the same tests Android's rules have. Until the proxy exists, the iOS player
refuses streams whose headers go beyond User-Agent and Referer. It shows the "Other streams"
screen, so nothing is sent where it must not go.

## 4. Downloads: links in Rust, the transfer in a background URLSession

iOS suspends the app soon after it leaves the screen, so FastDL's segmented engine cannot keep
running. What changes:

| Step | Android today | iOS |
|---|---|---|
| Queue, state, SQLite rows, `DownloadsChanged` events | Rust | Rust (unchanged) |
| Torrents | Rust (librqbit) | the same, while the app is on screen (4.3) |
| Direct links (`StreamSource::Url`), expired-link refetch from the addon | Rust | Rust (unchanged) |
| Byte transfer of the resolved link | fastdl `Manager`, segmented | `URLSessionDownloadTask` in a **background** session (Swift) |
| Moving the finished file into the layout, offline library row, poster | Rust | Rust (unchanged; Swift hands over the file) |

### 4.1 Contract additions (additive; Android does not call them)

`BridgeConfig.external_transfers: bool` is false on Android and true on iOS. When true, the
download supervisor resolves a download as today, but does not give it to fastdl's `Manager`.
Instead it emits:

```
CoreEvent::TransferReady { download_id, url, headers: Map, staging_path, expected_size: Option<i64> }
```

`headers` is already filtered by the same-server rule. Swift answers with:

```
fn transfer_progress(download_id, bytes_done: i64, bytes_total: Option<i64>)   // throttled, ~1/s
fn transfer_finished(download_id, file_path)    // Swift moved the temp file to staging_path first
fn transfer_failed(download_id, http_status: Option<i32>, message)
fn active_transfers() -> Vec<TransferReady>    // after a relaunch: what Rust still expects
```

- **Pause, resume and cancel:** these keep their current API. In external mode Rust emits
  `TransferControl { download_id, action: Pause | Resume | Cancel }`. Swift then cancels with
  resume data and keeps it by id, resumes from that data, or cancels for good.
- **A failure with 4xx** (an expired signed link): Rust asks the addon again, then emits a fresh `TransferReady`. Any
  resume data for the old link is dropped. A 5xx or a network error retries with the same link,
  using the existing back-off.
- **`DownloadItem`** keeps its fields. In external mode, speed and ETA come from Swift's progress
  reports.

### 4.2 Swift side (`ios/StreamDL/Transfers.swift`)

- **The session:** one `URLSessionConfiguration.background(withIdentifier:
  "<bundle id>.transfers")`, with `sessionSendsLaunchEvents = true` and `isDiscretionary = false`.
  The id is read from `Bundle.main` at run time, because SideStore may change the bundle id.
- **On `TransferReady`:**
  - Swift starts a `downloadTask` with a `URLRequest` carrying the headers.
  - `taskDescription` is the download id.
  - A small JSON file in Application Support maps id -> task, so the mapping survives a
    relaunch.
- **`didFinishDownloadingTo`:** move the temp file to `staging_path` synchronously, inside the
  callback, because iOS deletes it on return. Then call `transfer_finished`. If the bridge is
  not up yet after a background relaunch, create it first; this needs the storage key, so the
  Keychain item must be readable after first unlock (section 5).
- **`application(_:handleEventsForBackgroundURLSession:completionHandler:)`:** recreate the
  session with the same id, keep the completion handler, and call it from
  `urlSessionDidFinishEvents`.
- **Redirects:** a background session follows them without asking the delegate. To keep the
  header rule, Rust resolves redirects before `TransferReady` (a GET with `Range: bytes=0-0`) and
  hands over the final URL. If headers would have to cross to another server, it hands the URL
  over with no headers.
- **Notifications:** local notifications (`UNUserNotificationCenter`) for "finished" and
  "failed". A free Apple ID allows them; push is not needed.

### 4.3 What iOS cannot do (stated in the app)

- **Speed:** one connection per file instead of FastDL's segments. Expect lower speeds on
  servers that limit each connection.
- **Torrents in the background:** they come from many people at once, over connections of the app's own, which end when iOS
  stops the app. The screen stays on while one is downloaded, and it goes on when the app is opened again.

## 5. Storage and key storage

### 5.1 Folders (`BridgeConfig`)

| `BridgeConfig` field | Android | iOS |
|---|---|---|
| `data_dir` | `filesDir` | `Library/Application Support/StreamDL` (`isExcludedFromBackup = true`) |
| `cache_dir` | `cacheDir` | `Library/Caches/StreamDL` |
| `downloads_dir` | `<external files>/Downloads` | `Documents` |

- **Layout:** the Rust layout is used as is: `Shows/<Show (Year)>/Season NN/SxxEyy - Title.ext`,
  `Movies/<Movie (Year)>/<Movie (Year)>.ext`, and `poster.jpg` per title.
- **Files app:** `UIFileSharingEnabled` and `LSSupportsOpeningDocumentsInPlace` are already in
  the Info.plist, so it shows `Documents` under "On My iPhone > StreamDL".
- **Staging:** `.staging/` begins with a dot, so the Files app does not list it. It is on the
  same volume, so finished files are moved, not copied.
- **Deleting from the Files app:** a user may delete a file there. `offline_library` already
  copes with a missing file the same way as on Android. Check this on a device.

### 5.2 Key storage: the Keychain replaces the Android Keystore

`SecureStore` (expect) has an iOS actual over the Keychain:

- **Items:** `kSecClassGenericPassword`, service = bundle id, accounts `storage_key` (32 random
  bytes from `SecRandomCopyBytes`).
- **Accessibility:** `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`. A background relaunch
  for a finished transfer happens with the device locked, so the key must be readable after
  first unlock. "This device only" keeps the key out of backups, like Android's
  `allowBackup=false`.
- **Missing values:** none is read as "absent", as on Android.
- **Key loss:**
  - A free-Apple-ID app is re-signed every 7 days with the same team ID, and its Keychain items
    survive that.
  - Items are lost when the app is re-signed by another Apple ID or team, or deleted and
    reinstalled.
  - Then a new `storage_key` is made, and the bridge sees a key that does not open its sealed
    files. That is the existing "run without the storage key / wrong key" path:
    - sealed files count as absent;
    - the user logs in again;
    - unfinished downloads whose `stream` column cannot be opened are kept, not destroyed;
    - finished files are not encrypted and stay.
  - No new Rust code is needed for this. Test it on a device.
- **No Keychain:** the tool that signs the app can leave out its right to a Keychain. The key is then in the file
  `Application Support/StreamDL/storage.key`, which only the app can read. The phone encrypts it until the first
  unlock, and no backup has it. While that file is there, it is the key, also when the Keychain works later.

## 6. App lifecycle and background

- **Entry:** `StreamDLApp.swift` (SwiftUI `App`) hosts `MainViewControllerKt.MainViewController()`.
  A `UIApplicationDelegateAdaptor` gives the background URLSession and BGTask callbacks.
- **Start-up** (iOS's version of `AppStartup.init`):
  1. Set the sources: `CoreProvider.storageKeySource` (Keychain) and
     `onlineSource` (`NWPathMonitor`).
  2. Create the bridge off the main thread.
  3. Collect `CoreEvent`s.
  4. Start the transfer coordinator (section 4).
  5. Register `BGAppRefreshTask` (`<bundle id>.refresh`, `UIBackgroundModes`: `fetch`,
     `processing`, `audio`).
- **Visibility:** `isAppVisible` follows `UIApplication.didBecomeActive` and
  `didEnterBackground`.
- **Leaving the app:** `beginBackgroundTask` gives ~30 s to send the player's STOPPED report and
  save state. Rust's tokio threads are frozen while the app is suspended. Every network call
  already copes with failure, and `set_online(false)` is sent on suspend.
- **No equivalents:** iOS has no foreground service and no `JobScheduler`. Section 4 replaces
  them, and `has_active_downloads` only drives the UI on iOS.
- **Memory:** a free Apple ID cannot use the increased-memory entitlement. Keep Coil's memory
  cache bounded.

## 7. iPad layout

`AppRoot` already picks the navigation from the window size class:

- **Compact width** gets a bottom `NavigationBar`.
- **Medium or expanded width** gets a `NavigationRail` (`WindowSizeClass.calculateFromSize` in
  a `BoxWithConstraints`).

Because the decision is made in Compose from the window's size, the same code gives an iPad:

- the rail in landscape and in portrait (768+ pt);
- a bar in narrow Split View or Slide Over.

To do on iPad:

- **Detail:** use a two-pane layout at expanded width, with the episode list beside the
  artwork.
- **Grids:** let Discover and Library use more columns.
- **Streams:** show the streams sheet as a side sheet at expanded width.
- **Pointer and keyboard:** Compose Multiplatform supports them; check focus order.
- **Orientation:** all four on iPad, portrait and landscape on iPhone (Info.plist in
  `project.yml`).

## 8. CI design (`.github/workflows/ios.yml`)

What the jobs do is in the file itself and in docs/BUILD.md. The rules behind it:

1. **The IPA does not wait for tests.** It is a job of its own; the simulator tests run beside it on
   other machines. Only the release job waits for all of them.
2. **Nothing is built twice for a release:** a tag takes the IPA of a run by hand of the same commit.
3. **Linux checks what does not need macOS:** the Rust tests, the C header and the bindings against a
   fresh UniFFI run, and the compile for iOS (klibs).
4. **Caches** (`.github/actions/ios-setup`): the finished bridge by the hash of `rust/`, `setup-gradle`,
   `~/.konan`, and the libraries compiled for debug builds, without which each such link needs
   minutes. A branch sees only its own caches and those of `master`, so `master` fills them.
5. **Kotlin exports nothing to Swift.** The entry points and the types they use are in the header anyway; an
   `export` of `:shared` keeps all of it, Compose and Skia, and makes the link longer and the app larger.
6. **Secrets:** none. Nothing signs; the IPA is unsigned by design.

Later, when the app is real: a release Kotlin framework and an `ios-release` Rust profile for
the IPA, and the VLCKit Swift package resolved by `xcodebuild` and cached under
`~/Library/Developer/Xcode/DerivedData/SourcePackages`.

## 9. Installing with SideStore (free Apple ID)

Steps current for SideStore 0.6+/iOS 17+. The details change with SideStore versions; follow
sidestore.io if a step differs.

1. **One-time setup on a computer.**
   - Install SideStore with its installer (iloader, or SideServer/AltServer as the SideStore
     docs say), signing in with your Apple ID. An app-specific password is fine.
   - Make the pairing file the installer asks for (iloader makes it; otherwise jitterbugpair),
     and copy it to SideStore when asked.
2. **On the iPhone/iPad.**
   - Settings -> General -> VPN & Device Management: trust your Apple ID's developer
     certificate.
   - Settings -> Privacy & Security -> Developer Mode: turn it on and restart (iOS 16+).
   - Install **LocalDevVPN** (formerly StosVPN) from the App Store. SideStore needs it to sign
     and refresh apps on the device.
3. **Get the IPA.**
   - Artifacts need a GitHub login: the Actions page -> run of the `iOS` workflow -> artifact
     `StreamDL-ipa`, or `gh run download <run-id> -n StreamDL-ipa`.
   - Unzip the download to get `StreamDL.ipa`, then put it on the device (iCloud Drive,
     OneDrive, LocalSend). The Windows walkthrough is docs/IOS_INSTALL.md.
4. **Install.** Start LocalDevVPN, open SideStore -> My Apps -> `+` and pick the `.ipa`.
   SideStore signs it with your Apple ID and installs it. It may append your team ID to the
   bundle id; the app reads its ids at run time.
5. **Refresh every 7 days.** A free Apple ID's apps expire after 7 days. Open SideStore with
   LocalDevVPN on and refresh, or let its background refresh do it. Refreshing keeps the app's
   data and Keychain items.
6. **Limits of a free Apple ID:** 3 sideloaded apps at once (SideStore counts as one), 10 app
   IDs per 7 days, and no push, iCloud or App Groups. StreamDL uses none of those.

## 10. As built

- **Modules:** `:bridgeapi` holds the generated types for every platform and Android's JNA code.
  `:corebridge` holds the Kotlin/Native binding and depends on it. The framework is a module of
  its own, `:iosframework`, so that `:shared` has no cinterop in its graph and its iOS klibs
  compile on Windows and Linux.
- **The iOS platform is Kotlin, not Swift.** It lives in `:shared` `iosMain`:
  - `IosPlatform` and `Keychain` (Security);
  - `UserDefaultsStore`;
  - NWPathMonitor;
  - `Transfers` (the background `URLSession`, with its delegate in Kotlin);
  - local notifications.

  This all compiles and type-checks off macOS. Swift keeps only `AppDelegate.swift` (it forwards
  `handleEventsForBackgroundURLSession` and notification taps) and `VlcEngine.swift`.
- **Player:** Kotlin's `VideoEngine` interface is implemented in Swift with MobileVLCKit 3.7.5;
  the controls, menus, error screen and progress reports are Compose (`IosPlayer.kt`). VLCKit
  takes the subtitle size when a video opens, so a new size opens the video again at the same
  position.
- **Picture in picture** (`VideoSurface.m`, `VlcScreen.swift`, the rules in `PlayerPlace.kt`): VLCKit 3 has no API for it, and
  its own display draws with OpenGL, which an app may not do in the background. So the app gives VLC a display of its
  own: it hands each decoded picture as it is, without a copy, to an `AVSampleBufferDisplayLayer`, and the same layer
  is what `AVPictureInPictureController` shows in the small window. Nothing is opened again on the way there and back.
  It is off until it is turned on in Settings (`PlayerPrefs.smallWindow`): VLC draws with OpenGL then, as before.
  Subtitles are layers over the picture; in the small window they are drawn into it. What the display does not take
  (turned and 360 degree videos, 4:2:2 and 4:4:4 from the processor) goes to VLC's OpenGL display as before, and the player has no button
  for the small window then. The headers in `ios/vlc` belong to exactly the VLC inside MobileVLCKit 3.7.5: change both together.
  The small window opens from the button, and when the app is left while a film plays. It has play, pause and 10 s
  back and forward; the next episode starts in it. No entitlement is needed, only the background mode `audio`.
- **Control Center, lock screen and headsets** (`IosNowPlaying.kt`): title, picture, place, play, pause, 10 s back and
  forward. A headset that is taken off and a call pause the player. A film goes on in the small window when
  the app leaves the screen, and stops where there is none (the screen is locked, or the window was closed); played again from the lock screen, only its
  sound goes on, and the picture is back with the app.
- **Live streams and radio** (`LivePlayback.kt`): opened again when they break off; sound goes on with
  the screen locked while the player is open. No bar while the app shows something else, and no
  names of songs yet.
- **Contract:** `CoreEvent::TransferReady` carries a `Transfer` record, which is also what
  `active_transfers()` returns. `TransferControl` has `Pause` and `Cancel` only: a resume is a
  new `TransferReady`, which continues from the kept resume data. Details are in CONTRACT.md
  3.13.
- **After a relaunch** Rust resolves restored downloads again. Meanwhile a background task that
  is still running keeps going, and its `transfer_finished` is accepted. The app cancels only
  tasks whose download is no longer in `downloads()`.
- **Stored paths:** at start, finished downloads whose absolute path moved (the iOS container
  path changes on updates) are found again under the downloads folder (`Offline::open`).
- **Notifications:** permission is asked when the first download starts, not at launch.
- **The IPA** embeds the release Kotlin framework (its link takes about 9 min on CI); the
  simulator UI tests use the debug one, whose Settings has the developer card. The app has an
  icon (the Android launcher mark, `ios/StreamDL/Assets.xcassets`) and no extensions, so a free
  Apple ID signs it with one app id.
- **VLCKit 3 states:** MobileVLCKit 3 often reports "ES added" or "buffering" while a video
  plays, and "stopped" instead of "ended" at the end. The player screen goes by `isPlaying` and
  the position too.
- **UI tests** (`ios/StreamDLUITests`): every main screen on an iPhone and an iPad simulator, and
  the download path end to end: Settings -> "Download test clip" (a 1 MB Creative Commons clip),
  Rust resolves it, the background URLSession moves it, it is listed under "Downloaded" and
  plays offline in VLCKit until the player closes at its end. Another one plays a torrent (Settings ->
  "Play test torrent"), leaves the app for 45 s, and the film goes on from its middle when the app is back.
- **Not done:** the loopback proxy for streams with headers beyond User-Agent and Referer. The
  player refuses them with a message instead.
- **Known limitation (headers and other hosts):** for the streams it does play, VLC sends the
  addon's User-Agent and Referer with every request of the stream, also after a redirect to
  another host and to the hosts an HLS or DASH playlist names. Android sends an addon's headers
  only to the stream's own server (3.2). Only the loopback proxy would fix this; it is not built.
  A User-Agent and a Referer are rarely secret, but a Referer can name the addon's site.
- **Backups:** at every start the app marks `Documents/Movies`, `Documents/Shows`,
  `Documents/.staging` and `Application Support/StreamDL` excluded from backup
  (`NSURLIsExcludedFromBackupKey`): videos do not fill iCloud, and sealed data is not restored
  where the Keychain key is missing.
- **Keychain errors:** a new storage key is made when there is none (`errSecItemNotFound`), and when the
  app has no right to a Keychain (`errSecMissingEntitlement`). It goes into the key file of 5.2 when the
  Keychain does not take it, or has lost the one of before. A phone that was not unlocked since it started, or another
  error while something is sealed on the disk, runs the core without the key and
  touches nothing; writes update the item in place (`SecItemUpdate`) and add it only when it is
  missing (`SecretRules`, tested in `SecretRulesTest`). In a run without the key the transfers
  leave every background task alone, as Android leaves those downloads alone.
- **Transfers after a relaunch:** a staging path is kept relative to `Documents` (the container
  moves on updates), resume data is kept also when iOS cancelled the task (the app was swiped
  away), and a session that finished its events before the app delegate handed over its
  completion handler gets it called at once.
- **Player:** closing it stops VLC on a background queue (`VideoEngine.dispose`): a stalled
  stream cannot freeze the app. A new player waits until the old one is dismissed, and the
  screen lock is turned off only once a player is on screen. The PAUSED report when the app
  leaves the screen runs in a background task.
- **Licences:** Settings -> About shows the MobileVLCKit LGPL-2.1 notice on iOS.
