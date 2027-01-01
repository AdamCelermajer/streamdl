//! What moves the bytes of a download. The queue (`queue.rs`) drives an `Engine`:
//! - `Router` gives torrents to the torrent engine (`crate::torrents`), and links to one of these:
//! - fastdl's `Manager` (segmented downloads in this process);
//! - iOS (`BridgeConfig.external_transfers`): `ExternalEngine`. Rust still resolves the
//!   link (redirects, the same-server header rule), then hands the final URL to
//!   the app (`CoreEvent::TransferReady`), which downloads it in a background URLSession and
//!   reports back (`transfer_progress`, `transfer_finished`, `transfer_failed`). iOS suspends
//!   the app in the background, so an in-process download stops there: a torrent's goes on when
//!   the app is opened again (`Torrents::wake_up`).

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::{Relaxed, SeqCst}};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use fastdl::engine::{no_answer, NO_ANSWER};
use fastdl::live::HlsLimits;
use fastdl::manager::{ItemId, ItemView, Manager, Status};
use fastdl::progress::{FileProgress, Phase as NetPhase};
use fastdl::torrent::parse_magnet;
use url::Url;

use crate::ctx::{runtime, Ctx};
use crate::types::*;

/// The calls the queue makes on fastdl's `Manager`.
pub(crate) trait Engine: Send + Sync {
    /// A new item for `link`, downloaded into `out_dir`. `download_id` is the queue entry's id.
    fn add(&self, download_id: &str, link: &str, out_dir: &Path, headers: &[(String, String)], hls: HlsLimits) -> Option<ItemId>;
    fn replace_link_with(&self, id: ItemId, link: &str, headers: &[(String, String)], paused: bool) -> bool;
    /// Another stream can take its place while it has fewer than `below` bytes: it need not be
    /// tried for long.
    fn give_up_early(&self, _id: ItemId, _below: u64) {}
    /// The device uses another network now.
    fn network_changed(&self) {}
    /// The order in which the items are worked on.
    fn set_order(&self, _ids: &[ItemId]) {}
    /// Connections that receive data now, and how many were given up because they were silent or lame.
    fn connections(&self) -> (usize, u64) {
        (0, 0)
    }
    fn pause(&self, ids: &[ItemId]);
    fn resume(&self, ids: &[ItemId]);
    fn remove(&self, ids: &[ItemId], delete_partial: bool);
    fn shutdown(&self);
    fn snapshot(&self) -> Vec<ItemView>;
    /// Starts its work on the runtime (once).
    fn start(self: Arc<Self>);
}

impl Engine for Manager {
    fn add(&self, _id: &str, link: &str, dir: &Path, headers: &[(String, String)], hls: HlsLimits) -> Option<ItemId> {
        Manager::add_limited(self, link, dir, headers, hls)
            .or_else(|| Manager::add_limited(self, link, dir, &[], hls))
    }
    fn replace_link_with(&self, id: ItemId, link: &str, headers: &[(String, String)], paused: bool) -> bool {
        Manager::replace_link_with(self, id, link, headers, paused)
    }
    fn give_up_early(&self, id: ItemId, below: u64) {
        Manager::give_up_early(self, id, below)
    }
    fn network_changed(&self) {
        Manager::network_changed(self)
    }
    fn set_order(&self, ids: &[ItemId]) {
        Manager::set_order(self, ids)
    }
    fn connections(&self) -> (usize, u64) {
        (Manager::connections(self).0, self.stats().replaced.load(Relaxed))
    }
    fn pause(&self, ids: &[ItemId]) {
        Manager::pause(self, ids)
    }
    fn resume(&self, ids: &[ItemId]) {
        Manager::resume(self, ids)
    }
    fn remove(&self, ids: &[ItemId], delete_partial: bool) {
        Manager::remove(self, ids, delete_partial)
    }
    fn shutdown(&self) {
        Manager::shutdown(self)
    }
    fn snapshot(&self) -> Vec<ItemView> {
        Manager::snapshot(self)
    }
    fn start(self: Arc<Self>) {
        runtime().spawn(self.run(false));
    }
}

// ---- torrents or links -------------------------------------------------------------------------

/// Two engines as one. An item stays with the engine it was added to; the ids tell which one
/// that is (`torrents::FIRST_ID`).
pub(crate) struct Router {
    links: Arc<dyn Engine>,
    torrents: Arc<crate::torrents::TorrentEngine>,
}

