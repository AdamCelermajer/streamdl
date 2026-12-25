//! The offline library. SQLite (`<data_dir>/streamdl.db`, rusqlite) holds
//! the metadata of every download, so the Downloads tab works with no network; the files are
//! under `ctx.downloads_dir`:
//!   Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>   (+ poster.jpg in the show folder)
//!   Movies/<Movie (Year)>/<Movie (Year)>.<ext>                      (+ poster.jpg)
//!
//! This file is the module's surface (docs/CONTRACT.md).
//!
//! Sub-modules: `paths` (the layout above, name sanitizing), `db` (the table; it also holds the
//! download queue, which `crate::downloads` reads and writes through `Offline::db()`).

pub mod db;
pub(crate) mod info;
pub mod paths;
pub(crate) mod subs;

#[cfg(test)]
pub(crate) mod tests;

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

use crate::ctx::Ctx;
use crate::types::*;

use db::{Db, Row};

pub struct Offline {
    ctx: Arc<Ctx>,
    db: Mutex<Db>,
    /// Last played streams that could not be stored (there is no storage key): for this run.
    last_streams: Mutex<std::collections::HashMap<(String, String), StreamItem>>,
}

impl Offline {
    /// Opens (creates, migrates) the database. No network. Called once per process.
    pub fn open(ctx: Arc<Ctx>) -> CoreResult<Arc<Offline>> {
        std::fs::create_dir_all(&ctx.data_dir)
            .map_err(|e| CoreError::storage(format!("cannot create the data folder: {e}")))?;
        let db = Db::open(&ctx.data_dir.join("streamdl.db"), ctx.clone())?;
        let me = Arc::new(Offline { ctx, db: Mutex::new(db), last_streams: Mutex::default() });
        me.reroot_moved_files();
        Ok(me)
    }

    /// Finished downloads whose stored path is gone but whose file is at the same place under
    /// the downloads folder now (`.../Movies/...` or `.../Shows/...`): the folder moved. iOS
    /// changes the app's container path on updates and restores; the paths are absolute.
    fn reroot_moved_files(&self) {
        let Ok(rows) = self.db().completed() else { return };
        for row in rows {
            let Some(stored) = row.file_path.as_deref() else { continue };
            if Path::new(stored).is_file() {
                continue;
            }
            let Some(moved) = moved_path(&self.ctx.downloads_dir, stored).filter(|p| p.is_file()) else { continue };
            if let Err(e) = self.db().set_file_path(&row.id, &moved.to_string_lossy()) {
                log::warn!("offline library: {e}");
            }
        }
    }

    /// Remembers the stream that was just played as the last stream of its video
    /// (`Bridge.remember_stream`). Streams that are neither `Url` nor `Torrent` are ignored.
    ///
    /// Kept in `streamdl.db` (table `last_streams`), encrypted with `Ctx::seal`: a stream holds
    /// a link, request headers and the addon's URL. With no storage key it is kept in memory
    /// only and forgotten at the next start.
    pub fn remember_stream(&self, stream: StreamItem) {
        if stream.meta_id.is_empty() || stream.video_id.is_empty() {
            return;
        }
        let Some(json) = crate::downloads::stored::to_json(&stream) else { return };
        let key = (stream.meta_id.clone(), stream.video_id.clone());
        let stored = self.db().set_last_stream(&key.0, &key.1, &json).unwrap_or_else(|e| {
            log::warn!("remembering the last stream failed: {e}");
            false
        });
        let mut memory = self.last_streams.lock().unwrap_or_else(|e| e.into_inner());
        if stored {
            memory.remove(&key);
        } else {
            memory.insert(key, stream);
        }
    }

