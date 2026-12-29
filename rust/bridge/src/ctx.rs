//! What every module gets at start-up. The one tokio
//! runtime, the app's folders, the HTTP client, and the event channel to Kotlin.

use std::future::Future;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, OnceLock, RwLock};
use std::time::Duration;

use tokio::runtime::Runtime;
use tokio::sync::watch;

use crate::types::{BridgeConfig, CoreError, CoreEvent, CoreResult, Playing, TorrentOptions};
use crate::EventListener;

/// The one tokio runtime of the app (multi-thread). Everything async runs on it: exported async
/// functions spawn onto it (`on_runtime`) and await the handle, so they work no matter which
/// Kotlin thread polls them.
pub fn runtime() -> &'static Runtime {
    static RT: OnceLock<Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        let mut runtime = tokio::runtime::Builder::new_multi_thread();
        runtime.worker_threads(4).thread_name("streamdl-rt").enable_all();
        // The picture and the sound go first, on a box with few slow cores. (Not as low as Android's
        // "background": that keeps threads on the smallest cores.) And file work brings no crowd.
        #[cfg(target_os = "android")]
        runtime.max_blocking_threads(16).on_thread_start(|| {
            // SAFETY: plain numbers; 0 is this thread.
            unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, 5) };
        });
        runtime.build().expect("cannot start the tokio runtime")
    })
}

/// Runs `fut` on the runtime and waits for it. A panic in `fut` becomes `CoreError::Internal`.
/// Dropping the returned future (a cancelled Kotlin coroutine) does NOT stop `fut`: work that
/// must be stoppable has an explicit cancel call.
pub async fn on_runtime<T, F>(fut: F) -> CoreResult<T>
where
    T: Send + 'static,
    F: Future<Output = CoreResult<T>> + Send + 'static,
{
    match runtime().spawn(fut).await {
        Ok(r) => r,
        Err(e) => Err(CoreError::internal(format!("task failed: {e}"))),
    }
}

/// Runs file work on the blocking pool and waits for it.
pub async fn on_blocking<T: Send + 'static>(work: impl FnOnce() -> CoreResult<T> + Send + 'static) -> CoreResult<T> {
    match runtime().spawn_blocking(work).await {
        Ok(r) => r,
        Err(e) => Err(CoreError::internal(format!("task failed: {e}"))),
    }
}

/// Like `on_runtime`, but dropping the returned future (a cancelled Kotlin coroutine) stops
/// `fut` too: for work that is only of use to whoever waits for it.
pub async fn on_runtime_or_stop<T, F>(fut: F) -> CoreResult<T>
where
    T: Send + 'static,
    F: Future<Output = CoreResult<T>> + Send + 'static,
{
    struct Stop(tokio::task::AbortHandle);
    impl Drop for Stop {
        fn drop(&mut self) {
            self.0.abort();
        }
    }
    let task = runtime().spawn(fut);
    let _stop = Stop(task.abort_handle());
    match task.await {
        Ok(r) => r,
        Err(e) => Err(CoreError::internal(format!("task failed: {e}"))),
    }
}

/// First bytes of everything `Ctx::seal` makes (format 1). Plain JSON never starts with them.
pub const SEAL_MAGIC: &[u8] = b"SDL1";

/// True if `data` was made by `Ctx::seal`: tells an encrypted file from a plain one of an older
/// version (which is read once, then written back sealed).
pub fn is_sealed(data: &[u8]) -> bool {
    data.starts_with(SEAL_MAGIC)
}

/// What the app says it runs on when it asks for something.
const SYSTEM: &str = if cfg!(target_os = "ios") {
    "iOS"
} else if cfg!(windows) {
    "Windows"
} else if cfg!(target_os = "macos") {
    "macOS"
} else {
    "Android"
};

