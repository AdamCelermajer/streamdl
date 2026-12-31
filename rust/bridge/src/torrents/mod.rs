//! The torrent engine: plain torrents (an info hash from an addon). The
//! work with other people's devices is done by `rust/librqbit`; here is what StreamDL needs
//! around it (docs/CONTRACT.md 5.4).
//!
//! - `mod.rs`: which torrents are open. A torrent is opened for its first user (somebody watches
//!   it, or downloads a file of it) and closed when the last one is gone: right after a
//!   download, half a minute after watching (the player may come back). Closed means: nothing is
//!   received or sent for it any more. The library itself runs only while it is needed.
//! - `watch.rs`: a video that is played while it arrives, through an address on this device
//!   (`http://127.0.0.1:...`, `server.rs`).
//! - `engine.rs`: the downloads, as an `Engine` of the download queue.
//! - `people.rs`: who sent something, for the next time.
//! - `store.rs`: the files; `pick.rs`: which file of a torrent is the video.
//!
//! What is on the disk stays while the download queue needs it. What was only watched goes when
//! the video was watched to its end, else a day later (`Rules::keep_watched`). Of a video that does not
//! fit on the disk only the part around the player is there (`Torrents::room_to_watch`).
//!
//! Never logged: names, info hashes, addresses.

mod engine;
mod people;
mod pick;
#[cfg(not(any(target_os = "android", target_os = "ios")))]
mod read;
mod server;
mod store;
mod watch;

#[cfg(test)]
mod tests;

use std::collections::{HashMap, HashSet};
use std::num::NonZeroU32;
use std::panic::AssertUnwindSafe;
use std::path::Path;
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use std::time::{Duration, Instant, SystemTime};

use fastdl::torrent::TorrentRequest;
use futures::FutureExt;
use librqbit::api::TorrentIdOrHash;
use librqbit::dht::{DhtPersistenceConfig, Id20};
use librqbit::limits::LimitsConfig;
use librqbit::{AddTorrent, AddTorrentOptions, DhtSessionConfig, ManagedTorrent, ManagedTorrentState, PeerConnectionOptions, Session, SessionOptions};
use tokio::sync::{watch as signal, Notify};
use tokio::task::JoinHandle;
use url::Url;

use crate::ctx::{runtime, Ctx};
use crate::offline::paths;
use crate::stremio::{is_local, is_local_ip};
use crate::types::*;

pub(crate) use engine::{TorrentEngine, FIRST_ID};
use people::People;
use pick::TorrentFile;
#[cfg(not(any(target_os = "android", target_os = "ios")))]
pub(crate) use read::{is_ours, read};
use store::{Folders, HaveFiles, Store};

/// Said when no one was found, or no one sends anything.
const NOBODY: &str = "Nobody is sharing this video right now. Pick a stream with more seeders.";

/// Used when the addon names no tracker (most name some).
const TRACKERS: [&str; 6] = [
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
    "https://tracker.gbitt.info:443/announce",
];

/// A tracker on the web is asked again after this long (the usual time).
const TRACKER_INTERVAL: Duration = Duration::from_secs(30 * 60);
/// More are not asked: a list of thousands would make everybody's phone flood somebody's server.
const MAX_TRACKERS: usize = 30;

const MB: u64 = 1024 * 1024;

/// The engine's times and limits (shorter in the tests).
#[derive(Clone)]
pub(crate) struct Rules {
    /// The public directory of who shares what (DHT), and `TRACKERS`.
    pub public: bool,
    /// No byte for this long: the player gets an error, a download says that it waits.
    pub silence: Duration,
    /// No byte for this long: a download fails.
    pub give_up: Duration,
    /// A torrent stays open this long after it was watched.
    pub linger: Duration,
    /// The player has not read for this long (paused): the torrent is closed until it does.
    pub idle_player: Duration,
    /// The library is stopped after this long without a torrent.
    pub idle_session: Duration,
    /// How often all that is looked at.
    pub tick: Duration,
    /// Nothing was looked at for this long: the system had stopped the app meanwhile (`naps`).
    pub asleep: Duration,
    /// What was watched, not to its end, stays this long...
    pub keep_watched: Duration,
    /// ...and at most this much of it, the newest first: a quarter of the disk's free room, and never more than this.
    pub keep_bytes: u64,
    /// Room that has to stay free on the disk. (At least a third of it at any moment, beside a video that
    /// does not fit on it: such a video gives its room back.)
    pub spare_bytes: u64,
    /// The people of an open torrent are remembered for the first time after this long, and when it is closed.
    pub remember_after: Duration,
    /// How long the parts of such a video are at least. (Its other sizes follow from this one: `watch.rs`.)
    pub part_bytes: u64,
    /// The size of a made-up disk that has only the torrents.
    #[cfg(test)]
    pub disk: Option<Arc<std::sync::atomic::AtomicU64>>,
}

