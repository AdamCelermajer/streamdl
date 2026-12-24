//! Subtitles for a download: fetched from the subtitle addons and kept next to it
//! (`crate::offline::subs`), so that the video has them with no connection.

use std::time::Duration;

use super::Downloads;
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
        let language = language.trim().to_lowercase();
        if language.is_empty() {
            return Err(CoreError::invalid("No subtitle language"));
        }
        let gone = || CoreError::not_found("This download is not there any more");
        let row = self.offline.db().get(download_id)?.ok_or_else(gone)?;
        let dir = self.offline.subs_dir(&row.id);
        let there = subs::read(&dir);
        if there.language == language && !there.tracks(&dir).is_empty() {
            return Ok(there.files.len() as i32);
        }
        // Noted first: if the addons cannot be asked now, the end of the download tries again.
        let mut index = Index { language, files: Vec::new() };
        let storage = |e: std::io::Error| CoreError::storage(format!("cannot save the subtitles: {e}"));
        subs::write(&dir, &index).map_err(storage)?;
        if self.ctx.is_online() {
            let offered = self.refetch.subtitles(&row.meta.kind, &row.meta.video_id).await;
            let wanted = offered.into_iter().filter(|t| subs::is_language(&t.lang, &index.language));
            for track in wanted.take(MAX_TRIES) {
                if index.files.len() >= MAX_FILES {
                    break;
                }
                let Some(bytes) = self.fetch_subtitle(&track.url).await else { continue };
                let Some(extension) = subs::extension(&bytes) else { continue };
                let file = format!("{}.{extension}", index.files.len());
                std::fs::write(dir.join(&file), &bytes).map_err(storage)?;
                index.files.push(SavedFile { file, lang: track.lang, label: track.label, addon_name: track.addon_name });
            }
            if !index.files.is_empty() {
                subs::write(&dir, &index).map_err(storage)?;
            }
        }
        // Removed while its subtitles were on their way: they go too.
        if self.offline.db().get(download_id)?.is_none() {
            self.offline.remove_subtitles(download_id);
            return Err(gone());
        }
        Ok(index.files.len() as i32)
    }

    /// The download is finished: the subtitles that were asked for and are not there yet.
    pub(super) async fn save_missing_subtitles(&self, download_id: &str) {
        let index = subs::read(&self.offline.subs_dir(download_id));
        if index.language.is_empty() || !index.files.is_empty() {
            return;
        }
        if let Err(e) = self.save_subtitles(download_id, &index.language).await {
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
