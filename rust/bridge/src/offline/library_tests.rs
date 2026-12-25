//! The library in the folder the user chose: found, moved, deleted, and found again.

use super::place::fake::{FakeFolders, ROOT};
use super::tests::{snapshot, test_ctx_config, Events};
use super::*;

const POSTER: &[u8] = b"a poster";

struct App {
    offline: Arc<Offline>,
    events: Events,
}

/// An installation of the app: `name` has its private folders, `library` is where downloads go.
fn app(root: &Path, name: &str, library: Option<&str>, roots: &[&str], folders: Option<&Arc<FakeFolders>>) -> App {
    let (ctx, events) = test_ctx_config(&root.join(name), |c| {
        c.library_dir = library.map(String::from);
        c.library_roots = roots.iter().map(|r| r.to_string()).collect();
    });
    let folders = folders.map(|f| f.clone() as Arc<dyn PickedFolders>);
    App { offline: Offline::open_with(ctx, folders).unwrap(), events }
}

impl App {
    /// A download finishes.
    fn finish(&self, id: &str, meta: &MetaSnapshot, bytes: &[u8]) -> String {
        let staged = self.offline.ctx.downloads_dir.join(".staging").join(id).join("some.release.mkv");
        std::fs::create_dir_all(staged.parent().unwrap()).unwrap();
        std::fs::write(&staged, bytes).unwrap();
        let poster = self.offline.poster_file(&meta.meta_id);
        std::fs::create_dir_all(poster.parent().unwrap()).unwrap();
        std::fs::write(poster, POSTER).unwrap();
        self.offline.db().insert_queued(id, meta, "{}", "").unwrap();
        let address = self
            .offline
            .put_finished(&staged, meta, "mkv", |address, size| {
                self.offline.db().mark_completed(id, address, size as i64, None).map_err(|e| e.to_string())
            })
            .unwrap();
        assert!(!staged.exists());
        address
    }

    /// (video id, file) of the library.
    fn videos(&self) -> Vec<(String, String)> {
        let lib = self.offline.library();
        let mut all: Vec<_> = lib.movies.iter().map(|m| (m.video_id.clone(), m.file_path.clone())).collect();
        all.extend(lib.shows.iter().flat_map(|s| &s.seasons).flat_map(|s| &s.episodes).map(|e| (e.video_id.clone(), e.file_path.clone())));
        all.sort();
        all
    }

    fn ids(&self) -> Vec<String> {
        self.videos().into_iter().map(|v| v.0).collect()
    }

    fn changes(&self) -> usize {
        self.events.lock().unwrap().iter().filter(|e| matches!(e, CoreEvent::OfflineLibraryChanged)).count()
    }
}

fn film() -> MetaSnapshot {
    snapshot("tt1", "movie", "Film", Some(2008), None, None)
}

fn episode(n: i32) -> MetaSnapshot {
    snapshot("tt2", "series", "Show", Some(2019), Some((1, n)), Some("Part"))
}

#[test]
fn a_new_installation_finds_the_downloads_of_the_old_one() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("Download/StreamDL");
    let public = public.to_str().unwrap();
    let old = app(tmp.path(), "old", Some(public), &[], None);
    let file = old.finish("d1", &film(), b"film");
    assert_eq!(file, format!("{public}/Movies/Film (2008)/Film (2008).mkv"));
    old.finish("d2", &episode(1), b"one");
    old.finish("d3", &episode(2), b"two!");
    assert_eq!(old.ids(), ["tt1", "tt2:1:1", "tt2:1:2"]);
    assert_eq!((old.offline.storage_stats().elsewhere, old.offline.storage_stats().downloads_bytes), (0, 11));

    let new = app(tmp.path(), "new", Some(public), &[], None);
    assert_eq!(new.videos(), old.videos());
    let lib = new.offline.library();
    assert_eq!(std::fs::read(lib.movies[0].poster_path.as_deref().unwrap()).unwrap(), POSTER);
    assert_eq!((lib.shows[0].name.as_str(), lib.shows[0].episode_count, lib.shows[0].seasons[0].episodes[1].title.as_str()), ("Show", 2, "Part"));
    // The next one goes to the same place, and nothing is found twice.
    new.finish("d4", &episode(3), b"three");
    assert_eq!(app(tmp.path(), "new", Some(public), &[], None).ids(), ["tt1", "tt2:1:1", "tt2:1:2", "tt2:1:3"]);
}

