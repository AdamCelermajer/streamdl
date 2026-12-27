//! Who has a download: databases of every version before, and what each profile sees and removes.

use super::db::RowState;
use super::tests::{snapshot, test_ctx, test_ctx_config, Events};
use super::*;

/// What each version of the database added, as that version did it.
const VERSIONS: [&str; 5] = [
    "CREATE TABLE downloads (
        id TEXT PRIMARY KEY, seq INTEGER NOT NULL, meta_id TEXT NOT NULL, kind TEXT NOT NULL, video_id TEXT NOT NULL,
        name TEXT NOT NULL, year INTEGER, poster_url TEXT, background TEXT, description TEXT, season INTEGER, episode INTEGER,
        episode_title TEXT, episode_overview TEXT, episode_thumbnail TEXT, stream TEXT NOT NULL, state TEXT NOT NULL, error TEXT,
        refetched INTEGER NOT NULL DEFAULT 0, file_path TEXT, size_bytes INTEGER NOT NULL DEFAULT 0,
        position_ms INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0, watched INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL, completed_at INTEGER NOT NULL DEFAULT 0, UNIQUE(meta_id, video_id));
     CREATE INDEX downloads_meta ON downloads(meta_id);",
    "ALTER TABLE downloads ADD COLUMN stream_key TEXT;
     CREATE TABLE last_streams (meta_id TEXT NOT NULL, video_id TEXT NOT NULL, stream TEXT NOT NULL, updated_at INTEGER NOT NULL,
        PRIMARY KEY (meta_id, video_id));",
    "ALTER TABLE downloads ADD COLUMN downloaded_bytes INTEGER NOT NULL DEFAULT 0; ALTER TABLE downloads ADD COLUMN total_bytes INTEGER;",
    "ALTER TABLE downloads ADD COLUMN stream_group TEXT;",
    "ALTER TABLE downloads ADD COLUMN folder TEXT;",
];

fn stream(video: &str, name: &str) -> StreamItem {
    StreamItem {
        id: "s1".into(),
        name: Some(name.into()),
        description: None,
        source: StreamSource::Url { url: format!("https://cdn.example/{name}.mkv") },
        filename: Some(format!("{name}.mkv")),
        size_bytes: Some(1234),
        headers: Default::default(),
        binge_group: None,
        addon_url: "https://addon.example/manifest.json".into(),
        addon_name: "Addon".into(),
        kind: "movie".into(),
        meta_id: video.into(),
        video_id: video.into(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    }
}

fn film(id: &str) -> MetaSnapshot {
    snapshot(id, "movie", &format!("Film {id}"), Some(2001), None, None)
}

fn sealed(ctx: &Ctx, json: &str) -> String {
    use base64::Engine;
    base64::engine::general_purpose::STANDARD.encode(ctx.seal(json.as_bytes()).unwrap())
}

/// The database of an app of that version: two finished films (one begun, one watched), one that
/// runs, one paused, one failed, and the streams played last.
fn old_database(ctx: &Ctx, version: usize) {
    let conn = rusqlite::Connection::open(ctx.data_dir.join("streamdl.db")).unwrap();
    conn.pragma_update(None, "journal_mode", "WAL").unwrap();
    for sql in &VERSIONS[..version] {
        conn.execute_batch(sql).unwrap();
    }
    let rows = [("begun", "completed", None), ("seen", "completed", None), ("runs", "queued", None), ("paused", "paused", None), ("failed", "failed", Some("HTTP 403"))];
    for (i, (id, state, error)) in rows.into_iter().enumerate() {
        let done = state == "completed";
        let file = ctx.downloads_dir.join("Movies").join(format!("Film {id} (2001)")).join(format!("Film {id} (2001).mkv"));
        if done {
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(&file, [1; 40]).unwrap();
        }
        let json = crate::downloads::stored::to_json(&stream(id, id)).unwrap();
        // (The first version did not encrypt.)
        let kept = if done { String::new() } else if version == 1 { json } else { sealed(ctx, &json) };
        conn.execute(
            "INSERT INTO downloads (id, seq, meta_id, kind, video_id, name, year, stream, state, error, file_path, size_bytes,
                position_ms, duration_ms, watched, created_at, completed_at)
             VALUES (?1, ?2, ?1, 'movie', ?1, ?3, 2001, ?4, ?5, ?6, ?7, ?8, ?9, 1000, ?10, 100, ?11)",
            rusqlite::params![
                id, i as i64, format!("Film {id}"), kept, state, error,
                done.then(|| file.to_string_lossy().into_owned()), if done { 40 } else { 0 },
                if id == "begun" { 700 } else { 0 }, (id == "seen") as i64, if done { 200 + i as i64 } else { 0 },
            ],
        )
        .unwrap();
        if version >= 2 {
            conn.execute("UPDATE downloads SET stream_key = 'key' WHERE id = ?1", [id]).unwrap();
            let last = sealed(ctx, &crate::downloads::stored::to_json(&stream(id, "last")).unwrap());
            conn.execute("INSERT INTO last_streams VALUES (?1, ?1, ?2, ?3)", rusqlite::params![id, last, i as i64]).unwrap();
        }
        if version >= 3 && id == "paused" {
            conn.execute("UPDATE downloads SET downloaded_bytes = 30, total_bytes = 90 WHERE id = ?1", [id]).unwrap();
        }
        if version >= 4 && done {
            conn.execute("UPDATE downloads SET stream_group = ?2 WHERE id = ?1", [id, &sealed(ctx, "group")]).unwrap();
        }
    }
    conn.pragma_update(None, "user_version", version as i32).unwrap();
}