/// Shared by every module (`Arc<Ctx>`).
pub struct Ctx {
    pub config: BridgeConfig,
    /// `Context.filesDir`.
    pub data_dir: PathBuf,
    pub cache_dir: PathBuf,
    /// `<external files dir>/Downloads`.
    pub downloads_dir: PathBuf,
    /// General-purpose client (follows redirects, 30 s connect timeout): API calls, addons,
    /// posters. fastdl's Manager gets its own client from `fastdl::engine::build_client()`.
    pub http: reqwest::Client,
    listener: Box<dyn EventListener>,
    online: AtomicBool,
    torrents: RwLock<Option<TorrentOptions>>,
    metered: AtomicBool,
    stopped_by_system: AtomicBool,
    playing: watch::Sender<Playing>,
    who: RwLock<String>,
}

impl Ctx {
    pub fn new(config: BridgeConfig, listener: Box<dyn EventListener>) -> CoreResult<Arc<Ctx>> {
        let http = fastdl::net::client_builder_h2()
            .user_agent(format!("StreamDL/{} ({})", config.app_version, SYSTEM))
            .connect_timeout(Duration::from_secs(30))
            // The next page is often asked for minutes later, of the same servers.
            .pool_idle_timeout(Duration::from_secs(5 * 60))
            // One connection carries all requests to a server: a dead one is noticed.
            .http2_keep_alive_interval(Duration::from_secs(5))
            .http2_keep_alive_timeout(Duration::from_secs(5))
            .redirect(reqwest::redirect::Policy::custom(|attempt| {
                // A server on the internet does not send the app to the router. (A server at home may.)
                let from_outside = attempt.previous().first().is_some_and(|first| !crate::stremio::is_local(first));
                if from_outside && crate::stremio::is_local(attempt.url()) {
                    attempt.error("a redirect into the home network")
                } else if attempt.previous().len() >= 10 {
                    attempt.error("too many redirects")
                } else {
                    attempt.follow()
                }
            }))
            .build()
            .map_err(|e| CoreError::internal(format!("cannot create the HTTP client: {e}")))?;
        let ctx = Arc::new(Ctx {
            data_dir: PathBuf::from(&config.data_dir),
            cache_dir: PathBuf::from(&config.cache_dir),
            downloads_dir: PathBuf::from(&config.downloads_dir),
            http,
            listener,
            online: AtomicBool::new(config.online),
            torrents: RwLock::new(config.torrents.clone()),
            metered: AtomicBool::new(config.metered),
            stopped_by_system: AtomicBool::new(false),
            playing: watch::Sender::new(Playing::Nothing),
            who: RwLock::default(),
            config,
        });
        Ok(ctx)
    }

