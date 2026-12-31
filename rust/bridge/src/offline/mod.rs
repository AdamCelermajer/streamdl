//! The offline library. SQLite (`<data_dir>/streamdl.db`, rusqlite) holds
//! the metadata of every download, so the Downloads tab works with no network; the files are
//! in the library folder (`places`), which is `ctx.downloads_dir` or one the app names:
//!   Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>   (+ poster.jpg in the show folder)
//!   Movies/<Movie (Year)>/<Movie (Year)>.<ext>                      (+ poster.jpg)
//! and `.streamdl.json` in every title's folder (`info`), by which they are found again.
//!
//! There is one file for a video, also when several profiles have it; a profile sees only what it
//! has (`Row::mine`), and the file goes when nobody has it any more. The folders and what is done
//! with them (looking, moving) are everybody's. Nothing about a person is written there.
//!
//! This file is the module's surface (docs/CONTRACT.md).
//!
//! Sub-modules: `paths` (the layout above, name sanitizing), `db` (the table; it also holds the
//! download queue, which `crate::downloads` reads and writes through `Offline::db()`).

pub mod db;
pub(crate) mod info;
pub mod paths;
pub(crate) mod place;
pub(crate) mod subs;

#[cfg(test)]
mod library_tests;
#[cfg(test)]
mod profile_tests;
#[cfg(test)]
pub(crate) mod tests;

use std::collections::{BTreeMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};

use crate::ctx::Ctx;
use crate::types::*;

use db::{Db, Row};
use info::Files;
use place::{Note, PickedFolders, Place, COPY_LATER};

pub struct Offline {
    ctx: Arc<Ctx>,
    db: Mutex<Db>,
    /// Last played streams that could not be stored (there is no storage key): for this run.
    /// By (profile, title, video).
    last_streams: Mutex<std::collections::HashMap<(String, String, String), StreamItem>>,
    folders: Option<Arc<dyn PickedFolders>>,
    /// Where finished downloads go: a plain path or a picked folder.
    library_root: Mutex<String>,
    /// Where they went before.
    known_roots: Mutex<Vec<String>>,
    /// The videos in picked folders, as of the last look (`refresh`): asking the system for each
    /// one, each time, would take too long.
    present: Mutex<HashSet<String>>,
    /// What `library` gave last: (download, file).
    shown: Mutex<Option<HashSet<(String, String)>>>,
    /// One look, one change to the files of the library at a time.
    files: Mutex<()>,
    moving: AtomicBool,
    stop_moving: AtomicBool,
}

impl Offline {
    /// Opens (creates, migrates) the database. No network. Called once per process.
    #[cfg(test)]
    pub fn open(ctx: Arc<Ctx>) -> CoreResult<Arc<Offline>> {
        Self::open_with(ctx, None)
    }

