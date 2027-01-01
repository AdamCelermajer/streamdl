# StreamDL in detail

## Features

- **Download manager**: segmented downloads with pause, resume and cancel, in the background with a
  progress notification (on a computer with an icon beside the clock or in the menu bar, also when the window is
  closed); the queue survives a restart. Episodes load in the order they are watched and different
  titles in the order they were asked for, with most of the speed for the first. The button of a download pauses it and lets it go on;
  a long press or right click also cancels. What the system stops in the background goes on by itself, and Settings has a log of it to copy. Finished downloads are grouped by show
  and season, with posters, sizes, delete and a storage bar, and play without a network. The
  app opens on Downloads when offline.
- **Smart download**: the arrow on an episode (and the Download button of a movie) picks the
  stream itself: the best quality within your limits, and English subtitles are saved with it.
  The limits are in Settings -> Downloads: largest episode (2 GB to begin with) and movie
  (3 GB), highest resolution, and the languages of the subtitles, as many as you like. When nothing fits, the stream sheet opens and
  says why. To pick a stream yourself, tap the episode.
  A stream that turns out to be of no use (a clip in place of the video, a dead link, a server that
  cannot be reached) is replaced by the next best one. A stream you picked yourself never is.
- **Browse**: Home (hero, continue watching, catalog rows; the rows of the last time are there at
  once and are renewed as the addons answer), Discover with type, catalog and genre filters,
  search, and a detail screen with seasons, episodes, watched marks and Resume. All of it comes
  from your Stremio addons.
- **Stremio account** (optional): sign in to sync addons, library, continue watching and watch
  progress, on Stremio's own page in the browser (also with Facebook or Apple) or with email and
  password in the app. Without an account the app uses the default addons.
- **Addons**: install from Stremio's public list (search, filter), from the Install button of a
  web page (`stremio://` links) or by manifest URL; configure in the browser, remove; hold one
  to drag it to another place (streams, home rows and search follow that order).
- **Streams**: a sheet with the streams of every addon, with size and seeders; with several
  addons, a button for each shows its streams alone. Tap a row to play it; each row also has its own Download button. Offline, each addon offers Retry.
- **Player** (on Android; for Windows, Mac and Linux see below): AndroidX Media3 (ExoPlayer) with FFmpeg decoders for what the device cannot decode
  (AC-3, E-AC-3, DTS, TrueHD, HEVC 10-bit and the like). Seek bar, 10 s back/forward, double-tap
  seek, slide a finger left or right to move the time, up or down for the brightness (left half) and
  the volume (right half; on the iPhone the brightness everywhere), playback speed, audio track, sound delay, subtitles inside the video, sent along
  with the stream and from subtitle addons (named by language and addon), subtitle delay, size, height and background (on the iPhone delay and size), picture-in-picture (it begins when you leave the app; on the iPhone and iPad also with a button, once it is turned on in Settings),
  headset and Bluetooth buttons (on the iPhone also Control Center and the lock screen), a loading spinner until the first picture, Try again (with a
  fresh link from the addon) / Other streams on errors. Progress is reported back for continue watching.
- **Subtitles start only when you choose them.** The choice, also "Off", goes on in the next episode, in the same language and in no
  other. The menu begins with your favorites: the languages of Settings > Downloads > Subtitles in the order you ticked them, or
  the languages of the device and English if you never set any there. The other languages come below, by name. On Android the
  parts that the video marks as always shown (a sentence in a foreign language) appear also with "Off".
- **Player on Windows, Mac and Linux**: mpv, with the graphics card where it can decode the video. Audio track, sound delay, subtitles
  (the same three kinds, with delay, size, height and background), playback speed, volume with the wheel, and full screen. Keys: space for pause, left and
  right for 10 s, up and down for the volume, F for full screen, M for mute, N for the next episode, C for the subtitles, A for the sound,
  Escape to go back. On Windows and Mac P or a button makes the window a small one over all other programs, without a stop: move it with
  the mouse, pull at a corner for its size; P, Escape or a double click makes it large again. When the sound output of the
  computer stops responding, the film goes on without sound and says so; the sound is back when the output changes.
- **Next episode**: a button in the player, and near the end a card with a countdown. It plays the
  download if there is one, else the stream of the same addon and quality (`bingeGroup`); if there
  is neither, the stream sheet opens for that episode. Also from a headset and in
  picture-in-picture. Settings turns the automatic start off.
- **Skip intro**: a button during the opening titles, when the video file has a chapter for them
  ("Opening", "OP", "Intro" and the like). Nothing is looked up online: a file without named
  chapters has no button.
