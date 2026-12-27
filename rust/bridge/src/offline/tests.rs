//! Host tests of the offline library (SQLite + files), and helpers shared with the downloads
//! tests.

use std::path::Path;
use std::sync::{Arc, Mutex};

use super::db::RowState;
use super::*;
use crate::EventListener;

pub(crate) type Events = Arc<Mutex<Vec<CoreEvent>>>;

pub(crate) struct Recorder(pub(crate) Events);

impl EventListener for Recorder {
    fn on_event(&self, event: CoreEvent) {
        self.0.lock().unwrap().push(event);
    }
}

/// A context whose folders are under `root` (data/, cache/, Downloads/).
pub(crate) fn test_ctx(root: &Path) -> (Arc<Ctx>, Events) {
    test_ctx_with(root, true, Some(vec![7u8; 32]))
}

/// The same, with the connectivity at start and the storage key (None: the Keystore failed).
pub(crate) fn test_ctx_with(root: &Path, online: bool, storage_key: Option<Vec<u8>>) -> (Arc<Ctx>, Events) {
    test_ctx_full(root, online, storage_key, false)
}

/// The same, with `external_transfers` (the iOS download path).
pub(crate) fn test_ctx_full(
    root: &Path,
    online: bool,
    storage_key: Option<Vec<u8>>,
    external_transfers: bool,
) -> (Arc<Ctx>, Events) {
    test_ctx_config(root, |c| {
        c.online = online;
        c.storage_key = storage_key;
        c.external_transfers = external_transfers;
    })
}

/// The same, with any other change to the configuration.
pub(crate) fn test_ctx_config(root: &Path, change: impl FnOnce(&mut BridgeConfig)) -> (Arc<Ctx>, Events) {
    let events: Events = Arc::default();
    let dir = |name: &str| {
        let p = root.join(name);
        std::fs::create_dir_all(&p).unwrap();
        p.to_string_lossy().into_owned()
    };
    let mut config = BridgeConfig {
        data_dir: dir("data"),
        cache_dir: dir("cache"),
        downloads_dir: dir("Downloads"),
        app_version: "test".into(),
        device_name: "test".into(),
        online: true,
        storage_key: Some(vec![7u8; 32]),
        external_transfers: false,
        torrents: None,
        metered: false,
        library_dir: None,
        library_roots: Vec::new(),
    };
    change(&mut config);
    (Ctx::new(config, Box::new(Recorder(events.clone()))).unwrap(), events)
}

pub(crate) fn snapshot(meta_id: &str, kind: &str, name: &str, year: Option<i32>, se: Option<(i32, i32)>, title: Option<&str>) -> MetaSnapshot {
    MetaSnapshot {
        meta_id: meta_id.into(),
        kind: kind.into(),
        name: name.into(),
        year,
        poster: None,
        background: None,
        description: Some(format!("About {name}")),
        video_id: match se {
            Some((s, e)) => format!("{meta_id}:{s}:{e}"),
            None => meta_id.into(),
        },
        season: se.map(|x| x.0),
        episode: se.map(|x| x.1),
        episode_title: title.map(String::from),
        episode_overview: se.map(|_| "What happens".to_string()),
        episode_thumbnail: None,
    }
}

/// Adds a finished download with a real file of `size` bytes in the library layout.
fn add_finished(offline: &Offline, ctx: &Ctx, id: &str, meta: &MetaSnapshot, size: usize) -> PathBuf {
    let file = paths::target_path(&ctx.downloads_dir, meta, "mkv");
    std::fs::create_dir_all(file.parent().unwrap()).unwrap();
    std::fs::write(&file, vec![7u8; size]).unwrap();
    let db = offline.db();
    db.insert_queued(id, meta, "{}", "").unwrap();
    db.mark_completed(id, &file.to_string_lossy(), size as i64, None).unwrap();
    file
}

fn count(events: &Events, f: impl Fn(&CoreEvent) -> bool) -> usize {
    events.lock().unwrap().iter().filter(|e| f(e)).count()
}

