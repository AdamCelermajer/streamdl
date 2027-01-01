//! The download list, shared by the app and the command-line tool. It starts downloads (as many
//! as the tuner, or the fixed settings, allow), tells each how many connections to use, retries
//! failures with growing pauses, and carries out the user's commands (add, pause, resume,
//! remove...).

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use reqwest::Url;
use serde::{Deserialize, Serialize};
use tokio::sync::{watch, Notify};
use tokio::task::JoinSet;

use crate::engine::{self, Ctx, Job, Outcome, BLOCKED, NO_ANSWER};
use crate::hosts::{HostPermit, Hosts};
use crate::order::{self, Knees};
use crate::progress::{fmt_bytes, fmt_duration, FileProgress, Logger, Stats};
use crate::tuner::{Load, Tuner, MAX_FILES};

/// How often the list is re-planned (connections shared out, downloads started).
const TICK: Duration = Duration::from_millis(250);
/// A connection is opened for no less work than this (`Mode::InOrder`).
const WORTH_IT_SECS: f64 = 1.5;
/// A host that asks to wait without saying how long (plugin `Busy`) is asked again after this,
/// doubled each time it asks again (up to 8 times this)...
const HOST_WAIT: Duration = Duration::from_secs(10);
/// ...and never later than this, even when it says so. (A re-ask interval, not a limit: a link
/// waits for as long as its host asks; the user can stop it.)
const HOST_WAIT_MAX: Duration = Duration::from_secs(3600);
/// What is left of a download that is not stopped any more to let another one go first (or a
/// thirty-second part of what is there, if that is more).
const NEARLY_DONE: u64 = 32 * 1024 * 1024;
/// Folder links inside folder links are followed this deep (a guard against loops).
const MAX_FOLDER_DEPTH: u32 = 10;

pub type ItemId = u64;

/// Locks `m`, also after a thread panicked while it held the lock (the data is used as it
/// is): one crashed task must not take every later call of the list down with it.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Status {
    /// Waiting for its turn.
    Queued,
    Running,
    /// Failed for now; tried again at `retry_at`.
    Waiting,
    Paused,
    Done,
    /// The file was already there.
    Skipped,
    Failed,
}

impl Status {
    pub fn is_finished(self) -> bool {
        matches!(self, Status::Done | Status::Skipped)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    /// Connections and parallel files adapt by themselves.
    Auto,
    /// `parallel` files at a time, `connections` each (the command line's -j/-c).
    Fixed { parallel: usize, connections: usize },
    /// `files` at a time, in the order of the list (`Manager::set_order`), with never more than
    /// `connections` together: most for the first, few for those after it (`order.rs`).
    InOrder { files: usize, connections: usize },
}

#[derive(Clone, Debug)]
pub struct Settings {
    pub mode: Mode,
    /// Times a failing link is retried before giving up (a retry that made progress resets it).
    pub retries: u32,
}

/// What the user interfaces show for one link.
#[derive(Clone)]
pub struct ItemView {
    pub id: ItemId,
    pub link: String,
    pub out_dir: PathBuf,
    pub status: Status,
    pub message: String,
    pub progress: Arc<FileProgress>,
    pub retry_at: Option<Instant>,
    /// What the item does before or besides moving bytes, for a status line ("" when nothing):
    /// the progress note of a running item (`plugins::note`).
    /// An item that waits (`Status::Waiting`, e.g. for a busy server) says why in
    /// `message`, not here: the host's or plugin's own words, ready to show.
    pub note: String,
    /// The file's name inside `out_dir`, once it is known (from the first answer of the
    /// server). The partial file is `<file_name>.part` (+ `.part.meta`) until it is done.
    pub file_name: Option<String>,
    /// Download speed now, in bytes per second (smoothed over a few seconds); 0 when the item
    /// is not running.
    pub speed_bps: u64,
    /// Seconds left at that speed, when the size is known and data is arriving.
    pub eta_secs: Option<u64>,
}

impl ItemView {
    /// Bytes of the file that are there, and the file's size if known.
    pub fn bytes(&self) -> (u64, Option<u64>) {
        (self.progress.received.load(Relaxed), self.progress.size())
    }

    /// The finished file (`Status::Done` or `Skipped`); None before that.
    pub fn file_path(&self) -> Option<PathBuf> {
        if !self.status.is_finished() {
            return None;
        }
        self.file_name.as_ref().map(|n| self.out_dir.join(n))
    }
}

/// The speed of one item (see `ItemView::speed_bps`), measured by `Manager::plan`.
struct Speed {
    at: Instant,
    bytes: u64,
    bps: f64,
    running: bool,
}

impl Speed {
    fn new() -> Speed {
        Speed { at: Instant::now(), bytes: 0, bps: 0.0, running: false }
    }

