//! New and coming episodes of the library's series: Stremio's calendar (the addon catalogs that
//! take `calendarVideosIds`) and Stremio's notifications (those that take `lastVideosIds`),
//! planned, asked and stored the way stremio-core does it, so that both agree with the user's
//! other Stremio apps.

use std::collections::HashSet;

use chrono::{DateTime, Duration as Days, Utc};
use stremio_core::constants::{CALENDAR_IDS_EXTRA_PROP, CALENDAR_ITEMS_COUNT};
use stremio_core::types::addon::ExtraType;
use stremio_core::types::resource::Video as CoreVideo;

use super::*;

/// What the addons answered last (sealed, like the home rows).
const CALENDAR_KEY: &str = "calendar_episodes";
/// `calendar(false)` does not ask again before this.
const CALENDAR_FRESH_SECS: i64 = 3 * 3600;
const CALENDAR_PAST_DAYS: i64 = 31;
const CALENDAR_AHEAD_DAYS: i64 = 365;

#[derive(Default, serde::Serialize, serde::Deserialize)]
pub(super) struct SavedCalendar {
    /// The account it was loaded for.
    uid: Option<String>,
    /// When (Unix seconds).
    at: i64,
    /// The titles it was asked for: another title in the library makes it out of date.
    asked: Vec<String>,
    /// Each title with its episodes, without the texts that are not shown.
    titles: Vec<MetaItem>,
}