/// Everything of `old_database` is there for the open profile.
fn has_everything(offline: &Offline, version: usize) {
    let films: Vec<_> = offline.library().movies.into_iter().map(|m| (m.download_id, m.position_ms, m.duration_ms, m.watched, m.completed_at)).collect();
    assert_eq!(films, [("begun".to_string(), 700, 1000, false, 200), ("seen".to_string(), 0, 1000, true, 201)], "version {version}");
    let queue = offline.db().queue().unwrap();
    let states: Vec<_> = queue.iter().map(|r| (r.id.as_str(), r.state, r.error.as_deref(), r.mine)).collect();
    assert_eq!(states, [("runs", RowState::Queued, None, true), ("paused", RowState::Paused, None, true), ("failed", RowState::Failed, Some("HTTP 403"), true)]);
    assert!(queue.iter().all(|r| crate::downloads::stored::from_json(&r.stream_json).unwrap() == stream(&r.id, &r.id)));
    if version >= 2 {
        for id in ["begun", "seen", "runs", "paused", "failed"] {
            assert_eq!(offline.last_stream(id, id), Some(stream(id, "last")), "version {version}, {id}");
        }
    }
    if version >= 3 {
        assert_eq!((queue[1].downloaded_bytes, queue[1].total_bytes), (30, Some(90)));
    }
    if version >= 4 {
        assert_eq!(offline.db().last_group("begun").as_deref(), Some("group"));
    }
}

fn has_nothing(offline: &Offline) {
    assert!(offline.library().movies.is_empty() && offline.db().queue().unwrap().iter().all(|r| !r.mine));
    for id in ["begun", "seen", "runs", "paused", "failed"] {
        assert_eq!((offline.last_stream(id, id), offline.resume_position(id, id), offline.db().last_group(id)), (None, None, None));
    }
}

#[test]
fn databases_of_every_version_before_lose_nothing() {
    for version in 1..=5 {
        // The update comes while somebody is signed in.
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _) = test_ctx(tmp.path());
        old_database(&ctx, version);
        ctx.set_who("anna");
        let offline = Offline::open(ctx.clone()).unwrap();
        has_everything(&offline, version);
        ctx.set_who("ben");
        has_nothing(&offline);

        // While nobody is: shown as before, also at the next start, and then the first one's.
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _) = test_ctx(tmp.path());
        old_database(&ctx, version);
        has_everything(&Offline::open(ctx.clone()).unwrap(), version);
        let offline = Offline::open(ctx.clone()).unwrap();
        has_everything(&offline, version);
        for (who, all) in [("anna", true), ("ben", false), ("anna", true)] {
            ctx.set_who(who);
            offline.db().take_unowned().unwrap();
            if all { has_everything(&offline, version) } else { has_nothing(&offline) }
        }
    }
}

