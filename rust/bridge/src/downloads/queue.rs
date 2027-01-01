//! The queue itself: the entries, the supervisor that follows fastdl's Manager, and what the
//! user's commands do. See the module text in `mod.rs`.

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering::{Relaxed, SeqCst};
use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::{Duration, Instant};

use fastdl::engine::NO_ANSWER;
use fastdl::manager::{ItemId, ItemView, Manager, Mode, Settings, Status};

use super::engine::{Engine, ExternalEngine, Router};
use fastdl::progress::Phase as NetPhase;
use sha2::{Digest, Sha256};

use super::pace::Pace;
use super::stored::{self, clean};
use super::{Downloads, Refetch};
use crate::ctx::{runtime, Ctx};
use crate::offline::db::{Row, RowState};
use crate::offline::place::COPY_LATER;
use crate::offline::{paths, subs, Offline};
use crate::torrents::{self, Rules, Torrents};
use crate::types::*;

/// How often the Manager is looked at.
const TICK: Duration = Duration::from_millis(250);
/// Progress-only `DownloadsChanged` events are at least this far apart (state changes are sent
/// at once).
const EMIT_EVERY: Duration = Duration::from_millis(500);
/// Files at once, and connections for all of them together: most for the first (`fastdl`'s
/// `order.rs`). Not fastdl's automatic tuning (which goes up to 64 files and 128 connections, sized
/// for a desktop): servers ask for few connections per file, and a phone should not open dozens.
const PARALLEL: usize = 3;
const CONNECTIONS: usize = 12;
/// Times fastdl tries a failing link again (with growing pauses) before it gives up.
const RETRIES: u32 = 5;
const POSTER_MAX_BYTES: usize = 8 * 1024 * 1024;

pub(super) const TORRENTS_OFF: &str = "Torrents are off. Turn them on in Settings";
pub(super) const NO_TORRENTS: &str = "This stream is a torrent. Torrents do not work on this device";
const WAITING_NETWORK: &str = "Waiting for a network connection";
const WAITING_WIFI: &str = "Waiting for Wi-Fi";
const AFTER_FILM: &str = "Goes on after the film";
/// The system has ended the app's background work: it lets it go on later, or the app is opened.
const BY_SYSTEM: &str = "Stopped by the system for now";
/// It runs, but nothing comes.
const NOTHING_COMES: &str = "Waiting for the network";
const OTHER_STREAM: &str = "This video is already in the download queue";
const KEPT_FOR_LATER: &str = "This video already has a download that cannot be opened right now: the app could not read its \
                              secure storage. Restart the app, then try again";
/// The drive it is on is unplugged.
const AWAY: &str = "The download folder cannot be used";
const PLACEHOLDER: &str =
    "The video is not ready yet. Try again in a few minutes";
/// A stream was of no use, and the next one is being connected to.
const NEXT_STREAM: &str = "Trying another stream";
/// Streams kept to be tried when the picked one is of no use.
const MAX_OTHERS: usize = 4;
/// An addon's "downloading"/"failed" clip is a few MB.
const PLACEHOLDER_MAX_BYTES: u64 = 40 * 1024 * 1024;
/// The same when only a text names the size: that can be a whole season's (`expected_size`).
const PLACEHOLDER_BY_TEXT_MAX_BYTES: u64 = 10 * 1024 * 1024;

/// While a download runs, its byte counts are written to its row at most this often (at once
/// when it stops). They are what a restart shows until the transfer runs again.
const SAVE_BYTES_EVERY: Duration = Duration::from_secs(5);

/// A poster that is not saved yet is looked for at most this often.
const POSTER_CHECK_EVERY: Duration = Duration::from_secs(2);

/// A torrent's download failed because torrents could not be fetched then.
fn torrents_were_off(msg: &str) -> bool {
    msg == TORRENTS_OFF || msg == NO_TORRENTS
}

/// A partial file of fastdl's is in this folder.
fn has_part(dir: &Path) -> bool {
    let part = |e: std::fs::DirEntry| e.file_name().to_string_lossy().ends_with(".part");
    std::fs::read_dir(dir).is_ok_and(|rd| rd.flatten().any(part))
}

enum Phase {
    /// In the Manager (queued, connecting, downloading, waiting for the host), or waiting for a
    /// fresh link (`Entry::asking`).
    Active,
    /// Paused by the user. (It can wait for a fresh link too: `resume` goes on with that.)
    Paused,
    /// Downloaded: its file is being moved into the library (`finalize_task`, not under the
    /// state lock). Shown as downloading; the user's commands leave it alone, except cancel.
    Finalizing,
    /// Stopped with this reason; not in the Manager. `retry` restarts it.
    Failed(String),
}

/// The entry's direct link is dead: the addon is asked for a fresh one before the download
/// goes on. Its failed item, if it has one, stays in the Manager and takes the fresh link
/// (`replace_link`), so the partial file is continued. Separate from `Phase`: pausing and
/// resuming while the question runs must neither lose the answer nor start the dead link.
struct Asking {
    /// The Manager's failure that led here: without a fresh link the download fails with it.
    /// None: the user's retry (the old link is then tried once more).
    failure: Option<String>,
    /// The question that is running (`Entry::asked` when it was sent). None: not sent yet, it
    /// waits for the network or for the user to resume.
    task: Option<u64>,
}

/// What the addon said when it was asked for a stream again.
enum Answer {
    Fresh(StreamItem),
    /// It answered, and does not offer the stream any more.
    Gone,
    /// It was not reached (no network, a timeout): nothing is known about the link.
    Unreachable,
}

#[derive(Clone, PartialEq)]
struct Live {
    state: DownloadState,
    downloaded: u64,
    total: Option<u64>,
    speed: u64,
    left: Option<i64>,
    /// What it waits for ("Waiting for Wi-Fi").
    note: Option<String>,
}

struct Entry {
    hls: fastdl::live::HlsLimits,
    id: String,
    /// When its title's turn is (`Row::turn`).
    turn: i64,
    /// The profiles that have it, as in the database (`Db::profiles_of`).
    profiles: Vec<String>,
    meta: MetaSnapshot,
    stream: StreamItem,
    /// The app picked the stream: these are the next best ones (`Downloads::next_stream`).
    /// Empty when the user picked it: nothing else is downloaded in its place then.
    others: VecDeque<StreamItem>,
    /// How many streams of the list were of no use since it was last begun.
    tried: usize,
    /// The downloads folder it was begun in, where it stays (`Downloads::folder_of`).
    folder: PathBuf,
    /// Its item in the Manager, if it has one.
    mid: Option<ItemId>,
    phase: Phase,
    /// Its Manager item is paused because there is no network, or because it has to wait for
    /// Wi-Fi or the end of a film (`Downloads::held`).
    net_paused: bool,
    /// Failed because torrents are off: restarted when they are turned on.
    torrents_off: bool,
    /// Failed because the addon could not be reached for a fresh link: asked again the next
    /// time the network comes back.
    net_failed: bool,
    /// Bytes we had when the addon was last asked for a fresh link and that question was
    /// settled: it answered, or the user's retry did not reach it and the old link is tried
    /// once more. A new failure asks again only after progress since then (None: not settled
    /// in this run).
    refetch_bytes: Option<u64>,
    /// Waiting for a fresh link.
    asking: Option<Asking>,
    /// Counts the questions sent for this entry: an answer to an older one is dropped.
    asked: u64,
    /// The saved poster, once it is there (looked for at most every `POSTER_CHECK_EVERY`).
    poster_file: Option<String>,
    poster_checked: Option<Instant>,
    live: Live,
    /// `live`'s byte counts are from before its Manager item started (kept from the last run:
    /// restored after a restart, or the item was added again): they stay until the item opens
    /// its file and has numbers of its own. Without this a paused download would show nothing
    /// after a restart, its item never having run.
    stale: bool,
    /// The byte counts last written to the row (`Db::set_bytes`), and when.
    saved: (u64, Option<u64>),
    saved_at: Option<Instant>,
    pace: Pace,
}

impl Entry {
    fn new(id: String, meta: MetaSnapshot, stream: StreamItem, folder: PathBuf) -> Entry {
        Entry {
            hls: Default::default(),
            id,
            turn: i64::MAX,
            profiles: Vec::new(),
            meta,
            stream,
            others: VecDeque::new(),
            tried: 0,
            folder,
            mid: None,
            phase: Phase::Active,
            net_paused: false,
            torrents_off: false,
            net_failed: false,
            refetch_bytes: None,
            asking: None,
            asked: 0,
            poster_file: None,
            poster_checked: None,
            live: Live { state: DownloadState::Queued, downloaded: 0, total: None, speed: 0, left: None, note: None },
            stale: true,
            saved: (0, None),
            saved_at: None,
            pace: Pace::default(),
        }
    }

    /// Titles in the order they were asked for; the episodes of one as they are watched, specials last.
    fn place(&self) -> (i64, bool, i32, i32) {
        let season = self.meta.season.unwrap_or(0);
        (self.turn, season == 0, season, self.meta.episode.unwrap_or(0))
    }

    fn is_of(&self, who: &str) -> bool {
        self.profiles.iter().any(|p| p == who)
    }

    /// Where it is kept while it is worked on.
    fn staging(&self) -> PathBuf {
        paths::staging_dir(&self.folder, &self.id)
    }

    fn state(&self) -> DownloadState {
        match (&self.phase, &self.asking) {
            (Phase::Active, Some(asking)) if asking.task.is_some() => DownloadState::Preparing,
            // Waits for the network before the addon can be asked.
            (Phase::Active, Some(_)) => DownloadState::Queued,
            (Phase::Active, None) => self.live.state,
            (Phase::Paused, _) => DownloadState::Paused,
            // Its file waits for the end of a film.
            (Phase::Finalizing, _) if self.live.note.is_some() => DownloadState::Queued,
            (Phase::Finalizing, _) => DownloadState::Downloading,
            (Phase::Failed(_), _) => DownloadState::Failed,
        }
    }