#[test]
fn what_is_done_outside_the_app_is_noticed() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", public.to_str(), &[], None);
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    a.finish("d3", &episode(2), b"two!");
    a.offline.record_progress(&ProgressReport {
        kind: "movie".into(), meta_id: "tt1".into(), video_id: "tt1".into(), name: "Film".into(), poster: None, season: None, episode: None,
        position_ms: 5000, duration_ms: 100_000, event: PlaybackEvent::Paused,
    });
    let before = a.changes();
    a.offline.refresh();
    assert_eq!(a.changes(), before, "nothing happened");

    std::fs::create_dir_all(public.join("Seen")).unwrap();
    std::fs::rename(public.join("Movies/Film (2008)"), public.join("Seen/The film")).unwrap();
    std::fs::remove_file(public.join("Shows/Show (2019)/Season 01/S01E01 - Part.mkv")).unwrap();
    a.offline.refresh();
    assert_eq!(a.changes(), before + 1);
    assert_eq!(a.ids(), ["tt1", "tt2:1:2"]);
    let m = &a.offline.library().movies[0];
    assert_eq!((m.position_ms, m.download_id.as_str()), (5000, "d1"), "it is still the same download");
    assert!(m.file_path.ends_with("Seen/The film/Film (2008).mkv"));

    // Deleted in the app: its file and what the app wrote go, the user's own file stays.
    std::fs::write(public.join("Seen/The film/notes.txt"), b"mine").unwrap();
    a.offline.delete(vec!["d1".into(), "d3".into()]).unwrap();
    let left: Vec<_> = std::fs::read_dir(public.join("Seen/The film")).unwrap().flatten().map(|e| e.file_name()).collect();
    assert_eq!(left, ["notes.txt"]);
    assert!(!public.join("Shows/Show (2019)").exists());
}

#[test]
fn a_picked_folder_whose_card_is_taken_out() {
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    let on_card = a.finish("d1", &film(), b"film");
    assert!(on_card.starts_with(ROOT) && on_card.ends_with("%2FMovies%2FFilm%20(2008)%2FFilm%20(2008).mkv"), "{on_card}");
    assert!(card.dir.join("Movies/Film (2008)/.streamdl.json").exists() && card.dir.join("Movies/Film (2008)/poster.jpg").exists());
    assert_eq!(a.ids(), ["tt1"]);
    assert_eq!(a.offline.storage_stats().elsewhere, 0);

    card.gone.store(true, SeqCst);
    a.offline.refresh();
    assert_eq!(a.ids(), [""; 0]);
    // A download that finishes meanwhile is not lost: it stays in the app's own folder.
    let kept = a.finish("d2", &episode(1), b"one");
    assert!(Path::new(&kept).is_file());
    assert_eq!(a.ids(), ["tt2:1:1"]);
    assert!(a.offline.move_all().is_err());
    assert!(Path::new(&kept).is_file() && !a.offline.is_moving());

    card.gone.store(false, SeqCst);
    a.offline.refresh();
    assert_eq!(a.ids(), ["tt1", "tt2:1:1"]);
    assert_eq!(a.offline.storage_stats().elsewhere, 1);
    assert_eq!(a.offline.move_all().unwrap(), 1);
    assert_eq!(a.offline.storage_stats().elsewhere, 0);
    assert!(!Path::new(&kept).exists() && card.dir.join("Shows/Show (2019)/Season 01/S01E01 - Part.mkv").exists());
    assert_eq!(a.offline.storage_stats().downloads_bytes, 7);

    // The app is installed anew and the folder picked again.
    let b = app(tmp.path(), "b", None, &[], Some(&card));
    assert_eq!(b.ids(), [""; 0]);
    b.offline.set_library(ROOT.into());
    assert_eq!(b.videos(), a.videos());
    assert_eq!(b.changes(), 1);
    b.offline.delete_title("tt2".into()).unwrap();
    b.offline.delete_title("tt1".into()).unwrap();
    assert!(b.ids().is_empty() && !card.dir.join("Movies/Film (2008)").exists() && !card.dir.join("Shows/Show (2019)").exists());
}

