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

/// The names being written are those of the whole process, and every test has a card of the same name.
fn one_card() -> std::sync::MutexGuard<'static, ()> {
    static ONE: std::sync::Mutex<()> = std::sync::Mutex::new(());
    ONE.lock().unwrap_or_else(|e| e.into_inner())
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
    assert_eq!(Path::new(&file), Path::new(public).join("Movies/Film (2008)/Film (2008).mkv"));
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
    assert!(Path::new(&m.file_path).ends_with("Seen/The film/Film (2008).mkv"));

    // Deleted in the app: its file and what the app wrote go, the user's own file stays.
    std::fs::write(public.join("Seen/The film/notes.txt"), b"mine").unwrap();
    a.offline.delete(vec!["d1".into(), "d3".into()]).unwrap();
    let left: Vec<_> = std::fs::read_dir(public.join("Seen/The film")).unwrap().flatten().map(|e| e.file_name()).collect();
    assert_eq!(left, ["notes.txt"]);
    assert!(!public.join("Shows/Show (2019)").exists());
}

#[test]
fn a_picked_folder_whose_card_is_taken_out() {
    let _one = one_card();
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

/// One bar cannot show what lies on two drives: none is shown then.
#[test]
fn no_bar_for_two_drives() {
    let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    a.finish("d1", &snapshot("tt3", "movie", "Two drives", Some(2008), None, None), b"film");
    let all = a.offline.storage_stats();
    assert!(all.total_bytes > 0 && all.elsewhere == 0);
    // Unfinished downloads are in the app's own folder. A little of them does not matter.
    let part = a.offline.ctx.downloads_dir.join("big.mkv");
    std::fs::write(&part, b"part").unwrap();
    assert_eq!(a.offline.storage_stats().total_bytes, all.total_bytes);
    let file = std::fs::OpenOptions::new().write(true).open(&part).unwrap();
    // (Windows would take all that space.)
    fastdl::platform::set_sparse(&file, true).unwrap();
    file.set_len(100_000_000_000).unwrap();
    let both = a.offline.storage_stats();
    assert_eq!((both.total_bytes, both.downloads_bytes), (0, 100_000_000_004));
    assert!(both.free_bytes > 0);
}

#[test]
fn everything_moves_when_the_folder_is_another_one() {
    let _one = one_card();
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
    let _one = one_card();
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
    let _one = one_card();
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
    let _one = one_card();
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
    a.offline.write_note(&a.offline.new_note(), Note { made: vec![part.to_string_lossy().into_owned(), file.clone()], ..Note::default() });
    std::fs::create_dir_all(card.dir.join("Movies")).unwrap();
    let half = card.dir.join("Movies/Half.mkv");
    std::fs::write(&half, b"ha").unwrap();
    a.offline.write_note(&a.offline.new_note(), Note { made: vec![format!("{ROOT}%2FMovies%2FHalf.mkv")], ..Note::default() });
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

/// The app can end at any moment: a note is the old one or the new one, never half of it.
#[test]
fn a_note_is_replaced_in_one_step() {
    let tmp = tempfile::tempdir().unwrap();
    let a = app(tmp.path(), "a", None, &[], None);
    let (note, same) = (a.offline.new_note(), tmp.path().join("same"));
    let of = |name: &str| Note { made: vec![name.into()], ..Note::default() };
    let read = |p: &Path| serde_json::from_slice::<Note>(&std::fs::read(p).unwrap()).unwrap();
    a.offline.write_note(&note, of("one"));
    std::fs::hard_link(&note, &same).unwrap();
    a.offline.write_note(&note, of("two"));
    assert_eq!((read(&same), read(&note)), (of("one"), of("two")));
    // Cut off before it took the place of the old one.
    std::fs::write(note.with_extension("tmp"), b"{\"ma").unwrap();
    let copies = a.offline.copies_dir();
    drop(a);
    app(tmp.path(), "a", None, &[], None);
    assert_eq!(std::fs::read_dir(copies).unwrap().count(), 0);
}

#[test]
fn a_copy_that_is_done_leaves_no_note() {
    let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    assert!(a.offline.copies_dir().exists());
    assert_eq!(std::fs::read_dir(a.offline.copies_dir()).unwrap().count(), 0);
    assert_eq!(a.ids().len(), 2);
}

#[test]
fn a_folder_that_cannot_be_read_is_not_an_empty_one() {
    // (A name of its own: the names of files being written count for all tests at once.)
    let unread = |n| snapshot("tt2", "series", "Unread", Some(2019), Some((1, n)), Some("Part"));
    let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    a.finish("d1", &unread(1), b"one");
    let mut other = unread(1);
    (other.season, other.video_id) = (Some(2), "tt2:2:1".into());
    a.finish("d2", &other, b"two!");
    let show = card.dir.join("Shows/Unread (2019)");
    std::fs::write(show.join("Season 01/own.mkv"), b"mine").unwrap();
    let broken = |names: &[&str]| *card.broken.lock().unwrap() = names.iter().map(|n| n.to_string()).collect();
    broken(&["Season 01"]);
    a.offline.delete(vec!["d2".into()]).unwrap();
    assert!(show.join("Season 01/S01E01 - Part.mkv").exists() && show.join("Season 01/own.mkv").exists() && !show.join("Season 02").exists());
    // Nor is a video in it gone that could not be deleted.
    card.gone.store(true, SeqCst);
    assert!(a.offline.delete(vec!["d1".into()]).is_err());
    card.gone.store(false, SeqCst);
    broken(&[]);
    a.offline.refresh();
    assert_eq!(a.ids(), ["tt2:1:1"]);
    // A folder that is really gone is no reason to keep it in the list.
    std::fs::remove_dir_all(&show).unwrap();
    a.offline.delete(vec!["d1".into()]).unwrap();
    a.offline.refresh();
    assert_eq!(a.ids(), [""; 0]);
}

#[test]
fn an_info_file_that_cannot_be_read_costs_no_video() {
    let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let a = app(tmp.path(), "a", Some(ROOT), &[], Some(&card));
    a.finish("d1", &episode(1), b"one");
    a.finish("d2", &episode(2), b"two!");
    // For a moment: what it says is not replaced.
    card.broken.lock().unwrap().push(".streamdl.json".into());
    a.finish("d3", &episode(3), b"three");
    a.offline.refresh();
    assert_eq!(a.ids(), ["tt2:1:1", "tt2:1:2", "tt2:1:3"]);
    card.broken.lock().unwrap().clear();
    let b = app(tmp.path(), "b", Some(ROOT), &[], Some(&card));
    assert_eq!(b.ids(), ["tt2:1:1", "tt2:1:2", "tt2:1:3"]);
    // For good (cut off while it was written): written down anew beside it.
    for info in [".streamdl.json", ".streamdl-2.json"] {
        std::fs::write(card.dir.join("Shows/Show (2019)").join(info), b"{\"version\": 1, \"vid").unwrap();
    }
    a.offline.refresh();
    assert_eq!(a.ids().len(), 3);
    let c = app(tmp.path(), "c", Some(ROOT), &[], Some(&card));
    assert_eq!(c.ids(), ["tt2:1:1", "tt2:1:2", "tt2:1:3"]);
}

#[test]
fn two_titles_of_one_name_that_finish_at_once_keep_their_files() {
    for picked in [false, true] {
        let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
        let card = FakeFolders::new(&tmp.path().join("card"));
        let public = tmp.path().join("StreamDL");
        let a = app(tmp.path(), "a", Some(if picked { ROOT } else { public.to_str().unwrap() }), &[], Some(&card));
        std::thread::scope(|s| {
            for n in 0..8 {
                let a = &a;
                s.spawn(move || a.finish(&format!("d{n}"), &snapshot(&format!("tt{n}"), "movie", "Film", Some(2008), None, None), format!("film {n}").as_bytes()));
            }
        });
        let videos = a.videos();
        let files: HashSet<_> = videos.iter().map(|v| &v.1).collect();
        assert_eq!((videos.len(), files.len()), (8, 8));
        for n in 0..8 {
            let (place, rel) = a.offline.place_of(&videos[n].1).unwrap();
            assert_eq!(place.read(&rel, 100).unwrap(), format!("film {n}").as_bytes());
        }
    }
}

#[test]
fn a_file_that_was_renamed_and_not_recorded_goes_back() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", None, &[], None);
    let own = a.finish("d1", &film(), b"film");
    // The app ends right after the rename.
    let to = public.join("Movies/Film (2008)/Film (2008).mkv");
    std::fs::create_dir_all(to.parent().unwrap()).unwrap();
    a.offline.write_note(&a.offline.new_note(), Note { renamed: Some((own.clone(), to.to_string_lossy().into_owned())), ..Note::default() });
    std::fs::rename(&own, &to).unwrap();
    drop(a);
    let a = app(tmp.path(), "a", public.to_str(), &[], None);
    assert_eq!(a.videos(), [("tt1".to_string(), own)]);
    assert_eq!(a.offline.move_all().unwrap(), 1);
    assert!(to.exists() && a.ids() == ["tt1"]);

    // It could not be recorded: the only file stays, where the download has it.
    let staged = a.offline.ctx.downloads_dir.join(".staging/d2/x.mkv");
    std::fs::create_dir_all(staged.parent().unwrap()).unwrap();
    std::fs::write(&staged, b"one").unwrap();
    assert!(a.offline.put_finished(&staged, &episode(1), "mkv", |_, _| Err("disk full".into())).is_err());
    assert_eq!(std::fs::read(&staged).unwrap(), b"one");
    assert_eq!(std::fs::read_dir(a.offline.copies_dir()).unwrap().count(), 0);
}

#[test]
fn a_video_deleted_outside_the_app_is_told_once() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", public.to_str(), &[], None);
    let file = a.finish("d1", &film(), b"film");
    a.finish("d2", &episode(1), b"one");
    assert_eq!(a.ids().len(), 2);
    let before = a.changes();
    std::fs::remove_file(&file).unwrap();
    // Another file of exactly its size that is no video of that kind is not it.
    std::fs::write(Path::new(&file).with_file_name("list.txt"), b"mine").unwrap();
    std::fs::write(Path::new(&file).with_file_name("poster.jpg"), b"my own picture").unwrap();
    a.offline.refresh();
    assert_eq!((a.changes(), a.ids()), (before + 1, vec!["tt2:1:1".to_string()]));
    a.offline.refresh();
    assert_eq!(a.changes(), before + 1);
    a.offline.delete_title("tt1".into()).unwrap();
    for own in ["list.txt", "poster.jpg"] {
        assert!(Path::new(&file).with_file_name(own).exists(), "{own}");
    }
}