impl Default for Rules {
    fn default() -> Self {
        Rules {
            public: true,
            silence: Duration::from_secs(60),
            give_up: Duration::from_secs(600),
            linger: Duration::from_secs(30),
            idle_player: Duration::from_secs(300),
            idle_session: Duration::from_secs(300),
            tick: Duration::from_secs(5),
            asleep: Duration::from_secs(20),
            keep_watched: Duration::from_secs(24 * 3600),
            keep_bytes: 4096 * MB,
            spare_bytes: 300 * MB,
            remember_after: Duration::from_secs(60),
            part_bytes: 8 * MB,
            #[cfg(test)]
            disk: None,
        }
    }
}

/// The addon names the trackers, or a stranger whose link it passes on. Only real ones: nothing in
/// the home network or on this device, which would get requests from the inside.
fn tracker_allowed(tracker: &str, public: bool) -> bool {
    let Ok(url) = Url::parse(tracker) else { return false };
    matches!(url.scheme(), "udp" | "http" | "https") && url.has_host() && !(public && is_local(&url))
}

fn outside_only(public: bool) -> reqwest::redirect::Policy {
    reqwest::redirect::Policy::custom(move |attempt| match () {
        _ if public && is_local(attempt.url()) => attempt.error("a redirect into the home network"),
        _ if attempt.previous().len() >= 3 => attempt.error("too many redirects"),
        _ => attempt.follow(),
    })
}

/// Names of trackers that turn out to be in the home network are not found.
struct Outside {
    public: bool,
}

impl reqwest::dns::Resolve for Outside {
    fn resolve(&self, name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        let public = self.public;
        Box::pin(async move {
            let found: Vec<std::net::SocketAddr> =
                tokio::net::lookup_host((name.as_str(), 0)).await?.filter(|a| !(public && is_local_ip(a.ip()))).collect();
            if found.is_empty() {
                return Err("no address on the internet".into());
            }
            Ok(Box::new(found.into_iter()) as reqwest::dns::Addrs)
        })
    }
}

/// The settings of the public directory (DHT).
fn directory(data_dir: &Path) -> DhtSessionConfig {
    DhtSessionConfig {
        bootstrap_addrs: None,
        // Always a free one: without this it is the last one, and nothing opens while another app has that.
        port: Some(0),
        persistence: Some(DhtPersistenceConfig { dump_interval: None, config_filename: Some(data_dir.join("torrent-dht.json")) }),
    }
}

/// A torrent whose list of files is there.
struct Ready {
    handle: Arc<ManagedTorrent>,
    store: Arc<Store>,
    files: Vec<TorrentFile>,
    since: Instant,
    /// Its people were noted down since then (`people.rs`).
    remembered: AtomicBool,
}

impl Ready {
    /// Bytes of the file that are there and checked.
    fn have(&self, file: usize) -> u64 {
        self.handle.stats().file_progress.get(file).copied().unwrap_or(0)
    }

    /// The data of a file is not needed any more. Can take a moment.
    fn delete(&self, file: usize) {
        let _ = self.handle.forget_files_and(&HashSet::from([file]), || {
            let _ = self.store.delete(file);
            Ok(())
        });
    }

    /// Bytes received for the torrent since it was opened: changes while anybody sends.
    fn received(&self) -> u64 {
        self.handle.live().map(|l| l.stats_snapshot().fetched_bytes).unwrap_or(0)
    }
}

#[derive(Clone)]
enum Stage {
    /// Looking for people who have the list of files.
    Looking,
    Ready(Arc<Ready>),
    /// It cannot be used (the reason, for the user).
    Failed(String),
    /// It is closed. Whoever still needs it opens it again.
    Closed,
}

struct Users {
    count: usize,
    /// When it is closed, once nobody uses it.
    close_at: Instant,
}

/// An open torrent.
struct Slot {
    hash: String,
    stage: signal::Sender<Stage>,
    users: Mutex<Users>,
    /// The files that are downloaded whole: item id -> file.
    downloads: Mutex<HashMap<u64, usize>>,
    /// One change of the choice above at a time.
    choosing: tokio::sync::Mutex<()>,
    opening: Mutex<Option<JoinHandle<()>>>,
}