    /// `running`: the item is receiving its file now; `received`: its bytes so far.
    fn update(&mut self, now: Instant, running: bool, received: u64) {
        // Not running, or it just started: measure from here (the bytes a continued download
        // already had are not speed).
        if !running || !self.running {
            *self = Speed { at: now, bytes: received, bps: 0.0, running };
            return;
        }
        let dt = now.duration_since(self.at).as_secs_f64();
        if dt < 1.0 {
            return;
        }
        // (A download that starts again from zero counts as no data, not as negative speed.)
        let now_bps = received.saturating_sub(self.bytes) as f64 / dt;
        self.bps = if self.bps == 0.0 { now_bps } else { self.bps * 0.6 + now_bps * 0.4 };
        self.at = now;
        self.bytes = received;
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct Counts {
    pub total: usize,
    pub queued: usize,
    pub running: usize,
    pub waiting: usize,
    pub paused: usize,
    pub done: usize,
    pub skipped: usize,
    pub failed: usize,
}

pub struct Summary {
    pub completed: usize,
    pub skipped: usize,
    /// (link, reason)
    pub failed: Vec<(String, String)>,
    pub unfinished: usize,
    pub cancelled: bool,
    pub bytes: u64,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum After {
    Nothing,
    Pause,
    Remove { delete_partial: bool },
}

struct Item {
    id: ItemId,
    link: String,
    out_dir: PathBuf,
    status: Status,
    message: String,
    fp: Arc<FileProgress>,
    /// The download between attempts (None while an attempt runs, or for an invalid link).
    job: Option<Job>,
    host: String,
    cancel: watch::Sender<bool>,
    /// What to do when the running attempt ends.
    after: After,
    /// Start order of running downloads (older first).
    started_seq: u64,
    /// A folder: its plugin replaced it by the links that follow it in the list.
    folder: bool,
    /// Times in a row the host asked to wait.
    waits: u32,
    /// How many folder links led to this one (0 for a link the user added).
    depth: u32,
    /// Finished in an earlier run (`add_finished`): never downloaded again.
    restored: bool,
    speed: Speed,
}

impl Item {
    fn retry_at(&self) -> Option<Instant> {
        match (self.status, &self.job) {
            (Status::Waiting, Some(j)) => Some(j.not_before),
            _ => None,
        }
    }
}

pub struct Manager {
    settings: Settings,
    ctx: Arc<Ctx>,
    items: Mutex<Vec<Item>>,
    wake: Arc<Notify>,
    stopping: AtomicBool,
    next_id: AtomicU64,
    seq: AtomicU64,
    log: Logger,
    /// The tuner's current connection budget (for display).
    budget: AtomicU64,
    /// Times the list was planned (`plan`): an idle list is not planned at all.
    plans: AtomicU64,
    /// What was learned of the servers' limits for each file (`Mode::InOrder`).
    knee: Mutex<Knees>,
}

type Running = JoinSet<(ItemId, Job, Outcome)>;

impl Manager {
    pub fn new(settings: Settings, client: reqwest::Client, log: Logger) -> Arc<Manager> {
        let wake = Arc::new(Notify::new());
        let plain = engine::build_plain_client().ok();
        let ctx = Arc::new(Ctx {
            client,
            stats: Arc::new(Stats::default()),
            hosts: match settings.mode {
                Mode::InOrder { connections, .. } => Hosts::with_total(connections),
                _ => Hosts::new(),
            },
            log: log.clone(),
            wake: wake.clone(),
            claimed: Mutex::new(HashSet::new()),
            plain,
            network: Arc::default(),
        });
        Arc::new(Manager {
            settings,
            ctx,
            items: Mutex::new(Vec::new()),
            wake,
            stopping: AtomicBool::new(false),
            next_id: AtomicU64::new(1),
            seq: AtomicU64::new(1),
            log,
            budget: AtomicU64::new(0),
            plans: AtomicU64::new(0),
            knee: Mutex::default(),
        })
    }

    pub fn stats(&self) -> &Arc<Stats> {
        &self.ctx.stats
    }

    pub fn mode(&self) -> Mode {
        self.settings.mode
    }


    /// Connections in use right now, and the tuner's budget (0 in fixed mode).
    pub fn connections(&self) -> (usize, usize) {
        let items = lock(&self.items);
        let used = items.iter().filter(|it| it.status == Status::Running).map(|it| it.fp.conns.load(Relaxed)).sum();
        (used, self.budget.load(Relaxed) as usize)
    }

    /// Adds links to download into `out_dir`. A link already in the list for the same folder is
    /// not added twice. Returns the ids of the new items.
    pub fn add(&self, links: &[String], out_dir: &Path) -> Vec<ItemId> {
        let mut items = lock(&self.items);
        let mut ids = Vec::new();
        for link in links {
            if items.iter().any(|it| it.link == *link && it.out_dir == out_dir) {
                continue;
            }
            let it = self.new_item(link, out_dir);
            ids.push(it.id);
            items.push(it);
        }
        drop(items);
        self.wake.notify_one();
        ids
    }

    /// Puts back a download that finished in an earlier run (`status` Done or Skipped; from the
    /// app's saved list). The item is never downloaded again (resume and retry leave it alone), even
    /// if its file was moved or deleted. Remove and `clear_finished` treat it like any finished
    /// item (its file is never deleted). Returns its id; None if `status` is not Done or Skipped,
    /// or the link is already in the list for that folder.
    pub fn add_finished(
        &self,
        link: &str,
        out_dir: &Path,
        name: Option<&str>,
        size: Option<u64>,
        status: Status,
        message: &str,
    ) -> Option<ItemId> {
        if !status.is_finished() {
            return None;
        }
        let mut items = lock(&self.items);
        if items.iter().any(|it| it.link == link && it.out_dir == out_dir) {
            return None;
        }
        let mut it = self.new_item(link, out_dir);
        it.status = status;
        it.message = message.to_string();
        it.job = None;
        it.restored = true;
        if let Some(n) = name.filter(|n| !n.is_empty()) {
            it.fp.set_name(n);
        }
        it.fp.set_size(size);
        it.fp.received.store(size.unwrap_or(0), Relaxed);
        let id = it.id;
        items.push(it);
        drop(items);
        self.wake.notify_one();
        Some(id)
    }

    fn new_item(&self, link: &str, out_dir: &Path) -> Item {
        let id = self.next_id.fetch_add(1, Relaxed);
        let (cancel, _) = watch::channel(false);
        let fp = Arc::new(FileProgress::new(id, link.to_string()));
        let url = Self::parse_link(link);
        let (status, message, job) = match url {
            Some(u) => (Status::Queued, String::new(), Some(Job::new(id, u, out_dir.to_path_buf()))),
            None => {
                let why = "not a valid http/https or magnet link";
                let _ = self.log.send(format!("[FAILED] {link}  {why}"));
                (Status::Failed, why.to_string(), None)
            }
        };
        let host = job.as_ref().map(|j| j.host.clone()).unwrap_or_default();
        Item {
            id,
            link: link.to_string(),
            out_dir: out_dir.to_path_buf(),
            status,
            message,
            fp,
            job,
            host,
            cancel,
            after: After::Nothing,
            started_seq: 0,
            folder: false,
            waits: 0,
            depth: 0,
            restored: false,
            speed: Speed::new(),
        }
    }

    /// Like `add` for one plain http(s) link that needs extra request headers (name, value),
    /// e.g. the ones a stream's source asks for (`Referer`, `User-Agent`, `Cookie`...). They are
    /// sent to the link's own server only, not to servers it redirects to. Returns the new
    /// item's id; None if the link is already in the list for that folder or a header is not
    /// valid. (An invalid link is added as a failed item, as with `add`.)
    pub fn add_with_headers(&self, link: &str, out_dir: &Path, headers: &[(String, String)]) -> Option<ItemId> {
        self.add_limited(link, out_dir, headers, Default::default())
    }

    /// Install the limits before the scheduler can see the item.
    pub fn add_limited(&self, link: &str, out_dir: &Path, headers: &[(String, String)], hls: crate::live::HlsLimits) -> Option<ItemId> {
        let map = header_map(headers)?;
        let mut items = lock(&self.items);
        if items.iter().any(|it| it.link == link && it.out_dir == out_dir) {
            return None;
        }
        let mut it = self.new_item(link, out_dir);
        if let Some(job) = it.job.as_mut() {
            job.headers = map;
            job.hls = hls;
        }
        let id = it.id;
        items.push(it);
        drop(items);
        self.wake.notify_one();
        Some(id)
    }

    /// Item `id` can be had elsewhere: while it has fewer than `below` bytes, it is tried only
    /// once more when it fails, and not again when its server does not answer at all, so the
    /// other place gets its turn soon. 0: as usual.
    pub fn give_up_early(&self, id: ItemId, below: u64) {
        if let Some(it) = lock(&self.items).iter().find(|it| it.id == id) {
            it.fp.set_early_below(below);
        }
    }

    /// Gives item `id` a new link to the SAME file: a fresh address in place of one that
    /// expired (a CDN link with a token). The item keeps its id, its folder, its file
    /// name, its request headers and its partial file: the next attempt continues the `.part`
    /// when the new address serves a file of the same size (and the same ETag/Last-Modified, if
    /// both servers send one); otherwise it starts again from zero. A failed or waiting item is
    /// queued again; a paused one stays paused.
    ///
    /// False (nothing changes) if there is no such item, it is running right now (pause it
    /// first), it is finished, the link is not valid, or another item of that folder has it.
    pub fn replace_link(&self, id: ItemId, link: &str) -> bool {
        self.relink(id, link, None, false)
    }

    /// `replace_link` for a link that comes with its own request headers, in one step:
    /// - `headers` (name, value) take the place of the item's old ones (the fresh link's
    ///   headers, e.g. a new `Cookie`; empty: none are sent). As with `add_with_headers` they
    ///   go to the link's own server only.
    /// - `paused`: the item ends `Paused` whatever it was (failed, waiting, queued), so it is
    ///   never started in between; `resume` starts it. With false it is as `replace_link`:
    ///   a failed or waiting item is queued again, a paused one stays paused.
    ///
    /// False (nothing changes) in the cases of `replace_link`, and if a header is not valid.
    pub fn replace_link_with(&self, id: ItemId, link: &str, headers: &[(String, String)], paused: bool) -> bool {
        let Some(map) = header_map(headers) else { return false };
        self.relink(id, link, Some(map), paused)
    }

    /// `replace_link` / `replace_link_with`. `headers`: None keeps the item's own.
    fn relink(&self, id: ItemId, link: &str, headers: Option<reqwest::header::HeaderMap>, paused: bool) -> bool {
        let Some(url) = Self::parse_link(link) else { return false };
        let mut items = lock(&self.items);
        let Some(pos) = items.iter().position(|it| it.id == id) else { return false };
        let out_dir = items[pos].out_dir.clone();
        if items.iter().any(|o| o.id != id && o.link == link && o.out_dir == out_dir) {
            return false;
        }
        let it = &mut items[pos];
        if it.status.is_finished() || it.status == Status::Running {
            return false;
        }
        let old = it.job.take();
        let mut job = Job::new(id, url, out_dir);
        if let Some(old) = old {
            job.name = old.name;
            job.no_ranges = old.no_ranges;
            job.asked_again = old.asked_again;
            job.extra_files = old.extra_files;
            job.headers = old.headers;
            job.hls = old.hls;
        }
        if let Some(headers) = headers {
            job.headers = headers;
        }
        it.host = job.host.clone();
        it.link = link.to_string();
        it.job = Some(job);
        it.waits = 0;
        if paused {
            // Under the same lock as the new link: the list cannot start it in between.
            it.status = Status::Paused;
            it.message.clear();
        } else if matches!(it.status, Status::Failed | Status::Waiting) {
            it.status = Status::Queued;
            it.message.clear();
        }
        drop(items);
        self.wake.notify_one();
        true
    }

    /// One item of the list, as in `snapshot`.
    pub fn view(&self, id: ItemId) -> Option<ItemView> {
        self.snapshot().into_iter().find(|v| v.id == id)
    }

    /// A link the list takes: http(s) with a host.
    fn parse_link(link: &str) -> Option<Url> {
        Url::parse(link).ok().filter(|u| {
            matches!(u.scheme(), "http" | "https") && u.host_str().is_some_and(|h| !h.is_empty())
        })
    }

    pub fn pause(&self, ids: &[ItemId]) {
        let mut items = lock(&self.items);
        for it in items.iter_mut().filter(|it| ids.contains(&it.id)) {
            match it.status {
                Status::Queued | Status::Waiting => it.status = Status::Paused,
                Status::Running => {
                    it.after = After::Pause;
                    it.cancel.send_replace(true);
                }
                _ => {}
            }
        }
        drop(items);
        self.wake.notify_one();
    }

    #[cfg(test)]
    pub fn hosts(&self) -> &Hosts {
        &self.ctx.hosts
    }

    /// The order in which the list is worked on (`Mode::InOrder`). Items that are not named come
    /// after those that are, as they were.
    pub fn set_order(&self, ids: &[ItemId]) {
        let place: HashMap<ItemId, usize> = ids.iter().enumerate().map(|(n, id)| (*id, n)).collect();
        lock(&self.items).sort_by_key(|it| place.get(&it.id).copied().unwrap_or(usize::MAX));
        self.wake.notify_one();
    }

    /// The device uses another network now: connections that are silent since are given up soon,
    /// and what waits for its next try after a failure is tried at once.
    pub fn network_changed(&self) {
        self.ctx.network.changed();
        let now = Instant::now();
        for it in lock(&self.items).iter_mut().filter(|it| it.status == Status::Waiting && it.waits == 0) {
            if let Some(job) = it.job.as_mut() {
                job.not_before = job.not_before.min(now);
            }
        }
        self.wake.notify_one();
    }

    /// Resumes paused items and retries failed ones.
    pub fn resume(&self, ids: &[ItemId]) {
        let mut items = lock(&self.items);
        for it in items.iter_mut().filter(|it| ids.contains(&it.id)) {
            match it.status {
                Status::Paused | Status::Failed | Status::Waiting => {
                    let Some(job) = it.job.as_mut() else { continue }; // invalid link
                    job.attempts = 0;
                    job.asked_again = false;
                    job.not_before = Instant::now();
                    it.status = Status::Queued;
                    it.message.clear();
                }
                Status::Running if it.after == After::Pause => it.after = After::Nothing,
                _ => {}
            }
        }
        drop(items);
        self.wake.notify_one();
    }

    /// Removes items from the list. With `delete_partial` (the user cancelled the download),
    /// unfinished downloads' partial files are deleted too (finished files are never deleted).
    pub fn remove(&self, ids: &[ItemId], delete_partial: bool) {
        let mut items = lock(&self.items);
        let mut i = 0;
        while i < items.len() {
            if !ids.contains(&items[i].id) {
                i += 1;
                continue;
            }
            if items[i].status == Status::Running {
                items[i].after = After::Remove { delete_partial };
                items[i].cancel.send_replace(true);
                i += 1;
                continue;
            }
            let it = items.remove(i);
            self.discard(&it, delete_partial);
        }
        drop(items);
        self.wake.notify_one();
    }

    fn discard(&self, it: &Item, delete_partial: bool) {
        if it.status.is_finished() {
            return;
        }
        if let Some(job) = &it.job {
            if delete_partial {
                job.delete_partial();
            }
            if let Some(name) = &job.name {
                self.ctx.release_name(&job.out_dir, name);
            }
        }
    }

    pub fn ids_where(&self, f: impl Fn(Status) -> bool) -> Vec<ItemId> {
        lock(&self.items).iter().filter(|it| f(it.status)).map(|it| it.id).collect()
    }

    pub fn pause_all(&self) {
        let ids = self.ids_where(|s| matches!(s, Status::Queued | Status::Waiting | Status::Running));
        self.pause(&ids);
    }

    pub fn resume_all(&self) {
        let ids = self.ids_where(|s| matches!(s, Status::Paused | Status::Waiting));
        self.resume(&ids);
    }

    pub fn retry_failed(&self) {
        let ids = self.ids_where(|s| s == Status::Failed);
        self.resume(&ids);
    }

    pub fn clear_finished(&self) {
        let ids = self.ids_where(Status::is_finished);
        self.remove(&ids, false);
    }

    /// Stops everything (progress is saved). `run` returns once all downloads have stopped.
    pub fn shutdown(&self) {
        self.stopping.store(true, SeqCst);
        for it in lock(&self.items).iter() {
            if it.status == Status::Running {
                it.cancel.send_replace(true);
            }
        }
        self.wake.notify_one();
    }

    pub fn is_stopping(&self) -> bool {
        self.stopping.load(SeqCst)
    }

    pub fn snapshot(&self) -> Vec<ItemView> {
        lock(&self.items)
            .iter()
            .map(|it| ItemView {
                id: it.id,
                link: it.link.clone(),
                out_dir: it.out_dir.clone(),
                status: it.status,
                message: it.message.clone(),
                progress: it.fp.clone(),
                retry_at: it.retry_at(),
                note: if it.status == Status::Running { it.fp.note() } else { String::new() },
                file_name: it.fp.file_name(),
                speed_bps: if it.status == Status::Running { it.speed.bps as u64 } else { 0 },
                eta_secs: match (it.status, it.fp.remaining()) {
                    (Status::Running, Some(left)) if it.speed.bps >= 1.0 => Some((left as f64 / it.speed.bps).ceil() as u64),
                    _ => None,
                },
            })
            .collect()
    }

    /// Downloads running now, oldest first.
    pub fn running(&self) -> Vec<Arc<FileProgress>> {
        let items = lock(&self.items);
        let mut v: Vec<&Item> = items.iter().filter(|it| it.status == Status::Running).collect();
        v.sort_by_key(|it| it.started_seq);
        v.into_iter().map(|it| it.fp.clone()).collect()
    }

    pub fn counts(&self) -> Counts {
        let mut c = Counts::default();
        for it in lock(&self.items).iter() {
            c.total += 1;
            match it.status {
                Status::Queued => c.queued += 1,
                // Still asking plugins : waiting, not downloading.
                Status::Running if it.fp.resolving() => c.waiting += 1,
                Status::Running => c.running += 1,
                Status::Waiting => c.waiting += 1,
                Status::Paused => c.paused += 1,
                Status::Done => c.done += 1,
                Status::Skipped => c.skipped += 1,
                Status::Failed => c.failed += 1,
            }
        }
        c
    }

    pub fn summary(&self) -> Summary {
        let items = lock(&self.items);
        let count = |s: Status| items.iter().filter(|it| it.status == s).count();
        Summary {
            // Folders are not downloads (their links are counted).
            completed: items.iter().filter(|it| it.status == Status::Done && !it.folder).count(),
            skipped: count(Status::Skipped),
            failed: items
                .iter()
                .filter(|it| it.status == Status::Failed)
                .map(|it| (it.link.clone(), it.message.clone()))
                .collect(),
            unfinished: items
                .iter()
                .filter(|it| matches!(it.status, Status::Queued | Status::Waiting | Status::Paused | Status::Running))
                .count(),
            cancelled: self.is_stopping(),
            bytes: self.ctx.stats.net_bytes.load(Relaxed),
        }
    }



    fn has_pending(&self) -> bool {
        lock(&self.items).iter().any(|it| matches!(it.status, Status::Queued | Status::Waiting))
    }

    /// Runs the list until `shutdown` (and, with `exit_when_idle`, until nothing is left to do).
    pub async fn run(self: Arc<Self>, exit_when_idle: bool) {
        let mut running: Running = JoinSet::new();
        let mut tasks: HashMap<tokio::task::Id, ItemId> = HashMap::new();
        let mut tuner = Tuner::new();
        let mut tick = tokio::time::interval(TICK);
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        loop {
            let stopping = self.is_stopping();
            if !stopping {
                self.plan(&mut running, &mut tasks, &mut tuner);
            }
            if running.is_empty()
                && (stopping || (exit_when_idle && !self.has_pending()))
            {
                break;
            }
            // Nothing runs and nothing waits for its turn or its retry time (an empty list, or
            // only paused, failed and finished items): no timer, the loop sleeps until a
            // command wakes it (every command that changes the list does: `wake`).
            let idle = running.is_empty() && !self.has_pending();
            tokio::select! {
                r = running.join_next_with_id(), if !running.is_empty() => match r {
                    Some(Ok((tid, (id, job, outcome)))) => {
                        tasks.remove(&tid);
                        self.finished(id, Some(job), outcome);
                    }
                    Some(Err(e)) => {
                        if let Some(id) = tasks.remove(&e.id()) {
                            self.finished(id, None, Outcome::Failed { msg: format!("internal error: {e}") });
                        }
                    }
                    None => {}
                },
                _ = tick.tick(), if !idle => {}
                _ = self.wake.notified() => {}
            }
        }
    }

    /// Shares connections out between the running downloads and starts more if there is room.
    fn plan(&self, running: &mut Running, tasks: &mut HashMap<tokio::task::Id, ItemId>, tuner: &mut Tuner) {
        self.plans.fetch_add(1, Relaxed);
        let now = Instant::now();
        let mut items = lock(&self.items);
        for it in items.iter_mut() {
            let downloading = it.status == Status::Running && it.fp.phase() != crate::progress::Phase::Connecting;
            it.speed.update(now, downloading, it.fp.received.load(Relaxed));
        }
        if let Mode::InOrder { files, connections } = self.settings.mode {
            return self.plan_in_order(&mut items, files, connections, now, running, tasks);
        }
        let mut active: Vec<usize> = (0..items.len()).filter(|&i| items[i].status == Status::Running).collect();
        active.sort_by_key(|&i| items[i].started_seq);
        let (targets, mut new_files, initial) = match self.settings.mode {
            Mode::Fixed { parallel, connections } => {
                (vec![connections; active.len()], parallel.saturating_sub(active.len()), connections)
            }
            Mode::Auto => {
                let used: usize = active.iter().map(|&i| items[i].fp.workers.load(Relaxed)).sum();
                tuner.observe(now, self.ctx.stats.net_bytes.load(Relaxed), used);
                self.budget.store(tuner.budget() as u64, Relaxed);
                let loads: Vec<Load> = active.iter().map(|&i| Load { fp: &items[i].fp, host: &items[i].host }).collect();
                let plan = tuner.allocate(&loads, &self.ctx.hosts, MAX_FILES);
                (plan.targets, plan.new_files, plan.reserve)
            }
            Mode::InOrder { .. } => unreachable!("planned above"),
        };
        for (k, &i) in active.iter().enumerate() {
            items[i].fp.target_conns.store(targets[k], Relaxed);
        }

        // Start more downloads, in list order but spread over servers: each time, the first
        // waiting link of the server with the fewest downloads running. Only on servers with
        // room for another connection.
        let mut per_host: HashMap<String, usize> = HashMap::new();
        for &i in &active {
            *per_host.entry(items[i].host.clone()).or_default() += 1;
        }
        let mut full: HashSet<String> = HashSet::new();
        while new_files > 0 {
            let mut best: Option<(usize, usize)> = None; // (downloads running on its server, index)
            let mut hosts_seen: HashSet<&str> = HashSet::new();
            for (i, it) in items.iter().enumerate() {
                if !matches!(it.status, Status::Queued | Status::Waiting) {
                    continue;
                }
                let Some(job) = &it.job else { continue };
                if job.not_before > now || full.contains(&it.host) || !hosts_seen.insert(it.host.as_str()) {
                    continue;
                }
                let n = per_host.get(&it.host).copied().unwrap_or(0);
                if best.is_none_or(|(bn, _)| n < bn) {
                    best = Some((n, i));
                }
            }
            let Some((_, i)) = best else { break };
            let host = items[i].host.clone();
            let Some(permit) = self.ctx.hosts.try_acquire(&host) else {
                full.insert(host);
                continue;
            };
            self.start(&mut items[i], permit, initial, running, tasks);
            *per_host.entry(host).or_default() += 1;
            new_files -= 1;
        }
    }

    /// `Mode::InOrder`: the first items of the list run, the first of them with the most
    /// connections. One that is no longer among them goes back to waiting (nothing it has is lost).
    fn plan_in_order(
        &self,
        items: &mut [Item],
        files: usize,
        connections: usize,
        now: Instant,
        running: &mut Running,
        tasks: &mut HashMap<tokio::task::Id, ItemId>,
    ) {
        let hosts = &self.ctx.hosts;
        let wants = |it: &Item| match it.status {
            Status::Running => !*it.cancel.borrow(),
            Status::Queued | Status::Waiting => it.job.as_ref().is_some_and(|j| j.not_before <= now),
            _ => false,
        };
        let mut asks: Vec<order::Ask> = Vec::new();
        let mut knees = lock(&self.knee);
        for (at, it) in items.iter().enumerate().filter(|(_, it)| wants(it)) {
            let runs = it.status == Status::Running;
            let begun = runs && it.fp.phase() != crate::progress::Phase::Connecting;
            let most = if begun { it.fp.max_conns.load(Relaxed) } else { 0 };
            let left = it.fp.remaining();
            if begun && left == Some(0) {
                continue; // it needs no connection any more, only the disk
            }
            let received = it.fp.received.load(Relaxed);
            let (conns, bps) = (it.fp.conns.load(Relaxed), it.speed.bps);
            // Near its end there is not enough left for all of them.
            let usable = match left {
                Some(left) if begun && conns > 0 && bps > 0.0 => ((left as f64 * conns as f64 / bps / WORTH_IT_SECS).ceil() as usize).max(conns),
                _ => usize::MAX,
            };
            asks.push(order::Ask {
                at,
                host: it.host.clone(),
                runs,
                begun,
                // One that cannot be continued, or is all but done, is not stopped.
                stays: begun && ((most == 1 && received > 0) || left.is_some_and(|l| l <= NEARLY_DONE.max(received / 32))),
                most: if most == 0 { usize::MAX } else { most }.min(hosts.limit_each(&it.host, it.id)).min(usable),
                conns,
                bps,
                id: it.id,
            });
        }
        knees.look(&asks, now);
        let plan = order::share(&asks, files, connections, |host| hosts.limit(host), |a| knees.most(a, now));
        drop(knees);
        for (ask, share) in asks.iter().zip(&plan) {
            let it = &mut items[ask.at];
            match share {
                order::Share::Runs(n) if ask.runs => it.fp.target_conns.store(*n, Relaxed),
                order::Share::Runs(n) => {
                    if let Some(permit) = hosts.try_acquire_for(&it.host, it.id) {
                        self.start(it, permit, *n, running, tasks);
                    }
                }
                order::Share::Makes => {
                    it.cancel.send_replace(true);
                }
                order::Share::Waits => {}
            }
        }
    }

    fn start(
        &self,
        it: &mut Item,
        permit: HostPermit,
        initial_target: usize,
        running: &mut Running,
        tasks: &mut HashMap<tokio::task::Id, ItemId>,
    ) {
        let Some(mut job) = it.job.take() else { return };
        let (cancel, rx) = watch::channel(false);
        it.cancel = cancel;
        it.status = Status::Running;
        it.message.clear();
        it.after = After::Nothing;
        it.started_seq = self.seq.fetch_add(1, Relaxed);
        it.fp.target_conns.store(initial_target.max(1), Relaxed);
        let ctx = self.ctx.clone();
        let fp = it.fp.clone();
        let id = it.id;
        let handle = running.spawn(async move {
            let outcome = engine::attempt(&mut job, &ctx, &fp, permit, rx).await;
            (id, job, outcome)
        });
        tasks.insert(handle.id(), id);
    }

    /// An attempt ended: decide what happens to its link.
    fn finished(&self, id: ItemId, job: Option<Job>, outcome: Outcome) {
        let stopping = self.is_stopping();
        let mut items = lock(&self.items);
        let Some(pos) = items.iter().position(|it| it.id == id) else { return };
        let host_still_busy =
            items.iter().any(|o| o.id != id && o.status == Status::Running && o.host == items[pos].host);
        if let After::Remove { delete_partial } = items[pos].after {
            let mut it = items.remove(pos);
            it.job = job;
            self.discard(&it, delete_partial);
            return;
        }
        if let Outcome::Links { links } = &outcome {
            // A folder: its links go into the list right after it (same folder on disk; links
            // already in the list for that folder are not added again). They may be folders too
            // (subfolders): those are resolved in turn, up to MAX_FOLDER_DEPTH levels.
            let out_dir = items[pos].out_dir.clone();
            let depth = items[pos].depth + 1;
            if depth > MAX_FOLDER_DEPTH {
                let it = &mut items[pos];
                it.after = After::Nothing;
                it.waits = 0;
                it.status = Status::Failed;
                it.message = format!(
                    "folder inside folder more than {MAX_FOLDER_DEPTH} levels deep (a loop?): its {} link(s) were not added",
                    links.len()
                );
                it.job = job;
                let _ = self.log.send(format!("[FAILED] {}  {}", it.link, it.message));
                return;
            }
            let mut added = 0;
            for link in links {
                let link = link.trim();
                if link.is_empty() || items.iter().any(|o| o.link == link && o.out_dir == out_dir) {
                    continue;
                }
                let mut new = self.new_item(link, &out_dir);
                new.depth = depth;
                added += 1;
                items.insert(pos + added, new);
            }
            let it = &mut items[pos];
            it.after = After::Nothing;
            it.status = Status::Done;
            it.folder = true;
            it.waits = 0;
            it.message = format!("folder: {added} link{} added", if added == 1 { "" } else { "s" });
            it.job = job;
            let _ = self.log.send(format!("[plugin] {}  {}", it.link, it.message));
            drop(items);
            self.wake.notify_one();
            return;
        }
        let it = &mut items[pos];
        let after = std::mem::replace(&mut it.after, After::Nothing);
        if !matches!(outcome, Outcome::Wait { .. }) {
            it.waits = 0;
        }
        let Some(mut job) = job else {
            // The download task crashed: keep the link so it can be tried again.
            it.status = Status::Failed;
            if let Outcome::Failed { msg } = outcome {
                it.message = msg;
            }
            let _ = self.log.send(format!("[FAILED] {}  {}", it.link, it.message));
            it.job = Url::parse(&it.link).ok().map(|u| Job::new(it.id, u, it.out_dir.clone()));
            return;
        };
        match outcome {
            Outcome::Done { name, bytes, took } => {
                let speed = bytes as f64 / took.as_secs_f64().max(0.001);
                it.status = Status::Done;
                it.message = format!("{} in {} ({}/s)", fmt_bytes(bytes), fmt_duration(took), fmt_bytes(speed as u64));
                it.fp.set_name(&name);
                let _ = self.log.send(format!("[done]   {name}  {}", it.message));
            }
            Outcome::Skipped { name } => {
                it.status = Status::Skipped;
                it.message = "already downloaded".into();
                let _ = self.log.send(format!("[skip]   {name}  is already downloaded"));
            }
            Outcome::Failed { msg } => {
                let _ = self.log.send(format!("[FAILED] {}  {msg}", job.label()));
                it.status = Status::Failed;
                it.message = msg;
            }
            Outcome::Paused => {
                it.status = if after == After::Pause { Status::Paused } else { Status::Queued };
            }
            Outcome::Links { .. } => unreachable!("handled above"),
            Outcome::Wait { msg, retry_after } => {
                if stopping || after == After::Pause {
                    it.status = if after == After::Pause { Status::Paused } else { Status::Queued };
                    it.message = msg;
                } else {
                    // The host asks to wait (quota, wait time...): not a failed attempt.
                    let delay = retry_after
                        .unwrap_or_else(|| HOST_WAIT * (1u32 << it.waits.min(3)))
                        .clamp(Duration::from_secs(1), HOST_WAIT_MAX);
                    it.waits = it.waits.saturating_add(1);
                    let _ = self.log.send(format!(
                        "[wait]   {}  {msg} - trying again in {} (waiting for the host)",
                        job.label(),
                        fmt_duration(delay)
                    ));
                    job.not_before = Instant::now() + delay;
                    it.status = Status::Waiting;
                    // (Why it waits, as the host or the plugin says it: shown to the user as it is.)
                    it.message = msg;
                }
            }
            Outcome::Retry { msg, progressed, busy, retry_after } => {
                if stopping || after == After::Pause {
                    it.status = if after == After::Pause { Status::Paused } else { Status::Queued };
                    it.message = msg;
                } else {
                    if progressed {
                        job.attempts = 0;
                    }
                    let early = it.fp.early();
                    let hopeless = msg == BLOCKED || (early && msg == NO_ANSWER);
                    let wait_for_server = busy && host_still_busy && !early;
                    let retries = if early { self.settings.retries.min(1) } else { self.settings.retries };
                    let delay = if wait_for_server {
                        // The server is busy with our other downloads: wait for a free slot.
                        // This doesn't count as a failed attempt.
                        retry_after.unwrap_or(Duration::from_secs(10)).clamp(Duration::from_secs(1), Duration::from_secs(300))
                    } else {
                        // (A blocked server stays blocked: fewer tries.)
                        job.attempts += if hopeless { 2 } else { 1 };
                        if job.attempts > retries {
                            let why = if retries == 0 || hopeless { msg } else { format!("{msg} (gave up after {retries} retries)") };
                            let _ = self.log.send(format!("[FAILED] {}  {why}", job.label()));
                            it.status = Status::Failed;
                            it.message = why;
                            it.job = Some(job);
                            return;
                        }
                        let wait = retry_after.unwrap_or_else(|| backoff(job.attempts)).min(Duration::from_secs(600));
                        if early { wait.min(backoff(1)) } else { wait }
                    };
                    if wait_for_server && self.ctx.hosts.in_order() {
                        // Its turn comes when the ones before it leave room.
                        // (How many the server takes is known now: it is not asked for nothing.)
                        job.not_before = Instant::now() + retry_after.unwrap_or(Duration::from_secs(1)).min(HOST_WAIT);
                        it.status = Status::Queued;
                        it.job = Some(job);
                        return;
                    }
                    let tries = if wait_for_server {
                        "waiting for the server".to_string()
                    } else {
                        format!("retry {}/{retries}", job.attempts)
                    };
                    let _ = self.log.send(format!(
                        "[retry]  {}  {msg} - trying again in {} ({tries})",
                        job.label(),
                        fmt_duration(delay)
                    ));
                    job.not_before = Instant::now() + delay;
                    it.status = Status::Waiting;
                    it.message = if msg == BLOCKED { msg } else { format!("{msg} ({tries})") };
                }
            }
        }
        it.job = Some(job);
    }
}

/// Request headers from (name, value) pairs; None if one of them is not valid.
fn header_map(headers: &[(String, String)]) -> Option<reqwest::header::HeaderMap> {
    let mut map = reqwest::header::HeaderMap::new();
    for (name, value) in headers {
        let name = reqwest::header::HeaderName::from_bytes(name.trim().as_bytes()).ok()?;
        map.append(name, reqwest::header::HeaderValue::from_str(value.trim()).ok()?);
    }
    Some(map)
}

/// 2 s, 4 s, 8 s, ... up to 1 minute.
fn backoff(attempt: u32) -> Duration {
    Duration::from_secs(1u64 << attempt.clamp(1, 6)).min(Duration::from_secs(60))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backoff_grows_and_caps() {
        assert_eq!(backoff(1), Duration::from_secs(2));
        assert_eq!(backoff(2), Duration::from_secs(4));
        assert_eq!(backoff(5), Duration::from_secs(32));
        assert_eq!(backoff(6), Duration::from_secs(60));
        assert_eq!(backoff(50), Duration::from_secs(60));
    }

    fn manager() -> (Arc<Manager>, tokio::sync::mpsc::UnboundedReceiver<String>) {
        let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
        let client = engine::build_client().unwrap();
        (Manager::new(Settings { mode: Mode::Auto, retries: 3 }, client, tx), rx)
    }

    #[test]
    fn adds_links_once_and_rejects_bad_ones() {
        let (m, mut rx) = manager();
        let dir = std::env::temp_dir();
        let ids = m.add(&["https://example.com/a.bin".into(), "ftp://x/y".into(), "https://example.com/a.bin".into()], &dir);
        assert_eq!(ids.len(), 2);
        let c = m.counts();
        assert_eq!((c.total, c.queued, c.failed), (2, 1, 1));
        assert!(rx.try_recv().unwrap().starts_with("[FAILED] ftp://x/y"));
        // The same link for another folder is a different download.
        assert_eq!(m.add(&["https://example.com/a.bin".into()], &dir.join("other")).len(), 1);
    }

    /// A list with nothing to do (empty, or only failed/paused/finished items) is not planned
    /// on a timer: it sleeps until a command wakes it. Commands still take effect at once.
    #[tokio::test]
    async fn idle_list_sleeps_until_a_command() {
        let (m, _rx) = manager();
        let task = tokio::spawn(m.clone().run(false));
        tokio::time::sleep(Duration::from_millis(300)).await;
        let n = m.plans.load(Relaxed);
        tokio::time::sleep(Duration::from_millis(1200)).await;
        assert_eq!(m.plans.load(Relaxed), n, "an empty list was planned on a timer");
        // A command wakes it (here: a link that is not valid, so nothing starts).
        m.add(&["not a link".to_string()], Path::new("out"));
        tokio::time::sleep(Duration::from_millis(300)).await;
        let n2 = m.plans.load(Relaxed);
        assert!(n2 > n, "the add did not wake the list");
        assert_eq!(m.snapshot()[0].status, Status::Failed);
        tokio::time::sleep(Duration::from_millis(1200)).await;
        assert_eq!(m.plans.load(Relaxed), n2, "a list of failed items was planned on a timer");
        m.shutdown();
        tokio::time::timeout(Duration::from_secs(5), task).await.expect("the idle list did not stop").unwrap();
    }

    #[test]
    fn pause_resume_remove_without_running() {
        let (m, _rx) = manager();
        let dir = std::env::temp_dir();
        let ids = m.add(&["https://example.com/a.bin".into(), "https://example.com/b.bin".into()], &dir);
        m.pause(&ids[..1]);
        assert_eq!(m.counts().paused, 1);
        m.resume(&ids[..1]);
        assert_eq!(m.counts().queued, 2);
        m.remove(&ids[1..], false);
        assert_eq!(m.counts().total, 1);
    }

    // ---- plugins (with the test plugin and server of `engine::testkit`) ----------------------

    use crate::engine::testkit::{self, BASE};

    fn test_dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("fastdl-core-test-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn fixed(connections: usize, retries: u32) -> (Arc<Manager>, tokio::sync::mpsc::UnboundedReceiver<String>) {
        testkit::start();
        let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
        let client = engine::build_client().unwrap();
        (Manager::new(Settings { mode: Mode::Fixed { parallel: 8, connections }, retries }, client, tx), rx)
    }

    /// Runs the list until `done` says so (or `secs` pass), then stops it.
    async fn run_until(m: &Arc<Manager>, secs: u64, done: impl Fn(&[ItemView]) -> bool) -> Vec<ItemView> {
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(secs);
        while !done(&m.snapshot()) && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        let snap = m.snapshot();
        m.shutdown();
        task.await.unwrap();
        snap
    }

    fn all_finished(v: &[ItemView]) -> bool {
        v.iter().all(|it| matches!(it.status, Status::Done | Status::Skipped | Status::Failed))
    }

    fn log_text(rx: &mut tokio::sync::mpsc::UnboundedReceiver<String>) -> String {
        let mut s = String::new();
        while let Ok(l) = rx.try_recv() {
            s.push_str(&l);
            s.push('\n');
        }
        s
    }

    fn check_file(dir: &Path, name: &str, size: u64) {
        let got = std::fs::read(dir.join(name)).unwrap_or_else(|e| panic!("{name}: {e}"));
        assert_eq!(got.len() as u64, size, "{name}: size");
        assert!(got == testkit::content(size), "{name}: content differs");
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plugin_headers_go_only_to_the_plugins_server() {
        let dir = test_dir("headers");
        let (m, mut rx) = fixed(4, 0);
        let size = 6 * 1024 * 1024 + 11;
        // h1: the plugin's address redirects to another server name (localhost): later range
        // requests go straight there, without the headers. h2: no redirect, at most 2
        // connections, the plugin's name wins over the server's.
        m.add(
            &[
                format!("{BASE}/plugin/h1/file/{size}?redir=localhost&throttle=8000000"),
                format!("{BASE}/plugin/h2/file/{size}?conns=2&throttle=4000000&name=Plugin%20name.bin"),
            ],
            &dir,
        );
        let v = run_until(&m, 60, all_finished).await;
        let log = log_text(&mut rx);
        assert!(v.iter().all(|it| it.status == Status::Done), "{log}");
        check_file(&dir, &size.to_string(), size);
        check_file(&dir, "Plugin name.bin", size);
        let h1 = testkit::requests("h1");
        let (home, other): (Vec<_>, Vec<_>) = h1.iter().partition(|r| r.host.starts_with("127.0.0.1"));
        assert!(!home.is_empty() && home.iter().all(|r| r.x_test && r.cookie), "{h1:?}");
        assert!(other.len() >= 2 && other.iter().all(|r| r.host.starts_with("localhost")), "{h1:?}");
        assert!(other.iter().all(|r| !r.x_test && !r.cookie), "headers sent to another server: {h1:?}");
        let h2 = testkit::requests("h2");
        assert!(h2.len() >= 2 && h2.iter().all(|r| r.x_test && r.cookie && r.range.is_some()), "{h2:?}");
        assert!(testkit::max_active("h2") <= 2, "max_conns ignored: {}", testkit::max_active("h2"));
        assert!(log.contains(&format!("[plugin] {BASE}/plugin/h2/")), "{log}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plugin_downloads_are_decrypted_at_the_right_offsets() {
        let dir = test_dir("decrypt");
        let (m, mut rx) = fixed(8, 0);
        let (seg, single) = (9 * 1024 * 1024 + 12_345, 3 * 1024 * 1024 + 1);
        m.add(
            &[
                format!("{BASE}/plugin/e1/file/{seg}?enc=1&throttle=6000000&name=seg.bin"),
                format!("{BASE}/plugin/e2/file/{single}?enc=1&norange=1&name=single.bin"),
            ],
            &dir,
        );
        let v = run_until(&m, 60, all_finished).await;
        let log = log_text(&mut rx);
        assert!(v.iter().all(|it| it.status == Status::Done), "{log}");
        check_file(&dir, "seg.bin", seg);
        check_file(&dir, "single.bin", single);
        assert!(testkit::requests("e1").len() >= 4, "not split: {:?}", testkit::requests("e1"));
        assert_eq!(testkit::requests("e2").len(), 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn resumed_plugin_download_is_decrypted_once() {
        let dir = test_dir("resume");
        let (m, mut rx) = fixed(4, 0);
        let size = 24 * 1024 * 1024 + 7;
        let ids = m.add(&[format!("{BASE}/plugin/e3/file/{size}?enc=1&throttle=3000000&name=res.bin")], &dir);
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(30);
        while m.snapshot()[0].progress.received.load(Relaxed) < 5 * 1024 * 1024 && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        m.pause(&ids);
        while m.snapshot()[0].status != Status::Paused && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        assert_eq!(m.snapshot()[0].status, Status::Paused);
        assert!(dir.join("res.bin.part.meta").exists(), "no progress saved");
        m.resume(&ids);
        while m.snapshot()[0].status != Status::Done && Instant::now() < until + Duration::from_secs(30) {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        m.shutdown();
        task.await.unwrap();
        let log = log_text(&mut rx);
        assert_eq!(m.snapshot()[0].status, Status::Done, "{log}");
        assert!(log.contains("[resume] res.bin"), "{log}");
        check_file(&dir, "res.bin", size);
        assert_eq!(testkit::resolves("e3"), 2);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// A direct link whose address expires (a CDN link with a token): the download fails with
    /// its partial file kept; `replace_link` gives the item a fresh address and it continues.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn expired_direct_link_continues_with_a_fresh_one() {
        let dir = test_dir("relink");
        let (m, mut rx) = fixed(2, 0);
        let size = 16 * 1024 * 1024 + 5;
        let name = size.to_string();
        // The address stops working (403) after 3 answers.
        let ids = m.add(&[format!("{BASE}/d/x1/{size}?tok=1&expire=3&throttle=8000000")], &dir);
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(120);
        while m.snapshot()[0].status != Status::Failed && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        let v = m.view(ids[0]).unwrap();
        assert_eq!(v.status, Status::Failed, "{}", log_text(&mut rx));
        assert!(v.message.contains("403"), "{}", v.message);
        assert_eq!(v.file_name.as_deref(), Some(name.as_str()));
        assert!(dir.join(format!("{name}.part.meta")).exists(), "the partial download was not kept");
        let have = v.bytes().0;
        assert!(have > 0 && have < size, "{have}");
        // Not a link, or not this list's item: nothing changes.
        assert!(!m.replace_link(ids[0], "ftp://x/y"));
        assert!(!m.replace_link(ids[0] + 100, &format!("{BASE}/d/x1/{size}?tok=2")));
        let fresh = format!("{BASE}/d/x1/{size}?tok=2");
        assert!(m.replace_link(ids[0], &fresh));
        while !m.snapshot()[0].status.is_finished() && m.snapshot()[0].status != Status::Failed && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        m.shutdown();
        task.await.unwrap();
        let log = log_text(&mut rx);
        let v = m.view(ids[0]).unwrap();
        assert_eq!(v.status, Status::Done, "{}\n{log}", v.message);
        assert_eq!(v.link, fresh);
        assert!(log.contains(&format!("[resume] {name}")), "the file started again from zero:\n{log}");
        assert_eq!(v.file_path(), Some(dir.join(&name)));
        check_file(&dir, &name, size);
        // The partial file's notes never held the link.
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// `replace_link_with`: the fresh link's headers take the place of the old ones, and an
    /// item that is to stay paused is never started in between.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn fresh_link_with_headers_can_stay_paused() {
        let dir = test_dir("relink3");
        let (m, mut rx) = fixed(2, 0);
        let size = 16 * 1024 * 1024 + 7;
        let name = size.to_string();
        let old = format!("{BASE}/d/rw1/{size}?tok=1&expire=3&throttle=8000000");
        let ids = m.add(std::slice::from_ref(&old), &dir);
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(120);
        while m.snapshot()[0].status != Status::Failed && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        assert_eq!(m.view(ids[0]).unwrap().status, Status::Failed, "{}", log_text(&mut rx));
        let before = testkit::requests("rw1").len();
        assert!(before > 0 && testkit::requests("rw1").iter().all(|r| !r.x_test));
        let fresh = format!("{BASE}/d/rw1/{size}?tok=2");
        let header = [("X-Test".to_string(), "1".to_string())];
        // A header that is not valid: nothing changes.
        assert!(!m.replace_link_with(ids[0], &fresh, &[("Bad Name".into(), "x".into())], true));
        assert_eq!((m.view(ids[0]).unwrap().status, m.view(ids[0]).unwrap().link), (Status::Failed, old));
        // Paused while the fresh link was fetched: it takes the link and is not started.
        assert!(m.replace_link_with(ids[0], &fresh, &header, true));
        tokio::time::sleep(Duration::from_millis(900)).await;
        let v = m.view(ids[0]).unwrap();
        assert_eq!((v.status, v.link.as_str(), v.message.as_str()), (Status::Paused, fresh.as_str(), ""));
        assert_eq!(testkit::requests("rw1").len(), before, "a paused item was started");
        m.resume(&ids);
        while !m.snapshot()[0].status.is_finished() && m.snapshot()[0].status != Status::Failed && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        m.shutdown();
        task.await.unwrap();
        let log = log_text(&mut rx);
        let v = m.view(ids[0]).unwrap();
        assert_eq!(v.status, Status::Done, "{}\n{log}", v.message);
        assert!(log.contains(&format!("[resume] {name}")), "the file started again from zero:\n{log}");
        check_file(&dir, &name, size);
        let reqs = testkit::requests("rw1");
        assert!(reqs.len() > before && reqs[before..].iter().all(|r| r.x_test), "the fresh link's header was not sent: {reqs:?}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// `replace_link_with` and `replace_link`, item by item (nothing runs).
    #[test]
    fn fresh_links_headers_and_states() {
        let (m, _rx) = manager();
        let dir = std::env::temp_dir().join("fastdl-relink-states");
        let id = m.add_with_headers("https://example.com/a.bin", &dir, &[("X-Old".into(), "1".into())]).unwrap();
        let headers = |m: &Manager| -> Vec<String> { lock(&m.items)[0].job.as_ref().unwrap().headers.keys().map(|k| k.to_string()).collect() };
        let status = |m: &Manager| lock(&m.items)[0].status;
        // The old form keeps the item's headers.
        assert!(m.replace_link(id, "https://example.com/a.bin?t=2"));
        assert_eq!((headers(&m), status(&m)), (vec!["x-old".to_string()], Status::Queued));
        // The new form: the fresh link's headers; a queued item can be made to wait paused.
        assert!(m.replace_link_with(id, "https://example.com/a.bin?t=3", &[("X-New".into(), "2".into())], true));
        assert_eq!((headers(&m), status(&m)), (vec!["x-new".to_string()], Status::Paused));
        // Not asked to stay paused: a paused item still stays paused, a failed one is queued.
        assert!(m.replace_link_with(id, "https://example.com/a.bin?t=4", &[], false));
        assert_eq!((headers(&m), status(&m)), (Vec::new(), Status::Paused));
        lock(&m.items)[0].status = Status::Failed;
        assert!(m.replace_link_with(id, "https://example.com/a.bin?t=5", &[], false));
        assert_eq!(status(&m), Status::Queued);
        // Running or finished: nothing changes.
        lock(&m.items)[0].status = Status::Running;
        assert!(!m.replace_link_with(id, "https://example.com/a.bin?t=6", &[], true));
        assert_eq!((status(&m), m.view(id).unwrap().link.as_str()), (Status::Running, "https://example.com/a.bin?t=5"));
    }

    /// A panic in a thread that holds the list's lock does not take the list down.
    #[test]
    fn a_poisoned_lock_does_not_stop_the_list() {
        let (m, _rx) = manager();
        let ids = m.add(&["https://example.com/a.bin".into()], &std::env::temp_dir());
        let m2 = m.clone();
        let crashed = std::thread::spawn(move || {
            let _held = m2.items.lock().unwrap();
            panic!("a crash with the list locked (expected in this test)");
        })
        .join();
        assert!(crashed.is_err() && m.items.is_poisoned());
        assert_eq!(m.counts().queued, 1);
        m.pause(&ids);
        assert_eq!((m.counts().paused, m.snapshot().len()), (1, 1));
        m.remove(&ids, true);
        assert_eq!(m.counts().total, 0);
    }

    /// The same after a restart of the app (a new list): the fresh address of the same file,
    /// added for the same folder, continues the partial file. `.part.meta` holds no link.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn fresh_link_after_a_restart_continues_the_partial_file() {
        let dir = test_dir("relink2");
        let size = 16 * 1024 * 1024 + 9;
        let name = size.to_string();
        let (m, mut rx) = fixed(2, 0);
        m.add(&[format!("{BASE}/d/x2/{size}?tok=1&expire=3&throttle=8000000")], &dir);
        let v = run_until(&m, 120, |v| v[0].status == Status::Failed).await;
        assert_eq!(v[0].status, Status::Failed, "{}", log_text(&mut rx));
        let meta = std::fs::read_to_string(dir.join(format!("{name}.part.meta"))).expect("the partial download was not kept");
        assert!(!meta.contains("tok=") && !meta.contains("127.0.0.1"), "the link is in .part.meta: {meta}");
        drop(m);
        let (m, mut rx) = fixed(2, 0);
        m.add(&[format!("{BASE}/d/x2/{size}?tok=2")], &dir);
        let v = run_until(&m, 120, all_finished).await;
        let log = log_text(&mut rx);
        assert_eq!(v[0].status, Status::Done, "{}\n{log}", v[0].message);
        assert!(log.contains(&format!("[resume] {name}")), "the file started again from zero:\n{log}");
        check_file(&dir, &name, size);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// One answer without byte ranges, at the start or in the middle, does not cost what is there of
    /// a large file. A server that never has them sends the whole file.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn an_answer_without_ranges_does_not_cost_a_large_partial_file() {
        let dir = test_dir("full");
        let (size, there) = (48 * 1024 * 1024 + 9u64, 40 * 1024 * 1024u64);
        let begin = |name: &str| {
            let mut part = testkit::content(there);
            part.resize(size as usize, 0);
            std::fs::write(dir.join(format!("{name}.part")), part).unwrap();
            let meta = serde_json::json!({"v": 1, "url": "", "size": size, "etag": null, "last_modified": null, "remaining": [[there, size - 1]]});
            std::fs::write(dir.join(format!("{name}.part.meta")), meta.to_string()).unwrap();
        };
        let name = size.to_string();
        for (id, query, kept) in [("fu1", "full=1", true), ("fu2", "full=2", true), ("fu3", "norange=1", false)] {
            begin(&name);
            let (m, mut rx) = fixed(4, 2);
            m.add(&[format!("{BASE}/d/{id}/{size}?{query}")], &dir);
            let v = run_until(&m, 60, all_finished).await;
            let log = log_text(&mut rx);
            assert_eq!(v[0].status, Status::Done, "{id} {}\n{log}", v[0].message);
            check_file(&dir, &name, size);
            assert_eq!(log.contains(&format!("[resume] {name}")), kept, "{id}: {log}");
            assert!(!kept || !log.contains("restarting"), "{id}: {log}");
            assert!(testkit::requests(id).iter().any(|r| r.status == 200), "{id}: every answer had ranges");
            std::fs::remove_file(dir.join(&name)).unwrap();
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Begun again by the user: a server without ranges for a moment is asked once more, as at first.
    #[test]
    fn a_resumed_download_asks_again_for_ranges() {
        let (m, _rx) = manager();
        let ids = m.add(&["https://example.com/a.bin".into()], &std::env::temp_dir());
        m.pause(&ids);
        m.items.lock().unwrap()[0].job.as_mut().unwrap().asked_again = true;
        m.resume(&ids);
        assert!(!m.items.lock().unwrap()[0].job.as_ref().unwrap().asked_again);
    }

    /// `add_with_headers`: a plain link's extra headers go with every request; the view tells
    /// the file's name, the speed and the time left while it downloads.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plain_links_with_headers_and_live_numbers() {
        let dir = test_dir("hdr");
        let (m, mut rx) = fixed(2, 0);
        let size = 12 * 1024 * 1024 + 1;
        let name = size.to_string();
        let link = format!("{BASE}/d/hd1/{size}?throttle=2000000");
        assert!(m.add_with_headers(&link, &dir, &[("Bad Name".into(), "x".into())]).is_none());
        let id = m.add_with_headers(&link, &dir, &[("X-Test".into(), "1".into())]).unwrap();
        assert!(m.add_with_headers(&link, &dir, &[]).is_none(), "added twice");
        let v = m.view(id).unwrap();
        assert_eq!((v.file_name.clone(), v.speed_bps, v.eta_secs, v.file_path()), (None, 0, None, None));
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(60);
        let mut seen = None;
        while Instant::now() < until {
            let v = m.view(id).unwrap();
            if v.status.is_finished() || v.status == Status::Failed {
                break;
            }
            if v.speed_bps > 0 && v.eta_secs.is_some() && seen.is_none() {
                seen = Some((v.speed_bps, v.eta_secs.unwrap(), v.file_name.clone()));
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        m.shutdown();
        task.await.unwrap();
        let log = log_text(&mut rx);
        let v = m.view(id).unwrap();
        assert_eq!(v.status, Status::Done, "{}\n{log}", v.message);
        let (speed, eta, file) = seen.expect("no speed was shown while downloading");
        // Two connections at 2 MB/s each.
        assert!((500_000..=8_000_000).contains(&speed), "{speed}");
        assert!(eta <= 30, "{eta}");
        assert_eq!(file.as_deref(), Some(name.as_str()));
        assert_eq!((v.speed_bps, v.eta_secs), (0, None));
        assert_eq!(v.bytes(), (size, Some(size)));
        assert_eq!(v.file_path(), Some(dir.join(&name)));
        check_file(&dir, &name, size);
        let reqs = testkit::requests("hd1");
        assert!(reqs.len() >= 2 && reqs.iter().all(|r| r.x_test), "a request went out without the header: {reqs:?}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plugin_is_asked_again_when_its_address_expires() {
        let dir = test_dir("renew");
        let (m, mut rx) = fixed(2, 0);
        let size = 16 * 1024 * 1024 + 5;
        // The first address stops working (403) after 3 answers.
        m.add(&[format!("{BASE}/plugin/r1/file/{size}?tok=1&expire=3&throttle=8000000&name=renew.bin")], &dir);
        let v = run_until(&m, 60, all_finished).await;
        let log = log_text(&mut rx);
        assert_eq!(v[0].status, Status::Done, "{log}");
        check_file(&dir, "renew.bin", size);
        let reqs = testkit::requests("r1");
        assert!(reqs.iter().any(|r| r.status == 403), "the address never expired: {reqs:?}");
        assert_eq!(testkit::resolves("r1"), 2, "{log}");
        assert!(!log.contains("[retry]"), "{log}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn no_pin_redirect_follows_the_redirect_every_time() {
        let dir = test_dir("nopin");
        let (m, mut rx) = fixed(8, 0);
        let size = 6 * 1024 * 1024 + 3;
        // Every request to the plugin's address is redirected to a one-use address (Dropbox).
        m.add(&[format!("{BASE}/plugin/np1/file/{size}?nopin=1&ticketed=1&throttle=6000000&name=nopin.bin")], &dir);
        let v = run_until(&m, 60, all_finished).await;
        let log = log_text(&mut rx);
        assert_eq!(v[0].status, Status::Done, "{log}");
        check_file(&dir, "nopin.bin", size);
        let reqs = testkit::requests("np1");
        let (home, data): (Vec<_>, Vec<_>) = reqs.iter().partition(|r| r.host.starts_with("127.0.0.1"));
        assert!(data.iter().all(|r| r.status != 403), "a one-use address was reused: {reqs:?}");
        assert!(data.len() >= 3, "{reqs:?}");
        assert_eq!(home.len(), data.len(), "each request went through the redirect: {reqs:?}");
        assert!(home.iter().all(|r| r.x_test) && data.iter().all(|r| !r.x_test), "{reqs:?}");
        assert_eq!(testkit::resolves("np1"), 1, "{log}");
        // Without no_pin_redirect the redirect's target is reused (and refused here).
        let (m2, _rx2) = fixed(8, 0);
        m2.add(&[format!("{BASE}/plugin/np2/file/{size}?ticketed=1&throttle=6000000&name=pinned.bin")], &dir);
        run_until(&m2, 60, all_finished).await;
        assert!(testkit::requests("np2").iter().any(|r| r.status == 403), "the test server does not detect reuse");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn connection_group_caps_connections_across_files() {
        let dir = test_dir("group");
        let (m, mut rx) = fixed(8, 0);
        let size = 8 * 1024 * 1024 + 1;
        // Three files on one "CDN" group of at most 5 connections; each file could use 8.
        let links: Vec<String> =
            (1..=3).map(|i| format!("{BASE}/plugin/cg{i}/file/{size}?group=5&gname=cdn1&throttle=3000000&name=g{i}.bin")).collect();
        m.add(&links, &dir);
        let v = run_until(&m, 90, all_finished).await;
        let log = log_text(&mut rx);
        assert!(v.iter().all(|it| it.status == Status::Done), "{log}");
        for i in 1..=3 {
            check_file(&dir, &format!("g{i}.bin"), size);
        }
        // Counted where the connections are opened (the test server's own count lags: it notices
        // a dropped connection only at its next write).
        let most = m.ctx.hosts.peak("cdn1");
        assert!((2..=5).contains(&most), "connections in the group at once: {most}");
        assert!(testkit::max_active("group:cdn1") >= 2);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn cdn_429_waits_and_cdn_400_asks_the_plugin_again() {
        let dir = test_dir("cdn");
        let (m, mut rx) = fixed(4, 0);
        let size = 16 * 1024 * 1024 + 5;
        m.add(
            &[
                // The first address answers 400 ("Invalid Presigned Token") after 3 answers.
                format!("{BASE}/plugin/c4/file/{size}?tok=1&expire=3&exp400=1&group=16&throttle=8000000&name=c400.bin"),
                // Every request: 429 with Retry-After 7.
                format!("{BASE}/plugin/c9/file/{size}?r429=1&group=16&name=c429.bin"),
            ],
            &dir,
        );
        let v = run_until(&m, 60, |v| v[0].status == Status::Done && v[1].status == Status::Waiting).await;
        let log = log_text(&mut rx);
        assert_eq!(v[0].status, Status::Done, "{log}");
        check_file(&dir, "c400.bin", size);
        assert!(testkit::requests("c4").iter().any(|r| r.status == 400), "never expired");
        assert_eq!(testkit::resolves("c4"), 2, "{log}");
        assert_eq!(v[1].status, Status::Waiting, "{log}");
        assert!(v[1].message.contains("HTTP 429"), "{}", v[1].message);
        let wait = v[1].retry_at.unwrap().saturating_duration_since(Instant::now());
        assert!(wait > Duration::from_secs(3) && wait <= Duration::from_secs(7), "{wait:?}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// A web page instead of the file's data, at the first request or in the middle of the
    /// download: the plugin's `page_check` says what it means (a quota page waits with the
    /// plugin's message and wait; a "deleted" page fails). A page the check does not know gets
    /// the usual handling. The check never gets more than 64 KB of the page.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn web_page_instead_of_data_follows_the_plugin() {
        let dir = test_dir("pages");
        let (m, mut rx) = fixed(4, 0);
        let size = 24 * 1024 * 1024 + 5;
        m.add(
            &[
                format!("{BASE}/plugin/pg1/file/{size}?page=quota&name=pg1.bin"),
                format!("{BASE}/plugin/pg2/file/{size}?page=quota&pageafter=2&throttle=8000000&name=pg2.bin"),
                format!("{BASE}/plugin/pg3/file/{size}?page=gone&pageafter=2&throttle=8000000&name=pg3.bin"),
                format!("{BASE}/plugin/pg4/file/{size}?page=other&name=pg4.bin"),
            ],
            &dir,
        );
        let v = run_until(&m, 60, |v| {
            v[0].status == Status::Waiting
                && v[1].status == Status::Waiting
                && v[2].status == Status::Failed
                && v[3].status == Status::Failed
        })
        .await;
        let log = log_text(&mut rx);
        for i in [0, 1] {
            assert_eq!(v[i].status, Status::Waiting, "{i}: {log}");
            assert!(v[i].message.starts_with("Test host: this file's quota is used up; waiting"), "{log}");
            let wait = v[i].retry_at.unwrap().saturating_duration_since(Instant::now());
            assert!(wait > Duration::from_secs(3500) && wait <= Duration::from_secs(3600), "{wait:?}");
        }
        // pg2 had data before the page came.
        assert!(testkit::requests("pg2").iter().any(|r| r.status == 206), "{log}");
        assert_eq!(v[2].status, Status::Failed, "{log}");
        assert_eq!(v[2].message, "Test host: the file was deleted", "{log}");
        assert_eq!(v[3].status, Status::Failed, "{log}");
        assert!(v[3].message.contains("web page instead of the file"), "{}", v[3].message);
        let seen = testkit::PAGE_SEEN.load(std::sync::atomic::Ordering::SeqCst);
        assert!(seen > 0 && seen <= 64 * 1024, "page_check got {seen} bytes");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// B5: a file that fails the plugin's check is kept as `<name>.corrupt` and fails at once (no
    /// automatic new download, even with retries left); the user's Retry downloads it again from
    /// the start. Both ways of downloading: several connections, and one stream (`norange`).
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn failed_integrity_check_keeps_the_file_and_waits_for_retry() {
        let dir = test_dir("verify");
        let (m, mut rx) = fixed(8, 5);
        let size = 6 * 1024 * 1024 + 7;
        m.add(
            &[
                format!("{BASE}/plugin/vf1/file/{size}?verify=1&name=vf1.bin"),
                format!("{BASE}/plugin/vf2/file/{size}?verify=1&norange=1&name=vf2.bin"),
            ],
            &dir,
        );
        // One run of the list for the whole test (a list that was shut down stays stopped).
        let task = tokio::spawn(m.clone().run(false));
        let wait = |done: fn(&[ItemView]) -> bool| {
            let m = m.clone();
            async move {
                let until = Instant::now() + Duration::from_secs(60);
                while !done(&m.snapshot()) && Instant::now() < until {
                    tokio::time::sleep(Duration::from_millis(50)).await;
                }
                m.snapshot()
            }
        };
        let v = wait(all_finished).await;
        let log = log_text(&mut rx);
        for (i, id) in [(0, "vf1"), (1, "vf2")] {
            let name = format!("{id}.bin");
            assert_eq!(v[i].status, Status::Failed, "{log}");
            assert_eq!(
                v[i].message,
                format!("the file failed the test check (kept as {name}.corrupt); Retry downloads it again"),
                "{log}"
            );
            assert_eq!(std::fs::metadata(dir.join(format!("{name}.corrupt"))).unwrap().len(), size);
            for gone in [name.clone(), format!("{name}.part"), format!("{name}.part.meta")] {
                assert!(!dir.join(&gone).exists(), "{gone} is there");
            }
            assert_eq!((testkit::resolves(id), testkit::verifies(id)), (1, 1), "downloaded again by itself: {log}");
        }
        // Still failed a while later: nothing retries it.
        tokio::time::sleep(Duration::from_millis(1500)).await;
        assert!(m.snapshot().iter().all(|it| it.status == Status::Failed));
        // The user's Retry: a new download from the start, checked again (passes this time).
        m.retry_failed();
        let v = wait(|v| v.iter().all(|it| matches!(it.status, Status::Done | Status::Skipped))).await;
        m.shutdown();
        task.await.unwrap();
        let log = log_text(&mut rx);
        for (i, id) in [(0, "vf1"), (1, "vf2")] {
            assert_eq!(v[i].status, Status::Done, "{log}");
            check_file(&dir, &format!("{id}.bin"), size);
            assert_eq!((testkit::resolves(id), testkit::verifies(id)), (2, 2), "{log}");
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn folders_inside_folders_stop_at_depth_10() {
        let dir = test_dir("deep");
        let (m, mut rx) = fixed(2, 0);
        m.add(&[format!("{BASE}/plugin/dp/deep?n=0")], &dir);
        let v = run_until(&m, 30, |v| v.iter().any(|it| it.status == Status::Failed)).await;
        let log = log_text(&mut rx);
        assert_eq!(v.len(), 11, "{log}");
        assert!(v[..10].iter().all(|it| it.status == Status::Done && it.message == "folder: 1 link added"), "{log}");
        assert_eq!(v[10].status, Status::Failed, "{log}");
        assert!(v[10].message.contains("more than 10 levels deep"), "{}", v[10].message);
        assert_eq!(v[10].link, format!("{BASE}/plugin/dp/deep?n=10"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plugin_folder_is_replaced_by_its_links() {
        let dir = test_dir("folder");
        let (m, mut rx) = fixed(2, 0);
        let a = format!("{BASE}/plugin/fa/file/1000?name=a.bin");
        let b = format!("{BASE}/plugin/fb/file/2000?name=b.bin");
        let c = format!("{BASE}/plugin/fc/file/3000?name=c.bin");
        let folder = format!(
            "{BASE}/plugin/f1/folder?links={}",
            percent_encoding::utf8_percent_encode(&format!("{a} {b} {c} ftp://x/y"), percent_encoding::NON_ALPHANUMERIC)
        );
        let other_dir = dir.join("other");
        std::fs::create_dir_all(&other_dir).unwrap();
        m.add(&[folder.clone(), c.clone()], &dir);
        m.add(&[b.clone()], &other_dir); // same link, other folder: not a duplicate
        let v = run_until(&m, 30, |v| v.len() == 6 && all_finished(v)).await;
        let log = log_text(&mut rx);
        let links: Vec<&str> = v.iter().map(|it| it.link.as_str()).collect();
        assert_eq!(links, [folder.as_str(), &a, &b, "ftp://x/y", &c, &b], "{log}");
        assert_eq!(v[0].status, Status::Done);
        assert_eq!(v[0].message, "folder: 3 links added");
        let statuses: Vec<Status> = v.iter().map(|it| it.status).collect();
        use Status::{Done, Failed};
        assert_eq!(statuses, [Done, Done, Done, Failed, Done, Done], "{log}");
        assert!(v.iter().all(|it| it.out_dir == dir || it.link == b), "{log}");
        assert_eq!(v[5].out_dir, other_dir);
        for (name, size) in [("a.bin", 1000), ("b.bin", 2000), ("c.bin", 3000)] {
            check_file(&dir, name, size);
        }
        assert!(log.contains("folder: 3 links added"), "{log}");
        let s = m.summary();
        assert_eq!(s.completed, 4, "the folder itself is not a download");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn plugin_errors() {
        let dir = test_dir("errors");
        let (m, mut rx) = fixed(1, 1);
        let gone = format!("{BASE}/plugin/x1/gone");
        let unsupported = format!("{BASE}/plugin/x2/unsupported");
        let busy = format!("{BASE}/plugin/x3/busy");
        let retry = format!("{BASE}/plugin/x4/retry");
        let wrong_size = format!("{BASE}/plugin/x5/file/1000?size=1001");
        m.add(&[gone, unsupported, busy, retry, wrong_size], &dir);
        let v = run_until(&m, 30, |v| {
            v[2].status == Status::Waiting && v.iter().enumerate().all(|(i, it)| i == 2 || it.status == Status::Failed)
        })
        .await;
        let log = log_text(&mut rx);
        assert_eq!(v[0].status, Status::Failed, "{log}");
        assert_eq!(v[0].message, "the file was deleted");
        assert_eq!(testkit::resolves("x1"), 1, "Gone was retried");
        assert_eq!(v[1].message, "the host wants a captcha");
        assert_eq!(testkit::resolves("x2"), 1, "Unsupported was retried");
        // Busy: waits as long as the host says, not counted as a failure.
        assert_eq!(v[2].status, Status::Waiting, "{log}");
        assert_eq!(v[2].message, "download limit reached");
        assert!(log.contains("download limit reached - trying again in") && log.contains("(waiting for the host)"), "{log}");
        let wait = v[2].retry_at.unwrap().saturating_duration_since(Instant::now());
        assert!(wait > Duration::from_secs(100) && wait <= Duration::from_secs(120), "{wait:?}");
        // Retry: counted, so with 1 retry it is asked twice.
        assert_eq!(v[3].status, Status::Failed);
        assert!(v[3].message.starts_with("unexpected answer from the host"), "{}", v[3].message);
        assert_eq!(testkit::resolves("x4"), 2);
        assert!(v[4].message.contains("1001 bytes"), "{}", v[4].message);
        assert_eq!(testkit::resolves("x5"), 2);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn host_waits_are_not_failures() {
        let (m, _rx) = manager();
        let dir = std::env::temp_dir();
        let link = "https://example.com/a.bin".to_string();
        let id = m.add(std::slice::from_ref(&link), &dir)[0];
        // retries = 3: far more waits than that never fail the link.
        for _ in 0..10 {
            let job = lock(&m.items)[0].job.take().unwrap();
            lock(&m.items)[0].status = Status::Running;
            m.finished(id, Some(job), Outcome::Wait { msg: "quota".into(), retry_after: None });
            assert_eq!(m.counts().waiting, 1);
        }
        let it = &lock(&m.items)[0];
        assert_eq!(it.job.as_ref().unwrap().attempts, 0);
        // Without a time from the host: 10 s, doubling up to 80 s.
        let wait = it.retry_at().unwrap().saturating_duration_since(Instant::now());
        assert!(wait > Duration::from_secs(70) && wait <= Duration::from_secs(80), "{wait:?}");
    }

    /// `ItemView.note`: what a running item does (from its progress), empty when not running.
    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn running_items_show_their_note() {
        let dir = test_dir("note");
        let (m, _rx) = fixed(2, 0);
        let size = 8 * 1024 * 1024;
        m.add(&[format!("{BASE}/plugin/nt1/file/{size}?throttle=4000000&name=nt1.bin")], &dir);
        assert_eq!(m.snapshot()[0].note, "");
        let task = tokio::spawn(m.clone().run(false));
        let until = Instant::now() + Duration::from_secs(30);
        while m.snapshot()[0].status != Status::Running && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        m.snapshot()[0].progress.set_note("Merging video and audio...");
        assert_eq!(m.snapshot()[0].note, "Merging video and audio...");
        while !m.snapshot()[0].status.is_finished() && Instant::now() < until {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        let v = m.snapshot();
        assert_eq!(v[0].status, Status::Done);
        assert_eq!(v[0].note, "");
        m.shutdown();
        task.await.unwrap();
    }

    // ---- finished items from an earlier run (add_finished) ----

    /// A list whose client reaches nothing.
    fn offline() -> (Arc<Manager>, tokio::sync::mpsc::UnboundedReceiver<String>) {
        let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
        let client = crate::net::client_builder().proxy(reqwest::Proxy::all("http://127.0.0.1:9").unwrap()).build().unwrap();
        (Manager::new(Settings { mode: Mode::Auto, retries: 3 }, client, tx), rx)
    }

    /// Restored finished items are never downloaded again (also when their file is gone), show
    /// what was saved, and leave like any finished item.
    #[tokio::test]
    async fn restored_finished_items_never_download() {
        let dir = test_dir("restored-never");
        let (m, mut rx) = offline();
        let link = "http://127.0.0.1:9/moved.bin";
        let id = m.add_finished(link, &dir, Some("moved.bin"), Some(1000), Status::Done, "1000 B in 1 s").unwrap();
        assert_eq!(m.add_finished(link, &dir, Some("moved.bin"), Some(1000), Status::Done, ""), None, "no duplicates");
        assert!(m.add(&[link.to_string()], &dir).is_empty(), "no duplicates");
        assert_eq!(m.add_finished("http://127.0.0.1:9/x", &dir, None, None, Status::Failed, ""), None, "finished only");
        let skipped = m.add_finished("http://127.0.0.1:9/s.bin", &dir, Some("s.bin"), Some(5), Status::Skipped, "already downloaded").unwrap();
        m.resume(&[id, skipped]);
        m.retry_failed();
        m.resume_all();
        tokio::time::timeout(Duration::from_secs(10), m.clone().run(true)).await.expect("nothing to do");
        let v = m.snapshot();
        assert_eq!(v.len(), 2);
        let it = v.iter().find(|v| v.id == id).unwrap();
        assert_eq!((it.status, it.message.as_str(), it.progress.name(), it.progress.size()), (Status::Done, "1000 B in 1 s", "moved.bin".to_string(), Some(1000)));
        assert_eq!(it.progress.received.load(Relaxed), 1000);
        assert_eq!(v.iter().find(|v| v.id == skipped).map(|v| v.status), Some(Status::Skipped));
        assert_eq!(m.stats().net_bytes.load(Relaxed), 0);
        let log = log_text(&mut rx);
        assert!(!log.contains("[FAILED]"), "{log}");
        // Remove and "Clear done": the files stay.
        std::fs::write(dir.join("s.bin"), b"12345").unwrap();
        m.remove(&[skipped], true);
        assert!(dir.join("s.bin").exists());
        m.clear_finished();
        assert!(m.snapshot().is_empty());
    }
}