#[test]
fn db_round_trip_library_progress_and_delete() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    assert_eq!(offline.library(), OfflineLibrary { shows: vec![], movies: vec![] });

    let e2 = snapshot("tt100", "series", "Zebra: The Show", Some(2019), Some((1, 2)), Some("Second"));
    let e1 = snapshot("tt100", "series", "Zebra: The Show", Some(2019), Some((1, 1)), Some("First"));
    let s2 = snapshot("tt100", "series", "Zebra: The Show", Some(2019), Some((2, 1)), None);
    let movie = snapshot("tt200", "movie", "alpha movie", Some(2008), None, None);
    let queued = snapshot("tt300", "movie", "Still Queued", None, None, None);
    let f_e2 = add_finished(&offline, &ctx, "d-e2", &e2, 200);
    let f_e1 = add_finished(&offline, &ctx, "d-e1", &e1, 100);
    let f_s2 = add_finished(&offline, &ctx, "d-s2", &s2, 300);
    let f_movie = add_finished(&offline, &ctx, "d-movie", &movie, 50);
    let show_dir = ctx.downloads_dir.join("Shows").join("Zebra The Show (2019)");
    std::fs::write(show_dir.join("poster.jpg"), b"jpg").unwrap();
    offline.db().insert_queued("d-queued", &queued, "{\"stream\":1}", "k1").unwrap();
    offline.db().set_state("d-queued", RowState::Paused, None).unwrap();

    // One row per video.
    assert!(offline.db().insert_queued("d-dup", &e1, "{}", "").is_err());

    // The queue and the finished rows are told apart.
    let q = offline.db().queue().unwrap();
    assert_eq!(q.len(), 1);
    assert_eq!((q[0].id.as_str(), q[0].state, q[0].stream_json.as_str()), ("d-queued", RowState::Paused, "{\"stream\":1}"));
    assert!(q[0].meta == queued);
    offline.db().set_state("d-queued", RowState::Failed, Some("HTTP 403")).unwrap();
    let q = offline.db().queue().unwrap();
    assert_eq!((q[0].state, q[0].error.as_deref()), (RowState::Failed, Some("HTTP 403")));
    let row = offline.db().find("tt100", "tt100:1:1").unwrap().unwrap();
    assert!(row.meta == e1 && row.state == RowState::Completed && row.size_bytes == 100 && row.completed_at > 0);

    // Grouping: show -> season -> episode, sorted; movies apart.
    let check = |lib: &OfflineLibrary| {
        assert_eq!(lib.movies.len(), 1);
        let m = &lib.movies[0];
        assert_eq!((m.download_id.as_str(), m.name.as_str(), m.year, m.size_bytes), ("d-movie", "alpha movie", Some(2008), 50));
        assert_eq!(m.file_path, f_movie.to_string_lossy());
        assert_eq!(m.poster_path, None);
        assert_eq!(lib.shows.len(), 1);
        let s = &lib.shows[0];
        assert_eq!((s.meta_id.as_str(), s.name.as_str(), s.year, s.episode_count, s.size_bytes), ("tt100", "Zebra: The Show", Some(2019), 3, 600));
        assert_eq!(s.poster_path.as_deref(), Some(&*show_dir.join("poster.jpg").to_string_lossy()));
        assert_eq!(s.description.as_deref(), Some("About Zebra: The Show"));
        assert_eq!(s.seasons.iter().map(|x| x.season).collect::<Vec<_>>(), vec![1, 2]);
        let eps: Vec<_> = s.seasons[0].episodes.iter().map(|e| (e.episode, e.title.as_str(), e.size_bytes)).collect();
        assert_eq!(eps, vec![(1, "First", 100), (2, "Second", 200)]);
        assert_eq!(s.seasons[1].episodes[0].title, "Episode 1");
        assert_eq!(s.seasons[1].episodes[0].file_path, f_s2.to_string_lossy());
        assert_eq!(s.seasons[0].episodes[0].overview.as_deref(), Some("What happens"));
    };
    check(&offline.library());
    assert!(f_e1.ends_with(Path::new("Shows/Zebra The Show (2019)/Season 01/S01E01 - First.mkv")));

    // Progress of a downloaded video is kept; other videos are ignored.
    let report = |meta_id: &str, video_id: &str, pos: i64, event: PlaybackEvent| ProgressReport {
        kind: "series".into(),
        meta_id: meta_id.into(),
        video_id: video_id.into(),
        name: "x".into(),
        poster: None,
        season: None,
        episode: None,
        position_ms: pos,
        duration_ms: 1_000_000,
        event,
    };
    assert_eq!(offline.resume_position("tt100", "tt100:1:1"), Some(0));
    assert_eq!(offline.resume_position("tt300", "tt300"), None); // queued, not downloaded
    assert_eq!(offline.resume_position("nope", "nope"), None);
    let before = count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged));
    offline.record_progress(&report("tt100", "tt100:1:1", 123_000, PlaybackEvent::Progress));
    offline.record_progress(&report("nope", "nope", 5, PlaybackEvent::Progress));
    assert_eq!(offline.resume_position("tt100", "tt100:1:1"), Some(123_000));
    // The periodic report of a position is saved without an event; a pause, the end and
    // "watched" change what the Downloads tab shows, so they send one.
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)), before);
    offline.record_progress(&report("tt100", "tt100:1:2", 950_000, PlaybackEvent::Paused));
    offline.record_progress(&report("tt200", "tt200", 999_000, PlaybackEvent::Ended));
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)), before + 2);
    // Paused again at the same place: nothing changed, no event.
    offline.record_progress(&report("tt100", "tt100:1:2", 950_000, PlaybackEvent::Paused));
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)), before + 2);

    // Everything survives closing and opening the database.
    drop(offline);
    let offline = Offline::open(ctx.clone()).unwrap();
    let lib = offline.library();
    check(&lib);
    let ep = &lib.shows[0].seasons[0].episodes;
    assert_eq!((ep[0].position_ms, ep[0].duration_ms, ep[0].watched), (123_000, 1_000_000, false));
    assert_eq!((ep[1].position_ms, ep[1].watched), (950_000, true));
    assert_eq!((lib.movies[0].position_ms, lib.movies[0].watched), (0, true));

    // Storage: the files (and the poster) are counted.
    let stats = offline.storage_stats();
    assert_eq!(stats.downloads_bytes, 653);
    assert!(stats.free_bytes > 0 && stats.total_bytes >= stats.free_bytes);
    assert_eq!(stats.downloads_dir, ctx.config.downloads_dir);

    // A file deleted behind our back is left out.
    std::fs::remove_file(&f_s2).unwrap();
    assert_eq!(offline.library().shows[0].episode_count, 2);

    // Delete one episode: the file and row go, the season stays (it has another episode).
    let before = count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged));
    offline.delete(vec!["d-e2".into(), "unknown".into(), "d-queued".into()]).unwrap();
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)), before + 1);
    assert!(!f_e2.exists() && f_e1.exists());
    assert!(offline.db().get("d-e2").unwrap().is_none());
    assert!(offline.db().get("d-queued").unwrap().is_some(), "a queued download is not deleted by delete_offline");
    assert_eq!(offline.library().shows[0].episode_count, 1);

    // Delete the title: files, rows, empty season folders, the poster and the show folder go.
    offline.delete_title("tt100".into()).unwrap();
    assert!(!show_dir.exists(), "the show folder should be gone");
    assert!(offline.db().for_meta("tt100").unwrap().is_empty());
    assert!(offline.library().shows.is_empty());
    offline.delete(vec!["d-movie".into()]).unwrap();
    assert!(!f_movie.parent().unwrap().exists());
    assert!(ctx.downloads_dir.join("Movies").exists());
    assert_eq!(offline.library(), OfflineLibrary { shows: vec![], movies: vec![] });
    assert_eq!(offline.storage_stats().downloads_bytes, 0);
}