    /// The stream remembered for this video, with `playable`/`downloadable` as torrents are
    /// on or off now.
    pub fn last_stream(&self, meta_id: &str, video_id: &str) -> Option<StreamItem> {
        let in_memory =
            self.last_streams.lock().unwrap_or_else(|e| e.into_inner()).get(&(meta_id.to_owned(), video_id.to_owned())).cloned();
        let mut stream = match in_memory {
            Some(stream) => stream,
            None => {
                let json = self.db().last_stream(meta_id, video_id)?;
                crate::downloads::stored::from_json(&json)?
            }
        };
        let usable = match stream.source {
            StreamSource::Url { .. } => true,
            StreamSource::Torrent { .. } => self.ctx.torrents_usable(),
            StreamSource::External { .. } | StreamSource::Unsupported { .. } => false,
        };
        stream.playable = usable;
        let playlist = matches!(&stream.source, StreamSource::Url { url }
            if url::Url::parse(url).is_ok_and(|u| fastdl::live::is_playlist_address(&u)));
        stream.downloadable = usable && !playlist;
        Some(stream)
    }

    /// Forgets every last stream (the account was logged out: its addons' links are not for
    /// the next account).
    pub fn forget_streams(&self) {
        self.last_streams.lock().unwrap_or_else(|e| e.into_inner()).clear();
        self.db().clear_last_streams();
    }

    /// Finished downloads, grouped show -> season -> episode, and movies. Entries whose file is
    /// gone are left out.
    pub fn library(&self) -> OfflineLibrary {
        let rows = self.db().completed().unwrap_or_else(|e| {
            log::warn!("offline library: {e}");
            Vec::new()
        });
        let mut shows: Vec<(OfflineShow, BTreeMap<i32, Vec<OfflineEpisode>>)> = Vec::new();
        let mut movies = Vec::new();
        for row in rows {
            let Some(file_path) = row.file_path.clone().filter(|p| Path::new(p).is_file()) else { continue };
            let file = PathBuf::from(&file_path);
            let m = &row.meta;
            if paths::is_episode(m) {
                let title_dir = file.parent().and_then(Path::parent);
                let season = m.season.unwrap_or(1).max(0);
                let episode = OfflineEpisode {
                    download_id: row.id.clone(),
                    video_id: m.video_id.clone(),
                    season,
                    episode: m.episode.unwrap_or(1).max(0),
                    title: episode_title(m),
                    overview: m.episode_overview.clone(),
                    thumbnail_path: existing(self.thumb_path(&row.id)),
                    file_path,
                    size_bytes: row.size_bytes,
                    position_ms: row.position_ms,
                    duration_ms: row.duration_ms,
                    watched: row.watched,
                    completed_at: row.completed_at,
                };
                let idx = match shows.iter().position(|(s, _)| s.meta_id == m.meta_id) {
                    Some(i) => i,
                    None => {
                        shows.push((
                            OfflineShow {
                                meta_id: m.meta_id.clone(),
                                kind: m.kind.clone(),
                                name: m.name.clone(),
                                year: m.year,
                                poster_path: title_dir.and_then(|d| existing(d.join("poster.jpg"))),
                                description: m.description.clone(),
                                episode_count: 0,
                                size_bytes: 0,
                                seasons: Vec::new(),
                            },
                            BTreeMap::new(),
                        ));
                        shows.len() - 1
                    }
                };
                let (show, seasons) = &mut shows[idx];
                show.episode_count += 1;
                show.size_bytes += row.size_bytes;
                seasons.entry(season).or_default().push(episode);
            } else {
                movies.push(OfflineMovie {
                    download_id: row.id.clone(),
                    meta_id: m.meta_id.clone(),
                    kind: m.kind.clone(),
                    video_id: m.video_id.clone(),
                    name: m.name.clone(),
                    year: m.year,
                    poster_path: file.parent().and_then(|d| existing(d.join("poster.jpg"))),
                    description: m.description.clone(),
                    file_path,
                    size_bytes: row.size_bytes,
                    position_ms: row.position_ms,
                    duration_ms: row.duration_ms,
                    watched: row.watched,
                    completed_at: row.completed_at,
                });
            }
        }
        let mut shows: Vec<OfflineShow> = shows
            .into_iter()
            .map(|(mut show, seasons)| {
                show.seasons = seasons
                    .into_iter()
                    .map(|(season, mut episodes)| {
                        episodes.sort_by_key(|e| e.episode);
                        OfflineSeason { season, episodes }
                    })
                    .collect();
                show
            })
            .collect();
        shows.sort_by_key(|s| s.name.to_lowercase());
        movies.sort_by_key(|m| m.name.to_lowercase());
        OfflineLibrary { shows, movies }
    }

