//! The download queue, on top of fastdl's `Manager`
//! (add/pause/resume/remove/snapshot/run), persisted in SQLite and re-added at start-up.
//!
//! - `StreamSource::Url`: the link goes to the Manager as is. When it has expired (the download
//!   fails with a 4xx), ask the addon again: `Stremio::refetch_stream`.
//! - `StreamSource::Torrent`: a magnet link (`fastdl::torrent::magnet_link`). Android, while
//!   torrents are on: the torrent engine fetches it (`crate::torrents`, see `engine::Router`).
//! - Finished files are moved into the layout of `crate::offline` and recorded there.
//!
//! This file is the module's surface (docs/CONTRACT.md).
//!
//! How it works: every download has its own folder `<downloads_dir>/.staging/<id>/` (fastdl
//! names the file itself). One supervisor task looks at the Manager four times a second while
//! a download can change by itself, and sleeps otherwise
//! (`queue.rs`): it turns the Manager's items into `DownloadItem`s, sends `DownloadsChanged`
//! (at once on a state change, else at most twice a second), moves finished files into the
//! library and asks for a fresh link when a direct link has died. The queue is the `downloads`
//! table of `crate::offline::db` (rows that are not `completed`).
//!
//! The queue is that of all profiles: a transfer goes on whoever is open. What the app shows
//! (`list`, `badges`, `DownloadsChanged`) is only what the open profile (`Ctx::who`) has. One
//! that asks for a video another one has gets that download, never a second one.

pub(crate) mod engine;
mod log;
mod pace;
mod queue;
pub(crate) use queue::new_id;
pub(crate) mod stored;
mod subtitles;

#[cfg(test)]
mod tests;

use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex, Weak};

use async_trait::async_trait;

use crate::ctx::{runtime, Ctx};
use crate::offline::Offline;
use crate::stremio::Stremio;
use crate::torrents::Torrents;
use crate::types::*;

/// Asks the addon for a stream again (its link expired). `Stremio::refetch_stream` in the app;
/// a trait so that tests need no Stremio core (its environment is process-global).
#[async_trait]
pub(crate) trait Refetch: Send + Sync {
    async fn refetch(&self, old: &StreamItem) -> CoreResult<StreamItem>;

    /// What the subtitle addons offer for a video (`Stremio::subtitles`).
    /// `stream`: the one that is downloaded.
    async fn subtitles(&self, _kind: &str, _video_id: &str, _stream: Option<&StreamItem>) -> Vec<SubtitleTrack> {
        Vec::new()
    }
}

#[async_trait]
impl Refetch for Stremio {
    async fn refetch(&self, old: &StreamItem) -> CoreResult<StreamItem> {
        self.refetch_stream(old).await
    }

    async fn subtitles(&self, kind: &str, video_id: &str, stream: Option<&StreamItem>) -> Vec<SubtitleTrack> {
        Stremio::subtitles(self, kind, video_id, stream).await
    }
}

/// The answer when the app knows there is no network.
const NO_NETWORK: &str = "There is no network connection";

pub struct Downloads {
    /// Itself, for the tasks it starts.
    me: Weak<Downloads>,
    ctx: Arc<Ctx>,
    offline: Arc<Offline>,
    refetch: Arc<dyn Refetch>,
    manager: Arc<dyn engine::Engine>,
    /// Finished files that are put into the library at once: each can be a copy of many GB.
    moves: tokio::sync::Semaphore,
    /// The same engine when it is the external one (iOS): the app's transfer reports go here.
    external: Option<Arc<engine::ExternalEngine>>,
    /// The built-in torrent engine (its downloads are part of `manager`).
    torrents: Arc<Torrents>,
    state: Mutex<queue::State>,
    /// Held while a `DownloadsChanged` event is built and sent, so that the events reach the
    /// app in the order of the states they show.
    emit_gate: Mutex<()>,
    /// Held while subtitles are written: several requests for one download can be under way.
    subs_gate: Mutex<()>,
    /// Wakes the supervisor when it sleeps because nothing in the queue can change by itself.
    wake: tokio::sync::Notify,
    stopped: AtomicBool,
    diary: log::Diary,
    /// How often the supervisor has looked at the Manager.
    #[cfg(test)]
    looks: std::sync::atomic::AtomicUsize,
}

