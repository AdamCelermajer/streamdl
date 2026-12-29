//! Every record, enum, error and event that crosses the
//! Rust <-> Kotlin boundary (docs/CONTRACT.md).
//!
//! Conventions:
//! - `kind` is the Stremio content type: "movie", "series", "channel", "tv", ...
//! - Sizes are bytes, times are milliseconds, `progress` is 0.0 ..= 1.0.
//! - Signed integers on purpose (Kotlin `Int`/`Long` instead of `UInt`/`ULong`).
//! - Paths ending in `_path` are absolute local files; other images are http(s) URLs.

use std::collections::HashMap;

// ------------------------------------------------------------------------------------------
// Init
// ------------------------------------------------------------------------------------------

/// Everything the app passes in once, when it creates the `Bridge`.
#[derive(Clone, uniffi::Record)]
pub struct BridgeConfig {
    /// App-private folder (`Context.filesDir`): Stremio storage files and the SQLite database.
    pub data_dir: String,
    /// Cache folder (`Context.cacheDir`).
    pub cache_dir: String,
    /// The app's own downloads folder: `<Context.getExternalFilesDir(null)>/Downloads`.
    /// Unfinished downloads are here, and finished ones when `library_dir` cannot take them.
    pub downloads_dir: String,
    /// e.g. "0.1.0".
    pub app_version: String,
    /// e.g. "Pixel 9" (shown by Stremio in the account's device list / user agent).
    pub device_name: String,
    /// Connectivity when the bridge is created (`Connectivity.isOnline`), so that the restored
    /// download queue does not start against a dead network. `set_online` updates it later.
    pub online: bool,
    /// The app's data key for secrets at rest: exactly 32 random bytes, made once by Kotlin's
    /// `SecureStore.storageKey` and kept wrapped by an Android Keystore key. Rust keeps it in
    /// memory only and uses it through `Ctx::seal`/`Ctx::open`. None (the Keystore failed) or
    /// another length: nothing secret is written to disk in this run (see `Ctx::seal`).
    pub storage_key: Option<Vec<u8>>,
    /// iOS: true. Downloads are resolved in Rust (redirects, headers) and then handed to
    /// the app (`CoreEvent::TransferReady`), which moves the bytes in a background URLSession
    /// and reports back (`Bridge.transfer_progress`, `transfer_finished`, `transfer_failed`).
    /// Android: false (fastdl downloads in this process).
    #[uniffi(default = false)]
    pub external_transfers: bool,
    /// What Settings say about torrents. None: torrents are not supported.
    #[uniffi(default = None)]
    pub torrents: Option<TorrentOptions>,
    /// The network is a metered one (mobile data) when the bridge is created. `set_metered`
    /// updates it later.
    #[uniffi(default = false)]
    pub metered: bool,
    /// Where finished downloads go: a plain path, or a folder the user picked (`content://...`,
    /// see `PickedFolders`). None: `downloads_dir`.
    #[uniffi(default = None)]
    pub library_dir: Option<String>,
    /// The folders it was before: finished downloads that are still there are in the library too.
    #[uniffi(default = [])]
    pub library_roots: Vec<String>,
}

/// How the app gets the streams that are plain torrents (`StreamSource::Torrent`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TorrentOptions {
    /// Torrents are played and downloaded, directly from the people who share them.
    pub enabled: bool,
    /// For an app that asks before the first torrent (others can see the device's internet
    /// address): false until the user agreed, and nothing is fetched. This app does not ask.
    pub accepted: bool,
    /// Downloads also run on mobile data. False: they wait for Wi-Fi.
    pub mobile_data: bool,
}

/// How fetching a torrent goes, for the player
/// (`Bridge.torrent_status`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TorrentStatus {
    /// The torrent's list of files is there (before that, people who share it are looked for).
    pub found: bool,
    /// People we are connected to.
    pub people: i32,
    /// Bytes per second received now.
    pub speed_bps: i64,
    /// Bytes of this video that are on the device and checked.
    pub loaded: i64,
    /// Those of them that follow without a gap on what the player has read last.
    pub ahead: i64,
    /// How much of what the player needs for its first picture has arrived, 0 to 1. An estimate;
    /// it also counts what is not checked yet.
    pub start: f32,
    /// Bytes of the whole video. 0: not known yet.
    pub size: i64,
}

// No derive(Debug): the key must not end up in a log line by accident.
impl std::fmt::Debug for BridgeConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("BridgeConfig")
            .field("data_dir", &self.data_dir)
            .field("cache_dir", &self.cache_dir)
            .field("downloads_dir", &self.downloads_dir)
            .field("app_version", &self.app_version)
            .field("device_name", &self.device_name)
            .field("online", &self.online)
            .field("storage_key", &self.storage_key.as_ref().map(|_| "<set>"))
            .field("external_transfers", &self.external_transfers)
            .field("torrents", &self.torrents)
            .field("metered", &self.metered)
            .field("library_dir", &self.library_dir)
            .field("library_roots", &self.library_roots)
            .finish()
    }
}

// ------------------------------------------------------------------------------------------
// Errors
// ------------------------------------------------------------------------------------------

