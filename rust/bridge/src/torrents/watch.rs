//! A torrent's video that is played while it arrives. The player gets an address on this device
//! (`server.rs`); every `resolve_stream` makes a new one, so that a player that closes late does
//! not end the video of the player that was opened after it (`Torrents::release`).

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use fastdl::torrent::TorrentRequest;
use librqbit::{look_ahead, FileStream};
use tokio::io::AsyncReadExt;
use tokio::sync::{watch as signal, Notify};

use super::store::Part;
use super::{hash_of, internal, pick, server, when_ready, Lease, NotReady, Ready, Stage, Torrents, NOBODY};
use crate::ctx::runtime;
use crate::types::*;

/// Most addresses kept (each is a few bytes; the app gives them back).
const MAX_WATCHES: usize = 20;

/// Of a video that is kept in parts, in lengths of a part (`Rules::part_bytes`):
/// its first and its last bytes, where its index is, stay as long as it is open;
const ENDS: u64 = 2;
/// so much is fetched ahead of the player, on a disk that is nearly full and at most;
const AHEAD: std::ops::RangeInclusive<u64> = 6..=20;
/// so much of what it has just read goes last, for a jump back of some seconds.
const JUST_READ: u64 = 8;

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
    /// It did not fit on the disk (`Torrents::room_to_watch`).
    in_parts: bool,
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
    fn reads_from(&self, from: u64) {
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


/// The parts that can go, in this order: what a player has left behind, the longest ago first; what is far
/// ahead (from before a jump back), the furthest first; at last what it has just read. Never the ends of the
/// video, and what is fetched ahead of a player.
fn in_the_way(parts: Vec<Part>, at: &[u64], len: u64, ahead: u64, unit: u64) -> Vec<Part> {
    let mut can_go: Vec<_> = parts
        .into_iter()
        .filter(|p| p.bytes.start >= ENDS * unit && p.bytes.end + ENDS * unit <= len)
        .filter(|p| !at.iter().any(|at| p.bytes.end > *at && p.bytes.start <= at + ahead))
        .map(|p| {
            let behind = at.iter().filter(|at| **at >= p.bytes.end).map(|at| at - p.bytes.end).min();
            let before = at.iter().filter(|at| **at < p.bytes.start).map(|at| p.bytes.start - at).min();
            let turn = match (behind, before) {
                (Some(by), _) if by < JUST_READ * unit => (2, u64::MAX - by),
                // (Two players: it is still to come for the one that is before it.)
                (Some(by), None) => (0, u64::MAX - by),
                (_, by) => (1, u64::MAX - by.unwrap_or(0)),
            };
            (turn, p)
        })
        .collect();
    can_go.sort_by_key(|(turn, _)| *turn);
    can_go.into_iter().map(|(_, p)| p).collect()
}

/// The file is kept in parts from now on, and begins with nothing. False: it is downloaded.
async fn split(ready: &Arc<Ready>, file: usize) -> bool {
    let ready = ready.clone();
    let split = move || ready.handle.forget_files_and(&HashSet::from([file]), || Ok(ready.store.split(file)?));
    matches!(tokio::task::spawn_blocking(split).await, Ok(Ok(())))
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
        self.room_to_watch(&ready, &hash, file).await.map_err(CoreError::storage)?;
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
            in_parts: ready.store.is_in_parts(file),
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

    /// Room for a video that is watched. If there is enough it is kept whole, for a jump back or a download.
    /// Else it is kept in parts, and those that were watched go again (`drop_watched_parts`).
    async fn room_to_watch(self: &Arc<Self>, ready: &Arc<Ready>, hash: &str, file: usize) -> Result<(), String> {
        let (len, have, spare) = (ready.files[file].len, ready.have(file), self.rules.spare_bytes);
        let (part, in_parts) = (self.rules.part_bytes, ready.store.is_in_parts(file));
        if !in_parts {
            let whole = self.make_room(len.saturating_sub(have), spare).await;
            // What there is of it goes: not if another player reads it, or a download needs it.
            let used = self.lock().watches.values().any(|w| w.hash == hash && w.file == file);
            if whole.is_ok() || used || (have > 0 && self.queue_needs(hash) != Some(false)) {
                return whole;
            }
        }
        self.make_room((AHEAD.start() * part + self.around(ready)).min(len).saturating_sub(have), spare / 3).await?;
        if !in_parts && !split(ready, file).await {
            return Err("The video cannot be saved".into());
        }
        self.limit_ahead(ready, file);
        Ok(())
    }

    /// What there is of a video in parts beside what is ahead of the player: its two ends, and each of these
    /// places begins and ends in the middle of a part.
    fn around(&self, ready: &Ready) -> u64 {
        2 * ENDS * self.rules.part_bytes + 4 * ready.store.part_len()
    }

    /// As much is fetched ahead of the player as the disk has room for, up to what is usual: so much.
    fn limit_ahead(&self, ready: &Ready, file: usize) -> u64 {
        let there: u64 = ready.store.parts(file).iter().map(|p| p.bytes.end - p.bytes.start).sum();
        let room = self.free().saturating_add(there).saturating_sub(self.rules.spare_bytes / 3 + self.around(ready));
        let limit = look_ahead(ready.files[file].len).min(room.clamp(AHEAD.start() * self.rules.part_bytes, AHEAD.end() * self.rules.part_bytes));
        ready.handle.limit_look_ahead(file, limit);
        limit
    }

    /// Of the videos that are kept in parts, some parts go when the disk has no more room: first those that
    /// the player has left behind.
    pub(super) async fn drop_watched_parts(self: &Arc<Self>) {
        let open: Vec<(Arc<Ready>, Vec<(usize, u64)>)> = {
            let st = self.lock();
            let playing = |hash: &str| st.watches.values().filter(|w| w.hash == hash).map(|w| (w.file, w.read_to.load(SeqCst))).collect();
            let in_parts = |s: &Stage| match s {
                Stage::Ready(r) if !r.store.in_parts().is_empty() => Some(r.clone()),
                _ => None,
            };
            st.slots.values().filter_map(|s| Some((in_parts(&s.stage.borrow())?, playing(&s.hash)))).collect()
        };
        if open.is_empty() {
            return;
        }
        let me = self.clone();
        let _ = tokio::task::spawn_blocking(move || open.iter().for_each(|(ready, playing)| me.drop_parts(ready, playing))).await;
    }

    /// `playing`: the files of the torrent that are watched, and where the players are.
    fn drop_parts(&self, ready: &Ready, playing: &[(usize, u64)]) {
        // (Nothing is watched: the player may come back, or the torrent is closed soon.)
        if playing.is_empty() {
            return;
        }
        let drop = |file: usize, part: &Part| {
            // (A part of what a stream needs stays: a video that is just being opened has no player yet.)
            let gone = ready.handle.forget_pieces(part.pieces.clone(), || Ok(ready.store.delete_part(file, part)?));
            if matches!(gone, Ok(true)) { part.bytes.end - part.bytes.start } else { 0 }
        };
        for file in ready.store.in_parts() {
            let at: Vec<u64> = playing.iter().filter(|(f, _)| *f == file).map(|(_, at)| *at).collect();
            if at.is_empty() {
                ready.store.parts(file).iter().for_each(|p| _ = drop(file, p));
                continue;
            }
            let ahead = self.limit_ahead(ready, file);
            // (Counted, not asked again: a disk can take a moment to give the room back.)
            let mut free = self.free();
            if free >= self.rules.spare_bytes {
                continue;
            }
            for part in in_the_way(ready.store.parts(file), &at, ready.files[file].len, ahead, self.rules.part_bytes) {
                if free >= self.rules.spare_bytes {
                    break;
                }
                free += drop(file, &part);
            }
        }
    }

    /// The player asks for the video from `from` on.
    pub(super) fn reads_from(&self, w: &Watch, from: u64) {
        w.reads_from(from);
        // What it has left is in the way now. (After a look at the index it comes back.)
        if from + ENDS * self.rules.part_bytes < w.len {
            self.wake.notify_one();
        }
    }

    /// The player has read up to here.
    pub(super) fn has_read(&self, w: &Watch, to: u64) {
        w.touch();
        // (On a fast line a computer reads much in one `Rules::tick`.)
        if w.read_to.swap(to, SeqCst) / self.rules.part_bytes != to / self.rules.part_bytes {
            self.wake.notify_one();
        }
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
            Ok(ready) => {
                // (Its folder was removed while the player was paused.)
                if w.in_parts && ready.have(w.file) == 0 && !ready.store.is_in_parts(w.file) {
                    split(&ready, w.file).await;
                }
                Some(ready)
            }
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
        let (watch, closed) = {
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
            let closed = !st.slots.contains_key(&w.hash);
            (w, closed)
        };
        watch.end();
        // (It was paused for long. An open one is tidied up when it is closed.)
        if let (true, Some(me)) = (closed, self.me.upgrade()) {
            runtime().spawn_blocking(move || me.sweep(me.rules.keep_bytes));
        }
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
                ready.delete(file);
            }
        })
        .await;
    }

    /// Somebody is watching this file.
    pub(super) fn is_watched(&self, hash: &str, file: usize) -> bool {
        self.lock().watches.values().any(|w| w.hash == hash && w.file == file && lock(&w.lease).is_some())
    }
}