impl Router {
    pub(crate) fn new(links: Arc<dyn Engine>, torrents: Arc<crate::torrents::TorrentEngine>) -> Arc<Router> {
        Arc::new(Router { links, torrents })
    }

    fn split(ids: &[ItemId]) -> (Vec<ItemId>, Vec<ItemId>) {
        ids.iter().partition(|id| **id < crate::torrents::FIRST_ID)
    }

}

impl Engine for Router {
    fn add(&self, id: &str, link: &str, dir: &Path, headers: &[(String, String)], hls: HlsLimits) -> Option<ItemId> {
        if parse_magnet(link).is_some() {
            return self.torrents.add(id, link, dir, headers, hls);
        }
        self.links.add(id, link, dir, headers, hls)
    }
    fn replace_link_with(&self, id: ItemId, link: &str, headers: &[(String, String)], paused: bool) -> bool {
        // (The addon may offer a torrent now where it had a direct link: a new item then.)
        id < crate::torrents::FIRST_ID
            && parse_magnet(link).is_none()
            && self.links.replace_link_with(id, link, headers, paused)
    }
    fn give_up_early(&self, id: ItemId, below: u64) {
        if id < crate::torrents::FIRST_ID {
            self.links.give_up_early(id, below);
        }
    }
    fn network_changed(&self) {
        self.links.network_changed();
    }
    fn set_order(&self, ids: &[ItemId]) {
        let (links, torrents) = Self::split(ids);
        self.links.set_order(&links);
        self.torrents.set_order(&torrents);
    }
    fn connections(&self) -> (usize, u64) {
        self.links.connections()
    }
    fn pause(&self, ids: &[ItemId]) {
        let (links, torrents) = Self::split(ids);
        self.links.pause(&links);
        self.torrents.pause(&torrents);
    }
    fn resume(&self, ids: &[ItemId]) {
        let (links, torrents) = Self::split(ids);
        self.links.resume(&links);
        self.torrents.resume(&torrents);
    }
    fn remove(&self, ids: &[ItemId], delete_partial: bool) {
        let (links, torrents) = Self::split(ids);
        self.links.remove(&links, delete_partial);
        self.torrents.remove(&torrents, delete_partial);
    }
    fn shutdown(&self) {
        self.links.shutdown();
        self.torrents.shutdown();
    }
    fn snapshot(&self) -> Vec<ItemView> {
        let mut all = self.links.snapshot();
        all.extend(self.torrents.snapshot());
        all
    }
    fn start(self: Arc<Self>) {
        self.links.clone().start();
        self.torrents.clone().start();
    }
}

// ---- external transfers (iOS) ------------------------------------------------------------------

/// Failures (network, 5xx) before an item fails for good. A retry that moved
/// bytes starts the count again.
const RETRIES: u32 = 5;
/// Redirects followed while resolving a link.
const MAX_REDIRECTS: usize = 10;
/// How often the engine looks for items to resolve when nothing wakes it.
const TICK: Duration = Duration::from_secs(1);
/// How long a transfer that is ready waits for earlier ones that are not.
const WAIT_FOR_EARLIER: Duration = Duration::from_secs(5);
/// How long a server may take to answer while a link is resolved.
const ANSWER_TIMEOUT: Duration = Duration::from_secs(60);

struct Item {
    id: ItemId,
    download_id: String,
    link: String,
    headers: Vec<(String, String)>,
    out_dir: PathBuf,
    status: Status,
    message: String,
    progress: Arc<FileProgress>,
    retry_at: Option<Instant>,
    file_name: Option<String>,
    /// Handed to the app and not finished yet.
    ready: Option<Transfer>,
    /// The app knows of `ready` (`hand_over`), which is there since `ready_at`.
    told: bool,
    ready_at: Instant,
    resolving: bool,
    /// Bumped by every command, so that a resolution that was overtaken is dropped.
    generation: u64,
    failures: u32,
    /// Bytes at the last failure (a retry that got further resets `failures`).
    failed_at: u64,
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
            retry_at: self.retry_at,
            note: self.progress.note(),
            file_name: self.file_name.clone(),
            speed_bps: 0,
            eta_secs: None,
        }
    }

    fn requeue(&mut self) {
        self.generation += 1;
        self.ready = None;
        self.resolving = false;
        self.retry_at = None;
        self.message.clear();
        self.progress.set_resolving(false);
        self.progress.set_note("");
        self.status = Status::Queued;
    }

    /// A failure that can be tried again: waits, or fails after `RETRIES`.
    fn soft_fail(&mut self, msg: String) {
        let received = self.progress.received.load(Relaxed);
        if received > self.failed_at {
            self.failures = 0;
        }
        self.failed_at = received;
        self.failures += 1;
        // (Another stream can take its place: one more try, none when the server does not answer.)
        let early = self.progress.early();
        let retries = if !early { RETRIES } else if msg == NO_ANSWER { 0 } else { 1 };
        self.ready = None;
        self.resolving = false;
        self.progress.set_resolving(false);
        self.progress.set_note("");
        if self.failures > retries {
            self.status = Status::Failed;
            self.message = msg;
        } else {
            self.status = Status::Waiting;
            self.retry_at = Some(Instant::now() + Duration::from_secs(if early { 2 } else { 5u64 << (self.failures - 1).min(4) }));
            self.message = msg;
        }
    }

    fn hard_fail(&mut self, msg: String) {
        self.ready = None;
        self.resolving = false;
        self.progress.set_resolving(false);
        self.progress.set_note("");
        self.status = Status::Failed;
        self.message = msg;
    }
}

