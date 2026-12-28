//! Details of titles (`stremio/metas.rs`): an addon that answers with another title than the one it
//! was asked for.

use super::addons::Site;
use super::*;

fn series(id: &str, episodes: &[&str], stream: bool) -> serde_json::Value {
    let videos: Vec<_> = episodes
        .iter()
        .enumerate()
        .map(|(i, video)| {
            let mut video = serde_json::json!({ "id": video, "title": "", "season": 1, "episode": i + 1, "released": "2020-01-01T00:00:00.000Z" });
            if stream {
                video["streams"] = serde_json::json!([{ "url": "https://example.com/own.mp4" }]);
            }
            video
        })
        .collect();
    serde_json::json!({ "id": id, "type": "series", "name": "A series", "videos": videos })
}

fn parsed(id: &str, episodes: &[&str]) -> MetaItem {
    serde_json::from_value(series(id, episodes, false)).unwrap()
}

#[test]
fn only_what_was_asked_for_counts_as_a_titles_details() {
    let addon = |host: &str| Url::parse(&format!("https://{host}/manifest.json")).unwrap();
    let episodes = |meta: &MetaItem| meta.videos.iter().map(|v| v.id.clone()).collect::<Vec<_>>();
    let metas = Metas::default();

    // Asked for one title, the addon names another: found under both, but not as the other's own.
    metas.keep("mine:1", parsed("tt9", &["fake"]), addon("a.example"));
    assert_eq!(episodes(&metas.asked("mine:1").unwrap()), ["fake"]);
    assert!(metas.asked("tt9").is_none());
    let any = metas.any("tt9").unwrap();
    assert_eq!((episodes(&any.meta), any.addon), (vec!["fake".to_owned()], addon("a.example")));

    // The real one takes its place, and stays when that addon answers with it once more.
    metas.keep("tt9", parsed("tt9", &["one", "two"]), addon("b.example"));
    metas.keep("mine:1", parsed("tt9", &["fake"]), addon("a.example"));
    assert_eq!(episodes(&metas.asked("tt9").unwrap()), ["one", "two"]);
    assert_eq!(metas.any("tt9").unwrap().addon, addon("b.example"));
}

#[test]
fn the_open_title_stays_however_many_others_are_looked_at() {
    let addon = Url::parse("https://a.example/manifest.json").unwrap();
    let metas = Metas::default();
    metas.keep("mine:0", parsed("tt0", &["first"]), addon.clone());
    metas.opened("mine:0");
    metas.keep("used", parsed("used", &[]), addon.clone());
    for i in 0..100 {
        metas.keep(&format!("a{i}"), parsed(&format!("a{i}"), &[]), addon.clone());
        assert!(metas.any("used").is_some());
    }
    // Under the id it was opened with, and under its own.
    assert!(metas.asked("mine:0").is_some() && metas.any("tt0").is_some());
    // The oldest are gone, one for each new one.
    let there = (0..100).filter(|i| metas.asked(&format!("a{i}")).is_some()).collect::<Vec<_>>();
    assert_eq!(there, (39..100).collect::<Vec<_>>());

    // Another one is opened: it goes as the others do.
    metas.opened("a99");
    for i in 0..100 {
        metas.keep_saved(&format!("b{i}"), parsed(&format!("b{i}"), &[]), addon.clone());
    }
    assert!(metas.any("mine:0").is_none() && metas.any("tt0").is_none() && metas.asked("a99").is_some());
}

