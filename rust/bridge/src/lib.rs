//! StreamDL core: the one Rust library behind the Android app.
//!
//! This file is the whole exported API: the `Bridge` object,
//! the `EventListener` callback and two free functions. It only delegates:
//!   stremio/   account, addons, catalogs, meta, streams, library, progress
//!   downloads/ the download queue (fastdl Manager), playable links
//!   offline/   finished downloads (SQLite + files), storage
//!   torrents/  the built-in torrent engine (Android): watching and downloading
//!   play/      films from the net: their bytes for mpv (on a computer) and Media3 (Android), without a server in between
//! docs/CONTRACT.md describes it.
//!
//! Threads: exported `async fn`s run their work on the bridge's tokio runtime (`on_runtime`)
//! and may be called from any Kotlin coroutine. Plain `fn`s only read memory or a local file
//! and return quickly; still, call them off the main thread (`Dispatchers.IO`).

uniffi::setup_scaffolding!();

pub mod ctx;
pub mod downloads;
mod iptv;
mod onepace;
mod opentv;
pub mod offline;
#[cfg(not(target_os = "ios"))]
pub mod play;
pub mod stremio;
mod torrents;
pub mod types;

use std::sync::Arc;

use ctx::{on_blocking, on_runtime, on_runtime_or_stop, Ctx};
pub use offline::place::{PickedFile, PickedFolders, PickedSpace};
pub use types::*;

/// Implemented by Kotlin. Called from Rust runtime threads: return quickly, never block, never
/// call the bridge from inside (hand the event to a Flow/Channel).
#[uniffi::export(callback_interface)]
pub trait EventListener: Send + Sync {
    fn on_event(&self, event: CoreEvent);
}

/// Version of the Rust library (the crate version), e.g. "0.1.0".
#[uniffi::export]
pub fn bridge_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}

/// Sends Rust's `log` output to logcat (tag "streamdl") on Android, to stderr on iOS. Safe to
/// call more than once.
/// `verbose` turns on debug lines of the app's own crates only. Other crates (reqwest, hyper,
/// rustls...) stay at warnings: their debug lines print request URLs, and URLs here can carry
/// an address that works only for this user. The torrent library says nothing at all: its lines name
/// torrents and other people's addresses.
#[uniffi::export]
pub fn init_logging(verbose: bool) {
    #[cfg(target_os = "android")]
    {
        let filter = if verbose { "warn,stremio_bridge=debug,fastdl=debug,stremio_core=info,librqbit=off" } else { "warn,stremio_bridge=info,fastdl=info,librqbit=off" };
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Debug)
                .with_filter(android_logger::FilterBuilder::new().parse(filter).build())
                .with_tag("streamdl"),
        );
    }
    #[cfg(target_os = "ios")]
    {
        // stderr: the Xcode console and the device log. The same filter as on Android: only the
        // app's own crates log below warnings (other crates print URLs, which can be secret), and
        // the torrent library nothing.
        static LOGGER: StderrLogger = StderrLogger;
        static VERBOSE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
        struct StderrLogger;
        impl log::Log for StderrLogger {
            fn enabled(&self, m: &log::Metadata) -> bool {
                if m.target().starts_with("librqbit") {
                    return false;
                }
                let own = m.target().starts_with("stremio_bridge") || m.target().starts_with("fastdl");
                let verbose = VERBOSE.load(std::sync::atomic::Ordering::Relaxed);
                m.level() <= if own { if verbose { log::Level::Debug } else { log::Level::Info } } else { log::Level::Warn }
            }
            fn log(&self, r: &log::Record) {
                if self.enabled(r.metadata()) {
                    eprintln!("streamdl {} {}: {}", r.level(), r.target(), r.args());
                }
            }
            fn flush(&self) {}
        }
        VERBOSE.store(verbose, std::sync::atomic::Ordering::Relaxed);
        if log::set_logger(&LOGGER).is_ok() {
            log::set_max_level(log::LevelFilter::Debug);
        }
    }
    #[cfg(not(any(target_os = "android", target_os = "ios")))]
    let _ = verbose;
}

/// The app's core. Create ONE per process (stremio-core's environment is process-global) and
/// keep it for the life of the process.
#[derive(uniffi::Object)]
pub struct Bridge {
    ctx: Arc<Ctx>,
    stremio: Arc<stremio::Stremio>,
    downloads: Arc<downloads::Downloads>,
    offline: Arc<offline::Offline>,
}