/// See the module text. Items live in memory only: the queue adds them again after a restart,
/// and the app matches the new `TransferReady` with the background task it still has.
pub(crate) struct ExternalEngine {
    ctx: Arc<Ctx>,
    /// Resolves redirects one hop at a time (the header rule).
    probe: reqwest::Client,
    items: Mutex<Vec<Item>>,
    next_id: AtomicU64,
    wake: tokio::sync::Notify,
    stopped: AtomicBool,
}

enum Resolved {
    Ready { url: String, headers: Vec<(String, String)>, name: Option<String>, size: Option<u64> },
    Retry(String),
    Fail(String),
}

impl ExternalEngine {
    pub(crate) fn new(ctx: Arc<Ctx>) -> CoreResult<Arc<ExternalEngine>> {
        let err = |e: reqwest::Error| CoreError::internal(format!("cannot create the download client: {e}"));
        Ok(Arc::new(ExternalEngine {
            ctx,
            probe: fastdl::engine::build_plain_client().map_err(err)?,
            items: Mutex::new(Vec::new()),
            next_id: AtomicU64::new(1),
            wake: tokio::sync::Notify::new(),
            stopped: AtomicBool::new(false),
        }))
    }

    fn lock(&self) -> MutexGuard<'_, Vec<Item>> {
        self.items.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The transfers handed to the app and not finished. Empty right after a start, until the
    /// restored downloads are resolved again: to clean up its background tasks the app cancels
    /// only those whose download is no longer in `downloads()`.
    pub(crate) fn active_transfers(&self) -> Vec<Transfer> {
        self.lock().iter().filter_map(|i| i.ready.clone()).collect()
    }

    pub(crate) fn transfer_progress(&self, download_id: &str, bytes_done: i64, bytes_total: Option<i64>) {
        let items = self.lock();
        // Also while it is being resolved again: after a relaunch the app's task kept running.
        if let Some(i) = items.iter().find(|i| i.download_id == download_id && !matches!(i.status, Status::Paused | Status::Failed) && !i.status.is_finished()) {
            i.progress.received.store(bytes_done.max(0) as u64, Relaxed);
            if let Some(total) = bytes_total.filter(|t| *t > 0) {
                i.progress.set_size(Some(total as u64));
            }
            i.progress.set_phase(NetPhase::Downloading);
        }
    }

    /// The app has moved the finished file to `file_path` (the `staging_path` it was given).
    pub(crate) fn transfer_finished(&self, download_id: &str, file_path: &str) -> CoreResult<()> {
        let path = PathBuf::from(file_path);
        let mut items = self.lock();
        // Any unfinished item: after a relaunch the item is resolved again while the app's task
        // (still running in the background session) finishes.
        let Some(i) = items.iter_mut().find(|i| i.download_id == download_id && !i.status.is_finished()) else {
            return Err(CoreError::not_found("no transfer with this id"));
        };
        let size = std::fs::metadata(&path).map_err(|e| CoreError::storage(format!("the finished file is not there: {e}")))?.len();
        if path.parent() != Some(i.out_dir.as_path()) {
            let name = path.file_name().map(|n| n.to_owned()).unwrap_or_else(|| "video".into());
            let to = i.out_dir.join(name);
            std::fs::rename(&path, &to).map_err(|e| CoreError::storage(format!("cannot move the finished file: {e}")))?;
        }
        i.file_name = path.file_name().map(|n| n.to_string_lossy().into_owned());
        i.progress.set_size(Some(size));
        i.progress.received.store(size, Relaxed);
        i.progress.set_phase(NetPhase::Finishing);
        i.ready = None;
        i.generation += 1;
        i.resolving = false;
        i.progress.set_resolving(false);
        i.status = Status::Done;
        Ok(())
    }