    /// Deletes finished downloads (files + rows; empty season/show folders and the poster go
    /// too). Unknown ids are ignored. Emits OfflineLibraryChanged.
    pub fn delete(&self, download_ids: Vec<String>) -> CoreResult<()> {
        let mut rows = Vec::new();
        {
            let db = self.db();
            for id in &download_ids {
                if let Some(row) = db.get(id)?.filter(|r| r.state == db::RowState::Completed) {
                    rows.push(row);
                }
            }
        }
        self.delete_rows(rows)
    }

    /// Deletes every finished download of a show (or the movie). Emits OfflineLibraryChanged.
    pub fn delete_title(&self, meta_id: String) -> CoreResult<()> {
        let rows: Vec<Row> =
            self.db().for_meta(&meta_id)?.into_iter().filter(|r| r.state == db::RowState::Completed).collect();
        self.delete_rows(rows)
    }

    pub fn storage_stats(&self) -> StorageStats {
        let root = &self.ctx.downloads_dir;
        let downloads_bytes = disk_usage(root) as i64;
        let free_bytes = fastdl::platform::free_space(root).map(|b| b.min(i64::MAX as u64) as i64).unwrap_or(0);
        StorageStats {
            downloads_bytes,
            free_bytes,
            // The volume's real size; 0 when it cannot be read (the app then shows no bar).
            total_bytes: fastdl::platform::total_space(root).map(|b| b.min(i64::MAX as u64) as i64).unwrap_or(0),
            downloads_dir: self.ctx.config.downloads_dir.clone(),
        }
    }

    /// Remembers the position of a downloaded video (called on every progress report, also
    /// offline). Reports for videos that are not downloaded are ignored. Emits
    /// OfflineLibraryChanged when the Downloads tab would show something else: the position on
    /// start/pause/stop/end, and "watched" as soon as it is reached.
    pub fn record_progress(&self, report: &ProgressReport) {
        let ended = report.event == PlaybackEvent::Ended;
        let near_end = report.duration_ms > 0 && report.position_ms as f64 >= report.duration_ms as f64 * 0.9;
        // Played to the end: the next play starts from the beginning.
        let position = if ended { 0 } else { report.position_ms.max(0) };
        let watched = (ended || near_end).then_some(true);
        let before = match self.db().find(&report.meta_id, &report.video_id) {
            Ok(Some(row)) if row.state == db::RowState::Completed => row,
            _ => return,
        };
        // (The guard of `db()` is gone before the event is sent.)
        let saved = self.db().set_progress(&report.meta_id, &report.video_id, position, report.duration_ms, watched);
        match saved {
            Ok(true) => {
                let now_watched = watched == Some(true) && !before.watched;
                let moved = before.position_ms != position || (report.duration_ms > 0 && before.duration_ms != report.duration_ms);
                if now_watched || (moved && report.event != PlaybackEvent::Progress) {
                    self.ctx.emit(CoreEvent::OfflineLibraryChanged);
                }
            }
            Ok(false) => {}
            Err(e) => log::warn!("saving the position of a download failed: {e}"),
        }
    }

    /// The poster of a progress report as a web address, or None. The Downloads tab plays a
    /// file and names its poster as a file too (`OfflineMovie.poster_path`): for a library item
    /// that goes to the account, the address the download was started with is used instead.
    /// Anything that is not http(s) is left out, never passed on.
    pub fn web_poster(&self, report: &ProgressReport) -> Option<String> {
        let web = |p: &String| url::Url::parse(p).is_ok_and(|u| matches!(u.scheme(), "http" | "https"));
        if let Some(poster) = report.poster.as_ref().filter(|p| web(p)) {
            return Some(poster.clone());
        }
        let row = self.db().find(&report.meta_id, &report.video_id).ok()??;
        row.meta.poster.filter(web)
    }

