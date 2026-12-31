//! Subtitles for a download: those that came with its stream, then the subtitle addons', kept next to it
//! (`crate::offline::subs`), so that the video has them with no connection.

use super::{stored, Downloads};
use crate::offline::subs::{self, Index, SavedFile};
use crate::subtitle_text;
use crate::types::*;

/// Files of each language that are kept: addons do not say which one fits the release, so there
/// is another one to pick when the first is out of step with the picture.
const MAX_FILES: usize = 3;
/// Links tried for each (some are dead).
const MAX_TRIES: usize = 8;

impl Downloads {
    /// `Bridge.save_subtitles`.
    pub async fn save_subtitles(&self, download_id: &str, languages: &str) -> CoreResult<i32> {
        self.save_subtitles_with(download_id, languages, None).await
    }

    /// `finished`: the stream a finished download had (its row has it no more).
    async fn save_subtitles_with(&self, download_id: &str, languages: &str, finished: Option<StreamItem>) -> CoreResult<i32> {
        let language = subs::languages(languages).join(",");
        if language.is_empty() {
            return Err(CoreError::invalid("No subtitle language"));
        }
        let gone = || CoreError::not_found("This download is not there any more");
        let row = self.offline.db().get(download_id)?.ok_or_else(gone)?;
        let dir = self.offline.subs_dir(&row.id);
        let gate = || self.subs_gate.lock().unwrap_or_else(|e| e.into_inner());
        let storage = |e: std::io::Error| CoreError::storage(format!("cannot save the subtitles: {e}"));
        let missing = {
            let _gate = gate();
            let there = subs::read(&dir);
            if there.language == language {
                there.missing(&dir)
            } else {
                // Noted first: if the addons cannot be asked now, the end of the download tries again.
                subs::write(&dir, &Index { language: language.clone(), files: Vec::new() }).map_err(storage)?;
                subs::languages(&language)
            }
        };
        let mut found = Vec::new();
        if !missing.is_empty() && self.ctx.is_online() {
            let stream = stored::from_json(&row.stream_json).or(finished);
            let offered = self.refetch.subtitles(&row.meta.kind, &row.meta.video_id, stream.as_ref()).await;
            let own = stream.map(|s| s.subtitles).unwrap_or_default();
            for wanted in &missing {
                found.extend(self.fetch_subtitles(wanted, &own, &offered).await);
            }
        }
        let _gate = gate();
        let now = self.offline.db().get(download_id)?;
        // Removed while its subtitles were on their way: they go too.
        let Some(now) = now else {
            self.offline.remove_subtitles(download_id);
            return Err(gone());
        };
        // Other languages were asked for meanwhile, or another stream took its place: these do not
        // replace what was saved since, and those of the old stream do not fit any more.
        let mut index = subs::read(&dir);
        let late = now.stream_key != row.stream_key && (!index.files.is_empty() || found.iter().any(|(f, _)| f.of_stream));
        if late || index.language != language {
            return Ok(index.files.len() as i32);
        }
        // (The same was asked for twice at a time: what the other one has brought is not missing any more.)
        let missing = index.missing(&dir);
        found.retain(|(f, _)| missing.iter().any(|wanted| subs::closeness(&f.lang, wanted).is_some()));
        if !found.is_empty() {
            index.files.retain(|f| dir.join(&f.file).is_file());
            let used = index.files.iter().filter_map(|f| f.file.split('.').next()?.parse::<usize>().ok()).max();
            for (place, (mut file, text)) in (used.map_or(0, |n| n + 1)..).zip(found) {
                file.file = format!("{place}.{}", file.file);
                std::fs::write(dir.join(&file.file), text).map_err(storage)?;
                index.files.push(file);
            }
            subs::write(&dir, &index).map_err(storage)?;
        }
        Ok(index.files.len() as i32)
    }

    /// The best files in one language: those of the stream first, and of either those that are in the very language before
    /// those in another kind of it. Their names are only their endings yet.
    async fn fetch_subtitles(&self, wanted: &str, own: &[SubtitleTrack], offered: &[SubtitleTrack]) -> Vec<(SavedFile, String)> {
        let mut out = Vec::new();
        for (tracks, of_stream) in [(own, true), (offered, false)] {
            let mut tracks: Vec<_> = tracks.iter().filter_map(|t| Some((subs::closeness(&t.lang, wanted)?, t))).collect();
            tracks.sort_by_key(|(closeness, _)| *closeness);
            for (_, track) in tracks.into_iter().take(MAX_TRIES) {
                if out.len() >= MAX_FILES {
                    return out;
                }
                let Ok(text) = subtitle_text::fetch(&self.ctx.http, &track.url, &track.lang).await else { continue };
                let Some(ending) = subs::extension(text.as_bytes()) else { continue };
                let (lang, label, addon_name) = (track.lang.clone(), track.label.clone(), track.addon_name.clone());
                out.push((SavedFile { file: ending.into(), lang, label, addon_name, of_stream }, text));
            }
        }
        out
    }

    /// The download is finished: the subtitles that were asked for and are not there yet.
    /// `stream`: the one it was loaded from.
    pub(super) async fn save_missing_subtitles(&self, download_id: &str, stream: Option<StreamItem>) {
        let dir = self.offline.subs_dir(download_id);
        let index = subs::read(&dir);
        if index.missing(&dir).is_empty() {
            return;
        }
        if let Err(e) = self.save_subtitles_with(download_id, &index.language, stream).await {
            log::warn!("saving the subtitles of a download failed: {e}");
        }
    }
}