    /// The transfer failed. `http_status` 4xx: the link is dead (expired), the queue asks the
    /// addon for a new one. Otherwise (5xx, network):
    /// the same link is tried again after a pause.
    pub(crate) fn transfer_failed(&self, download_id: &str, http_status: Option<i32>, message: String) {
        let mut items = self.lock();
        let Some(i) = items.iter_mut().find(|i| i.download_id == download_id && i.ready.is_some()) else { return };
        let msg = if message.trim().is_empty() { "The download failed".to_string() } else { message };
        let dead_link = http_status.is_some_and(|s| (400..500).contains(&s));
        if dead_link {
            // The queue asks the addon for a fresh link (`replace_link_with`).
            i.hard_fail(msg);
        } else {
            i.soft_fail(msg);
        }
        drop(items);
        self.wake.notify_one();
    }

    fn emit_control(&self, download_id: String, action: TransferAction) {
        self.ctx.emit(CoreEvent::TransferControl { download_id, action });
    }

    async fn run(self: Arc<Self>) {
        while !self.stopped.load(SeqCst) {
            let now = Instant::now();
            self.hand_over();
            let due: Vec<(ItemId, u64)> = {
                let mut items = self.lock();
                items
                    .iter_mut()
                    .filter(|i| !i.resolving)
                    .filter(|i| i.status == Status::Queued || (i.status == Status::Waiting && i.retry_at.is_none_or(|t| t <= now)))
                    .map(|i| {
                        i.resolving = true;
                        i.status = Status::Running;
                        i.retry_at = None;
                        i.progress.set_resolving(true);
                        i.progress.set_phase(NetPhase::Connecting);
                        (i.id, i.generation)
                    })
                    .collect()
            };
            for (id, generation) in due {
                let me = self.clone();
                runtime().spawn(async move { me.resolve_item(id, generation).await });
            }
            tokio::select! {
                _ = self.wake.notified() => {}
                _ = tokio::time::sleep(TICK) => {}
            }
        }
    }

    async fn resolve_item(&self, id: ItemId, generation: u64) {
        let Some((link, headers, progress)) = self.lock().iter().find(|i| i.id == id).map(|i| (i.link.clone(), i.headers.clone(), i.progress.clone())) else {
            return;
        };
        let resolved = self.resolve(&link, headers, &progress).await;
        let mut items = self.lock();
        let Some(i) = items.iter_mut().find(|i| i.id == id && i.generation == generation && i.resolving) else { return };
        i.resolving = false;
        i.progress.set_resolving(false);
        match resolved {
            Resolved::Ready { url, headers, name, size } => {
                let name = name.map(|n| sanitize(&n)).filter(|n| !n.is_empty()).map_or_else(|| "video".into(), |n| fastdl::naming::finished(&n));
                if size.is_some() {
                    i.progress.set_size(size);
                }
                i.progress.set_note("");
                i.file_name = None;
                let transfer = Transfer {
                    download_id: i.download_id.clone(),
                    url,
                    headers: headers.into_iter().collect(),
                    staging_path: i.out_dir.join(&name).to_string_lossy().into_owned(),
                    expected_size: size.map(|s| s as i64),
                };
                i.ready = Some(transfer);
                i.told = false;
                i.ready_at = Instant::now();
            }
            Resolved::Retry(msg) => i.soft_fail(msg),
            Resolved::Fail(msg) => i.hard_fail(msg),
        }
        drop(items);
        self.wake.notify_one();
    }

    /// Hands what is ready to the app, in the order of the list: the system begins them in that
    /// order. One waits a moment for those before it that are still being looked up.
    fn hand_over(&self) {
        let mut ready = Vec::new();
        {
            let mut items = self.lock();
            let mut before = false;
            for i in items.iter_mut() {
                if let Some(transfer) = i.ready.as_ref().filter(|_| !i.told) {
                    if before && i.ready_at.elapsed() < WAIT_FOR_EARLIER {
                        continue;
                    }
                    i.told = true;
                    ready.push(transfer.clone());
                }
                before |= i.resolving;
            }
        }
        for transfer in ready {
            self.ctx.emit(CoreEvent::TransferReady { transfer });
        }
    }