/// The version before is used again for a while: it reads this database, and what it added and
/// removed is right here afterwards.
#[test]
fn the_version_before_can_be_used_again() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _) = test_ctx(tmp.path());
    old_database(&ctx, 5);
    ctx.set_who("anna");
    let offline = Offline::open(ctx.clone()).unwrap();
    assert!(offline.db().set_progress("begun", "begun", 800, 1000, Some(true)).unwrap());
    drop(offline);
    let conn = rusqlite::Connection::open(ctx.data_dir.join("streamdl.db")).unwrap();
    let place = |id: &str| conn.query_row("SELECT position_ms, watched FROM downloads WHERE id = ?1", [id], |r| Ok((r.get(0)?, r.get(1)?))).unwrap();
    assert_eq!((place("begun"), place("seen")), ((800, 1), (0, 1)));
    let last = sealed(&ctx, &crate::downloads::stored::to_json(&stream("seen", "newer")).unwrap());
    conn.execute("INSERT OR REPLACE INTO last_streams (meta_id, video_id, stream, updated_at) VALUES ('seen', 'seen', ?1, 9)", [last]).unwrap();
    conn.execute("INSERT INTO downloads (id, seq, meta_id, kind, video_id, name, stream, state, created_at) VALUES ('new', 9, 'new', 'movie', 'new', 'New', '', 'queued', 300)", []).unwrap();
    conn.execute("DELETE FROM downloads WHERE id = 'begun'", []).unwrap();
    drop(conn);
    let offline = Offline::open(ctx.clone()).unwrap();
    assert!(offline.db().get("new").unwrap().unwrap().mine);
    assert!(offline.db().get("begun").unwrap().is_none() && offline.db().profiles_of("begun").unwrap().is_empty());
    assert_eq!(offline.last_stream("seen", "seen"), Some(stream("seen", "newer")));
}

struct App {
    ctx: Arc<Ctx>,
    offline: Arc<Offline>,
    events: Events,
}

fn app(root: &Path) -> App {
    let (ctx, events) = test_ctx(root);
    ctx.set_who("anna");
    App { offline: Offline::open(ctx.clone()).unwrap(), ctx, events }
}

impl App {
    /// The open profile has finished this film.
    fn finish(&self, id: &str, size: usize) -> PathBuf {
        let staged = self.ctx.downloads_dir.join(".staging").join(id).join("release.mkv");
        std::fs::create_dir_all(staged.parent().unwrap()).unwrap();
        std::fs::write(&staged, vec![1; size]).unwrap();
        self.offline.db().insert_queued(id, &film(id), "{}", "").unwrap();
        let record = |address: &str, size| self.offline.db().mark_completed(id, address, size as i64, Some(id)).map_err(|e| e.to_string());
        self.offline.put_finished(&staged, &film(id), "mkv", record).unwrap().into()
    }

    /// `who` has it too.
    fn share(&self, id: &str, who: &str) -> bool {
        self.ctx.set_who(who);
        self.offline.take_share(id, id).unwrap().is_some_and(|(_, new)| new)
    }

    fn ids(&self, who: &str) -> Vec<String> {
        self.ctx.set_who(who);
        self.offline.library().movies.into_iter().map(|m| m.download_id).collect()
    }

    fn play(&self, id: &str, who: &str, position_ms: i64) {
        self.ctx.set_who(who);
        let event = PlaybackEvent::Paused;
        let report = ProgressReport { kind: "movie".into(), meta_id: id.into(), video_id: id.into(), name: id.into(), poster: None, season: None, episode: None, position_ms, duration_ms: 1000, event };
        self.offline.record_progress(&report);
    }

    fn place(&self, id: &str, who: &str) -> Option<(i64, bool)> {
        self.ctx.set_who(who);
        self.offline.library().movies.into_iter().find(|m| m.download_id == id).map(|m| (m.position_ms, m.watched))
    }
}

