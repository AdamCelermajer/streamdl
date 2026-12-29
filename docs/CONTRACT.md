# The API between Rust and Kotlin

How the screens (Kotlin) and the core (Rust) talk to each other. The exact types are in
`rust/bridge/src/types.rs` (records, enums, errors, events) and `rust/bridge/src/lib.rs` (the
exported functions). The Kotlin side is generated from them and committed
(`android/bridgeapi`, package `dev.streamdl.app.bridge`). If this file and the code disagree, the
code wins.

> **What is shown** (since 0.6.0): `android/shared/.../Offered.kt` says which finished parts have a
> place in the app. Not shown now: keeping torrents to Wi-Fi (`TorrentOptions.mobile_data` is always true), and
> "Open in another app".

## 2. Architecture in one page

```
Kotlin UI (Compose)  ->  ViewModels (StateFlow)  ->  StreamCore (core/)  ->  Bridge (UniFFI)
                                                        ^ events: SharedFlow<CoreEvent>
Rust: bridge/src/lib.rs (facade)  ->  stremio/ (stremio-core)   downloads/ (fastdl Manager)   offline/ (SQLite)
```

- One Rust cdylib: `libstremio_bridge.so`, on Windows `stremio_bridge.dll`, on macOS `libstremio_bridge.dylib` (crate
  `bridge`, lib name `stremio_bridge`).
- One tokio runtime, owned by the bridge: `crate::ctx::runtime()`. Exported `async fn`s run
  their work on it via `crate::ctx::on_runtime(...)`. UniFFI's own tokio attribute is not used.
- UniFFI has no cancellation: dropping a Kotlin coroutine does not stop the Rust work. Where
  stopping matters there is an explicit call (`cancelStreams`, `cancelSearch`, `cancelDownload`,
  `pauseDownload`). One exception: `resolveStream` of a torrent the app fetches itself can take a
  minute, and cancelling the coroutine stops the search (`ctx::on_runtime_or_stop`).
- Rust -> Kotlin: one callback interface, `EventListener.onEvent(CoreEvent)`, called from Rust
  runtime threads. `RustCore` turns it into `StreamCore.events: SharedFlow<CoreEvent>`.