    /// Whose downloads and places in videos are shown: the id of the profile that is open. Signed out it stays the one
    /// that was open last; "" until somebody signs in for the first time.
    pub fn who(&self) -> String {
        self.who.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn set_who(&self, id: &str) {
        *self.who.write().unwrap_or_else(|e| e.into_inner()) = id.to_owned();
    }

    /// The data key for secrets at rest (`BridgeConfig.storage_key`), if the app gave a usable
    /// one (exactly 32 bytes). Never log it, never write it anywhere. Use `seal`/`open`.
    pub fn storage_key(&self) -> Option<[u8; 32]> {
        self.config.storage_key.as_deref().and_then(|k| <[u8; 32]>::try_from(k).ok())
    }

    /// Encrypts `plain` for a file or a database column: `SEAL_MAGIC || nonce (12 random bytes)
    /// || ChaCha20-Poly1305 ciphertext + tag`. None when there is no storage key (or the
    /// random source failed): the caller then does NOT write the secret, it keeps it in memory
    /// for this run. The one format for every module, so nothing is encrypted twice or
    /// differently.
    pub fn seal(&self, plain: &[u8]) -> Option<Vec<u8>> {
        use ring::rand::SecureRandom;
        let key = self.aead_key()?;
        let mut nonce = [0u8; ring::aead::NONCE_LEN];
        ring::rand::SystemRandom::new().fill(&mut nonce).ok()?;
        let mut body = plain.to_vec();
        key.seal_in_place_append_tag(
            ring::aead::Nonce::assume_unique_for_key(nonce),
            ring::aead::Aad::from(SEAL_MAGIC),
            &mut body,
        )
        .ok()?;
        let mut out = Vec::with_capacity(SEAL_MAGIC.len() + nonce.len() + body.len());
        out.extend_from_slice(SEAL_MAGIC);
        out.extend_from_slice(&nonce);
        out.extend_from_slice(&body);
        Some(out)
    }

    /// The reverse of `seal`. None when there is no storage key, the data was not made by
    /// `seal` (`is_sealed` tells), or it does not open with this key (another key after a
    /// lost Keystore, a damaged file): the caller treats the value as absent.
    pub fn open(&self, sealed: &[u8]) -> Option<Vec<u8>> {
        let key = self.aead_key()?;
        let rest = sealed.strip_prefix(SEAL_MAGIC)?;
        if rest.len() < ring::aead::NONCE_LEN {
            return None;
        }
        let (nonce, body) = rest.split_at(ring::aead::NONCE_LEN);
        let nonce = ring::aead::Nonce::try_assume_unique_for_key(nonce).ok()?;
        let mut body = body.to_vec();
        let plain = key.open_in_place(nonce, ring::aead::Aad::from(SEAL_MAGIC), &mut body).ok()?;
        Some(plain.to_vec())
    }

    fn aead_key(&self) -> Option<ring::aead::LessSafeKey> {
        let key = self.storage_key()?;
        ring::aead::UnboundKey::new(&ring::aead::CHACHA20_POLY1305, &key).ok().map(ring::aead::LessSafeKey::new)
    }

    /// Sends an event to Kotlin. Call it from a runtime thread or a plain thread, never while
    /// holding a lock the listener's consumers could need.
    pub fn emit(&self, event: CoreEvent) {
        self.listener.on_event(event);
    }

    /// Last connectivity state reported by the app: `BridgeConfig.online` at start, then
    /// `set_online`.
    pub fn is_online(&self) -> bool {
        self.online.load(Relaxed)
    }

    /// True: the network has just come back.
    pub fn set_online(&self, online: bool) -> bool {
        let before = self.online.swap(online, Relaxed);
        online && !before
    }

    /// The system has ended the background work the downloads need (`Bridge::set_stopped_by_system`).
    pub fn stopped_by_system(&self) -> bool {
        self.stopped_by_system.load(Relaxed)
    }

    pub fn set_stopped_by_system(&self, stopped: bool) {
        self.stopped_by_system.store(stopped, Relaxed);
    }

    /// What the player last said (`set_playing`).
    pub fn playing(&self) -> Playing {
        *self.playing.borrow()
    }

    pub fn set_playing(&self, playing: Playing) {
        self.playing.send_replace(playing);
    }

    /// Returns when no film plays.
    pub async fn film_over(&self) {
        let _ = self.playing.subscribe().wait_for(|p| *p == Playing::Nothing).await;
    }

    /// What Settings say about torrents. None where the app has no torrent engine (iOS, or an app
    /// that hands the transfers over): torrent streams can be neither played nor downloaded.
    pub fn torrent_options(&self) -> Option<TorrentOptions> {
        if cfg!(target_os = "ios") || self.config.external_transfers {
            return None;
        }
        self.torrents.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn set_torrent_options(&self, options: TorrentOptions) {
        *self.torrents.write().unwrap_or_else(|e| e.into_inner()) = Some(options);
    }

    /// Torrents are fetched: turned on, and the notice was accepted.
    pub fn torrents_on(&self) -> bool {
        self.torrent_options().is_some_and(|o| o.enabled && o.accepted)
    }

    /// A torrent stream can be offered: torrents are turned on (the app shows the notice before
    /// the first one).
    pub fn torrents_usable(&self) -> bool {
        self.torrent_options().is_some_and(|o| o.enabled)
    }

    /// The network costs money (mobile data), as last reported by the app.
    pub fn is_metered(&self) -> bool {
        self.metered.load(Relaxed)
    }

    pub fn set_metered(&self, metered: bool) {
        self.metered.store(metered, Relaxed);
    }

    /// Torrent downloads of the built-in way have to wait for Wi-Fi now.
    pub fn torrents_need_wifi(&self) -> bool {
        self.is_metered() && !self.torrent_options().is_some_and(|o| o.mobile_data)
    }
}
