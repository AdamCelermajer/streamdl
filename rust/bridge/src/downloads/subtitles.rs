//! Subtitles for a download: those that came with its stream, then the subtitle addons', kept next to it
//! (`crate::offline::subs`), so that the video has them with no connection.

use std::collections::{HashMap, HashSet, VecDeque};
use std::time::Duration;

use futures::stream::{FuturesUnordered, StreamExt};

use super::{stored, Downloads};
use crate::offline::subs::{self, Index, SavedFile};
use crate::subtitle_text;
use crate::types::*;

/// Files of each language that are kept: addons do not say which one fits the release, so there
/// are others to pick when the first is out of step with the picture.
const MAX_FILES: usize = 10;
/// Links tried for each (some are dead).
const MAX_TRIES: usize = 30;
/// Files that are fetched at a time, and of one server.
const AT_ONCE: usize = 4;
const OF_ONE_SERVER: usize = 2;
/// A server that has failed so often is not asked for more.
const MAX_FAILURES: usize = 2;
/// When each language has a file and nothing more has come for so long, the rest is not waited for.
const PATIENCE: Duration = Duration::from_secs(6);
/// `subtitle_text::fetch` gives up before that.
const NO_HURRY: Duration = Duration::from_secs(60);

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
            found = self.fetch_subtitles(&missing, &own, &offered).await;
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

    /// The files of each language in `missing`. Their names are only their endings yet.
    async fn fetch_subtitles(&self, missing: &[String], own: &[SubtitleTrack], offered: &[SubtitleTrack]) -> Vec<(SavedFile, String)> {
        let mut languages: Vec<Wanted> = missing.iter().map(|wanted| Wanted::new(wanted, own, offered)).collect();
        // The same file can be there twice: under two links, of two addons, or for two kinds of one language.
        let (mut links, mut texts) = (HashSet::new(), HashSet::new());
        let (mut busy, mut failures) = (HashMap::<String, usize>::new(), HashMap::<String, usize>::new());
        let mut flying = FuturesUnordered::new();
        loop {
            while flying.len() < AT_ONCE {
                let free = |server: &str| {
                    if failures.get(server).is_some_and(|n| *n >= MAX_FAILURES) {
                        return None;
                    }
                    Some(busy.get(server).is_none_or(|n| *n < OF_ONE_SERVER))
                };
                let Some((n, next)) = languages.iter_mut().enumerate().find_map(|(n, l)| Some((n, l.next(free)?))) else { break };
                if !links.insert(next.track.url.as_str()) {
                    continue;
                }
                languages[n].on_the_way += 1;
                *busy.entry(next.server.clone()).or_default() += 1;
                flying.push(async move { (n, subtitle_text::fetch(&self.ctx.http, &next.track.url, &next.track.lang).await, next) });
            }
            let waits = languages.iter().any(|l| l.on_the_way > 0 && l.good.is_empty());
            let Ok(answer) = tokio::time::timeout(if waits { NO_HURRY } else { PATIENCE }, flying.next()).await else {
                // These servers are too slow: their places are for others.
                flying.clear();
                for (server, _) in busy.drain().filter(|(_, n)| *n > 0) {
                    failures.insert(server, MAX_FAILURES);
                }
                languages.iter_mut().for_each(|l| l.on_the_way = 0);
                continue;
            };
            let Some((n, text, file)) = answer else { break };
            languages[n].on_the_way -= 1;
            *busy.entry(file.server.clone()).or_default() -= 1;
            match text {
                Ok(text) => {
                    let ending = subs::extension(&text);
                    if let Some(ending) = ending.filter(|_| texts.insert(text.split_whitespace().collect::<String>())) {
                        languages[n].good.push((file, ending, text));
                    }
                }
                Err(subtitle_text::Missing::Server) => *failures.entry(file.server).or_default() += 1,
                Err(subtitle_text::Missing::File) => {}
            }
        }
        languages.into_iter().flat_map(Wanted::files).collect()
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

/// A link that may be fetched. `place`: the best has the smallest.
struct Link<'a> {
    place: usize,
    track: &'a SubtitleTrack,
    of_stream: bool,
    server: String,
}

/// The files of one language.
struct Wanted<'a> {
    left: VecDeque<Link<'a>>,
    on_the_way: usize,
    good: Vec<(Link<'a>, &'static str, String)>,
}

impl<'a> Wanted<'a> {
    /// The stream's own files come first, then one of each addon, a second one of each, and so on. Of either those in the very
    /// language come before those in another kind of it.
    fn new(wanted: &str, own: &'a [SubtitleTrack], offered: &'a [SubtitleTrack]) -> Self {
        let mut order = Vec::new();
        for (tracks, of_stream) in [(own, true), (offered, false)] {
            let mut of_addon = HashMap::new();
            let mut tracks: Vec<_> = tracks
                .iter()
                .filter_map(|t| {
                    let closeness = subs::closeness(&t.lang, wanted)?;
                    let turn: &mut usize = of_addon.entry((&t.addon_name, closeness)).or_default();
                    *turn += 1;
                    Some((closeness, *turn, t))
                })
                .collect();
            tracks.sort_by_key(|(closeness, turn, _)| (*closeness, *turn));
            order.extend(tracks.into_iter().map(|(_, _, track)| (track, of_stream)));
        }
        let link = |(place, (track, of_stream)): (usize, (&'a SubtitleTrack, bool))| Link { place, track, of_stream, server: server_of(&track.url) };
        Self { left: order.into_iter().take(MAX_TRIES).enumerate().map(link).collect(), on_the_way: 0, good: Vec::new() }
    }

    /// The next one that can be fetched now. `free`: whether its server can be asked for one more; None: never again.
    fn next(&mut self, free: impl Fn(&str) -> Option<bool>) -> Option<Link<'a>> {
        self.left.retain(|link| free(&link.server).is_some());
        let at = self.left.iter().position(|link| free(&link.server) == Some(true))?;
        // (Those before it, whose server is busy, keep their places.)
        if self.good.len() + self.on_the_way + at >= MAX_FILES {
            return None;
        }
        self.left.remove(at)
    }

    fn files(mut self) -> Vec<(SavedFile, String)> {
        self.good.sort_by_key(|(link, ..)| link.place);
        let file = |(link, ending, text): (Link, &str, String)| {
            let SubtitleTrack { lang, label, addon_name, .. } = link.track.clone();
            (SavedFile { file: ending.into(), lang, label, addon_name, of_stream: link.of_stream }, text)
        };
        self.good.into_iter().map(file).collect()
    }
}

fn server_of(link: &str) -> String {
    url::Url::parse(link).map(|url| url[..url::Position::BeforePath].to_owned()).unwrap_or_default()
}