/// The shared seams: `Ctx::seal`/`open`, `stream_key`, the last-stream calls.
#[test]
fn seal_stream_key_and_last_stream() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());

    let plain = b"{\"auth\":\"not-a-real-secret\"}";
    let sealed = ctx.seal(plain).unwrap();
    assert!(crate::ctx::is_sealed(&sealed) && !crate::ctx::is_sealed(plain));
    assert!(!sealed.windows(6).any(|w| w == b"secret"));
    assert_eq!(ctx.open(&sealed).as_deref(), Some(&plain[..]));
    assert_ne!(ctx.seal(plain).unwrap(), sealed, "a fresh nonce every time");
    let mut damaged = sealed.clone();
    *damaged.last_mut().unwrap() ^= 1;
    assert_eq!(ctx.open(&damaged), None);
    assert_eq!(ctx.open(plain), None);

    let stream = |url: &str, description: &str| StreamItem {
        id: "s1".into(),
        name: Some("Addon\n1080p".into()),
        description: Some(description.into()),
        source: StreamSource::Url { url: url.into() },
        filename: Some("file.mkv".into()),
        size_bytes: Some(1234),
        headers: Default::default(),
        binge_group: Some("g".into()),
        addon_url: "https://addon.example/manifest.json".into(),
        addon_name: "Addon".into(),
        kind: "series".into(),
        meta_id: "tt1".into(),
        video_id: "tt1:1:3".into(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    };
    // The same stream asked for again: a new signed link, new seeder counts, another list id.
    let first = stream("https://cdn.example/a?sig=1", "file.mkv\n12 seeders");
    let again = StreamItem { id: "s9".into(), ..stream("https://cdn.example/a?sig=2", "file.mkv\n15 seeders") };
    let key = stream_key(&first);
    assert_eq!(key.len(), 32);
    assert_eq!(stream_key(&again), key);
    assert_ne!(stream_key(&StreamItem { video_id: "tt1:1:4".into(), ..first.clone() }), key);
    assert_ne!(stream_key(&StreamItem { filename: Some("other.mkv".into()), ..first.clone() }), key);
    assert_ne!(stream_key(&StreamItem { addon_url: "https://other.example/manifest.json".into(), ..first.clone() }), key);
    let torrent = |file_idx| StreamItem {
        source: StreamSource::Torrent { info_hash: "0123456789ABCDEF0123456789abcdef01234567".into(), file_idx, trackers: vec![] },
        ..first.clone()
    };
    assert_ne!(stream_key(&torrent(Some(1))), stream_key(&torrent(Some(2))));
    assert_ne!(stream_key(&torrent(Some(1))), key);

    let offline = Offline::open(ctx.clone()).unwrap();
    assert_eq!(offline.last_stream("tt1", "tt1:1:3"), None);
    offline.remember_stream(first.clone());
    offline.remember_stream(again.clone());
    assert_eq!(offline.last_stream("tt1", "tt1:1:3"), Some(again));
    assert_eq!(offline.last_stream("tt1", "tt1:1:4"), None);
    // A torrent stream is only playable with torrents on (they are off here).
    offline.remember_stream(StreamItem { video_id: "tt1:1:4".into(), ..torrent(Some(1)) });
    assert!(!offline.last_stream("tt1", "tt1:1:4").unwrap().playable);
    offline.remember_stream(StreamItem { source: StreamSource::External { url: "https://example.org".into() }, video_id: "tt1:1:5".into(), ..first });
    assert_eq!(offline.last_stream("tt1", "tt1:1:5"), None);
}