    fn is_active(&self) -> bool {
        matches!(self.state(), DownloadState::Queued | DownloadState::Preparing | DownloadState::Downloading)
    }

    fn total(&self) -> Option<u64> {
        self.live.total.or(self.stream.size_bytes.filter(|s| *s > 0).map(|s| s as u64))
    }

    fn progress(&self) -> f32 {
        match self.total() {
            Some(t) if t > 0 => (self.live.downloaded as f64 / t as f64).clamp(0.0, 1.0) as f32,
            _ => 0.0,
        }
    }

    fn row_state(&self) -> (RowState, Option<&str>) {
        match &self.phase {
            Phase::Paused => (RowState::Paused, None),
            // (It goes on at the next start with the drive.)
            Phase::Failed(m) if m == AWAY => (RowState::Queued, None),
            Phase::Failed(m) => (RowState::Failed, Some(m.as_str())),
            Phase::Active | Phase::Finalizing => (RowState::Queued, None),
        }
    }

    /// `len`: the size of its finished file.
    fn finalize_job(&self, len: u64) -> FinalizeJob {
        FinalizeJob {
            id: self.id.clone(),
            meta: self.meta.clone(),
            staging: self.staging(),
            mid: self.mid,
            size_hint: expected_size(&self.stream, len),
            filename: self.stream.filename.clone(),
            group: self.stream.binge_group.clone(),
        }
    }
}

pub(super) struct State {
    entries: Vec<Entry>,
    last_emit: Instant,
    /// Byte counts changed since the last event, and it was too early to send another one.
    unsent: bool,
    /// The connectivity `apply_online` last saw (it acts on the change to "online").
    online: bool,
    /// The order the engine was last told.
    order: Vec<ItemId>,
}

/// What `finalize` needs of an entry (it runs without the state lock).
struct FinalizeJob {
    id: String,
    meta: MetaSnapshot,
    staging: PathBuf,
    mid: Option<ItemId>,
    /// The size and file name the addon named for the stream.
    size_hint: Option<i64>,
    filename: Option<String>,
    /// `StreamItem::binge_group` of the stream.
    group: Option<String>,
}

/// The entry in a line of the diary (`log.rs`): nothing that names it.
fn told(e: &Entry) -> String {
    let mut text = format!("{}: {:?}", &e.id[..4.min(e.id.len())], e.state());
    if let Some(note) = e.live.note.as_deref().filter(|_| matches!(e.phase, Phase::Active)) {
        text += &format!(" ({})", super::log::plain(note));
    }
    if let Phase::Failed(why) = &e.phase {
        text += &format!(" ({})", super::log::plain(why));
    }
    if let Some(total) = e.total() {
        text += &format!(" {} of {} MB", e.live.downloaded / 1_000_000, total / 1_000_000);
    }
    text
}

/// Download ids are new for every download (also for a video that is downloaded again).
pub(crate) fn new_id(meta: &MetaSnapshot) -> String {
    let nanos = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0);
    let mut h = Sha256::new();
    h.update(meta.meta_id.as_bytes());
    h.update([0]);
    h.update(meta.video_id.as_bytes());
    h.update(nanos.to_le_bytes());
    hex::encode(&h.finalize()[..8])
}

fn torrent_hash(s: &StreamItem) -> Option<String> {
    match &s.source {
        StreamSource::Torrent { info_hash, .. } => torrents::hash_of(info_hash),
        _ => None,
    }
}

fn non_empty(s: String) -> Option<String> {
    (!s.trim().is_empty()).then_some(s)
}

/// The finished file in a staging folder: the largest file that is not a partial download.
fn finished_file(dir: &Path) -> Option<PathBuf> {
    let mut best: Option<(u64, PathBuf)> = None;
    for e in std::fs::read_dir(dir).ok()?.flatten() {
        let name = e.file_name().to_string_lossy().to_lowercase();
        if name.ends_with(".part") || name.ends_with(".meta") || name.ends_with(".tmp") {
            continue;
        }
        let Ok(md) = e.metadata() else { continue };
        if md.is_file() && best.as_ref().is_none_or(|(len, _)| md.len() > *len) {
            best = Some((md.len(), e.path()));
        }
    }
    best.map(|(_, p)| p)
}

/// Some addons answer with a short clip ("your file is being downloaded", "download
/// failed") when the real file is not ready: a valid video, so the download itself succeeds.
/// `expected`: the size the addon named for the stream, if any.
pub(super) fn is_placeholder(name: &str, len: u64, expected: Option<i64>) -> bool {
    if len >= PLACEHOLDER_MAX_BYTES {
        return false;
    }
    // Far smaller than the addon said (a real size hint is never off by half).
    let expected = expected.filter(|s| *s > 0).map(|s| s as u64).unwrap_or(0);
    if expected >= 2 * PLACEHOLDER_MAX_BYTES && len < expected / 2 {
        return true;
    }
    // The clips' own names (some addons: downloading_v2.mp4, failed_download_v2.mp4, ...).
    let stem = name.to_ascii_lowercase();
    let stem = stem.rsplit_once('.').map_or(stem.as_str(), |(s, _)| s);
    const CLIPS: [&str; 12] = [
        "downloading",
        "download_failed",
        "failed_download",
        "failed_access",
        "failed_rar",
        "failed_opening",
        "failed_unexpected",
        "failed_infringement",
        "limits_exceeded",
        "blocked_access",
        "torrent_not_downloaded",
        "transfer_error",
    ];
    CLIPS.iter().any(|c| stem == *c || stem.strip_prefix(c).is_some_and(|rest| rest.starts_with("_v")))
}

/// The size the addon names for a file of `len` bytes: in the stream's own field, else in the text
/// of its row, where most addons write it. None for a torrent: it has no placeholder clips, and
/// the size may be that of the whole torrent.
fn expected_size(s: &StreamItem, len: u64) -> Option<i64> {
    if stored::is_torrent(s) {
        return None;
    }
    s.size_bytes.filter(|size| *size > 0).or_else(|| {
        let texts = [&s.description, &s.name].into_iter().flatten();
        texts.filter(|_| len < PLACEHOLDER_BY_TEXT_MAX_BYTES).find_map(|text| size_in(text))
    })
}

/// The size in a text ("1.4 GB"): the one behind the disk sign, else the first.
pub(super) fn size_in(text: &str) -> Option<i64> {
    if let Some(size) = text.split_once('\u{1F4BE}').and_then(|(_, rest)| size_at(rest.trim_start())) {
        return Some(size);
    }
    let mut before = ' ';
    text.char_indices().find_map(|(i, c)| {
        let begins = c.is_ascii_digit() && !before.is_alphanumeric() && !matches!(before, '.' | ',');
        before = c;
        begins.then(|| size_at(&text[i..])).flatten()
    })
}

/// The size a text begins with.
fn size_at(text: &str) -> Option<i64> {
    let end = text.find(|c: char| !(c.is_ascii_digit() || matches!(c, '.' | ',')))?;
    let number: f64 = text[..end].replace(',', ".").parse().ok()?;
    let unit = text[end..].trim_start_matches([' ', '\u{A0}']).to_ascii_uppercase();
    let power = "KMGT".find(unit.chars().next()?)? as i32 + 1;
    let rest = unit[1..].strip_prefix('I').unwrap_or(&unit[1..]).strip_prefix('B')?;
    let ends = !rest.starts_with(|c: char| c.is_alphanumeric());
    ends.then(|| (number * 1024f64.powi(power)) as i64).filter(|size| *size > 0)
}

/// The streams that may take the place of `picked`: not the same one again, and a torrent only for
/// a torrent (the user was asked about that one, not about a link).
fn usable_others(picked: &StreamItem, others: Vec<StreamItem>) -> VecDeque<StreamItem> {
    let mut out: VecDeque<StreamItem> = VecDeque::new();
    for s in others {
        let known = stored::same_stream(&s, picked) || out.iter().any(|o| stored::same_stream(&s, o));
        if !known && stored::link_of(&s).is_some() && (stored::is_torrent(picked) || !stored::is_torrent(&s)) && out.len() < MAX_OTHERS {
            out.push_back(s);
        }
    }
    out
}

/// The finished file of a staging folder goes into the library and is recorded there.
/// `record(address, size)`: Ok(false) = the download is gone from the queue (cancelled meanwhile).
/// Whatever fails, nothing is left in the library without its record: the file is in the
/// staging folder (a retry finds it there), or removed when the download was cancelled.
/// Blocking file work: never under the state lock, never on a runtime worker.
fn move_into_library(offline: &Offline, staging: &Path, job: &FinalizeJob, record: impl FnOnce(&str, u64) -> Result<bool, String>) -> Result<String, String> {
    let file = finished_file(staging).ok_or_else(|| "The downloaded file is missing".to_string())?;
    let name = file.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let len = std::fs::metadata(&file).map(|m| m.len()).unwrap_or(0);
    if is_placeholder(&name, len, job.size_hint) {
        // Not into the library. The clip goes, or the next try would find it and stop there.
        let _ = std::fs::remove_file(&file);
        return Err(PLACEHOLDER.to_string());
    }
    let ext = paths::pick_extension(&name, job.filename.as_deref());
    offline.put_finished(&file, &job.meta, &ext, record)
}

