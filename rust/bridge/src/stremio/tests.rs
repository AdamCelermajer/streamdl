//! Host-side tests (Windows): `cargo test -p bridge --lib stremio`.
//!
//! The tests that need the network (public Cinemeta and other official Stremio addons, no
//! account) are `#[ignore]`d so that an offline `cargo test` stays green:
//! `cargo test -p bridge --lib stremio -- --include-ignored`.
//!
//! stremio-core's `Env` is process-global, so every test shares one `Stremio` with one data
//! folder (under `rust/target/`, removed at the start of the next run).

use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use super::*;
use crate::ctx::runtime;

mod addons;
mod browser_login;
mod calendar;
mod metas;
mod profiles;
mod waits;

const SERIES: &str = "tt0944947"; // Game of Thrones
const MOVIE: &str = "tt0111161"; // The Shawshank Redemption
/// An official, public, key-less addon that is not installed by default.
const EXTRA_ADDON: &str = "https://caching.stremio.net/publicdomainmovies.now.sh/manifest.json";

static EVENTS: Mutex<Vec<CoreEvent>> = Mutex::new(Vec::new());

/// Held by the tests that load the home board or change the installed addons: they share one
/// `Stremio`, a newer home request ends an older one, and an addon moves the rows' places.
static HOME: Mutex<()> = Mutex::new(());

fn home_lock() -> std::sync::MutexGuard<'static, ()> {
    HOME.lock().unwrap_or_else(|e| e.into_inner())
}

struct Listener;

impl crate::EventListener for Listener {
    fn on_event(&self, event: CoreEvent) {
        EVENTS.lock().unwrap().push(event);
    }
}

fn data_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("..").join("target").join("stremio-test-data")
}

fn stremio() -> &'static Arc<Stremio> {
    static STREMIO: OnceLock<Arc<Stremio>> = OnceLock::new();
    STREMIO.get_or_init(|| {
        let root = data_root();
        let _ = std::fs::remove_dir_all(&root);
        let dir = |name: &str| root.join(name).to_string_lossy().into_owned();
        let config = BridgeConfig {
            data_dir: dir("files"),
            cache_dir: dir("cache"),
            downloads_dir: dir("Downloads"),
            app_version: "0.0.0-test".to_owned(),
            device_name: "test".to_owned(),
            online: true,
            storage_key: Some(vec![5u8; 32]),
            external_transfers: false,
            torrents: None,
            metered: false,
            library_dir: None,
            library_roots: Vec::new(),
        };
        let ctx = Ctx::new(config, Box::new(Listener)).expect("ctx");
        Stremio::new(ctx).expect("stremio")
    })
}

/// What a storage file holds. The file itself must be encrypted: never the JSON.
fn stored_text(file: &std::path::Path) -> Option<String> {
    let bytes = std::fs::read(file).ok()?;
    assert!(crate::ctx::is_sealed(&bytes), "a storage file in plain text");
    String::from_utf8(stremio().ctx.open(&bytes)?).ok()
}

fn wait_until(what: &str, timeout: Duration, mut done: impl FnMut() -> bool) {
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < timeout, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(50));
    }
}

fn stream_events(request_id: i64) -> Vec<CoreEvent> {
    EVENTS
        .lock()
        .unwrap()
        .iter()
        .filter(|e| match e {
            CoreEvent::StreamsStarted { request_id: id, .. }
            | CoreEvent::StreamsLoaded { request_id: id, .. }
            | CoreEvent::StreamsFinished { request_id: id } => *id == request_id,
            _ => false,
        })
        .cloned()
        .collect()
}

fn home_events(request_id: i64) -> Vec<CoreEvent> {
    EVENTS
        .lock()
        .unwrap()
        .iter()
        .filter(|e| match e {
            CoreEvent::HomeRowLoaded { request_id: id, .. } | CoreEvent::HomeFinished { request_id: id, .. } => *id == request_id,
            _ => false,
        })
        .cloned()
        .collect()
}

fn search_events(request_id: i64) -> Vec<CoreEvent> {
    EVENTS
        .lock()
        .unwrap()
        .iter()
        .filter(|e| match e {
            CoreEvent::SearchRowLoaded { request_id: id, .. } | CoreEvent::SearchFinished { request_id: id, .. } => *id == request_id,
            _ => false,
        })
        .cloned()
        .collect()
}

fn report(meta_id: &str, video_id: &str, position_ms: i64, event: PlaybackEvent) -> ProgressReport {
    ProgressReport {
        kind: "series".to_owned(),
        meta_id: meta_id.to_owned(),
        video_id: video_id.to_owned(),
        name: "A test show".to_owned(),
        poster: Some("https://example.com/poster.jpg".to_owned()),
        season: Some(1),
        episode: Some(2),
        position_ms,
        duration_ms: 3_000_000,
        event,
    }
}

// ---- no network ---------------------------------------------------------------------------

#[test]
fn starts_logged_out_with_the_default_addons() {
    let s = stremio();
    assert!(s.user().is_none());
    let addons = s.addons();
    let cinemeta = addons.iter().find(|a| a.id == "com.linvo.cinemeta").expect("Cinemeta is a default addon");
    assert!(cinemeta.transport_url.ends_with("/manifest.json"));
    assert!(cinemeta.resources.iter().any(|r| r == "meta"));
    assert!(cinemeta.resources.iter().any(|r| r == "catalog"));

    let catalogs = s.discover_catalogs();
    assert!(catalogs.iter().any(|c| c.kind == "movie"), "no movie catalog in {catalogs:?}");
    assert!(catalogs.iter().any(|c| c.kind == "series"));
    assert!(catalogs.iter().any(|c| !c.genres.is_empty()), "no catalog with a genre filter");
}

#[test]
fn progress_is_saved_resumed_and_cleared_at_the_end() {
    let s = stremio();
    let (meta_id, video_id) = ("tt_progress_test", "tt_progress_test:1:2");
    assert_eq!(s.resume_position(meta_id, video_id), 0);

    runtime().block_on(s.report_progress(report(meta_id, video_id, 600_000, PlaybackEvent::Paused))).unwrap();
    assert_eq!(s.resume_position(meta_id, video_id), 600_000);
    assert_eq!(s.resume_position(meta_id, "tt_progress_test:1:3"), 0);
    let watching = s.continue_watching();
    let item = watching.iter().find(|i| i.id == meta_id).expect("in continue watching");
    assert_eq!(item.video_id.as_deref(), Some(video_id));
    assert_eq!((item.season, item.episode), (Some(1), Some(2)));
    assert_eq!(item.position_ms, 600_000);
    assert!((item.progress - 0.2).abs() < 0.001);
    assert_eq!(item.name, "A test show");
    // Played, not added: not a library title.
    assert!(!s.library().iter().any(|i| i.id == meta_id));
    assert!(EVENTS.lock().unwrap().iter().any(|e| matches!(e, CoreEvent::LibraryChanged)));

    // stremio-core persists the library through the Env's storage.
    let file = data_root().join("files").join("stremio").join("library_recent.json");
    wait_until("the library file", Duration::from_secs(5), || {
        stored_text(&file).is_some_and(|text| text.contains(meta_id))
    });
    // ... and a restart loads it again.
    let reloaded = runtime().block_on(load_model());
    assert_eq!(reloaded.library.items.get(meta_id).map(|i| i.state.time_offset), Some(600_000));

    runtime().block_on(s.report_progress(report(meta_id, video_id, 2_990_000, PlaybackEvent::Ended))).unwrap();
    assert_eq!(s.resume_position(meta_id, video_id), 0);
    assert!(!s.continue_watching().iter().any(|i| i.id == meta_id));
}

