//! Downloads through the built-in torrent engine, as an `Engine` of the download queue
//! (`crate::downloads`): each item is one file of a torrent. The data arrives in the torrent's
//! folder (`store.rs`), so that it is shared with somebody who watches it, and survives a
//! restart. A complete file is moved into the download's staging folder, from where the queue
//! takes it into the library, like every other download.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::{Relaxed, SeqCst}};
use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::{Duration, Instant};

use fastdl::manager::{ItemId, ItemView, Status};
use fastdl::torrent::{parse_magnet, TorrentRequest};
use fastdl::progress::{FileProgress, Phase};
use tokio::task::JoinHandle;

use super::{hash_of, pick, NotReady, Ready, Slot, Torrents, NOBODY};
use crate::ctx::runtime;
use crate::downloads::engine::Engine;
use crate::offline::paths;

/// The ids of this engine's items start here: they tell which engine an item belongs to.
pub(crate) const FIRST_ID: ItemId = 1 << 40;
/// Files at once. One that waits for people does not count.
const PARALLEL: usize = 3;
const LOOK: Duration = Duration::from_millis(500);

const LOOKING: &str = "Looking for people who share this";
const WAITING: &str = "Waiting for people who share this";

struct Item {
    id: ItemId,
    link: String,
    req: TorrentRequest,
    out_dir: PathBuf,
    status: Status,
    message: String,
    progress: Arc<FileProgress>,
    file_name: Option<String>,
    /// A task that was overtaken by a command changes nothing any more.
    generation: u64,
    task: Option<JoinHandle<()>>,
}

impl Item {
    fn view(&self) -> ItemView {
        ItemView {
            id: self.id,
            link: self.link.clone(),
            out_dir: self.out_dir.clone(),
            status: self.status,
            message: self.message.clone(),
            progress: self.progress.clone(),
            retry_at: None,
            note: self.progress.note(),
            file_name: self.file_name.clone(),
            speed_bps: 0,
            eta_secs: None,
        }
    }

    /// Ends its task and gives it another state.
    fn turn(&mut self, status: Status) {
        self.generation += 1;
        if let Some(task) = self.task.take() {
            task.abort();
        }
        self.progress.set_resolving(false);
        self.progress.set_note("");
        self.message.clear();
        self.status = status;
    }
}

pub(crate) struct TorrentEngine {
    me: Weak<TorrentEngine>,
    torrents: Arc<Torrents>,
    items: Mutex<Vec<Item>>,
    next_id: AtomicU64,
    /// Items run from `start` until `shutdown`.
    runs: AtomicBool,
}

/// What a download's task knows of its item.
struct Job {
    id: ItemId,
    generation: u64,
    req: TorrentRequest,
    out_dir: PathBuf,
    progress: Arc<FileProgress>,
}

/// The file is wanted whole, as long as this exists.
struct Chosen {
    torrents: Arc<Torrents>,
    slot: Arc<Slot>,
    ready: Arc<Ready>,
    id: ItemId,
}

impl Chosen {
    async fn new(torrents: &Arc<Torrents>, slot: &Arc<Slot>, ready: &Arc<Ready>, id: ItemId, file: usize) -> Chosen {
        slot.downloads.lock().unwrap_or_else(|e| e.into_inner()).insert(id, file);
        let chosen = Chosen { torrents: torrents.clone(), slot: slot.clone(), ready: ready.clone(), id };
        torrents.choose(slot, ready).await;
        chosen
    }
}

impl Drop for Chosen {
    fn drop(&mut self) {
        self.slot.downloads.lock().unwrap_or_else(|e| e.into_inner()).remove(&self.id);
        // Others may still use the torrent: this file is not for them.
        let (torrents, slot, ready) = (self.torrents.clone(), self.slot.clone(), self.ready.clone());
        runtime().spawn(async move { torrents.choose(&slot, &ready).await });
    }
}

impl Torrents {
    /// Tells the library which files are downloaded whole.
    async fn choose(&self, slot: &Slot, ready: &Ready) {
        let _one = slot.choosing.lock().await;
        let files: HashSet<usize> = slot.downloads.lock().unwrap_or_else(|e| e.into_inner()).values().copied().collect();
        let session = self.session.lock().await.clone();
        if let Some(session) = session {
            let _ = session.update_only_files(&ready.handle, &files).await;
        }
    }
}