/// The one error type of the API. `reason` is a short text that can be shown to the user; it
/// never contains a secret (API key, password, auth token, signed URL).
#[derive(Debug, Clone, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    /// No connection, timeout, or a server answered with an error.
    #[error("{reason}")]
    Network { reason: String },
    /// Wrong email/password, session expired, or the call needs a logged-in user.
    #[error("{reason}")]
    Auth { reason: String },
    /// The addon, title, video, download or file does not exist (any more).
    #[error("{reason}")]
    NotFound { reason: String },
    /// Bad input from the user: not an addon URL, invalid manifest, empty field...
    #[error("{reason}")]
    InvalidInput { reason: String },
    /// Disk full, file error, database error.
    #[error("{reason}")]
    Storage { reason: String },
    /// The app cannot do this: a torrent while torrents are off, an external/YouTube stream...
    #[error("{reason}")]
    Unsupported { reason: String },
    /// A bug or an unexpected state.
    #[error("{reason}")]
    Internal { reason: String },
    /// `switch_profile`: the PIN is missing or wrong.
    #[error("{reason}")]
    WrongPin { reason: String },
    /// `switch_profile`: the account's plan does not have this profile (any more).
    #[error("{reason}")]
    Locked { reason: String },
}

impl CoreError {
    pub fn network(m: impl Into<String>) -> Self {
        CoreError::Network { reason: m.into() }
    }
    pub fn auth(m: impl Into<String>) -> Self {
        CoreError::Auth { reason: m.into() }
    }
    pub fn not_found(m: impl Into<String>) -> Self {
        CoreError::NotFound { reason: m.into() }
    }
    pub fn invalid(m: impl Into<String>) -> Self {
        CoreError::InvalidInput { reason: m.into() }
    }
    pub fn storage(m: impl Into<String>) -> Self {
        CoreError::Storage { reason: m.into() }
    }
    pub fn unsupported(m: impl Into<String>) -> Self {
        CoreError::Unsupported { reason: m.into() }
    }
    pub fn internal(m: impl Into<String>) -> Self {
        CoreError::Internal { reason: m.into() }
    }
}

pub type CoreResult<T> = Result<T, CoreError>;

// ------------------------------------------------------------------------------------------
// Events (Rust -> Kotlin)
// ------------------------------------------------------------------------------------------

/// Pushed to the app through `EventListener.on_event`, from a Rust runtime thread (never the
/// main thread). The listener must return quickly and must not call back into the bridge
/// synchronously: hand the event to a Flow/Channel.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum CoreEvent {
    /// Answer to `Bridge.hello` (start-up self-test of the callback path).
    Hello { message: String },
    /// Logged in, logged out, or the session was dropped by the server.
    AccountChanged { user: Option<User> },
    /// The installed addons changed (install, remove, sync): reload `addons()`, home, discover.
    AddonsChanged,
    /// Library or continue-watching changed (sync, progress, add, remove).
    LibraryChanged,
    /// While `meta` waits for a better answer (it takes no more than a second): the details another
    /// addon gave, to be shown until it returns. `kind`, `id`: what `meta` was asked for.
    MetaEarly { kind: String, id: String, meta: MetaDetail },
    /// First event of a `request_streams`: the addons that are being asked, in display order.
    /// `addon_urls`: the addresses of the same addons, in the same order. Two of them can have the
    /// same name; `StreamGroup::addon_url` says whose answer a group is.
    StreamsStarted { request_id: i64, addon_names: Vec<String>, addon_urls: Vec<String> },
    /// One addon answered (with streams, with none, or with `error` set).
    StreamsLoaded { request_id: i64, group: StreamGroup },
    /// Every addon answered or timed out, or the request was cancelled. Always the last event.
    StreamsFinished { request_id: i64 },
    /// A row of a `request_search`: one catalog that has results, sent as soon as its addon
    /// answers. `index` is the row's place in addon order (installed order, then the addon's
    /// catalog order): show the rows sorted by it, not in arrival order. Indexes can have gaps
    /// (catalogs with no results).
    SearchRowLoaded { request_id: i64, index: i32, row: CatalogRow },
    /// Every catalog of a `request_search` answered or timed out, or the request was
    /// cancelled. Always the last event. `error` ("Cannot search. Check your connection.") only
    /// when every addon that was asked failed; then no row came.
    SearchFinished { request_id: i64, error: Option<String> },
    /// The download queue changed: the full queue, same as `downloads()`. Sent on every state
    /// change and at most about twice a second while bytes are flowing.
    DownloadsChanged { items: Vec<DownloadItem> },
    /// A download finished or downloaded files were deleted: reload `offline_library()`,
    /// `storage_stats()` and `download_badges()`.
    OfflineLibraryChanged,
    /// External transfers only (`BridgeConfig.external_transfers`): download `transfer.url` to
    /// `transfer.staging_path`. Sent again for the same `download_id` with a fresh link
    /// (expired, resumed); the newest one wins.
    TransferReady { transfer: Transfer },
    /// External transfers only: stop the transfer of `download_id` (Pause: keep the resume
    /// data; Cancel: drop it and the partial file).
    TransferControl { download_id: String, action: TransferAction },
    /// A row of a `request_home`: one catalog with items, sent as soon as its addon answers.
    /// `index` is the row's place on the home screen (as `HomeRow.index`): show the rows sorted
    /// by it, not in arrival order. Indexes can have gaps (empty and failed catalogs).
    HomeRowLoaded { request_id: i64, index: i32, row: CatalogRow },
    /// Every catalog of a `request_home` answered or timed out, or a newer `request_home` took
    /// its place. Always the last event. `failed`: the places whose addon could not be asked
    /// (a row of `saved_home` can stay there; a place with neither a row nor a failure is empty
    /// now). `error` only when every addon that was asked failed; then no row came.
    HomeFinished { request_id: i64, failed: Vec<i32>, error: Option<String> },
    /// The list of profiles changed, another one is open, or the PIN of the open one is not needed
    /// any more: ask `profiles()` and `pin_needed()` again. When another one was opened,
    /// `AccountChanged`, `AddonsChanged` and `LibraryChanged` come too.
    ProfilesChanged,
    /// The lists of an IPTV subscription are being downloaded (about once a second), or are there: ask `iptv_state` again.
    IptvChanged,
}