- **Live TV**: a channel's page has one button that starts it. The player shows
  "LIVE", lets you go back as far as the channel's server allows, returns with "Go live", and opens
  the stream again by itself when it breaks off. What is live is never resumed, marked as watched or
  offered as a download.
- **Television** (Android TV): pages of their own for a remote, sign-in with a QR code, and a Live page as
  soon as an addon brings channels. Addons served by another app on the same device
  (`http://127.0.0.1:<port>`) work too.
- **Radio, music and podcasts**: streams without a picture play with the
  station's logo and the name of the song. On Android they go on in the background and with the
  screen off, with controls in the notification, on the lock screen and on a headset, and with a bar
  in the app; a podcast can be wound back, sped up and resumed. On iOS they play in the player, also
  with the screen locked, and on Windows, Mac and Linux in the player's window.
- **Torrents**: torrent streams of an addon play and download without any account. The app gets
  the video from the people who share it, in the order the player needs it, and stops when the download is finished or the player is closed. Everybody who
  shares the same video can see the device's internet address. On a phone, mobile data is used like for any other
  stream. On iOS they are downloaded only while the app is on screen, which stays on for that: iOS stops an app soon after
  another one is opened, and the download goes on when StreamDL is opened again.

## Where downloads are

On Android, finished downloads are in the phone's `Download` folder, where file managers and other
players find them. They stay out of the gallery. (Android 11 and later: a player that lists folders by itself,
like VLC, needs its "All files" access for that.)

```
Download/StreamDL/
  Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>
  Movies/<Movie (Year)>/<Movie (Year)>.<ext>
```

- **Another folder**: Settings → Downloads takes any folder of the phone or an SD card, or "Only in
  the app" (`Android/data/<app>/files/Downloads`, which other apps cannot see). Videos that are
  already there are moved if you say so; otherwise they stay where they are and still play.
- **Files that change outside the app**: videos that were moved or renamed inside the folder are
  found again, deleted ones leave the list.
- **Uninstalling** leaves the folder; only what is "Only in the app" is deleted. After a new
  installation, "Add" on the Downloads page and the same folder bring the videos back. For that, each
  title's folder has a small hidden file (`.streamdl.json`) with the names and descriptions. There
  are no links in it.
- **Permission**: none on Android 11 and later; Android 8 to 10 ask once.
- **HLS playlists** (`.m3u8`) of movies and episodes are saved as one video without encoding anything again: MPEG-TS as `.ts`,
  fragmented MP4 as `.mp4`, also when the sound has a playlist of its own (of several sounds, the one the playlist names
  first). Live, encrypted and MPEG-TS streams with separate sound can only be played; on iPhone all of them.
- **Other apps**: the menu of a finished video has "Open in another app" and "Share".

On iPhone they are in the app's folder in the Files app, and deleting the app deletes them.

On Windows, Mac and Linux they are in `StreamDL` in your Downloads folder, with the same folders inside, or in any folder you
choose in Settings → Downloads, also on another drive. The menu of a finished video shows it in Explorer or the Finder. What is
not finished is in the app's own folder, or in a hidden folder `.unfinished` on the drive you chose. Removing the app
leaves the videos.

## How it is built