    /// The same. `folders`: for the folders the user picked with the system's picker.
    pub fn open_with(ctx: Arc<Ctx>, folders: Option<Arc<dyn PickedFolders>>) -> CoreResult<Arc<Offline>> {
        std::fs::create_dir_all(&ctx.data_dir)
            .map_err(|e| CoreError::storage(format!("cannot create the data folder: {e}")))?;
        let db = Db::open(&ctx.data_dir.join("streamdl.db"), ctx.clone())?;
        let library_root = ctx.config.library_dir.clone().unwrap_or_else(|| ctx.config.downloads_dir.clone());
        let known_roots = ctx.config.library_roots.clone();
        let me = Arc::new(Offline {
            ctx,
            db: Mutex::new(db),
            last_streams: Mutex::default(),
            folders,
            library_root: Mutex::new(library_root),
            known_roots: Mutex::new(known_roots),
            present: Mutex::default(),
            shown: Mutex::default(),
            files: Mutex::new(()),
            moving: AtomicBool::new(false),
            stop_moving: AtomicBool::new(false),
        });
        // What the app did not finish before it ended. (Listed now: later there are new ones. A
        // renamed file is put back before anybody looks for it.)
        let mut notes: Vec<PathBuf> = std::fs::read_dir(me.copies_dir()).into_iter().flatten().flatten().map(|e| e.path()).collect();
        // (What a ".tmp" tells of was not begun.)
        notes.retain(|n| n.extension().is_none_or(|e| e != "tmp") || std::fs::remove_file(n).is_err());
        notes.retain(|n| !me.undo_rename(n));
        me.reroot_moved_files();
        // A card can be slow: until it was looked at, its videos count as being there.
        let picked = me.db().completed()?.into_iter().filter_map(|r| r.file_path).filter(|p| place::is_picked(p)).collect();
        *me.present() = picked;
        #[cfg(test)]
        {
            notes.iter().for_each(|n| me.settle(n));
            me.refresh_now();
        }
        #[cfg(not(test))]
        {
            let me = me.clone();
            crate::ctx::runtime().spawn_blocking(move || {
                notes.iter().for_each(|n| me.settle(n));
                me.refresh()
            });
        }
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
        let key = (self.ctx.who(), stream.meta_id.clone(), stream.video_id.clone());
        let stored = self.db().set_last_stream(&key.1, &key.2, &json).unwrap_or_else(|e| {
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
        let key = (self.ctx.who(), meta_id.to_owned(), video_id.to_owned());
        let in_memory = self.last_streams.lock().unwrap_or_else(|e| e.into_inner()).get(&key).cloned();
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

    /// Forgets every last stream, of all profiles (the account was logged out: its addons' links are not for
    /// the next account).
    pub fn forget_streams(&self) {
        self.last_streams.lock().unwrap_or_else(|e| e.into_inner()).clear();
        self.db().clear_last_streams();
    }

    /// This profile's finished downloads, grouped show -> season -> episode, and movies. Entries
    /// whose file is gone are left out.
    pub fn library(&self) -> OfflineLibrary {
        let rows = self.db().completed().unwrap_or_else(|e| {
            log::warn!("offline library: {e}");
            Vec::new()
        });
        let mut shows: Vec<(OfflineShow, BTreeMap<i32, Vec<OfflineEpisode>>)> = Vec::new();
        let mut movies = Vec::new();
        let mut shown = HashSet::new();
        for row in rows.into_iter().filter(|r| r.mine) {
            let Some(file_path) = row.file_path.clone().filter(|p| self.is_there(p)) else { continue };
            // (When it came into this list: another profile can have had the video before.)
            let completed_at = row.completed_at.max(row.added_at);
            shown.insert((row.id.clone(), file_path.clone()));
            let file = PathBuf::from(&file_path);
            let m = &row.meta;
            if paths::is_episode(m) {
                let title_dir = file.parent().and_then(Path::parent).filter(|_| !place::is_picked(&file_path));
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
                    completed_at,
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
                                poster_path: existing(self.poster_file(&m.meta_id)).or_else(|| title_dir.and_then(|d| existing(d.join("poster.jpg")))),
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
                    poster_path: existing(self.poster_file(&m.meta_id)).or_else(|| existing(file.with_file_name("poster.jpg"))),
                    description: m.description.clone(),
                    file_path,
                    size_bytes: row.size_bytes,
                    position_ms: row.position_ms,
                    duration_ms: row.duration_ms,
                    watched: row.watched,
                    completed_at,
                });
            }
        }
        *self.shown.lock().unwrap_or_else(|e| e.into_inner()) = Some(shown);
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

    /// Deletes finished downloads of this profile. What no other profile has goes for good (files +
    /// rows; empty season/show folders and the poster too). Unknown ids are ignored. Emits
    /// OfflineLibraryChanged.
    pub fn delete(&self, download_ids: Vec<String>) -> CoreResult<()> {
        let who = self.ctx.who();
        let mut rows = Vec::new();
        {
            let db = self.db();
            for id in &download_ids {
                if let Some(row) = db.get(id)?.filter(|r| r.mine && r.state == db::RowState::Completed) {
                    rows.push(row);
                }
            }
        }
        self.delete_rows(rows, &who)
    }

    /// Deletes every finished download of a show (or the movie), as `delete`.
    pub fn delete_title(&self, meta_id: String) -> CoreResult<()> {
        let who = self.ctx.who();
        let rows: Vec<Row> =
            self.db().for_meta(&meta_id)?.into_iter().filter(|r| r.mine && r.state == db::RowState::Completed).collect();
        self.delete_rows(rows, &who)
    }

    /// The finished download of this video, if its file is there: this profile has it from now on,
    /// whoever downloaded it. True: that is news. Can wait for a look into the folders.
    pub(crate) fn take_share(&self, meta_id: &str, video_id: &str) -> CoreResult<Option<(String, bool)>> {
        let find = || -> CoreResult<Option<Row>> {
            let row = self.db().find(meta_id, video_id)?;
            Ok(row.filter(|r| r.state == db::RowState::Completed && r.file_path.as_deref().is_some_and(|p| self.is_there(p))))
        };
        let Some(row) = find()? else { return Ok(None) };
        if row.mine {
            return Ok(Some((row.id, false)));
        }
        // (The last one who has it can be deleting it now.)
        let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
        let Some(row) = find()? else { return Ok(None) };
        self.db().share(&row.id, &self.ctx.who())?;
        Ok(Some((row.id, true)))
    }

    pub fn storage_stats(&self) -> StorageStats {
        let own = Place::Plain(self.ctx.downloads_dir.clone());
        let library = self.library_place();
        // 0 when it cannot be read (the app then shows no bar).
        let (free, mut total) = library.as_ref().unwrap_or(&own).space();
        let mut downloads_bytes = disk_usage(&self.ctx.downloads_dir) as i64;
        // What lies on another drive than the library, told by its size (which can differ a little
        // by the way it is asked).
        let same = |place: &Place| place.space().1.abs_diff(total) <= total / 50;
        let mut other_drive = if same(&own) { 0 } else { downloads_bytes };
        let mut places: Vec<(Place, bool)> = Vec::new();
        let mut elsewhere = 0;
        let (mut mine, mut others_bytes) = (false, 0);
        // (Those in another folder are not counted at all: `downloads_bytes`.)
        for row in self.db().queue().unwrap_or_default().into_iter().filter(|r| r.folder.as_ref().is_none_or(|f| *f == self.ctx.config.downloads_dir)) {
            mine |= row.mine;
            others_bytes += if row.mine { 0 } else { row.downloaded_bytes };
        }
        let rows = self.db().completed().unwrap_or_default();
        for row in rows {
            let Some(file) = row.file_path.filter(|p| self.is_there(p)) else { continue };
            mine |= row.mine;
            others_bytes += if row.mine { 0 } else { row.size_bytes };
            // (A public folder can also hold what is not the app's: only its videos count.)
            if own.rel_of(&file).is_none() {
                downloads_bytes += row.size_bytes;
            }
            if library.as_ref().is_some_and(|l| l.rel_of(&file).is_none()) {
                let known = places.iter().position(|(p, _)| p.rel_of(&file).is_some());
                let known = known.or_else(|| {
                    let (place, _) = self.place_of(&file)?;
                    let same = same(&place);
                    places.push((place, same));
                    Some(places.len() - 1)
                });
                if let Some(i) = known {
                    elsewhere += 1;
                    if own.rel_of(&file).is_none() && !places[i].1 {
                        other_drive += row.size_bytes;
                    }
                }
            }
        }
        // One bar cannot show two drives. (Less than a hundredth would not be seen in it.)
        if other_drive.max(0) as u64 > total / 100 {
            total = 0;
        }
        // What is not a video (posters, notes) is this profile's, unless it has nothing here.
        others_bytes = if others_bytes > 0 && !mine { downloads_bytes } else { others_bytes.min(downloads_bytes) };
        StorageStats {
            downloads_bytes: downloads_bytes - others_bytes,
            others_bytes,
            free_bytes: free.min(i64::MAX as u64) as i64,
            total_bytes: total.min(i64::MAX as u64) as i64,
            downloads_dir: self.library_root.lock().unwrap_or_else(|e| e.into_inner()).clone(),
            elsewhere,
            moving: self.is_moving(),
        }
    }

    /// Remembers this profile's position in a downloaded video (called on every progress report,
    /// also offline). Reports for videos it has not downloaded are ignored. Emits
    /// OfflineLibraryChanged when the Downloads tab would show something else: the position on
    /// start/pause/stop/end, and "watched" as soon as it is reached.
    pub fn record_progress(&self, report: &ProgressReport) {
        let ended = report.event == PlaybackEvent::Ended;
        let near_end = report.duration_ms > 0 && report.position_ms as f64 >= report.duration_ms as f64 * 0.9;
        // Played to the end: the next play starts from the beginning.
        let position = if ended { 0 } else { report.position_ms.max(0) };
        let watched = (ended || near_end).then_some(true);
        let before = match self.db().find(&report.meta_id, &report.video_id) {
            Ok(Some(row)) if row.mine && row.state == db::RowState::Completed => row,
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

    /// This profile's saved position in a downloaded video, if any.
    pub fn resume_position(&self, meta_id: &str, video_id: &str) -> Option<i64> {
        let row = self.db().find(meta_id, video_id).ok()??;
        (row.mine && row.state == db::RowState::Completed).then_some(row.position_ms)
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
            Ok(Some(row)) if row.mine => subs::read(&self.subs_dir(&row.id)).tracks(&self.subs_dir(&row.id)),
            _ => Vec::new(),
        }
    }

    /// The path in one of the `saved_subtitles`. None: it is a link.
    pub fn saved_subtitle(&self, url: &str) -> Option<PathBuf> {
        let path = PathBuf::from(url);
        let inside = path.starts_with(self.ctx.data_dir.join("subs")) && !path.components().any(|c| c == std::path::Component::ParentDir);
        inside.then_some(path)
    }

    /// A title has no downloads left (queued or finished): its poster and empty folders go.
    pub(crate) fn cleanup_title(&self, meta: &MetaSnapshot) {
        if self.db().for_meta(&meta.meta_id).map(|r| r.is_empty()).unwrap_or(false) {
            let dir = paths::rel_title_dir(meta);
            for place in self.places().into_iter().filter(|p| matches!(p, Place::Plain(_))) {
                self.leave_title_dir(&place, &dir, &meta.meta_id, None);
            }
            let _ = std::fs::remove_file(self.poster_file(&meta.meta_id));
        }
    }

    /// A video of the title went from its folder `dir` (`video_id`; None: the title is not
    /// downloaded at all). What is the app's own there goes with the last one; files of the
    /// user's stay, and with them the folder.
    fn leave_title_dir(&self, place: &Place, dir: &str, meta_id: &str, video_id: Option<&str>) {
        if dir.is_empty() || !dir.contains('/') {
            return; // never the library folder itself, or Shows and Movies
        }
        // (Not readable now: nothing is known of it, so nothing is removed.)
        let Some(items) = place.list(dir) else { return };
        for i in items.iter().filter(|i| i.is_dir) {
            place.remove_if_empty(&place::join(dir, &i.name));
        }
        let Some(items) = place.list(dir) else { return };
        let infos: Vec<(String, Option<Vec<u8>>)> = items
            .iter()
            .filter(|i| !i.is_dir && info::is_info(&i.name))
            .map(|i| place::join(dir, &i.name))
            .map(|rel| { let bytes = place.read(&rel, info::MAX_BYTES).filter(|b| info::is_ours(b)); (rel, bytes) })
            .collect();
        // (What the info file says of a video that was removed outside the app does not count.)
        let mut videos_left = false;
        let others = infos.iter().any(|(_, bytes)| bytes.is_none()) || items.iter().any(|i| i.is_dir || !(info::is_info(&i.name) || i.name == "poster.jpg"));
        if others {
            for (rel, bytes) in &infos {
                // Not readable: another installation's, for what is left here.
                let Some(bytes) = bytes else {
                    videos_left = true;
                    continue;
                };
                match info::without_video(bytes, meta_id, video_id) {
                    Some(rest) => {
                        videos_left = true;
                        if rest != *bytes {
                            place.write(rel, &rest);
                        }
                    }
                    None => _ = place.remove(rel),
                }
            }
        } else {
            for (rel, _) in &infos {
                place.remove(rel);
            }
        }
        if !videos_left {
            // (It can be the user's. The one of an older version is only here, next to what the app wrote.)
            let poster = place::join(dir, "poster.jpg");
            let own = match std::fs::read(self.poster_file(meta_id)) {
                Ok(p) => place.read(&poster, MAX_POSTER_BYTES) == Some(p),
                Err(_) => !others && !infos.is_empty(),
            };
            if own {
                place.remove(&poster);
            }
            place.remove_if_empty(dir);
        }
    }

    fn delete_rows(&self, rows: Vec<Row>, who: &str) -> CoreResult<()> {
        if rows.is_empty() {
            return Ok(());
        }
        let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
        let mut first_err = None;
        for row in &rows {
            // (It can have been moved since `rows` was read.)
            let row = match self.db().get(&row.id) {
                Ok(row) => row.filter(|r| r.state == db::RowState::Completed),
                Err(e) => {
                    first_err.get_or_insert(e);
                    continue;
                }
            };
            let Some(row) = row else { continue };
            let left = self.db().leave(&row.id, who);
            match left {
                Ok(Some(0)) => {} // nobody else has it
                Ok(_) => continue,
                Err(e) => {
                    first_err.get_or_insert(e);
                    continue;
                }
            }
            // (Nothing outside the app's folders is ever deleted.)
            let at = row.file_path.as_deref().and_then(|f| self.place_of(f));
            if let Some((place, rel)) = &at {
                if !place.remove(rel) {
                    // Keep the row: the file is still there.
                    first_err.get_or_insert(CoreError::storage(format!("cannot delete {}", row.meta.name)));
                    continue;
                }
                self.present().remove(&place.address(rel));
            }
            let _ = std::fs::remove_file(self.thumb_path(&row.id));
            self.remove_subtitles(&row.id);
            if let Err(e) = self.db().delete(&row.id) {
                first_err.get_or_insert(e);
                continue;
            }
            // Empty folders: the season, then (when the title has nothing left) poster + title.
            if let Some((place, rel)) = &at {
                let dir = title_dir_of(rel, &row.meta);
                self.leave_title_dir(place, dir, &row.meta.meta_id, Some(&row.meta.video_id));
            }
            if self.db().for_meta(&row.meta.meta_id).map(|r| r.is_empty()).unwrap_or(false) {
                let _ = std::fs::remove_file(self.poster_file(&row.meta.meta_id));
            }
        }
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }

    // ---- the folders ------------------------------------------------------------------------

    fn present(&self) -> MutexGuard<'_, HashSet<String>> {
        self.present.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Whether a finished download's file is there now.
    pub(crate) fn is_there(&self, address: &str) -> bool {
        if place::is_picked(address) {
            self.present().contains(address)
        } else {
            Path::new(address).is_file()
        }
    }

    /// The title's poster, for the app itself: in its private folder, so it can be shown without
    /// asking for the library's.
    pub(crate) fn poster_file(&self, meta_id: &str) -> PathBuf {
        use sha2::{Digest, Sha256};
        self.ctx.data_dir.join("posters").join(format!("{}.jpg", hex::encode(&Sha256::digest(meta_id.as_bytes())[..12])))
    }

    fn library_place(&self) -> Option<Place> {
        let root = self.library_root.lock().unwrap_or_else(|e| e.into_inner()).clone();
        Place::of(&root, self.folders.as_ref())
    }

    /// Every folder that can hold finished downloads: the library first, the app's own last.
    fn places(&self) -> Vec<Place> {
        let roots = self.known_roots.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let known = roots.iter().filter_map(|root| Place::of(root, self.folders.as_ref()));
        let own = Place::Plain(self.ctx.downloads_dir.clone());
        let mut places: Vec<Place> = Vec::new();
        for place in self.library_place().into_iter().chain(known).chain([own]) {
            if !places.iter().any(|p| p.same_as(&place)) {
                places.push(place);
            }
        }
        places
    }

    fn place_of(&self, address: &str) -> Option<(Place, String)> {
        self.places().into_iter().find_map(|p| p.rel_of(address).map(|rel| (p, rel)))
    }

    /// Finished downloads go to this folder from now on (a plain path or a picked folder), and
    /// those that are in it are in the library. The ones elsewhere stay where they are
    /// (`move_all`). Blocking.
    pub fn set_library(&self, root: String) {
        self.stop_moving(); // (into the folder of before)
        let old = std::mem::replace(&mut *self.library_root.lock().unwrap_or_else(|e| e.into_inner()), root);
        self.known_roots.lock().unwrap_or_else(|e| e.into_inner()).push(old);
        self.refresh_now();
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
    }

    /// Looks what is in the folders now: files can be moved, renamed and removed outside the app.
    /// Blocking.
    pub fn refresh(&self) {
        if self.refresh_now() {
            self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        }
    }

    /// True if the library is another one than before.
    fn refresh_now(&self) -> bool {
        let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
        let there = |rows: &[Row]| -> HashSet<(String, String)> {
            rows.iter().filter(|r| r.mine).filter_map(|r| Some((r.id.clone(), r.file_path.clone().filter(|p| self.is_there(p))?))).collect()
        };
        let rows = self.db().completed().unwrap_or_default();
        // (What the app is told of is this profile's. A file that was deleted a moment ago is only
        // missing in what it was told.)
        let shown = self.shown.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let before = shown.unwrap_or_else(|| there(&rows));
        let mut changed = false;
        let mut present = HashSet::new();
        let mut known = HashSet::new();
        let looked: Vec<(Place, Vec<info::Found>)> = self.places().into_iter().map(|p| { let found = info::scan(&p); (p, found) }).collect();
        for (place, found) in &looked {
            present.extend(found.iter().map(|f| place.address(&f.file)).filter(|a| place::is_picked(a)));
        }
        self.find_unlisted(&rows, &mut present);
        *self.present() = present;
        for (place, found) in looked {
            for f in found {
                let address = place.address(&f.file);
                known.insert(address.clone());
                match self.take_in(&place, &f, &address) {
                    Ok(taken) => changed |= taken,
                    Err(e) => log::warn!("offline library: {e}"),
                }
            }
        }
        let rows = self.db().completed().unwrap_or_default();
        // Finished by an older version, which left nothing by which they could be found again; or
        // what was written down is not readable any more.
        for row in &rows {
            if row.file_path.as_deref().is_some_and(|p| !known.contains(p) && self.is_there(p)) {
                self.note(row);
            }
        }
        changed || before != there(&rows)
    }

    /// Videos in picked folders that are where they were, though their title's folder does not
    /// say so (its info file was damaged, or could not be written).
    fn find_unlisted(&self, rows: &[Row], present: &mut HashSet<String>) {
        let mut lists: std::collections::HashMap<String, Option<Vec<info::Item>>> = Default::default();
        for row in rows {
            let Some(address) = row.file_path.as_deref().filter(|p| place::is_picked(p) && !present.contains(*p)) else { continue };
            let Some((place, rel)) = self.place_of(address) else { continue };
            // (The card is out: not asked for every folder on it.)
            if lists.entry(place.address("")).or_insert_with(|| place.list("")).is_none() {
                continue;
            }
            let (dir, name) = place::split(&rel);
            let items = lists.entry(place.address(dir)).or_insert_with(|| place.list(dir));
            if items.as_ref().is_some_and(|l| l.iter().any(|i| !i.is_dir && i.name == name && i.size as i64 == row.size_bytes)) {
                present.insert(address.to_owned());
            }
        }
    }

    /// A video that was found in a folder: its row points at it. One that nobody has is this
    /// profile's. True if that is news.
    fn take_in(&self, place: &Place, f: &info::Found, address: &str) -> CoreResult<bool> {
        let row = self.db().find(&f.meta.meta_id, &f.meta.video_id)?;
        let size = f.size.min(i64::MAX as u64) as i64;
        match row {
            Some(row) if row.state != db::RowState::Completed => return Ok(false), // it is being downloaded again
            Some(row) if row.file_path.as_deref().is_some_and(|p| self.is_there(p)) => {
                // The library folder can be one that is known already, picked by the user now: the
                // same file has another address there.
                let same = |(old, rel): (Place, String)| !old.same_as(place) && rel == f.file && row.size_bytes == size;
                if !self.library_place().is_some_and(|l| l.same_as(place)) || !row.file_path.as_deref().and_then(|p| self.place_of(p)).is_some_and(same) {
                    return Ok(false);
                }
                self.db().set_file(&row.id, address, size)?
            }
            Some(row) => self.db().set_file(&row.id, address, size)?,
            None => self.db().insert_completed(&crate::downloads::new_id(&f.meta), &f.meta, address, size, f.completed_at)?,
        }
        let poster = self.poster_file(&f.meta.meta_id);
        if !poster.exists() {
            let there = place::join(title_dir_of(&f.file, &f.meta), "poster.jpg");
            if let Some(bytes) = place.read(&there, MAX_POSTER_BYTES) {
                let _ = std::fs::create_dir_all(poster.parent().unwrap_or(&self.ctx.data_dir));
                let _ = std::fs::write(&poster, bytes);
            }
        }
        Ok(true)
    }

    /// Writes down in the title's folder what the row's file is.
    fn note(&self, row: &Row) {
        let Some((place, rel)) = row.file_path.as_deref().and_then(|p| self.place_of(p)) else { return };
        let dir = title_dir_of(&rel, &row.meta);
        let Some(file) = rel.strip_prefix(dir).map(|f| f.trim_start_matches('/')).filter(|_| !dir.is_empty()) else { return };
        for name in info::names() {
            let at = place::join(dir, &name);
            let now = place.read(&at, info::MAX_BYTES);
            // There, but not readable now: it may name other videos, so it is not replaced.
            if now.is_none() && place.has_file(&at) != Some(false) {
                continue;
            }
            let Some(bytes) = info::with_video(now.as_deref(), file, row.size_bytes.max(0) as u64, row.completed_at, &row.meta) else { continue };
            if place.write(&at, &bytes) {
                break;
            }
        }
        self.poster_beside(row.file_path.as_deref().unwrap_or_default(), &row.meta);
    }

    /// The title's poster goes into its folder, next to the video at `address`.
    pub(crate) fn poster_beside(&self, address: &str, meta: &MetaSnapshot) {
        let Some((place, rel)) = self.place_of(address).filter(|_| self.is_there(address)) else { return };
        let poster = place::join(title_dir_of(&rel, meta), "poster.jpg");
        if place.has_file(&poster) == Some(false) {
            if let Ok(bytes) = std::fs::read(self.poster_file(&meta.meta_id)) {
                place.write(&poster, &bytes);
            }
        }
    }

    /// The finished file at `from` goes into the library; into the app's own folder when that
    /// one cannot take it (the card is out, no space). `record(address, size)`: Ok(false) = the
    /// download is gone from the queue. Whatever fails, `from` is there as before, or removed
    /// when the download was cancelled. Blocking.
    pub(crate) fn put_finished(
        &self,
        from: &Path,
        meta: &MetaSnapshot,
        ext: &str,
        record: impl FnOnce(&str, u64) -> Result<bool, String>,
    ) -> Result<String, String> {
        let from_text = from.to_string_lossy().into_owned();
        let size = std::fs::metadata(from).map_err(|e| format!("The downloaded file is missing: {e}"))?.len();
        let rel = paths::rel_target(meta, ext);
        let mut places = self.library_place().into_iter().collect::<Vec<_>>();
        places.push(Place::Plain(self.ctx.downloads_dir.clone()));
        places.dedup_by(|a, b| a.same_as(b));
        let mut failed = String::new();
        let mut put = None;
        // (A copy reads and writes for minutes: not beside a film.)
        let copies = self.ctx.playing() == Playing::Nothing;
        for place in places {
            let note = self.new_note();
            match place.put(&from_text, size, &rel, self.folders.as_ref(), copies, &|n| self.write_note(&note, n)) {
                Ok(done) => {
                    put = Some((place, done, note));
                    break;
                }
                Err(e) => failed = e,
            }
            self.settle(&note);
            if failed == COPY_LATER {
                break;
            }
        }
        let Some((place, put, note)) = put else { return Err(failed) };
        // (Not while it is copied: that can take minutes.)
        let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
        if place::is_picked(&put.address) {
            self.present().insert(put.address.clone());
        }
        let undo = |back: bool| {
            if put.moved && back {
                self.go_back(&from_text, &put.address, &note);
            } else {
                place.remove(&put.rel);
            }
            self.present().remove(&put.address);
            self.settle(&note);
        };
        match record(&put.address, put.size) {
            Ok(true) => {
                let _ = std::fs::remove_file(&note); // it is a video of the library now
                if !put.moved {
                    let _ = std::fs::remove_file(from);
                }
                let row = self.db().find(&meta.meta_id, &meta.video_id);
                if let Ok(Some(row)) = row {
                    self.note(&row);
                }
                Ok(put.address)
            }
            Ok(false) => {
                undo(false);
                Err("The download was cancelled".to_string())
            }
            Err(e) => {
                undo(true);
                Err(e)
            }
        }
    }

    /// A finished file goes again (the download was cancelled while it was put there).
    pub(crate) fn take_back(&self, address: &str, meta: &MetaSnapshot) {
        let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((place, rel)) = self.place_of(address) {
            place.remove(&rel);
            self.present().remove(address);
            self.leave_title_dir(&place, title_dir_of(&rel, meta), &meta.meta_id, Some(&meta.video_id));
        }
    }

    /// A copy that is being made, or a rename, is written down (`Note`, as JSON) until its video is
    /// recorded: if the app ended in between, nobody would know of the file.
    fn new_note(&self) -> PathBuf {
        static NUMBER: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
        self.copies_dir().join(format!("{}-{}-{}.json", db::now_secs(), std::process::id(), NUMBER.fetch_add(1, SeqCst)))
    }

    fn copies_dir(&self) -> PathBuf {
        self.ctx.data_dir.join("copies")
    }

    fn write_note(&self, at: &Path, note: Note) {
        let _ = std::fs::create_dir_all(self.copies_dir());
        // (In one step: cut off in the middle, the copy it tells of would stay for good.)
        let (at_text, tmp) = (at.to_string_lossy(), at.with_extension("tmp"));
        let written = serde_json::to_vec(&note).map_err(std::io::Error::from).and_then(|b| place::write_whole(&tmp.to_string_lossy(), &at_text, &b));
        if let Err(e) = written {
            log::warn!("offline library: {}", e.kind());
            let _ = std::fs::remove_file(at);
        }
    }

    /// A file that was renamed and could not be recorded is the only one there is: it goes back now,
    /// also when nothing can be written down (the disk is full). Else (it is locked) `settle` does it.
    fn go_back(&self, from: &str, to: &str, note: &Path) {
        if fastdl::platform::rename_new(to.as_ref(), from.as_ref()).is_err() && !note.exists() {
            self.write_note(note, Note { renamed: Some((from.to_owned(), to.to_owned())), ..Note::default() });
        }
    }

    /// The drive or card this file is on is not there now: nothing is known of the file.
    pub(crate) fn is_away(&self, address: &str) -> bool {
        self.place_of(address).is_some_and(|(place, _)| match &place {
            Place::Plain(root) => !root.is_dir(),
            _ => place.list("").is_none(),
        })
    }

    /// It is over: what was made or renamed and is no video of the library goes, or goes back.
    /// Where that cannot be done now (the card is out) it is tried again at the next start.
    fn settle(&self, at: &Path) {
        if self.undo_rename(at) {
            return;
        }
        let Ok(bytes) = std::fs::read(at) else { return };
        let made = serde_json::from_slice::<Note>(&bytes).unwrap_or_default().made;
        let Ok(rows) = self.db().completed() else { return };
        let gone = |address: &String| {
            if rows.iter().any(|r| r.file_path.as_ref() == Some(address)) {
                return true;
            }
            let Some((place, rel)) = self.place_of(address) else { return true };
            !self.is_away(address) && place.space().1 > 0 && place.remove(&rel)
        };
        if made.iter().filter(|a| !gone(a)).count() == 0 {
            let _ = std::fs::remove_file(at);
        }
    }

    /// `settle` for a rename. True: it was one.
    fn undo_rename(&self, at: &Path) -> bool {
        let note = std::fs::read(at).ok().and_then(|b| serde_json::from_slice::<Note>(&b).ok());
        let Some((from, to)) = note.and_then(|n| n.renamed) else { return false };
        let Ok(rows) = self.db().completed() else { return true };
        let recorded = rows.iter().any(|r| r.file_path.as_ref() == Some(&to));
        let back = || {
            let _ = Path::new(&from).parent().map(std::fs::create_dir_all);
            fastdl::platform::rename_new(Path::new(&to), Path::new(&from)).is_ok()
        };
        let lost = || !Path::new(&to).exists() && !self.is_away(&to);
        if recorded || Path::new(&from).exists() || lost() || back() {
            let _ = std::fs::remove_file(at);
        }
        true
    }

    pub fn is_moving(&self) -> bool {
        self.moving.load(SeqCst)
    }

    pub fn stop_moving(&self) {
        self.stop_moving.store(true, SeqCst);
    }

    /// Moves every finished download that is elsewhere into the library folder, one after the
    /// other (OfflineLibraryChanged after each). What was not moved stays as it is and plays.
    /// The number of videos moved. Blocking, and long where they have to be copied.
    pub fn move_all(&self) -> CoreResult<i32> {
        while self.moving.swap(true, SeqCst) {
            if !self.stop_moving.load(SeqCst) {
                return Ok(0);
            }
            // The one before was told to stop (another folder was chosen), and is at its last file.
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
        self.stop_moving.store(false, SeqCst);
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        let result = self.move_each();
        self.moving.store(false, SeqCst);
        self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        result
    }

    fn move_each(&self) -> CoreResult<i32> {
        let library = self.library_place().ok_or_else(|| CoreError::storage("The download folder cannot be used"))?;
        let mut moved = 0;
        // (A statement of its own: the loop must not hold the database.)
        let ids: Vec<String> = self.db().completed()?.into_iter().map(|r| r.id).collect();
        for id in ids {
            // (Not beside a film: most of them have to be copied.)
            while self.ctx.playing() != Playing::Nothing && !self.stop_moving.load(SeqCst) {
                std::thread::sleep(std::time::Duration::from_millis(500));
            }
            if self.stop_moving.load(SeqCst) {
                break;
            }
            // (Deleted, or moved by the user, since the list was made.)
            let Some(row) = self.db().get(&id)?.filter(|r| r.state == db::RowState::Completed) else { continue };
            let Some(from) = row.file_path.clone().filter(|p| self.is_there(p)) else { continue };
            let Some((old, old_rel)) = self.place_of(&from).filter(|(p, _)| !p.same_as(&library)) else { continue };
            let ext = paths::pick_extension(place::split(&old_rel).1, None);
            // (One for each file: what cannot be settled now is still known at the next start.)
            let note = self.new_note();
            let put = library.put(&from, row.size_bytes.max(0) as u64, &paths::rel_target(&row.meta, &ext), self.folders.as_ref(), true, &|n| self.write_note(&note, n));
            let put = put.map_err(|e| { self.settle(&note); CoreError::storage(e) })?;
            let _files = self.files.lock().unwrap_or_else(|e| e.into_inner());
            // Deleted while it was copied: the copy goes too.
            let still = self.db().get(&id)?.is_some_and(|r| r.file_path.as_deref() == Some(from.as_str()));
            let saved = if still { self.db().set_file(&id, &put.address, row.size_bytes) } else { Ok(()) };
            if !still || saved.is_err() {
                if put.moved && still {
                    self.go_back(&from, &put.address, &note);
                } else {
                    library.remove(&put.rel);
                }
                self.settle(&note);
                saved?;
                continue;
            }
            let _ = std::fs::remove_file(&note); // it is a video of the library now
            if place::is_picked(&put.address) {
                self.present().insert(put.address.clone());
            }
            let now = self.db().get(&id);
            if let Ok(Some(row)) = now {
                self.keep_poster(&old, &old_rel, &row.meta);
                self.note(&row);
            }
            if !put.moved && !old.remove(&old_rel) {
                // Again at the next start.
                self.write_note(&self.new_note(), Note { made: vec![from.clone()], ..Note::default() });
            }
            self.present().remove(&from);
            self.leave_title_dir(&old, title_dir_of(&old_rel, &row.meta), &row.meta.meta_id, Some(&row.meta.video_id));
            moved += 1;
            drop(_files);
            self.ctx.emit(CoreEvent::OfflineLibraryChanged);
        }
        Ok(moved)
    }

    /// The poster of an older version is only in the title's folder.
    fn keep_poster(&self, place: &Place, rel: &str, meta: &MetaSnapshot) {
        let own = self.poster_file(&meta.meta_id);
        if own.exists() {
            return;
        }
        if let Some(bytes) = place.read(&place::join(title_dir_of(rel, meta), "poster.jpg"), MAX_POSTER_BYTES) {
            let _ = std::fs::create_dir_all(own.parent().unwrap_or(&self.ctx.data_dir));
            let _ = std::fs::write(&own, bytes);
        }
    }
}

const MAX_POSTER_BYTES: usize = 20 * 1024 * 1024;

/// The title's folder of a video in the library: the one above its season, if it has one.
fn title_dir_of<'a>(rel: &'a str, meta: &MetaSnapshot) -> &'a str {
    let dir = place::split(rel).0;
    if paths::is_episode(meta) { place::split(dir).0 } else { dir }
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
                // (Of the file itself: a folder's entry on Windows says 0 while the file is still written.)
                if let Ok(md) = std::fs::symlink_metadata(e.path()) {
                    total += fastdl::platform::allocated(&e.path(), &md).min(md.len());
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