/// A download the app moves itself (external transfers).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Transfer {
    pub download_id: String,
    /// The final URL (redirects already followed). Signed: never log it.
    pub url: String,
    /// Request headers for exactly this URL (empty when they must not go to its server).
    pub headers: HashMap<String, String>,
    /// Where the finished file goes (a file in the download's staging folder).
    pub staging_path: String,
    pub expected_size: Option<i64>,
}

/// What plays in the app now (`Bridge.set_playing`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Playing {
    Nothing,
    /// A film: no finished file is copied meanwhile.
    Film,
    /// A film that needs the whole line: the downloads wait too.
    NeedsAll,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TransferAction {
    Pause,
    Cancel,
}


// ------------------------------------------------------------------------------------------
// Account, addons
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct User {
    pub id: String,
    pub email: String,
    pub avatar: Option<String>,
}

/// A profile of the signed-in account (`Bridge.profiles`). Its `id` is that of `User`.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct Profile {
    pub id: String,
    pub name: String,
    /// A web address of its picture.
    pub picture: Option<String>,
    /// The number of one of Stremio's own pictures, when it has one of those.
    pub avatar: Option<i32>,
    /// The account itself: the profile that cannot be deleted.
    pub main: bool,
    pub needs_pin: bool,
    /// False: its addons cannot be installed, removed, configured or put in another order.
    pub manages_addons: bool,
    /// Not in the account's plan (any more): it cannot be opened.
    pub locked: bool,
    /// This one is open now.
    pub open: bool,
}

/// What `Bridge.save_profile` makes of a profile.
#[derive(Clone, uniffi::Record)]
pub struct ProfileDraft {
    pub name: String,
    /// One of Stremio's own pictures (0 to 11). None: its picture stays as it is.
    pub avatar: Option<i32>,
    /// Four digits. Empty: it has none (any more). None: it stays as it is.
    pub pin: Option<String>,
    /// Not for the main one, which always may.
    pub manages_addons: bool,
    /// Only for a new one: it begins with the main one's addons, not with those every account has.
    pub copy_addons: bool,
}

/// (A name is nobody's business in a log.)
impl std::fmt::Debug for Profile {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Profile").field("main", &self.main).field("open", &self.open).finish_non_exhaustive()
    }
}

/// Signing in on Stremio's own page (`start_browser_login`). Whoever has the code while it is in
/// use can get the sign-in: not for logs.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct BrowserLogin {
    /// For `finish_browser_login`.
    pub code: String,
    /// Signing in with Facebook, Apple, or email and password.
    pub login_page: String,
    /// Making an account; signs in with it too.
    pub register_page: String,
}

impl std::fmt::Debug for BrowserLogin {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("BrowserLogin").finish_non_exhaustive()
    }
}

#[derive(Clone, PartialEq, uniffi::Record)]
pub struct Addon {
    /// Manifest id, e.g. "com.linvo.cinemeta".
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: Option<String>,
    pub logo: Option<String>,
    /// The manifest URL: the addon's identity for `remove_addon` (unique among installed addons).
    pub transport_url: String,
    /// Content types it serves ("movie", "series", ...).
    pub types: Vec<String>,
    /// Resources it serves ("catalog", "meta", "stream", "subtitles", ...).
    pub resources: Vec<String>,
    /// An official Stremio addon.
    pub official: bool,
    /// Cannot be removed.
    pub protected: bool,
    /// The host of `transport_url` ("example.com", "192.168.1.5:7000"): the only part of the
    /// address that may be shown.
    #[uniffi(default = "")]
    pub host: String,
    /// The page where the user sets it up, for the browser. None: it cannot be configured. Holds
    /// the settings (keys) of a configured addon: never shown, never logged.
    #[uniffi(default = None)]
    pub configure_url: Option<String>,
    /// It cannot be installed from this address: only from its configure page.
    #[uniffi(default = false)]
    pub configuration_required: bool,
    /// Its manifest says it has content for adults.
    #[uniffi(default = false)]
    pub adult: bool,
    /// The app itself is its server (`configure_iptv`): it is set up in the app, not on a page. `host` is the
    /// subscription's.
    #[uniffi(default = false)]
    pub iptv: bool,
}