#[test]
fn what_is_not_the_apps_in_a_titles_folder_stays() {
    let kept = snapshot("tt2", "series", "Kept", Some(2019), Some((1, 1)), Some("Part"));
    let _one = one_card();
    let tmp = tempfile::tempdir().unwrap();
    let card = FakeFolders::new(&tmp.path().join("card"));
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", public.to_str(), &[ROOT], Some(&card));
    let dir = public.join("Movies/Film (2008)");
    let put = |name: &str, bytes: &[u8]| {
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join(name), bytes).unwrap();
    };
    // A download that is cancelled before there is anything of the app's.
    put("poster.jpg", b"my own picture");
    a.offline.cleanup_title(&film());
    assert!(dir.join("poster.jpg").exists());
    put(".streamdl-personal.json", b"{\"mine\": true}");
    a.offline.cleanup_title(&film());
    assert!(dir.join("poster.jpg").exists() && dir.join(".streamdl-personal.json").exists());
    // And with a video there, that is deleted.
    std::fs::remove_file(dir.join("poster.jpg")).unwrap();
    a.finish("d1", &film(), b"film");
    assert_eq!(std::fs::read(dir.join("poster.jpg")).unwrap(), POSTER);
    a.offline.delete(vec!["d1".into()]).unwrap();
    assert_eq!(std::fs::read(dir.join(".streamdl-personal.json")).unwrap(), b"{\"mine\": true}");
    assert!(!dir.join("Film (2008).mkv").exists() && !dir.join(".streamdl.json").exists());

    // A folder in the place of a video in a picked folder.
    a.offline.set_library(ROOT.into());
    a.finish("d2", &kept, b"one");
    let video = card.dir.join("Shows/Kept (2019)/Season 01/S01E01 - Part.mkv");
    std::fs::remove_file(&video).unwrap();
    std::fs::create_dir(&video).unwrap();
    std::fs::write(video.join("holiday.mkv"), b"mine").unwrap();
    a.offline.delete(vec!["d2".into()]).unwrap();
    assert!(video.join("holiday.mkv").exists());
}

