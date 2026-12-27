//! One queue, several profiles: who sees a download, who can end it, and that a video is never
//! fetched twice.

use super::*;

const SIZE: usize = 24 * 1024 * 1024;

struct App {
    ctx: Arc<Ctx>,
    events: Events,
    offline: Arc<Offline>,
    d: Arc<Downloads>,
}

/// The app is started with this profile open.
fn app(root: &Path, who: &str) -> App {
    let (ctx, events) = test_ctx(root);
    ctx.set_who(who);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    App { ctx, events, offline, d }
}

impl App {
    fn switch(&self, who: &str) {
        let before = self.ctx.who();
        self.ctx.set_who(who);
        self.d.person_changed(&before);
    }

    fn start(&self, id: &str, url: String) -> String {
        start(&self.d, url_stream(&url), film(id)).unwrap()
    }

    /// The states in the open profile's list.
    fn states(&self) -> Vec<DownloadState> {
        self.d.list().into_iter().map(|i| i.state).collect()
    }

    fn films(&self) -> usize {
        self.offline.library().movies.len()
    }

    fn arrives(&self, id: &str) {
        wait_for("bytes to arrive", 30, || self.d.list_all().iter().any(|i| i.id == id && i.downloaded_bytes > 0));
    }

    fn done(&self) {
        wait_for("the queue to be done", 60, || self.d.list_all().is_empty());
    }

    fn staged(&self, id: &str) -> bool {
        paths::staging_dir(&self.ctx.downloads_dir, id).exists()
    }

    fn file(&self, id: &str) -> std::path::PathBuf {
        self.ctx.downloads_dir.join("Movies").join(format!("Film {id} (2020)")).join(format!("Film {id} (2020).mkv"))
    }

    fn all_shown_are_of(&self, title: &str) -> bool {
        self.d.list().iter().all(|i| i.title == title) && self.d.badges("one".into()).iter().all(|_| title == "Film one")
    }
}

fn film(id: &str) -> MetaSnapshot {
    snapshot(id, "movie", &format!("Film {id}"), Some(2020), None, None)
}

/// The second profile wants the video in another quality while it is on its way.
#[test]
fn a_running_download_is_joined_and_goes_on_for_the_other_one() {
    let (content, tmp) = (test_content(SIZE), tempfile::tempdir().unwrap());
    let server = serve(content.clone(), 0);
    let a = app(tmp.path(), "anna");
    let id = a.start("one", server.url("/live/1080.mkv"));
    a.arrives(&id);
    a.switch("ben");
    assert!(a.d.list().is_empty() && a.d.badges("one".into()).is_empty());
    assert!(a.d.has_active() && a.d.list_all().len() == 1, "it goes on, and keeps the app awake");
    a.d.cancel(id.clone()); // (not his)
    assert_eq!(a.d.list_all().len(), 1);

    let other = named(&server.url("/dead/2160.mkv"), "2160.mkv", None);
    assert_eq!(start(&a.d, other.clone(), film("one")).unwrap(), id);
    let item = a.d.list().remove(0);
    assert!(item.downloaded_bytes > 0 && item.total_bytes == Some(SIZE as i64), "its progress is his");
    assert_eq!(a.d.badges("one".into())[0].download_id, id);
    // It is his now: another quality is refused, as in one profile.
    assert!(matches!(start(&a.d, other.clone(), film("one")), Err(CoreError::InvalidInput { .. })));

    // Pause and resume are for the transfer.
    a.d.pause(id.clone());
    a.switch("anna");
    assert_eq!(a.states(), [DownloadState::Paused]);
    a.d.resume(id.clone());
    a.d.cancel(id.clone());
    assert!(a.d.list().is_empty() && a.d.badges("one".into()).is_empty() && a.d.has_active());
    a.done();
    assert_eq!((a.films(), a.d.badges("one".into()).len()), (0, 0));
    assert_eq!(std::fs::read(a.file("one")).unwrap(), *content);
    a.switch("ben");
    assert_eq!((a.films(), a.d.badges("one".into())[0].file_path.is_some()), (1, true));

    // Finished: there at once, whatever stream is asked for.
    a.switch("anna");
    let (served, before) = (server.asked.load(SeqCst), a.events.lock().unwrap().len());
    assert_eq!(start(&a.d, other, film("one")).unwrap(), id);
    assert_eq!((a.films(), a.d.list_all().len(), server.asked.load(SeqCst)), (1, 0, served));
    assert!(a.events.lock().unwrap()[before..].iter().any(|e| matches!(e, CoreEvent::OfflineLibraryChanged)));
    a.offline.delete(vec![id.clone()]).unwrap();
    a.switch("ben");
    assert_eq!((a.films(), a.file("one").exists()), (1, true));
    a.offline.delete(vec![id]).unwrap();
    assert!(!a.file("one").exists());
    a.d.shutdown();
}

