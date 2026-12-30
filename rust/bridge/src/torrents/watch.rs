//! A torrent's video that is played while it arrives. The player gets an address on this device
//! (`server.rs`); every `resolve_stream` makes a new one, so that a player that closes late does
//! not end the video of the player that was opened after it (`Torrents::release`).

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use fastdl::torrent::TorrentRequest;
use librqbit::FileStream;
use tokio::io::AsyncReadExt;
use tokio::sync::{watch as signal, Notify};

use super::{hash_of, internal, pick, server, when_ready, Lease, NotReady, Ready, Stage, Torrents, NOBODY};
use crate::ctx::runtime;
use crate::types::*;

/// Most addresses kept (each is a few bytes; the app gives them back).
const MAX_WATCHES: usize = 20;

pub(super) struct Watch {
    pub hash: String,
    trackers: Vec<String>,
    pub file: usize,
    pub len: u64,
    pub mime: &'static str,
    /// None: the player has not read for long, the torrent is closed until it does.
    lease: Mutex<Option<Lease>>,
    /// When the player last read something.
    used: Mutex<Instant>,
    /// Connections of the player.
    pub open: AtomicUsize,
    /// Where in the video the player has read last.
    pub read_to: AtomicU64,
    /// Where it began to read last (not: a look at the end of the file, where many have their index).
    pub from: AtomicU64,
    /// The player's next request finds out soon whether anybody sends again.
    pub silent: AtomicBool,
    /// The start of the video, asked for until the player reads by itself.
    head: Mutex<Option<FileStream>>,
    /// The video, while the player reads it without the server.
    #[cfg(not(any(target_os = "android", target_os = "ios")))]
    reader: Mutex<Option<super::read::Open>>,
    /// True: it was given back.
    pub ended: signal::Sender<bool>,
    /// The player's connections end, and it asks again (`connect_anew`).
    pub anew: Notify,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl Watch {
    pub fn touch(&self) {
        *lock(&self.used) = Instant::now();
    }

    /// The player asks for the video from `from` on.
    pub fn reads_from(&self, from: u64) {
        self.read_to.store(from, SeqCst);
        if self.len - from >= start_bytes(self.len) {
            self.from.store(from, SeqCst);
        }
    }

    /// The player reads by itself now.
    pub fn started(&self) {
        lock(&self.head).take();
    }

    #[cfg(not(any(target_os = "android", target_os = "ios")))]
    pub fn reader(&self) -> MutexGuard<'_, Option<super::read::Open>> {
        lock(&self.reader)
    }

    /// Nothing is read of it any more.
    fn close(&self) {
        self.started();
        #[cfg(not(any(target_os = "android", target_os = "ios")))]
        self.reader().take();
        lock(&self.lease).take();
    }

    /// Its connections end, and the torrent is not needed for it any more.
    pub fn end(&self) {
        self.ended.send_replace(true);
        self.close();
    }

    /// The torrent is closed, and opened again when the player asks for more.
    pub fn connect_anew(&self) {
        self.close();
        self.anew.notify_waiters();
    }

    /// A player that is paused for long needs nobody to be connected meanwhile.
    pub fn rest_if_idle(&self, limit: Duration) {
        if self.open.load(SeqCst) == 0 && lock(&self.used).elapsed() >= limit {
            self.close();
        }
    }
}

/// About what a player has to have before it shows the first picture: two to three seconds of a
/// video of usual length.
pub(super) fn start_bytes(len: u64) -> u64 {
    (len / 1000).clamp(2_000_000, 16_000_000).min(len)
}

fn mime(extension: Option<&str>) -> &'static str {
    match extension {
        Some("mkv") => "video/x-matroska",
        Some("webm") => "video/webm",
        Some("mp4" | "m4v") => "video/mp4",
        Some("mov") => "video/quicktime",
        Some("avi" | "divx") => "video/x-msvideo",
        Some("ts" | "m2ts") => "video/mp2t",
        Some("mpg" | "mpeg" | "vob") => "video/mpeg",
        _ => "application/octet-stream",
    }
}