impl Slot {
    fn users(&self) -> MutexGuard<'_, Users> {
        self.users.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// It has to be opened again to be of use: it could not be opened, or the library has given
    /// it up since (that is what it does when a file cannot be written or read: a full storage).
    fn is_broken(&self) -> bool {
        match &*self.stage.borrow() {
            Stage::Looking => false,
            Stage::Ready(r) => r.handle.with_state(|s| matches!(s, ManagedTorrentState::Error(_))),
            Stage::Failed(_) | Stage::Closed => true,
        }
    }

    fn is_closed(&self) -> bool {
        matches!(*self.stage.borrow(), Stage::Closed)
    }
}

/// Keeps a torrent open.
struct Lease {
    owner: Weak<Torrents>,
    slot: Arc<Slot>,
    linger: Duration,
}

impl Drop for Lease {
    fn drop(&mut self) {
        let last = {
            let mut u = self.slot.users();
            u.count -= 1;
            u.close_at = u.close_at.max(Instant::now() + self.linger);
            u.count == 0
        };
        if let (true, Some(owner)) = (last, self.owner.upgrade()) {
            owner.wake.notify_one();
        }
    }
}

enum NotReady {
    /// Nobody answered in time.
    Nobody,
    Failed(String),
}

impl Lease {
    /// The torrent, as soon as its list of files is there.
    async fn ready(&self, limit: Duration) -> Result<Arc<Ready>, NotReady> {
        when_ready(self.slot.stage.subscribe(), limit).await
    }
}

async fn when_ready(mut stage: signal::Receiver<Stage>, limit: Duration) -> Result<Arc<Ready>, NotReady> {
    let wait = stage.wait_for(|s| !matches!(s, Stage::Looking));
    match tokio::time::timeout(limit, wait).await.map(|r| r.map(|s| s.clone())) {
        Err(_) | Ok(Ok(Stage::Looking)) => Err(NotReady::Nobody),
        Ok(Ok(Stage::Ready(r))) => Ok(r),
        Ok(Ok(Stage::Failed(m))) => Err(NotReady::Failed(m)),
        Ok(Ok(Stage::Closed) | Err(_)) => Err(NotReady::Failed("The torrent was closed".into())),
    }
}

struct State {
    /// By info hash (40 hex characters).
    slots: HashMap<String, Arc<Slot>>,
    /// Torrents being closed, or whose folder is being removed: true when done. A torrent is
    /// opened again only after that.
    closing: HashMap<String, signal::Receiver<bool>>,
    watches: HashMap<u64, Arc<watch::Watch>>,
    next_watch: u64,
    /// `keep_house` runs.
    kept: bool,
    last_used: Instant,
    /// When `keep_house` last looked, by the clock on the wall: the other one can stop with the app.
    looked: SystemTime,
    /// How often the system had stopped the app since, and what `wake_up` has seen of that.
    naps: u32,
    woken: u32,
}

type InQueue = Box<dyn Fn() -> Option<HashSet<String>> + Send + Sync>;

pub(crate) struct Torrents {
    me: Weak<Torrents>,
    ctx: Arc<Ctx>,
    rules: Rules,
    folders: Folders,
    people: People,
    state: Mutex<State>,
    session: tokio::sync::Mutex<Option<Arc<Session>>>,
    server: tokio::sync::OnceCell<server::Address>,
    wake: Notify,
    /// The info hashes the download queue needs (`set_queue`).
    in_queue: OnceLock<InQueue>,
}

/// 40 hex characters, also from the short form (32 letters). None: not an info hash.
pub(crate) fn hash_of(info_hash: &str) -> Option<String> {
    let h = info_hash.trim();
    Id20::from_str(h).or_else(|_| Id20::from_str(&h.to_ascii_uppercase())).ok().map(|id| id.as_string())
}

/// An app on iOS begins with room for 256 files and connections, and up to 60 people send for each torrent.
#[cfg(target_os = "ios")]
fn room_for_connections() {
    // SAFETY: plain numbers, in a struct that is here.
    unsafe {
        let mut room: libc::rlimit = std::mem::zeroed();
        if libc::getrlimit(libc::RLIMIT_NOFILE, &mut room) == 0 && room.rlim_cur < 4096 {
            room.rlim_cur = room.rlim_max.min(4096);
            libc::setrlimit(libc::RLIMIT_NOFILE, &room);
        }
    }
}

fn internal(what: &str) -> CoreError {
    CoreError::internal(format!("the torrent engine failed: {what}"))
}