#[cfg(test)]
mod tests {
    use super::super::MB;
    use super::*;

    #[test]
    fn which_parts_go_first() {
        // A video of 1000 MB in parts of 10 MB, and all of it is there.
        let parts = || (0..100).map(|n| Part { number: n, bytes: n * 10 * MB..(n + 1) * 10 * MB, pieces: 0..0 }).collect();
        let order = |at: &[u64]| -> Vec<u64> {
            let at: Vec<u64> = at.iter().map(|at| at * MB).collect();
            in_the_way(parts(), &at, 1000 * MB, 100 * MB, 8 * MB).iter().map(|p| p.number).collect()
        };
        // Watched up to 505 MB: from the start on, then from the end on, at last the minute before.
        let wanted: Vec<u64> = (2..44).chain((61..98).rev()).chain(44..50).collect();
        assert_eq!(order(&[505]), wanted);
        // At the start, and at the end.
        assert_eq!(order(&[0]), (11..98).rev().collect::<Vec<_>>());
        assert_eq!(order(&[1000]), (2..98).collect::<Vec<_>>());
        // Two players: what is behind both of them goes first.
        let two = order(&[305, 705]);
        assert_eq!(two[..3], [2, 3, 4]);
        assert!(!two.iter().any(|n| (30..=40).contains(n) || (70..=80).contains(n)));
    }
}