#[test]
fn everybody_has_a_place_of_their_own() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let file = a.finish("one", 100);
    a.play("one", "anna", 950);
    a.play("one", "ben", 300); // (he has not downloaded it)
    assert!(a.ids("ben").is_empty() && a.offline.resume_position("one", "one").is_none() && a.offline.db().last_group("one").is_none());
    assert!(a.share("one", "ben") && !a.share("one", "ben"));
    assert_eq!((a.place("one", "ben"), a.place("one", "anna")), (Some((0, false)), Some((950, true))));
    a.play("one", "ben", 400);
    a.offline.remember_stream(stream("one", "his"));
    assert_eq!(a.offline.db().last_group("one").as_deref(), Some("one"));
    assert_eq!((a.place("one", "anna"), a.offline.last_stream("one", "one")), (Some((950, true)), None));
    a.offline.remember_stream(stream("one", "hers"));
    let offline = Offline::open(a.ctx.clone()).unwrap();
    let a = App { offline, ..a };
    assert_eq!((a.place("one", "ben"), a.offline.last_stream("one", "one")), (Some((400, false)), Some(stream("one", "his"))));
    assert_eq!((a.place("one", "anna"), a.offline.last_stream("one", "one")), (Some((950, true)), Some(stream("one", "hers"))));

    // Nothing of that is in the folder.
    let title = file.parent().unwrap();
    let mut names: Vec<_> = std::fs::read_dir(title).unwrap().flatten().map(|e| e.file_name().into_string().unwrap()).collect();
    names.sort();
    assert_eq!(names, [".streamdl.json", "Film one (2001).mkv"]);
    let info = std::fs::read_to_string(title.join(".streamdl.json")).unwrap();
    assert!(!info.contains("anna") && !info.contains("ben") && !info.contains("watched") && !info.contains("position"), "{info}");
}

#[test]
fn a_file_goes_with_the_last_one_who_has_it() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let (one, two) = (a.finish("one", 100), a.finish("two", 100));
    assert!(a.share("one", "ben"));
    a.offline.delete(vec!["one".into(), "two".into()]).unwrap(); // (the second is not his)
    assert!(one.exists() && two.exists() && a.ids("ben").is_empty());
    assert_eq!(a.ids("anna"), ["one", "two"]);
    assert!(a.share("one", "ben"), "he can have it again");
    a.ctx.set_who("anna");
    a.offline.delete_title("one".into()).unwrap();
    assert!(one.exists() && a.ids("ben") == ["one"]);
    a.offline.delete_title("one".into()).unwrap();
    assert!(!one.parent().unwrap().exists() && a.offline.db().get("one").unwrap().is_none());
    assert_eq!(a.ids("anna"), ["two"]);
}

/// Two profiles let go of a file, and one takes it while the last one deletes it, at the same moment.
#[test]
fn a_file_is_never_without_its_people() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let row = |id: &str| a.offline.db().get(id).unwrap();
    let mut kept = 0;
    for i in 0..60 {
        let id = &format!("both{i}");
        a.ctx.set_who("anna");
        let file = a.finish(id, 10);
        assert!(a.share(id, "ben"));
        std::thread::scope(|s| {
            s.spawn(|| a.offline.delete_rows(vec![row(id).unwrap()], "anna").unwrap());
            s.spawn(|| a.offline.delete_rows(vec![row(id).unwrap()], "ben").unwrap());
        });
        assert!(!file.exists() && row(id).is_none());

        let id = &format!("last{i}");
        a.ctx.set_who("anna");
        let file = a.finish(id, 10);
        let last = row(id).unwrap();
        a.ctx.set_who("ben");
        let taken = std::thread::scope(|s| {
            s.spawn(|| a.offline.delete_rows(vec![last], "anna").unwrap());
            s.spawn(|| a.offline.take_share(id, id).unwrap()).join().unwrap()
        });
        kept += taken.is_some() as i32;
        assert_eq!((file.exists(), row(id).is_some_and(|r| r.mine)), (taken.is_some(), taken.is_some()));
    }
    println!("taken before it was deleted: {kept} of 60");
}