/// The disk of the app's own data is full: nothing can be noted down, nor recorded.
#[test]
fn a_file_that_can_be_neither_noted_nor_recorded_goes_back_at_once() {
    let tmp = tempfile::tempdir().unwrap();
    let public = tmp.path().join("StreamDL");
    let a = app(tmp.path(), "a", None, &[], None);
    let own = [a.finish("d1", &film(), b"film"), a.finish("d2", &episode(1), b"one")];
    std::fs::remove_dir_all(a.offline.copies_dir()).unwrap();
    std::fs::write(a.offline.copies_dir(), b"").unwrap();
    let staged = a.offline.ctx.downloads_dir.join(".staging/d3/x.mkv");
    std::fs::create_dir_all(staged.parent().unwrap()).unwrap();
    std::fs::write(&staged, b"two!").unwrap();
    assert!(a.offline.put_finished(&staged, &episode(2), "mkv", |_, _| Err("disk full".into())).is_err());
    assert_eq!(std::fs::read(&staged).unwrap(), b"two!");

    a.offline.set_library(public.to_string_lossy().into_owned());
    let refuse = rusqlite::Connection::open(a.offline.ctx.data_dir.join("streamdl.db")).unwrap();
    refuse.execute_batch("CREATE TRIGGER full BEFORE UPDATE OF file_path ON downloads BEGIN SELECT RAISE(ABORT, 'full'); END;").unwrap();
    assert!(a.offline.move_all().is_err());
    assert!(own.iter().all(|f| Path::new(f).is_file()) && a.ids() == ["tt1", "tt2:1:1"]);
    refuse.execute_batch("DROP TRIGGER full;").unwrap();
    assert_eq!(a.offline.move_all().unwrap(), 2);
    assert!(own.iter().all(|f| !Path::new(f).exists()) && a.ids() == ["tt1", "tt2:1:1"]);
}