/// The library's titles that have episodes, as stremio-core asks for them: (id, type), the one
/// changed last first (an addon may take only the first hundred).
pub(super) fn calendar_titles(library: &LibraryBucket) -> Vec<(String, String)> {
    let mut items: Vec<&CoreLibraryItem> =
        library.items.values().filter(|i| !i.removed && !i.temp && !i.is_live() && i.r#type != "movie" && i.r#type != "other").collect();
    items.sort_by(|a, b| b.mtime.cmp(&a.mtime).then_with(|| a.id.cmp(&b.id)));
    items.into_iter().map(|i| (i.id.clone(), i.r#type.clone())).collect()
}

/// The episodes the addons have of `titles`. Err only when every addon that was asked failed.
/// Each title comes from the first addon, in addon order, that knows episodes of it.
pub(super) async fn ask_calendar(addons: &[Descriptor], titles: Vec<(String, String)>) -> Result<Vec<MetaItem>, String> {
    let wanted: HashSet<String> = titles.iter().map(|(id, _)| id.clone()).collect();
    let plan = AggrRequest::CatalogsFiltered(vec![ExtraType::Ids {
        extra_name: CALENDAR_IDS_EXTRA_PROP.name.to_owned(),
        id_types: titles,
        limit: Some(CALENDAR_ITEMS_COUNT),
    }]);
    let asks = plan.plan(addons).into_iter().map(|(_, r)| async move { resource(&r.base, &r.path, CATALOG_TIMEOUT).await });
    let answers = answered_within(asks, CATALOG_TIMEOUT).await;
    let mut found: Vec<MetaItem> = Vec::new();
    let (mut answered, mut reason) = (answers.is_empty(), None);
    for answer in answers {
        let metas = match answer {
            Some(Ok(ResourceResponse::MetasDetailed { metas_detailed })) => metas_detailed,
            Some(Ok(_)) => Vec::new(),
            Some(Err(why)) => {
                reason = Some(why);
                continue;
            }
            None => continue,
        };
        answered = true;
        for mut meta in metas {
            if meta.videos.is_empty() || !wanted.contains(&meta.preview.id) || found.iter().any(|f| f.preview.id == meta.preview.id) {
                continue;
            }
            for video in &mut meta.videos {
                video.overview = None;
                video.streams = Vec::new();
                video.trailer_streams = Vec::new();
            }
            found.push(meta);
        }
    }
    match answered {
        true => Ok(found),
        false => Err(reason.unwrap_or_else(|| "the addons did not answer in time".to_owned())),
    }
}

/// The episodes of `titles` around `now`, oldest first; only of titles that are (still) in the
/// library, with the library's own name, picture and watched marks.
pub(super) fn calendar_episodes(titles: &[MetaItem], library: &LibraryBucket, now: DateTime<Utc>) -> Vec<CalendarEpisode> {
    let (from, to) = (now - Days::days(CALENDAR_PAST_DAYS), now + Days::days(CALENDAR_AHEAD_DAYS));
    let mut out: Vec<(DateTime<Utc>, CalendarEpisode)> = Vec::new();
    for meta in titles {
        let Some(item) = library.items.get(&meta.preview.id).filter(|i| !i.removed && !i.temp) else { continue };
        let watched = item.state.watched_bitfield(&meta.videos);
        let shown = |v: &&CoreVideo| v.released.is_some_and(|at| at >= from && at <= to);
        out.extend(meta.videos.iter().filter(shown).filter_map(|v| {
            let released = v.released?;
            Some((released, CalendarEpisode {
                meta_id: item.id.clone(),
                kind: item.r#type.clone(),
                name: map::unescape(&item.name),
                poster: item.poster.as_ref().or(meta.preview.poster.as_ref()).map(|u| u.to_string()),
                poster_shape: map::poster_shape(&item.poster_shape),
                video_id: v.id.clone(),
                title: map::unescape(&v.title),
                season: v.series_info.as_ref().map(|s| s.season as i32),
                episode: v.series_info.as_ref().map(|s| s.episode as i32),
                released: map::iso(&released),
                thumbnail: v.thumbnail.clone(),
                watched: watched.get_video(&v.id),
            }))
        }));
    }
    out.sort_by(|(a, x), (b, y)| {
        a.cmp(b).then_with(|| x.name.cmp(&y.name)).then_with(|| (x.season, x.episode, &x.video_id).cmp(&(y.season, y.episode, &y.video_id)))
    });
    out.into_iter().map(|(_, e)| e).collect()
}

/// How many episodes of a library title came out since it was watched or looked at last, by
/// stremio-core's notifications (their own rule is applied again: a title may have been watched
/// since they were pulled).
pub(super) fn new_episodes(model: &CoreCtx, item: &CoreLibraryItem) -> i32 {
    let Some(news) = model.notifications.items.get(&item.id).filter(|_| item.should_pull_notifications()) else { return 0 };
    let since = item.state.last_watched;
    news.values().filter(|n| since.is_none_or(|at| at < n.video_released)).count() as i32
}

/// When the newest of a title's new episodes came out: its place in continue watching.
pub(super) fn newest_episode_at(model: &CoreCtx, item: &CoreLibraryItem) -> Option<DateTime<Utc>> {
    if new_episodes(model, item) == 0 {
        return None;
    }
    model.notifications.items.get(&item.id)?.values().map(|n| n.video_released).max()
}

/// `map::library_item` plus what only the whole model knows.
pub(super) fn library_item(model: &CoreCtx, item: &CoreLibraryItem) -> LibraryItem {
    LibraryItem { new_episodes: new_episodes(model, item), ..map::library_item(item) }
}

async fn saved_file() -> Option<SavedCalendar> {
    AppEnv::get_storage::<SavedCalendar>(CALENDAR_KEY).await.unwrap_or_else(|e| {
        log::warn!("stremio storage: cannot read {CALENDAR_KEY}: {}", e.message());
        None
    })
}

/// The account was logged out: its series are nobody else's business.
pub(super) async fn forget() {
    if let Err(e) = AppEnv::set_storage::<SavedCalendar>(CALENDAR_KEY, None).await {
        log::warn!("stremio storage: the saved calendar was not removed: {}", e.message());
    }
}

impl Stremio {
    fn episodes_of(&self, titles: &[MetaItem]) -> Vec<CalendarEpisode> {
        calendar_episodes(titles, &self.core.model().library, AppEnv::now())
    }

    /// The calendar as it was loaded last, for this account. No network.
    pub async fn saved_calendar(&self) -> Vec<CalendarEpisode> {
        match saved_file().await.filter(|s| s.uid == self.uid()) {
            Some(saved) => self.episodes_of(&saved.titles),
            None => Vec::new(),
        }
    }

    /// The episodes of the library's series from a month ago to a year ahead, oldest first. The
    /// addons are asked when the last answer is older than three hours, when the library has
    /// other titles now, or with `refresh`. When they cannot be asked: what they said last.
    pub async fn calendar(&self, refresh: bool) -> CoreResult<Vec<CalendarEpisode>> {
        let uid = self.uid();
        let titles = calendar_titles(&self.core.model().library);
        if titles.is_empty() {
            return Ok(Vec::new());
        }
        let mut asked: Vec<String> = titles.iter().map(|(id, _)| id.clone()).collect();
        asked.sort();
        let at = crate::offline::db::now_secs();
        let saved = saved_file().await.filter(|s| s.uid == uid);
        if let Some(saved) = saved.as_ref().filter(|s| !refresh && s.asked == asked && (0..CALENDAR_FRESH_SECS).contains(&(at - s.at))) {
            return Ok(self.episodes_of(&saved.titles));
        }
        if refresh {
            env::forget_answers();
        }
        match ask_calendar(&self.askable(), titles).await {
            Ok(titles) => {
                let episodes = self.episodes_of(&titles);
                // Not for another account (a login meanwhile).
                if self.uid() == uid {
                    if let Err(e) = AppEnv::set_storage(CALENDAR_KEY, Some(&SavedCalendar { uid, at, asked, titles })).await {
                        log::warn!("stremio storage: the calendar was not saved: {}", e.message());
                    }
                }
                Ok(episodes)
            }
            Err(reason) => match saved {
                Some(saved) => Ok(self.episodes_of(&saved.titles)),
                None => Err(CoreError::network(format!("Cannot load the new episodes: {reason}"))),
            },
        }
    }

    /// Looks for new episodes of the library's series (stremio-core asks the addons at most
    /// every six hours). LibraryChanged is sent when there are other ones than before.
    pub(super) fn look_for_new_episodes(&self) {
        if self.ctx.is_online() {
            self.core.action(ActionCtx::PullNotifications);
        }
    }

    /// The title's page was opened, or it is being watched: its new episodes are not new any
    /// more, here and (through the library item, synced) on the user's other devices. Emits
    /// LibraryChanged if it had any.
    pub fn seen_new_episodes(&self, meta_id: &str) {
        let has = {
            let model = self.core.model();
            model.library.items.get(meta_id).is_some_and(|item| new_episodes(&model, item) > 0)
        };
        if has {
            self.core.action(ActionCtx::DismissNotificationItem(meta_id.to_owned()));
            self.ctx.emit(CoreEvent::LibraryChanged);
        }
    }
}