/// Says so to a copy when the download that waits for it is paused or cancelled.
#[derive(Default)]
struct StopOnDrop(Arc<AtomicBool>);

impl Drop for StopOnDrop {
    fn drop(&mut self) {
        self.0.store(true, SeqCst);
    }
}

/// The name a file gets in the staging folder: its own, made safe.
fn staged_name(file: &pick::TorrentFile) -> String {
    let name = file.name();
    let name = match file.extension() {
        Some(e) => format!("{}.{e}", paths::sanitize(&name[..name.len() - e.len() - 1])),
        None => paths::sanitize(name),
    };
    paths::no_device(name, cfg!(windows))
}

/// A complete file from before a restart, which the queue had not taken over yet.
fn staged_file(dir: &Path) -> Option<(String, u64)> {
    let e = std::fs::read_dir(dir).ok()?.flatten().find(|e| {
        let name = e.file_name().to_string_lossy().to_lowercase();
        e.path().is_file() && ![".part", ".meta", ".tmp"].iter().any(|x| name.ends_with(x))
    })?;
    Some((e.file_name().to_string_lossy().into_owned(), e.metadata().ok()?.len()))
}

impl TorrentEngine {
    pub fn new(torrents: Arc<Torrents>) -> Arc<TorrentEngine> {
        Arc::new_cyclic(|me| TorrentEngine {
            me: me.clone(),
            torrents,
            items: Mutex::default(),
            next_id: AtomicU64::new(FIRST_ID),
            runs: AtomicBool::new(false),
        })
    }

    fn lock(&self) -> MutexGuard<'_, Vec<Item>> {
        self.items.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The order in which the items are worked on. One that runs is not stopped for one that
    /// comes before it now: it would have to find the people who send again.
    pub(crate) fn set_order(&self, ids: &[ItemId]) {
        self.lock().sort_by_key(|i| ids.iter().position(|id| *id == i.id).unwrap_or(usize::MAX));
        self.pump();
    }

    /// Starts the next queued items, in order, while there is room.
    fn pump(&self) {
        let Some(me) = self.me.upgrade() else { return };
        let mut items = self.lock();
        if !self.runs.load(SeqCst) {
            return;
        }
        let running = items.iter().filter(|i| i.status == Status::Running).count();
        for i in items.iter_mut().filter(|i| i.status == Status::Queued).take(PARALLEL.saturating_sub(running)) {
            i.turn(Status::Running);
            i.progress.set_phase(Phase::Connecting);
            i.progress.set_resolving(true);
            i.progress.set_note(LOOKING);
            let job = Job { id: i.id, generation: i.generation, req: i.req.clone(), out_dir: i.out_dir.clone(), progress: i.progress.clone() };
            i.task = Some(runtime().spawn(me.clone().run(job)));
        }
    }

    /// Changes the item of a job, if it is still the same job.
    fn change(&self, job: &Job, f: impl FnOnce(&mut Item)) {
        if let Some(i) = self.lock().iter_mut().find(|i| i.id == job.id && i.generation == job.generation) {
            f(i);
        }
    }

    /// Nobody sends: said, and the next item may start. Or somebody does again.
    fn wait(&self, job: &Job, waits: bool) {
        let (status, message) = if waits { (Status::Waiting, WAITING) } else { (Status::Running, "") };
        let mut changed = false;
        self.change(job, |i| {
            changed = i.status != status;
            i.status = status;
            i.message = message.into();
        });
        if changed {
            self.pump();
        }
    }

    async fn run(self: Arc<Self>, job: Job) {
        let end = loop {
            match self.fetch(&job).await {
                Ok(Some(name)) => break Ok(name),
                Ok(None) => {}
                Err(reason) => break Err(reason),
            }
        };
        self.change(&job, |i| {
            i.progress.set_resolving(false);
            i.progress.set_note("");
            i.task = None;
            match end {
                Ok(name) => {
                    i.file_name = Some(name);
                    i.message.clear();
                    i.status = Status::Done;
                }
                Err(reason) => {
                    i.message = reason;
                    i.status = Status::Failed;
                }
            }
        });
        self.pump();
    }