#[test]
fn the_last_one_to_cancel_ends_the_transfer() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(SIZE), 0);
    let a = app(tmp.path(), "anna");
    for round in 0..6 {
        a.switch("anna");
        let id = a.start("one", server.url("/live/a.mkv"));
        a.arrives(&id);
        a.switch("ben");
        assert_eq!(a.start("one", server.url("/live/a.mkv")), id);
        if round == 0 {
            a.d.cancel(id.clone());
            assert!(a.d.has_active() && a.staged(&id));
            a.switch("anna");
            a.d.cancel(id.clone());
        } else {
            // Both at the same moment, one of them twice.
            std::thread::scope(|s| {
                s.spawn(|| a.d.cancel(id.clone()));
                s.spawn(|| {
                    a.ctx.set_who("anna");
                    a.d.cancel(id.clone());
                    a.ctx.set_who("ben");
                    a.d.cancel(id.clone());
                });
            });
            a.switch("ben");
            a.d.cancel(id.clone());
            a.switch("anna");
            a.d.cancel(id.clone());
        }
        assert!(!a.d.has_active() && a.d.list_all().is_empty() && a.offline.db().get(&id).unwrap().is_none());
        wait_for("the partial file to go", 30, || !a.staged(&id));
    }
    a.d.shutdown();
}

/// One deletes or cancels in the very moment in which the video goes into the library: the other keeps it.
#[test]
fn letting_go_while_it_finishes_costs_the_other_one_nothing() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(64 * 1024), 0);
    let a = app(tmp.path(), "anna");
    for i in 0..20 {
        let name = format!("n{i}");
        a.switch("anna");
        let id = a.start(&name, server.url("/live/a.mkv"));
        a.switch("ben");
        assert_eq!(a.start(&name, server.url("/live/a.mkv")), id);
        while a.d.list_all().iter().any(|item| item.id == id) {
            a.d.cancel(id.clone());
            a.offline.delete(vec![id.clone()]).unwrap();
        }
        a.offline.delete(vec![id.clone()]).unwrap();
        assert!(a.file(&name).is_file() && a.films() == 0, "round {i}");
        a.switch("anna");
        assert_eq!(a.films(), i + 1);
    }
    a.d.shutdown();
}

#[test]
fn pause_all_and_resume_all_are_for_the_open_profile() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(SIZE), 0);
    let a = app(tmp.path(), "anna");
    let hers = a.start("one", server.url("/live/a.mkv"));
    a.switch("ben");
    let his = a.start("two", server.url("/live/b.mkv"));
    a.arrives(&hers);
    a.arrives(&his);
    a.d.pause_all();
    assert_eq!(a.states(), [DownloadState::Paused]);
    assert!(a.d.has_active(), "hers goes on");
    a.switch("anna");
    assert_eq!(a.states(), [DownloadState::Downloading]);
    a.d.pause_all();
    assert!(!a.d.has_active());
    a.d.resume_all();
    a.switch("ben");
    assert_eq!(a.states(), [DownloadState::Paused]);

    // One that waits, or failed, goes on when somebody else asks for it.
    a.switch("anna");
    assert_eq!(a.start("two", server.url("/live/b.mkv")), his);
    assert_ne!(state_of(&a.d, &his), Some(DownloadState::Paused));
    let dead = a.start("three", server.url("/dead/c.mkv"));
    wait_for("it to fail", 60, || state_of(&a.d, &dead) == Some(DownloadState::Failed));
    a.switch("ben");
    assert_eq!(a.start("three", server.url("/live/c.mkv")), dead);
    a.done();
    assert_eq!(a.films(), 2);
    a.switch("anna");
    assert_eq!(a.films(), 3);
    a.d.shutdown();
}