    /// The saved position of a downloaded video, if any.
    pub fn resume_position(&self, meta_id: &str, video_id: &str) -> Option<i64> {
        let row = self.db().find(meta_id, video_id).ok()??;
        (row.state == db::RowState::Completed).then_some(row.position_ms)
    }

    // ---- for crate::downloads -------------------------------------------------------------

    /// The table (it also holds the download queue). Never hold the guard across an await or
    /// an `emit`.
    pub(crate) fn db(&self) -> MutexGuard<'_, Db> {
        self.db.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Where the episode's thumbnail is kept (private data folder).
    pub(crate) fn thumb_path(&self, download_id: &str) -> PathBuf {
        self.ctx.data_dir.join("thumbs").join(format!("{download_id}.jpg"))
    }

    /// Where the subtitle files of a download are kept (private data folder; `subs`).
    pub(crate) fn subs_dir(&self, download_id: &str) -> PathBuf {
        self.ctx.data_dir.join("subs").join(download_id)
    }

    pub(crate) fn remove_subtitles(&self, download_id: &str) {
        let _ = std::fs::remove_dir_all(self.subs_dir(download_id));
    }

    /// The subtitle files saved with this video's download, with absolute paths.
    pub fn saved_subtitles(&self, meta_id: &str, video_id: &str) -> Vec<SubtitleTrack> {
        match self.db().find(meta_id, video_id) {
            Ok(Some(row)) => subs::read(&self.subs_dir(&row.id)).tracks(&self.subs_dir(&row.id)),
            _ => Vec::new(),
        }
    }

    /// A title has no downloads left (queued or finished): its poster and empty folders go.
    pub(crate) fn cleanup_title(&self, meta: &MetaSnapshot) {
        if self.db().for_meta(&meta.meta_id).map(|r| r.is_empty()).unwrap_or(false) {
            self.remove_title_dir(&paths::title_dir(&self.ctx.downloads_dir, meta));
        }
    }

    fn remove_title_dir(&self, title_dir: &Path) {
        if !self.inside_downloads(title_dir) {
            return;
        }
        let _ = std::fs::remove_file(title_dir.join("poster.jpg"));
        if let Ok(rd) = std::fs::read_dir(title_dir) {
            for e in rd.flatten() {
                if e.file_type().map(|t| t.is_dir()).unwrap_or(false) {
                    paths::remove_if_empty(&e.path());
                }
            }
        }
        paths::remove_if_empty(title_dir);
    }

    /// True for paths below the downloads folder (nothing else is ever deleted).
    fn inside_downloads(&self, path: &Path) -> bool {
        path.starts_with(&self.ctx.downloads_dir) && path != self.ctx.downloads_dir
    }

    fn delete_rows(&self, rows: Vec<Row>) -> CoreResult<()> {
        if rows.is_empty() {
            return Ok(());
        }
        let mut first_err = None;
        for row in &rows {
            let file = row.file_path.as_deref().map(PathBuf::from);
            if let Some(file) = file.as_deref().filter(|f| self.inside_downloads(f)) {
                match std::fs::remove_file(file) {
                    Ok(()) => {}
                    Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                    Err(e) => {
                        // Keep the row: the file is still there.
                        first_err.get_or_insert(CoreError::storage(format!("cannot delete {}: {e}", row.meta.name)));
                        continue;
                    }
                }
            }
            let _ = std::fs::remove_file(self.thumb_path(&row.id));
            self.remove_subtitles(&row.id);
            if let Err(e) = self.db().delete(&row.id) {
                first_err.get_or_insert(e);
                continue;
            }
            // Empty folders: the season, then (when the title has nothing left) poster + title.
            if let Some(file) = file.as_deref().filter(|f| self.inside_downloads(f)) {
                let parent = file.parent();
                let title_dir = if paths::is_episode(&row.meta) {
                    if let Some(season_dir) = parent.filter(|d| self.inside_downloads(d)) {
                        paths::remove_if_empty(season_dir);
                    }
                    parent.and_then(Path::parent)
                } else {
                    parent
                };
                let none_left = self.db().for_meta(&row.meta.meta_id).map(|r| r.is_empty()).unwrap_or(false);
                if let (true, Some(dir)) = (none_left, title_dir) {
                    // Only a folder directly under Shows/ or Movies/.
                    let top = dir.parent().and_then(Path::file_name).map(|n| n.to_string_lossy().into_owned());
                    if matches!(top.as_deref(), Some("Shows") | Some("Movies")) {
                        self.remove_title_dir(dir);
                    }
                }
            }
        }
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }
}