impl Bridge {
    fn start(config: BridgeConfig, listener: Box<dyn EventListener>, folders: Option<Arc<dyn PickedFolders>>) -> Result<Arc<Bridge>, CoreError> {
        for dir in [&config.data_dir, &config.cache_dir, &config.downloads_dir] {
            std::fs::create_dir_all(dir).map_err(|e| CoreError::storage(format!("cannot create {dir}: {e}")))?;
        }
        let ctx = Ctx::new(config, listener)?;
        let stremio = stremio::Stremio::new(ctx.clone())?;
        let offline = offline::Offline::open_with(ctx.clone(), folders)?;
        let downloads = downloads::Downloads::new(ctx.clone(), stremio.clone(), offline.clone())?;
        // (Weak: the downloads know the account.)
        let (streams, queue) = (offline.clone(), Arc::downgrade(&downloads));
        stremio.on_change(move |change| match change {
            // The last played streams hold the links of the account's addons: they go at every
            // logout, also one the server causes (the session ended).
            stremio::AccountChange::LoggedOut => streams.forget_streams(),
            stremio::AccountChange::Person { before } => drop(queue.upgrade().map(|q| q.person_changed(&before))),
            stremio::AccountChange::Profiles { ids, main } => drop(queue.upgrade().map(|q| q.profiles_known(&ids, &main))),
        });
        Ok(Arc::new(Bridge { ctx, stremio, downloads, offline }))
    }
}

/// The app is closed in an orderly way (a computer: the phones just end the process): downloads
/// stop with their progress saved, and go on at the next start.
impl Drop for Bridge {
    fn drop(&mut self) {
        if tokio::runtime::Handle::try_current().is_ok() {
            return self.downloads.shutdown(); // (one of the runtime's own threads may not wait)
        }
        let _ = ctx::runtime().block_on(async { tokio::time::timeout(STOP_WAIT, self.downloads.stop()).await });
    }
}

/// A slow disk or a server that does not hang up must not keep the app from closing.
const STOP_WAIT: std::time::Duration = std::time::Duration::from_secs(3);

#[uniffi::export]
impl Bridge {
    /// Opens the local state (Stremio storage, SQLite, the download queue) and resumes
    /// unfinished downloads. Needs no network and works offline. Reads files: call it off the
    /// main thread. Fails with `Storage` if the folders cannot be used.
    #[uniffi::constructor]
    pub fn new(config: BridgeConfig, listener: Box<dyn EventListener>) -> Result<Arc<Bridge>, CoreError> {
        Self::start(config, listener, None)
    }

    /// The same, for an app whose user can pick a folder for the finished downloads
    /// (`BridgeConfig.library_dir`, `set_library_dir`). `folders` reads and writes there.
    #[uniffi::constructor]
    pub fn with_folders(config: BridgeConfig, listener: Box<dyn EventListener>, folders: Arc<dyn PickedFolders>) -> Result<Arc<Bridge>, CoreError> {
        Self::start(config, listener, Some(folders))
    }

    /// Self-test of the whole path: runs on the Rust runtime, sends `CoreEvent::Hello` from a
    /// runtime thread, then returns a greeting.
    pub async fn hello(&self, name: String) -> Result<String, CoreError> {
        let ctx = self.ctx.clone();
        on_runtime(async move {
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
            let thread = std::thread::current().name().unwrap_or("?").to_string();
            ctx.emit(CoreEvent::Hello { message: format!("event for {name} from thread {thread}") });
            Ok(format!("Hello, {name}, from Rust {}", env!("CARGO_PKG_VERSION")))
        })
        .await
    }

    // ---------------------------------------------------------------------------------------
    // Account
    // ---------------------------------------------------------------------------------------