#[test]
fn everything_moves_when_the_folder_is_another_one() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path(), "a", None, &[], None);
    let own = a.offline.ctx.downloads_dir.clone();
    // As an older version left it: the poster in the title's folder only, and no info file.
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    std::fs::remove_file(own.join("Movies/Film (2008)/.streamdl.json")).unwrap();
    std::fs::remove_file(a.offline.poster_file("tt1")).unwrap();
    drop(a);

    let card = FakeFolders::new(&tmp.path().join("card"));
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", public.to_str(), &[ROOT], Some(&card));
    assert_eq!(a.ids(), ["tt1", "tt2:1:1"]);
    assert_eq!(a.offline.storage_stats().elsewhere, 2);
    assert_eq!(a.offline.move_all().unwrap(), 2);
    assert_eq!(a.ids(), ["tt1", "tt2:1:1"]);
    assert!(a.videos().iter().all(|v| v.1.starts_with(public.to_str().unwrap())));
    assert_eq!(std::fs::read(a.offline.library().movies[0].poster_path.as_deref().unwrap()).unwrap(), POSTER);
    assert!(!own.join("Movies/Film (2008)").exists() && !own.join("Shows/Show (2019)").exists());
    assert!(public.join("Movies/Film (2008)/.streamdl.json").exists());

    // From there to a picked folder, and back.
    a.offline.set_library(ROOT.into());
    assert_eq!(a.offline.storage_stats().elsewhere, 2);
    drop(a);
    let a = app(tmp.path(), "a", Some(ROOT), &[public.to_str().unwrap()], Some(&card));
    assert_eq!(a.offline.storage_stats().elsewhere, 2);
    assert_eq!(a.offline.move_all().unwrap(), 2);
    assert!(a.videos().iter().all(|v| v.1.starts_with(ROOT)) && a.ids().len() == 2);
    assert!(!public.join("Movies/Film (2008)").exists());
    drop(a);
    let a = app(tmp.path(), "a", public.to_str(), &[ROOT], Some(&card));
    assert_eq!(a.offline.move_all().unwrap(), 2);
    assert!(public.join("Shows/Show (2019)/Season 01/S01E01 - Part.mkv").exists() && !card.dir.join("Movies/Film (2008)").exists());
}

#[test]
fn moving_stops_where_it_cannot_go_on() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path(), "a", None, &[], None);
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    drop(a);
    let card = FakeFolders::new(&tmp.path().join("card"));
    card.free.store(1000, SeqCst);
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    let before = a.videos();
    let err = a.offline.move_all().unwrap_err().to_string();
    assert!(err.contains("not enough space"), "{err}");
    assert_eq!((a.videos(), a.offline.storage_stats().elsewhere, a.offline.is_moving()), (before, 2, false));
    assert!(before_files_exist(&a));
}

fn before_files_exist(a: &App) -> bool {
    a.videos().iter().all(|v| Path::new(&v.1).is_file())
}

#[test]
fn the_same_folder_picked_by_the_user_is_not_another_one() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("StreamDL");
    let card = FakeFolders::new(&public);
    let a = app(tmp.path(), "a", public.to_str(), &[], Some(&card));
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    a.offline.set_library(ROOT.into());
    assert!(a.videos().iter().all(|v| v.1.starts_with(ROOT)) && a.ids().len() == 2);
    assert_eq!((a.offline.storage_stats().elsewhere, a.offline.move_all().unwrap()), (0, 0));
    a.offline.delete_title("tt1".into()).unwrap();
    assert!(!public.join("Movies/Film (2008)").exists());
    // And back.
    a.offline.set_library(public.to_string_lossy().into_owned());
    assert_eq!((a.ids().len(), a.offline.storage_stats().elsewhere), (1, 0));
}

#[test]
fn a_copy_that_was_cut_off_does_not_stay() {
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let public = tmp.path().join("StreamDL");
    let start = || app(tmp.path(), "a", public.to_str(), &[ROOT], Some(&card));
    let a = start();
    let file = a.finish("d1", &film(), b"film");
    let left = |a: &App| std::fs::read_dir(a.offline.copies_dir()).map(|d| d.count()).unwrap_or(0);
    assert_eq!(left(&a), 0); // it was moved, not copied

    // The app ends while it copies to the public folder and to the card.
    let part = public.join("Movies/Film (2008)/.Film (2008) (2).mkv.part");
    std::fs::write(&part, b"fi").unwrap();
    a.offline.write_copy(&a.offline.copy_note(), vec![part.to_string_lossy().into_owned(), file.clone()]);
    std::fs::create_dir_all(card.dir.join("Movies")).unwrap();
    let half = card.dir.join("Movies/Half.mkv");
    std::fs::write(&half, b"ha").unwrap();
    a.offline.write_copy(&a.offline.copy_note(), vec![format!("{ROOT}%2FMovies%2FHalf.mkv")]);
    card.gone.store(true, SeqCst);
    drop(a);
    let a = start();
    assert!(!part.exists() && Path::new(&file).exists() && half.exists());
    assert_eq!((a.ids(), left(&a)), (vec!["tt1".to_string()], 1));
    // The card is back.
    card.gone.store(false, SeqCst);
    drop(a);
    let a = start();
    assert!(!half.exists());
    assert_eq!((a.ids(), left(&a)), (vec!["tt1".to_string()], 0));
}

#[test]
fn a_copy_that_is_done_leaves_no_note() {
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    assert!(a.offline.copies_dir().exists());
    assert_eq!(std::fs::read_dir(a.offline.copies_dir()).unwrap().count(), 0);
    assert_eq!(a.ids().len(), 2);
}