/// The episode's title for the list: the addon's, else "Episode 3".
fn episode_title(m: &MetaSnapshot) -> String {
    match m.episode_title.as_deref().map(str::trim).filter(|t| !t.is_empty()) {
        Some(t) => t.to_string(),
        None => format!("Episode {}", m.episode.unwrap_or(1).max(0)),
    }
}

fn existing(path: PathBuf) -> Option<String> {
    path.is_file().then(|| path.to_string_lossy().into_owned())
}

/// Bytes the downloads use on disk: finished files by their size, unfinished ones (under
/// `.staging`, reserved at full size but sparse; and `.torrents`, with holes) by what is really
/// allocated.
fn disk_usage(root: &Path) -> u64 {
    let Ok(rd) = std::fs::read_dir(root) else { return 0 };
    let partial = [paths::staging_root(root), paths::torrents_root(root)];
    let mut total = 0;
    for e in rd.flatten() {
        let p = e.path();
        match e.file_type() {
            Ok(t) if t.is_dir() && partial.contains(&p) => total += allocated_size(&p),
            Ok(t) if t.is_dir() => total += paths::dir_size(&p),
            Ok(t) if t.is_file() => total += e.metadata().map(|m| m.len()).unwrap_or(0),
            _ => {}
        }
    }
    total
}

fn allocated_size(dir: &Path) -> u64 {
    let Ok(rd) = std::fs::read_dir(dir) else { return 0 };
    let mut total = 0;
    for e in rd.flatten() {
        match e.file_type() {
            Ok(t) if t.is_dir() => total += allocated_size(&e.path()),
            Ok(t) if t.is_file() => {
                if let Ok(md) = e.metadata() {
                    #[cfg(unix)]
                    {
                        use std::os::unix::fs::MetadataExt;
                        total += (md.blocks() * 512).min(md.len());
                    }
                    #[cfg(not(unix))]
                    {
                        total += md.len();
                    }
                }
            }
            _ => {}
        }
    }
    total
}

/// `stored` re-rooted on `downloads_dir`: the part from its last `Movies` or `Shows` folder on.
fn moved_path(downloads_dir: &Path, stored: &str) -> Option<PathBuf> {
    let parts: Vec<&str> = stored.split(['/', '\\']).collect();
    let at = parts.iter().rposition(|p| *p == "Movies" || *p == "Shows")?;
    let mut path = downloads_dir.to_path_buf();
    for p in &parts[at..] {
        if p.is_empty() || *p == "." || *p == ".." {
            return None;
        }
        path.push(p);
    }
    Some(path)
}

#[cfg(test)]
mod moved_path_tests {
    use super::*;

    #[test]
    fn a_moved_downloads_folder_is_found_again() {
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _events) = tests::test_ctx(tmp.path());
        let new_root = ctx.downloads_dir.clone();
        let file = new_root.join("Movies").join("Old (2000)").join("Old (2000).mkv");
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        std::fs::write(&file, b"video").unwrap();
        let old = "/var/mobile/Containers/Data/Application/OLD-UUID/Documents/Movies/Old (2000)/Old (2000).mkv";
        assert_eq!(moved_path(&new_root, old).as_deref(), Some(file.as_path()));
        assert_eq!(moved_path(&new_root, "/elsewhere/file.mkv"), None);
        assert_eq!(moved_path(&new_root, "/x/Movies/../../etc/passwd"), None);
    }
}