- One `Bridge` per process (stremio-core's `Env` is process-global). Kotlin gets it only through
  `CoreProvider`.
- TLS/HTTP (decided once, for all Rust code): reqwest 0.13, rustls + `ring` +
  bundled Mozilla roots (Windows: its own TLS, SChannel, and its roots), built by `fastdl::net::client_builder()` (HTTP/1.1:
  downloads, players and torrents) or `client_builder_h2()` (HTTP/2 where the server has it: `ctx.http`, for addons and
  accounts). Always start from these (or use `ctx.http`); `reqwest::Client::builder()` directly would pick the
  platform verifier, which is not initialised on Android and fails at the first request.

### Kotlin side

```kotlin
// core/StreamCore.kt
interface StreamCore : BridgeInterface {          // BridgeInterface = generated, all Bridge methods
    val events: SharedFlow<CoreEvent>
    val isFake: Boolean
}
// core/CoreProvider.kt
object CoreProvider {
    var factory: (() -> StreamCore)?               // makes the core with its BridgeConfig; set at start-up, before the first get():
                                                   // Android AppStartup.init, iOS IosPlatform.start, desktop DesktopPlatform.start
    fun get(): StreamCore                          // process singleton; blocks on first call (file IO): call off the main thread
    suspend fun await(): StreamCore                // same, off the main thread
}
```

- `BuildConfig.FAKE_CORE` (true when built with `-PskipRust`) selects `FakeCore`: in-memory
  sample catalog, streams, a download that progresses, an offline library. No `.so` needed. On the desktop:
  `-Dstreamdl.fake=true`.
- Errors: every failing call throws `CoreException` (subclasses `Network`, `Auth`, `NotFound`,
  `InvalidInput`, `Storage`, `Unsupported`, `Internal`, `WrongPin`, `Locked`), each with
  `reason: String` (user-presentable). Use `Throwable.userMessage()` from `core/`.
- Naming in Kotlin: functions and fields are camelCase (`requestStreams`, `metaId`), plain enum
  variants are UPPER_SNAKE (`DownloadState.DOWNLOADING`, `PosterShape.POSTER`), variants with
  data are classes (`StreamSource.Url(url)`, `CoreEvent.StreamsLoaded(requestId, group)`).
  `i32` = `Int`, `i64` = `Long`, `f32` = `Float`, `Option<T>` = `T?`, `Vec<T>` = `List<T>`,
  `HashMap<String,String>` = `Map<String,String>`.
- `suspend` functions may be called from any dispatcher. Non-suspend functions only read memory
  or local files but can take a few ms: call them from `Dispatchers.IO`/`Default`, not from
  composition.

### What is persisted, and how

- `<filesDir>/stremio/*.json` (stremio-core's own storage, `stremio/env.rs`): `profile.json`
  holds the Stremio auth key and the installed addons' URLs (the URL of a configured addon
  can contain a key). Every file is written with `Ctx::seal`. `SecureStore.stremioAuthKey`
  is not wired.
- `streamdl.db`: the `stream` column of a download that is **not finished** holds the picked
  stream (link, request headers, addon URL), because resume and "ask the addon again" need it;
  the `last_streams` table holds the last played stream of a video. Both are sealed. The
  `stream` column is cleared when the download finishes. Who has a download, and how far each profile is in
  it, is the table `download_profiles`; nothing about a person is in the folder with the videos.
- Plain files and rows of an older version are sealed at the first start. With no storage key
  (3.1) nothing of this is written: it lives in memory until the process ends.
- On Android all of it is app-private, and backup and device-to-device transfer are switched off
  (`allowBackup=false`, `res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`).
- On the desktop (`Folders.kt`) it is in the user's own folders, which that user's other programs can read and a backup of
  the computer contains: `%LOCALAPPDATA%\StreamDL\data` and `\cache`, `~/Library/Application Support/StreamDL` and
  `~/Library/Caches/StreamDL`. Beside it are Kotlin's settings (`settings/*.properties`, plain, nothing secret), on Windows
  the locked storage key (`key`, 3.1), and `errors.txt` (`CrashLog.kt`: kind of error and place in the code, no messages).

## 3. Exported API

Conventions: `kind` = Stremio type ("movie", "series", ...); sizes in bytes; times in ms unless
named `_secs`; `progress` 0.0..=1.0; fields ending `_path` are absolute local files, other
images are URLs.

### 3.1 Init

```
fn bridge_version() -> String
fn init_logging(verbose: bool)                         // Rust logs -> logcat tag "streamdl"; desktop: none
Bridge::new(config: BridgeConfig, listener: EventListener) -> Bridge   throws CoreError::Storage
Bridge.with_folders(config, listener, folders: PickedFolders) -> Bridge   // the same, for an app whose user can pick a folder (3.11)
Bridge.hello(name: String) async -> String             // self-test; also emits CoreEvent::Hello

record BridgeConfig {     // the comments: Android; the desktop's values are in DesktopPlatform.kt
  data_dir: String        // Context.filesDir: Stremio storage, SQLite
  cache_dir: String       // Context.cacheDir
  downloads_dir: String   // <getExternalFilesDir(null)>/Downloads: unfinished downloads, always
  app_version: String
  device_name: String
  online: bool            // Connectivity.isOnline when the bridge is created; set_online updates it
  storage_key: bytes?     // exactly 32 bytes from SecureStore.storageKey (desktop: StorageKey.get); Rust keeps it in memory only
  external_transfers: bool    // iOS (3.13); default false
  torrents: TorrentOptions?   // as chosen in Settings (3.12); null (default): no torrents
  metered: bool               // the network is a metered one (mobile data) when the bridge is created; default false
  library_dir: String?        // where finished downloads go: a plain path or a picked folder (content://...); null (default): downloads_dir
  library_roots: [String]     // the folders it was before; default []
}
callback interface EventListener { fn on_event(event: CoreEvent) }
```

`Bridge::new` needs no network and must work offline (the app opens on Downloads when offline).

`online`: the restored download queue and everything else in `Bridge::new` see the real
connectivity from the first moment (before, it was "online" until the first `set_online`, and
an offline launch burned the downloads' retries).

`storage_key`: the data key for secrets Rust keeps on disk (the Stremio profile with the auth key
and addon URLs, the picked stream of an unfinished download, the last played streams). Rules,
the same for every module:
- All encryption goes through `Ctx::seal` / `Ctx::open` (5.1). No module has its own format.
- Where the key is: Android wraps it with the Keystore, iOS and macOS keep it in the Keychain, Windows has it in a file
  locked with DPAPI for this user. One that is there and cannot be read is never replaced by a new one on the desktop.
- No key (`null`, or not 32 bytes: the Keystore failed, or the user of a Mac did not allow it): `seal` returns None and the module
  does **not** write the secret; it keeps it in memory for this run. Plain text is never the
  fallback.
- Data that does not open (a new key after a lost Keystore key, a damaged file) counts as
  absent: logged out, download gone from the queue. Never an error that blocks start-up.
- A plain file of an older version (`ctx::is_sealed` is false) is read once and written back
  sealed; when there is no key it is deleted after reading.

### 3.2 Events

```
enum CoreEvent {
  Hello { message: String }
  AccountChanged { user: User? }
  AddonsChanged                      // reload addons(), home, discover catalogs
  LibraryChanged                     // reload library(), continue_watching()
  MetaEarly       { kind, id: String, meta: MetaDetail }       // what meta(kind, id) will replace: another addon was quicker
  StreamsStarted  { request_id: i64, addon_names: [String], addon_urls: [String] }   // first event of a request
  StreamsLoaded   { request_id: i64, group: StreamGroup }      // one per addon
  StreamsFinished { request_id: i64 }                          // always last (also after cancel)
  SearchRowLoaded { request_id: i64, index: i32, row: CatalogRow }  // one per catalog with results, as it arrives
  SearchFinished  { request_id: i64, error: String? }          // always last (also after cancel); error: every addon failed
  HomeRowLoaded   { request_id: i64, index: i32, row: CatalogRow }  // one per catalog with items, as it arrives
  HomeFinished    { request_id: i64, failed: [i32], error: String? }  // always last; failed: places whose addon failed; error: all did
  DownloadsChanged { items: [DownloadItem] }  // the full queue; on every state change, <= ~2/s while downloading
  OfflineLibraryChanged              // reload offline_library(), storage_stats(), download_badges()
  ProfilesChanged                    // reload profiles(), pin_needed(); another one opened: AccountChanged etc. come too
  IptvChanged                        // reload iptv_state(); about once a second while lists are downloaded
}
```

### 3.3 Errors

```
error CoreError {   // each: { reason: String }
  Network | Auth | NotFound | InvalidInput | Storage | Unsupported | Internal | WrongPin | Locked
}
```

### 3.4 Account

```
login(email: String, password: String) async -> User      // Auth, Network. Then pulls addons + library.
start_browser_login() async -> BrowserLogin              // sign-in on Stremio's own page, step 1. Network
finish_browser_login(code: String) async -> User         // step 2: waits until the user is done there (15 min at most), then as login. NotFound (not in time), Auth, Network
logout() async
user() -> User?                                            // memory only
sync() async                                               // pull addons + library from the account, send what waits here
profiles() -> [Profile]                                    // the main one first; [] signed out or without profiles. Memory only
refresh_profiles() async -> [Profile]                      // asks for the list (sync does too). Network, Auth
switch_profile(id: String, pin: String?) async             // WrongPin, Locked, NotFound (gone), Network, Auth (refused)
profile_limit() -> u32                                     // how many the account may have, the main one too; 0 signed out
save_profile(id: String?, draft: ProfileDraft) async       // id None: a new one. Unsupported (not in the main one), InvalidInput, NotFound, Network, Auth
delete_profile(id: String) async                           // with its library and addons; its downloads go to the main one
pin_needed() -> Profile?                                   // started in this profile, and its PIN was not entered yet

record User { id: String, email: String, avatar: String? }
record BrowserLogin { code: String, login_page: String, register_page: String }   // Debug leaves all of it out
record ProfileDraft {
  name: String; avatar: i32?        // None: its picture stays
  pin: String?                      // four digits; "": none any more; None: as it is
  manages_addons, copy_addons: bool // copy_addons: only for a new one
}
record Profile {
  id, name: String              // id: as User.id
  picture: String?; avatar: i32?    // a web address, or the number of one of Stremio's own pictures
  main, needs_pin, manages_addons, locked, open: bool   // locked: not in the account's plan
}
```

Signing in through the browser (`stremio/browser_login.rs`) is what Stremio's own apps do on a TV:
its link service gives a code, the user signs in at `www.stremio.com/login?code=...` (Facebook,
Apple or email; `/register?code=...` makes an account first) and may be asked there to accept,
then the account's key is left under the code. The app asks for it every 2 s, also from behind the
browser, and signs in with it (`LoginWithToken`). A lost network or a phone that puts the app to
sleep does not end it; if the system ends the app meanwhile, the user begins again. The code is as
good as the key while it is in use: never log it. "Not yet", "unknown" and "run out" are the same
answer of Stremio's, so only the 15 min end the waiting.

Profiles (`stremio/profiles.rs`) are Stremio's own: each is a user below the main one, with its own
session, addons and library. Only the main one makes, changes and deletes them, and only while it is open.
- `switch_profile` sends what waits in the open profile and waits for the answer, asks Stremio for the
  other one (with the PIN), loads its addons and library, and only then changes over, in one step. Any
  error, and a cancelled coroutine, leaves the open one as it was. Stop the players first.
- What began in one profile stays there: a progress report counts for the profile its video was
  `STARTED` in and is dropped in another one; marks, library changes and addon answers that are still
  on their way at a switch are dropped.
- Home, the calendar and saved titles on the device are kept with the id of their profile and shown to
  no other; searches are dropped at a switch.
- `pin_needed` after a start: show nothing of the profile; nothing is pulled either. `switch_profile`
  with its id and the PIN opens it, without a network too if Stremio took that PIN on this device
  before; then the pull starts by itself.
- `manages_addons == false`: every change of the addons is refused (`Unsupported`), and `addons()` says
  `protected` and no `configure_url`.
- `logout` ends the session of the profile and that of the main one.

The library on several devices: the account keeps one record for each title, and the last one sent stays.
- Every change is sent at once. What could not be sent goes with the next `sync`, and by itself when the
  network comes back (`set_online`).
- The app calls `sync` at its start, when the user comes back to it and every few minutes while it is in
  sight (`AppViewModel.catchUp`). It sends events only when something is new.
- At `STARTED` the title's record is fetched first (5 s at most), so that the marks another device has
  made since are not written over.

### 3.5 Addons

```
addons() -> [Addon]
install_addon(url: String) async -> Addon      // manifest URL or stremio:// link. InvalidInput, Network
replace_addon(url, old_transport_url: String) async -> Addon   // in its place. As install_addon; NotFound, InvalidInput (protected)
arrange_addons(transport_urls: [String]) async // these in this order, in the places they have between them; the rest stays. Network, Auth
remove_addon(transport_url: String) async      // NotFound, InvalidInput (protected)
check_addon(url: String) async -> AddonOffer   // looks, installs nothing. InvalidInput, Network
addon_collection(refresh: bool) async -> [Addon]   // Stremio's public list, official first. Network
parse_link(link: String) -> AppLink            // where a stremio:// link leads. No network
configure_iptv(login: IptvLogin, replaces: String?) async -> Addon   // signs in and installs the app's own IPTV addon. InvalidInput, Auth, Network
iptv_login(transport_url) -> IptvLogin?        // to change it. None: another addon
iptv_state(transport_url) async -> IptvState?  // on this device
refresh_iptv(transport_url) async              // downloads the lists now; returns at once: IptvChanged

record Addon {
  id, name, version: String; description, logo: String?
  transport_url: String          // identity for remove_addon
  types: [String]; resources: [String]
  official: bool; protected: bool
  host: String                   // the only part of the address that may be shown
                                 // ("http://" in front: on the internet and not encrypted)
  configure_url: String?         // for the browser; holds a configured addon's settings: never shown or logged
  configuration_required: bool   // installed only from its configure page
  adult: bool
  iptv: bool                     // the app itself is its server: set up with configure_iptv, not on a page
}
record IptvLogin { server, user, password: String, adult: bool }   // server: or the whole link of a playlist
record IptvState { host, user: String, channels, movies, series: u32, loading: bool, updated_ms, ends_ms: i64?, problem: String? }
record AddonOffer { addon: Addon, state: AddonOfferState, copies: [Addon] }   // copies: same id, other address, not protected
enum AddonOfferState { New, Installed, Changed }     // Changed: installed, and installing it updates it
enum AppLink {
  Addon { url, host } | Title { kind, meta_id, video_id: String? } | Search { query }
  Discover { addon_url, kind, catalog_id, genre: String? } | Library | Addons | Settings | Home
  Unsupported { reason }         // reason can be shown
}
```

What `check_addon` found is kept for 30 minutes: Install installs what the sheet showed, not what
the address answers a moment later. The app shows `Addon.host`, never `transport_url`.

**The IPTV addon** (`rust/bridge/src/iptv`, `stremio/builtin.rs`) is one the app itself answers for: the channels, films and
series of a subscription ("Xtream codes") as catalogs, and what it has of a film or an episode among the streams of the other
addons. It is configured once, as other addons are on their pages: the login is in its address,

    https://iptv.streamdl.invalid/<base64url of {"s": server, "u": user, "p": password, "a": 1 for adult}>/manifest.json

so the account brings it to every device, with nothing to type there. (`.invalid` belongs to nobody: `AppEnv::fetch` answers
before anything is sent, and another app that asks for it gets nothing.) Changing the format of the address signs everybody
out; its ids (`iptv:live:<id>`, `iptv:movie:<id>`, `iptv:series:<id>`, `iptv:episode:<series>:<id>:<ending>`,
`iptv-library`, `iptv-live-<country>`) are in people's libraries. The unconfigured entry, `https://iptv.streamdl.invalid/manifest.json`,
stands first in `addon_collection` and has `configuration_required`.

Every device downloads the lists for itself, a kind at a time into a new SQLite file that takes the place of the old one when
it is whole: `<filesDir>/iptv/<key>-<kind>-<time>.db`, where the key says nothing of the login. They are renewed when something is asked
after 12 hours (7 days over mobile data), not while a film plays; a list that breaks off, or is empty, leaves the old one.
The first time a page waits up to 10 seconds, then says that they are still being downloaded. The countries and genres are
known only afterwards: the installed manifest is renewed then, with the account's list of addons pulled right before (the
account keeps the last list that is sent; without that pull nothing is sent, and it is tried again later). Which name is a country and which name is the film that is
looked for is decided in `places.rs` and `names.rs`.

### 3.6 Home, Discover, Search

```
request_home(request_id: i64)                             // (without the catalogs hidden in the account) returns at once; rows come as events; the CALLER picks request_id
saved_home() async -> [HomeRow]                           // the rows of the last request_home, no network; [] if never loaded
discover_catalogs() -> [DiscoverCatalog]                   // no network
discover(query: DiscoverQuery) async -> CatalogPage
request_search(request_id: i64, query: String)            // returns at once; rows come as events; the CALLER picks request_id
cancel_search(request_id: i64)
recent_searches() -> [String]                             // at most 20, the newest first; no network
remember_search(query: String); forget_search(query: String?)   // null: all of them

enum PosterShape { Poster, Landscape, Square }
record MetaPreview {
  id, kind, name: String
  poster: String?; poster_shape: PosterShape
  background, logo, description, release_info, imdb_rating: String?
  year: i32?                    // first year of release_info, else of the release date
  genres: [String]
}
record CatalogRow { id: String (list key), title, addon_name, kind: String, items: [MetaPreview], discover: DiscoverQuery? }
record HomeRow { index: i32, row: CatalogRow }            // index: as in HomeRowLoaded
record DiscoverCatalog { addon_url, addon_name, catalog_id, kind, name: String, genres: [String], genre_required: bool }
record DiscoverQuery { addon_url, catalog_id, kind: String, genre: String?, skip: i32 }
record CatalogPage { items: [MetaPreview], has_more: bool, next_skip: i32 }
```

`CatalogRow.title` is ready to show and never a raw catalog id. Home: the catalog's name and the
type in the plural ("Popular Movies", "Featured Series"); a catalog with no name of its own takes
the addon's name ("Public Domain Movies", "YouTube Channels"); the type is left out when the
name already says it or the type is "other" ("Example Torrents"). Search: the type ("Movies",
"Series"), or the catalog's/addon's name for "other". Two rows can have the same title (two
addons with a movie search): the UI then adds `addon_name`.

`DiscoverCatalog.name` is ready to show on a chip and never a raw catalog id either: the
catalog's own name ("Popular"), else the addon's name ("Public Domain Movies"). The type is not
added, the chips sit under the type filter.

`MetaPreview.year` tells titles with the same name apart (four "The Lone Ranger" in a search).

Home is event-based like search (below), so that one slow addon holds back no other row.
`request_home(id)` asks every catalog of the home screen; each one with items comes as one
`HomeRowLoaded`, to be shown sorted by `index` (indexes can have gaps). `HomeFinished` is always
last; its `failed` are the places whose addon could not be asked, where a row of `saved_home` can
stay, while a place with neither a row nor a failure is empty now. A newer `request_home` ends an
older one. What was loaded is saved, sealed with the storage key, for `saved_home`: that gives
the rows of catalogs that are still installed, for this account only. A saved row whose addon
keeps failing is kept for 3 days.

Search is event-based like streams (3.8: pick the id and start collecting first, then
call), so one slow addon holds back no other. `request_search(id, query)` asks every catalog
that supports search (at most 6 at once at one server and 32 in all, each with the 12 s catalog timeout). Each catalog with
results comes as one `SearchRowLoaded` as soon as its addon answers; `index` is its place in
addon order (installed order, then the addon's catalog order), so the UI shows the rows sorted
by `index` and a late row goes in its place instead of moving the others. Catalogs with no
results send nothing. `SearchFinished` is always last, also after `cancel_search(id)`; its
`error` ("Cannot search. Check your connection.") is set only when every catalog that was asked
failed. An empty query finishes at once with no rows.

Search UI (`ui/search`): 250 ms after the last key it cancels the previous request and starts a
new one; the previous rows stay on screen until the new query's first row arrives, with a small
spinner in the search field while addons are still answering. Finished results of the last 20
queries are kept in memory for 5 minutes (`SearchCache`): going back to one shows it at once.

Discover UI: type chips = distinct `kind` of `discover_catalogs()`; catalog chips = catalogs of
that kind; genre chips = `genres` of the chosen catalog. Paging: repeat with `skip = next_skip`
while `has_more`.

### 3.7 Meta

```
meta(kind: String, id: String) async -> MetaDetail          // the first addon's, in addon order, that has it. NotFound, Network
look_ahead(kind: String, id: String) async -> MetaDetail    // the same for a title that may be opened next: nothing is saved, no MetaEarly; ends with its coroutine
saved_meta(kind: String, id: String) async -> MetaDetail?   // as it was when it was opened last (the last 100, sealed); no network

record MetaDetail {
  id, kind, name: String
  poster, background, logo, description, release_info: String?
  year: i32?; runtime, imdb_rating: String?
  genres, cast, directors: [String]
  videos: [Video]               // sorted season, episode; specials (season 0) last
  default_video_id: String?     // movie: the video_id for request_streams; series: null
  in_library: bool
  watched: bool                 // the title as a whole; a movie's "Watched" state
  resume_video_id: String?; resume_position_ms: i64
  trailer_url: String? = null   // a page to open outside the player (YouTube, most often)
  links: [MetaLink] = []        // where the names on the page lead
  imdb_url, share_url: String? = null
}
record MetaLink { category (small letters: "genres", "cast", "directors", "similar", ...), name, url: String }
record Video {
  id, title: String; season, episode: i32?
  released: String? (ISO 8601); overview, thumbnail: String?
  watched: bool; progress: f32
}
```

Every addon that may have a title is asked at once. When a later one in addon order answers first, its details come as
`MetaEarly`, and the ones before it get 1 s more: `meta` then returns the better ones. The app also calls `meta` when a
finger goes down on a poster or the mouse stays on it: the page then joins that request.

`MetaDetail.watched`: the library item of the title has `times_watched > 0` or
`flagged_watched > 0`, i.e. it was marked watched (`mark_watched(id, default_video_id, true)`)
or played to the end. The item is read also when the library does not show it: a movie that was
only marked or played has a hidden item (`in_library` is false, `watched` is true).
`mark_watched(id, default_video_id, false)` sets both counters to 0, also for a movie whose only
video has an id of its own. A movie's "Watched" button reads this field, not `Video.watched`:
a movie's `videos` is usually empty, and marking a movie sets no episode mark then. For a series
the field only says that something of it was watched at some time: the episodes' marks are in
`Video.watched`.

### 3.8 Streams (event-based, per addon, with cancel)

```
request_streams(request_id: i64, kind, meta_id, video_id: String)     // returns at once; the CALLER picks request_id
request_streams_of(request_id: i64, kind, meta_id, video_id: String, addon_urls: [String])   // the same events, of the addons at these addresses alone (StreamGroup.addon_url): those that failed are asked again, no other gets a request
forget_answers()                                                       // every addon is asked again, for everything. Otherwise what it answered is kept as long as it allows (max-age): streams at most 3 minutes, catalogs and details 1 hour
cancel_streams(request_id: i64)
resolve_stream(stream: StreamItem) async -> PlayableStream   // Unsupported, NotFound, Network
torrent_status(stream: StreamItem) -> TorrentStatus?         // None: not a torrent the app fetches now. Cheap
fresh_stream(stream: StreamItem) async -> StreamItem           // "Try again": the stream with the link its addon gives now; never fails (else `stream` itself)
release_stream(url: String, finished: bool)                  // the player is done with resolve_stream's url; for other links nothing happens
stream_key(stream: StreamItem) -> String                     // 32 hex chars; pure, no I/O
remember_stream(stream: StreamItem)                          // the app started playing it
last_stream(meta_id, video_id: String) -> StreamItem?        // the stream last played for this video

enum StreamSource {
  Url { url: String }                                              // direct https: play/download as is
  Torrent { info_hash: String, file_idx: i32?, trackers: [String] } // fetched by the app itself
  External { url: String }                                         // open in browser only
  Unsupported { reason: String }
}
record StreamItem {
  id: String (list key, unique in its request)
  name, description: String?        // from the addon, may contain line breaks
  source: StreamSource
  filename: String?; size_bytes: i64?
  headers: {String: String}
  binge_group: String?
  addon_url, addon_name: String
  kind, meta_id, video_id: String   // the request it answers (needed to re-request an expired link)
  playable: bool; downloadable: bool   // Url, or Torrent when torrents are on; a playlist (.m3u8, .mpd, ...) is not downloadable
  subtitles: [SubtitleTrack]           // files the addon sent with the stream: the player lists them first, downloads save them
}
record StreamGroup { addon_name, addon_url: String, streams: [StreamItem], error: String?, refused: bool, keys: [String] }   // refused: error is a refusal, its configure page can help; keys: stream_key of each of streams, in their order
record PlayableStream { url: String, headers: {String: String} }
record TorrentStatus {
  found: bool             // the list of files is there
  people: i32             // connected
  speed_bps: i64
  loaded: i64             // bytes of this video on the device, checked (0.6.1; so are the next two)
  ahead: i64              // of them, those that follow without a gap on what the player read last
  start: f32              // 0..1: of what the first picture needs, how much has arrived (checked or not); an estimate
  size: i64               // of the whole video; 0: not known yet
}

// Subtitle files from the installed subtitle addons (their `subtitles` resource), in addon order.
// Never fails: what has not answered within 4 s is left out; no subtitle addon -> [].
// Asked when the streams sheet opens; the player waits less than a second more for the answer and
// adds the files later if it has to (`player/AddonSubtitles.kt`).
subtitles(kind, video_id: String) async -> [SubtitleTrack]
record SubtitleTrack {
  id: String (unique in its list)
  lang: String            // as the addon gives it: usually ISO 639-2 ("eng"), sometimes a name
  label: String?
  url: String             // http(s) link to the file (SubRip or WebVTT); may carry a token: never log it.
                          // From saved_subtitles (3.11): the absolute path of the file
  addon_name: String
}
```

Events are not replayed (`SharedFlow`, replay 0) and Rust starts answering before the call
returns, so the order matters: **first** pick the id and start collecting, **then** call.
The simplest shape is one long-lived collector in the ViewModel that filters on a
`currentRequestId` field.

Flow of the Streams sheet: `val id = newRequestId()` (helper in `core/StreamCore.kt`); collect
`events` filtered by `requestId == id`; then `requestStreams(id, kind, metaId, videoId)`;
`StreamsStarted` gives the addon names and addresses, in the order of the installed addons (show them as loading sections; the address tells two addons with one name apart);
each `StreamsLoaded` fills one section; `StreamsFinished` ends loading; closing the sheet calls
`cancelStreams(id)`. **Each stream row has a Play button and a Download (down-arrow) button.**
- Play: a link: `resolveStream(stream)` -> start the player with the URL + headers. A torrent:
  start the player without a URL; it calls `resolveStream`.
- For a torrent `resolveStream` returns once the first bytes of the video are
  there (a few seconds; at most two times a minute without any byte, then `Network` with "Nobody is
  sharing this video right now..."). Meanwhile `torrentStatus(stream)` says how it goes. The URL is
  an address on this device (`http://127.0.0.1:<port>/<secret>/<n>/video.<ext>`), good until
  `releaseStream`. Every call gives a new one: release each. An address that never reached a player
  is released, too.
- Download: `startDownload(stream, metaSnapshot)`; one the app picked: `startBestDownload(streams, metaSnapshot)`.

Stream identity: `streamKey(stream)` is the same for the same stream of the same addon and video
in every request and after a restart (a hash of the addon URL, the video id and what names the
file: the info hash and file index, or the file name and size; never the link, the headers or the
description). The download of a stream row is the `DownloadItem` (or `DownloadBadge`) with the
same `stream_key`: no map kept in memory. Compute it once per stream when a group arrives, off
the main thread, not in composition. It holds no secret and may be stored.

Resume without the sheet: after `resolveStream` succeeded and the player was opened, call
`rememberStream(stream)`. Resume (and "Play" of a video played before) asks
`lastStream(metaId, videoId)`; if it returns a stream with `playable`, pass it to `resolveStream`
and open the player; `null`, not playable, or `resolveStream` fails:
open the streams sheet. The sheet must stay reachable from the detail screen (a remembered `Url`
link can be dead in a way only the player notices). `lastStream` reads memory or a local file,
no network. Kept as one sealed row per profile and video in `streamdl.db` (the newest 500; memory only when
there is no storage key), cleared at logout.

### 3.9 Library, continue watching, progress

```
library() -> [LibraryItem]
continue_watching() -> [LibraryItem]
title_state(meta_id: String) -> TitleState { in_library: bool, item: LibraryItem? }   // one title, without building the lists; item also when it is only in continue_watching()
add_to_library(kind, meta_id: String) async
remove_from_library(meta_id: String) async
dismiss_continue_watching(meta_id: String) async  // Stremio's "Dismiss": position back to 0 (synced), marks stay
report_progress(report: ProgressReport) async        // works offline; STOPPED in the last seconds (30 s, or a tenth) counts as ENDED
resume_position(meta_id, video_id: String) -> i64 ms // 0 = from the start
mark_watched(meta_id, video_id: String, watched: bool) async
mark_videos_watched(meta_id: String, video_ids: [String], watched: bool) async   // a season, all up to one; resume goes on after them
calendar(refresh: bool) async -> [CalendarEpisode]   // a month back to a year ahead, oldest first; Network only if nothing is saved
saved_calendar() async -> [CalendarEpisode]          // its last answer, no network
seen_new_episodes(meta_id: String)                   // LibraryItem.new_episodes back to 0, synced; emits LibraryChanged if it had any

record LibraryItem {
  id (meta id), kind, name: String; poster: String?; poster_shape: PosterShape
  video_id: String?; season, episode: i32?
  position_ms, duration_ms: i64; progress: f32
  last_watched: String? (ISO 8601)
  new_episodes: i32 = 0         // out since the title was watched or looked at last
  times_watched: i32 = 0        // 0: not watched
}
record CalendarEpisode {
  meta_id, kind, name: String (the series); poster: String?; poster_shape: PosterShape
  video_id, title: String; season, episode: i32?; released: String (ISO 8601, UTC)
  thumbnail: String?; watched: bool
}
enum PlaybackEvent { Started, Progress, Paused, Stopped, Ended }
record ProgressReport {
  kind, meta_id, video_id, name: String; poster: String?; season, episode: i32?
  position_ms, duration_ms: i64; event: PlaybackEvent
}
```

Player contract (**platform**): on open call `resumePosition(metaId, videoId)` and seek there;
send `reportProgress` with `STARTED` once playback starts, `PROGRESS` about every 10 s while
playing, `PAUSED` on pause, `STOPPED` when the activity closes before the end, `ENDED` at the
end. The same calls are made for local files (offline): Rust stores the position for the
download too.

`dismiss_continue_watching` is what the Continue watching row's "Remove" menu calls: stremio-core's
`RewindLibraryItem` (the item's `time_offset` goes to 0, which takes it out of the row, and the
change is pushed to the account like any library change) and `DismissNotificationItem`, as
Stremio's own apps do. The title stays in the library and its watched marks stay. Unknown ids
are ignored. Emits `LibraryChanged`.

`calendar(false)` asks the addons when the last answer is older than 3 hours or the library has
other titles than then; watched marks and names always come from the library as it is now. When the
addons cannot be asked it returns what they said last.

### 3.10 Downloads

```
// Each profile sees and removes only its own downloads. There is one file for a video: a profile that asks for one that
// another profile has, in whatever quality, gets that download (finished: at once), and it goes when nobody has it any more.
start_download(stream: StreamItem, meta: MetaSnapshot) async -> String download_id   // Unsupported, Storage, InvalidInput
    // the video is already queued with this same stream, or downloaded: the existing id.
    // queued with ANOTHER stream: InvalidInput (the arrow downloads the stream it is on).
    // a finished file that is only an addon's placeholder clip is not put into the library: the download fails with a "try again" text.
start_best_download(streams: [StreamItem], meta: MetaSnapshot) async -> String download_id
    // a stream the app picked: the first one, then up to four others, one after the other, when it
    // is of no use (a placeholder clip, a dead link, a server that cannot be reached). Same id. All of
    // no use: the download fails, and a retry begins with the first again. A torrent only for a torrent.
downloaded_group(meta_id) -> String?                  // binge_group of the title's newest finished download
pause_download(id) / resume_download(id) / retry_download(id) / cancel_download(id)   // id: String; unknown ids ignored
    // pause, resume and retry are for the transfer, whoever has it; cancel is for this profile only
pause_all_downloads() / resume_all_downloads()        // what this profile has; resume all also retries the failed ones
downloads() -> [DownloadItem]                         // this profile's queue = everything not finished
all_downloads() -> [DownloadItem]                     // that of all profiles: to keep the app awake or stop everything, not to be shown
download_badges(meta_id: String) -> [DownloadBadge]   // for small badges on episode rows
set_stopped_by_system(stopped: bool)                  // the system ended the background work (true), or lets it go on (false)
log_downloads(line: String)                           // one line for the log below, from the platform: no titles, no addresses
download_log() -> String                              // when downloads stopped and went on, and why; for "Copy download log"
has_active_downloads() -> bool                        // of any profile; also true while videos are moved (3.11)
save_subtitles(download_id, language: String) async -> i32   // NotFound, Storage, InvalidInput
    // fetches the files of that language ("en"), or of several ("ro,en"): those that came with the
    // stream first, then the subtitle addons', at most 3 of each, and keeps them in the app's private
    // folder until the download is removed; the number of files there are now. A language with none
    // is looked for once more when the download finishes.

record MetaSnapshot {
  meta_id, kind, name: String; year: i32?
  poster, background, description: String?
  video_id: String; season, episode: i32?
  episode_title, episode_overview, episode_thumbnail: String?
}
enum DownloadState { Queued, Preparing, Downloading, Paused, Failed, Completed }
record DownloadItem {
  id, meta_id, kind, video_id: String
  title: String            // "Show name"
  subtitle: String         // "S01E03 - Episode title" / year / ""
  poster: String?          // local path once saved, else URL
  state: DownloadState
  downloaded_bytes: i64; total_bytes: i64?; progress: f32
  speed_bps: i64; eta_secs: i64?
  error: String?           // failure reason, or what it waits for
  stream_key: String       // = stream_key(stream) of the stream being downloaded
}
record DownloadBadge {
  video_id, download_id: String, state: DownloadState, progress: f32, file_path: String?
  stream_key: String?      // None only for a download an older version finished
}
```

- `downloaded_bytes`, `total_bytes` and `progress` describe the partial file on disk, also right
  after a restart and before the transfer runs again: a paused download shows "1.2 GB of
  1.5 GB" after a force-stop as it did before.
- The download arrow of a **stream row** downloads that exact stream. The arrow of an **episode
  row** picks one itself (smart download); while the video is downloading or
  downloaded it shows that, from `downloadBadges(metaId)`.
- The arrow of a stream row shows the state of the download whose `stream_key` equals
  `streamKey(stream)`; this also holds after the app was restarted.
  Known limit (open): the key of a link stream is built from the addon, the video, the file
  name and the size. Two streams of one addon with the same file name and no size share a key
  and show the same arrow (the same episode file in two packs). Such an addon's
  `bingeGroup` holds the info hash and would tell them apart; adding it changes stored keys.
- **Order**: `downloads()` and `all_downloads()` are in the order in which the queue is worked on. Titles go in the
  order they were asked for (a film is a title of its own); the episodes of one series by season and number, specials last,
  whatever was asked for first. Three files at once and never more than 12 connections together: most for the first,
  a few for the next ones, and what the first cannot use goes on to them (5.3).
- A press on the button of a download, on every screen (`ui/downloads/DownloadPress.kt`): running, preparing or waiting: it is
  paused; paused: it goes on; failed: it is tried again. A long press, or a right click, has "Pause"/"Resume" and
  "Cancel download". A second press counts from what the first one asked for, also before the queue has said so.
- The system stops the background work (`onStopJob`, `onTimeout` of the foreground service): **platform** calls
  `setStoppedBySystem(true)`. Nothing is transferred then, but nothing is paused either: those items are `Queued` with
  "Stopped by the system for now" and go on with `setStoppedBySystem(false)`, when the job runs again or the app is opened.
  Only a stop by the user (Android's own list of running apps) pauses.
- A running item to which nothing has come for some seconds says "Waiting for the network" in `error`; its speed is 0.
- The log is `<data_dir>/downloads.log`, 64 KB at most, and stays on the device. Never in it: titles, file names, addresses, addons.
- `cancelDownload` = remove from the queue and delete the partial file. Finished files are
  deleted with `deleteOffline`.
- Background work (**platform**): after `startDownload`/`resumeDownload`, and at app start if
  `hasActiveDownloads()`, start the user-initiated data transfer job (Android 14+) or the
  foreground service (older). Keep it alive while `hasActiveDownloads()`; drive the progress
  notification from `DownloadsChanged`; stop when it turns false. The service must make sure the
  process-wide `Bridge` exists (`CoreProvider.get`) because the queue resumes in `Bridge::new`.
  On the desktop downloads run in the app's own process: it goes on without a window while there are any (`DownloadWatch.kt`,
  `AppWindow.kt`) and keeps the computer from sleeping (`Awake.kt`).

### 3.11 Offline library (no network needed)

```
offline_library() -> OfflineLibrary
delete_offline(download_ids: [String])        // Storage
delete_offline_title(meta_id: String)         // whole show or movie; Storage
storage_stats() -> StorageStats
set_library_dir(dir: String) async            // finished downloads go there from now on; pass it as library_dir at the next start
refresh_library() async                       // looks at the folders again (also done at start); OfflineLibraryChanged if something is different
move_library() async -> i32                   // moves what is in other folders to the library folder; how many; Storage
stop_moving_library()                         // it ends after the video it is at
saved_subtitles(meta_id, video_id: String) -> [SubtitleTrack]   // saved with the download (3.10); no network

record OfflineLibrary { shows: [OfflineShow], movies: [OfflineMovie] }     // both sorted by name
record OfflineShow {
  meta_id, kind, name: String; year: i32?; poster_path, description: String?
  episode_count: i32; size_bytes: i64; seasons: [OfflineSeason]
}
record OfflineSeason { season: i32, episodes: [OfflineEpisode] }
record OfflineEpisode {
  download_id, video_id: String; season, episode: i32; title: String
  overview, thumbnail_path: String?; file_path: String; size_bytes: i64
  position_ms, duration_ms: i64; watched: bool; completed_at: i64 (unix secs)
}
record OfflineMovie {
  download_id, meta_id, kind, video_id, name: String; year: i32?
  poster_path, description: String?; file_path: String; size_bytes: i64
  position_ms, duration_ms: i64; watched: bool; completed_at: i64
}
record StorageStats { downloads_bytes, free_bytes, total_bytes: i64, downloads_dir: String, elsewhere: i32, moving: bool, others_bytes: i64 }
    // downloads_bytes: what this profile has, finished and partial (.staging included)
    // others_bytes: what only other profiles have; the two together are all of the app's downloads
    // free_bytes: what the app can still write on that volume
    // total_bytes: the volume's real size (statvfs f_blocks * f_frsize); 0 = unknown
    // downloads_dir: the library folder; free and total are those of its volume
    // elsewhere: finished downloads, of all profiles, in another folder; moving: they are being moved now
```

Files on disk, in the library folder (`library_dir`; on Android `Download/StreamDL`, on the desktop `StreamDL` in the
user's Downloads folder, unless the user chose another one):

```
Shows/<Show (Year)>/poster.jpg, .streamdl.json
Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>
Movies/<Movie (Year)>/poster.jpg, .streamdl.json
Movies/<Movie (Year)>/<Movie (Year)>.<ext>
```

`.streamdl.json` (`offline/info.rs`) says what the videos of its folder are, so that a new
installation, or this one after they were moved or renamed, finds them again. It holds names,
descriptions and sizes, never a link. Anybody can write there: it is read as untrusted input.

On the desktop every folder is a plain path. `downloads_dir` is then `data/Downloads`, or `.unfinished/<id>` in the library
folder when that is on another drive (`LibraryFolder.unfinished`): a finished video is only renamed.

`PickedFolders` (implemented by Kotlin on Android) reads and writes in folders the user picked with the system's
picker; `file_path` is then a `content://` address, which the player opens like a path. A finished
download that the library folder cannot take goes to `downloads_dir`. A copy that is being made, or a
rename, is written down in `<data_dir>/copies`: if the app ended before the video was recorded, the
copy is removed at the next start and the renamed file put back. A folder that cannot be read (`list`:
none) is not an empty one: nothing in it is removed.

Storage bar: StreamDL = `downloads_bytes`, Free = `free_bytes`, Other =
`max(0, total_bytes - free_bytes - downloads_bytes)`; with `total_bytes == 0` show the two
figures and no bar. Reload it on `OfflineLibraryChanged` and, while something downloads, on
`DownloadsChanged` (not more than every few seconds: it walks the downloads folder).

Playing a downloaded file: pass `file_path` straight to the player (no bridge call), and report
progress as usual with the entry's `meta_id`/`video_id`.

### 3.12 Settings

```
set_online(online: bool)                      // from ConnectivityManager; the start value is BridgeConfig.online
woke_up()                                     // on screen again after the system may have stopped the app (iOS): torrents connect anew if they have to
network_changed()                             // another network, or another address on it: old connections get 2 s to show that they live
set_metered(metered: bool)                    // the same for "mobile data"; call it before set_online when both change
set_playing(playing: Playing)                 // from the player: Nothing | Film (no finished file is copied) | NeedsAll (downloads wait too: "Goes on after the film")
set_torrent_options(options: TorrentOptions)  // from now on; unfinished downloads follow (5.4)

record TorrentOptions {
  enabled: bool       // the switch in Settings. false: torrents are neither playable nor downloadable
  accepted: bool      // for an app that asks before the first torrent; until then nothing is fetched. This one passes true
  mobile_data: bool   // downloads of torrents may use a metered network
}

```

`TorrentOptions` are kept by Kotlin (`TorrentPrefsStore`, preferences "torrents") and passed again
in `BridgeConfig.torrents` at the next start.

### 3.13 iOS: external transfers

Android and the desktop call none of it (`external_transfers` defaults to false). With `BridgeConfig.external_transfers = true` (iOS) the queue drives
`ExternalEngine` instead: Rust resolves each download (the redirects one hop
at a time with a 1-byte GET, the same-server header rule) and hands the final URL to the app,
which moves the bytes in a background `URLSession`.

```
BridgeConfig.external_transfers: bool          // #[uniffi(default = false)]
CoreEvent::TransferReady { transfer: Transfer } // download transfer.url to transfer.staging_path
CoreEvent::TransferControl { download_id, action: TransferAction }   // Pause (keep resume data) or Cancel
record Transfer { download_id, url, headers: {String: String}, staging_path, expected_size: i64? }
transfer_progress(download_id, bytes_done: i64, bytes_total: i64?)  // ~1/s
transfer_finished(download_id, file_path) -> ()  // NotFound, Storage. The file is at staging_path.
transfer_failed(download_id, http_status: i32?, message)   // 4xx: a fresh link follows; else retried later
active_transfers() -> [Transfer]                 // after a relaunch: what Rust still expects
```

- Resume after a pause emits a new `TransferReady` for the same `download_id`; the newest wins.
- A 4xx on a direct link fails the item, and the queue asks the addon again (as on Android). 5xx and network errors retry the same link
  with a growing pause (5 s to 80 s), then fail after 5 tries without progress.
- The HTTP client's user agent names the system: `Android`, `iOS`, `Windows` or `macOS`.
- Host tests: `external_transfer_end_to_end`,
  `external_transfer_pause_resume_fail_and_cancel`,
  `external_transfer_follows_redirects_and_drops_headers_across_servers`.

## 4. Kotlin seams between ui and platform

The screens see the platform through one interface, `AppPlatform` (`android/shared/.../platform/Platform.kt`), which
`AndroidPlatform`, `IosPlatform` and `DesktopPlatform` implement. Behind it, on Android:

```kotlin
// player/PlayerActivity.kt  [platform]
object PlayerLauncher {
    /** Opens the full-screen player. `url` is an http(s) URL or an absolute file path. */
    fun play(context: Context, request: PlayRequest)

    // "Other streams" on the player's error screen closes the player and sets this; so
    // does a next episode without a stream of the same source (then for that episode):
    val otherStreamsRequest: StateFlow<PlayRequest?>    // ui (DetailScreen): open the streams sheet for it, then
    fun otherStreamsShown()                             //   call this
}
data class PlayRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val title: String,              // "Show name" / "Movie name"
    val subtitle: String? = null,   // "S01E03 - Episode title"
    val kind: String, val metaId: String, val videoId: String,
    val poster: String? = null, val season: Int? = null, val episode: Int? = null,
    // The stream `url` was resolved from (null for a downloaded file). The player calls
    // `remember_stream` with it once the file is loaded (the ui no longer does), and "Try again"
    // on its error screen resolves it anew. Kept in the process, not in the intent.
    val stream: StreamItem? = null,
    // One click on "Continue watching" on a computer: a stream that does not start leads to
    // the title's page with its streams (otherStreamsRequest) instead of the error screen.
    val orStreams: Boolean = false,
)
// The player itself (Media3 ExoPlayer, Media3's PlayerView and controller) needs nothing more
// from the ui: it reads the saved position (`resume_position`), asks for the subtitle addons'
// files (`subtitles(kind, videoId)`), reports progress (`report_progress`: STARTED at the first
// "ready", PROGRESS about every 10 s while playing, PAUSED, STOPPED, ENDED) and keeps its own
// settings (subtitle size and background, last subtitle language) in the app's preferences.
// `headers` are sent with the requests for the video, never with those for subtitle files.

// live/Listening.kt  [platform: AppPlatform.listening; null = everything opens in the player]
interface Listening {                                   // radio, music, podcasts: goes on when the app is left
    val state: StateFlow<ListenState?>                  // what plays, its song, position, error; null = nothing
    val screenRequest: StateFlow<Boolean>               // ui (ListenBar): open the full screen, then
    fun screenShown()                                   //   call this
    fun play(request: PlayRequest); fun pause(); fun resume(); fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float); fun retry(); fun stop()
}

// work/DownloadWork.kt  [platform]
object DownloadWork {
    /** Makes sure background downloading is running (job on API 34+, else foreground service). Idempotent. */
    fun ensureRunning(context: Context)

    // A tap on a download notification (progress or "finished") opens the Downloads tab:
    const val EXTRA_OPEN_DOWNLOADS: String              // boolean extra on MainActivity's intent
    fun onActivityIntent(intent: Intent?)               // MainActivity: onCreate (new activity) and onNewIntent
    val openDownloadsRequest: StateFlow<Boolean>        // ui (AppRoot): true -> go to the Downloads tab, then
    fun downloadsShown()                                //   call this
}

// data/SecureStore.kt  [platform]
object SecureStore {
    fun storageKey(context: Context): ByteArray?        // 32 random bytes, made once, Keystore-wrapped; null = Keystore failed
}

// data/Connectivity.kt  [platform]
object Connectivity {
    fun isOnline(context: Context): Boolean             // used at start-up: offline -> open on Downloads
    fun observe(context: Context): Flow<Boolean>
    fun isMetered(context: Context): Boolean            // mobile data or a hotspot
    fun observeState(context: Context): Flow<State>     // online and metered together (AppStartup -> set_metered, set_online)
}
```

The screens call `AppPlatform.ensureDownloadsRunning()` (Android: `DownloadWork.ensureRunning`) right after a successful
`startDownload`/`resumeDownload`/`resumeAllDownloads`.

On the desktop: `player/DesktopPlayer.kt` with `Mpv.kt` plays (the same rules for progress, position and headers, in the
shared `PlaybackSession`), `StorageKey.kt` has the key, `Network.kt` the connectivity. It has no `Listening`, and no network
counts as metered.

## 5. Rust-internal seams

### 5.1 Shared context (`rust/bridge/src/ctx.rs`)

```rust
pub fn runtime() -> &'static tokio::runtime::Runtime;
pub async fn on_runtime<T, F>(fut: F) -> CoreResult<T>;      // spawn on the runtime + await
pub struct Ctx {
    pub config: BridgeConfig,
    pub data_dir: PathBuf, pub cache_dir: PathBuf, pub downloads_dir: PathBuf,
    pub http: reqwest::Client,            // follows redirects; for APIs, addons, posters
}
impl Ctx {
    pub fn emit(&self, event: CoreEvent);
    pub fn is_online(&self) -> bool;              // BridgeConfig.online at start, then set_online
    pub fn storage_key(&self) -> Option<[u8; 32]>;      // never log / persist; use seal/open
    pub fn seal(&self, plain: &[u8]) -> Option<Vec<u8>>;   // None: no key -> do not write the secret
    pub fn open(&self, sealed: &[u8]) -> Option<Vec<u8>>;  // None: no key, not sealed, or does not open
}
pub const SEAL_MAGIC: &[u8] = b"SDL1";
pub fn is_sealed(data: &[u8]) -> bool;            // starts with SEAL_MAGIC (plain JSON never does)
```

Sealed format 1: `"SDL1" || nonce (12 random bytes) || ChaCha20-Poly1305(key = storage_key,
aad = "SDL1") ciphertext + 16-byte tag`. Crate `ring` 0.17 (in
`rust/bridge/Cargo.toml`). Binary: a file is written as these bytes, a SQLite column is a BLOB
(or base64 in a TEXT column). The rules for a missing key and for data that does not open are in
3.1. Who seals what: **stremio** every file of `stremio/env.rs` storage; **downloads** the
`stream` column of unfinished rows and the last-stream rows.

### 5.2 Module surfaces

`lib.rs` constructs, in this order: `Ctx::new`, `Stremio::new(ctx)`, `Offline::open(ctx)`,
`Downloads::new(ctx, stremio, offline)`. Constructors run on a non-runtime thread (they may use
`runtime().block_on`), need no network, and are called once per process.

- **stremio** (`stremio/mod.rs`, `pub struct Stremio`): `login`, `logout`, `user`, `sync`,
  `profiles`, `refresh_profiles`, `switch_profile`, `profile_limit`, `save_profile`, `delete_profile`, `pin_needed`, `on_change`, `addons`, `install_addon`, `replace_addon`, `arrange_addons`, `remove_addon`, `check_addon`, `addon_collection`, `configure_iptv`, `iptv_login`, `iptv_state`, `refresh_iptv`, `home`, `discover_catalogs`, `discover`,
  `request_search(request_id, ..)`, `cancel_search`,
  `meta`, `request_streams(request_id, ..)`, `cancel_streams`, `library`, `continue_watching`,
  `add_to_library`, `remove_from_library`, `report_progress`, `resume_position`, `mark_watched`,
  and the seam for downloads:
  ```rust
  /// A stream's link expired: ask `old.addon_url` again for (old.kind, old.video_id) and return
  /// the matching stream (same binge_group + filename, else same info hash, else same
  /// name + description). NotFound if it is no longer offered. With several profiles its addon
  /// need not be installed in the open one.
  pub async fn refetch_stream(&self, old: &StreamItem) -> CoreResult<StreamItem>;
  ```
- **downloads** (`downloads/mod.rs`, `pub struct Downloads`): `start`, `pause`, `resume`,
  `retry`, `cancel`, `pause_all`, `resume_all`, `list`, `badges`, `has_active`,
  `online_changed`, `resolve_stream`.
- **offline** (`offline/mod.rs`, `pub struct Offline`): `open`, `library`, `delete`,
  `delete_title`, `storage_stats`, `record_progress`, `resume_position`, `remember_stream`,
  `last_stream` (sealed rows in `streamdl.db`, table `last_streams`).
- `crate::types::stream_key(&StreamItem) -> String` (shared, in `types.rs`): the one recipe for
  `Bridge.stream_key`, `DownloadItem.stream_key` and `DownloadBadge.stream_key`. Finished rows
  have no stream any more: the key is in its own column (written when a download is queued,
  when its stream changes, and at start for a row an older version queued) and fills
  `DownloadBadge.stream_key`.
- `fastdl::platform::total_space(dir) -> Option<u64>` next to `free_space` (unix: statvfs,
  Windows: `GetDiskFreeSpaceExW`).

Exact signatures and behaviour notes are in the doc comments of those three files (the stubs).

### 5.3 downloads <-> fastdl

```rust
// rust/fastdl/src/torrent.rs: what names a torrent
pub struct TorrentRequest { pub info_hash: String, pub file_idx: Option<u32>, pub filename_hint: Option<String>, pub trackers: Vec<String> }
pub fn magnet_link(req: &TorrentRequest) -> String;
pub fn parse_magnet(link: &str) -> Option<TorrentRequest>;
```

- Download path: `Router` (5.4) gives a stream's http(s) URL to `Manager::add(&[link], out_dir)`
  (plain direct link; redirects followed) and `magnet_link(&req)` to the torrent engine. The app's
  build of fastdl refuses a magnet link.
- Expired direct links (an addon's https URL that now answers 4xx): when a `Url` item ends as Failed in the Manager, call
  `Stremio::refetch_stream` once, remove the old Manager item and add the fresh URL; if that
  fails too, the download is `Failed`.
- Order: the queue tells its engine the order of the items (`Engine::set_order`); `Mode::InOrder` of the
  Manager shares files and connections accordingly (`docs/FASTDL_API.md` 2). The torrent engine takes them in
  that order, without shares. On iOS the order is the order in which transfers are handed over, and their priority;
  the system decides about connections.
- File names: fastdl names the file itself, so the downloads module lets it download into a
  staging folder `<downloads_dir>/.staging/<download id>/` and moves the finished file into
  the layout of 3.11 (`Offline::put_finished`: renamed, or copied where that is not possible).

### 5.4 The built-in torrent engine (`rust/bridge/src/torrents`)

It is used when `Ctx::torrents_on()` (on and accepted).

- **Open torrents** (`mod.rs`): one per info hash, opened for its first user (a watch or a download)
  and closed after the last one: right away after a download, 30 s after watching. Closed: nothing is
  received or sent. The library's session starts with the first torrent and stops 5 min after the
  last. No port is opened, there is no UPnP and no local discovery; peers come from the torrent's
  trackers (six public ones when the addon names none) and the DHT. At most 60 people (40 on a
  metered network); at most 200 KB/s are sent, 30 KB/s on a metered network.
- **Watching** (`watch.rs`, `server.rs`): a small HTTP server on 127.0.0.1 with a secret in the path.
  It answers ranges. No byte for 60 s: 503, or the end of the connection in the middle of an answer
  (the player asks again from there, and that request gets 10 s). A player that has not read for
  5 min (paused) lets the torrent be closed; its next request opens it again.
- **Downloading** (`engine.rs`): `TorrentEngine` is an `Engine` of the queue. `Router`
  (`downloads/engine.rs`) sends magnet links to it, ids from `FIRST_ID` on, everything else to
  fastdl, or on iOS to the app's own transfers. Three at once. No byte for 10 min: failed. Torrents turned off in Settings: unfinished ones
  fail with "Torrents are off" and go on by themselves when they are on again; a paused one stays
  paused.
- **Files** (`store.rs`): `<downloads_dir>/.torrents/<info hash>/`. A finished file is moved to the
  staging folder and goes on like any other download. What was only watched is deleted when the
  video was watched to its end (`release_stream(url, finished = true)`), else after 24 h, and at most
  4 GB of it stay. It counts in `StorageStats.downloads_bytes`. 300 MB of the disk always stay free.
- **After the system had stopped the app** (iOS; `Torrents::wake_up`, from `woke_up()`): when nothing was looked at for
  20 s, or the server's port is gone, the library is started anew and the port, the same one, is opened again. The player asks
  again from where it was, and a download begins again with what it has.
- **Which file** (`pick.rs`): the addon's file index, else its file name, else season and episode,
  else the largest video.
- Never logged: names, info hashes, addresses. `librqbit`'s own log lines are switched off.
- Tests: `cargo test -p bridge --lib torrents` (with made-up seeders);
  `a_real_film --ignored` watches a freely licensed film from the internet.