/// The last played stream survives a restart, encrypted; with no storage key it is memory only.
#[test]
fn last_stream_is_kept_sealed_across_restarts() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let stream = StreamItem {
        id: "s1".into(),
        name: Some("Addon\n1080p".into()),
        description: None,
        source: StreamSource::Url { url: "https://cdn.example/not-a-real-token/file.mkv".into() },
        filename: Some("file.mkv".into()),
        size_bytes: Some(1234),
        headers: [("X-Auth".to_string(), "not-a-real-header".to_string())].into(),
        binge_group: None,
        addon_url: "https://addon.example/not-a-real-key/manifest.json".into(),
        addon_name: "Addon".into(),
        kind: "movie".into(),
        meta_id: "tt7".into(),
        video_id: "tt7".into(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    };
    let offline = Offline::open(ctx.clone()).unwrap();
    offline.remember_stream(stream.clone());
    drop(offline);
    let offline = Offline::open(ctx.clone()).unwrap();
    assert_eq!(offline.last_stream("tt7", "tt7"), Some(stream.clone()));
    drop(offline);
    for name in ["streamdl.db", "streamdl.db-wal"] {
        let bytes = std::fs::read(ctx.data_dir.join(name)).unwrap_or_default();
        for secret in ["not-a-real-token", "not-a-real-header", "not-a-real-key"] {
            assert!(!bytes.windows(secret.len()).any(|w| w == secret.as_bytes()), "{secret} in {name}");
        }
    }

    // Another storage key (the Keystore key was lost): the stream counts as absent.
    let (other, _events) = test_ctx_with(tmp.path(), true, Some(vec![9u8; 32]));
    assert_eq!(Offline::open(other).unwrap().last_stream("tt7", "tt7"), None);

    // No storage key: remembered for this run only, and the stored one of before is removed.
    let (keyless, _events) = test_ctx_with(tmp.path(), true, None);
    let offline = Offline::open(keyless.clone()).unwrap();
    assert_eq!(offline.last_stream("tt7", "tt7"), None);
    let newer = StreamItem { filename: Some("newer.mkv".into()), ..stream.clone() };
    offline.remember_stream(newer.clone());
    assert_eq!(offline.last_stream("tt7", "tt7"), Some(newer));
    drop(offline);
    assert_eq!(Offline::open(keyless).unwrap().last_stream("tt7", "tt7"), None);
    let offline = Offline::open(ctx.clone()).unwrap();
    assert_eq!(offline.last_stream("tt7", "tt7"), None, "the older stream must not come back");

    // Logging out forgets them.
    offline.remember_stream(stream.clone());
    offline.forget_streams();
    assert_eq!(offline.last_stream("tt7", "tt7"), None);
}