/// The login of an IPTV subscription ("Xtream codes").
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct IptvLogin {
    /// "http://provider.example:8080". The whole link of a playlist will do: then `user` and `password` can be empty.
    pub server: String,
    pub user: String,
    pub password: String,
    /// The categories for adults are shown too.
    #[uniffi(default = false)]
    pub adult: bool,
}

impl std::fmt::Debug for IptvLogin {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("IptvLogin").finish_non_exhaustive()
    }
}

/// How it stands with an IPTV subscription on this device.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct IptvState {
    /// Of its server.
    pub host: String,
    pub user: String,
    /// How many there are; of a list that is downloaded for the first time, so far.
    pub channels: u32,
    pub movies: u32,
    pub series: u32,
    pub loading: bool,
    /// When the lists were downloaded. None: they were not yet.
    pub updated_ms: Option<i64>,
    /// When the subscription ends, if the server says it.
    pub ends_ms: Option<i64>,
    /// Why the last download failed, as a sentence.
    pub problem: Option<String>,
}

impl std::fmt::Debug for IptvState {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("IptvState").field("loading", &self.loading).finish_non_exhaustive()
    }
}

// No derive(Debug) on Addon and AppLink: an addon's address can hold the user's keys.
impl std::fmt::Debug for Addon {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Addon")
            .field("id", &self.id)
            .field("name", &self.name)
            .field("version", &self.version)
            .field("host", &self.host)
            .field("official", &self.official)
            .field("protected", &self.protected)
            .finish_non_exhaustive()
    }
}

/// What `check_addon` found at an address. Nothing was installed.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AddonOffer {
    /// `addon.transport_url` is what to give to `install_addon` / `replace_addon`.
    pub addon: Addon,
    pub state: AddonOfferState,
    /// Installed addons with the same manifest id at another address: the same addon with other
    /// settings, which this one can replace (`replace_addon`) or join (`install_addon`: Stremio
    /// allows both). Never protected ones. The id is the addon's own word: another host in a copy
    /// can be another maker's addon.
    pub copies: Vec<Addon>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AddonOfferState {
    /// No addon is installed from this address.
    New,
    /// Installed as it is.
    Installed,
    /// Installed, and the addon has changed since (a new version): installing it updates it.
    Changed,
}

/// Where a `stremio://` link leads (`Bridge.parse_link`). Ids and addresses are as the link says:
/// anybody can write a link.
#[derive(Clone, PartialEq, uniffi::Enum)]
pub enum AppLink {
    /// An addon. `url` is for `check_addon` (never shown, never logged), `host` can be shown.
    Addon { url: String, host: String },
    /// The page of a title, and of one of its videos if the link names one.
    Title { kind: String, meta_id: String, video_id: Option<String> },
    /// Empty `query`: just the search page.
    Search { query: String },
    /// A catalog in Discover; all None: just the page. `addon_url` as in `DiscoverCatalog`.
    Discover { addon_url: Option<String>, kind: Option<String>, catalog_id: Option<String>, genre: Option<String> },
    Library,
    /// The list of addons.
    Addons,
    Settings,
    Home,
    /// Nothing that StreamDL can open; `reason` can be shown.
    Unsupported { reason: String },
}

impl std::fmt::Debug for AppLink {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            AppLink::Addon { host, .. } => write!(f, "Addon({host})"),
            AppLink::Title { kind, meta_id, video_id } => write!(f, "Title({kind}, {meta_id}, {video_id:?})"),
            AppLink::Search { query } => write!(f, "Search({query})"),
            AppLink::Discover { kind, catalog_id, genre, .. } => write!(f, "Discover({kind:?}, {catalog_id:?}, {genre:?})"),
            AppLink::Library => f.write_str("Library"),
            AppLink::Addons => f.write_str("Addons"),
            AppLink::Settings => f.write_str("Settings"),
            AppLink::Home => f.write_str("Home"),
            AppLink::Unsupported { reason } => write!(f, "Unsupported({reason})"),
        }
    }
}

// ------------------------------------------------------------------------------------------
// Catalogs (home, discover, search)
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
pub enum PosterShape {
    /// 2:3 (default).
    Poster,
    /// 16:9.
    Landscape,
    /// 1:1.
    Square,
}

/// A title in a list.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct MetaPreview {
    pub id: String,
    pub kind: String,
    pub name: String,
    pub poster: Option<String>,
    pub poster_shape: PosterShape,
    pub background: Option<String>,
    pub logo: Option<String>,
    pub description: Option<String>,
    /// As the addon gives it: "2019", "2011-2019", "2021-".
    pub release_info: Option<String>,
    /// First year of `release_info` (else of the release date): tells titles with the same
    /// name apart. None when the addon gives neither.
    pub year: Option<i32>,
    pub imdb_rating: Option<String>,
    pub genres: Vec<String>,
}

