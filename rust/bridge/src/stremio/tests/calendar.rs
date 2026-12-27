//! New and coming episodes (`stremio/calendar.rs`), against an addon served by the test itself.

use chrono::{DateTime, Duration as Days, Utc};
use stremio_core::types::addon::DescriptorFlags;

use super::super::calendar::*;
use super::addons::Site;
use super::*;

fn in_days(days: i64) -> DateTime<Utc> {
    Utc::now() + Days::days(days)
}

/// An addon with Cinemeta's two catalogs for series.
fn series_addon(site: &Site, id: &str) -> Descriptor {
    let manifest = format!(
        r#"{{"id":"{id}","name":"{id}","version":"1.0.0","types":["series"],"resources":["catalog"],"idPrefixes":["cal"],"catalogs":[
            {{"type":"series","id":"last-videos","extra":[{{"name":"lastVideosIds","isRequired":true,"optionsLimit":100}}]}},
            {{"type":"series","id":"calendar-videos","extra":[{{"name":"calendarVideosIds","isRequired":true,"optionsLimit":100}}]}}
        ]}}"#
    );
    let url = Url::parse(&site.put(&format!("/{id}/manifest.json"), manifest.clone())).unwrap();
    Descriptor { manifest: serde_json::from_str(&manifest).unwrap(), transport_url: url, flags: DescriptorFlags::default() }
}