impl NotReady {
    fn error(self) -> CoreError {
        match self {
            NotReady::Nobody => CoreError::network(NOBODY),
            NotReady::Failed(m) => CoreError::unsupported(m),
        }
    }
}

/// Waits for `work`, which needs the bytes of `file` from `at` on. None: nothing at all was received
/// for the torrent for `silence`, or for twice as long nothing of what the player waits for (another
/// file of the torrent may still arrive).
pub(super) async fn unless_silent<T>(ready: &Ready, silence: Duration, file: usize, at: u64, work: impl Future<Output = T>) -> Option<T> {
    let mut work = std::pin::pin!(work);
    let arrived = || ready.handle.arrived_ahead(file, at, start_bytes(ready.files[file].len));
    let mut received = ready.received();
    let mut since = Instant::now();
    let mut there = arrived();
    let mut there_since = since;
    loop {
        tokio::select! {
            r = &mut work => return Some(r),
            _ = tokio::time::sleep(silence.min(Duration::from_secs(1))) => {
                let now = ready.received();
                if now != received {
                    received = now;
                    since = Instant::now();
                } else if since.elapsed() >= silence {
                    return None;
                }
                let now = arrived();
                if now != there {
                    there = now;
                    there_since = Instant::now();
                } else if there_since.elapsed() >= silence * 2 {
                    return None;
                }
            }
        }
    }
}

impl Torrents {
    /// An address for the player. Returns when the first bytes of the video are there, or with
    /// the reason why it cannot be watched. Dropping the future stops the search.
    pub async fn watch(self: &Arc<Self>, req: &TorrentRequest) -> CoreResult<PlayableStream> {
        loop {
            let naps = self.naps();
            let found = self.find_video(req).await;
            // (It may only look as if nobody had answered.)
            if found.is_ok() || self.naps() == naps || !self.ctx.torrents_on() {
                return found;
            }
        }
    }

    async fn find_video(self: &Arc<Self>, req: &TorrentRequest) -> CoreResult<PlayableStream> {
        let hash = hash_of(&req.info_hash).ok_or_else(|| CoreError::unsupported("This torrent link is not valid"))?;
        let lease = self.lease(&hash, &req.trackers, self.rules.linger);
        let ready = lease.ready(self.rules.silence).await.map_err(NotReady::error)?;
        let file = pick::pick(&ready.files, req).ok_or_else(|| CoreError::unsupported("This torrent has no video file"))?;
        let len = ready.files[file].len;
        self.make_room(len.saturating_sub(ready.have(file))).await.map_err(CoreError::storage)?;
        self.folders.mark_watched(&hash);
        let mut head = ready.handle.clone().stream_from(file, 0).await.map_err(|_| internal("the video cannot be opened"))?;
        match unless_silent(&ready, self.rules.silence, file, 0, head.read_u8()).await {
            None => return Err(CoreError::network(NOBODY)),
            Some(Err(_)) => return Err(internal("the video cannot be read")),
            Some(Ok(_)) => {}
        }
        let start = || async {
            #[cfg(not(any(target_os = "android", target_os = "ios")))]
            super::read::serves(self);
            server::start(self.clone()).await
        };
        let server = self.server.get_or_try_init(start).await.map_err(|_| internal("no local address"))?;
        let extension = ready.files[file].extension();
        let watch = Arc::new(Watch {
            hash,
            trackers: req.trackers.clone(),
            file,
            len,
            mime: mime(extension.as_deref()),
            lease: Mutex::new(Some(lease)),
            used: Mutex::new(Instant::now()),
            open: AtomicUsize::new(0),
            read_to: AtomicU64::new(0),
            from: AtomicU64::new(0),
            silent: AtomicBool::new(false),
            head: Mutex::new(Some(head)),
            #[cfg(not(any(target_os = "android", target_os = "ios")))]
            reader: Mutex::new(None),
            ended: signal::channel(false).0,
            anew: Notify::new(),
        });
        let id = {
            let mut st = self.lock();
            // (Turned off while this was looking: `turn_off` has not seen this one.)
            if !self.ctx.torrents_on() {
                drop(st);
                return Err(CoreError::unsupported("Torrents are off"));
            }
            let id = st.next_watch;
            st.next_watch += 1;
            if st.watches.len() >= MAX_WATCHES {
                let oldest = st.watches.iter().filter(|(_, w)| w.open.load(SeqCst) == 0).map(|(id, _)| *id).min();
                oldest.map(|id| st.watches.remove(&id));
            }
            st.watches.insert(id, watch);
            id
        };
        // (No file name: players write addresses into the system's log.)
        let url = server.url(id, &format!("video.{}", extension.as_deref().unwrap_or("bin")));
        Ok(PlayableStream { url, headers: HashMap::new() })
    }