- **UI**: Kotlin, Jetpack Compose (Material 3), in `android/`.
- **Logic**: one Rust library, `rust/bridge` (`libstremio_bridge.so`), called from Kotlin
  through UniFFI. It uses [stremio-core](https://github.com/Stremio/stremio-core) (MIT) for
  the account, addons, catalogs, streams and library, `rust/fastdl` for downloads, and
  `rust/librqbit` for torrents: a copy of [librqbit](https://github.com/ikatson/rqbit), changed so
  that a video starts and jumps fast on a phone's line ([what was changed](../rust/librqbit/CHANGES.md)).
- **Player**: AndroidX Media3 1.11.1 (`media3-exoplayer`, `-ui`, `-session`, `-hls`, `-dash`).
  The device's own decoders are used first; FFmpeg decoders from
  `io.github.anilbeesetti:nextlib-media3ext` take what the device cannot decode (AC-3, E-AC-3,
  DTS, TrueHD sound, 10-bit H.264 and the like). Sound that a television or amplifier says it takes goes there as it is in
  the file; if it refuses it, or with "Decode sound in the app" in the settings of a television, it is decoded on the device.
  On ARM the FFmpeg decoders are the app's own build, with NEON code for 10-bit HEVC and H.264 ([patches](../android/ffmpeg/patches)). For video FFmpeg only decodes: `android/app/src/main/cpp/film.cpp`
  gives its pictures to the graphics chip, which makes the colours (HDR as well) and shows each one at its time. Where the
  processor is too slow, the decoder leaves out what is seen least, step by step (`Pace.kt`).

- **iOS**: the same screens and view models, shared as Compose Multiplatform
  (`android/shared`). The same Rust library, a static library linked into
  `StreamDLShared.framework` (`android/iosframework`), called through UniFFI's C header and
  Kotlin/Native cinterop (`android/corebridge`). The player is MobileVLCKit 3 (`ios/`) under
  Compose controls. Downloads are resolved in Rust and moved by a background `URLSession`. The
  design: [docs/IOS_DESIGN.md](IOS_DESIGN.md).
- **Windows, macOS and Linux** (`android/desktop`): the same screens and view models again, with Compose Multiplatform for the
  desktop, in a window of their own. The same Rust library as a `.dll`, `.dylib` or `.so`, called through UniFFI and JNA. The player
  is libmpv: it draws into the window, and the controls lie over it. Java, the Rust library and libmpv come with the app
  ([how it is packed](BUILD.md#desktop-windows-macos-and-linux)).

The Rust <-> Kotlin API is described in [docs/CONTRACT.md](CONTRACT.md), the downloader in
[docs/FASTDL_API.md](FASTDL_API.md).

## Known limitations

- At most ten subtitle files of each chosen language are saved with a download, from all subtitle addons in turns (older downloads
  have at most three). They do not decide which stream is picked: of two that are alike, the one that names a chosen language is
  taken. Downloads made before version 0.2.4 have only the subtitles inside their file when offline.
- Smart download reads size, resolution and language from the text the addons write about a
  stream. A stream that does not say its size is never picked while a size limit is set.
- **Slow first picture for remote streams on the emulator**: 5 to 20 s from tapping a stream to
  the first picture (the link, buffering, and the emulator's decoders, one of which fails and
  is replaced by another). A spinner shows meanwhile. Downloaded files start in about 3 s.
- Tested on the Android emulator (Android 8 and 17); not yet on many real phones. The app for Windows and Mac is tested on
  build servers that have no real graphics card.
- **Linux** is a beta: tried with an Intel graphics chip only, not yet with cards of AMD or NVIDIA, nor on a screen in HDR.
  No picture-in-picture.
- **Picture-in-picture on the iPhone and iPad** is a beta, and off until it is turned on in Settings: it was tested on simulated ones, not yet on a real one. A video that is stored turned
  by 90 degrees and a 360 degree video have none.
- **Windows and Mac**: not signed with a certificate, so both ask before the first start ([what to click](DESKTOP_INSTALL.md)).
  Radio and podcasts stop when their player is closed. Media keys on Linux only.
- **Torrents** were tested on Linux with made-up seeders and with freely licensed films, not yet on
  a phone. How fast one starts depends on the people who share it: with one or two of them it
  can stop to load, and with none it does not start. The app takes no incoming connections.
  Who hangs up is called once more over an encrypted connection. That also helps in a network that
  cuts plain ones, but a network can still block torrents in other ways.
- YouTube and other non-HTTP stream types are not played. Streams that are a web page open in
  the browser.
- Subtitles from subtitle addons: at most thirty files per language of each addon; a file is read as SubRip unless
  it or its link says another type (`.vtt`, `.ass`/`.ssa`, `.ttml`). They are asked for by the video's id and the name and size of
  its file, as far as the addon of the stream tells them (no file hash), so a file may be out of sync: pick another one. ASS/SSA
  subtitles are shown with basic styling only.
- No casting. On a phone, videos do not play in the background, except in the small window; on the iPhone their sound can go on from the lock screen.
- Live TV and radio were tested on simulated Android with made-up servers and a few public streams,
  not yet on a phone. There is no switching from channel to channel in the player, and no programme
  guide beyond what an addon puts on a channel's page.
- A video moved with the phone's Files app, on its "Downloads" page, can be lost to StreamDL on newer
  Android versions. Move videos from inside the app: Settings -> Downloads.
- A download cannot be switched to another stream while it is queued: cancel it first.
- After the app process restarts, the download arrow on a stream row does not remember that this
  stream is already downloading (the episode badge and the Downloads tab do).

## Security notes

- The Stremio session, the addon URLs (which can contain tokens) and the links of queued downloads
  are encrypted in the app's private folder, with a key from the Android Keystore (iOS and macOS: the
  Keychain, or a file of the app where iOS was given no Keychain; Linux: the desktop's keyring, and without one these are not kept). On Windows the key is a file beside the data that only the same Windows user can unlock (DPAPI). On Android, app
  data is excluded from backup and device transfer.
- On a computer, programs that run as the same user can read the app's folder, and on Windows also ask the system to
  unlock the key: the encryption protects a copy of the files, not against such a program.
- Torrents: everybody who shares or gets the same torrent sees the device's internet address, and
  parts of the video are sent to them while it arrives. The player reads the video from an address
  on the device itself (127.0.0.1) with a secret in it, so other apps and computers cannot. What was only
  watched is deleted a day later, or at once when it was watched to its end; it takes at most a quarter of the free space, and
  never more than 4 GB.
- Plain `http://` addon and stream URLs are allowed (`usesCleartextTraffic`) but were not
  tested.
- A stream's request headers from its addon go only to the server of the stream's own link, not
  along a redirect to another server. Subtitle files from addons are fetched without them.

## Licences and source

The app is under the GNU General Public License, version 3 ([LICENSE](../LICENSE)), except for the parts
below, which keep their own licence:

- `rust/librqbit`, `rust/librqbit-dht`, `rust/librqbit-sha1`, `rust/librqbit-sockets`, `rust/librqbit-trackers`: changed copies of parts of
  [librqbit](https://github.com/ikatson/rqbit) by Igor Katson, Apache-2.0
  ([licence](../rust/librqbit/LICENSE), [changes](../rust/librqbit/CHANGES.md)).

- `android/app/src/main/cpp/ffmpeg`: headers of [FFmpeg](https://ffmpeg.org), LGPL-2.1 or later.
- `ios/vlc`: headers of [VLC](https://www.videolan.org), LGPL-2.1 or later ([which version](../ios/vlc/README.md)).

Used, not copied: [stremio-core](https://github.com/Stremio/stremio-core) (MIT; the code taken from it is
MIT too), AndroidX Media3 and Compose (Apache-2.0),
[nextlib](https://github.com/anilbeesetti/nextlib) with FFmpeg and libass (GPL-3.0; the texts are in the APK
under `assets/native-dependencies`), on ARM instead of nextlib's FFmpeg our own build of [FFmpeg](https://ffmpeg.org) 9.1
(LGPL-2.1 or later, as our [patches](../android/ffmpeg/patches) for it are; [how it is built](../android/ffmpeg/build.sh), with
the addresses of the source) with [dav1d](https://code.videolan.org/videolan/dav1d) (BSD-2-Clause) inside; their texts are in
the APK under `assets/licences`. On iOS MobileVLCKit (LGPL-2.1). Whoever gets the app can get
the source of exactly that version here: every release has a tag.

The app for Windows, macOS and Linux comes with more, each part under its own licence:

| Part | Licence |
|---|---|
| [mpv](https://github.com/mpv-player/mpv) (libmpv) | LGPL-2.1 or later; on Linux GPL-2.0 or later |
| [FFmpeg](https://ffmpeg.org) and the other libraries inside libmpv | FFmpeg LGPL-3.0 or later as it is built here; the others in the lists |
| On Linux: the video drivers of [Mesa](https://mesa3d.org) (AMD) and [Intel](https://github.com/intel/media-driver), each only as far as it decodes | MIT, BSD-3-Clause |
| Java ([OpenJDK](https://openjdk.org), built by [Eclipse Temurin](https://adoptium.net)) | GPL-2.0 with the Classpath Exception |
| Kotlin, Compose Multiplatform, AndroidX, [Skiko](https://github.com/JetBrains/skiko), Coil, OkHttp, Okio, the Material icons | Apache-2.0 |
| The letters: [Sofia Sans](https://github.com/lettersoup/Sofia-Sans) | OFL-1.1 |
| The icons: [Phosphor](https://github.com/phosphor-icons/core) | MIT |
| [Skia](https://skia.org), and the libraries inside it | BSD-3-Clause; the others in the lists |
| [JNA](https://github.com/java-native-access/jna) | Apache-2.0 (it can also be had under the LGPL-2.1) |
| The Rust libraries | MIT, Apache-2.0, BSD, ISC, Zlib, Unicode-3.0; UniFFI and option-ext MPL-2.0 |

The lists with the texts are in `android/desktop/packaging/licenses`, and in the installed app in `app\resources\licenses`
(Windows), `StreamDL.app/Contents/app/resources/licenses` (Mac) or `/opt/StreamDL/lib/app/resources/licenses` (Linux). Those of Java are in its folder `legal`. The app's icon and
pictures are its own ([how they are made](icon/README.md)).

## Films in the pictures

The screens on the front page show the app with sample data. The posters come from Wikimedia Commons:

- (c) Blender Foundation, cropped: Big Buck Bunny, Sintel ([CC BY 3.0](https://creativecommons.org/licenses/by/3.0/));
  Cosmos Laundromat, Elephants Dream, Spring ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).
- In the public domain in the United States: The General (1926), The Black Pirate (1926), Safety Last! (1923),
  The Gold Rush (1925).