/// One horizontal row of the home screen or of the search results.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct CatalogRow {
    /// Stable and unique among the rows of one answer (list key).
    pub id: String,
    /// Ready to show, never a raw catalog id. Home: the catalog's name and the type in the
    /// plural ("Popular Movies", "Featured Series"); a catalog with no name of its own takes the
    /// addon's name ("Public Domain Movies", "YouTube Channels"). Search: the type ("Movies",
    /// "Series"); the UI adds `addon_name` when two rows have the same title.
    pub title: String,
    pub addon_name: String,
    pub kind: String,
    pub items: Vec<MetaPreview>,
    /// Set when the row can be opened in Discover ("See all").
    pub discover: Option<DiscoverQuery>,
}

/// A row of the home screen and its place on it (`Bridge.saved_home`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct HomeRow {
    /// The same numbering as `HomeRowLoaded.index`.
    pub index: i32,
    pub row: CatalogRow,
}

/// A catalog the user can pick in Discover, from the installed addons' manifests.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DiscoverCatalog {
    pub addon_url: String,
    pub addon_name: String,
    pub catalog_id: String,
    pub kind: String,
    /// Ready to show on a chip, never a raw catalog id: the catalog's own name ("Popular"); a
    /// catalog with no name takes the addon's name ("Public Domain Movies"), as
    /// `CatalogRow.title` does. The type is not added: the chips sit under a type filter.
    pub name: String,
    /// The genre filter's choices (empty: no genre filter).
    pub genres: Vec<String>,
    /// The catalog needs a genre: `DiscoverQuery.genre` must be set.
    pub genre_required: bool,
}

#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct DiscoverQuery {
    pub addon_url: String,
    pub catalog_id: String,
    pub kind: String,
    pub genre: Option<String>,
    /// Items to skip: 0 for the first page, then `CatalogPage.next_skip`.
    pub skip: i32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CatalogPage {
    pub items: Vec<MetaPreview>,
    pub has_more: bool,
    pub next_skip: i32,
}

// ------------------------------------------------------------------------------------------
// Meta details
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MetaDetail {
    pub id: String,
    pub kind: String,
    pub name: String,
    pub poster: Option<String>,
    pub background: Option<String>,
    pub logo: Option<String>,
    pub description: Option<String>,
    pub release_info: Option<String>,
    /// First year of `release_info`/`released`, for folder names: "Show (2019)".
    pub year: Option<i32>,
    /// As the addon gives it: "58 min".
    pub runtime: Option<String>,
    pub imdb_rating: Option<String>,
    pub genres: Vec<String>,
    pub cast: Vec<String>,
    pub directors: Vec<String>,
    /// Episodes of a series, sorted by season then episode (specials = season 0, last). For a
    /// movie: empty, or one entry.
    pub videos: Vec<Video>,
    /// What to pass as `video_id` to `request_streams` for a title with no episode list
    /// (a movie: usually the same as `id`). None for a series.
    pub default_video_id: Option<String>,
    pub in_library: bool,
    /// The title as a whole counts as watched: its library item was marked watched or played to
    /// the end (`times_watched > 0` or `flagged_watched > 0`). Read from the item also when the
    /// library does not show it (`in_library` false: a title that was only played or marked).
    /// This is the "Watched" state of a title with no episode list (a movie), and what
    /// `mark_watched(id, id, ..)` changes. For a series it only says that something of it was
    /// watched: the episodes' marks are in `Video.watched`.
    pub watched: bool,
    /// Where "Resume" continues: the video last watched, and its position.
    pub resume_video_id: Option<String>,
    pub resume_position_ms: i64,
    /// The trailer's page (YouTube, most often), for the YouTube app or the browser.
    #[uniffi(default = None)]
    pub trailer_url: Option<String>,
    /// Where the names on the page lead: genres to Discover, people to a search, "similar" to
    /// other titles. Only what the app can open.
    #[uniffi(default = [])]
    pub links: Vec<MetaLink>,
    /// The title's page on IMDb.
    #[uniffi(default = None)]
    pub imdb_url: Option<String>,
    /// The page to send to somebody: the one the addon gives for that, else IMDb's.
    #[uniffi(default = None)]
    pub share_url: Option<String>,
}

/// A name on a title's page that leads somewhere (`MetaDetail.links`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MetaLink {
    /// In small letters, as the addon calls it: "genres", "cast", "directors", "writers", "similar".
    pub category: String,
    /// As in `MetaDetail.genres`, `.cast` and `.directors`.
    pub name: String,
    /// `stremio:///...`, a page of this app, or a web page.
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Video {
    /// e.g. "tt0944947:1:3".
    pub id: String,
    pub title: String,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    /// ISO 8601 date-time, e.g. "2011-05-01T00:00:00Z".
    pub released: Option<String>,
    pub overview: Option<String>,
    pub thumbnail: Option<String>,
    pub watched: bool,
    /// Watch progress of this video, 0 if not started.
    pub progress: f32,
}

// ------------------------------------------------------------------------------------------
// Streams
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum StreamSource {
    /// A direct http(s) link. Play and download as is.
    Url { url: String },
    /// Only a torrent: the app fetches it itself (`TorrentOptions`).
    Torrent {
        /// 40 hex characters, lowercase.
        info_hash: String,
        /// The file inside the torrent; None: the largest video.
        file_idx: Option<i32>,
        trackers: Vec<String>,
    },
    /// A page outside the player. http(s): for the browser, or the YouTube app
    /// ("https://www.youtube.com/watch?v=..."). "stremio:///...": a page of this app
    /// (`parse_link`). Not playable, not downloadable.
    External { url: String },
    /// Anything else (archives, usenet, ...). Not playable, not downloadable.
    Unsupported { reason: String },
}