#[test]
fn dismissed_title_leaves_continue_watching_and_keeps_its_marks() {
    let s = stremio();
    let (meta_id, video_id) = ("tt_dismiss_test", "tt_dismiss_test:1:1");
    runtime().block_on(s.report_progress(report(meta_id, video_id, 300_000, PlaybackEvent::Paused))).unwrap();
    assert!(s.continue_watching().iter().any(|i| i.id == meta_id));

    runtime().block_on(s.dismiss_continue_watching(meta_id.to_owned())).unwrap();
    assert!(!s.continue_watching().iter().any(|i| i.id == meta_id));
    assert_eq!(s.resume_position(meta_id, video_id), 0);
    // The item is still there (rewound, not removed): the episode it was on stays its video.
    let model = s.core.model();
    let item = model.library.items.get(meta_id).expect("the item stays");
    assert_eq!(item.state.video_id.as_deref(), Some(video_id));
    assert_eq!(item.state.time_offset, 0);
    drop(model);

    // An id with no library item is not an error.
    runtime().block_on(s.dismiss_continue_watching("tt_never_played".to_owned())).unwrap();
}

#[test]
fn periodic_progress_reports_are_throttled_but_pause_is_not() {
    let s = stremio();
    let (meta_id, video_id) = ("tt_throttle_test", "tt_throttle_test:1:1");
    runtime().block_on(async {
        s.report_progress(report(meta_id, video_id, 10_000, PlaybackEvent::Progress)).await.unwrap();
        s.report_progress(report(meta_id, video_id, 20_000, PlaybackEvent::Progress)).await.unwrap();
    });
    assert_eq!(s.resume_position(meta_id, video_id), 10_000);
    runtime().block_on(s.report_progress(report(meta_id, video_id, 30_000, PlaybackEvent::Paused))).unwrap();
    assert_eq!(s.resume_position(meta_id, video_id), 30_000);
}

#[test]
fn only_the_desktop_apps_own_addons_are_left_out() {
    let left_out = |url: &str| is_desktop_server(&url.parse().unwrap());
    assert!(left_out("http://127.0.0.1:11470/local-addon/manifest.json"));
    assert!(left_out("http://localhost:11470/local-addon/manifest.json"));
    assert!(!left_out("http://127.0.0.1:7117/manifest.json"), "served by another app on this device");
    assert!(!left_out("http://192.168.1.2:11470/manifest.json"), "on another device");
    assert!(!left_out("https://v3-cinemeta.strem.io/manifest.json"));
}

#[test]
fn addon_addresses_are_normalised() {
    let url = |text: &str| addon_url(text).map(|u| u.to_string());
    assert_eq!(url("stremio://example.com/abc/manifest.json").unwrap(), "https://example.com/abc/manifest.json");
    assert_eq!(url(" https://example.com/abc/manifest.json ").unwrap(), "https://example.com/abc/manifest.json");
    assert_eq!(url("example.com/abc").unwrap(), "https://example.com/abc/manifest.json");
    assert_eq!(url("https://example.com/abc/configure").unwrap(), "https://example.com/abc/manifest.json");
    assert_eq!(url("https://example.com").unwrap(), "https://example.com/manifest.json");
    assert!(matches!(url(""), Err(CoreError::InvalidInput { .. })));
    assert!(matches!(url("ftp://example.com/manifest.json"), Err(CoreError::InvalidInput { .. })));
}