/// Saves the image at `url` as `dest` (nothing happens if `dest` exists). Best effort. The episodes
/// of a series have one poster: it is fetched once, the others wait for that.
async fn save_image(http: reqwest::Client, url: String, dest: PathBuf) {
    static SAVING: Mutex<BTreeMap<PathBuf, Weak<tokio::sync::Mutex<()>>>> = Mutex::new(BTreeMap::new());
    let one = {
        let mut saving = SAVING.lock().unwrap_or_else(|e| e.into_inner());
        saving.retain(|_, one| one.strong_count() > 0);
        let one = saving.get(&dest).and_then(Weak::upgrade).unwrap_or_default();
        saving.insert(dest.clone(), Arc::downgrade(&one));
        one
    };
    let _one = one.lock().await;
    if dest.exists() || !(url.starts_with("http://") || url.starts_with("https://")) {
        return;
    }
    let Ok(mut resp) = http.get(&url).timeout(Duration::from_secs(30)).send().await else { return };
    if !resp.status().is_success() || resp.content_length().is_some_and(|l| l as usize > POSTER_MAX_BYTES) {
        return;
    }
    // Read in pieces: a server that names no length must not fill the memory.
    let mut bytes = Vec::new();
    loop {
        match resp.chunk().await {
            Ok(Some(piece)) if bytes.len() + piece.len() <= POSTER_MAX_BYTES => bytes.extend_from_slice(&piece),
            Ok(None) => break,
            _ => return,
        }
    }
    if bytes.is_empty() {
        return;
    }
    let Some(parent) = dest.parent() else { return };
    if std::fs::create_dir_all(parent).is_err() {
        return;
    }
    let mut tmp = dest.clone().into_os_string();
    tmp.push(".tmp");
    let tmp = PathBuf::from(tmp);
    if std::fs::write(&tmp, &bytes).is_ok() && std::fs::rename(&tmp, &dest).is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
}

impl Downloads {
    pub(super) fn with_refetch(ctx: Arc<Ctx>, offline: Arc<Offline>, refetch: Arc<dyn Refetch>) -> CoreResult<Arc<Downloads>> {
        Self::with_rules(ctx, offline, refetch, Rules::default())
    }

    pub(crate) fn with_rules(
        ctx: Arc<Ctx>,
        offline: Arc<Offline>,
        refetch: Arc<dyn Refetch>,
        torrent_rules: Rules,
    ) -> CoreResult<Arc<Downloads>> {
        let staging = paths::staging_root(&ctx.downloads_dir);
        std::fs::create_dir_all(&staging)
            .map_err(|e| CoreError::storage(format!("cannot create the downloads folder: {e}")))?;
        let client = fastdl::engine::build_client()
            .map_err(|e| CoreError::internal(format!("cannot create the download client: {e}")))?;
        // fastdl's activity log names the links (signed, some carry a key): read and dropped.
        let (log_tx, mut log_rx) = tokio::sync::mpsc::unbounded_channel::<String>();
        let torrents = Torrents::new(ctx.clone(), torrent_rules);
        let (links, external): (Arc<dyn Engine>, _) = if ctx.config.external_transfers {
            let e = ExternalEngine::new(ctx.clone())?;
            (e.clone() as Arc<dyn Engine>, Some(e))
        } else {
            let m = Manager::new(Settings { mode: Mode::InOrder { files: PARALLEL, connections: CONNECTIONS }, retries: RETRIES }, client, log_tx);
            (m as Arc<dyn Engine>, None)
        };
        let manager = Router::new(links, torrents::TorrentEngine::new(torrents.clone()));
        let rows = offline.db().queue()?;
        let ctx_dir = ctx.data_dir.clone();
        let me = Arc::new_cyclic(|weak| Downloads {
            me: weak.clone(),
            ctx,
            offline,
            refetch,
            manager,
            moves: tokio::sync::Semaphore::new(2),
            external,
            torrents,
            diary: super::log::Diary::new(&ctx_dir),
            state: Mutex::new(State { entries: Vec::new(), last_emit: Instant::now(), unsent: false, online: true, order: Vec::new() }),
            wake: tokio::sync::Notify::new(),
            emit_gate: Mutex::new(()),
            subs_gate: Mutex::new(()),
            stopped: std::sync::atomic::AtomicBool::new(false),
            #[cfg(test)]
            looks: Default::default(),
        });
        me.take_over(&rows);
        let whole = me.restore(rows);
        me.remove_orphans(&staging);
        let weak = me.me.clone();
        me.torrents.set_queue(move || weak.upgrade().and_then(|me| me.torrent_hashes()));
        let rt = runtime();
        rt.spawn(async move { while log_rx.recv().await.is_some() {} });
        me.manager.clone().start();
        rt.spawn(me.clone().supervise());
        for job in whole {
            rt.spawn(me.clone().finalize_task(job));
        }
        Ok(me)
    }

    /// Stops the Manager and the supervisor (progress is saved). The queue stays as it is, and goes
    /// on when the app is started again.
    pub(crate) fn shutdown(&self) {
        self.stopped.store(true, SeqCst);
        self.manager.shutdown();
        self.wake.notify_one();
    }

    /// `shutdown`, and waits until what has arrived is on the disk with a note of how much that is.
    pub(crate) async fn stop(&self) {
        self.shutdown();
        let links_run = || self.manager.snapshot().iter().any(|i| i.id < torrents::FIRST_ID && i.status == Status::Running);
        while links_run() {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        self.torrents.stop().await;
    }

    #[cfg(test)]
    pub(super) fn looks(&self) -> usize {
        self.looks.load(Relaxed)
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The torrents (info hashes) of the queue. None: the queue could not be read (`restore`).
    fn torrent_hashes(&self) -> Option<HashSet<String>> {
        let st = self.lock();
        self.ctx.storage_key().is_some().then(|| st.entries.iter().filter_map(|e| torrent_hash(&e.stream)).collect())
    }

    /// Why torrents cannot be downloaded now.
    pub(super) fn torrents_off(&self) -> Option<&'static str> {
        if self.ctx.torrents_on() {
            None
        } else if self.ctx.torrent_options().is_some() {
            Some(TORRENTS_OFF)
        } else {
            Some(NO_TORRENTS)
        }
    }

    /// This torrent was begun as a plain file. Such a part is
    /// of no use to the torrent engine: it goes.
    fn start_over(&self, e: &mut Entry, dir: &Path) {
        let _ = std::fs::remove_dir_all(dir);
        e.live.downloaded = 0;
        e.live.total = None;
        e.saved = (0, None);
        if let Err(err) = self.offline.db().set_bytes(&e.id, 0, None) {
            log::warn!("saving the download queue failed: {err}");
        }
    }

    /// Why this Manager item may not run now, although nobody paused it.
    fn held(&self, mid: ItemId) -> Option<&'static str> {
        if !self.ctx.is_online() {
            Some(WAITING_NETWORK)
        } else if self.ctx.stopped_by_system() {
            Some(BY_SYSTEM)
        } else if mid >= torrents::FIRST_ID && self.ctx.torrents_need_wifi() {
            Some(WAITING_WIFI)
        } else if self.ctx.playing() == Playing::NeedsAll {
            Some(AFTER_FILM)
        } else {
            None
        }
    }

    /// An older version had one folder for every installation that has its library on this drive:
    /// what is this one's is taken from there (its downloads have ids of their own). The rest stays.
    fn take_over(&self, rows: &[Row]) {
        let own = &self.ctx.downloads_dir;
        let Some(before) = paths::shared_before(own) else { return };
        let take = |from: PathBuf, to: PathBuf| {
            if from.is_dir() && !to.exists() {
                let _ = to.parent().map(std::fs::create_dir_all);
                if let Err(e) = fastdl::platform::rename(&from, &to) {
                    log::warn!("taking over an unfinished download failed: {}", e.kind());
                }
            }
        };
        for row in rows {
            take(paths::staging_dir(before, &row.id), paths::staging_dir(own, &row.id));
            if let Some(hash) = stored::from_json(&row.stream_json).as_ref().and_then(torrent_hash) {
                take(paths::torrents_root(before).join(&hash), paths::torrents_root(own).join(&hash));
            }
        }
    }

    /// The downloads folder a download of an earlier run is in. Not today's when it was begun in
    /// another one the app still knows: on a drive that is unplugged now, or was then.
    fn folder_of(&self, row: &Row) -> PathBuf {
        let own = &self.ctx.downloads_dir;
        let begun = row.folder.as_deref().filter(|f| self.ctx.config.library_roots.iter().any(|root| root == f));
        // (Both can have something: of a stream that another one took the place of while the drive was unplugged.)
        match begun.map(PathBuf::from) {
            Some(f) if paths::staging_dir(&f, &row.id).exists() || !paths::staging_dir(own, &row.id).exists() => f,
            _ => own.clone(),
        }
    }

    /// The drive with what there is of the download is unplugged: it waits, and is not begun anew
    /// somewhere else.
    fn is_away(&self, e: &Entry) -> bool {
        e.folder != self.ctx.downloads_dir && !e.folder.is_dir()
    }

    /// From now on (it has nothing yet, or begins anew) the download is in today's folder.
    fn begin_here(&self, e: &mut Entry) {
        e.folder = self.ctx.downloads_dir.clone();
        self.save_folder(e);
    }

    fn save_folder(&self, e: &Entry) {
        if let Err(err) = self.offline.db().set_folder(&e.id, &e.folder.to_string_lossy()) {
            log::warn!("saving the download queue failed: {err}");
        }
    }