#[test]
fn a_restart_in_the_middle_of_a_shared_transfer() {
    let (content, tmp) = (test_content(SIZE), tempfile::tempdir().unwrap());
    let server = serve(content.clone(), 0);
    let a = app(tmp.path(), "anna");
    let id = a.start("one", server.url("/live/a.mkv"));
    a.switch("ben");
    a.start("one", server.url("/live/a.mkv"));
    wait_for("a good part to arrive", 30, || item_of(&a.d, &id).downloaded_bytes > 5 * 1024 * 1024);
    crate::ctx::runtime().block_on(a.d.stop());
    let served = server.live_bytes.load(SeqCst);

    // A third one is open now: nothing is shown, and it goes on all the same.
    let a = app(tmp.path(), "cleo");
    assert!(a.d.list().is_empty() && a.d.has_active());
    a.switch("anna");
    assert_eq!(a.d.list()[0].id, id);
    a.d.cancel(id.clone());
    a.done();
    assert!(server.live_bytes.load(SeqCst) - served < SIZE as u64 - 4 * 1024 * 1024, "it was continued");
    assert_eq!(std::fs::read(a.file("one")).unwrap(), *content);
    for (who, films) in [("anna", 0), ("cleo", 0), ("ben", 1)] {
        a.switch(who);
        assert_eq!(a.films(), films, "{who}");
    }
    a.d.shutdown();
}

#[test]
fn a_switch_while_the_list_is_read() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(SIZE), 0);
    let a = app(tmp.path(), "anna");
    a.start("one", server.url("/live/a.mkv"));
    a.switch("ben");
    a.start("two", server.url("/live/b.mkv"));
    let over = AtomicBool::new(false);
    std::thread::scope(|s| {
        for _ in 0..3 {
            s.spawn(|| {
                while !over.load(SeqCst) {
                    assert_eq!(a.d.list().len(), 1, "never both, never none");
                    a.offline.library();
                    a.d.badges("one".into());
                }
            });
        }
        for i in 0..200 {
            a.switch(if i % 2 == 0 { "anna" } else { "ben" });
        }
        over.store(true, SeqCst);
    });
    // What is told last is the open profile's.
    a.d.pause_all();
    assert!(a.all_shown_are_of("Film two"));
    let last = a.events.lock().unwrap().iter().rev().find_map(|e| match e {
        CoreEvent::DownloadsChanged { items } => Some(items.iter().map(|i| i.title.clone()).collect::<Vec<_>>()),
        _ => None,
    });
    assert_eq!(last.unwrap(), ["Film two"]);
    a.d.shutdown();
}

/// Numbers of a download that is not in the list are no news.
#[test]
fn the_progress_of_others_is_not_told() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(SIZE), 0);
    let a = app(tmp.path(), "anna");
    let id = a.start("one", server.url("/live/a.mkv"));
    a.arrives(&id);
    a.switch("ben");
    let told = || count(&a.events, |e| matches!(e, CoreEvent::DownloadsChanged { .. }));
    let before = told();
    a.done();
    assert!(told() - before <= 3, "{} events", told() - before);
    assert!(a.events.lock().unwrap().iter().rev().take(3).all(|e| !matches!(e, CoreEvent::DownloadsChanged { items } if !items.is_empty())));
    a.d.shutdown();
}