    async fn resolve(&self, link: &str, headers: Vec<(String, String)>, progress: &FileProgress) -> Resolved {
        if !self.ctx.is_online() {
            return Resolved::Retry("There is no network connection".into());
        }
        match self.follow(link, headers, progress).await {
            Ok((url, headers, name, size)) => Resolved::Ready { url: url.to_string(), headers, name, size },
            Err(e) => e,
        }
    }

    /// Follows redirects one hop at a time (a 1-byte GET), so that the app gets the final URL:
    /// a background URLSession follows redirects without asking, and the request headers may
    /// only go to the server they were given for (`same_server`). Also learns the size and the
    /// file name when the server tells them.
    async fn follow(
        &self,
        url: &str,
        mut headers: Vec<(String, String)>,
        progress: &FileProgress,
    ) -> Result<(Url, Vec<(String, String)>, Option<String>, Option<u64>), Resolved> {
        let mut url = Url::parse(url).map_err(|_| Resolved::Fail("The download link is not valid".into()))?;
        for _ in 0..=MAX_REDIRECTS {
            if fastdl::live::is_hls_address(&url) {
                return Err(Resolved::Fail("This playlist can only be played on this device".into()));
            }
            let mut req = self.probe.get(url.clone()).header(reqwest::header::RANGE, "bytes=0-0");
            for (k, v) in &headers {
                req = req.header(k.as_str(), v.as_str());
            }
            let resp = tokio::select! {
                r = req.send() => r.map_err(|e| Resolved::Retry(net_reason(&e).into()))?,
                _ = no_answer(progress, ANSWER_TIMEOUT) => return Err(Resolved::Retry(NO_ANSWER.into())),
            };
            let status = resp.status();
            if status.is_redirection() {
                let next = resp
                    .headers()
                    .get(reqwest::header::LOCATION)
                    .and_then(|l| l.to_str().ok())
                    .and_then(|l| url.join(l).ok())
                    .ok_or_else(|| Resolved::Fail("The server sent a broken redirect".into()))?;
                if !same_server(&url, &next) {
                    headers.clear();
                }
                url = next;
                continue;
            }
            if status.is_success() {
                let size = resp
                    .headers()
                    .get(reqwest::header::CONTENT_RANGE)
                    .and_then(|v| v.to_str().ok())
                    .and_then(|v| v.rsplit('/').next())
                    .and_then(|v| v.trim().parse::<u64>().ok())
                    .or_else(|| if status.as_u16() == 200 { resp.content_length() } else { None });
                if let Some(why) = fastdl::live::not_a_file(resp.headers(), size) {
                    return Err(Resolved::Fail(why.into()));
                }
                let name = resp
                    .headers()
                    .get(reqwest::header::CONTENT_DISPOSITION)
                    .and_then(|v| v.to_str().ok())
                    .and_then(disposition_name)
                    .or_else(|| url_name(&url));
                return Ok((url, headers, name, size));
            }
            let code = status.as_u16();
            let msg = format!("The server answered {code}");
            return Err(if (400..500).contains(&code) && code != 429 { Resolved::Fail(msg) } else { Resolved::Retry(msg) });
        }
        Err(Resolved::Fail("Too many redirects".into()))
    }
}

impl Engine for ExternalEngine {
    fn add(&self, download_id: &str, link: &str, out_dir: &Path, headers: &[(String, String)], _hls: HlsLimits) -> Option<ItemId> {
        let id = self.next_id.fetch_add(1, SeqCst);
        let mut items = self.lock();
        // One item per download: a new one replaces the old (the app gets a new TransferReady).
        items.retain(|i| i.download_id != download_id);
        items.push(Item {
            id,
            download_id: download_id.to_string(),
            link: link.to_string(),
            headers: headers.to_vec(),
            out_dir: out_dir.to_path_buf(),
            status: Status::Queued,
            message: String::new(),
            progress: Arc::new(FileProgress::new(id, link.to_string())),
            retry_at: None,
            file_name: None,
            ready: None,
            told: false,
            ready_at: Instant::now(),
            resolving: false,
            generation: 0,
            failures: 0,
            failed_at: 0,
        });
        drop(items);
        self.wake.notify_one();
        Some(id)
    }

    fn replace_link_with(&self, id: ItemId, link: &str, headers: &[(String, String)], paused: bool) -> bool {
        let mut items = self.lock();
        let Some(i) = items.iter_mut().find(|i| i.id == id) else { return false };
        i.link = link.to_string();
        i.headers = headers.to_vec();
        i.failures = 0;
        i.requeue();
        if paused {
            i.status = Status::Paused;
        }
        drop(items);
        self.wake.notify_one();
        true
    }

