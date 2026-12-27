//! Watched marks for many episodes at once: a season, or all up to one. As stremio-core's
//! `MarkSeasonAsWatched`, for a list the app chooses.

use stremio_core::types::resource::Video as CoreVideo;

use super::*;

/// Marks the episodes `video_ids` of `meta` in its library item. Watched ones take "resume"
/// along: if the episode in progress is one of them, the series goes on with the next episode.
fn mark(item: &mut CoreLibraryItem, meta: &MetaItem, video_ids: &[String], watched: bool, now: chrono::DateTime<chrono::Utc>) -> bool {
    // In the order of the list: stremio-core takes the date of the last one.
    let video_ids: std::collections::HashSet<&String> = video_ids.iter().collect();
    let videos: Vec<&CoreVideo> = map::sorted_videos(meta).into_iter().filter(|v| video_ids.contains(&v.id)).collect();
    if videos.is_empty() {
        return false;
    }
    let before = item.state.watched_bitfield(&meta.videos);
    let after = item.mark_videos_as_watched::<AppEnv>(&before, videos, watched);
    if watched {
        item.state.times_watched = item.state.times_watched.max(1);
        let current = meta.videos.iter().find(|v| item.state.video_id.as_ref() == Some(&v.id) && video_ids.contains(&v.id));
        if let Some(season) = current.and_then(|v| v.series_info.as_ref()).map(|info| info.season) {
            item.reconcile_series_resume_after_watched_change(season, &after, meta, &now);
        }
    } else if !meta.videos.iter().any(|v| after.get_video(&v.id)) {
        // Nothing of the series is watched any more.
        item.state.times_watched = 0;
        item.state.flagged_watched = 0;
    }
    true
}

impl Stremio {
    /// Marks several episodes of a series as watched or not. Emits LibraryChanged.
    pub async fn mark_videos_watched(&self, meta_id: String, video_ids: Vec<String>, watched: bool) -> CoreResult<()> {
        let uid = self.uid();
        let existing = self.library_item(&meta_id);
        let meta = match &existing {
            Some(item) => self.meta_item(&item.r#type, &meta_id).await?,
            None => self.metas.any(&meta_id).ok_or_else(|| CoreError::not_found("Open the title's page first"))?.meta,
        };
        // Read again: the request for the details takes time.
        let mut item = self.library_item(&meta_id).unwrap_or_else(|| CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>)));
        if !mark(&mut item, &meta, &video_ids, watched, AppEnv::now()) {
            return Err(CoreError::not_found("These episodes are not in the title's list"));
        }
        self.save_library_item(&uid, item)?;
        self.ctx.emit(CoreEvent::LibraryChanged);
        Ok(())
    }
}

#[cfg(test)]
mod unit {
    use super::*;

    fn series() -> MetaItem {
        let video = |s: u32, e: u32, released: &str| {
            serde_json::json!({"id": format!("tt1:{s}:{e}"), "title": "", "season": s, "episode": e, "released": released})
        };
        let videos = [
            video(1, 1, "2020-01-01T00:00:00Z"),
            video(1, 2, "2020-01-08T00:00:00Z"),
            video(2, 1, "2021-01-01T00:00:00Z"),
            video(2, 2, "2021-01-08T00:00:00Z"),
            video(2, 3, "2999-01-01T00:00:00Z"),
        ];
        serde_json::from_value(serde_json::json!({"id": "tt1", "type": "series", "name": "A", "videos": videos})).unwrap()
    }

    fn ids(list: &[&str]) -> Vec<String> {
        list.iter().map(|id| format!("tt1:{id}")).collect()
    }

    fn watched(item: &CoreLibraryItem, meta: &MetaItem) -> Vec<String> {
        let marks = item.state.watched_bitfield(&meta.videos);
        map::sorted_videos(meta).into_iter().filter(|v| marks.get_video(&v.id)).map(|v| v.id[4..].to_owned()).collect()
    }

    #[test]
    fn all_up_to_an_episode_takes_resume_along() {
        let (meta, now) = (series(), chrono::Utc::now());
        let mut item = CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>));
        item.state.video_id = Some("tt1:1:2".to_owned());
        (item.state.time_offset, item.state.duration) = (600_000, 1_200_000);
        assert!(mark(&mut item, &meta, &ids(&["1:1", "1:2", "2:1"]), true, now));
        assert_eq!(watched(&item, &meta), ["1:1", "1:2", "2:1"]);
        assert_eq!(item.state.times_watched, 1);
        // Half of 1:2 was seen: it is settled, and 2:2 is next.
        assert_eq!((item.state.video_id.as_deref(), item.state.time_offset), (Some("tt1:2:2"), 1));
        // The one that is not out yet is nothing to go on with.
        assert!(mark(&mut item, &meta, &ids(&["2:2"]), true, now));
        assert_eq!(item.state.time_offset, 0);
    }

    #[test]
    fn an_episode_in_progress_that_is_not_marked_stays() {
        let (meta, now) = (series(), chrono::Utc::now());
        let mut item = CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>));
        item.state.video_id = Some("tt1:2:1".to_owned());
        item.state.time_offset = 600_000;
        assert!(mark(&mut item, &meta, &ids(&["1:1", "1:2"]), true, now));
        assert_eq!((item.state.video_id.as_deref(), item.state.time_offset), (Some("tt1:2:1"), 600_000));
    }

    #[test]
    fn a_season_is_unmarked() {
        let (meta, now) = (series(), chrono::Utc::now());
        let mut item = CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>));
        assert!(mark(&mut item, &meta, &ids(&["1:1", "1:2", "2:1"]), true, now));
        assert!(mark(&mut item, &meta, &ids(&["1:1", "1:2"]), false, now));
        assert_eq!((watched(&item, &meta), item.state.times_watched), (vec!["2:1".to_owned()], 1));
        assert!(mark(&mut item, &meta, &ids(&["2:1"]), false, now));
        assert_eq!((watched(&item, &meta).len(), item.state.times_watched), (0, 0));
        assert!(!mark(&mut item, &meta, &ids(&["9:9"]), true, now));
    }
}