#[test]
fn before_anybody_signed_in_and_after_a_profile_was_removed() {
    let tmp = tempfile::tempdir().unwrap();
    let server = serve(test_content(SIZE), 0);
    let a = app(tmp.path(), "");
    let id = a.start("one", server.url("/live/a.mkv"));
    assert_eq!(a.d.list().len(), 1);
    a.switch("anna");
    assert_eq!(a.d.list()[0].id, id);
    a.switch("ben");
    assert!(a.d.list().is_empty());
    let two = a.start("two", server.url("/live/b.mkv"));
    let known = |ids: &[&str]| a.d.profiles_known(&ids.iter().map(|i| i.to_string()).collect::<Vec<_>>(), "anna");
    known(&["anna", "ben"]);
    known(&[]);
    assert_eq!(a.d.list().len(), 1);
    known(&["anna"]);
    assert!(a.d.list().is_empty());
    a.switch("anna");
    assert_eq!(a.d.list().into_iter().map(|i| i.id).collect::<Vec<_>>(), [id, two]);
    a.d.shutdown();
}

/// The file is on a drive that is unplugged: another profile downloads the video anew, and the one
/// who had it still has it. Deleted outside the app it is gone for everybody.
#[test]
fn a_video_that_is_away_is_not_lost_for_the_one_who_has_it() {
    for unplugged in [true, false] {
        let tmp = tempfile::tempdir().unwrap();
        let server = serve(test_content(64 * 1024), 0);
        let (drive, away) = (tmp.path().join("drive"), tmp.path().join("away"));
        std::fs::create_dir_all(&drive).unwrap();
        let (ctx, events) = test_ctx_config(tmp.path(), |c| c.library_dir = Some(drive.to_string_lossy().into_owned()));
        ctx.set_who("anna");
        let offline = Offline::open(ctx.clone()).unwrap();
        let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
        let a = App { ctx, events, offline, d };
        let old = a.start("one", server.url("/live/a.mkv"));
        a.done();
        assert_eq!(a.films(), 1);
        std::fs::rename(&drive, &away).unwrap();
        if !unplugged {
            std::fs::create_dir_all(&drive).unwrap();
        }
        a.switch("ben");
        assert_ne!(a.start("one", server.url("/live/a.mkv")), old);
        a.done();
        assert_eq!(a.films(), 1);
        a.switch("anna");
        assert_eq!(a.films(), unplugged as usize);
        a.d.shutdown();
    }
}

/// A list of 500 finished and 500 waiting downloads, as the app reads it.
#[test]
#[ignore = "measures"]
fn a_long_list() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _) = test_ctx_with(tmp.path(), false, Some(vec![7; 32]));
    let offline = Offline::open(ctx.clone()).unwrap();
    let json = stored::to_json(&url_stream("http://127.0.0.1:9/a.mkv")).unwrap();
    for i in 0..500 {
        let (done, waits) = (film(&format!("d{i:03}")), film(&format!("w{i:03}")));
        let file = paths::target_path(&ctx.downloads_dir, &done, "mkv");
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        std::fs::write(&file, [1; 10]).unwrap();
        let db = offline.db();
        db.insert_queued(&format!("d{i}"), &done, "{}", "k").unwrap();
        db.mark_completed(&format!("d{i}"), &file.to_string_lossy(), 10, None).unwrap();
        db.insert_queued(&format!("w{i}"), &waits, &json, "k").unwrap();
        db.set_state(&format!("w{i}"), RowState::Paused, None).unwrap();
    }
    let measure = |what: &str, work: &dyn Fn()| {
        let mut times: Vec<_> = (0..60).map(|_| { let t = Instant::now(); work(); t.elapsed() }).collect();
        times.sort();
        println!("{what}: middle {:?}, fastest {:?}", times[30], times[0]);
    };
    measure("finished rows", &|| assert_eq!(offline.db().completed().unwrap().len(), 500));
    measure("library", &|| assert_eq!(offline.library().movies.len(), 500));
    measure("storage", &|| assert!(offline.storage_stats().downloads_bytes > 0));
    measure("place in a video", &|| assert_eq!(offline.resume_position("d250", "d250"), Some(0)));
    let begin = Instant::now();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    println!("start with 500 in the queue: {:?}", begin.elapsed());
    measure("queue", &|| assert_eq!(d.list().len(), 500));
    measure("badges", &|| assert_eq!(d.badges("d250".into()).len(), 1));
    d.shutdown();
}