    fn set_order(&self, ids: &[ItemId]) {
        self.lock().sort_by_key(|i| ids.iter().position(|id| *id == i.id).unwrap_or(usize::MAX));
        self.wake.notify_one();
    }

    fn give_up_early(&self, id: ItemId, below: u64) {
        if let Some(i) = self.lock().iter().find(|i| i.id == id) {
            i.progress.set_early_below(below);
        }
    }

    fn pause(&self, ids: &[ItemId]) {
        let mut stop = Vec::new();
        for i in self.lock().iter_mut().filter(|i| ids.contains(&i.id) && !i.status.is_finished()) {
            if i.ready.is_some() {
                stop.push(i.download_id.clone());
            }
            i.generation += 1;
            i.ready = None;
            i.resolving = false;
            i.progress.set_resolving(false);
            i.status = Status::Paused;
        }
        for id in stop {
            self.emit_control(id, TransferAction::Pause);
        }
    }

    fn resume(&self, ids: &[ItemId]) {
        for i in self.lock().iter_mut().filter(|i| ids.contains(&i.id) && matches!(i.status, Status::Paused | Status::Failed)) {
            i.failures = 0;
            i.requeue();
        }
        self.wake.notify_one();
    }

    fn remove(&self, ids: &[ItemId], _delete_partial: bool) {
        let mut gone = Vec::new();
        self.lock().retain(|i| {
            if !ids.contains(&i.id) {
                return true;
            }
            if !i.status.is_finished() {
                gone.push(i.download_id.clone());
            }
            false
        });
        for id in gone {
            self.emit_control(id, TransferAction::Cancel);
        }
    }

    fn shutdown(&self) {
        self.stopped.store(true, SeqCst);
        self.wake.notify_one();
    }

    fn snapshot(&self) -> Vec<ItemView> {
        self.lock().iter().map(Item::view).collect()
    }

    fn start(self: Arc<Self>) {
        runtime().spawn(self.run());
    }
}

fn same_server(a: &Url, b: &Url) -> bool {
    a.scheme() == b.scheme() && a.host_str() == b.host_str() && a.port_or_known_default() == b.port_or_known_default()
}

/// The reason of a failed request, without its URL (signed links carry secrets).
fn net_reason(e: &reqwest::Error) -> &'static str {
    if e.is_timeout() {
        NO_ANSWER
    } else if e.is_connect() {
        "Cannot reach the server: cannot connect"
    } else {
        "Cannot reach the server: the connection failed"
    }
}

fn disposition_name(v: &str) -> Option<String> {
    let lower = v.to_ascii_lowercase();
    if let Some(at) = lower.find("filename*=") {
        let rest = &v[at + 10..];
        let value = rest.split(';').next()?.trim();
        let encoded = value.rsplit("''").next()?;
        return percent_encoding::percent_decode_str(encoded.trim_matches('"')).decode_utf8().ok().map(|s| s.into_owned());
    }
    let at = lower.find("filename=")?;
    let value = v[at + 9..].split(';').next()?.trim().trim_matches('"');
    (!value.is_empty()).then(|| value.to_string())
}

fn url_name(url: &Url) -> Option<String> {
    let last = url.path_segments()?.filter(|s| !s.is_empty()).next_back()?;
    let name = percent_encoding::percent_decode_str(last).decode_utf8().ok()?.into_owned();
    (!name.is_empty()).then_some(name)
}

/// A file name that is safe in a folder (no separators, no control characters).
fn sanitize(name: &str) -> String {
    let clean: String = name.chars().map(|c| if c == '/' || c == '\\' || c == ':' || c.is_control() { '_' } else { c }).collect();
    let mut clean = clean.trim().trim_matches('.').to_string();
    if clean.len() > 240 {
        // (The end stays: it says what the file is. A name has at most 255 bytes.)
        clean.drain(clean.floor_char_boundary(180)..clean.ceil_char_boundary(clean.len() - 60));
    }
    clean
}

/// The `TransferReady` events the tests saw.
#[cfg(test)]
pub(crate) fn transfers_in(events: &[CoreEvent]) -> Vec<Transfer> {
    events.iter().filter_map(|e| if let CoreEvent::TransferReady { transfer } = e { Some(transfer.clone()) } else { None }).collect()
}