/// The picked stream of a queued download is stored encrypted; a plain one of an older version
/// is encrypted when the database is opened (or dropped from the file when there is no key).
/// A database of the version before (schema 2, no byte counts) is taken over as it is.
#[test]
fn a_schema_2_database_gets_the_byte_counts() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let db_file = ctx.data_dir.join("streamdl.db");
    let meta = snapshot("tt8", "movie", "Older", Some(1999), None, None);
    {
        let offline = Offline::open(ctx.clone()).unwrap();
        offline.db().insert_queued("d8", &meta, "{\"kept\":true}", "key8").unwrap();
    }
    {
        let conn = rusqlite::Connection::open(&db_file).unwrap();
        conn.execute_batch("ALTER TABLE downloads DROP COLUMN downloaded_bytes; ALTER TABLE downloads DROP COLUMN total_bytes; PRAGMA user_version = 2;")
            .unwrap();
    }
    let offline = Offline::open(ctx.clone()).unwrap();
    let row = offline.db().get("d8").unwrap().unwrap();
    assert_eq!((row.downloaded_bytes, row.total_bytes, row.stream_json.as_str()), (0, None, "{\"kept\":true}"));
    offline.db().set_bytes("d8", 1200, Some(1500)).unwrap();
    drop(offline);
    let offline = Offline::open(ctx.clone()).unwrap();
    let row = offline.db().queue().unwrap().remove(0);
    assert_eq!((row.downloaded_bytes, row.total_bytes, row.stream_key.as_deref()), (1200, Some(1500), Some("key8")));
    // The version before (schema 3, no group of the stream) is taken over the same way.
    drop(offline);
    {
        let conn = rusqlite::Connection::open(&db_file).unwrap();
        conn.execute_batch("ALTER TABLE downloads DROP COLUMN stream_group; PRAGMA user_version = 3;").unwrap();
    }
    let offline = Offline::open(ctx).unwrap();
    assert_eq!(offline.db().queue().unwrap().len(), 1);
    // A finished download keeps its file size; the byte counts are for unfinished ones.
    assert!(offline.db().mark_completed("d8", "x.mkv", 1500, Some("addon|1080p")).unwrap());
    assert_eq!(offline.db().last_group("tt8").as_deref(), Some("addon|1080p"));
    offline.db().set_bytes("d8", 7, None).unwrap();
    // The queue notes its state a moment after the file was recorded.
    offline.db().set_state("d8", RowState::Queued, None).unwrap();
    assert_eq!(offline.db().get("d8").unwrap().unwrap().state, RowState::Completed);
    assert_eq!(offline.db().get("d8").unwrap().unwrap().downloaded_bytes, 1200);
}