/// One stream of one addon for one video. Carries everything needed to ask for it again later
/// (links expire): the app passes the whole record back to `resolve_stream`/`start_download`.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct StreamItem {
    /// Unique within its request (list key).
    pub id: String,
    /// Short label from the addon, may have line breaks: "Examplio\n1080p".
    pub name: Option<String>,
    /// Longer text from the addon, may have line breaks: file name, size, seeders...
    pub description: Option<String>,
    pub source: StreamSource,
    /// File name hint (behaviorHints.filename), if the addon gives one.
    pub filename: Option<String>,
    /// Size hint (behaviorHints.videoSize), if the addon gives one.
    pub size_bytes: Option<i64>,
    /// Request headers the addon asks for (behaviorHints.proxyHeaders.request).
    pub headers: HashMap<String, String>,
    /// behaviorHints.bingeGroup: the same value on the next episode's stream = same source.
    pub binge_group: Option<String>,
    pub addon_url: String,
    pub addon_name: String,
    /// The request this stream answers.
    pub kind: String,
    pub meta_id: String,
    pub video_id: String,
    /// Play button enabled: `Url`, or `Torrent` with torrents turned on.
    pub playable: bool,
    /// Download button enabled: as `playable`, but not for a playlist (HLS, DASH): it is no file.
    pub downloadable: bool,
    /// Subtitle files the addon sent with the stream: made for this very file.
    #[uniffi(default = [])]
    pub subtitles: Vec<SubtitleTrack>,
}

/// The streams of one addon.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct StreamGroup {
    pub addon_name: String,
    pub addon_url: String,
    pub streams: Vec<StreamItem>,
    /// The addon failed (shown in place of its streams).
    pub error: Option<String>,
    /// `error` is a refusal: setting the addon up again (its configure page) can help. For any
    /// other error it cannot, and that page is mostly on the same server as the addon.
    #[uniffi(default = false)]
    pub refused: bool,
    /// `Bridge.stream_key` of each stream, in the same order.
    #[uniffi(default = [])]
    pub keys: Vec<String>,
}

/// What the library knows about one title (`Bridge.title_state`).
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct TitleState {
    pub in_library: bool,
    /// Its entry in the library or in "continue watching", if it has one.
    pub item: Option<LibraryItem>,
}

/// What the player opens.
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct PlayableStream {
    pub url: String,
    pub headers: HashMap<String, String>,
}

/// A subtitle file a subtitle addon offers for a video (`Bridge.subtitles`), one that came with a
/// stream (`StreamItem.subtitles`), or one saved with a download (`Bridge.saved_subtitles`).
#[derive(Clone, PartialEq, uniffi::Record)]
pub struct SubtitleTrack {
    /// Unique in its list.
    pub id: String,
    /// As the addon gives it: usually an ISO 639-2 code ("eng", "pol"), sometimes a name.
    pub lang: String,
    /// The addon's own label for it, if it has one.
    pub label: Option<String>,
    /// http(s) link to the subtitle file (SRT or WebVTT). Can carry a token: never log it. For a
    /// saved one: the absolute path of the file on the device.
    pub url: String,
    pub addon_name: String,
}

/// The identity of a stream that survives a new request and a restart (`Bridge.stream_key`,
/// `DownloadItem.stream_key`): 32 hex characters, a truncated SHA-256 over the addon, the video
/// and what names the file. Never the link or the headers (a direct link is signed anew on every
/// request), nor the description (it carries seeder counts). The addon URL goes in only through
/// the hash, so the key can be stored and logged.
pub fn stream_key(s: &StreamItem) -> String {
    use sha2::{Digest, Sha256};
    let mut parts: Vec<String> = vec![s.addon_url.clone(), s.video_id.clone()];
    match &s.source {
        StreamSource::Torrent { info_hash, file_idx, .. } => {
            parts.push("torrent".to_owned());
            parts.push(info_hash.trim().to_ascii_lowercase());
            parts.push(file_idx.map(|i| i.to_string()).unwrap_or_default());
        }
        other => {
            // Streams that only open elsewhere get a tag of their own: such a row never shares
            // a key with a link stream of the same file name. (No key of them is ever stored:
            // they cannot be downloaded.) The recipe for links and torrents must stay as it is:
            // a finished download keeps only its key, which cannot be computed again.
            parts.push(
                match other {
                    StreamSource::External { .. } => "external",
                    StreamSource::Unsupported { .. } => "unsupported",
                    _ => "url",
                }
                .to_owned(),
            );
            match s.filename.as_deref().filter(|f| !f.is_empty()) {
                Some(filename) => parts.push(filename.to_owned()),
                None => {
                    parts.push(String::new());
                    parts.push(s.binge_group.clone().unwrap_or_default());
                    parts.push(s.name.clone().unwrap_or_default());
                }
            }
            parts.push(s.size_bytes.map(|b| b.to_string()).unwrap_or_default());
        }
    }
    let mut hasher = Sha256::new();
    for part in &parts {
        // Length first: two different field lists never give the same bytes.
        hasher.update((part.len() as u64).to_le_bytes());
        hasher.update(part.as_bytes());
    }
    hex::encode(&hasher.finalize()[..16])
}