    /// Logs in to the Stremio account, then pulls its addons and library.
    /// Errors: `Auth` (wrong email or password), `Network`.
    pub async fn login(&self, email: String, password: String) -> Result<User, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.login(email, password).await }).await
    }

    /// Signing in on Stremio's own page, step 1: the pages to open in the browser, one of them.
    /// Also for accounts without a password (Facebook, Apple). Errors: `Network`.
    pub async fn start_browser_login(&self) -> Result<BrowserLogin, CoreError> {
        let s = self.stremio.clone();
        on_runtime_or_stop(async move { s.start_browser_login().await }).await
    }

    /// Step 2: waits until the user has signed in there (minutes; a lost network does not end it),
    /// then as `login`. Can be cancelled (the coroutine) and called again with the same code.
    /// Errors: `NotFound` (not done in time: begin again), `Auth`, `Network`.
    pub async fn finish_browser_login(&self, code: String) -> Result<User, CoreError> {
        let s = self.stremio.clone();
        on_runtime_or_stop(async move { s.finish_browser_login(code).await }).await
    }

    /// Logs out. Local addons go back to the defaults; downloads are kept.
    pub async fn logout(&self) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        let o = self.offline.clone();
        on_runtime(async move {
            s.logout().await?;
            // The last played streams hold the links of this account's addons.
            o.forget_streams();
            Ok(())
        })
        .await
    }

    /// The logged-in user, None when logged out. No network.
    pub fn user(&self) -> Option<User> {
        self.stremio.user()
    }

    /// The profiles of the signed-in account, the main one first. No network. Empty: logged out, or
    /// an account without profiles. `sync` and `refresh_profiles` ask Stremio for the list again.
    pub fn profiles(&self) -> Vec<Profile> {
        self.stremio.profiles()
    }

    /// Asks Stremio for the list of profiles. Errors: `Network`, `Auth`.
    pub async fn refresh_profiles(&self) -> Result<Vec<Profile>, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.refresh_profiles().await }).await
    }

    /// Opens another profile of the account. Everything of the open one that waits is sent first,
    /// and the other one's addons and library are loaded; then it takes the place in one step. With
    /// any error, or when it is cancelled (the coroutine), the open one stays open as it was.
    /// With the id of the open one: its PIN after a start (`pin_needed`), also without a network
    /// when Stremio took it on this device before.
    /// Errors: `WrongPin`, `Locked`, `NotFound` (the profile is gone), `Network`, `Auth` (Stremio
    /// refused).
    pub async fn switch_profile(&self, id: String, pin: Option<String>) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime_or_stop(async move { s.switch_profile(id, pin).await }).await
    }

    /// How many profiles the account may have, the main one too. No network.
    pub fn profile_limit(&self) -> u32 {
        self.stremio.profile_limit()
    }

    /// Changes a profile of the account, or makes a new one (`id` None). Only while the main one is
    /// open. Emits ProfilesChanged. Errors: `Unsupported` (another one is open), `InvalidInput`,
    /// `NotFound`, `Network`, `Auth` (Stremio refused).
    pub async fn save_profile(&self, id: Option<String>, draft: ProfileDraft) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.save_profile(id, draft).await }).await
    }

    /// Deletes a profile of the account with its library and addons, on all devices. Its downloads
    /// go to the main one. Not the main one. Otherwise as `save_profile`.
    pub async fn delete_profile(&self, id: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.delete_profile(id).await }).await
    }

    /// The app was started in this profile, and its PIN was not entered yet: nothing of it is to be
    /// shown, and nothing is pulled. The PIN goes to `switch_profile`; opening another profile and
    /// logging out are possible, too. No network.
    pub fn pin_needed(&self) -> Option<Profile> {
        self.stremio.pin_needed()
    }

    /// Pulls addons and library from the account (does nothing when logged out, or while the PIN is
    /// needed). Call at start-up when online and on pull-to-refresh.
    pub async fn sync(&self) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.sync().await }).await
    }

    // ---------------------------------------------------------------------------------------
    // Addons
    // ---------------------------------------------------------------------------------------

    /// Installed addons, in order. No network.
    pub fn addons(&self) -> Vec<Addon> {
        self.stremio.addons()
    }

    /// Installs the addon at `url` (a `.../manifest.json` URL or a `stremio://` link).
    /// Errors: `InvalidInput` (not an addon / already installed), `Network`.
    pub async fn install_addon(&self, url: String) -> Result<Addon, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.install_addon(url).await }).await
    }

    /// What a `stremio://` link leads to. No network, changes nothing.
    pub fn parse_link(&self, link: String) -> AppLink {
        stremio::parse_link(&link)
    }

    /// Looks at the addon at `url` (as for `install_addon`) without installing it: what the
    /// install sheet shows. Errors: `InvalidInput` (not an addon), `Network`; they name its host
    /// at most.
    pub async fn check_addon(&self, url: String) -> Result<AddonOffer, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.check_addon(url).await }).await
    }

    /// Installs the addon at `url` in the place of the installed one with this
    /// `Addon.transport_url` (an addon that was configured again has a new address).
    /// Errors: as `install_addon`; `NotFound` (the old one is gone), `InvalidInput` (it is protected).
    pub async fn replace_addon(&self, url: String, old_transport_url: String) -> Result<Addon, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.replace_addon(url, old_transport_url).await }).await
    }

    /// Stremio's public addons to install from, official ones first (kept in memory for ten
    /// minutes; `refresh` asks again). Errors: `Network`.
    pub async fn addon_collection(&self, refresh: bool) -> Result<Vec<Addon>, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.addon_collection(refresh).await }).await
    }

    /// Puts the installed addons with these `Addon.transport_url`s in this order. They share the
    /// places they have now; addons that are not named stay where they are. Everything that asks
    /// the addons goes by this order (streams, home rows, search, subtitles).
    /// Errors: `Network`, `Auth` (the account did not take it: the order is as it was).
    pub async fn arrange_addons(&self, transport_urls: Vec<String>) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.arrange_addons(transport_urls).await }).await
    }

    /// Signs in to an IPTV subscription and installs the app's own IPTV addon for it. The login is in the addon's
    /// address, as the keys of every configured addon are: so the account brings it to all devices. `replaces`: the
    /// `Addon.transport_url` of the one that is set up again. The lists are downloaded afterwards: `iptv_state`.
    /// Errors: `InvalidInput` (not a server, something is missing), `Auth` (wrong, or it has ended), `Network`;
    /// otherwise as `install_addon`.
    pub async fn configure_iptv(&self, login: IptvLogin, replaces: Option<String>) -> Result<Addon, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.configure_iptv(login, replaces).await }).await
    }

    /// The login in the address of an `Addon.iptv`, to change it. Never shown whole, never logged. None: another addon.
    pub fn iptv_login(&self, transport_url: String) -> Option<IptvLogin> {
        self.stremio.iptv_login(&transport_url)
    }

    /// How it stands with the subscription of an `Addon.iptv` on this device. Reads files the first time. None: another addon.
    pub async fn iptv_state(&self, transport_url: String) -> Result<Option<IptvState>, CoreError> {
        let s = self.stremio.clone();
        on_blocking(move || Ok(s.iptv_state(&transport_url))).await
    }

    /// Downloads the lists of an `Addon.iptv` now (they are twice a day by themselves). Returns at once: `IptvChanged`.
    pub async fn refresh_iptv(&self, transport_url: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_blocking(move || { s.refresh_iptv(&transport_url); Ok(()) }).await
    }

    /// Removes the addon with this `Addon.transport_url`.
    /// Errors: `NotFound`, `InvalidInput` (a protected addon).
    pub async fn remove_addon(&self, transport_url: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.remove_addon(transport_url).await }).await
    }

    // ---------------------------------------------------------------------------------------
    // Home, Discover, Search
    // ---------------------------------------------------------------------------------------

    /// Loads the home rows (first page of the installed addons' catalogs). Returns at once;
    /// results arrive as events carrying `request_id`: `HomeRowLoaded` (one per catalog with
    /// items, as soon as its addon answers; show them sorted by `index`), then `HomeFinished`
    /// (always last). The CALLER picks `request_id` and starts listening for it BEFORE this
    /// call. A newer `request_home` ends an older one.
    pub fn request_home(&self, request_id: i64) {
        self.stremio.request_home(request_id)
    }

    /// The home rows as they were loaded last (kept encrypted on the device), to show while
    /// `request_home` runs. Only rows of catalogs that are still installed, for this account.
    /// No network. Empty: never loaded.
    pub async fn saved_home(&self) -> Vec<HomeRow> {
        let s = self.stremio.clone();
        // `on_runtime` fails only if the task panicked: nothing saved then.
        on_runtime(async move { Ok(s.saved_home().await) }).await.unwrap_or_default()
    }

    /// The catalogs Discover can show (type = `kind`, catalog, genres). No network.
    pub fn discover_catalogs(&self) -> Vec<DiscoverCatalog> {
        self.stremio.discover_catalogs()
    }

    /// One page of a catalog. Next page: the same query with `skip = CatalogPage.next_skip`.
    pub async fn discover(&self, query: DiscoverQuery) -> Result<CatalogPage, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.discover(query).await }).await
    }

    /// Search in every addon that supports it. Returns at once; results arrive as events
    /// carrying `request_id`: `SearchRowLoaded` (one per catalog with results, as soon as its
    /// addon answers; show them sorted by `index`), then `SearchFinished` (always last; its
    /// `error` is set only when every addon failed). The CALLER picks `request_id` (unique per
    /// request in this process) and starts listening for it BEFORE this call.
    pub fn request_search(&self, request_id: i64, query: String) {
        self.stremio.request_search(request_id, query)
    }

    /// What was searched for lately (at most 20), the newest first. No network.
    pub fn recent_searches(&self) -> Vec<String> {
        self.stremio.recent_searches()
    }

    /// `query` was a real search, not half a word on the way to one: it goes first in
    /// `recent_searches`. On this device only, as in Stremio.
    pub fn remember_search(&self, query: String) {
        self.stremio.remember_search(&query)
    }

    /// Takes one search out of `recent_searches`, or with None all of them.
    pub fn forget_search(&self, query: Option<String>) {
        self.stremio.forget_search(query.as_deref())
    }

    /// Stops a search (a newer query replaced it, the screen was left). `SearchFinished` still
    /// arrives.
    pub fn cancel_search(&self, request_id: i64) {
        self.stremio.cancel_search(request_id)
    }

    // ---------------------------------------------------------------------------------------
    // Meta details
    // ---------------------------------------------------------------------------------------

    /// Details of a title, with seasons/episodes and the user's watch state: the first addon's, in addon
    /// order, that has them. If another one was quicker, its details come first, as `MetaEarly`.
    /// Errors: `NotFound` (no addon has it), `Network`.
    pub async fn meta(&self, kind: String, id: String) -> Result<MetaDetail, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.meta(kind, id).await }).await
    }

    /// The same for a title the user may open next, so that `meta` has less to wait for. Nothing is saved of it, and no
    /// event comes. It ends when nobody waits for it any more (a cancelled coroutine).
    pub async fn look_ahead(&self, kind: String, id: String) -> Result<MetaDetail, CoreError> {
        let s = self.stremio.clone();
        on_runtime_or_stop(async move { s.look_ahead(kind, id).await }).await
    }

    /// The details of a title as they were when it was opened last, with the watch state of now:
    /// something to show while `meta` runs. No network. None: not opened lately.
    pub async fn saved_meta(&self, kind: String, id: String) -> Option<MetaDetail> {
        let s = self.stremio.clone();
        on_runtime(async move { Ok(s.saved_meta(kind, id).await) }).await.ok().flatten()
    }

    // ---------------------------------------------------------------------------------------
    // Streams (event-based, per addon)
    // ---------------------------------------------------------------------------------------

    /// Asks every stream addon for this video. Returns at once; results arrive as
    /// `StreamsStarted`, `StreamsLoaded` (one per addon) and `StreamsFinished` events carrying
    /// `request_id`. The CALLER picks `request_id` (unique per request in this process, e.g. a
    /// counter) and starts listening for it BEFORE this call, so no event can be missed.
    /// For a movie, `video_id` is `MetaDetail.default_video_id`.
    /// What an addon answered a moment ago is used again if the addon allows it (`forget_answers`).
    pub fn request_streams(&self, request_id: i64, kind: String, meta_id: String, video_id: String) {
        self.stremio.request_streams(request_id, kind, meta_id, video_id)
    }

    /// `request_streams`, of some addons alone: those at `addon_urls` (`StreamGroup.addon_url`), as they failed
    /// before. The events are the same, and name only them. The ids of the streams differ from those of the other
    /// addons' streams in an earlier request.
    pub fn request_streams_of(&self, request_id: i64, kind: String, meta_id: String, video_id: String, addon_urls: Vec<String>) {
        self.stremio.request_streams_of(request_id, kind, meta_id, video_id, addon_urls)
    }

    /// Everything is asked of the addons again: streams, details, catalogs.
    pub fn forget_answers(&self) {
        self.stremio.forget_answers()
    }

    /// Stops a stream request (the sheet was closed). `StreamsFinished` still arrives.
    pub fn cancel_streams(&self, request_id: i64) {
        self.stremio.cancel_streams(request_id)
    }

    /// For "Try again": `stream` as its addon gives it now. Links of addons expire, and
    /// `resolve_stream` passes one on as it is. Asks the addon, for a few seconds at most; when
    /// that brings nothing (also for a torrent, which has no link) the answer is `stream` itself.
    pub async fn fresh_stream(&self, stream: StreamItem) -> StreamItem {
        let s = self.stremio.clone();
        let old = stream.clone();
        on_runtime(async move { Ok(s.fresh_stream(stream).await) }).await.unwrap_or(old)
    }

    /// The link the player opens for this stream. A `Url` stream returns at once. A `Torrent`
    /// stream is fetched by the app itself (Android): it returns an address on this device when the first
    /// bytes are there, which can take a minute (`torrent_status` tells how it goes); cancelling
    /// the call stops the search, and the address is given back with `release_stream`.
    /// Errors: `Unsupported` (torrents are off, external stream), `Network` (also: nobody shares
    /// the torrent), `Storage` (no room for the video).
    pub async fn resolve_stream(&self, stream: StreamItem) -> Result<PlayableStream, CoreError> {
        let d = self.downloads.clone();
        if d.fetches_itself(&stream) {
            on_runtime_or_stop(async move { d.resolve_stream(stream).await }).await
        } else {
            on_runtime(async move { d.resolve_stream(stream).await }).await
        }
    }

    /// How fetching this torrent goes, to show while `resolve_stream` runs or the player waits
    /// for data. None: not a torrent the app fetches now. Cheap: ask about once a second.
    pub fn torrent_status(&self, stream: StreamItem) -> Option<TorrentStatus> {
        self.downloads.torrent_status(&stream)
    }

    /// The player is done with `url` (from `resolve_stream`). `finished`: the video was watched
    /// to its end. For a torrent the app fetches: nothing more is received or sent for it, and
    /// what was watched is deleted (not finished: a day later). Other addresses are ignored, so
    /// the player calls this for every video.
    pub fn release_stream(&self, url: String, finished: bool) {
        self.downloads.release_stream(&url, finished)
    }

    /// The identity of this stream across requests and restarts (see `types::stream_key`):
    /// compare it with `DownloadItem.stream_key` / `DownloadBadge.stream_key` to find the
    /// download of a stream row. Pure, no I/O; call it off composition (once per stream).
    pub fn stream_key(&self, stream: StreamItem) -> String {
        types::stream_key(&stream)
    }

    /// The app started playing this stream: it becomes the "last stream" of its video
    /// (`stream.meta_id`, `stream.video_id`). Call it after `resolve_stream` succeeded and the
    /// player was opened. Streams that cannot be played (external, unsupported) are ignored.
    pub fn remember_stream(&self, stream: StreamItem) {
        self.offline.remember_stream(stream)
    }

    /// The stream last played for this video (`remember_stream`), so that Resume can skip the
    /// streams sheet: pass it to `resolve_stream`. None: never played, or no longer known.
    /// `playable` says whether it can be played with the settings of now. A `Url` stream's link may have expired: when
    /// `resolve_stream` or the player fails with it, open the streams sheet instead.
    pub fn last_stream(&self, meta_id: String, video_id: String) -> Option<StreamItem> {
        self.offline.last_stream(&meta_id, &video_id)
    }

    /// The subtitle files that the installed subtitle addons offer for this video (the addons'
    /// `subtitles` resource), in addon order; `kind` and `video_id` as for `request_streams`.
    /// The player adds them to the tracks of the video. Never fails: an addon that does not
    /// answer within a few seconds is left out, and with no subtitle addon the list is empty.
    /// The links can carry a token: never log them.
    pub async fn subtitles(&self, kind: String, video_id: String) -> Vec<SubtitleTrack> {
        let s = self.stremio.clone();
        // `on_runtime` fails only if the task panicked: no subtitles then.
        on_runtime(async move { Ok(s.subtitles(kind, video_id).await) }).await.unwrap_or_default()
    }

    // ---------------------------------------------------------------------------------------
    // Library, continue watching, progress
    // ---------------------------------------------------------------------------------------

    /// The user's library, most recent first. No network.
    pub fn library(&self) -> Vec<LibraryItem> {
        self.stremio.library()
    }

    /// The same for one title: is it in the library, and how far was it watched. No network.
    pub fn title_state(&self, meta_id: String) -> TitleState {
        self.stremio.title_state(&meta_id)
    }

    /// Titles in progress and titles with new episodes, most recent first. No network.
    pub fn continue_watching(&self) -> Vec<LibraryItem> {
        self.stremio.continue_watching()
    }

    pub async fn add_to_library(&self, kind: String, meta_id: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.add_to_library(kind, meta_id).await }).await
    }

    pub async fn remove_from_library(&self, meta_id: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.remove_from_library(meta_id).await }).await
    }

    /// Takes a title out of continue watching (Stremio's "Dismiss"): the position goes back to
    /// the start, synced to the account. Watched marks and the library stay. Emits LibraryChanged.
    pub async fn dismiss_continue_watching(&self, meta_id: String) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.dismiss_continue_watching(meta_id).await }).await
    }

    /// The episodes of the library's series by date, oldest first: from a month ago to a year
    /// ahead. Asks the addons (Stremio's calendar) when the last answer is older than three
    /// hours, when the library has other titles now, or with `refresh`; when they cannot be
    /// asked, what they said last.
    pub async fn calendar(&self, refresh: bool) -> Result<Vec<CalendarEpisode>, CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.calendar(refresh).await }).await
    }

    /// What `calendar` found last: to show at once, before it is asked again. No network.
    pub async fn saved_calendar(&self) -> Vec<CalendarEpisode> {
        let s = self.stremio.clone();
        on_runtime(async move { Ok(s.saved_calendar().await) }).await.unwrap_or_default()
    }

    /// The title's page was opened: `LibraryItem.new_episodes` goes back to 0, synced to the
    /// account. Emits LibraryChanged if there were any. No network.
    pub fn seen_new_episodes(&self, meta_id: String) {
        self.stremio.seen_new_episodes(&meta_id)
    }

    /// From the player: at start, about every 10 s, on pause, and when it closes. Works
    /// offline (saved locally, synced to the account later); also updates the position of a
    /// downloaded file.
    pub async fn report_progress(&self, report: ProgressReport) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        let o = self.offline.clone();
        on_runtime(async move {
            let mut report = report.settled();
            if s.is_of_another_profile(&report) {
                return Ok(());
            }
            o.record_progress(&report);
            // From the Downloads tab the poster is a file on the device, not a web address.
            report.poster = o.web_poster(&report);
            s.report_progress(report).await
        })
        .await
    }

    /// Where the player starts this video, in ms (0 = from the beginning). No network.
    pub fn resume_position(&self, meta_id: String, video_id: String) -> i64 {
        let from_library = self.stremio.resume_position(&meta_id, &video_id);
        if from_library > 0 {
            return from_library;
        }
        self.offline.resume_position(&meta_id, &video_id).unwrap_or(0)
    }

    pub async fn mark_watched(&self, meta_id: String, video_id: String, watched: bool) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.mark_watched(meta_id, video_id, watched).await }).await
    }

    /// `mark_watched` for several episodes of a series at once (a season, all up to one). If the
    /// episode in progress becomes watched, the next one takes its place, as in Stremio.
    pub async fn mark_videos_watched(&self, meta_id: String, video_ids: Vec<String>, watched: bool) -> Result<(), CoreError> {
        let s = self.stremio.clone();
        on_runtime(async move { s.mark_videos_watched(meta_id, video_ids, watched).await }).await
    }

    // ---------------------------------------------------------------------------------------
    // Downloads
    // ---------------------------------------------------------------------------------------

    /// Downloads exactly this stream (the row whose download arrow was tapped). Returns the
    /// download id; a video already queued or downloaded returns its existing id.
    /// Errors: `Unsupported` (a torrent and no way to fetch it, external stream), `Storage`.
    pub async fn start_download(&self, stream: StreamItem, meta: MetaSnapshot) -> Result<String, CoreError> {
        let d = self.downloads.clone();
        on_runtime(async move { d.start(stream, meta).await }).await
    }

    /// `start_download` of a stream the app picked: the first of `streams`, best one first. When
    /// it turns out to be of no use (a clip in place of the video, a dead link, a server that
    /// cannot be reached), the next one is tried, up to four of them. The download keeps its id.
    /// A torrent takes the place of a torrent only.
    pub async fn start_best_download(&self, streams: Vec<StreamItem>, meta: MetaSnapshot) -> Result<String, CoreError> {
        let d = self.downloads.clone();
        on_runtime(async move { d.start_best(streams, meta).await }).await
    }

    /// `StreamItem.binge_group` of the title's newest finished download: a stream of the same
    /// group most likely works for another episode too. None: nothing finished, or not known.
    pub fn downloaded_group(&self, meta_id: String) -> Option<String> {
        self.downloads.downloaded_group(&meta_id)
    }

    /// Saves subtitles in `language` ("en", or several: "ro,en") from the subtitle addons next to
    /// this download (queued or finished), so that they are there with no connection. Returns how
    /// many files the download has now (0: the addons have none, or could not be asked). What is
    /// missing is looked for once more when the download finishes. They go when the download is removed.
    /// Errors: `NotFound` (no such download).
    pub async fn save_subtitles(&self, download_id: String, language: String) -> Result<i32, CoreError> {
        let d = self.downloads.clone();
        on_runtime(async move { d.save_subtitles(&download_id, &language).await }).await
    }

    /// The subtitle files saved with this video's download (`save_subtitles`): `url` is an
    /// absolute path. No network. Empty: none.
    pub fn saved_subtitles(&self, meta_id: String, video_id: String) -> Vec<SubtitleTrack> {
        self.offline.saved_subtitles(&meta_id, &video_id)
    }

    pub fn pause_download(&self, id: String) {
        self.downloads.pause(id)
    }

    pub fn resume_download(&self, id: String) {
        self.downloads.resume(id)
    }

    /// Restarts a failed download.
    pub fn retry_download(&self, id: String) {
        self.downloads.retry(id)
    }

    /// Removes an unfinished download from the queue and deletes its partial file. One that another
    /// profile has too goes on for that one.
    pub fn cancel_download(&self, id: String) {
        self.downloads.cancel(id)
    }

    // External transfers (iOS: `BridgeConfig.external_transfers`). Android does not call these.

    /// Progress of a transfer (about once a second).
    pub fn transfer_progress(&self, download_id: String, bytes_done: i64, bytes_total: Option<i64>) {
        self.downloads.transfer_progress(download_id, bytes_done, bytes_total)
    }

    /// The transfer finished and the file is at `file_path` (its `staging_path`).
    /// Errors: `NotFound` (no such transfer), `Storage` (the file is not there).
    pub fn transfer_finished(&self, download_id: String, file_path: String) -> Result<(), CoreError> {
        self.downloads.transfer_finished(download_id, file_path)
    }

    /// The transfer failed. `http_status` 4xx: the link is dead and a fresh one follows (a new
    /// `TransferReady`); otherwise the same link is tried again later.
    pub fn transfer_failed(&self, download_id: String, http_status: Option<i32>, message: String) {
        self.downloads.transfer_failed(download_id, http_status, message)
    }

    /// The transfers handed to the app and not finished yet. Empty right after a start, until the
    /// restored downloads are resolved again: the app cancels only the background tasks whose
    /// download is no longer in `downloads()`, and keeps a running task when a new
    /// `TransferReady` comes for its id.
    pub fn active_transfers(&self) -> Vec<Transfer> {
        self.downloads.active_transfers()
    }

    /// Pauses what this profile has, not what only others have.
    pub fn pause_all_downloads(&self) {
        self.downloads.pause_all()
    }

    /// As `pause_all_downloads`.
    pub fn resume_all_downloads(&self) {
        self.downloads.resume_all()
    }

    /// This profile's queue (everything not finished), in order. Same list as `DownloadsChanged.items`.
    pub fn downloads(&self) -> Vec<DownloadItem> {
        self.downloads.list()
    }

    /// The queue of all profiles: for what keeps the app awake or has to stop everything. Not to
    /// be shown.
    pub fn all_downloads(&self) -> Vec<DownloadItem> {
        self.downloads.list_all()
    }

    /// Download state of a title's videos (queued, downloading, downloaded), for the small
    /// badges on episode rows. Videos with no download are not in the list.
    pub fn download_badges(&self, meta_id: String) -> Vec<DownloadBadge> {
        self.downloads.badges(meta_id)
    }

    /// True while a download of any profile is queued, preparing or running, or `move_library` runs: keep the background job /
    /// foreground service alive.
    pub fn has_active_downloads(&self) -> bool {
        self.downloads.has_active() || self.offline.is_moving()
    }

    // ---------------------------------------------------------------------------------------
    // Offline library (finished downloads). Works with no network.
    // ---------------------------------------------------------------------------------------

    pub fn offline_library(&self) -> OfflineLibrary {
        self.offline.library()
    }

    /// Deletes finished downloads by `download_id` (episodes or movies). The file stays while another
    /// profile has it.
    pub fn delete_offline(&self, download_ids: Vec<String>) -> Result<(), CoreError> {
        self.offline.delete(download_ids)
    }

    /// Deletes every finished download of a title (a whole show, or a movie).
    pub fn delete_offline_title(&self, meta_id: String) -> Result<(), CoreError> {
        self.offline.delete_title(meta_id)
    }

    pub fn storage_stats(&self) -> StorageStats {
        self.offline.storage_stats()
    }

    /// Finished downloads go to `dir` from now on (as `BridgeConfig.library_dir`, which the app
    /// passes at the next start). Downloads of the app that are in it join the library; those in
    /// the old folder stay there and play. Reads folders: call it off the main thread.
    pub async fn set_library_dir(&self, dir: String) -> Result<(), CoreError> {
        let o = self.offline.clone();
        on_blocking(move || { o.set_library(dir); Ok(()) }).await
    }

    /// Looks at the folders again: the user can move, rename and delete videos outside the app.
    /// `OfflineLibraryChanged` when something is different. (It is done at start, too.)
    pub async fn refresh_library(&self) -> Result<(), CoreError> {
        let o = self.offline.clone();
        on_blocking(move || { o.refresh(); Ok(()) }).await
    }

    /// Moves the finished downloads that are in other folders (`StorageStats.elsewhere`) to the
    /// library folder. Returns how many when it is done or stopped; the first that cannot be
    /// moved ends it with `Storage`. `OfflineLibraryChanged` after each one.
    pub async fn move_library(&self) -> Result<i32, CoreError> {
        let o = self.offline.clone();
        on_blocking(move || o.move_all()).await
    }

    /// `move_library` ends after the video it is at.
    pub fn stop_moving_library(&self) {
        self.offline.stop_moving()
    }

    // ---------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------

    /// What Settings say about torrents from now on (Android; `BridgeConfig.torrents` at the next
    /// start). Turned on: the downloads that failed because torrents were off start. Turned off:
    /// the unfinished ones stop, and what is there of them is deleted.
    pub fn set_torrent_options(&self, options: TorrentOptions) {
        self.ctx.set_torrent_options(options);
        self.downloads.torrent_options_changed();
    }

    /// Connectivity from Android's ConnectivityManager. Offline: network calls fail fast and
    /// downloads wait; back online: they continue.
    pub fn set_online(&self, online: bool) {
        let back = self.ctx.set_online(online);
        self.downloads.online_changed();
        self.stremio.online_changed(back);
    }

    /// The device uses another network than before (Wi-Fi in place of mobile data, a new address):
    /// connections that are silent since are opened anew.
    pub fn network_changed(&self) {
        self.downloads.network_changed();
    }

    /// The app is on screen again. The system may have stopped it meanwhile and taken its connections
    /// (iOS): those of torrents are made anew if they are gone.
    pub fn woke_up(&self) {
        self.downloads.woke_up();
    }

    /// The system has ended the background work that the downloads need (Android). They wait, with
    /// a text that says so, and are not paused: with `false`, or when the app is started again, they go on.
    pub fn set_stopped_by_system(&self, stopped: bool) {
        self.ctx.set_stopped_by_system(stopped);
        self.downloads.online_changed();
    }

    /// Adds a line to the downloads' diary: `what` happened (never a title or an address), with how
    /// the downloads stand.
    pub fn log_downloads(&self, what: String) {
        self.downloads.log(&what);
    }

    /// The diary: when downloads stopped, why, and when they went on. Without titles and addresses.
    pub fn download_log(&self) -> String {
        self.downloads.read_log()
    }

    /// Whether the network is a metered one (mobile data). Torrents that the app fetches itself
    /// are downloaded only on other networks, unless `TorrentOptions.mobile_data`; and little is
    /// sent to others on a metered one. Watching is not stopped: the app asks before.
    pub fn set_metered(&self, metered: bool) {
        self.ctx.set_metered(metered);
        self.downloads.online_changed();
    }

    /// The player says what plays: downloads and copies make room for a film (`Playing`), and go on
    /// with `Nothing`.
    pub fn set_playing(&self, playing: Playing) {
        self.ctx.set_playing(playing);
        self.downloads.online_changed();
    }
}