#[test]
fn what_is_found_in_the_folder_is_for_the_open_profile() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let (one, two) = (a.finish("one", 100), a.finish("two", 100));
    a.play("one", "anna", 300);
    // A new installation, with somebody signed in already.
    let (ctx, _) = test_ctx_config(&tmp.path().join("new"), |c| c.library_dir = Some(a.ctx.config.downloads_dir.clone()));
    ctx.set_who("ben");
    let new = App { offline: Offline::open(ctx.clone()).unwrap(), ctx, events: Default::default() };
    assert_eq!((new.ids("ben").len(), new.ids("anna").len()), (2, 0));

    // Renamed while another profile is open: whose it was keeps it, with the place.
    let renamed = one.with_file_name("My film.mkv");
    std::fs::rename(&one, &renamed).unwrap();
    std::fs::remove_file(&two).unwrap();
    let changes = |a: &App| a.events.lock().unwrap().iter().filter(|e| matches!(e, CoreEvent::OfflineLibraryChanged)).count();
    a.ctx.set_who("ben");
    a.offline.library();
    a.offline.refresh();
    assert!(a.ids("ben").is_empty());
    assert_eq!((a.ids("anna"), a.place("one", "anna")), (vec!["one".to_string()], Some((300, false))));
    assert_eq!(a.offline.library().movies[0].file_path, renamed.to_string_lossy());
    // Gone for everybody.
    assert!(a.share("one", "ben"));
    let before = changes(&a);
    std::fs::remove_file(&renamed).unwrap();
    a.offline.refresh();
    assert_eq!(changes(&a), before + 1);
    assert!(a.ids("ben").is_empty() && a.ids("anna").is_empty());
}

#[test]
fn the_downloads_of_a_profile_that_is_gone_go_to_the_main_one() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let known = |ids: &[&str], main: &str| {
        let ids: Vec<String> = ids.iter().map(|i| i.to_string()).collect();
        a.offline.db().profiles_known(&ids, main).unwrap()
    };
    a.finish("hers", 10);
    a.finish("both", 10);
    a.ctx.set_who("ben");
    a.finish("his", 10);
    assert!(a.share("both", "ben"));
    a.ctx.set_who("stranger"); // another account on this device
    a.finish("other", 10);
    for (id, who, place) in [("both", "anna", 100), ("both", "ben", 950), ("his", "ben", 200), ("other", "stranger", 300)] {
        a.play(id, who, place);
    }
    a.ctx.set_who("ben");
    a.offline.remember_stream(stream("his", "last"));

    assert!(!known(&["anna", "ben", "cleo"], "anna"));
    assert!(!known(&["anna", "ben"], "anna"), "cleo had nothing");
    assert!(!known(&["stranger"], "stranger"), "another account says nothing of them");
    assert_eq!((a.ids("anna").len(), a.ids("ben").len(), a.ids("stranger").len()), (2, 2, 1));

    assert!(known(&["anna"], "anna"));
    assert_eq!(a.ids("anna"), ["both", "hers", "his"]);
    assert_eq!((a.place("both", "anna"), a.place("his", "anna")), (Some((100, false)), Some((200, false))));
    assert_eq!((a.ids("ben").len(), a.offline.last_stream("his", "his"), a.place("other", "stranger")), (0, None, Some((300, false))));
    // Something was added in it a moment later: the next list takes care of that.
    a.ctx.set_who("ben");
    a.finish("late", 10);
    assert!(known(&["anna"], "anna") && !known(&["anna"], "anna"));
    assert_eq!(a.ids("anna").len(), 4);
}

#[test]
fn the_room_is_told_apart() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path());
    let used = |who: &str| {
        a.ctx.set_who(who);
        let s = a.offline.storage_stats();
        (s.downloads_bytes, s.others_bytes)
    };
    assert_eq!(used("anna"), (0, 0));
    let file = a.finish("hers", 4000);
    std::fs::write(file.with_file_name("poster.jpg"), [1; 70]).unwrap();
    let all = 4070;
    assert_eq!(used("anna"), (all, 0), "with one profile everything is counted as before");
    assert_eq!(used("ben"), (0, all));
    a.finish("his", 500);
    let more = used("ben").0 + used("ben").1;
    assert_eq!((used("ben").1, used("anna").1), (4000, 500));
    assert_eq!(used("anna").0 + used("anna").1, more);
    assert!(a.share("hers", "ben"));
    assert_eq!((used("ben").1, used("anna").1), (0, 500));
    // One that runs, of him alone.
    a.ctx.set_who("ben");
    a.offline.db().insert_queued("runs", &film("runs"), "{}", "").unwrap();
    let part = paths::staging_dir(&a.ctx.downloads_dir, "runs").join("a.mkv.part");
    std::fs::create_dir_all(part.parent().unwrap()).unwrap();
    std::fs::write(part, vec![1; 81920]).unwrap();
    a.offline.db().set_bytes("runs", 81920, Some(90000)).unwrap();
    assert_eq!((used("anna").1, used("ben").1), (500 + 81920, 0));
    assert_eq!(used("anna").0 + used("anna").1, used("ben").0);
}