impl Downloads {
    /// Loads the persisted queue and re-adds unfinished downloads (paused ones stay paused),
    /// then starts the Manager on the runtime. No network needed to return. Called once per
    /// process, from a non-runtime thread.
    pub fn new(ctx: Arc<Ctx>, stremio: Arc<Stremio>, offline: Arc<Offline>) -> CoreResult<Arc<Downloads>> {
        Self::with_refetch(ctx, offline, stremio)
    }

    /// Queues a download of exactly this stream. Returns the download id. A video that is
    /// already queued with this stream, or downloaded: returns the existing id (no duplicate).
    /// Another profile has the video, of whatever stream: this one has it too from now on.
    /// Already queued with another stream: `InvalidInput` (the user cancels that one first).
    /// Emits DownloadsChanged.
    pub async fn start(&self, stream: StreamItem, meta: MetaSnapshot) -> CoreResult<String> {
        self.start_download(stream, Vec::new(), meta)
    }

    /// `start` with the first of `streams`; the next ones are tried when it is of no use.
    #[cfg(test)]
    pub async fn start_best(&self, streams: Vec<StreamItem>, meta: MetaSnapshot) -> CoreResult<String> {
        self.start_best_limited(streams, meta, 2160, None).await
    }

    /// Apply the same limits when a playlist offers several qualities or its size is unknown.
    pub async fn start_best_limited(&self, streams: Vec<StreamItem>, meta: MetaSnapshot, max_height: u32, max_bytes: Option<u64>) -> CoreResult<String> {
        let mut streams = streams.into_iter();
        let first = streams.next().ok_or_else(|| CoreError::invalid("There is no stream to download"))?;
        self.start_limited(first, streams.collect(), meta, fastdl::live::HlsLimits { max_height, max_bytes })
    }

    /// `StreamItem::binge_group` of this profile's newest finished download of the title.
    pub fn downloaded_group(&self, meta_id: &str) -> Option<String> {
        self.offline.db().last_group(meta_id)
    }

    /// Unknown ids are ignored by all of these. Each emits DownloadsChanged. The first three do it
    /// for everybody who has the download.
    pub fn pause(&self, id: String) {
        self.pause_ids(Some(&id));
    }
    pub fn resume(&self, id: String) {
        self.resume_ids(Some(&id));
    }
    /// Restarts a failed download (asks for a fresh link first).
    pub fn retry(&self, id: String) {
        self.retry_id(&id);
    }
    /// This profile does not want it any more. Nobody else has it: it is removed from the queue, and
    /// the partial file is deleted.
    pub fn cancel(&self, id: String) {
        self.cancel_id(&id);
    }
    /// External transfers (iOS, see `engine.rs`): what the app should be downloading now.
    pub fn active_transfers(&self) -> Vec<Transfer> {
        self.external.as_ref().map(|e| e.active_transfers()).unwrap_or_default()
    }
    pub fn transfer_progress(&self, download_id: String, bytes_done: i64, bytes_total: Option<i64>) {
        if let Some(e) = &self.external {
            e.transfer_progress(&download_id, bytes_done, bytes_total);
        }
    }
    pub fn transfer_finished(&self, download_id: String, file_path: String) -> CoreResult<()> {
        let e = self.external.as_ref().ok_or_else(|| CoreError::unsupported("external transfers are off"))?;
        // (It can be on its way into the library already: found there at the start.)
        e.transfer_finished(&download_id, &file_path).or_else(|err| if self.is_finalizing(&download_id) { Ok(()) } else { Err(err) })?;
        self.wake.notify_one();
        Ok(())
    }
    pub fn transfer_failed(&self, download_id: String, http_status: Option<i32>, message: String) {
        if let Some(e) = &self.external {
            e.transfer_failed(&download_id, http_status, message);
            self.wake.notify_one();
        }
    }
    /// Only what this profile has.
    pub fn pause_all(&self) {
        self.pause_ids(None);
    }
    pub fn resume_all(&self) {
        self.resume_ids(None);
    }

    /// The queue: every download of this profile that is not finished, in queue order.
    pub fn list(&self) -> Vec<DownloadItem> {
        self.items(Some(&self.ctx.who()))
    }