#[test]
fn a_note_waits_for_its_drive() {
    let tmp = tempfile::tempdir().unwrap();
    let (drive, unplugged) = (tmp.path().join("drive"), tmp.path().join("unplugged"));
    let a = app(tmp.path(), "a", None, &[], None);
    let own = a.finish("d1", &film(), b"film");
    let to = drive.join("Movies/Film (2008)/Film (2008).mkv");
    let part = drive.join("Movies/.x.mkv.part");
    std::fs::create_dir_all(to.parent().unwrap()).unwrap();
    std::fs::write(&part, b"x").unwrap();
    a.offline.write_note(&a.offline.new_note(), Note { renamed: Some((own.clone(), to.to_string_lossy().into_owned())), ..Note::default() });
    a.offline.write_note(&a.offline.new_note(), Note { made: vec![part.to_string_lossy().into_owned()], ..Note::default() });
    std::fs::rename(&own, &to).unwrap();
    std::fs::rename(&drive, &unplugged).unwrap();
    drop(a);
    let start = || app(tmp.path(), "a", drive.to_str(), &[], None);
    assert_eq!(start().ids(), [""; 0]);
    std::fs::rename(&unplugged, &drive).unwrap();
    let a = start();
    assert_eq!(a.videos(), [("tt1".to_string(), own)]);
    assert!(!part.exists());
    assert_eq!(std::fs::read_dir(a.offline.copies_dir()).unwrap().count(), 0);
}