    pub(super) fn watch_of(&self, id: u64) -> Option<Arc<Watch>> {
        self.lock().watches.get(&id).cloned()
    }

    /// The torrent of a watch, opened again if the player was paused for long.
    pub(super) async fn torrent_of(&self, w: &Watch, limit: Duration) -> Option<Arc<Ready>> {
        // (`lease` locks the state: never while a watch is locked.)
        let open = lock(&w.lease).as_ref().filter(|l| !l.slot.is_broken()).map(|l| l.slot.stage.subscribe());
        let stage = open.unwrap_or_else(|| {
            let lease = self.lease(&w.hash, &w.trackers, self.rules.linger);
            let stage = lease.slot.stage.subscribe();
            let before = lock(&w.lease).replace(lease);
            drop(before);
            stage
        });
        match when_ready(stage, limit).await {
            Ok(ready) => Some(ready),
            Err(NotReady::Nobody) => None,
            Err(NotReady::Failed(_)) => {
                // The next request opens it again.
                let failed = lock(&w.lease).take();
                drop(failed);
                None
            }
        }
    }

    /// The player is done with this address (from `watch`): its connections end, and the
    /// torrent is closed soon. `finished`: the video was watched to its end, its data goes (only
    /// its own when another video of the torrent is being watched: the next episode of a season).
    /// Other addresses are ignored.
    pub fn release(&self, url: &str, finished: bool) {
        let Some(id) = self.server.get().and_then(|s| s.watch_in(url)) else { return };
        let watch = {
            let mut st = self.lock();
            let Some(w) = st.watches.remove(&id) else { return };
            let same_torrent = st.watches.values().filter(|o| o.hash == w.hash);
            let (others, same_file) = same_torrent.fold((0, false), |(n, same), o| (n + 1, same || o.file == w.file));
            if finished && others == 0 {
                self.folders.unmark_watched(&w.hash);
            } else {
                self.folders.mark_watched(&w.hash);
            }
            if let (true, true, false, Some(me)) = (finished, others > 0, same_file, self.me.upgrade()) {
                runtime().spawn(me.forget(w.hash.clone(), w.file));
            }
            w
        };
        watch.end();
    }

    /// Deletes the data of one file of a torrent that others still use, unless it is needed after
    /// all: else a season that is watched in one go would pile up on the device.
    async fn forget(self: Arc<Self>, hash: String, file: usize) {
        // (What was asked for last may still arrive.)
        tokio::time::sleep(self.rules.tick).await;
        let _ = tokio::task::spawn_blocking(move || {
            if self.queue_needs(&hash) != Some(false) {
                return;
            }
            let slot = {
                let st = self.lock();
                if st.watches.values().any(|w| w.hash == hash && w.file == file) {
                    return;
                }
                st.slots.get(&hash).cloned()
            };
            let stage = slot.map(|s| s.stage.borrow().clone());
            if let Some(Stage::Ready(ready)) = stage {
                if ready.store.delete(file).is_ok() {
                    let _ = ready.handle.forget_files(&HashSet::from([file]));
                }
            }
        })
        .await;
    }

    /// Somebody is watching this file.
    pub(super) fn is_watched(&self, hash: &str, file: usize) -> bool {
        self.lock().watches.values().any(|w| w.hash == hash && w.file == file && lock(&w.lease).is_some())
    }
}