    /// Puts the saved queue back (before the Manager runs): queued ones start again, paused
    /// ones stay paused, failed ones stay failed. With no network (`BridgeConfig.online`) the
    /// queued ones only wait: `activate` pauses their items before the Manager runs.
    /// Returns those that are whole already.
    fn restore(&self, rows: Vec<Row>) -> Vec<FinalizeJob> {
        let mut whole = Vec::new();
        // The streams are in memory now: plain ones of an older version that could not be
        // encrypted (no storage key) leave the file.
        self.offline.db().forget_plain_streams();
        let mut st = self.lock();
        st.online = self.ctx.is_online();
        for row in rows {
            let Some((stream, others, hls)) = stored::queued(&row.stream_json) else {
                // With no storage key in this run the stream may be a good one that only
                // cannot be opened for the moment (the next start has the key again): the row
                // stays, it is just not in this run's queue. With the key it is of no use.
                if self.ctx.storage_key().is_some() {
                    let _ = self.offline.db().delete(&row.id);
                }
                continue;
            };
            if row.stream_key.is_none() {
                // Queued by an older version: without the key the finished file would not be
                // matched to its stream row after a restart.
                if let Err(err) = self.offline.db().set_stream_key(&row.id, &stream_key(&stream)) {
                    log::warn!("saving the download queue failed: {err}");
                }
            }
            let folder = self.folder_of(&row);
            let begun = row.folder.as_deref().map(Path::new) == Some(folder.as_path());
            let mut e = Entry::new(row.id, row.meta, stream, folder);
            e.turn = st.entries.iter().find(|o| o.meta.meta_id == e.meta.meta_id).map_or(row.turn, |o| o.turn);
            self.read_profiles(&mut e);
            if !begun {
                self.save_folder(&e);
            }
            e.others = others.into();
            e.hls = hls;
            // How far it was: shown until its transfer runs again (a paused one: until resumed).
            e.live.downloaded = u64::try_from(row.downloaded_bytes).unwrap_or(0);
            e.live.total = row.total_bytes.and_then(|t| u64::try_from(t).ok()).filter(|t| *t > 0);
            e.saved = (e.live.downloaded, e.live.total);
            match row.state {
                RowState::Failed => {
                    let msg = row.error.unwrap_or_else(|| "The download failed".to_string());
                    if stored::is_torrent(&e.stream) && torrents_were_off(&msg) {
                        // Starts, or fails with the reason of today.
                        self.enqueue(&mut e);
                        self.persist(&e);
                    } else {
                        e.phase = Phase::Failed(msg);
                    }
                }
                // Not an attempt that fails: turning torrents on would then start it.
                RowState::Paused if stored::is_torrent(&e.stream) && self.torrents_off().is_some() => e.phase = Phase::Paused,
                RowState::Queued if self.is_away(&e) => e.phase = Phase::Failed(AWAY.into()),
                RowState::Paused if self.is_away(&e) => e.phase = Phase::Paused,
                state => {
                    // The app ended while the finished file was on its way into the library (a
                    // copy to another drive takes minutes): its link need not work any more.
                    let len = self.whole(&e).filter(|_| state != RowState::Paused || self.external.is_some());
                    if let Some(len) = len {
                        e.live.downloaded = len;
                        e.phase = Phase::Finalizing;
                        whole.push(e.finalize_job(len));
                        st.entries.push(e);
                        continue;
                    }
                    self.enqueue(&mut e);
                    if state == RowState::Paused && matches!(e.phase, Phase::Active) {
                        e.phase = Phase::Paused;
                        if let Some(mid) = e.mid {
                            self.manager.pause(&[mid]);
                        }
                    }
                    self.persist(&e);
                }
            }
            st.entries.push(e);
        }
        self.put_in_order(&mut st);
        whole
    }

    /// The queue is in the order in which it is worked on, and the engine knows it.
    fn put_in_order(&self, st: &mut State) {
        st.entries.sort_by_key(Entry::place);
        let order: Vec<ItemId> = st.entries.iter().filter_map(|e| e.mid).collect();
        if order != st.order {
            self.manager.set_order(&order);
            st.order = order;
        }
    }

    pub(super) fn is_finalizing(&self, id: &str) -> bool {
        self.lock().entries.iter().any(|e| e.id == id && matches!(e.phase, Phase::Finalizing))
    }

    /// The size of the download's file if that is complete, and only not in the library yet.
    fn whole(&self, e: &Entry) -> Option<u64> {
        let len = std::fs::metadata(finished_file(&e.staging())?).ok()?.len();
        // (The app's own transfers put a file there only when it is whole, also one of unknown size.)
        (self.external.is_some() || e.live.total == Some(len)).then_some(len)
    }

    /// A failed download of which only the way into the library failed (no space, the card was
    /// out): it is tried again. False: the file is not whole.
    fn finalize_whole(&self, e: &mut Entry) -> bool {
        let (Some(len), Some(me)) = (self.whole(e), self.me.upgrade()) else { return false };
        e.phase = Phase::Finalizing;
        e.live.note = None;
        runtime().spawn(me.finalize_task(e.finalize_job(len)));
        true
    }