/// A series with one season: episode n came out (or will) on `days[n - 1]`.
fn series(id: &str, days: &[i64]) -> String {
    let videos: Vec<String> = days
        .iter()
        .enumerate()
        .map(|(i, d)| {
            let (n, at) = (i + 1, map::iso(&in_days(*d)));
            format!(r#"{{"id":"{id}:1:{n}","title":"Part {n} &amp; more","season":1,"episode":{n},"released":"{at}","overview":"long"}}"#)
        })
        .collect();
    format!(r#"{{"id":"{id}","type":"series","name":"Addon's name","videos":[{}]}}"#, videos.join(","))
}

fn detailed(titles: &[String]) -> String {
    format!(r#"{{"metasDetailed":[{}]}}"#, titles.join(","))
}

fn item(id: &str, kind: &str, watched_days_ago: i64) -> CoreLibraryItem {
    serde_json::from_value(serde_json::json!({
        "_id": id, "name": format!("Library {id}"), "type": kind, "removed": false, "temp": false,
        "_ctime": in_days(-400), "_mtime": in_days(-watched_days_ago),
        "state": { "lastWatched": in_days(-watched_days_ago), "timeWatched": 0, "timeOffset": 0, "overallTimeWatched": 0,
            "timesWatched": 0, "flaggedWatched": 0, "duration": 0, "video_id": null, "watched": null, "noNotif": false }
    }))
    .unwrap()
}

fn library(items: Vec<CoreLibraryItem>) -> LibraryBucket {
    LibraryBucket::new(None, items)
}

#[test]
fn only_titles_with_episodes_are_asked_for() {
    let mut removed = item("cal3", "series", 1);
    removed.removed = true;
    let mut played = item("cal4", "series", 1);
    (played.removed, played.temp) = (true, true);
    let live = item("cal6", "tv", 1);
    let library = library(vec![item("cal1", "series", 9), item("cal2", "series", 2), removed, played, item("cal5", "movie", 1), live]);
    let pair = |id: &str| (id.to_owned(), "series".to_owned());
    assert_eq!(calendar_titles(&library), [pair("cal2"), pair("cal1")]);
}

#[test]
fn the_calendar_has_the_episodes_around_today_with_their_marks() {
    stremio(); // the Env (fetch) is set up with it
    let site = Site::new();
    let (first, second) = (series_addon(&site, "one"), series_addon(&site, "two"));
    let path = "catalog/series/calendar-videos/calendarVideosIds=cala%2Ccalb.json";
    // The first addon knows one title only; the second one's answer for it is not used.
    site.put(&format!("/one/{path}"), detailed(&[series("cala", &[-200, -40, -6, 1, 700]), series("other", &[0])]));
    site.put(&format!("/two/{path}"), detailed(&[series("cala", &[0, 0]), series("calb", &[-6, 8])]));
    let titles = vec![("calb".to_owned(), "series".to_owned()), ("cala".to_owned(), "series".to_owned())];
    let found = runtime().block_on(ask_calendar(&[first.clone(), second], titles.clone())).unwrap();
    assert_eq!(found.iter().map(|m| m.preview.id.as_str()).collect::<Vec<_>>(), ["cala", "calb"]);

    let mut a = item("cala", "series", 30);
    let bitfield = a.state.watched_bitfield(&found[0].videos);
    a.mark_video_as_watched::<AppEnv>(&bitfield, &found[0].videos[2], true);
    let library = library(vec![a, item("calb", "series", 30)]);
    let episodes = calendar_episodes(&found, &library, Utc::now());
    let short: Vec<(&str, bool)> = episodes.iter().map(|e| (e.video_id.as_str(), e.watched)).collect();
    assert_eq!(short, [("cala:1:3", true), ("calb:1:1", false), ("cala:1:4", false), ("calb:1:2", false)]);
    let third = &episodes[0];
    assert_eq!((third.name.as_str(), third.title.as_str()), ("Library cala", "Part 3 & more"));
    assert_eq!((third.season, third.episode, third.kind.as_str()), (Some(1), Some(3), "series"));

    // Taken out of the library: gone, also from the saved answer.
    assert!(calendar_episodes(&found, &LibraryBucket::new(None, vec![]), Utc::now()).is_empty());

    // One addon down is no error, all of them is; no addon with a calendar is an empty one.
    site.pages_remove(&format!("/one/{path}"));
    let missing = runtime().block_on(ask_calendar(&[first.clone()], titles.clone()));
    assert!(missing.is_err());
    assert!(runtime().block_on(ask_calendar(&[], titles)).unwrap().is_empty());
}

#[test]
fn new_episodes_are_marked_until_the_title_is_looked_at() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let addon = series_addon(&site, "news");
    let path = "/news/catalog/series/last-videos/lastVideosIds=calnew.json";
    site.put(path, detailed(&[series("calnew", &[-60, -3, -1, 5])]));

    let before = s.installed();
    let mut with = before.clone();
    with.insert(0, addon);
    assert!(s.core.restore_addons(&before, with.clone()));
    s.core.edit(
        |model| {
            model.notifications.last_updated = None;
            // The only series: other tests' titles would change the address that is asked.
            for other in model.library.items.values_mut() {
                other.state.no_notif = true;
            }
            let title = item("calnew", "series", 20);
            model.library.items.insert(title.id.clone(), title);
            true
        },
        Internal::LibraryChanged(false),
    );
    let of = |items: Vec<LibraryItem>| items.into_iter().find(|i| i.id == "calnew");
    assert_eq!(of(s.library()).unwrap().new_episodes, 0);
    assert!(of(s.continue_watching()).is_none(), "nothing of it is in progress");

    s.look_for_new_episodes();
    wait_until("the new episodes", Duration::from_secs(10), || of(s.library()).unwrap().new_episodes == 2);
    // Two came out since it was watched; the one to come does not count. As in Stremio the
    // title is in continue watching for them.
    assert_eq!(of(s.continue_watching()).unwrap().new_episodes, 2);
    let file = data_root().join("files");
    assert!(file.exists());

    s.seen_new_episodes("calnew");
    assert_eq!(of(s.library()).unwrap().new_episodes, 0);
    assert!(of(s.continue_watching()).is_none());
    assert!(!s.core.model().notifications.items.contains_key("calnew"));

    assert!(s.core.restore_addons(&with, before));
    s.core.edit(
        |model| {
            for other in model.library.items.values_mut() {
                other.state.no_notif = false;
            }
            model.library.items.remove("calnew").is_some()
        },
        Internal::LibraryChanged(false),
    );
}

#[test]
#[ignore = "network: public Cinemeta"]
fn the_official_addons_have_a_calendar() {
    let addons: Vec<Descriptor> = stremio().installed();
    // The Simpsons, Grey's Anatomy.
    let titles = ["tt0096697", "tt0413573"].map(|id| (id.to_owned(), "series".to_owned())).to_vec();
    let found = runtime().block_on(ask_calendar(&addons, titles)).unwrap();
    assert!(!found.is_empty());
    for meta in &found {
        let dates: Vec<_> = meta.videos.iter().filter_map(|v| v.released).collect();
        println!("{}: {} episodes, {:?} to {:?}", meta.preview.id, meta.videos.len(), dates.iter().min(), dates.iter().max());
        assert!(!dates.is_empty());
    }
}