impl Torrents {
    pub fn new(ctx: Arc<Ctx>, rules: Rules) -> Arc<Torrents> {
        // (Not in a folder that other installations of the app may use as well.)
        let before = ctx.config.library_roots.iter().map(Path::new).filter(|r| *r != ctx.downloads_dir && !paths::is_shared(r));
        let folders = Folders::new(paths::torrents_root(&ctx.downloads_dir), before.map(paths::torrents_root).collect());
        Arc::new_cyclic(|me| Torrents {
            me: me.clone(),
            people: People::new(ctx.data_dir.join("torrent-people")),
            ctx,
            rules,
            folders,
            state: Mutex::new(State {
                slots: HashMap::new(),
                closing: HashMap::new(),
                watches: HashMap::new(),
                next_watch: 1,
                kept: false,
                last_used: Instant::now(),
                looked: SystemTime::now(),
                naps: 0,
                woken: 0,
            }),
            session: tokio::sync::Mutex::new(None),
            server: tokio::sync::OnceCell::new(),
            wake: Notify::new(),
            in_queue: OnceLock::new(),
        })
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// `in_queue` tells which torrents (info hashes) have an unfinished download: their data
    /// stays. None: not known in this run, everything stays. Then what is not needed goes.
    /// (Never called with a lock of this module held.)
    pub fn set_queue(self: &Arc<Self>, in_queue: impl Fn() -> Option<HashSet<String>> + Send + Sync + 'static) {
        let _ = self.in_queue.set(Box::new(in_queue));
        let me = self.clone();
        runtime().spawn_blocking(move || me.sweep(me.rules.keep_bytes));
    }

    // ---- open torrents -----------------------------------------------------------------------

    /// Opens the torrent, or shares the open one. `hash` as from `hash_of`.
    fn lease(&self, hash: &str, trackers: &[String], linger: Duration) -> Lease {
        let me = self.me.upgrade().expect("in use");
        let mut st = self.lock();
        if st.slots.get(hash).is_some_and(|s| s.is_broken()) {
            me.close(&mut st, hash);
        }
        let slot = match st.slots.get(hash) {
            Some(slot) => slot.clone(),
            None => {
                let slot = Arc::new(Slot {
                    hash: hash.to_string(),
                    stage: signal::channel(Stage::Looking).0,
                    users: Mutex::new(Users { count: 0, close_at: Instant::now() }),
                    downloads: Mutex::default(),
                    choosing: tokio::sync::Mutex::new(()),
                    opening: Mutex::new(None),
                });
                let after = st.closing.get(hash).cloned();
                let task = runtime().spawn(me.clone().open(slot.clone(), trackers.to_vec(), after));
                *slot.opening.lock().unwrap_or_else(|e| e.into_inner()) = Some(task);
                st.slots.insert(hash.to_string(), slot.clone());
                slot
            }
        };
        slot.users().count += 1;
        st.last_used = Instant::now();
        if !st.kept {
            st.kept = true;
            st.looked = SystemTime::now();
            runtime().spawn(me.keep_house());
        }
        Lease { owner: self.me.clone(), slot, linger }
    }

    async fn open(self: Arc<Self>, slot: Arc<Slot>, trackers: Vec<String>, after: Option<signal::Receiver<bool>>) {
        if let Some(mut closed) = after {
            let _ = closed.wait_for(|done| *done).await;
        }
        // (A panic in the library must not leave everybody waiting for this torrent.)
        let opened = AssertUnwindSafe(self.open_now(&slot.hash, &trackers)).catch_unwind().await;
        let stage = match opened.unwrap_or_else(|_| Err(anyhow::anyhow!("a panic"))) {
            Ok(ready) => Stage::Ready(Arc::new(ready)),
            Err(e) => {
                // (No details of the torrent in the log.)
                log::warn!("opening a torrent failed");
                log::debug!("the reason: {}", e.root_cause());
                Stage::Failed("This torrent cannot be opened".into())
            }
        };
        slot.stage.send_replace(stage);
    }

    async fn open_now(&self, hash: &str, trackers: &[String]) -> anyhow::Result<Ready> {
        let session = self.session().await?;
        let mut trackers: Vec<String> =
            trackers.iter().filter(|t| tracker_allowed(t, self.rules.public)).take(MAX_TRACKERS).cloned().collect();
        if trackers.is_empty() && self.rules.public {
            trackers = TRACKERS.map(String::from).to_vec();
        }
        let store = Store::new(self.folders.of(hash), self.rules.part_bytes);
        let people = self.people.of(hash);
        let options = || AddTorrentOptions {
            // Nothing by itself: a stream asks for what it plays, a download for its file.
            only_files: Some(vec![]),
            overwrite: true,
            initial_peers: Some(people.clone()),
            output_folder: Some(self.folders.of(hash).to_string_lossy().into_owned()),
            storage_factory: Some(store.factory()),
            trackers: Some(trackers.clone()),
            peer_limit: Some(if self.ctx.is_metered() { 40 } else { 60 }),
            // Not what a web tracker wants: with "0 seconds" it was asked hundreds of times a second.
            force_tracker_interval: Some(TRACKER_INTERVAL),
            ..Default::default()
        };
        // The list of files is there from the last time: no need to look for it.
        let mut handle = None;
        if let Some(info) = self.folders.info(hash) {
            let added = session.add_torrent(AddTorrent::from_bytes(info), Some(options())).await;
            handle = added.ok().and_then(|a| a.into_handle()).filter(|h| h.info_hash().as_string() == hash);
            if handle.is_none() {
                self.folders.forget_info(hash);
            }
        }
        let handle = match handle {
            Some(h) => h,
            None => {
                let mut magnet = format!("magnet:?xt=urn:btih:{hash}");
                for t in &trackers {
                    magnet.extend(["&tr=", &percent_encoding::utf8_percent_encode(t, percent_encoding::NON_ALPHANUMERIC).to_string()]);
                }
                // (Waits until somebody has sent the list: `Lease::ready` has the limit.)
                session.add_torrent(AddTorrent::from_url(magnet), Some(options())).await?.into_handle().ok_or_else(|| anyhow::anyhow!("not added"))?
            }
        };
        handle.wait_until_initialized().await?;
        let files = handle.with_metadata(|m| {
            let file = |f: &librqbit::file_info::FileInfo| TorrentFile {
                path: f.relative_filename.to_string_lossy().replace('\\', "/"),
                len: f.len,
                padding: f.attrs.padding,
            };
            m.file_infos.iter().map(file).collect()
        })?;
        Ok(Ready { handle, store, files, since: Instant::now(), remembered: Default::default() })
    }

    /// The library, started when it is needed.
    async fn session(&self) -> anyhow::Result<Arc<Session>> {
        let mut session = self.session.lock().await;
        if let Some(s) = &*session {
            return Ok(s.clone());
        }
        std::fs::create_dir_all(self.folders.root())?;
        #[cfg(target_os = "ios")]
        room_for_connections();
        let options = SessionOptions {
            dht: self.rules.public.then(|| directory(&self.ctx.data_dir)),
            // No door is opened: the app connects to others, nobody connects to it. (The directory
            // has a UDP port of its own, for questions and answers about who has what.)
            listen: None,
            connect: Some(librqbit::ConnectionOptions {
                peer_opts: Some(PeerConnectionOptions { connect_timeout: Some(Duration::from_secs(4)), ..Default::default() }),
                ..Default::default()
            }),
            ratelimits: LimitsConfig { upload_bps: Some(self.upload_limit()), download_bps: None },
            // For trackers. Its own name for the outside, like the library's towards other people.
            http_client: Some(
                fastdl::net::client_builder()
                    .user_agent(librqbit::client_name_and_version())
                    .connect_timeout(Duration::from_secs(10))
                    // (The library reads an answer to its end, whatever its size: not for long, and nothing unpacked.)
                    .timeout(Duration::from_secs(20))
                    .no_gzip()
                    .dns_resolver(Arc::new(Outside { public: self.rules.public }))
                    .redirect(outside_only(self.rules.public))
                    .build()?,
            ),
            bitv_factory: Some(Arc::new(HaveFiles(self.folders.clone()))),
            // (The people of the tests are on this machine.)
            no_local_peers: self.rules.public,
            ..Default::default()
        };
        let s = Session::new_with_opts(self.folders.root().to_path_buf(), options).await?;
        *session = Some(s.clone());
        Ok(s)
    }

    /// Something has to be given back, or nobody sends for long; but it must not fill the line,
    /// and little on mobile data.
    fn upload_limit(&self) -> NonZeroU32 {
        NonZeroU32::new(if self.ctx.is_metered() { 30 } else { 200 } * 1024).expect("not zero")
    }

    /// The user does not want torrents any more: what is open ends now, also a video that is
    /// being watched. (The downloads have left already.)
    pub fn turn_off(self: &Arc<Self>) {
        let mut st = self.lock();
        let watches = std::mem::take(&mut st.watches);
        for hash in st.slots.keys().cloned().collect::<Vec<_>>() {
            self.close(&mut st, &hash);
        }
        // (The end of a lease locks the state.)
        drop(st);
        watches.into_values().for_each(|w| w.end());
        self.people.forget();
    }

    /// Closes a torrent (with the state locked): it leaves the list now, the rest follows.
    fn close(self: &Arc<Self>, st: &mut State, hash: &str) {
        let Some(slot) = st.slots.remove(hash) else { return };
        let was = slot.stage.send_replace(Stage::Closed);
        // (A player that is paused for long comes back to its video.)
        let watched: HashSet<usize> = st.watches.values().filter(|w| w.hash == hash).map(|w| w.file).collect();
        let (me, hash) = (self.clone(), hash.to_string());
        self.shut(st, &hash.clone(), async move {
            let opening = slot.opening.lock().unwrap_or_else(|e| e.into_inner()).take();
            if let Some(task) = opening {
                task.abort();
                let _ = task.await;
            }
            if let Stage::Ready(ready) = was {
                let (me, hash) = (me.clone(), hash.clone());
                let _ = tokio::task::spawn_blocking(move || {
                    me.remember(&hash, &ready);
                    ready.store.in_parts().into_iter().filter(|f| !watched.contains(f)).for_each(|f| ready.delete(f));
                })
                .await;
            }
            let session = me.session.lock().await.clone();
            if let (Some(session), Ok(id)) = (session, Id20::from_str(&hash)) {
                let _ = session.delete(TorrentIdOrHash::Hash(id), false).await;
            }
            slot.stage.send_replace(Stage::Closed);
            drop(slot);
            let me2 = me.clone();
            let _ = tokio::task::spawn_blocking(move || {
                if me2.queue_needs(&hash) == Some(false) && me2.folders.watched_ago(&hash).is_none() {
                    me2.folders.remove(&hash);
                }
            })
            .await;
        });
    }

    /// Notes down who sent something of an open torrent. Can take a moment.
    fn remember(&self, hash: &str, ready: &Ready) {
        if let Some(live) = ready.handle.live().filter(|_| self.ctx.torrents_on()) {
            self.people.remember(hash, live.who_sent());
        }
    }

    /// (Also while it is open: an app can end at any time.)
    async fn remember_people(self: &Arc<Self>) {
        let is_due = |r: &Ready| r.since.elapsed() >= self.rules.remember_after && !r.remembered.swap(true, SeqCst);
        let due: Vec<_> = {
            let st = self.lock();
            let ready = |s: &Arc<Slot>| match &*s.stage.borrow() {
                Stage::Ready(r) if is_due(r) => Some((s.hash.clone(), r.clone())),
                _ => None,
            };
            st.slots.values().filter_map(ready).collect()
        };
        if !due.is_empty() {
            let me = self.clone();
            let _ = tokio::task::spawn_blocking(move || due.iter().for_each(|(hash, ready)| me.remember(hash, ready))).await;
        }
    }

    /// Runs `work` on a torrent that is not open. Whoever opens it, or closes it again, waits
    /// for that (`State::closing`).
    fn shut(self: &Arc<Self>, st: &mut State, hash: &str, work: impl std::future::Future<Output = ()> + Send + 'static) {
        let (done, wait) = signal::channel(false);
        let before = st.closing.insert(hash.to_string(), wait.clone());
        let (me, hash) = (self.clone(), hash.to_string());
        runtime().spawn(async move {
            if let Some(mut before) = before {
                let _ = before.wait_for(|done| *done).await;
            }
            work.await;
            done.send_replace(true);
            let mut st = me.lock();
            if st.closing.get(&hash).is_some_and(|w| w.same_channel(&wait)) {
                st.closing.remove(&hash);
            }
        });
    }

    /// Closes what nobody uses, and stops the library when nothing was open for a while.
    async fn keep_house(self: Arc<Self>) {
        loop {
            tokio::select! {
                _ = self.wake.notified() => {}
                _ = tokio::time::sleep(self.rules.tick) => {}
            }
            self.naps();
            self.drop_watched_parts().await;
            self.remember_people().await;
            let idle = {
                let mut st = self.lock();
                for w in st.watches.values() {
                    w.rest_if_idle(self.rules.idle_player);
                }
                let now = Instant::now();
                let unused = |s: &Arc<Slot>| {
                    let u = s.users();
                    u.count == 0 && u.close_at <= now
                };
                let close: Vec<String> = st.slots.values().filter(|s| unused(s)).map(|s| s.hash.clone()).collect();
                for hash in close {
                    self.close(&mut st, &hash);
                }
                if !st.slots.is_empty() || !st.closing.is_empty() {
                    st.last_used = now;
                }
                st.last_used.elapsed() >= self.rules.idle_session
            };
            let mut session = self.session.lock().await;
            if let Some(s) = &*session {
                s.ratelimits.set_upload_bps(Some(self.upload_limit()));
            }
            if !idle {
                continue;
            }
            {
                let mut st = self.lock();
                if !st.slots.is_empty() {
                    continue;
                }
                st.kept = false;
            }
            if let Some(s) = session.take() {
                s.stop().await;
            }
            drop(session);
            let me = self.clone();
            let _ = tokio::task::spawn_blocking(move || me.sweep(me.rules.keep_bytes)).await;
            return;
        }
    }

    // ---- after the system had stopped the app (iOS) ------------------------------------------

    /// How often the system had stopped the app while torrents were open. When this number has changed, time that
    /// has passed says nothing about the people who share.
    fn naps(&self) -> u32 {
        let mut st = self.lock();
        if st.kept && st.looked.elapsed().is_ok_and(|gap| gap >= self.rules.asleep) {
            st.naps += 1;
        }
        st.looked = SystemTime::now();
        st.naps
    }

    /// The app is on screen again. An iPhone stops an app soon after another one is opened, and may take its
    /// connections, also the server's on this device: then all are made anew. Videos and downloads go on
    /// where they were.
    pub async fn wake_up(self: &Arc<Self>) {
        let served = match self.server.get() {
            Some(server) => server.is_there().await || server.open_again().await,
            None => true,
        };
        let naps = self.naps();
        let napped = std::mem::replace(&mut self.lock().woken, naps) != naps;
        if napped || !served {
            self.connect_anew().await;
        }
    }

    async fn connect_anew(self: &Arc<Self>) {
        // (Held to the end: what is opened again meanwhile waits for the new one.)
        let mut session = self.session.lock().await;
        let watches: Vec<_> = {
            let mut st = self.lock();
            for hash in st.slots.keys().cloned().collect::<Vec<_>>() {
                self.close(&mut st, &hash);
            }
            st.watches.values().cloned().collect()
        };
        watches.iter().for_each(|w| w.connect_anew());
        if let Some(s) = session.take() {
            s.stop().await;
        }
    }

    // ---- data on the disk --------------------------------------------------------------------

    fn queue_needs(&self, hash: &str) -> Option<bool> {
        self.in_queue.get().and_then(|f| f()).map(|q| q.contains(hash))
    }

    /// Removes the data no one needs: of torrents that are neither open, nor in the download
    /// queue, nor watched lately. Of the last kind `keep` bytes stay, the newest first. (Parts of a video
    /// that did not fit are of no use when nobody watches it.)
    fn sweep(self: &Arc<Self>, keep: u64) {
        let Some(queue) = self.in_queue.get().and_then(|f| f()) else { return };
        let playing: HashSet<String> = self.lock().watches.values().map(|w| w.hash.clone()).collect();
        let useful = |hash: &String| playing.contains(hash) || !self.folders.has_parts(hash);
        let mut watched = Vec::new();
        for hash in self.folders.hashes().into_iter().filter(|h| !queue.contains(h)) {
            match self.folders.watched_ago(&hash) {
                Some(ago) if ago < self.rules.keep_watched && useful(&hash) => watched.push((ago, hash)),
                _ => self.clear(&hash),
            }
        }
        watched.sort();
        let sizes: Vec<u64> = watched.iter().map(|(_, hash)| self.folders.size(hash)).collect();
        // (Free, if none of it were there.)
        let mut left = keep.min(sizes.iter().fold(self.free(), |sum, size| sum.saturating_add(*size)) / 4);
        for ((_, hash), size) in watched.into_iter().zip(sizes) {
            match left.checked_sub(size) {
                Some(l) => left = l,
                None => self.clear(&hash),
            }
        }
    }

    /// Removes the data of a torrent that is not open.
    fn clear(self: &Arc<Self>, hash: &str) {
        let mut st = self.lock();
        if st.slots.contains_key(hash) || st.closing.contains_key(hash) {
            return;
        }
        let (folders, h) = (self.folders.clone(), hash.to_string());
        self.shut(&mut st, hash, async move {
            let _ = tokio::task::spawn_blocking(move || folders.remove(&h)).await;
        });
    }

    /// A download of this torrent is finished or was cancelled: its data goes, unless another
    /// download needs it or it is being watched. Waits until it is gone.
    pub async fn discard(self: &Arc<Self>, info_hash: &str) {
        let Some(hash) = hash_of(info_hash) else { return };
        if self.queue_needs(&hash) != Some(false) {
            return;
        }
        let gone = {
            let mut st = self.lock();
            if st.watches.values().any(|w| w.hash == hash) {
                return;
            }
            self.folders.unmark_watched(&hash);
            match st.slots.get(&hash) {
                // (Its last user is about to go: it is tidied up then.)
                Some(s) if s.users().count > 0 => {}
                Some(_) => self.close(&mut st, &hash),
                None => {
                    drop(st);
                    self.clear(&hash);
                    st = self.lock();
                }
            }
            st.closing.get(&hash).cloned()
        };
        if let Some(mut gone) = gone {
            let _ = tokio::time::timeout(Duration::from_secs(10), gone.wait_for(|done| *done)).await;
        }
    }

    /// Bytes that are free on the disk. (Not known: it is tried.)
    fn free(&self) -> u64 {
        #[cfg(test)]
        if let Some(disk) = &self.rules.disk {
            return disk.load(SeqCst).saturating_sub(self.folders.hashes().iter().map(|h| self.folders.size(h)).sum());
        }
        fastdl::platform::free_space(self.folders.root()).unwrap_or(u64::MAX)
    }

    /// Ok if `bytes` more fit on the disk and `spare` stay free. What was only watched makes room if it has to.
    async fn make_room(self: &Arc<Self>, bytes: u64, spare: u64) -> Result<(), String> {
        let need = bytes + spare;
        for last in [false, true] {
            let free = self.free();
            if free >= need {
                return Ok(());
            }
            if last {
                let gb = |b: u64| b as f64 / 1e9;
                return Err(format!("Not enough free space: this video needs {:.1} GB, {:.1} GB are free", gb(need), gb(free)));
            }
            let me = self.clone();
            let _ = tokio::task::spawn_blocking(move || me.sweep(0)).await;
            let clearing: Vec<_> = self.lock().closing.values().cloned().collect();
            for mut c in clearing {
                let _ = tokio::time::timeout(Duration::from_secs(10), c.wait_for(|done| *done)).await;
            }
        }
        Ok(())
    }

    // ---- for the app -------------------------------------------------------------------------

    /// How fetching this torrent goes. None: it is not open.
    pub fn status(&self, req: &TorrentRequest) -> Option<TorrentStatus> {
        let hash = hash_of(&req.info_hash)?;
        let slot = self.lock().slots.get(&hash)?.clone();
        let stage = slot.stage.borrow().clone();
        Some(match stage {
            Stage::Ready(r) => {
                let stats = r.handle.stats();
                let live = stats.live;
                let file = pick::pick(&r.files, req);
                // (The newest address: the player that was opened last.)
                let (read_to, from) = file.and_then(|file| {
                    let st = self.lock();
                    let newest = st.watches.iter().filter(|(_, w)| w.hash == hash && w.file == file).max_by_key(|(id, _)| **id);
                    newest.map(|(_, w)| (w.read_to.load(SeqCst), w.from.load(SeqCst)))
                }).unwrap_or_default();
                TorrentStatus {
                    found: true,
                    people: live.as_ref().map(|l| l.snapshot.peer_stats.live as i32).unwrap_or(0),
                    speed_bps: live.map(|l| l.download_speed.as_bytes() as i64).unwrap_or(0),
                    loaded: file.and_then(|f| stats.file_progress.get(f)).map_or(0, |b| *b as i64),
                    ahead: file.map_or(0, |f| r.handle.bytes_ahead(f, read_to) as i64),
                    start: file.map_or(0., |f| r.handle.arrived_ahead(f, from, watch::start_bytes(r.files[f].len))),
                    size: file.map_or(0, |f| r.files[f].len as i64),
                }
            }
            _ => TorrentStatus { found: false, people: 0, speed_bps: 0, loaded: 0, ahead: 0, start: 0., size: 0 },
        })
    }

    /// Ends everything now; what has arrived is noted down.
    pub async fn stop(self: &Arc<Self>) {
        loop {
            {
                let mut st = self.lock();
                st.watches.clear();
                for hash in st.slots.keys().cloned().collect::<Vec<_>>() {
                    self.close(&mut st, &hash);
                }
                if st.closing.is_empty() {
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        if let Some(s) = self.session.lock().await.take() {
            s.stop().await;
        }
    }
}