#[test]
fn queued_streams_are_stored_sealed() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let db_file = ctx.data_dir.join("streamdl.db");
    let json = r#"{"url":"https://cdn.example/not-a-real-token/file.mkv"}"#;
    let raw = |id: &str| -> String {
        let conn = rusqlite::Connection::open(&db_file).unwrap();
        conn.query_row("SELECT stream FROM downloads WHERE id = ?1", [id], |r| r.get(0)).unwrap()
    };
    // The files themselves, read while the database is open (the app is killed, never closed).
    let on_disk = |when: &str| {
        for name in ["streamdl.db", "streamdl.db-wal"] {
            let bytes = std::fs::read(ctx.data_dir.join(name)).unwrap_or_default();
            assert!(!bytes.windows(16).any(|w| w == b"not-a-real-token"), "the link is in {name} {when}");
        }
    };
    let movie = snapshot("tt8", "movie", "Sealed", None, None, None);
    let other = snapshot("tt9", "movie", "Plain", None, None, None);

    let offline = Offline::open(ctx.clone()).unwrap();
    offline.db().insert_queued("d1", &movie, json, "key-1").unwrap();
    offline.db().insert_queued("d2", &other, "{}", "key-2").unwrap();
    assert!(!raw("d1").contains("not-a-real-token") && !raw("d1").starts_with('{'));
    let row = offline.db().get("d1").unwrap().unwrap();
    assert_eq!((row.stream_json.as_str(), row.stream_key.as_deref()), (json, Some("key-1")));
    offline.db().set_stream("d1", "{\"fresh\":1}", "key-3", true).unwrap();
    let row = offline.db().get("d1").unwrap().unwrap();
    assert_eq!((row.stream_json.as_str(), row.stream_key.as_deref(), row.refetched), ("{\"fresh\":1}", Some("key-3"), true));
    // Finished: the stream goes, its key stays.
    assert!(offline.db().mark_completed("d1", "/nowhere/file.mkv", 5, None).unwrap());
    assert!(!offline.db().mark_completed("gone", "/nowhere/file.mkv", 5, None).unwrap());
    let row = offline.db().get("d1").unwrap().unwrap();
    assert_eq!((row.stream_json.as_str(), row.stream_key.as_deref(), raw("d1").as_str()), ("", Some("key-3"), ""));
    drop(offline);

    // A row written by an older version: plain JSON in the column.
    let plain = |id: &str| {
        let conn = rusqlite::Connection::open(&db_file).unwrap();
        conn.execute("UPDATE downloads SET stream = ?2 WHERE id = ?1", [id, json]).unwrap();
    };
    plain("d2");
    let offline = Offline::open(ctx.clone()).unwrap();
    assert!(!raw("d2").starts_with('{'), "encrypted when the database is opened");
    on_disk("after the plain row was encrypted");
    assert_eq!(offline.db().queue().unwrap()[0].stream_json, json);
    drop(offline);

    // No storage key: an encrypted stream cannot be read; a plain one is read once, then gone.
    let (keyless, _events) = test_ctx_with(tmp.path(), true, None);
    let offline = Offline::open(keyless.clone()).unwrap();
    assert_eq!(offline.db().queue().unwrap()[0].stream_json, "");
    drop(offline);
    plain("d2");
    let offline = Offline::open(keyless).unwrap();
    assert_eq!(offline.db().queue().unwrap()[0].stream_json, json);
    offline.db().forget_plain_streams();
    assert_eq!(raw("d2"), "");
    on_disk("after the plain row was dropped");
    offline.db().set_stream("d2", json, "key-2", false).unwrap();
    assert_eq!(raw("d2"), "", "never plain text when there is no key");
}

/// A downloaded title is played with its poster file as the poster. What goes into the library
/// item (and so to the account) is the web address the download was started with.
#[test]
fn a_report_from_a_downloaded_file_gets_its_web_poster() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let mut movie = snapshot("tt500", "movie", "With Poster", Some(2001), None, None);
    movie.poster = Some("https://images.example/tt500.jpg".into());
    add_finished(&offline, &ctx, "d-poster", &movie, 10);
    let bare = snapshot("tt501", "movie", "No Poster", None, None, None);
    add_finished(&offline, &ctx, "d-bare", &bare, 10);

    let report = |meta_id: &str, poster: Option<&str>| ProgressReport {
        kind: "movie".into(),
        meta_id: meta_id.into(),
        video_id: meta_id.into(),
        name: "x".into(),
        poster: poster.map(String::from),
        season: None,
        episode: None,
        position_ms: 1_000,
        duration_ms: 1_000_000,
        event: PlaybackEvent::Started,
    };
    let file = "/storage/emulated/0/Android/data/app/files/Movies/With Poster (2001)/poster.jpg";
    assert_eq!(offline.web_poster(&report("tt500", Some(file))).as_deref(), Some("https://images.example/tt500.jpg"));
    assert_eq!(offline.web_poster(&report("tt500", None)).as_deref(), Some("https://images.example/tt500.jpg"));
    // A web address is kept as it is, also for a video that is not downloaded.
    assert_eq!(offline.web_poster(&report("tt999", Some("https://other.example/p.jpg"))).as_deref(), Some("https://other.example/p.jpg"));
    // Nothing known: no poster, and never a file address.
    assert_eq!(offline.web_poster(&report("tt501", Some(file))), None);
    assert_eq!(offline.web_poster(&report("tt999", Some("file:///sdcard/poster.jpg"))), None);
}