    /// Fetches the job's file. Returns its name in the staging folder, or the reason why not. None: the torrent
    /// was closed under it, or the system had stopped the app (`Torrents::wake_up`): it has to begin again.
    /// (May be dropped at every `await`: what has arrived stays.)
    async fn fetch(&self, job: &Job) -> Result<Option<String>, String> {
        if let Some((name, len)) = staged_file(&job.out_dir) {
            job.progress.set_size(Some(len));
            job.progress.received.store(len, Relaxed);
            return Ok(Some(name));
        }
        let rules = &self.torrents.rules;
        let hash = hash_of(&job.req.info_hash).ok_or("This torrent link is not valid")?;
        let lease = self.torrents.lease(&hash, &job.req.trackers, Duration::ZERO);
        let naps = self.torrents.naps();
        let begins_again = || lease.slot.is_closed() || self.torrents.naps() != naps;
        let mut ready = lease.ready(rules.silence).await;
        if matches!(ready, Err(NotReady::Nobody)) {
            self.wait(job, true);
            ready = lease.ready(rules.give_up.saturating_sub(rules.silence)).await;
            self.wait(job, false);
        }
        if ready.is_err() && begins_again() {
            return Ok(None);
        }
        let ready = ready.map_err(|e| match e {
            NotReady::Nobody => NOBODY.to_string(),
            NotReady::Failed(m) => m,
        })?;
        let file = pick::pick(&ready.files, &job.req).ok_or("This torrent has no video file")?;
        let len = ready.files[file].len;
        let mut have = ready.have(file);
        job.progress.set_size(Some(len));
        job.progress.received.store(have, Relaxed);
        self.torrents.make_room(len.saturating_sub(have), rules.spare_bytes).await?;
        if ready.store.keep_whole(file) {
            // It did not fit when it was watched, and is there in parts: from the start.
            let r = ready.clone();
            let _ = tokio::task::spawn_blocking(move || r.delete(file)).await;
            have = 0;
            job.progress.received.store(have, Relaxed);
        }
        let chosen = Chosen::new(&self.torrents, &lease.slot, &ready, job.id, file).await;
        if have > 0 {
            job.progress.set_phase(Phase::Downloading);
        }
        job.progress.set_resolving(false);

        // `have` counts whole pieces, of up to 16 MB: what arrived since is added to it, or the
        // number and the speed would stand still and then jump.
        let most_open = 32 * ready.handle.with_metadata(|m| m.lengths().default_piece_length() as u64).unwrap_or(0);
        let mut shown = have;
        let mut received = ready.received();
        let mut since = Instant::now();
        while have < len {
            tokio::time::sleep(LOOK).await;
            if begins_again() {
                return Ok(None);
            }
            let stats = ready.handle.stats();
            if stats.error.is_some() {
                // The library stops a torrent only when it cannot write or read its files.
                return Err("Saving the video failed. Is there enough free space?".into());
            }
            have = stats.file_progress.get(file).copied().unwrap_or(have);
            let now = ready.received();
            if now != received {
                since = Instant::now();
                job.progress.set_phase(Phase::Downloading);
                self.wait(job, false);
            } else if since.elapsed() >= rules.give_up {
                return Err(NOBODY.into());
            } else if since.elapsed() >= rules.silence {
                self.wait(job, true);
            }
            let files = self.torrents.files_wanted(&lease.slot);
            shown = (shown + now.saturating_sub(received) / files).clamp(have, (have + most_open).min(len.saturating_sub(1)).max(have));
            received = now;
            job.progress.received.store(shown, Relaxed);
        }

        job.progress.received.store(len, Relaxed);
        job.progress.set_phase(Phase::Finishing);
        let store = ready.store.clone();
        let failed = |e: std::io::Error| format!("Saving the video failed: {}", e.kind());
        tokio::task::spawn_blocking(move || store.sync(file)).await.map_err(|_| "Saving the video failed")?.map_err(failed)?;
        // The player reads this very file: it is moved when it is done with it. (Asked last, as
        // somebody can begin to watch it while it is written.)
        let unwatched = async || {
            while self.torrents.is_watched(&hash, file) {
                tokio::time::sleep(LOOK).await;
            }
        };
        unwatched().await;
        // (No `await` between the last look and the end of the file's data here.)
        let name = staged_name(&ready.files[file]);
        let to = job.out_dir.join(&name);
        match ready.store.move_out(file, &to) {
            // The torrent is where another download of it began, on another drive than this one.
            Err(e) if e.kind() == std::io::ErrorKind::CrossesDevices => {
                let (store, stop) = (ready.store.clone(), StopOnDrop::default());
                let stopped = stop.0.clone();
                let copied = tokio::task::spawn_blocking(move || store.copy_out(file, &to, &stopped)).await;
                copied.map_err(|_| "Saving the video failed")?.map_err(failed)?;
                unwatched().await;
                let _ = ready.store.delete(file);
            }
            moved => moved.map_err(failed)?,
        }
        let _ = ready.handle.forget_files(&HashSet::from([file]));
        drop(chosen);
        Ok(Some(name))
    }
}