/// `scheme://host/...`: links are signed or carry a key, so only the host is ever printed.
fn host_only(url: &str) -> String {
    match url.split_once("://") {
        Some((scheme, rest)) => {
            let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
            format!("{scheme}://{}/...", authority.rsplit('@').next().unwrap_or(""))
        }
        None => "...".to_owned(),
    }
}

// No derive(Debug) on these three: the link, the header values and the addon URL (a configured
// addon's URL can hold the user's key) must not end up in a log line by accident.
impl std::fmt::Debug for StreamItem {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let source = match &self.source {
            StreamSource::Url { url } => format!("Url({})", host_only(url)),
            StreamSource::Torrent { file_idx, .. } => format!("Torrent(file_idx: {file_idx:?})"),
            StreamSource::External { url } => format!("External({})", host_only(url)),
            StreamSource::Unsupported { reason } => format!("Unsupported({reason})"),
        };
        f.debug_struct("StreamItem")
            .field("id", &self.id)
            .field("name", &self.name)
            .field("source", &source)
            .field("filename", &self.filename)
            .field("size_bytes", &self.size_bytes)
            .field("headers", &self.headers.keys().collect::<Vec<_>>())
            .field("addon_url", &host_only(&self.addon_url))
            .field("addon_name", &self.addon_name)
            .field("kind", &self.kind)
            .field("meta_id", &self.meta_id)
            .field("video_id", &self.video_id)
            .finish_non_exhaustive()
    }
}

impl std::fmt::Debug for StreamGroup {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("StreamGroup")
            .field("addon_name", &self.addon_name)
            .field("addon_url", &host_only(&self.addon_url))
            .field("streams", &self.streams)
            .field("error", &self.error)
            .finish()
    }
}

impl std::fmt::Debug for PlayableStream {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PlayableStream")
            .field("url", &host_only(&self.url))
            .field("headers", &self.headers.keys().collect::<Vec<_>>())
            .finish()
    }
}

// ------------------------------------------------------------------------------------------
// Library, continue watching, progress
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LibraryItem {
    /// The meta id.
    pub id: String,
    pub kind: String,
    pub name: String,
    pub poster: Option<String>,
    pub poster_shape: PosterShape,
    /// The video last watched (an episode id; for a movie usually the meta id).
    pub video_id: Option<String>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub progress: f32,
    /// ISO 8601, None if never watched.
    pub last_watched: Option<String>,
    /// Episodes that came out since the title was watched or looked at last (Stremio's
    /// notifications). `Bridge.seen_new_episodes` sets it back to 0.
    #[uniffi(default = 0)]
    pub new_episodes: i32,
    /// How often it (of a series: an episode of it) was watched to the end, at least 1 when it
    /// was marked. 0: not watched, as Stremio's library means it.
    #[uniffi(default = 0)]
    pub times_watched: i32,
}

/// An episode of a series in the library, for "New episodes" (`Bridge.calendar`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CalendarEpisode {
    pub meta_id: String,
    pub kind: String,
    /// The series.
    pub name: String,
    pub poster: Option<String>,
    pub poster_shape: PosterShape,
    pub video_id: String,
    /// The episode's own title; can be empty.
    pub title: String,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    /// ISO 8601 date-time in UTC, in the past or to come.
    pub released: String,
    pub thumbnail: Option<String>,
    pub watched: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackEvent {
    /// Playback began (first report of a session).
    Started,
    /// Periodic report while playing (about every 10 s).
    Progress,
    Paused,
    /// The player was closed before the end.
    Stopped,
    /// Played to the end.
    Ended,
}

/// Sent by the player. Self-contained, so it also works offline and for a title that is not in
/// the library yet.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ProgressReport {
    pub kind: String,
    pub meta_id: String,
    pub video_id: String,
    pub name: String,
    pub poster: Option<String>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub event: PlaybackEvent,
}

impl ProgressReport {
    /// Closed in the last seconds (the credits) is played to the end: nothing is left to resume.
    /// The same limit as the player's own `endTolerance`: 30 s, for a short video a tenth.
    pub(crate) fn settled(mut self) -> Self {
        let last = (self.duration_ms / 10).clamp(2_000, 30_000);
        if self.event == PlaybackEvent::Stopped && self.duration_ms > 0 && self.position_ms > 0 && self.position_ms >= self.duration_ms - last {
            self.event = PlaybackEvent::Ended;
        }
        self
    }
}

// ------------------------------------------------------------------------------------------
// Downloads
// ------------------------------------------------------------------------------------------