/// An addon's page for one title says it is a series of the user's library, with a list of episodes
/// of its own. What is marked as watched is decided by the list of the series itself.
#[test]
fn another_titles_page_does_not_change_which_episodes_are_watched() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    // This machine under a name that is not taken for the Stremio desktop app's own addon.
    let this_machine = "localhost.";
    let put = |path: &str, body: String| site.put(path, body).replace("127.0.0.1", this_machine);
    let manifest = |id: &str| {
        serde_json::json!({ "id": id, "name": id, "version": "1.0.0", "types": ["series"], "catalogs": [],
            "resources": [{ "name": "meta", "types": ["series"], "idPrefixes": ["zz_"] }] })
        .to_string()
    };
    let silent = put("/silent/manifest.json", manifest("silent"));
    let talks = put("/talks/manifest.json", manifest("talks"));
    let real = ["zz_real:1:1", "zz_real:1:2", "zz_real:1:3"];
    site.put("/talks/meta/series/zz_other.json", serde_json::json!({ "meta": series("zz_real", &[real[2], real[1], real[0]], true) }).to_string());
    site.put("/talks/meta/series/zz_real.json", serde_json::json!({ "meta": series("zz_real", &real, false) }).to_string());
    for url in [&silent, &talks] {
        runtime().block_on(s.install_addon(url.clone())).expect("install");
    }

    // In the library through playing it, before its details are known.
    runtime().block_on(s.report_progress(report("zz_real", real[0], 60_000, PlaybackEvent::Paused))).unwrap();
    let page = runtime().block_on(s.meta("series".to_owned(), "zz_other".to_owned())).expect("the other page");
    assert_eq!((page.id.as_str(), page.videos[0].id.as_str()), ("zz_real", real[2]));

    // The streams of that page are by the addon that answered, not by the first one asked.
    let own = s.own_streams(&s.askable(), "series", "zz_real", real[1]).expect("streams of the page");
    assert_eq!((own.addon_name.as_str(), own.addon_url.as_str(), own.streams.len()), ("talks", talks.as_str(), 1));

    runtime().block_on(s.mark_watched("zz_real".to_owned(), real[1].to_owned(), true)).expect("mark");
    runtime().block_on(s.mark_videos_watched("zz_real".to_owned(), vec![real[2].to_owned()], true)).expect("mark another");
    let page = runtime().block_on(s.meta("series".to_owned(), "zz_real".to_owned())).expect("its own page");
    assert_eq!(page.videos.iter().map(|v| (v.id.as_str(), v.watched)).collect::<Vec<_>>(), [(real[0], false), (real[1], true), (real[2], true)]);

    // The next start: the page opens with what was saved of it, marks included.
    let saved = |id: &str| runtime().block_on(s.saved_meta("series".to_owned(), id.to_owned()));
    let kept = (0..100).find_map(|_| {
        std::thread::sleep(Duration::from_millis(20));
        let uid = s.uid();
        saved_titles::read(&s.ctx, uid, "series", "zz_real")
    });
    let kept = kept.expect("the saved details");
    assert_eq!((kept.addon.as_str(), kept.meta.videos.len()), (talks.as_str(), 3));
    assert_eq!(&kept.meta, &*s.metas.asked("zz_real").unwrap());
    s.metas.clear();
    let first = saved("zz_real").expect("the saved page");
    assert_eq!((&first.videos, &first.name), (&page.videos, &page.name));
    assert!(s.metas.asked("zz_real").is_none(), "saved details are no answer");
    assert!(saved("zz_never").is_none());
    runtime().block_on(s.meta("series".to_owned(), "zz_real".to_owned())).unwrap();

    // The addons are down: the page is still there.
    site.pages_remove("/talks/meta/series/zz_real.json");
    assert_eq!(runtime().block_on(s.meta("series".to_owned(), "zz_real".to_owned())).unwrap().videos.len(), 3);
    for url in [silent, talks] {
        runtime().block_on(s.remove_addon(url)).expect("remove");
    }
    assert!(saved("zz_real").is_none(), "its addon is gone");
    saved_titles::forget(&s.ctx);
}

/// An addon's answer is read up to a size, and what is wrong with one is said without its text.
#[test]
fn an_addons_answer_has_a_largest_size() {
    stremio();
    let site = Site::new();
    let base = Url::parse(&site.put("/manifest.json", "")).unwrap();
    let path = |id: &str| ResourcePath::without_extra(META_RESOURCE_NAME, "series", id);
    let long = |megabytes: usize| {
        let mut meta = series("zz_long", &[], false);
        meta["description"] = "x".repeat(megabytes << 20).into();
        serde_json::json!({ "meta": meta }).to_string()
    };
    site.put("/meta/series/zz_large.json", long(15));
    site.put("/meta/series/zz_too_large.json", long(16));
    assert!(runtime().block_on(resource(&base, &path("zz_large"), META_TIMEOUT)).is_ok());
    let error = runtime().block_on(resource(&base, &path("zz_too_large"), META_TIMEOUT)).unwrap_err();
    assert!(error.contains("too large"), "{error}");
}