impl Torrents {
    /// How many files of the torrent arrive at the same time (at least 1).
    fn files_wanted(&self, slot: &Slot) -> u64 {
        slot.downloads.lock().unwrap_or_else(|e| e.into_inner()).len().max(1) as u64
    }
}

impl Engine for TorrentEngine {

    fn add(&self, _download_id: &str, link: &str, out_dir: &Path, _headers: &[(String, String)], _hls: fastdl::live::HlsLimits) -> Option<ItemId> {
        let req = parse_magnet(link)?;
        let id = self.next_id.fetch_add(1, SeqCst);
        self.lock().push(Item {
            id,
            link: link.to_string(),
            req,
            out_dir: out_dir.to_path_buf(),
            status: Status::Queued,
            message: String::new(),
            progress: Arc::new(FileProgress::new(id, link.to_string())),
            file_name: None,
            generation: 0,
            task: None,
        });
        self.pump();
        Some(id)
    }

    /// (A torrent has no link that dies: the queue adds a new item instead.)
    fn replace_link_with(&self, _: ItemId, _: &str, _: &[(String, String)], _: bool) -> bool {
        false
    }

    fn pause(&self, ids: &[ItemId]) {
        for i in self.lock().iter_mut().filter(|i| ids.contains(&i.id) && !i.status.is_finished()) {
            i.turn(Status::Paused);
        }
        self.pump();
    }

    fn resume(&self, ids: &[ItemId]) {
        for i in self.lock().iter_mut().filter(|i| ids.contains(&i.id) && matches!(i.status, Status::Paused | Status::Failed)) {
            i.turn(Status::Queued);
        }
        self.pump();
    }

    /// (What has arrived goes with `Torrents::discard`, when no other download needs it.)
    fn remove(&self, ids: &[ItemId], _delete_partial: bool) {
        self.lock().retain_mut(|i| {
            let gone = ids.contains(&i.id);
            if gone {
                i.turn(Status::Paused);
            }
            !gone
        });
        self.pump();
    }

    fn shutdown(&self) {
        self.runs.store(false, SeqCst);
        for i in self.lock().iter_mut().filter(|i| !i.status.is_finished()) {
            i.turn(Status::Queued);
        }
    }

    fn snapshot(&self) -> Vec<ItemView> {
        self.lock().iter().map(Item::view).collect()
    }

    fn start(self: Arc<Self>) {
        self.runs.store(true, SeqCst);
        self.pump();
    }
}

#[cfg(test)]
mod unit {
    use super::*;

    #[test]
    fn names_in_the_staging_folder() {
        let name = |p: &str| staged_name(&pick::TorrentFile { path: p.into(), len: 1, padding: false });
        assert_eq!(name("Show/S01E02: The \"One\".MKV"), "S01E02 The One.mkv");
        assert_eq!(name(&format!("{}.mp4", "x".repeat(300))), format!("{}.mp4", "x".repeat(crate::offline::paths::MAX_NAME_BYTES)));
        assert_eq!(name("video"), "video");
        assert_eq!(name("NUL.mkv"), if cfg!(windows) { "_NUL.mkv" } else { "NUL.mkv" });
    }
}