/// What the Downloads tab needs to show a title offline, and what builds the file path:
/// `Shows/<name (year)>/Season 01/S01E03 - <episode_title>.<ext>` or
/// `Movies/<name (year)>/<name (year)>.<ext>`. Filled by the UI from `MetaDetail` + `Video`.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MetaSnapshot {
    pub meta_id: String,
    pub kind: String,
    pub name: String,
    pub year: Option<i32>,
    /// URL: Rust saves it as `poster.jpg` next to the files.
    pub poster: Option<String>,
    pub background: Option<String>,
    pub description: Option<String>,
    /// The episode (a series) or the movie's video id.
    pub video_id: String,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub episode_title: Option<String>,
    pub episode_overview: Option<String>,
    pub episode_thumbnail: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DownloadState {
    /// Waiting for a free slot.
    Queued,
    /// Getting the link (asking the addon again, looking for people who share the torrent).
    Preparing,
    Downloading,
    Paused,
    /// Stopped with `DownloadItem.error`; `retry_download` restarts it.
    Failed,
    /// Done: the file is in the offline library.
    Completed,
}

/// One entry of the download queue (the "Downloading" section).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DownloadItem {
    pub id: String,
    pub meta_id: String,
    pub kind: String,
    pub video_id: String,
    /// The title's name: "Show name" / "Movie name".
    pub title: String,
    /// "S01E03 - Episode title" for an episode, the year for a movie; may be empty.
    pub subtitle: String,
    /// Local `poster.jpg` path once saved, else the poster URL.
    pub poster: Option<String>,
    pub state: DownloadState,
    /// Bytes of the file that are on disk. Also right after a restart, before the transfer runs
    /// again: a paused or waiting download with a partial file does not report 0 here.
    pub downloaded_bytes: i64,
    /// None until the size is known. Once known it stays known across a restart.
    pub total_bytes: Option<i64>,
    /// 0 if the size is unknown. Follows the two fields above, also right after a restart.
    pub progress: f32,
    /// Bytes per second, 0 when not downloading.
    pub speed_bps: i64,
    pub eta_secs: Option<i64>,
    /// Why it failed, or what it waits for ("Waiting for Wi-Fi").
    pub error: Option<String>,
    /// Which stream is being downloaded: equal to `Bridge.stream_key(stream)` of that stream's
    /// row in any later request, also after a restart. A hash: holds no link and no addon URL.
    pub stream_key: String,
}

/// Small status badge for an episode row / a movie's page.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DownloadBadge {
    pub video_id: String,
    pub download_id: String,
    pub state: DownloadState,
    pub progress: f32,
    /// Set when `state` is `Completed`: the file to play.
    pub file_path: Option<String>,
    /// Same value as `DownloadItem.stream_key`. Set for every download in the queue and for a
    /// finished one (kept with the row: the picked stream itself is deleted when a download
    /// finishes). None only for a download an older version finished.
    pub stream_key: Option<String>,
}

// ------------------------------------------------------------------------------------------
// Offline library (finished downloads; works with no network)
// ------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfflineLibrary {
    /// Sorted by name.
    pub shows: Vec<OfflineShow>,
    /// Sorted by name.
    pub movies: Vec<OfflineMovie>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfflineShow {
    pub meta_id: String,
    pub kind: String,
    pub name: String,
    pub year: Option<i32>,
    pub poster_path: Option<String>,
    pub description: Option<String>,
    pub episode_count: i32,
    pub size_bytes: i64,
    /// Sorted by season number.
    pub seasons: Vec<OfflineSeason>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfflineSeason {
    pub season: i32,
    /// Sorted by episode number.
    pub episodes: Vec<OfflineEpisode>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfflineEpisode {
    pub download_id: String,
    pub video_id: String,
    pub season: i32,
    pub episode: i32,
    pub title: String,
    pub overview: Option<String>,
    pub thumbnail_path: Option<String>,
    pub file_path: String,
    pub size_bytes: i64,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub watched: bool,
    /// Unix time, seconds.
    pub completed_at: i64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfflineMovie {
    pub download_id: String,
    pub meta_id: String,
    pub kind: String,
    pub video_id: String,
    pub name: String,
    pub year: Option<i32>,
    pub poster_path: Option<String>,
    pub description: Option<String>,
    pub file_path: String,
    pub size_bytes: i64,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub watched: bool,
    /// Unix time, seconds.
    pub completed_at: i64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct StorageStats {
    /// Bytes used by the downloads this profile has (finished and partial).
    pub downloads_bytes: i64,
    /// Bytes the app can still write on the volume that holds the downloads folder.
    pub free_bytes: i64,
    /// The real size of that volume (statvfs: `f_blocks * f_frsize`), not a sum of the two
    /// free ones. "Other" in the storage bar = `total - free - downloads` (`- others`, where that has
    /// a part of its own), floored at 0.
    /// 0 = the size could not be read: show no bar.
    pub total_bytes: i64,
    /// Where finished downloads go (`BridgeConfig.library_dir`, `Bridge.set_library_dir`).
    pub downloads_dir: String,
    /// Finished downloads, of all profiles, that are in another folder than that one
    /// (`Bridge.move_library`).
    pub elsewhere: i32,
    /// They are being moved there now.
    pub moving: bool,
    /// Bytes used by the downloads that only other profiles have. 0 with one profile.
    #[uniffi(default = 0)]
    pub others_bytes: i64,
}