#[test]
fn an_expired_stream_is_matched_to_the_fresh_one() {
    let item = |id: &str, source: StreamSource, name: &str, binge: Option<&str>, filename: Option<&str>| StreamItem {
        id: id.to_owned(),
        name: Some(name.to_owned()),
        description: None,
        source,
        filename: filename.map(str::to_owned),
        size_bytes: None,
        headers: HashMap::new(),
        binge_group: binge.map(str::to_owned),
        addon_url: "https://example.com/manifest.json".to_owned(),
        addon_name: "Example".to_owned(),
        kind: "series".to_owned(),
        meta_id: "tt1".to_owned(),
        video_id: "tt1:1:1".to_owned(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    };
    let url = |u: &str| StreamSource::Url { url: u.to_owned() };
    let torrent = |hash: &str, idx: i32| StreamSource::Torrent { info_hash: hash.to_owned(), file_idx: Some(idx), trackers: vec![] };

    // Same binge group + file name wins, whatever the (expired) URL was.
    let old = item("x", url("https://cdn/old"), "1080p", Some("g|1080p"), Some("a.mkv"));
    let fresh = vec![
        item("0", url("https://cdn/n0"), "1080p", Some("g|1080p"), Some("b.mkv")),
        item("1", url("https://cdn/n1"), "1080p", Some("g|1080p"), Some("a.mkv")),
    ];
    assert_eq!(matching_stream(&old, fresh).unwrap().source, url("https://cdn/n1"));

    // Else the same torrent (and file).
    let old = item("x", torrent("aa", 3), "t", None, None);
    let fresh = vec![item("0", torrent("bb", 3), "t2", None, None), item("1", torrent("aa", 1), "t3", None, None), item("2", torrent("aa", 3), "t4", None, None)];
    assert_eq!(matching_stream(&old, fresh).unwrap().id, "2");

    // Else the same texts; nothing alike: no match.
    let old = item("x", url("https://cdn/old"), "720p", None, None);
    let fresh = vec![item("0", url("https://cdn/a"), "1080p", None, None), item("1", url("https://cdn/b"), "720p", None, None)];
    assert_eq!(matching_stream(&old, fresh.clone()).unwrap().id, "1");
    let old = item("x", url("https://cdn/old"), "4k", None, None);
    assert!(matching_stream(&old, fresh).is_none());

    // A torrent of the same name is not the same file on a server, nor the other way round.
    let (link, magnet) = (item("x", url("https://cdn/old"), "1080p", Some("g"), Some("a.mkv")), item("0", torrent("aa", 3), "1080p", Some("g"), Some("a.mkv")));
    assert!(matching_stream(&link, vec![magnet.clone()]).is_none());
    assert!(matching_stream(&magnet, vec![link]).is_none());
}

#[test]
fn every_addon_has_its_turn() {
    assert_eq!(turns(["dead", "dead", "dead", "a", "dead", "b", "a"].into_iter()), [1, 2, 3, 1, 4, 1, 2]);
}

// ---- network: public addons, no account ---------------------------------------------------

#[test]
#[ignore = "network: public Cinemeta"]
fn home_has_rows() {
    let _home = home_lock();
    stremio().request_home(4201);
    wait_until("HomeFinished", CATALOG_TIMEOUT + Duration::from_secs(10), || {
        home_events(4201).iter().any(|e| matches!(e, CoreEvent::HomeFinished { .. }))
    });
    let mut placed: Vec<(i32, CatalogRow)> = Vec::new();
    for event in home_events(4201) {
        match event {
            CoreEvent::HomeRowLoaded { index, row, .. } => placed.push((index, row)),
            CoreEvent::HomeFinished { failed, error, .. } => assert!(failed.is_empty() && error.is_none(), "{failed:?} {error:?}"),
            _ => unreachable!(),
        }
    }
    placed.sort_by_key(|(index, _)| *index);
    // They are saved, in the same places.
    let saved = runtime().block_on(stremio().saved_home());
    assert_eq!(saved.into_iter().map(|r| (r.index, r.row)).collect::<Vec<_>>(), placed);
    stored_text(&data_root().join("files").join("stremio").join("home_rows.json")).expect("the saved home");
    let rows: Vec<CatalogRow> = placed.into_iter().map(|(_, row)| row).collect();
    eprintln!("home: {} rows: {:?}", rows.len(), rows.iter().map(|r| format!("{} ({})", r.title, r.items.len())).collect::<Vec<_>>());
    assert!(!rows.is_empty(), "no home rows");
    for row in &rows {
        assert!(!row.items.is_empty(), "empty row {}", row.title);
        assert!(!row.title.is_empty() && !row.addon_name.is_empty());
        assert!(row.items.iter().all(|i| !i.id.is_empty() && !i.name.is_empty() && i.kind == row.kind));
        assert!(row.discover.is_some());
    }
    let mut ids: Vec<&str> = rows.iter().map(|r| r.id.as_str()).collect();
    ids.sort();
    ids.dedup();
    assert_eq!(ids.len(), rows.len(), "row ids are not unique");
    assert!(rows.iter().any(|r| r.kind == "movie") && rows.iter().any(|r| r.kind == "series"));
    assert!(rows[0].items.iter().any(|i| i.poster.is_some()));
}

#[test]
#[ignore = "network: public Cinemeta"]
fn meta_of_a_series_has_seasons_and_episodes() {
    let meta = runtime().block_on(stremio().meta("series".to_owned(), SERIES.to_owned())).expect("meta");
    assert_eq!(meta.id, SERIES);
    assert_eq!(meta.kind, "series");
    assert_eq!(meta.name, "Game of Thrones");
    assert_eq!(meta.year, Some(2011));
    assert!(meta.default_video_id.is_none());
    assert!(!meta.genres.is_empty(), "no genres");
    assert!(!meta.cast.is_empty(), "no cast");
    assert!(meta.videos.len() >= 73, "only {} videos", meta.videos.len());
    let seasons: std::collections::BTreeSet<i32> = meta.videos.iter().filter_map(|v| v.season).collect();
    assert!((1..=8).all(|s| seasons.contains(&s)), "seasons: {seasons:?}");
    let first = meta.videos.iter().find(|v| v.season == Some(1) && v.episode == Some(1)).expect("S01E01");
    assert_eq!(first.id, "tt0944947:1:1");
    assert!(!first.title.is_empty());
    assert!(first.released.as_deref().is_some_and(|r| r.starts_with("2011-")));
    // Sorted by season then episode, specials last.
    assert_eq!(meta.videos[0].season, Some(1));
    assert_eq!(meta.videos[0].episode, Some(1));
    let regular: Vec<(i32, i32)> =
        meta.videos.iter().filter(|v| v.season != Some(0)).map(|v| (v.season.unwrap(), v.episode.unwrap())).collect();
    assert!(regular.windows(2).all(|w| w[0] <= w[1]), "episodes are not sorted");
    if let Some(first_special) = meta.videos.iter().position(|v| v.season == Some(0)) {
        assert!(meta.videos[first_special..].iter().all(|v| v.season == Some(0)), "specials are not last");
    }
}

#[test]
#[ignore = "network: public Cinemeta"]
fn meta_of_a_movie_has_a_default_video() {
    let meta = runtime().block_on(stremio().meta("movie".to_owned(), MOVIE.to_owned())).expect("meta");
    assert_eq!(meta.name, "The Shawshank Redemption");
    assert_eq!(meta.year, Some(1994));
    assert_eq!(meta.default_video_id.as_deref(), Some(MOVIE));
    assert!(!meta.in_library);
    let missing = runtime().block_on(stremio().meta("movie".to_owned(), "tt0000000999".to_owned()));
    assert!(matches!(missing, Err(CoreError::NotFound { .. }) | Err(CoreError::Network { .. })), "{missing:?}");
}

#[test]
#[ignore = "network: public addons"]
fn streams_request_completes_with_ordered_events() {
    let s = stremio();
    let id = 4201;
    s.request_streams(id, "series".to_owned(), SERIES.to_owned(), format!("{SERIES}:1:1"));
    wait_until("StreamsFinished", STREAM_TIMEOUT + Duration::from_secs(10), || {
        stream_events(id).iter().any(|e| matches!(e, CoreEvent::StreamsFinished { .. }))
    });
    let events = stream_events(id);
    let CoreEvent::StreamsStarted { addon_names, .. } = &events[0] else { panic!("first event: {:?}", events[0]) };
    assert!(matches!(events.last(), Some(CoreEvent::StreamsFinished { .. })));
    // One answer per addon that was asked, nothing after the end.
    let loaded: Vec<&StreamGroup> =
        events.iter().filter_map(|e| if let CoreEvent::StreamsLoaded { group, .. } = e { Some(group) } else { None }).collect();
    eprintln!("streams: asked {addon_names:?}: {:?}", loaded.iter().map(|g| (g.addon_name.as_str(), g.streams.len(), g.error.as_deref())).collect::<Vec<_>>());
    assert_eq!(loaded.len(), addon_names.len(), "asked {addon_names:?}");
    assert_eq!(events.len(), loaded.len() + 2);
    for group in &loaded {
        assert!(addon_names.contains(&group.addon_name));
        for stream in &group.streams {
            assert_eq!(stream.video_id, format!("{SERIES}:1:1"));
            assert_eq!(stream.addon_url, group.addon_url);
            // Torrents are off in the tests: only direct links are usable.
            assert_eq!(stream.playable, matches!(stream.source, StreamSource::Url { .. }));
        }
        let mut ids: Vec<&str> = group.streams.iter().map(|x| x.id.as_str()).collect();
        ids.sort();
        ids.dedup();
        assert_eq!(ids.len(), group.streams.len());
    }
    assert!(s.stream_requests.lock().unwrap().get(&id).is_none(), "the request was not cleaned up");
}

#[test]
#[ignore = "network: public addons"]
fn a_cancelled_streams_request_still_finishes() {
    let s = stremio();
    let id = 4202;
    s.request_streams(id, "movie".to_owned(), MOVIE.to_owned(), MOVIE.to_owned());
    s.cancel_streams(id);
    s.cancel_streams(id); // unknown by now: ignored
    wait_until("StreamsFinished after cancel", Duration::from_secs(5), || {
        stream_events(id).iter().any(|e| matches!(e, CoreEvent::StreamsFinished { .. }))
    });
    std::thread::sleep(Duration::from_millis(300));
    let events = stream_events(id);
    assert!(matches!(events[0], CoreEvent::StreamsStarted { .. }));
    assert!(matches!(events.last(), Some(CoreEvent::StreamsFinished { .. })), "an event came after the end");
}

#[test]
#[ignore = "network: public Cinemeta"]
fn discover_filters_and_pages() {
    let s = stremio();
    let catalogs = s.discover_catalogs();
    let top = catalogs
        .iter()
        .find(|c| c.addon_name == "Cinemeta" && c.kind == "movie" && c.catalog_id == "top")
        .expect("Cinemeta's popular movies");
    assert!(!top.genre_required && top.genres.iter().any(|g| g == "Comedy"));
    let query = |genre: Option<&str>, skip: i32| DiscoverQuery {
        addon_url: top.addon_url.clone(),
        catalog_id: top.catalog_id.clone(),
        kind: top.kind.clone(),
        genre: genre.map(str::to_owned),
        skip,
    };
    let first = runtime().block_on(s.discover(query(None, 0))).expect("page 1");
    assert!(!first.items.is_empty() && first.has_more);
    assert_eq!(first.next_skip, first.items.len() as i32);
    let second = runtime().block_on(s.discover(query(None, first.next_skip))).expect("page 2");
    assert!(!second.items.is_empty());
    assert_ne!(first.items[0].id, second.items[0].id);
    assert_eq!(second.next_skip, first.next_skip + second.items.len() as i32);
    let comedy = runtime().block_on(s.discover(query(Some("Comedy"), 0))).expect("genre page");
    assert!(!comedy.items.is_empty());
    assert_ne!(comedy.items.iter().map(|i| &i.id).collect::<Vec<_>>(), first.items.iter().map(|i| &i.id).collect::<Vec<_>>());

    // A catalog that needs a genre gets the first one when none is given.
    if let Some(needs_genre) = catalogs.iter().find(|c| c.genre_required) {
        let page = runtime()
            .block_on(s.discover(DiscoverQuery {
                addon_url: needs_genre.addon_url.clone(),
                catalog_id: needs_genre.catalog_id.clone(),
                kind: needs_genre.kind.clone(),
                genre: None,
                skip: 0,
            }))
            .expect("genre-required catalog");
        assert!(!page.items.is_empty());
    }
}

/// Runs a search to its end: (time to each row, index, row), SearchFinished's error, total time.
fn run_search(request_id: i64, query: &str) -> (Vec<(Duration, i32, CatalogRow)>, Option<String>, Duration) {
    let start = Instant::now();
    let mut rows = Vec::new();
    stremio().request_search(request_id, query.to_owned());
    let mut seen = 0;
    loop {
        assert!(start.elapsed() < CATALOG_TIMEOUT + Duration::from_secs(10), "no SearchFinished");
        let events = search_events(request_id);
        for event in &events[seen..] {
            match event {
                CoreEvent::SearchRowLoaded { index, row, .. } => rows.push((start.elapsed(), *index, row.clone())),
                CoreEvent::SearchFinished { error, .. } => {
                    let took = start.elapsed();
                    // Nothing after the end.
                    std::thread::sleep(Duration::from_millis(200));
                    assert_eq!(search_events(request_id).len(), events.len(), "an event came after SearchFinished");
                    return (rows, error.clone(), took);
                }
                _ => unreachable!(),
            }
        }
        seen = events.len();
        std::thread::sleep(Duration::from_millis(2));
    }
}

#[test]
#[ignore = "network: public Cinemeta"]
fn search_finds_a_known_show() {
    let (rows, error, _) = run_search(4301, "game of thrones");
    assert_eq!(error, None);
    assert!(rows.iter().any(|(_, _, r)| r.kind == "series" && r.items.iter().any(|i| i.id == SERIES)), "not found in {} rows", rows.len());
    assert!(rows.iter().all(|(_, _, r)| r.discover.is_none() && !r.items.is_empty()));
    let mut indexes: Vec<i32> = rows.iter().map(|(_, i, _)| *i).collect();
    indexes.sort();
    indexes.dedup();
    assert_eq!(indexes.len(), rows.len(), "two rows with one index");
    assert!(stremio().search_requests.lock().unwrap().get(&4301).is_none(), "the request was not cleaned up");

    let (rows, error, took) = run_search(4302, "   ");
    assert!(rows.is_empty() && error.is_none());
    assert!(took < Duration::from_millis(500));
}

/// Time to the first and to the last row of a search with the default addons (the same search
/// catalogs as the test account).
/// `cargo test -p bridge --lib search_timing -- --ignored --nocapture`
#[test]
#[ignore = "network: timing of the public addons"]
fn search_timing() {
    let s = stremio();
    for (i, q) in ["charade", "brazil", "the lighthouse keeper", "charade"].into_iter().enumerate() {
        let asked = s.search_jobs(q).len();
        let (rows, error, total) = run_search(4400 + i as i64, q);
        let first = rows.first().map(|(t, _, _)| t.as_millis().to_string()).unwrap_or_else(|| "-".to_owned());
        eprintln!(
            "search {q:?} ({asked} catalogs): {} rows, first after {first} ms, finished after {} ms, error {error:?}",
            rows.len(),
            total.as_millis()
        );
    }
}

// ---- search rows as they come (local addons, no network) -----------------------------------

/// A local "addon" that answers every request after `delay` with one movie, or `None`: a port
/// where nothing listens (the request fails at once).
fn local_addon(delay: Option<Duration>) -> Url {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    match delay {
        None => drop(listener),
        Some(delay) => {
            std::thread::spawn(move || {
                for conn in listener.incoming() {
                    let Ok(mut conn) = conn else { continue };
                    std::thread::spawn(move || {
                        let mut buf = Vec::new();
                        let mut byte = [0u8; 1];
                        while !buf.ends_with(b"\r\n\r\n") {
                            match conn.read(&mut byte) {
                                Ok(1) => buf.push(byte[0]),
                                _ => return,
                            }
                        }
                        std::thread::sleep(delay);
                        let body = format!(r#"{{"metas":[{{"id":"tt{port}","type":"movie","name":"Movie {port}"}}]}}"#);
                        let head = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = conn.write_all(head.as_bytes());
                        let _ = conn.write_all(body.as_bytes());
                    });
                }
            });
        }
    }
    Url::parse(&format!("http://127.0.0.1:{port}/manifest.json")).unwrap()
}

/// Streams are asked for once while the addon allows to keep them, and again when they have to be new.
#[test]
fn streams_are_kept_as_long_as_the_addon_allows() {
    use std::io::{Read, Write};
    stremio(); // the Env (fetch) is set up with it
    let asked = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let seen = asked.clone();
    std::thread::spawn(move || {
        for conn in listener.incoming().flatten() {
            let mut conn = conn;
            let mut head = [0u8; 4096];
            let n = conn.read(&mut head).unwrap_or(0);
            let rule = match String::from_utf8_lossy(&head[..n]) {
                h if h.contains("/kept.json") => "Cache-Control: max-age=60, public\r\n",
                h if h.contains("/never.json") => "Cache-Control: max-age=60, no-store\r\n",
                _ => "",
            };
            seen.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            let body = r#"{"streams":[{"url":"http://127.0.0.1/a.mkv"}]}"#;
            let _ = write!(conn, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\n{rule}Connection: close\r\n\r\n{body}", body.len());
        }
    });
    let base = Url::parse(&format!("http://127.0.0.1:{port}/manifest.json")).unwrap();
    let ask = |id: &str| {
        let path = ResourcePath::without_extra(STREAM_RESOURCE_NAME, "movie", id);
        let answer = runtime().block_on(resource(&base, &path, STREAM_TIMEOUT));
        assert!(matches!(answer, Ok(ResourceResponse::Streams { streams }) if streams.len() == 1));
        asked.swap(0, std::sync::atomic::Ordering::SeqCst)
    };
    assert_eq!([ask("never"), ask("never"), ask("unsaid"), ask("unsaid"), ask("kept")], [1, 1, 1, 1, 1]);
    // (Another test may ask for new streams at the same time.)
    assert!((0..5).any(|_| ask("kept") == 0));
    env::forget_answers();
    assert_eq!(ask("kept"), 1);
}

fn local_job(addon_url: Url, catalog_id: &str) -> RowJob {
    let path = ResourcePath::with_extra(CATALOG_RESOURCE_NAME, "movie", catalog_id, &[extra("search", "x")]);
    RowJob {
        addon_url,
        addon_name: catalog_id.to_owned(),
        catalog_id: catalog_id.to_owned(),
        kind: "movie".to_owned(),
        title: "Movies".to_owned(),
        path,
        browsable: false,
    }
}

#[test]
fn a_slow_addon_does_not_hold_back_the_fast_ones() {
    stremio(); // the Env (fetch) is set up with it
    let slow = local_addon(Some(Duration::from_millis(1500)));
    let fast = local_addon(Some(Duration::ZERO));
    let jobs = vec![local_job(slow.clone(), "slow"), local_job(local_addon(None), "down"), local_job(fast.clone(), "fast")];
    let start = Instant::now();
    let mut arrived = Vec::new();
    let outcome = runtime().block_on(rows_as_they_come(jobs, std::future::pending::<()>(), |index, row| {
        arrived.push((start.elapsed(), index, row.addon_name));
    }));
    assert_eq!(outcome, RowsOutcome { asked: 3, rows: 2, failed: vec![1], cancelled: false });
    assert!(!outcome.all_failed());
    // The fast addon's row first, long before the slow one; each with its place in the plan.
    assert_eq!(arrived.iter().map(|(_, i, n)| (*i, n.as_str())).collect::<Vec<_>>(), vec![(2, "fast"), (0, "slow")]);
    assert!(arrived[0].0 < Duration::from_millis(1000), "the fast row took {:?}", arrived[0].0);
    assert!(arrived[1].0 >= Duration::from_millis(1400));
}

#[test]
fn a_cancelled_search_hands_over_no_more_rows() {
    stremio();
    let jobs = vec![local_job(local_addon(Some(Duration::from_secs(3))), "slow"), local_job(local_addon(Some(Duration::ZERO)), "fast")];
    let (cancel_tx, cancel_rx) = oneshot::channel::<()>();
    let mut cancel_tx = Some(cancel_tx);
    let start = Instant::now();
    let mut names = Vec::new();
    let outcome = runtime().block_on(rows_as_they_come(jobs, cancel_rx, |_, row| {
        names.push(row.addon_name);
        // Cancelled as soon as the first row is in.
        let _ = cancel_tx.take().map(|tx| tx.send(()));
    }));
    assert!(outcome.cancelled);
    assert!(!outcome.all_failed());
    assert_eq!(names, vec!["fast"]);
    assert!(start.elapsed() < Duration::from_secs(2), "waited for the slow addon after the cancel");
}

#[test]
fn every_addon_down_is_an_error_no_addon_is_not() {
    stremio();
    let jobs = vec![local_job(local_addon(None), "a"), local_job(local_addon(None), "b")];
    let outcome = runtime().block_on(rows_as_they_come(jobs, std::future::pending::<()>(), |_, _| panic!("no row expected")));
    assert_eq!((outcome.asked, outcome.rows, outcome.failed.len(), outcome.cancelled), (2, 0, 2, false));
    assert!(outcome.all_failed());
    let none = runtime().block_on(rows_as_they_come(Vec::new(), std::future::pending::<()>(), |_, _| {}));
    assert!(!none.all_failed());
}

fn home_row(id: &str, title: &str) -> CatalogRow {
    CatalogRow { id: id.to_owned(), title: title.to_owned(), addon_name: "A".to_owned(), kind: "movie".to_owned(), items: Vec::new(), discover: None }
}

#[test]
fn a_failed_catalog_keeps_its_saved_row_for_a_while() {
    let now = 10_000_000;
    let places: Vec<String> = ["a", "b", "c", "d", "e"].map(String::from).to_vec();
    let before = vec![
        SavedRow { at: now - 60, row: home_row("a", "old") },
        SavedRow { at: now - 60, row: home_row("b", "old") },
        SavedRow { at: now - HOME_ROW_KEPT_SECS - 1, row: home_row("c", "too old") },
        SavedRow { at: now - 60, row: home_row("d", "empty now") },
        SavedRow { at: now - 60, row: home_row("gone", "not installed any more") },
    ];
    let loaded = HashMap::from([(0, home_row("a", "new")), (4, home_row("e", "new"))]);
    let saved = rows_to_save(&places, loaded, &[1, 2], before, now);
    let shown: Vec<_> = saved.iter().map(|s| (s.row.id.as_str(), s.row.title.as_str(), s.at)).collect();
    // Its age is that of its last answer, not of this load.
    assert_eq!(shown, vec![("a", "new", now), ("b", "old", now - 60), ("e", "new", now)]);
}

#[test]
fn a_newer_home_request_ends_the_older_one() {
    let _home = home_lock();
    let s = stremio();
    s.request_home(4601);
    s.request_home(4602);
    wait_until("both HomeFinished", CATALOG_TIMEOUT + Duration::from_secs(10), || {
        [4601, 4602].iter().all(|id| matches!(home_events(*id).last(), Some(CoreEvent::HomeFinished { .. })))
    });
}

/// `meta` asks through this: the first addon's answer if it comes in time, never a long wait.
#[test]
fn the_first_addon_wins_unless_it_is_slow() {
    type Answer = Result<&'static str, Option<String>>;
    let ask = |ms: u64, answer: Answer| async move {
        tokio::time::sleep(Duration::from_millis(ms)).await;
        answer
    };
    let grace = Duration::from_millis(300);
    let run = |asks: Vec<(u64, Answer)>| {
        let start = Instant::now();
        let answer = runtime().block_on(first_in_order(asks.into_iter().map(|(ms, a)| ask(ms, a)).collect(), grace, |_| {}));
        (answer, start.elapsed())
    };
    let ms = Duration::from_millis;

    // A little slower than the second: still the first.
    let (answer, took) = run(vec![(100, Ok("first")), (0, Ok("second"))]);
    assert!(answer == Ok("first") && took < ms(280), "{answer:?} {took:?}");
    // Much slower: the second, after the grace.
    let (answer, took) = run(vec![(5000, Ok("first")), (0, Ok("second"))]);
    assert!(answer == Ok("second") && took >= ms(290) && took < ms(2000), "{answer:?} {took:?}");
    // The first has nothing: no grace is waited out.
    let (answer, took) = run(vec![(0, Err(None)), (20, Ok("second")), (5000, Ok("third"))]);
    assert!(answer == Ok("second") && took < ms(280), "{answer:?} {took:?}");
    // The grace begins with an answer: slow addons alone are waited for.
    let (answer, _) = run(vec![(0, Err(Some("down".into()))), (500, Ok("slow"))]);
    assert_eq!(answer, Ok("slow"));
    // Nobody has it: a reason if there is one.
    assert_eq!(run(vec![(0, Err(Some("down".into()))), (10, Err(None))]).0, Err(Some("down".to_owned())));
    assert_eq!(run(vec![(0, Err(None))]).0, Err(None));
    assert_eq!(run(vec![]).0, Err(None));
}

#[test]
fn a_search_request_always_finishes() {
    let s = stremio();
    // Cancelled before it could ask anything (or with nothing to ask: no network here).
    s.request_search(4501, "charade".to_owned());
    s.cancel_search(4501);
    s.cancel_search(4501); // unknown by now: ignored
    wait_until("SearchFinished after cancel", Duration::from_secs(5), || {
        search_events(4501).iter().any(|e| matches!(e, CoreEvent::SearchFinished { .. }))
    });
    assert!(matches!(search_events(4501).last(), Some(CoreEvent::SearchFinished { .. })));
    // An empty query: no row, no error.
    s.request_search(4502, "  ".to_owned());
    wait_until("SearchFinished of an empty query", Duration::from_secs(5), || {
        search_events(4502).iter().any(|e| matches!(e, CoreEvent::SearchFinished { error: None, .. }))
    });
    assert_eq!(search_events(4502).len(), 1);
    assert!(s.search_requests.lock().unwrap().get(&4502).is_none(), "the request was not cleaned up");
}

#[test]
#[ignore = "network: public addons"]
fn an_addon_is_installed_and_removed() {
    let _home = home_lock();
    let s = stremio();
    let installed = runtime().block_on(s.install_addon(EXTRA_ADDON.replace("https://", "stremio://"))).expect("install");
    assert_eq!(installed.transport_url, EXTRA_ADDON);
    assert!(!installed.protected);
    assert!(s.addons().iter().any(|a| a.transport_url == EXTRA_ADDON));
    assert!(EVENTS.lock().unwrap().iter().any(|e| matches!(e, CoreEvent::AddonsChanged)));
    // Installing it again is not an error.
    let again = runtime().block_on(s.install_addon(EXTRA_ADDON.to_owned())).expect("install again");
    assert_eq!(again.id, installed.id);
    assert_eq!(s.addons().iter().filter(|a| a.transport_url == EXTRA_ADDON).count(), 1);
    // The addon collection is persisted by stremio-core.
    let file = data_root().join("files").join("stremio").join("profile.json");
    wait_until("the profile file", Duration::from_secs(5), || {
        stored_text(&file).is_some_and(|text| text.contains("publicdomainmovies"))
    });
    let reloaded = runtime().block_on(load_model());
    assert!(reloaded.profile.addons.iter().any(|a| a.transport_url.as_str() == EXTRA_ADDON), "not loaded after a restart");

    runtime().block_on(s.remove_addon(EXTRA_ADDON.to_owned())).expect("remove");
    assert!(!s.addons().iter().any(|a| a.transport_url == EXTRA_ADDON));
    assert!(matches!(runtime().block_on(s.remove_addon(EXTRA_ADDON.to_owned())), Err(CoreError::NotFound { .. })));

    // Protected addons stay.
    if let Some(protected) = s.addons().into_iter().find(|a| a.protected) {
        let result = runtime().block_on(s.remove_addon(protected.transport_url.clone()));
        assert!(matches!(result, Err(CoreError::InvalidInput { .. })), "{result:?}");
        assert!(s.addons().iter().any(|a| a.transport_url == protected.transport_url));
    }
    let bad = runtime().block_on(s.install_addon("https://example.com/".to_owned()));
    assert!(matches!(bad, Err(CoreError::InvalidInput { .. }) | Err(CoreError::Network { .. })), "{bad:?}");
}

#[test]
#[ignore = "network: public Cinemeta"]
fn library_add_watch_and_remove() {
    let s = stremio();
    // Another title than the other tests use: the library is shared.
    let (kind, id) = ("series", "tt0903747"); // Breaking Bad
    runtime().block_on(s.add_to_library(kind.to_owned(), id.to_owned())).expect("add");
    let item = s.library().into_iter().find(|i| i.id == id).expect("in the library");
    assert_eq!(item.name, "Breaking Bad");
    assert!(item.poster.is_some());
    assert!(runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap().in_library);

    let episode = format!("{id}:1:1");
    runtime().block_on(s.mark_watched(id.to_owned(), episode.clone(), true)).expect("mark watched");
    let meta = runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap();
    assert!(meta.videos.iter().find(|v| v.id == episode).unwrap().watched);
    assert!(!meta.videos.iter().find(|v| v.id == format!("{id}:1:2")).unwrap().watched);
    runtime().block_on(s.mark_watched(id.to_owned(), episode.clone(), false)).expect("unmark");
    let meta = runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap();
    assert!(!meta.videos.iter().find(|v| v.id == episode).unwrap().watched);

    // Finishing an episode marks it watched and moves "continue watching" to the next one.
    let progress = |position_ms: i64, event: PlaybackEvent| ProgressReport {
        kind: kind.to_owned(),
        meta_id: id.to_owned(),
        video_id: episode.clone(),
        name: "Breaking Bad".to_owned(),
        poster: None,
        season: Some(1),
        episode: Some(1),
        position_ms,
        duration_ms: 3_480_000,
        event,
    };
    runtime().block_on(s.report_progress(progress(900_000, PlaybackEvent::Stopped))).unwrap();
    let meta = runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap();
    assert_eq!(meta.resume_video_id.as_deref(), Some(episode.as_str()));
    assert_eq!(meta.resume_position_ms, 900_000);
    let video = meta.videos.iter().find(|v| v.id == episode).unwrap();
    assert!(!video.watched && (video.progress - 900_000.0 / 3_480_000.0).abs() < 0.001);
    runtime().block_on(s.report_progress(progress(3_470_000, PlaybackEvent::Ended))).unwrap();
    let meta = runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap();
    assert!(meta.videos.iter().find(|v| v.id == episode).unwrap().watched);
    let next = s.continue_watching().into_iter().find(|i| i.id == id).expect("still in continue watching");
    assert_eq!(next.video_id.as_deref(), Some(format!("{id}:1:2").as_str()));
    assert_eq!(s.resume_position(id, &format!("{id}:1:2")), 0);

    runtime().block_on(s.remove_from_library(id.to_owned())).expect("remove");
    assert!(!s.library().iter().any(|i| i.id == id));
    assert!(!runtime().block_on(s.meta(kind.to_owned(), id.to_owned())).unwrap().in_library);
}

#[test]
#[ignore = "network: the Stremio API"]
fn a_wrong_login_is_an_auth_error() {
    let s = stremio();
    let result = runtime().block_on(s.login("nobody-streamdl-test@example.invalid".to_owned(), "not-a-real-password".to_owned()));
    assert!(matches!(result, Err(CoreError::Auth { .. })), "{:?}", result.map(|u| u.id));
    assert!(s.user().is_none());
    assert!(matches!(runtime().block_on(s.login(" ".to_owned(), "x".to_owned())), Err(CoreError::InvalidInput { .. })));
    // Logged out: sync and logout are no-ops.
    runtime().block_on(s.sync()).unwrap();
    runtime().block_on(s.logout()).unwrap();
}

#[test]
fn row_titles_are_readable() {
    assert_eq!(home_title(Some("Popular"), "Cinemeta", "movie"), "Popular Movies");
    assert_eq!(home_title(Some("Featured"), "Cinemeta", "series"), "Featured Series");
    // No catalog name: the addon's name, never the catalog id.
    assert_eq!(home_title(None, "Public Domain Movies", "movie"), "Public Domain Movies");
    assert_eq!(home_title(Some("  "), "YouTube", "channel"), "YouTube Channels");
    assert_eq!(home_title(Some("Example Torrents"), "Examplio TB", "other"), "Example Torrents");
    assert_eq!(home_title(Some("Top Movies"), "Addon", "movie"), "Top Movies");
    assert_eq!(home_title(Some("Last videos"), "Addon", "anime"), "Last videos Anime");
    // Channels and stations.
    assert_eq!(home_title(Some("Sports"), "Some TV", "tv"), "Sports TV");
    assert_eq!(home_title(Some("News channels"), "Some TV", "tv"), "News channels");
    assert_eq!(home_title(Some("Radios"), "Radios", "music"), "Radios");
    assert_eq!(home_title(Some("Jazz"), "Stations", "radio"), "Jazz Radio");
    assert_eq!(home_title(Some("New"), "Talk", "podcast"), "New Podcasts");
    assert_eq!(search_title(None, "Some TV", "tv"), "TV");
    assert_eq!(search_title(Some("Popular"), "Cinemeta", "movie"), "Movies");
    assert_eq!(search_title(Some("Popular"), "Cinemeta", "series"), "Series");
    assert_eq!(search_title(Some("Example Search"), "Examplio TB", "other"), "Example Search");
    assert_eq!(search_title(None, "Some Addon", "other"), "Some Addon");

    // A Discover filter: the catalog's own name, else the addon's; never the catalog id.
    let catalog = |id: &str, name: Option<&str>| -> ManifestCatalog {
        serde_json::from_value(serde_json::json!({ "id": id, "type": "movie", "name": name })).unwrap()
    };
    assert_eq!(catalog_name(&catalog("top", Some("Popular")), "Cinemeta", false), "Popular");
    assert_eq!(catalog_name(&catalog("publicdomainmovies", None), "Public Domain Movies", false), "Public Domain Movies");
    assert_eq!(catalog_name(&catalog("publicdomainmovies", Some(" ")), "Public Domain Movies", false), "Public Domain Movies");
    // Two catalogs of one addon with no name: the id, made readable, tells them apart.
    assert_eq!(catalog_name(&catalog("top_rated", None), "Films", true), "Films: Top rated");
    assert_eq!(catalog_name(&catalog("new-releases", None), "", false), "New releases");
}

/// `MetaDetail.watched` comes from the library item, also from one the library does not show (a
/// movie that was only marked watched has a `removed` + `temp` item).
#[test]
fn a_watched_movie_is_watched_also_when_its_item_is_hidden() {
    let meta: MetaItem =
        serde_json::from_value(serde_json::json!({ "id": "tt_watched_test", "type": "movie", "name": "A film" })).expect("meta");
    assert!(!map::meta_detail(&meta, None).watched, "no library item");

    let mut item = CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>));
    item.removed = true;
    item.temp = true;
    assert!(!map::meta_detail(&meta, Some(&item)).watched, "a fresh item");

    // Marked watched here: `mark_watched` sets both counters.
    item.state.times_watched = 1;
    item.state.flagged_watched = 1;
    let detail = map::meta_detail(&meta, Some(&item));
    assert!(detail.watched);
    assert!(!detail.in_library, "a hidden item is not a library title");

    // Each counter alone counts (other clients set only one of them).
    item.state.flagged_watched = 0;
    assert!(map::meta_detail(&meta, Some(&item)).watched, "times_watched alone");
    item.state.times_watched = 0;
    item.state.flagged_watched = 1;
    assert!(map::meta_detail(&meta, Some(&item)).watched, "flagged_watched alone");

    // Marked not watched: both are 0 again.
    item.state.flagged_watched = 0;
    assert!(!map::meta_detail(&meta, Some(&item)).watched);
}

/// "Mark watched" of a movie that is not in the library: the mark is on a hidden item, it is
/// read back from there, and "not watched" clears it. Also for a movie whose only video has an
/// id of its own.
#[test]
fn marking_a_movie_sets_and_clears_its_watched_state() {
    let s = stremio();
    let own_video = serde_json::json!([{ "id": "tt_mark_own:file", "title": "The film", "released": "2020-01-01T00:00:00.000Z" }]);
    // A film that lists an extra next to the video it plays by default.
    let with_extra = serde_json::json!([
        { "id": "tt_mark_extra:film", "title": "The film", "released": "2020-01-01T00:00:00.000Z" },
        { "id": "tt_mark_extra:making-of", "title": "Making of", "released": "2020-02-01T00:00:00.000Z" },
    ]);
    for (id, video_id, videos) in [
        ("tt_mark_plain", "tt_mark_plain", serde_json::json!([])),
        ("tt_mark_own", "tt_mark_own:file", own_video),
        ("tt_mark_extra", "tt_mark_extra:film", with_extra),
    ] {
        let hints = if id == "tt_mark_extra" { serde_json::json!({ "defaultVideoId": video_id }) } else { serde_json::json!({}) };
        let meta: MetaItem = serde_json::from_value(
            serde_json::json!({ "id": id, "type": "movie", "name": "A film", "videos": videos, "behaviorHints": hints }),
        )
        .expect("meta");
        if id == "tt_mark_extra" {
            assert_eq!(map::default_video_id(&meta).as_deref(), Some(video_id), "{id}: the video the film plays");
        }
        let meta = s.metas.keep(id, meta, Url::parse("https://example.com/manifest.json").unwrap());
        let detail = || map::meta_detail(&meta, s.library_item(id).as_ref());
        assert!(!detail().watched, "{id}: before");

        runtime().block_on(s.mark_watched(id.to_owned(), video_id.to_owned(), true)).expect("mark watched");
        assert!(detail().watched, "{id}: marked");
        assert!(!detail().in_library, "{id}: marking does not add the title to the library");
        assert!(!s.library().iter().any(|i| i.id == id));

        runtime().block_on(s.mark_watched(id.to_owned(), video_id.to_owned(), false)).expect("unmark");
        assert!(!detail().watched, "{id}: unmarked");
    }
}

#[test]
#[ignore = "network: public addons"]
fn subtitles_come_from_the_subtitle_addons() {
    // OpenSubtitles v3 is one of the default addons: a well-known film has subtitles there.
    let s = stremio();
    let subtitles = runtime().block_on(s.subtitles("movie", MOVIE, None));
    let languages: std::collections::BTreeSet<&str> = subtitles.iter().map(|x| x.lang.as_str()).collect();
    eprintln!("subtitles: {} files, languages {languages:?}", subtitles.len());
    assert!(!subtitles.is_empty(), "no subtitle addon answered");
    assert!(languages.contains("eng"), "{languages:?}");
    for subtitle in &subtitles {
        assert!(subtitle.url.starts_with("https://") || subtitle.url.starts_with("http://"));
        assert!(!subtitle.addon_name.is_empty());
    }
    let mut ids: Vec<&str> = subtitles.iter().map(|x| x.id.as_str()).collect();
    ids.sort();
    ids.dedup();
    assert_eq!(ids.len(), subtitles.len());

    // A film with a long list: the languages at its end are there, and their letters are right.
    let long = runtime().block_on(s.subtitles("movie", "tt0111161", None));
    let romanian = long.iter().find(|x| crate::offline::subs::closeness(&x.lang, "ro").is_some()).expect("Romanian");
    let text = runtime().block_on(crate::subtitle_text::fetch(&s.ctx.http, &romanian.url, &romanian.lang)).unwrap();
    eprintln!("a long list: {} files; the Romanian one has {} characters", long.len(), text.len());
    assert!(text.contains("-->") && text.contains('ă') && !text.contains('\u{fffd}'), "{:?}", text.chars().filter(|c| !c.is_ascii()).take(40).collect::<String>());

    // Nothing has subtitles for a video that does not exist, and that is not an error.
    let none = runtime().block_on(s.subtitles("movie", "tt0000000999", None));
    assert!(none.is_empty());
}

/// One addon that never answers must not cost the answers of the others.
#[test]
fn a_slow_addon_does_not_cost_the_answers_of_the_others() {
    type Job = std::pin::Pin<Box<dyn std::future::Future<Output = &'static str>>>;
    let rt = tokio::runtime::Builder::new_current_thread().enable_time().start_paused(true).build().unwrap();
    const LIMIT: Duration = Duration::from_secs(4);
    rt.block_on(async {
        let jobs: Vec<Job> = vec![
            Box::pin(async { "first" }),
            Box::pin(std::future::pending()),
            Box::pin(async {
                tokio::time::sleep(LIMIT - Duration::from_millis(100)).await;
                "third"
            }),
            Box::pin(async {
                tokio::time::sleep(LIMIT + Duration::from_millis(100)).await;
                "too late"
            }),
        ];
        let asked = tokio::time::Instant::now();
        let answers = answered_within(jobs, LIMIT).await;
        assert_eq!(answers, vec![Some("first"), None, Some("third"), None]);
        assert_eq!(asked.elapsed(), LIMIT);

        // All answered: no waiting for the time limit.
        let asked = tokio::time::Instant::now();
        let quick: Vec<Job> = vec![Box::pin(async { "a" }), Box::pin(async { "b" })];
        assert_eq!(answered_within(quick, LIMIT).await, vec![Some("a"), Some("b")]);
        assert_eq!(asked.elapsed(), Duration::ZERO);
    });
}

/// An install or a removal waits until the one before it has the account's answer.
#[test]
fn addon_changes_wait_for_each_other() {
    let s = stremio();
    let running = runtime().block_on(s.addon_change.lock());
    let second = runtime().spawn(s.remove_addon("https://not-installed.invalid/manifest.json".to_owned()));
    std::thread::sleep(Duration::from_millis(300));
    assert!(!second.is_finished(), "a removal went on while another change was running");
    drop(running);
    let result = runtime().block_on(second).unwrap();
    assert!(matches!(result, Err(CoreError::NotFound { .. })), "{result:?}");
}

#[test]
fn recent_searches_are_kept_and_forgotten() {
    let s = stremio();
    let file = data_root().join("files").join("stremio").join("search_history.json");
    s.remember_search("test first");
    s.remember_search("test second");
    assert_eq!(s.recent_searches()[..2], ["test second", "test first"]);
    wait_until("the search on disk", Duration::from_secs(5), || stored_text(&file).is_some_and(|t| t.contains("test second")));
    s.forget_search(Some("test second"));
    assert_eq!(s.recent_searches(), ["test first"]);
    s.forget_search(None);
    assert!(s.recent_searches().is_empty());
}
