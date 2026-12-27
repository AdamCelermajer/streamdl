//! Subtitles for a download: those that came with its stream, then the subtitle addons', kept next to it
//! (`crate::offline::subs`), so that the video has them with no connection.

use std::time::Duration;

use super::{stored, Downloads};
use crate::offline::subs::{self, Index, SavedFile};
use crate::types::*;

/// Files of the language that are kept: addons do not say which one fits the release, so there
/// is another one to pick when the first is out of step with the picture.
const MAX_FILES: usize = 3;
/// Links tried for them (some are dead).
const MAX_TRIES: usize = 8;
const FILE_TIMEOUT: Duration = Duration::from_secs(20);
/// A subtitle file is some 100 KB.
const FILE_MAX_BYTES: usize = 5 * 1024 * 1024;

impl Downloads {
    /// `Bridge.save_subtitles`.
    pub async fn save_subtitles(&self, download_id: &str, language: &str) -> CoreResult<i32> {
        self.save_subtitles_with(download_id, language, Vec::new()).await
    }

    /// `finished`: the subtitles of the stream a finished download had (its row has the stream no more).
    async fn save_subtitles_with(&self, download_id: &str, language: &str, finished: Vec<SubtitleTrack>) -> CoreResult<i32> {
        let language = language.trim().to_lowercase();
        if language.is_empty() {
            return Err(CoreError::invalid("No subtitle language"));
        }
        let gone = || CoreError::not_found("This download is not there any more");
        let row = self.offline.db().get(download_id)?.ok_or_else(gone)?;
        let dir = self.offline.subs_dir(&row.id);
        let gate = || self.subs_gate.lock().unwrap_or_else(|e| e.into_inner());
        let mut index = Index { language, files: Vec::new() };
        let storage = |e: std::io::Error| CoreError::storage(format!("cannot save the subtitles: {e}"));
        {
            let _gate = gate();
            let there = subs::read(&dir);
            if there.language == index.language && !there.tracks(&dir).is_empty() {
                return Ok(there.files.len() as i32);
            }
            // Noted first: if the addons cannot be asked now, the end of the download tries again.
            subs::write(&dir, &index).map_err(storage)?;
        }
        let mut found = Vec::new();
        if self.ctx.is_online() {
            let own = stored::from_json(&row.stream_json).map_or(finished, |s| s.subtitles);
            let wanted = |t: &SubtitleTrack| subs::is_language(&t.lang, &index.language);
            let mut tracks: Vec<_> = own.into_iter().filter(wanted).take(MAX_TRIES).map(|t| (t, true)).collect();
            let offered = self.refetch.subtitles(&row.meta.kind, &row.meta.video_id).await;
            tracks.extend(offered.into_iter().filter(wanted).take(MAX_TRIES).map(|t| (t, false)));
            for (track, of_stream) in tracks {
                if index.files.len() >= MAX_FILES {
                    break;
                }
                let Some(bytes) = self.fetch_subtitle(&track.url).await else { continue };
                let Some(extension) = subs::extension(&bytes) else { continue };
                let file = format!("{}.{extension}", index.files.len());
                found.push(bytes);
                index.files.push(SavedFile { file, lang: track.lang, label: track.label, addon_name: track.addon_name, of_stream });
            }
        }
        let _gate = gate();
        let now = self.offline.db().get(download_id)?;
        // Removed while its subtitles were on their way: they go too.
        let Some(now) = now else {
            self.offline.remove_subtitles(download_id);
            return Err(gone());
        };
        // Another language was asked for meanwhile, or another stream took its place: these do not
        // replace what was saved since, and those of the old stream do not fit any more.
        let there = subs::read(&dir);
        let late = now.stream_key != row.stream_key && (!there.files.is_empty() || index.files.iter().any(|f| f.of_stream));
        if late || there.language != index.language {
            return Ok(there.files.len() as i32);
        }
        if !index.files.is_empty() {
            for (f, bytes) in index.files.iter().zip(&found) {
                std::fs::write(dir.join(&f.file), bytes).map_err(storage)?;
            }
            subs::write(&dir, &index).map_err(storage)?;
        }
        Ok(index.files.len() as i32)
    }

    /// The download is finished: the subtitles that were asked for and are not there yet.
    /// `of_stream`: those that came with its stream.
    pub(super) async fn save_missing_subtitles(&self, download_id: &str, of_stream: Vec<SubtitleTrack>) {
        let index = subs::read(&self.offline.subs_dir(download_id));
        if index.language.is_empty() || !index.files.is_empty() {
            return;
        }
        if let Err(e) = self.save_subtitles_with(download_id, &index.language, of_stream).await {
            log::warn!("saving the subtitles of a download failed: {e}");
        }
    }

    /// None: it cannot be fetched (the link is never logged: it can carry a token).
    async fn fetch_subtitle(&self, url: &str) -> Option<Vec<u8>> {
        let mut resp = self.ctx.http.get(url).timeout(FILE_TIMEOUT).send().await.ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let mut bytes = Vec::new();
        while let Some(piece) = resp.chunk().await.ok()? {
            if bytes.len() + piece.len() > FILE_MAX_BYTES {
                return None;
            }
            bytes.extend_from_slice(&piece);
        }
        Some(bytes)
    }
}