    /// Staging folders of downloads that are no longer in the queue (cancelled or finished
    /// right before the app was killed).
    fn remove_orphans(&self, staging: &Path) {
        // With no storage key the downloads whose stream could not be opened are not in the
        // queue (`restore` left their rows alone): their partial files stay too.
        if self.ctx.storage_key().is_none() {
            return;
        }
        let st = self.lock();
        let Ok(rd) = std::fs::read_dir(staging) else { return };
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            if !st.entries.iter().any(|x| x.id == name) {
                let _ = std::fs::remove_dir_all(e.path());
            }
        }
    }

    /// Gives the entry to the Manager (a fresh item in the entry's staging folder: a partial
    /// file there is continued when it is the same file). Sets `phase`.
    fn enqueue(&self, e: &mut Entry) {
        e.mid = None;
        e.asking = None;
        e.net_paused = false;
        e.torrents_off = false;
        e.net_failed = false;
        e.stale = true;
        e.pace.clear();
        e.live.note = None;
        let Some(link) = stored::link_of(&e.stream) else {
            e.phase = Phase::Failed("This stream cannot be downloaded".into());
            return;
        };
        if self.is_away(e) {
            e.phase = Phase::Failed(AWAY.into());
            return;
        }
        let torrent = stored::is_torrent(&e.stream);
        let dir = e.staging();
        if torrent && has_part(&dir) {
            self.start_over(e, &dir);
        }
        if let (true, Some(why)) = (torrent, self.torrents_off()) {
            e.torrents_off = true;
            e.phase = Phase::Failed(why.into());
            return;
        }
        if let Err(err) = std::fs::create_dir_all(&dir) {
            e.phase = Phase::Failed(format!("Cannot create the download folder: {err}"));
            return;
        }
        let headers = stored::link_headers(&e.stream);
        match self.manager.add(&e.id, &link, &dir, &headers, e.hls) {
            Some(mid) => {
                e.mid = Some(mid);
                // (While another stream can take its place: `next_stream`.)
                self.manager.give_up_early(mid, if e.tried < e.others.len() { PLACEHOLDER_MAX_BYTES } else { 0 });
                self.activate(e, mid);
            }
            None => e.phase = Phase::Failed("The download could not be queued; try again".into()),
        }
    }

    /// The entry's Manager item is queued (again): it is active, or has to wait (`held`).
    fn activate(&self, e: &mut Entry, mid: ItemId) {
        e.phase = Phase::Active;
        e.live.state = DownloadState::Queued;
        e.live.note = None;
        e.net_paused = false;
        if let Some(why) = self.held(mid) {
            self.manager.pause(&[mid]);
            e.net_paused = true;
            e.live.note = Some(why.into());
        }
    }

    fn read_profiles(&self, e: &mut Entry) {
        match self.offline.db().profiles_of(&e.id) {
            Ok(profiles) => e.profiles = profiles,
            Err(err) => log::warn!("reading the download queue failed: {err}"),
        }
    }

    /// The profile that is open is another one, or downloads went from one to another (`changed`).
    pub(super) fn profiles_changed(&self, changed: CoreResult<bool>) {
        match changed {
            Ok(false) => return,
            Ok(true) => {}
            Err(err) => log::warn!("giving the downloads to another profile failed: {err}"),
        }
        self.lock().entries.iter_mut().for_each(|e| self.read_profiles(e));
        self.emit();
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
    }

    fn save_stream(&self, e: &Entry) {
        let Some(json) = stored::to_json_with(&e.stream, &e.others, e.hls) else { return };
        if let Err(err) = self.offline.db().set_stream(&e.id, &json, &stream_key(&e.stream), false) {
            log::warn!("saving the download queue failed: {err}");
        }
    }

    fn persist(&self, e: &Entry) {
        let (state, error) = e.row_state();
        self.diary.write(&told(e));
        if let Err(err) = self.offline.db().set_state(&e.id, state, error) {
            log::warn!("saving the download queue failed: {err}");
        }
    }

    fn item_of(&self, e: &Entry) -> DownloadItem {
        let state = e.state();
        let total = e.total();
        let (speed, eta_secs) = if state == DownloadState::Downloading { (e.live.speed, e.live.left) } else { (0, None) };
        let error = match (&e.phase, &e.asking) {
            (Phase::Failed(m), _) => Some(m.clone()),
            (Phase::Paused, _) => None,
            (Phase::Active, Some(asking)) if asking.task.is_some() => Some(format!("Asking {} for a fresh link", e.stream.addon_name)),
            (Phase::Active, Some(_)) => Some(WAITING_NETWORK.to_string()),
            (Phase::Active, None) | (Phase::Finalizing, _) => e.live.note.clone(),
        };
        let poster = e.poster_file.clone().or_else(|| e.meta.poster.clone());
        let subtitle = if paths::is_episode(&e.meta) {
            paths::episode_label(&e.meta)
        } else {
            e.meta.year.filter(|y| *y > 0).map(|y| y.to_string()).unwrap_or_default()
        };
        DownloadItem {
            id: e.id.clone(),
            meta_id: e.meta.meta_id.clone(),
            kind: e.meta.kind.clone(),
            video_id: e.meta.video_id.clone(),
            title: e.meta.name.clone(),
            subtitle,
            poster,
            state,
            downloaded_bytes: e.live.downloaded.min(i64::MAX as u64) as i64,
            total_bytes: total.map(|t| t.min(i64::MAX as u64) as i64),
            progress: e.progress(),
            speed_bps: speed.min(i64::MAX as u64) as i64,
            eta_secs,
            error,
            stream_key: stream_key(&e.stream),
        }
    }

    /// The saved poster of the entry's title, if it is there by now. One look every
    /// `POSTER_CHECK_EVERY` until it is found, then never again: the list is built twice a
    /// second, and a file check per entry each time adds up.
    fn look_for_poster(&self, e: &mut Entry) {
        if e.poster_file.is_some() || e.poster_checked.is_some_and(|at| at.elapsed() < POSTER_CHECK_EVERY) {
            return;
        }
        e.poster_checked = Some(Instant::now());
        let file = self.offline.poster_file(&e.meta.meta_id);
        if file.is_file() {
            e.poster_file = Some(file.to_string_lossy().into_owned());
        }
    }

    /// `who` None: of every profile.
    fn items_of(&self, st: &mut State, who: Option<&str>) -> Vec<DownloadItem> {
        st.entries
            .iter_mut()
            .filter(|e| who.is_none_or(|who| e.is_of(who)))
            .map(|e| {
                self.look_for_poster(e);
                self.item_of(e)
            })
            .collect()
    }

    pub(super) fn items(&self, who: Option<&str>) -> Vec<DownloadItem> {
        let mut st = self.lock();
        self.items_of(&mut st, who)
    }

    /// `Downloads::has_active`, without building the list.
    pub(super) fn any_active(&self) -> bool {
        self.lock().entries.iter().any(Entry::is_active)
    }

    /// Sends this profile's queue to the app. Never called with the state lock held. One at a time
    /// (the supervisor and the app's commands both send): a list built earlier is never
    /// delivered after a newer one. The listener only queues the event, it does not call back.
    fn emit(&self) {
        let _gate = self.emit_gate.lock().unwrap_or_else(|e| e.into_inner());
        let items = {
            let mut st = self.lock();
            st.last_emit = Instant::now();
            st.unsent = false;
            self.put_in_order(&mut st);
            self.items_of(&mut st, Some(&self.ctx.who()))
        };
        self.ctx.emit(CoreEvent::DownloadsChanged { items });
        // Whatever changed the queue may have given the supervisor something to watch.
        self.wake.notify_one();
    }

    pub(super) fn badges_of(&self, meta_id: &str) -> Vec<DownloadBadge> {
        let who = self.ctx.who();
        let mut badges: Vec<DownloadBadge> = {
            let st = self.lock();
            st.entries
                .iter()
                .filter(|e| e.meta.meta_id == meta_id && e.is_of(&who))
                .map(|e| DownloadBadge {
                    video_id: e.meta.video_id.clone(),
                    download_id: e.id.clone(),
                    state: e.state(),
                    progress: e.progress(),
                    file_path: None,
                    stream_key: Some(stream_key(&e.stream)),
                })
                .collect()
        };
        let rows = self.offline.db().for_meta(meta_id).unwrap_or_default();
        for row in rows.into_iter().filter(|r| r.mine) {
            let Some(path) = row.file_path.filter(|p| row.state == RowState::Completed && self.offline.is_there(p)) else { continue };
            if badges.iter().any(|b| b.download_id == row.id) {
                continue;
            }
            badges.push(DownloadBadge {
                video_id: row.meta.video_id,
                download_id: row.id,
                state: DownloadState::Completed,
                progress: 1.0,
                file_path: Some(path),
                // The picked stream is gone from a finished row; its key (a hash) is kept.
                // None for downloads finished by an older version.
                stream_key: row.stream_key,
            });
        }
        badges
    }

    // ---- commands ---------------------------------------------------------------------------

    /// `others`: what to try, in this order, when `stream` is of no use.
    pub(super) fn start_download(&self, stream: StreamItem, others: Vec<StreamItem>, meta: MetaSnapshot) -> CoreResult<String> {
        self.start_limited(stream, others, meta, Default::default())
    }

    pub(super) fn start_limited(
        &self, stream: StreamItem, others: Vec<StreamItem>, mut meta: MetaSnapshot, hls: fastdl::live::HlsLimits,
    ) -> CoreResult<String> {
        if !stream.downloadable_url(self.ctx.config.external_transfers) {
            return Err(CoreError::unsupported("This playlist can only be played on this device"));
        }
        let others = usable_others(&stream, others);
        let (Some(json), Some(_)) = (stored::to_json_with(&stream, &others, hls), stored::link_of(&stream)) else {
            return Err(CoreError::unsupported("This stream cannot be downloaded"));
        };
        if let (true, Some(why)) = (stored::is_torrent(&stream), self.torrents_off()) {
            return Err(CoreError::unsupported(why));
        }
        if meta.meta_id.is_empty() {
            meta.meta_id = stream.meta_id.clone();
        }
        if meta.video_id.is_empty() {
            meta.video_id = if stream.video_id.is_empty() { meta.meta_id.clone() } else { stream.video_id.clone() };
        }
        if meta.kind.is_empty() {
            meta.kind = stream.kind.clone();
        }
        let id = loop {
            if let Some((id, changed)) = self.join_queued(&stream, &others, &meta, hls)? {
                if changed {
                    self.emit();
                }
                return Ok(id);
            }
            // (It can wait for a look into the folders.)
            if let Some((id, new)) = tokio::task::block_in_place(|| self.offline.take_share(&meta.meta_id, &meta.video_id))? {
                if new {
                    self.emit();
                    self.ctx.emit(CoreEvent::OfflineLibraryChanged);
                }
                return Ok(id);
            }
            let mut st = self.lock();
            if st.entries.iter().any(|e| e.meta.meta_id == meta.meta_id && e.meta.video_id == meta.video_id) {
                continue; // another call was faster
            }
            let existing = self.offline.db().find(&meta.meta_id, &meta.video_id)?;
            let mut others_have_it = Vec::new();
            if let Some(row) = existing {
                let file = row.file_path.as_deref().filter(|_| row.state == RowState::Completed);
                if file.is_some_and(|p| self.offline.is_there(p)) {
                    continue; // it was finished just now
                }
                if row.state != RowState::Completed && self.ctx.storage_key().is_none() {
                    // A download of an earlier run that this run cannot open (`restore` left it
                    // and its partial file for the next start with the key): it is not replaced.
                    return Err(CoreError::storage(KEPT_FOR_LATER));
                }
                // Finished once, but the file is gone (or a row left behind): download it again.
                // (Gone for everybody. On a card that is out it is not gone: the others still have it.)
                if file.is_some_and(|p| self.offline.is_away(p)) {
                    others_have_it = self.offline.db().profiles_of(&row.id)?;
                }
                self.offline.db().delete(&row.id)?;
            }
            let id = new_id(&meta);
            let mut e = Entry::new(id.clone(), meta.clone(), stream, self.ctx.downloads_dir.clone());
            std::fs::create_dir_all(e.staging())
                .map_err(|e| CoreError::storage(format!("cannot create the download folder: {e}")))?;
            self.offline.db().insert_queued(&id, &meta, &json, &stream_key(&e.stream))?;
            for who in &others_have_it {
                self.offline.db().share(&id, who)?;
            }
            self.read_profiles(&mut e);
            self.save_folder(&e);
            e.hls = hls;
            e.others = others;
            let title = st.entries.iter().find(|o| o.meta.meta_id == e.meta.meta_id).map(|o| o.turn);
            e.turn = title.unwrap_or_else(|| st.entries.iter().map(|o| o.turn).max().unwrap_or(0) + 1);
            self.enqueue(&mut e);
            self.persist(&e);
            st.entries.push(e);
            self.put_in_order(&mut st);
            break id;
        };
        // Poster and the episode's thumbnail, for the offline library.
        if let Some(url) = meta.poster.clone() {
            runtime().spawn(save_image(self.ctx.http.clone(), url, self.offline.poster_file(&meta.meta_id)));
        }
        if let Some(url) = meta.episode_thumbnail.clone() {
            runtime().spawn(save_image(self.ctx.http.clone(), url, self.offline.thumb_path(&id)));
        }
        self.emit();
        Ok(id)
    }

    /// The video is already in the queue: its id, and whether something changed. Queued by another
    /// profile: this one has it too now, whatever stream it is, and a paused one goes on. A FAILED
    /// download is restarted with the stream the user picked now (it may be another one: then
    /// the partial file of the old stream is dropped). Any other state: nothing changes, and
    /// if the stream picked now is another one, the user is told (the arrow on a stream row
    /// must not pretend that this stream is being downloaded).
    fn join_queued(&self, stream: &StreamItem, others: &VecDeque<StreamItem>, meta: &MetaSnapshot, hls: fastdl::live::HlsLimits) -> CoreResult<Option<(String, bool)>> {
        let mut st = self.lock();
        let Some(e) = st.entries.iter_mut().find(|e| e.meta.meta_id == meta.meta_id && e.meta.video_id == meta.video_id) else {
            return Ok(None);
        };
        let who = self.ctx.who();
        let joins = !e.is_of(&who);
        if joins {
            self.offline.db().share(&e.id, &who)?;
            self.read_profiles(e);
        }
        if !matches!(e.phase, Phase::Failed(_)) {
            if joins {
                if matches!(e.phase, Phase::Paused) {
                    self.go_on(e);
                }
                return Ok(Some((e.id.clone(), true)));
            }
            return if stored::same_stream(&e.stream, stream) { Ok(Some((e.id.clone(), false))) } else { Err(CoreError::invalid(OTHER_STREAM)) };
        }
        if let Some(mid) = e.mid.take() {
            self.manager.remove(&[mid], false);
        }
        if !stored::same_stream(&e.stream, stream) {
            subs::forget_stream(&self.offline.subs_dir(&e.id));
        }
        if stored::link_of(&e.stream) != stored::link_of(stream) {
            let _ = std::fs::remove_dir_all(e.staging());
            self.discard_torrent(&e.stream);
            self.begin_here(e);
            e.live.downloaded = 0;
            e.live.total = None;
            e.saved = (0, None);
            if let Err(err) = self.offline.db().set_bytes(&e.id, 0, None) {
                log::warn!("saving the download queue failed: {err}");
            }
        }
        e.hls = hls;
        e.stream = stream.clone();
        e.others = others.clone();
        e.tried = 0;
        e.refetch_bytes = None;
        self.save_stream(e);
        if !self.finalize_whole(e) {
            self.enqueue(e);
        }
        self.persist(e);
        Ok(Some((e.id.clone(), true)))
    }

    /// The entry's stream is of no use (a clip in its place, a dead link, a server that cannot be
    /// reached): the next one of its list takes its place, for `enqueue`. False: there is none, or
    /// all were tried. Then the first one is back, so that a retry begins the list again.
    fn next_stream(&self, e: &mut Entry) -> bool {
        // (A good part of the file is there: it is kept for a retry, not thrown away.)
        if e.live.downloaded >= PLACEHOLDER_MAX_BYTES {
            return false;
        }
        let Some(next) = e.others.pop_front() else { return false };
        if let Some(mid) = e.mid.take() {
            self.manager.remove(&[mid], false);
        }
        let dir = e.staging();
        self.start_over(e, &dir);
        let old = std::mem::replace(&mut e.stream, next);
        if torrent_hash(&old) != torrent_hash(&e.stream) {
            self.discard_torrent(&old);
        }
        e.others.push_back(old);
        subs::forget_stream(&self.offline.subs_dir(&e.id));
        e.refetch_bytes = None;
        e.tried += 1;
        let more = e.tried <= e.others.len();
        if !more {
            e.tried = 0;
        }
        self.save_stream(e);
        more
    }

    /// The entry stopped for good with this reason, unless another stream can be tried.
    fn next_or_fail(&self, e: &mut Entry, msg: String) {
        if self.next_stream(e) {
            self.enqueue(e);
        } else {
            e.phase = Phase::Failed(msg);
        }
    }

    /// What the built-in engine has of this stream goes, unless another download needs it.
    fn discard_torrent(&self, stream: &StreamItem) {
        let Some(hash) = torrent_hash(stream) else { return };
        let torrents = self.torrents.clone();
        runtime().spawn(async move { torrents.discard(&hash).await });
    }

    /// The entry needs a fresh link before it can go on: the question is sent now if it can
    /// be (`send_question`), else as soon as it can.
    fn start_asking(&self, e: &mut Entry, failure: Option<String>) {
        e.asking = Some(Asking { failure, task: None });
        e.pace.clear();
        self.send_question(e);
    }

    /// Sends the entry's question for a fresh link, unless one is running, the download is
    /// paused or there is no network: `resume_ids` and `apply_online` come back here.
    fn send_question(&self, e: &mut Entry) {
        if !matches!(e.phase, Phase::Active) || !self.ctx.is_online() || self.ctx.stopped_by_system() {
            return;
        }
        let Some(asking) = e.asking.as_mut().filter(|a| a.task.is_none()) else { return };
        let Some(me) = self.me.upgrade() else { return };
        e.asked += 1;
        asking.task = Some(e.asked);
        runtime().spawn(me.refetch_task(e.id.clone(), e.stream.clone(), e.asked));
    }

    /// A line for the diary: `what` happened, and how the downloads stand.
    pub(super) fn note(&self, what: &str) {
        let mut line = what.to_string();
        {
            let st = self.lock();
            for e in st.entries.iter().filter(|e| e.is_active()) {
                line += &format!("; {}", told(e));
                if e.state() == DownloadState::Downloading {
                    line += &format!(" at {} KB/s", e.live.speed / 1000);
                }
            }
        }
        let (open, replaced) = self.manager.connections();
        self.diary.write(&format!("{line}; {open} connections, {replaced} replaced"));
    }

    /// `id` None: every download this profile has.
    pub(super) fn pause_ids(&self, id: Option<&str>) {
        let who = self.ctx.who();
        {
            let mut st = self.lock();
            for e in st.entries.iter_mut().filter(|e| id.map_or_else(|| e.is_of(&who), |i| e.id == i)) {
                if matches!(e.phase, Phase::Active) {
                    e.phase = Phase::Paused;
                    e.net_paused = false;
                    e.pace.clear();
                    // An entry that waits for a fresh link keeps waiting for it: its item in
                    // the Manager has failed (nothing to pause), and the answer to a running
                    // question is kept (`refetch_task`).
                    if let (Some(mid), None) = (e.mid, &e.asking) {
                        self.manager.pause(&[mid]);
                    }
                    self.persist(e);
                }
            }
        }
        self.emit();
    }

    /// A paused download goes on.
    fn go_on(&self, e: &mut Entry) {
        match (e.asking.is_some(), e.mid) {
            // It waits for a fresh link: the dead link in the Manager is not
            // started again. The question goes out now, unless it still runs.
            (true, _) => {
                e.phase = Phase::Active;
                e.live.state = DownloadState::Queued;
                self.send_question(e);
            }
            (false, Some(mid)) => {
                e.phase = Phase::Active;
                e.live.state = DownloadState::Queued;
                e.net_paused = self.held(mid).is_some();
                if !e.net_paused {
                    self.manager.resume(&[mid]);
                }
            }
            (false, None) => self.enqueue(e),
        }
        self.persist(e);
    }

    /// `id` None: every paused download this profile has. Failed downloads are restarted (`retry`).
    pub(super) fn resume_ids(&self, id: Option<&str>) {
        let who = self.ctx.who();
        let mut retry = Vec::new();
        {
            let mut st = self.lock();
            for e in st.entries.iter_mut().filter(|e| id.map_or_else(|| e.is_of(&who), |i| e.id == i)) {
                match e.phase {
                    Phase::Paused => self.go_on(e),
                    Phase::Failed(_) => retry.push(e.id.clone()),
                    _ => {}
                }
            }
        }
        for id in &retry {
            self.retry_id(id);
        }
        if retry.is_empty() {
            self.emit();
        }
    }

    pub(super) fn retry_id(&self, id: &str) {
        {
            let mut st = self.lock();
            if let Some(e) = st.entries.iter_mut().find(|e| e.id == id && matches!(e.phase, Phase::Failed(_))) {
                if self.finalize_whole(e) {
                    // Nothing is fetched.
                } else if stored::is_torrent(&e.stream) {
                    // There is no link to expire: people who share it are looked for again.
                    self.enqueue(e);
                } else {
                    // A direct link: the addon is asked for a fresh one first. With no network
                    // the download waits for it, and asks then: the old link is not started
                    // (it has most likely expired, and failing once more would look like the
                    // addon had been asked). If the addon has no other link, the old one is
                    // tried once more.
                    if let Some(mid) = e.mid.take() {
                        self.manager.remove(&[mid], false);
                    }
                    e.phase = Phase::Active;
                    e.live.state = DownloadState::Queued;
                    e.live.note = None;
                    e.net_paused = false;
                    e.torrents_off = false;
                    e.net_failed = false;
                    self.start_asking(e, None);
                }
                self.persist(e);
            }
        }
        self.emit();
    }

    pub(super) fn cancel_id(&self, id: &str) {
        let who = self.ctx.who();
        let removed = {
            let mut st = self.lock();
            let Some(i) = st.entries.iter().position(|e| e.id == id && e.is_of(&who)) else { return };
            // (In one step: another profile can want the video just now.)
            let db = self.offline.db();
            let left = db.leave(id, &who).and_then(|others| {
                if others == Some(0) {
                    db.delete(id)?;
                }
                db.profiles_of(id)
            });
            drop(db);
            match left {
                // It goes on for them.
                Ok(others) if !others.is_empty() => {
                    st.entries[i].profiles = others;
                    None
                }
                left => {
                    if let Err(err) = left {
                        log::warn!("removing a download from the queue failed: {err}");
                    }
                    Some(st.entries.remove(i))
                }
            }
        };
        let Some(e) = removed else { return self.emit() };
        if let Some(mid) = e.mid {
            self.manager.remove(&[mid], true);
        }
        let _ = std::fs::remove_file(self.offline.thumb_path(&e.id));
        self.offline.remove_subtitles(&e.id);
        // A running download stops a moment later: its folder goes once the Manager let go.
        let (manager, offline, dir, mid, meta) = (self.manager.clone(), self.offline.clone(), e.staging(), e.mid, e.meta);
        let ctx = self.ctx.clone();
        let (torrents, torrent) = (self.torrents.clone(), torrent_hash(&e.stream));
        runtime().spawn(async move {
            for _ in 0..120 {
                let gone = mid.is_none_or(|m| !manager.snapshot().iter().any(|v| v.id == m));
                if gone && (std::fs::remove_dir_all(&dir).is_ok() || !dir.exists()) {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
            if let Some(hash) = torrent {
                torrents.discard(&hash).await;
            }
            offline.cleanup_title(&meta);
            // The partial file is gone: the app reads `storage_stats` again on this event.
            ctx.emit(CoreEvent::OfflineLibraryChanged);
        });
        self.emit();
    }

    /// `TorrentOptions` changed. Turned on: the downloads that failed because torrents were off
    /// start. Turned off: the torrents among the downloads stop with that reason.
    pub(super) fn apply_torrent_options(&self) {
        let mut changed = false;
        {
            let mut st = self.lock();
            for e in st.entries.iter_mut().filter(|e| stored::is_torrent(&e.stream)) {
                match (&e.phase, e.mid) {
                    (Phase::Failed(_), _) if e.torrents_off && self.torrents_off().is_none() => self.enqueue(e),
                    (Phase::Active, Some(mid)) if !self.ctx.torrents_on() => {
                        self.manager.remove(&[mid], false);
                        self.enqueue(e);
                    }
                    (Phase::Paused, Some(mid)) if !self.ctx.torrents_on() => {
                        // It stays paused, and is added again (or refused) when it is resumed.
                        self.manager.remove(&[mid], false);
                        e.mid = None;
                    }
                    _ => continue,
                }
                self.persist(e);
                changed = true;
            }
        }
        // (Whether they wait for Wi-Fi may have changed too.)
        self.apply_online();
        if changed {
            self.emit();
        }
    }

    /// Offline: running downloads are paused in the Manager (they would only use up their
    /// retries) and shown as waiting. Back online: they continue, and what waited to ask an
    /// addon for a fresh link asks now. The same for whatever else they wait for
    /// (`held`).
    pub(super) fn apply_online(&self) {
        let online = self.ctx.is_online() && !self.ctx.stopped_by_system();
        let mut changed = false;
        {
            let mut st = self.lock();
            let back = online && !st.online;
            st.online = online;
            for e in st.entries.iter_mut() {
                if back && e.net_failed {
                    if let Phase::Failed(msg) = &e.phase {
                        // It failed because the addon could not be reached: asked once more
                        // now that the network is back (once per return of the network).
                        let failure = Some(msg.clone());
                        e.net_failed = false;
                        e.phase = Phase::Active;
                        e.live.state = DownloadState::Queued;
                        e.live.note = None;
                        self.start_asking(e, failure);
                        self.persist(e);
                        changed = true;
                        continue;
                    }
                }
                if !matches!(e.phase, Phase::Active) {
                    continue;
                }
                if let Some(asking) = &e.asking {
                    if online && asking.task.is_none() {
                        self.send_question(e);
                        changed = true;
                    }
                    continue;
                }
                let Some(mid) = e.mid else { continue };
                match self.held(mid) {
                    Some(why) => {
                        if !e.net_paused {
                            self.manager.pause(&[mid]);
                            e.net_paused = true;
                            e.pace.clear();
                        }
                        let new = e.live.note.as_deref() != Some(why);
                        e.live.state = DownloadState::Queued;
                        e.live.note = Some(why.into());
                        if new {
                            changed = true;
                            self.diary.write(&told(e));
                        }
                    }
                    None if e.net_paused => {
                        // (Also starts an item again that failed while the network was away.)
                        self.manager.resume(&[mid]);
                        e.net_paused = false;
                        e.live.note = None;
                        changed = true;
                    }
                    None => {}
                }
            }
        }
        if changed {
            self.emit();
        }
    }

    // ---- the supervisor ---------------------------------------------------------------------

    /// Looks at the Manager four times a second while a download can change by itself. When
    /// none can (nothing queued, everything paused, failed or waiting for the network or an
    /// addon), it sleeps until something happens: every change of the queue ends in `emit`,
    /// which wakes it. An idle app does no work here.
    async fn supervise(self: Arc<Self>) {
        let mut tick = tokio::time::interval(TICK);
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        loop {
            tick.tick().await;
            if self.stopped.load(SeqCst) {
                break;
            }
            if !self.reconcile() {
                // (A wake-up that came since the look above is kept by `Notify`.)
                self.wake.notified().await;
            }
        }
    }

    /// One look at the Manager: live numbers, finished downloads handed to `finalize_task`,
    /// failed direct links asked for again; then the event, if it is due. Only memory work
    /// under the state lock (plus the one-row database write of a state change).
    /// False: nothing of the queue can change by itself, there is no need to look again until
    /// something happens (`supervise`).
    fn reconcile(self: &Arc<Self>) -> bool {
        #[cfg(test)]
        self.looks.fetch_add(1, Relaxed);
        let (online, who) = (self.ctx.is_online() && !self.ctx.stopped_by_system(), self.ctx.who());
        let now = Instant::now();
        let mut changed = false;
        let mut moving = false;
        let mut finished = Vec::new();
        let mut save = Vec::new();
        let mut busy = false;
        let due;
        {
            let mut st = self.lock();
            // (Under the lock: an older look would take an item that has just got a fresh link,
            // or was just started again, for a failed one.)
            let snapshot: HashMap<ItemId, ItemView> = self.manager.snapshot().into_iter().map(|v| (v.id, v)).collect();
            for e in st.entries.iter_mut() {
                if matches!(e.phase, Phase::Finalizing) {
                    continue;
                }
                let Some(mid) = e.mid else { continue };
                let Some(v) = snapshot.get(&mid) else { continue };
                let before = e.live.clone();
                let before_state = e.state();
                let received = v.progress.received.load(Relaxed);
                if e.stale && (received > 0 || v.progress.phase() != NetPhase::Connecting || v.status.is_finished()) {
                    // The item has opened its file: its numbers count from here (they start
                    // at what the partial file holds, which is no speed).
                    e.stale = false;
                    e.pace.clear();
                }
                // (A clip in place of the video: its numbers would show a finished download.)
                let clip = v.progress.size().is_some_and(|size| is_placeholder("", size, expected_size(&e.stream, size)));
                if !e.stale && !clip {
                    e.live.downloaded = received;
                    e.live.total = v.progress.size();
                }
                // The Manager starts, retries and stops these by itself: look again soon.
                let running = v.status == Status::Running;
                busy |= running || matches!(v.status, Status::Queued | Status::Waiting);
                let numbers = (e.live.downloaded, e.live.total);
                if !e.stale && !v.status.is_finished() && numbers != e.saved {
                    if !running || e.saved_at.is_none_or(|at| at.elapsed() >= SAVE_BYTES_EVERY) {
                        e.saved = numbers;
                        e.saved_at = Some(now);
                        save.push((e.id.clone(), numbers));
                    } else {
                        busy = true;
                    }
                }
                match v.status {
                    Status::Done | Status::Skipped => {
                        // Into the library, off this lock. (The item stays "done" in the
                        // Manager until then: the phase keeps the next looks away.)
                        e.phase = Phase::Finalizing;
                        e.asking = None;
                        e.pace.clear();
                        e.live.note = None;
                        let size = v.progress.size().unwrap_or(received);
                        if !clip {
                            // (By this the next start knows that the file is whole.)
                            e.live.total = Some(size);
                            e.saved = (size, Some(size));
                            save.push((e.id.clone(), e.saved));
                        }
                        finished.push(e.finalize_job(size));
                        changed = true;
                        continue;
                    }
                    // Its failed item waits in the Manager for the fresh link.
                    Status::Failed if e.asking.is_some() => continue,
                    // It failed while the network was away: started again when it is back.
                    Status::Failed if e.net_paused && matches!(e.phase, Phase::Active) => continue,
                    Status::Failed => {
                        let msg = non_empty(clean(&v.message)).unwrap_or_else(|| "The download failed".into());
                        e.pace.clear();
                        let active = matches!(e.phase, Phase::Active);
                        let asked_already = e.refetch_bytes.is_some_and(|b| e.live.downloaded <= b);
                        // Its server does not answer, and another stream can take its place: a
                        // fresh link would most likely lead to the same server.
                        let next_now = msg == NO_ANSWER && v.progress.early();
                        if active && !online {
                            // Most likely the connection that went away, not the link: the
                            // item stays, and `apply_online` starts it again.
                            e.net_paused = true;
                            e.live.state = DownloadState::Queued;
                            e.live.note = Some(WAITING_NETWORK.into());
                        } else if active && !stored::is_torrent(&e.stream) && !asked_already && !next_now {
                            // The link has probably expired: ask the addon for it again. The
                            // failed item stays in the Manager and gets the fresh link
                            // (`replace_link`), so its partial file is continued.
                            self.start_asking(e, Some(msg));
                        } else {
                            // (Paused by the user meanwhile: it stays paused; resume adds it again.)
                            self.manager.remove(&[mid], false);
                            e.mid = None;
                            if active {
                                let off = self.torrents_off().filter(|_| stored::is_torrent(&e.stream));
                                e.torrents_off = off.is_some();
                                match off {
                                    Some(off) => e.phase = Phase::Failed(off.into()),
                                    None => self.next_or_fail(e, msg),
                                }
                                self.persist(e);
                            }
                        }
                        changed = true;
                        continue;
                    }
                    _ => {}
                }
                if matches!(e.phase, Phase::Active) {
                    let (state, note) = if e.net_paused {
                        (DownloadState::Queued, Some(self.held(mid).unwrap_or(WAITING_NETWORK).to_string()))
                    } else {
                        match v.status {
                            Status::Waiting => (DownloadState::Preparing, non_empty(clean(&v.message))),
                            Status::Running if v.progress.resolving() => {
                                (DownloadState::Preparing, non_empty(clean(&v.note)))
                            }
                            // (Numbers kept from the last run do not make a connecting item "downloading".)
                            Status::Running if (e.stale || e.live.downloaded == 0) && v.progress.phase() == NetPhase::Connecting => {
                                (DownloadState::Preparing, non_empty(clean(&v.note)))
                            }
                            // (Also at the end, while the last bytes go to the disk.)
                            Status::Running => (DownloadState::Downloading, (v.progress.phase() == NetPhase::Downloading && e.pace.stands()).then(|| NOTHING_COMES.into())),
                            _ => (DownloadState::Queued, None),
                        }
                    };
                    e.live.state = state;
                    e.live.note = match note {
                        None if e.tried > 0 && state == DownloadState::Preparing => Some(NEXT_STREAM.into()),
                        note => note,
                    };
                    if state == DownloadState::Downloading {
                        e.pace.look(now, e.live.downloaded, e.live.total);
                        // Bytes arrived on this link: a later failure may ask for a fresh one again.
                        if e.refetch_bytes.is_some_and(|b| e.live.downloaded > b) {
                            e.refetch_bytes = None;
                        }
                    } else {
                        e.pace.clear();
                    }
                }
                (e.live.speed, e.live.left) = (e.pace.speed(), e.pace.left());
                if e.state() != before_state || e.live.note != before.note {
                    changed = true;
                    self.diary.write(&told(e));
                } else if e.live != before {
                    moving |= e.is_of(&who); // (nobody is shown the others' numbers)
                }
            }
            st.unsent |= moving;
            due = changed || (st.unsent && st.last_emit.elapsed() >= EMIT_EVERY);
            // Numbers that were not sent yet are sent at one of the next looks.
            busy |= st.unsent && !due;
        }
        for (id, (downloaded, total)) in save {
            let (downloaded, total) = (downloaded.min(i64::MAX as u64) as i64, total.map(|t| t.min(i64::MAX as u64) as i64));
            if let Err(err) = self.offline.db().set_bytes(&id, downloaded, total) {
                log::warn!("saving the download queue failed: {err}");
            }
        }
        for job in finished {
            runtime().spawn(self.clone().finalize_task(job));
        }
        if due {
            self.emit();
        }
        busy
    }

    /// Moves a finished download into the library and takes it off the queue. The file work
    /// (folder scans, the database, a copy of several GB where a rename is refused) runs on
    /// the blocking pool and without the state lock: the queue, its events and the app's
    /// calls go on meanwhile.
    async fn finalize_task(self: Arc<Self>, job: FinalizeJob) {
        let me = self.clone();
        let (id, meta, job) = (job.id.clone(), job.meta.clone(), Arc::new(job));
        let mut finished = None;
        let result = loop {
            let (me, job) = (me.clone(), job.clone());
            let turn = self.moves.acquire().await;
            let result = tokio::task::spawn_blocking(move || me.finalize(&job))
                .await
                .unwrap_or_else(|_| Err("Moving the finished file into the library failed".to_string()));
            drop(turn);
            if !matches!(&result, Err(why) if why == COPY_LATER) {
                break result;
            }
            self.note_finalizing(&id, Some(AFTER_FILM));
            self.ctx.film_over().await;
            self.note_finalizing(&id, None);
        };
        let cancelled = {
            let mut st = self.lock();
            match st.entries.iter().position(|e| e.id == id) {
                Some(i) => {
                    match &result {
                        Ok(_) => finished = Some(st.entries.remove(i).stream),
                        Err(msg) => {
                            let e = &mut st.entries[i];
                            if let Some(mid) = e.mid.take() {
                                self.manager.remove(&[mid], false);
                            }
                            if msg == PLACEHOLDER {
                                let dir = e.staging();
                                self.start_over(e, &dir);
                                self.next_or_fail(e, msg.clone());
                            } else {
                                e.phase = Phase::Failed(msg.clone());
                            }
                            self.persist(e);
                        }
                    }
                    false
                }
                None => true,
            }
        };
        if cancelled {
            // Cancelled while its file was being moved. If the file was recorded before the
            // cancel removed the row, it is in the library with no row: it goes too.
            if let Ok(target) = &result {
                let _ = self.offline.db().delete(&id);
                self.offline.take_back(target, &meta);
            }
            self.offline.remove_subtitles(&id);
            self.offline.cleanup_title(&meta);
        }
        if let Some(stream) = &finished {
            self.discard_torrent(stream);
        }
        self.emit();
        if result.is_ok() {
            self.ctx.emit(CoreEvent::OfflineLibraryChanged);
            if !cancelled {
                // Wanted when the download was started, and not there yet (no connection to the
                // subtitle addons then): once more, now that the video is.
                self.save_missing_subtitles(&id, finished).await;
            }
        }
    }

    fn note_finalizing(&self, id: &str, note: Option<&str>) {
        if let Some(e) = self.lock().entries.iter_mut().find(|e| e.id == id) {
            e.live.note = note.map(String::from);
        }
        self.emit();
    }

    /// The blocking part of `finalize_task`: the finished file goes from its staging folder
    /// into the library layout and is recorded. If recording fails, the move is undone.
    fn finalize(&self, job: &FinalizeJob) -> Result<String, String> {
        let dir = job.staging.clone();
        let target = move_into_library(&self.offline, &dir, job, |target, size| {
            self.offline
                .db()
                .mark_completed(&job.id, target, size.min(i64::MAX as u64) as i64, job.group.as_deref())
                .map_err(|err| err.to_string())
        })?;
        if let Some(mid) = job.mid {
            self.manager.remove(&[mid], false);
        }
        let _ = std::fs::remove_dir_all(&dir);
        // The poster, if it could not be saved when the download was added (no network then).
        if let Some(url) = job.meta.poster.clone() {
            let (http, offline, meta, target) = (self.ctx.http.clone(), self.offline.clone(), job.meta.clone(), target.clone());
            runtime().spawn(async move {
                save_image(http, url, offline.poster_file(&meta.meta_id)).await;
                let _ = tokio::task::spawn_blocking(move || offline.poster_beside(&target, &meta)).await;
            });
        }
        Ok(target)
    }

    /// Asks the addon for the stream again and gives the fresh link to the Manager.
    /// `question`: `Asking::task` of the question this is; the answer is dropped when the entry
    /// has moved on meanwhile (cancelled, restarted with another stream).
    async fn refetch_task(self: Arc<Self>, id: String, old: StreamItem, question: u64) {
        // (An addon that does not answer holds up the other streams of the list no longer than this.)
        let others = self.lock().entries.iter().any(|e| e.id == id && e.tried < e.others.len());
        let limit = Duration::from_secs(if others { 10 } else { 60 });
        let answer = match tokio::time::timeout(limit, self.refetch.refetch(&old)).await {
            Ok(Ok(s)) if stored::link_of(&s).is_some() => Answer::Fresh(s),
            Ok(Err(CoreError::Network { .. })) | Err(_) => Answer::Unreachable,
            Ok(_) => Answer::Gone,
        };
        {
            let mut st = self.lock();
            let Some(e) = st.entries.iter_mut().find(|e| e.id == id) else { return };
            if !e.asking.as_ref().is_some_and(|a| a.task == Some(question)) {
                return;
            }
            let failure = e.asking.take().and_then(|a| a.failure);
            // Paused meanwhile: it takes the answer and stays paused.
            let paused = matches!(e.phase, Phase::Paused);
            match answer {
                Answer::Fresh(s) => {
                    if let Some(json) = stored::to_json_with(&s, &e.others, e.hls) {
                        if let Err(err) = self.offline.db().set_stream(&e.id, &json, &stream_key(&s), true) {
                            log::warn!("saving a fresh link failed: {err}");
                        }
                    }
                    e.stream = s;
                    e.refetch_bytes = Some(e.live.downloaded);
                    // The failed item in the Manager takes the fresh link, with the request
                    // headers that came with it (the old ones belong to the dead link), and
                    // keeps its partial file. Paused meanwhile, or held: it ends paused
                    // in the same step, so the Manager cannot start it in between.
                    let hold = paused || e.mid.is_some_and(|mid| self.held(mid).is_some());
                    let headers = stored::link_headers(&e.stream);
                    let replaced = match (e.mid, stored::link_of(&e.stream)) {
                        (Some(mid), Some(link)) => self.manager.replace_link_with(mid, &link, &headers, hold).then_some(mid),
                        _ => None,
                    };
                    match replaced {
                        Some(_) if paused => {}
                        // (`activate` marks it as waiting, if it is held.)
                        Some(mid) => {
                            self.activate(e, mid);
                            if hold && !e.net_paused {
                                // What held it went between the two looks at it: the
                                // item was left paused and nobody else would start it.
                                self.manager.resume(&[mid]);
                            }
                        }
                        None => {
                            if let Some(mid) = e.mid.take() {
                                self.manager.remove(&[mid], false);
                            }
                            if !paused {
                                // A new item in the same folder (it continues the partial file too).
                                self.enqueue(e);
                            }
                        }
                    }
                }
                Answer::Gone => {
                    // The addon was asked: the same failure does not ask it again.
                    e.refetch_bytes = Some(e.live.downloaded);
                    if let Some(mid) = e.mid.take() {
                        self.manager.remove(&[mid], false);
                    }
                    match failure {
                        _ if paused => {}
                        Some(msg) => self.next_or_fail(e, msg),
                        // The user's retry: the old link is tried once more.
                        None => self.enqueue(e),
                    }
                }
                Answer::Unreachable if paused || !self.ctx.is_online() => {
                    // Nothing is known about the link, and nothing was used up: the question
                    // is sent again when the network is back, or the download is resumed.
                    e.asking = Some(Asking { failure, task: None });
                }
                Answer::Unreachable => {
                    if let Some(mid) = e.mid.take() {
                        self.manager.remove(&[mid], false);
                    }
                    match failure {
                        // The app thinks it is online, yet the addon does not answer (the
                        // network may be gone without Android having said so): failed for
                        // now, asked again when the network comes back.
                        // (Another stream may be on a server that does.)
                        Some(msg) => {
                            self.next_or_fail(e, msg);
                            e.net_failed = matches!(e.phase, Phase::Failed(_));
                        }
                        // The user's retry: the old link is tried once more. Its failure does
                        // not ask the addon a second time (it was just asked and is not
                        // there): the download fails with the link's own reason.
                        None => {
                            e.refetch_bytes = Some(e.live.downloaded);
                            self.enqueue(e);
                        }
                    }
                }
            }
            self.persist(e);
        }
        self.emit();
    }
}

#[cfg(test)]
mod unit {
    use super::*;
    use crate::offline::tests::snapshot;

    fn job(id: &str) -> FinalizeJob {
        FinalizeJob { id: id.into(), meta: snapshot("tt1", "movie", "Moved", Some(2001), None, None), staging: PathBuf::new(), mid: None, size_hint: None, filename: None, group: None }
    }

    /// A finished file is in the library only together with its record.
    #[test]
    fn a_failed_record_undoes_the_move() {
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _events) = crate::offline::tests::test_ctx(tmp.path());
        let offline = Offline::open(ctx.clone()).unwrap();
        let downloads = ctx.downloads_dir.clone();
        let staging = paths::staging_dir(&downloads, "d1");
        std::fs::create_dir_all(&staging).unwrap();
        let staged = staging.join("Moved.2001.1080p.mkv");
        std::fs::write(&staged, vec![1u8; 4096]).unwrap();
        std::fs::write(staging.join("other.mkv.part"), vec![1u8; 9000]).unwrap();
        let target = downloads.join("Movies").join("Moved (2001)").join("Moved (2001).mkv");

        // The database refuses: the file is back in its staging folder, where a retry finds it.
        let failed = move_into_library(&offline, &staging, &job("d1"), |file, size| {
            assert!(Path::new(file).is_file() && size == 4096);
            Err("the downloads database failed".to_string())
        });
        assert_eq!(failed, Err("the downloads database failed".to_string()));
        assert!(staged.is_file() && !target.exists());

        // The download was cancelled meanwhile (no row): nothing stays in the library.
        let cancelled = move_into_library(&offline, &staging, &job("d1"), |_, _| Ok(false));
        assert!(cancelled.is_err() && !target.exists() && !staged.exists());

        // Recorded: the file is in the library layout.
        std::fs::write(&staged, vec![1u8; 4096]).unwrap();
        assert_eq!(move_into_library(&offline, &staging, &job("d1"), |_, _| Ok(true)), Ok(target.to_string_lossy().into_owned()));
        assert!(target.is_file() && !staged.exists());

        // Nothing downloaded: an error, no panic.
        std::fs::remove_file(staging.join("other.mkv.part")).unwrap();
        assert!(move_into_library(&offline, &staging, &job("d1"), |_, _| Ok(true)).is_err());
    }
}