    /// The queue of all profiles.
    pub fn list_all(&self) -> Vec<DownloadItem> {
        self.items(None)
    }

    /// `Ctx::who` is another profile now, `before` was the one until now. What was downloaded before
    /// anybody signed in becomes this one's.
    pub fn person_changed(&self, before: &str) {
        if before != self.ctx.who() {
            let changed = self.offline.db().take_unowned().map(|()| true);
            self.profiles_changed(changed);
        }
    }

    /// The account of `main` has these profiles now (`main` is one of them): the downloads of a
    /// profile it had before go to `main`. An empty list says nothing.
    pub fn profiles_known(&self, ids: &[String], main: &str) {
        if !ids.is_empty() && !main.is_empty() {
            let changed = self.offline.db().profiles_known(ids, main);
            self.profiles_changed(changed);
        }
    }

    /// Download state of each video of a title that this profile has queued or downloaded.
    pub fn badges(&self, meta_id: String) -> Vec<DownloadBadge> {
        self.badges_of(&meta_id)
    }

    /// True while anything, of any profile, is Queued, Preparing or Downloading: the app keeps its
    /// background job / foreground service alive while this is true.
    pub fn has_active(&self) -> bool {
        self.any_active()
    }

    /// Connectivity, or what plays, changed (already stored in `ctx`): back online = retry what waits.
    pub fn online_changed(&self) {
        self.apply_online();
    }

    /// The device uses another network than before (and has one).
    pub fn network_changed(&self) {
        self.note("another network");
        self.manager.network_changed();
    }

    /// See `Bridge::woke_up`.
    pub fn woke_up(&self) {
        let torrents = self.torrents.clone();
        runtime().spawn(async move { torrents.wake_up().await });
    }

    /// See `Bridge::log_downloads`.
    pub fn log(&self, what: &str) {
        self.note(what);
    }

    /// See `Bridge::download_log`.
    pub fn read_log(&self) -> String {
        self.diary.read()
    }

    /// `TorrentOptions` changed (already stored in `ctx`).
    pub fn torrent_options_changed(&self) {
        self.apply_torrent_options();
        if !self.ctx.torrents_on() {
            self.torrents.turn_off();
        }
    }

    /// `resolve_stream` of this stream is the torrent engine's work.
    pub fn fetches_itself(&self, stream: &StreamItem) -> bool {
        stored::is_torrent(stream) && self.ctx.torrents_on()
    }

    /// The link the player opens. `Url`: as is, with the stream's headers. `Torrent`: an address
    /// on this device (`Torrents::watch`); `Unsupported` while torrents are off.
    pub async fn resolve_stream(&self, stream: StreamItem) -> CoreResult<PlayableStream> {
        match stream.source {
            StreamSource::Url { url } => Ok(PlayableStream { url, headers: stream.headers }),
            StreamSource::Torrent { info_hash, file_idx, trackers } => {
                if let Some(why) = self.torrents_off() {
                    return Err(CoreError::unsupported(why));
                }
                // The app knows there is no network: an answer now, not after a timeout.
                if !self.ctx.is_online() {
                    return Err(CoreError::network(NO_NETWORK));
                }
                self.torrents.watch(&stored::torrent_request(&info_hash, file_idx, stream.filename.as_deref(), &trackers)).await
            }
            StreamSource::External { .. } | StreamSource::Unsupported { .. } => {
                Err(CoreError::unsupported("This stream cannot be played in the app"))
            }
        }
    }

    #[cfg(test)]
    pub(crate) fn torrents(&self) -> &Arc<Torrents> {
        &self.torrents
    }

    /// See `Bridge::torrent_status`.
    pub fn torrent_status(&self, stream: &StreamItem) -> Option<TorrentStatus> {
        match &stream.source {
            StreamSource::Torrent { info_hash, file_idx, trackers } => {
                self.torrents.status(&stored::torrent_request(info_hash, *file_idx, stream.filename.as_deref(), trackers))
            }
            _ => None,
        }
    }

    /// See `Bridge::release_stream`.
    pub fn release_stream(&self, url: &str, finished: bool) {
        self.torrents.release(url, finished);
    }
}
