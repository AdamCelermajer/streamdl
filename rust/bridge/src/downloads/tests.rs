//! Host tests of the download queue. The ones that need the internet are `#[ignore]`d:
//!   cargo test -p bridge downloads -- --ignored --nocapture

use std::collections::HashMap;
use std::io::{Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

mod profiles;

use super::*;
use crate::offline::db::RowState;
use crate::offline::place::fake;
use crate::offline::{paths, subs};
use crate::offline::tests::{snapshot, test_ctx, test_ctx_config, test_ctx_full, test_ctx_with, Events};

/// A small, public, legal test file (Big Buck Bunny, 10 s, CC-BY, 991,017 bytes).
const TEST_FILE: &str = "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4";
const TEST_FILE_SIZE: u64 = 991_017;

/// What the addon answers when it is asked for a stream again.
#[derive(Clone)]
enum Reply {
    Link(String),
    /// It answers, and no longer offers the stream.
    Gone,
    /// It cannot be reached.
    Unreachable,
}

struct Fresh {
    reply: Mutex<Reply>,
    /// Request headers the fresh stream comes with (empty: those of the old stream).
    headers: Mutex<HashMap<String, String>>,
    calls: AtomicUsize,
    /// While true, a question gets no answer yet.
    held: AtomicBool,
    /// What the subtitle addons offer.
    subtitles: Mutex<Vec<SubtitleTrack>>,
}

impl Fresh {
    fn set(&self, reply: Reply) {
        *self.reply.lock().unwrap() = reply;
    }
    fn hold(&self, held: bool) {
        self.held.store(held, SeqCst);
    }
}

#[async_trait]
impl Refetch for Fresh {
    async fn refetch(&self, old: &StreamItem) -> CoreResult<StreamItem> {
        self.calls.fetch_add(1, SeqCst);
        while self.held.load(SeqCst) {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        let reply = self.reply.lock().unwrap().clone();
        match reply {
            Reply::Link(url) => {
                let mut fresh = StreamItem { source: StreamSource::Url { url }, ..old.clone() };
                let headers = self.headers.lock().unwrap().clone();
                if !headers.is_empty() {
                    fresh.headers = headers;
                }
                Ok(fresh)
            }
            Reply::Gone => Err(CoreError::not_found("no longer offered")),
            Reply::Unreachable => Err(CoreError::network("Cannot ask Addon again: cannot connect to the server")),
        }
    }

    async fn subtitles(&self, _kind: &str, _video_id: &str, _stream: Option<&StreamItem>) -> Vec<SubtitleTrack> {
        self.subtitles.lock().unwrap().clone()
    }
}

fn fresh(url: Option<&str>) -> Arc<Fresh> {
    let reply = url.map_or(Reply::Gone, |url| Reply::Link(url.to_string()));
    Arc::new(Fresh { reply: Mutex::new(reply), headers: Mutex::default(), calls: AtomicUsize::new(0), held: AtomicBool::new(false), subtitles: Mutex::default() })
}

fn stream(source: StreamSource, filename: Option<&str>) -> StreamItem {
    StreamItem {
        id: "s1".into(),
        name: Some("Addon\n1080p".into()),
        description: None,
        source,
        filename: filename.map(String::from),
        size_bytes: None,
        headers: HashMap::new(),
        binge_group: None,
        addon_url: "https://addon.example/manifest.json".into(),
        addon_name: "Addon".into(),
        kind: "series".into(),
        meta_id: "tt1".into(),
        video_id: "tt1:1:3".into(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    }
}

fn url_stream(url: &str) -> StreamItem {
    stream(StreamSource::Url { url: url.into() }, None)
}

fn wait_for(what: &str, secs: u64, mut f: impl FnMut() -> bool) {
    let start = Instant::now();
    while !f() {
        assert!(start.elapsed() < Duration::from_secs(secs), "timed out waiting for: {what}");
        std::thread::sleep(Duration::from_millis(50));
    }
}

fn count(events: &Events, f: impl Fn(&CoreEvent) -> bool) -> usize {
    events.lock().unwrap().iter().filter(|e| f(e)).count()
}

fn start(d: &Downloads, s: StreamItem, m: MetaSnapshot) -> CoreResult<String> {
    crate::ctx::runtime().block_on(d.start(s, m))
}

fn state_of(d: &Downloads, id: &str) -> Option<DownloadState> {
    d.list().into_iter().find(|i| i.id == id).map(|i| i.state)
}

// ---- a tiny local HTTP server (byte ranges, an "expired" path) ---------------------------------

struct Server {
    port: u16,
    /// Requests that came in.
    asked: Arc<AtomicUsize>,
    /// Body bytes sent for /live/...
    live_bytes: Arc<AtomicU64>,
    /// Body bytes sent for /dying/...
    dying_bytes: Arc<AtomicU64>,
    /// Requests that carried the header `X-StreamDL-Test: yes`.
    with_header: Arc<AtomicUsize>,
}

impl Server {
    fn url(&self, path: &str) -> String {
        format!("http://127.0.0.1:{}{path}", self.port)
    }
}

/// Serves `content` at `/live/<any name>` (always) and at `/dying/<any name>` (until
/// `dying_limit` body bytes were sent there in total: then that path answers 403, like a signed
/// link that has expired). `/dead/...` always answers 403. Bodies go out slowly, in small pieces,
/// far slower still for `/live/slow/...`.
fn serve(content: Arc<Vec<u8>>, dying_limit: u64) -> Server {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let live_bytes = Arc::new(AtomicU64::new(0));
    let dying_bytes = Arc::new(AtomicU64::new(0));
    let with_header = Arc::new(AtomicUsize::new(0));
    let asked = Arc::new(AtomicUsize::new(0));
    let (live, dying, seen, requests) = (live_bytes.clone(), dying_bytes.clone(), with_header.clone(), asked.clone());
    std::thread::spawn(move || {
        for conn in listener.incoming() {
            let Ok(mut conn) = conn else { continue };
            requests.fetch_add(1, SeqCst);
            let (content, live, dying, seen) = (content.clone(), live.clone(), dying.clone(), seen.clone());
            std::thread::spawn(move || {
                let _ = conn.set_read_timeout(Some(Duration::from_secs(10)));
                let mut buf = Vec::new();
                let mut byte = [0u8; 1];
                while !buf.ends_with(b"\r\n\r\n") {
                    match conn.read(&mut byte) {
                        Ok(1) => buf.push(byte[0]),
                        _ => return,
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                if head.to_ascii_lowercase().contains("x-streamdl-test: yes") {
                    seen.fetch_add(1, SeqCst);
                }
                let mut lines = head.lines();
                let request = lines.next().unwrap_or("");
                let mut parts = request.split(' ');
                let (method, path) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
                let range = lines
                    .filter_map(|l| l.split_once(':'))
                    .find(|(k, _)| k.eq_ignore_ascii_case("range"))
                    .and_then(|(_, v)| v.trim().strip_prefix("bytes=").map(String::from));
                let is_dying = path.starts_with("/dying/");
                let pause = Duration::from_millis(if path.starts_with("/live/slow/") { 60 } else { 5 });
                let counter = if is_dying { &dying } else { &live };
                let ok = path.starts_with("/live/") || (is_dying && counter.load(SeqCst) < dying_limit);
                if !ok {
                    let _ = conn.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                    return;
                }
                let len = content.len() as u64;
                let (from, to, status) = match range.as_deref().and_then(|r| r.split_once('-')) {
                    Some((a, b)) => {
                        let from: u64 = a.parse().unwrap_or(0);
                        let to: u64 = b.parse().unwrap_or(len - 1).min(len - 1);
                        (from, to, "206 Partial Content")
                    }
                    None => (0, len - 1, "200 OK"),
                };
                let mut header = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\nContent-Length: {}\r\nConnection: close\r\n",
                    to + 1 - from
                );
                if status.starts_with("206") {
                    header.push_str(&format!("Content-Range: bytes {from}-{to}/{len}\r\n"));
                }
                header.push_str("\r\n");
                if conn.write_all(header.as_bytes()).is_err() || method == "HEAD" {
                    return;
                }
                for chunk in content[from as usize..=to as usize].chunks(16 * 1024) {
                    if is_dying && counter.load(SeqCst) >= dying_limit {
                        return; // the link "expires" in the middle of the file
                    }
                    if conn.write_all(chunk).is_err() {
                        return;
                    }
                    counter.fetch_add(chunk.len() as u64, SeqCst);
                    std::thread::sleep(pause);
                }
            });
        }
    });
    Server { port, asked, live_bytes, dying_bytes, with_header }
}

fn test_content(len: usize) -> Arc<Vec<u8>> {
    Arc::new((0..len).map(|i| (i as u32).wrapping_mul(2_654_435_761).to_le_bytes()[1]).collect())
}

// ---- tests -------------------------------------------------------------------------------------

/// The whole path with a real file from the internet: queue -> fastdl Manager -> staging ->
/// library layout -> SQLite -> offline library -> delete.
#[test]
#[ignore = "downloads a 1 MB public test file from the internet"]
fn real_direct_download_end_to_end() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    assert!(d.list().is_empty() && !d.has_active());

    let mut meta = snapshot("tt1", "series", "Test: Show", Some(2008), Some((1, 3)), Some("Pilot"));
    meta.poster = Some("https://peach.blender.org/wp-content/uploads/bbb-splash.png".into());
    let id = start(&d, url_stream(TEST_FILE), meta.clone()).unwrap();
    assert!(d.has_active());
    let item = d.list().into_iter().find(|i| i.id == id).expect("queued");
    assert_eq!((item.title.as_str(), item.subtitle.as_str(), item.meta_id.as_str()), ("Test: Show", "S01E03 - Pilot", "tt1"));
    // The same video again: the same download.
    assert_eq!(start(&d, url_stream(TEST_FILE), meta.clone()).unwrap(), id);
    assert_eq!(d.list().len(), 1);
    assert_eq!(d.badges("tt1".into()).len(), 1);

    let t0 = Instant::now();
    wait_for("the download to finish", 180, || {
        if let Some(DownloadState::Failed) = state_of(&d, &id) {
            panic!("the download failed: {:?}", d.list()[0].error);
        }
        d.list().is_empty()
    });
    println!("downloaded {TEST_FILE_SIZE} bytes in {:?}", t0.elapsed());
    assert!(!d.has_active());

    // The file is in the layout, with the right size.
    let file = ctx.downloads_dir.join("Shows").join("Test Show (2008)").join("Season 01").join("S01E03 - Pilot.mp4");
    assert_eq!(std::fs::metadata(&file).expect("the file in the library layout").len(), TEST_FILE_SIZE);
    // SQLite and the offline library know it.
    let row = offline.db().find("tt1", "tt1:1:3").unwrap().unwrap();
    assert!(row.id == id && row.state == RowState::Completed && row.size_bytes == TEST_FILE_SIZE as i64);
    assert_eq!(row.file_path.as_deref(), Some(&*file.to_string_lossy()));
    let lib = offline.library();
    assert_eq!((lib.shows.len(), lib.movies.len()), (1, 0));
    let ep = &lib.shows[0].seasons[0].episodes[0];
    assert_eq!((ep.download_id.as_str(), ep.season, ep.episode, ep.title.as_str(), ep.size_bytes), (id.as_str(), 1, 3, "Pilot", TEST_FILE_SIZE as i64));
    assert_eq!(ep.file_path, file.to_string_lossy());
    // Staging is empty again.
    wait_for("the staging folder to be removed", 10, || !paths::staging_dir(&ctx.downloads_dir, &id).exists());
    // Badge: downloaded, with the file to play.
    let badges = d.badges("tt1".into());
    assert_eq!(badges.len(), 1);
    assert_eq!((badges[0].state, badges[0].file_path.as_deref()), (DownloadState::Completed, Some(&*file.to_string_lossy())));
    // Events: the queue (several, the last one empty) and the library.
    assert!(count(&events, |e| matches!(e, CoreEvent::DownloadsChanged { .. })) >= 2);
    assert!(count(&events, |e| matches!(e, CoreEvent::DownloadsChanged { items } if items.iter().any(|i| i.state == DownloadState::Downloading))) >= 1);
    let last_queue = events.lock().unwrap().iter().rev().find_map(|e| match e {
        CoreEvent::DownloadsChanged { items } => Some(items.len()),
        _ => None,
    });
    assert_eq!(last_queue, Some(0));
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)), 1);
    assert_eq!(refetch.calls.load(SeqCst), 0);
    // Downloading it again gives the finished download.
    assert_eq!(start(&d, url_stream(TEST_FILE), meta.clone()).unwrap(), id);
    assert!(d.list().is_empty());
    // The poster was saved next to the files (best effort: the site may be down).
    let poster = paths::poster_path(&ctx.downloads_dir, &meta);
    wait_for("the poster (or 15 s)", 16, || poster.is_file() || t0.elapsed() > Duration::from_secs(15));
    println!("poster saved: {}", poster.is_file());
    println!("storage: {} bytes used", offline.storage_stats().downloads_bytes);
    assert!(offline.storage_stats().downloads_bytes >= TEST_FILE_SIZE as i64);

    // Delete: the file, the row and the folders go.
    offline.delete(vec![id.clone()]).unwrap();
    assert!(!file.exists());
    assert!(offline.db().get(&id).unwrap().is_none());
    assert!(!ctx.downloads_dir.join("Shows").join("Test Show (2008)").exists());
    assert!(d.badges("tt1".into()).is_empty());
    d.shutdown();
}

/// A link that redirects (as many links do) is followed. Needs the internet.
#[test]
#[ignore = "downloads a 1 MB public test file from the internet through a redirect"]
fn real_download_follows_redirects() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    // The plain-http address redirects to https.
    let link = TEST_FILE.replacen("https://", "http://", 1);
    let meta = snapshot("tt2", "movie", "Big Buck Bunny", Some(2008), None, None);
    let id = start(&d, url_stream(&link), meta).unwrap();
    wait_for("the download to finish", 180, || {
        if let Some(DownloadState::Failed) = state_of(&d, &id) {
            panic!("the download failed: {:?}", d.list()[0].error);
        }
        d.list().is_empty()
    });
    let file = ctx.downloads_dir.join("Movies").join("Big Buck Bunny (2008)").join("Big Buck Bunny (2008).mp4");
    assert_eq!(std::fs::metadata(&file).unwrap().len(), TEST_FILE_SIZE);
    assert_eq!(offline.library().movies[0].file_path, file.to_string_lossy());
    d.shutdown();
}

/// The app is closed while it downloads (a computer): what arrived is kept to the last, and the
/// download goes on by itself at the next start.
#[test]
fn a_download_goes_on_after_an_orderly_stop() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    let id = start(&d, stream(StreamSource::Url { url: server.url("/live/movie.mkv") }, None), movie).unwrap();
    wait_for("a good part to arrive", 30, || item_of(&d, &id).downloaded_bytes > 5 * 1024 * 1024);
    crate::ctx::runtime().block_on(async { tokio::time::timeout(Duration::from_secs(3), d.stop()).await }).expect("it stops soon");
    let served = server.live_bytes.load(SeqCst);
    assert!(paths::staging_dir(&ctx.downloads_dir, &id).join("movie.mkv.part.meta").is_file());
    assert_eq!(offline.db().queue().unwrap()[0].state, RowState::Queued);

    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    wait_for("the download to finish", 60, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Local Movie (2020)").join("Local Movie (2020).mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content);
    let again = server.live_bytes.load(SeqCst) - served;
    assert!(again < content.len() as u64 - 4 * 1024 * 1024, "{again} bytes were asked for again");
    d.shutdown();
}

/// The computer's installations with a library on one drive have a folder there each. What they had in
/// the one of before is taken by the installation it belongs to, and nothing else is touched.
#[test]
fn unfinished_downloads_of_other_installations_are_left_alone() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let shared = tmp.path().join("StreamDL/.unfinished");
    let open = |name: &str, folder: &Path| {
        let (ctx, _) = test_ctx_config(&tmp.path().join(name), |c| {
            std::fs::create_dir_all(folder).unwrap();
            c.downloads_dir = folder.to_string_lossy().into_owned();
        });
        let offline = Offline::open(ctx.clone()).unwrap();
        (Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap(), offline)
    };
    let (d, _) = open("a", &shared);
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    let id = start(&d, stream(StreamSource::Url { url: server.url("/live/movie.mkv") }, None), movie).unwrap();
    wait_for("a good part to arrive", 30, || item_of(&d, &id).downloaded_bytes > 5 * 1024 * 1024);
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    let other = shared.join(".staging/other/film.mkv.part");
    let torrent = shared.join(".torrents").join("ab".repeat(20)).join("0");
    for file in [&other, &torrent] {
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        std::fs::write(file, b"a part").unwrap();
    }

    let (b, _) = open("b", &shared.join("b"));
    assert!(b.list().is_empty() && paths::staging_dir(&shared, &id).is_dir());
    let served = server.live_bytes.load(SeqCst);
    let (d, offline) = open("a", &shared.join("a"));
    wait_for("the download to finish", 60, || d.list().is_empty());
    let again = server.live_bytes.load(SeqCst) - served;
    assert!(again < content.len() as u64 - 4 * 1024 * 1024, "{again} bytes were asked for again");
    assert_eq!(std::fs::read(offline.library().movies[0].file_path.as_str()).unwrap(), *content);
    assert!(other.is_file() && torrent.is_file());
    b.shutdown();
    d.shutdown();
}

/// A download stays on the drive it was begun on: while that is unplugged it waits.
#[test]
fn a_download_waits_for_its_drive() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (drive, unplugged) = (tmp.path().join("drive"), tmp.path().join("unplugged"));
    std::fs::create_dir_all(&drive).unwrap();
    let open = |folder: Option<&Path>| {
        let (ctx, _) = test_ctx_config(tmp.path(), |c| {
            c.library_roots = vec![drive.to_string_lossy().into_owned(), c.downloads_dir.clone()];
            c.downloads_dir = folder.map_or(c.downloads_dir.clone(), |f| f.to_string_lossy().into_owned());
        });
        let offline = Offline::open(ctx.clone()).unwrap();
        (Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap(), offline, ctx)
    };
    let (d, ..) = open(Some(&drive));
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    let id = start(&d, stream(StreamSource::Url { url: server.url("/live/movie.mkv") }, None), movie).unwrap();
    wait_for("a good part to arrive", 30, || item_of(&d, &id).downloaded_bytes > 5 * 1024 * 1024);
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    std::fs::rename(&drive, &unplugged).unwrap();
    // (Not the bytes: what was on its way when the download stopped is counted a little later.)
    let asked = server.asked.load(SeqCst);

    let (d, offline, ctx) = open(None);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Failed));
    assert!(item_of(&d, &id).downloaded_bytes > 0);
    d.retry(id.clone());
    wait_for("the retry to end", 10, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert!(!paths::staging_dir(&ctx.downloads_dir, &id).exists() && !drive.exists());
    assert_eq!((offline.db().queue().unwrap()[0].state, server.asked.load(SeqCst)), (RowState::Queued, asked));
    // What is begun meanwhile goes elsewhere, and stays there.
    let other = start(&d, stream(StreamSource::Url { url: server.url("/live/other.mkv") }, None), snapshot("tt8", "movie", "Other", None, None, None)).unwrap();
    wait_for("a good part to arrive", 30, || item_of(&d, &other).downloaded_bytes > 5 * 1024 * 1024);
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    let served = server.live_bytes.load(SeqCst);

    std::fs::rename(&unplugged, &drive).unwrap();
    let (d, offline, _) = open(Some(&drive));
    wait_for("both to finish", 60, || d.list().is_empty());
    let again = server.live_bytes.load(SeqCst) - served;
    assert!(again < 2 * (content.len() as u64 - 4 * 1024 * 1024), "{again} bytes were asked for again");
    for m in offline.library().movies {
        assert_eq!(std::fs::read(&m.file_path).unwrap(), *content);
    }
    assert_eq!(offline.library().movies.len(), 2);
    d.shutdown();
}

/// Another stream is picked while the drive is unplugged: that one goes on when the drive is back.
#[test]
fn another_stream_picked_while_the_drive_is_away_goes_on() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (drive, unplugged) = (tmp.path().join("drive"), tmp.path().join("unplugged"));
    std::fs::create_dir_all(&drive).unwrap();
    let open = |folder: Option<&Path>| {
        let (ctx, _) = test_ctx_config(tmp.path(), |c| {
            c.library_roots = vec![drive.to_string_lossy().into_owned(), c.downloads_dir.clone()];
            c.downloads_dir = folder.map_or(c.downloads_dir.clone(), |f| f.to_string_lossy().into_owned());
        });
        let offline = Offline::open(ctx.clone()).unwrap();
        (Downloads::with_refetch(ctx, offline.clone(), fresh(None)).unwrap(), offline)
    };
    let pick = |d: &Downloads, name: &str| start(d, url_stream(&server.url(&format!("/live/{name}.mkv"))), snapshot("tt9", "movie", "Picked again", None, None, None)).unwrap();
    let (d, _) = open(Some(&drive));
    let id = pick(&d, "first");
    wait_for("a part", 30, || item_of(&d, &id).downloaded_bytes > 2 * 1024 * 1024);
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    std::fs::rename(&drive, &unplugged).unwrap();
    let (d, _) = open(None);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Failed));
    assert_eq!(pick(&d, "second"), id);
    wait_for("much of the second", 30, || item_of(&d, &id).downloaded_bytes > 14 * 1024 * 1024);
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    std::fs::rename(&unplugged, &drive).unwrap();
    let served = server.live_bytes.load(SeqCst);
    let (d, offline) = open(Some(&drive));
    wait_for("the end", 60, || d.list().is_empty());
    let again = server.live_bytes.load(SeqCst) - served;
    assert!(again < 14 * 1024 * 1024, "{again} bytes were asked for");
    assert_eq!(std::fs::read(&offline.library().movies[0].file_path).unwrap(), *content);
    d.shutdown();
}

/// The server says what the file is called: no program gets into the library under a film's name.
/// A part that an earlier version began under such a name is continued.
#[test]
fn a_file_named_like_a_program_is_a_video_in_the_library() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    let id = start(&d, stream(StreamSource::Url { url: server.url("/live/movie.exe") }, Some("movie.cmd")), movie).unwrap();
    let part = paths::staging_dir(&ctx.downloads_dir, &id).join("movie.exe.part");
    wait_for("a part under the server's name", 30, || part.is_file());
    wait_for("the download to finish", 60, || d.list().is_empty());
    assert!(offline.library().movies[0].file_path.ends_with("Local Movie (2020).mp4"), "{:?}", offline.library());
    d.shutdown();

    let (ctx, events) = test_ctx_full(&tmp.path().join("handed"), true, Some(vec![7u8; 32]), true);
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), fresh(None)).unwrap();
    start(&d, url_stream(&server.url("/live/movie.exe")), snapshot("tt1", "movie", "Handed", None, None, None)).unwrap();
    wait_for("the transfer", 10, || !transfers(&events).is_empty());
    assert!(transfers(&events)[0].staging_path.ends_with("movie.exe.bin"));
    d.shutdown();
}

/// The app ended while the finished file was being copied to the library's drive: at the next start
/// it goes there, also with no network and with a link that is dead by now.
#[test]
fn a_finished_file_goes_on_into_the_library_at_the_next_start() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    let id = start(&d, stream(StreamSource::Url { url: "http://127.0.0.1:9/movie.mkv".into() }, None), movie).unwrap();
    d.shutdown();
    let staging = paths::staging_dir(&ctx.downloads_dir, &id);
    std::fs::create_dir_all(&staging).unwrap();
    std::fs::write(staging.join("movie.mkv"), &*test_content(1024 * 1024)).unwrap();
    offline.db().set_bytes(&id, 1000, Some(1024 * 1024)).unwrap();

    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    wait_for("the move into the library", 10, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Local Movie (2020)").join("Local Movie (2020).mkv");
    assert_eq!(std::fs::metadata(&file).unwrap().len(), 1024 * 1024);
    assert!(!staging.exists() && offline.db().queue().unwrap().is_empty());
    d.shutdown();
}

/// Local server: download, pause/resume, cancel, and the queue after a restart.
#[test]
fn local_download_pause_cancel_and_restart() {
    // Larger than fastdl's first request (4 MB): downloaded in pieces, so it can be continued.
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();

    // Not downloadable: refused, nothing queued.
    let ext = stream(StreamSource::External { url: "https://example.org".into() }, None);
    let movie = snapshot("tt9", "movie", "Local Movie", Some(2020), None, None);
    assert!(matches!(start(&d, ext, movie.clone()), Err(CoreError::Unsupported { .. })));
    let torrent = stream(
        StreamSource::Torrent { info_hash: "0123456789abcdef0123456789abcdef01234567".into(), file_idx: None, trackers: vec![] },
        None,
    );
    assert!(matches!(start(&d, torrent, movie.clone()), Err(CoreError::Unsupported { .. })), "torrents are off");
    assert!(d.list().is_empty() && offline.db().queue().unwrap().is_empty());

    // Start, then pause while it runs.
    let id = start(&d, stream(StreamSource::Url { url: server.url("/live/Some.Movie.2020.1080p.mkv") }, None), movie.clone()).unwrap();
    wait_for("bytes to arrive", 30, || d.list().first().is_some_and(|i| i.downloaded_bytes > 0));
    let item = d.list().remove(0);
    assert_eq!((item.state, item.total_bytes, item.subtitle.as_str()), (DownloadState::Downloading, Some(content.len() as i64), "2020"));
    d.pause(id.clone());
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused));
    assert!(!d.has_active());
    assert_eq!(offline.db().queue().unwrap()[0].state, RowState::Paused);
    let badge = d.badges("tt9".into()).remove(0);
    assert_eq!((badge.state, badge.file_path), (DownloadState::Paused, None));
    // How far it is goes into its row once the transfer has stopped.
    std::thread::sleep(Duration::from_millis(1000));
    wait_for("the byte counts to be saved", 10, || offline.db().queue().unwrap()[0].downloaded_bytes == item_of(&d, &id).downloaded_bytes);
    let paused_at = item_of(&d, &id).downloaded_bytes;
    assert!(paused_at > 0 && paused_at < content.len() as i64);
    assert_eq!(offline.db().queue().unwrap()[0].total_bytes, Some(content.len() as i64));

    // "The app is killed and started again": the queue comes back, still paused.
    let key = item.stream_key.clone();
    assert_eq!(badge.stream_key.as_deref(), Some(key.as_str()));
    d.shutdown();
    std::thread::sleep(Duration::from_millis(800));
    drop(offline);
    // As if an older version had queued it: that one stored no stream key.
    {
        let conn = rusqlite::Connection::open(ctx.data_dir.join("streamdl.db")).unwrap();
        assert_eq!(conn.execute("UPDATE downloads SET stream_key = NULL", []).unwrap(), 1);
    }
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let items = d.list();
    assert_eq!(items.len(), 1);
    assert_eq!((items[0].id.as_str(), items[0].state, items[0].title.as_str()), (id.as_str(), DownloadState::Paused, "Local Movie"));
    std::thread::sleep(Duration::from_millis(600));
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused), "a paused download must not start by itself");
    // Its transfer has not run in this process: the numbers are the saved ones, and they stay.
    let restored = item_of(&d, &id);
    assert_eq!((restored.downloaded_bytes, restored.total_bytes), (paused_at, Some(content.len() as i64)), "byte counts after a restart");
    assert!(restored.progress > 0.0 && restored.progress < 1.0);
    assert_eq!(d.badges("tt9".into())[0].progress, restored.progress);

    // Resume: it finishes (continuing the partial file), and lands in the layout.
    let served_before = server.live_bytes.load(SeqCst);
    d.resume(id.clone());
    assert!(d.has_active());
    wait_for("the resumed download to finish", 60, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Local Movie (2020)").join("Local Movie (2020).mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content, "the file's bytes");
    let served_after = server.live_bytes.load(SeqCst) - served_before;
    println!("resume after restart: {served_before} bytes before, {served_after} after, file {}", content.len());
    assert!(served_after < content.len() as u64, "the partial file should be continued, not started again");
    assert_eq!(offline.library().movies.len(), 1);
    let badge = d.badges("tt9".into()).remove(0);
    assert_eq!(
        (badge.state, badge.stream_key.as_deref()),
        (DownloadState::Completed, Some(key.as_str())),
        "a download queued by an older version keeps its stream key when it finishes"
    );
    assert!(count(&events, |e| matches!(e, CoreEvent::OfflineLibraryChanged)) >= 1);

    // A second download, cancelled while it runs: gone from the queue, the table and the disk.
    let ep = snapshot("tt10", "series", "Local Show", None, Some((2, 5)), Some("Five"));
    let id2 = start(&d, stream(StreamSource::Url { url: server.url("/live/show.s02e05.mkv") }, None), ep).unwrap();
    assert_ne!(id2, id);
    wait_for("bytes to arrive", 30, || d.list().first().is_some_and(|i| i.downloaded_bytes > 0));
    d.cancel(id2.clone());
    assert!(d.list().is_empty() && !d.has_active());
    assert!(offline.db().get(&id2).unwrap().is_none());
    wait_for("the partial file to be deleted", 30, || !paths::staging_dir(&ctx.downloads_dir, &id2).exists());
    assert!(!ctx.downloads_dir.join("Shows").join("Local Show").join("Season 02").exists());
    d.cancel("unknown".into());
    d.pause("unknown".into());
    d.resume("unknown".into());
    d.retry("unknown".into());

    // Offline: a new download waits; back online it runs.
    ctx.set_online(false);
    d.online_changed();
    let ep = snapshot("tt10", "series", "Local Show", None, Some((2, 6)), None);
    // This one also has request headers from the addon.
    let mut with_headers = stream(StreamSource::Url { url: server.url("/live/show.s02e06.mp4") }, None);
    with_headers.headers.insert("X-StreamDL-Test".into(), "yes".into());
    assert_eq!(server.with_header.load(SeqCst), 0);
    let id3 = start(&d, with_headers, ep).unwrap();
    std::thread::sleep(Duration::from_millis(700));
    let item = d.list().remove(0);
    assert_eq!((item.state, item.error.as_deref(), item.downloaded_bytes), (DownloadState::Queued, Some("Waiting for a network connection"), 0));
    assert!(d.has_active());
    ctx.set_online(true);
    d.online_changed();
    wait_for("the download to finish once online", 60, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Shows").join("Local Show").join("Season 02").join("S02E06.mp4");
    assert!(server.with_header.load(SeqCst) >= 1, "the stream's request headers must be sent");
    assert_eq!(std::fs::metadata(&file).unwrap().len(), content.len() as u64);
    assert_eq!(d.badges("tt10".into()).iter().map(|b| (b.download_id.as_str(), b.state)).collect::<Vec<_>>(), vec![(id3.as_str(), DownloadState::Completed)]);
    d.shutdown();
}

/// A direct link that answers 403 (expired): the addon is asked again and the fresh link is
/// downloaded. With no fresh link the download fails, and `retry` tries again.
#[test]
fn expired_link_is_asked_for_again() {
    let content = test_content(600 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();

    // The addon has a fresh link.
    let refetch = fresh(Some(&server.url("/live/movie.mkv")));
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt20", "movie", "Expired", Some(1999), None, None);
    let id = start(&d, url_stream(&server.url("/dead/movie.mkv")), movie).unwrap();
    wait_for("the fresh link to be downloaded", 60, || {
        if let Some(DownloadState::Failed) = state_of(&d, &id) {
            panic!("failed: {:?}", d.list()[0].error);
        }
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 1);
    let file = ctx.downloads_dir.join("Movies").join("Expired (1999)").join("Expired (1999).mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content);
    d.shutdown();

    // The addon no longer offers it: Failed, with fastdl's reason and no link in the text.
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt21", "movie", "Gone", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/gone.mkv?sig=SECRET")), movie).unwrap();
    wait_for("the download to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    let item = d.list().remove(0);
    let error = item.error.clone().unwrap_or_default();
    println!("failure shown to the user: {error}");
    assert!(!error.is_empty() && !error.contains("SECRET") && !error.contains("gone.mkv"), "{error}");
    assert!(!d.has_active());
    assert_eq!(refetch.calls.load(SeqCst), 1);
    assert_eq!(offline.db().queue().unwrap()[0].state, RowState::Failed);
    // Retry: asks the addon again, then tries the old link once more; fails again.
    d.retry(id.clone());
    wait_for("the retry to start", 10, || refetch.calls.load(SeqCst) == 2);
    wait_for("the retry to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 2, "one question per failure, no loop");
    // A failed download is still there after a restart, and can be cancelled.
    d.shutdown();
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    assert_eq!(state_of(&d, &id), Some(DownloadState::Failed));
    assert_eq!(d.list()[0].error.as_deref(), Some(error.as_str()));
    // The user picks another stream for the failed video: the same download restarts with it.
    let movie = snapshot("tt21", "movie", "Gone", None, None, None);
    assert_eq!(start(&d, url_stream(&server.url("/live/other-release.mkv")), movie).unwrap(), id);
    assert_eq!(d.list().len(), 1);
    wait_for("the other stream to be downloaded", 60, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Gone").join("Gone.mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content);
    assert!(offline.db().queue().unwrap().is_empty());
    wait_for("the staging folder to be removed", 30, || !paths::staging_dir(&ctx.downloads_dir, &id).exists());
    d.shutdown();
}

/// The link dies in the middle of the file; the fresh link has another address but is the same
/// file (same name, size, ETag). Reports whether fastdl continues the partial file.
#[test]
fn link_expiring_mid_download_continues_from_the_fresh_link() {
    let content = test_content(16 * 1024 * 1024);
    let server = serve(content.clone(), 6 * 1024 * 1024);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(Some(&server.url("/live/movie.mkv")));
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt30", "movie", "Half Way", Some(2001), None, None);
    let id = start(&d, url_stream(&server.url("/dying/movie.mkv")), movie).unwrap();
    wait_for("the download to finish from the fresh link", 120, || {
        if let Some(DownloadState::Failed) = state_of(&d, &id) {
            panic!("failed: {:?}", d.list()[0].error);
        }
        d.list().is_empty()
    });
    let file = ctx.downloads_dir.join("Movies").join("Half Way (2001)").join("Half Way (2001).mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content, "the file's bytes after the link changed");
    let (dying, live) = (server.dying_bytes.load(SeqCst), server.live_bytes.load(SeqCst));
    println!(
        "link expired mid-download: {dying} bytes from the old link, {live} from the fresh one, file {} -> {}",
        content.len(),
        if live < content.len() as u64 { "the partial file was CONTINUED" } else { "the download RESTARTED from zero" }
    );
    assert_eq!(refetch.calls.load(SeqCst), 1);
    d.shutdown();
}

/// An addon's short clips are not the video.
#[test]
fn placeholder_clips_are_told_apart() {
    use super::queue::is_placeholder;
    const MB: u64 = 1024 * 1024;
    // Far smaller than the size the addon named.
    assert!(is_placeholder("Show.S01E03.mkv", 3 * MB, Some(1_500_000_000)));
    assert!(!is_placeholder("Show.S01E03.mkv", 1_400 * MB, Some(1_500_000_000)));
    // A small video with a small (or no) size hint is a real file.
    assert!(!is_placeholder("clip.mp4", 990_000, Some(991_017)));
    assert!(!is_placeholder("clip.mp4", 990_000, None));
    // The clips' own names, when no size is known. Never a large file.
    assert!(is_placeholder("downloading_v2.mp4", 2 * MB, None));
    assert!(is_placeholder("failed_download_v2.mp4", 2 * MB, None));
    assert!(!is_placeholder("Downloading.Nemo.2003.mkv", 2 * MB, None));
    assert!(!is_placeholder("downloading_v2.mp4", 900 * MB, None));
}

#[test]
fn sizes_in_an_addons_text() {
    use super::queue::size_in;
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    assert_eq!(size_in("Show.S01E03.1080p.H.264\n👤 12 💾 1.4 GB ⚙️ Example"), Some((1.4 * GB) as i64));
    assert_eq!(size_in("Season 1 [45 GB]\n💾 700MB"), Some(700 << 20));
    assert_eq!(size_in("Show 2.5GiB, English"), Some((2.5 * GB) as i64));
    assert_eq!(size_in("DDP5.1 1,5 gb"), Some((1.5 * GB) as i64));
    for nothing in ["", "Show.S01E03.1080p", "60 Mbps", "10 bit", "S01E02 GB", "💾"] {
        assert_eq!(size_in(nothing), None, "{nothing}");
    }
}

/// Most addons name the size in the text of the row only. It can be the size of a whole season:
/// a short episode is not taken for a clip then.
#[test]
fn a_clip_is_told_by_the_size_in_the_text() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), fresh(None)).unwrap();
    let (clip, episode) = (serve(test_content(120_000), 0), serve(test_content(12 * 1024 * 1024), 0));
    let told = |url: String, name: &str| StreamItem { description: Some("Show S01\n💾 1.4 GB".into()), ..named(&url, name, None) };
    let of = |n: i32| snapshot("tt1", "series", "Show", Some(2008), Some((1, n)), Some("Pilot"));
    let id = start(&d, told(clip.url("/live/a.mp4"), "a.mkv"), of(1)).unwrap();
    wait_for("the failure", 30, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert!(item_of(&d, &id).error.unwrap().contains("not ready yet"));
    let id = start(&d, told(episode.url("/live/b.mkv"), "b.mkv"), of(2)).unwrap();
    wait_for("the episode", 30, || state_of(&d, &id).is_none());
    d.shutdown();
}

// ---- the next stream when the picked one is of no use ------------------------------------------

fn start_best(d: &Downloads, streams: Vec<StreamItem>, m: MetaSnapshot) -> CoreResult<String> {
    crate::ctx::runtime().block_on(d.start_best(streams, m))
}

/// A stream with a name of its own (`same_stream` tells it from the others).
fn named(url: &str, name: &str, size: Option<i64>) -> StreamItem {
    StreamItem { size_bytes: size, binge_group: Some(format!("group {name}")), ..stream(StreamSource::Url { url: url.into() }, Some(name)) }
}

fn queued(ctx: &Arc<Ctx>, id: &str) -> StreamItem {
    let offline = Offline::open(ctx.clone()).unwrap();
    let row = offline.db().get(id).unwrap().unwrap();
    stored::from_json(&row.stream_json).unwrap()
}

/// A clip in place of the video, then a dead link: the third stream is downloaded, with the same
/// download id, and nothing of the clip is left.
#[test]
fn the_next_stream_takes_the_place_of_a_useless_one() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let (clip, video) = (serve(test_content(120_000), 0), serve(test_content(600_000), 0));
    let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, 3)), Some("Pilot"));
    let streams = vec![
        named(&clip.url("/live/a.mp4"), "a.mkv", Some(1_400_000_000)),
        named(&video.url("/dead/b.mkv"), "b.mkv", None),
        named(&video.url("/live/c.mkv"), "c.mkv", None),
    ];
    let id = start_best(&d, streams, meta).unwrap();
    wait_for("the third stream", 30, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    let row = offline.db().get(&id).unwrap().unwrap();
    assert!(row.state == RowState::Completed && row.size_bytes == 600_000);
    // The dead link was asked for again once; the clip was not a dead link.
    assert_eq!(refetch.calls.load(SeqCst), 1);
    assert_eq!(d.downloaded_group("tt1").as_deref(), Some("group c.mkv"));
    assert_eq!(d.downloaded_group("tt2"), None);
    // The clip never looked like a download that is nearly done.
    let full = |i: &DownloadItem| i.downloaded_bytes > 0 && i.total_bytes == Some(120_000);
    assert_eq!(count(&events, |e| matches!(e, CoreEvent::DownloadsChanged { items } if items.iter().any(full))), 0);
    d.shutdown();
}

/// A server that refuses every connection, or says that it is busy, does not hold up the next
/// stream for minutes. A stream the user picked is tried as long as before.
#[test]
fn a_server_that_is_down_does_not_hold_up_the_next_stream() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), fresh(None)).unwrap();
    let video = serve(test_content(600_000), 0);
    let nobody = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap();
    let meta = |n| snapshot("tt1", "series", "Show", Some(2008), Some((1, n)), Some("Pilot"));
    let streams = vec![named(&format!("http://{nobody}/a.mkv"), "a.mkv", None), named(&video.url("/live/b.mkv"), "b.mkv", None)];
    let begun = Instant::now();
    let id = start_best(&d, streams, meta(1)).unwrap();
    wait_for("the second stream", 130, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    println!("the second stream was there after {:.1} s", begun.elapsed().as_secs_f32());
    // (Two to three seconds. The rest is for a slow computer.)
    assert!(begun.elapsed() < Duration::from_secs(30));

    let id = start(&d, named(&format!("http://{nobody}/c.mkv"), "c.mkv", None), meta(2)).unwrap();
    std::thread::sleep(Duration::from_secs(5));
    assert_ne!(state_of(&d, &id).unwrap(), DownloadState::Failed);
    d.shutdown();
}

/// A server that takes the connection and says nothing, and an address where nobody is: each is
/// waited for once, and the addon is not asked for the same link again.
#[test]
fn a_silent_server_does_not_hold_up_the_next_stream() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), refetch.clone()).unwrap();
    let video = serve(test_content(600_000), 0);
    let mute = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let begun = Instant::now();
    let ids = [format!("http://{}/a.mkv", mute.local_addr().unwrap()), "http://192.0.2.1/a.mkv".into()].map(|url| {
        let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, url.len() as i32)), Some("Pilot"));
        start_best(&d, vec![named(&url, "a.mkv", None), named(&video.url("/live/b.mkv"), "b.mkv", None)], meta).unwrap()
    });
    for (id, limit) in [(&ids[1], 16), (&ids[0], 26)] {
        wait_for("the second stream", 130, || state_of(&d, id).is_none());
        println!("the second stream was there after {:.1} s", begun.elapsed().as_secs_f32());
        assert!(begun.elapsed() < Duration::from_secs(limit));
    }
    assert_eq!(refetch.calls.load(SeqCst), 0);
    d.shutdown();
}

/// Every stream is of no use: each is tried once, the download fails, and a retry begins with
/// the best one again. The list survives a restart.
#[test]
fn a_list_of_useless_streams_ends() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let server = serve(test_content(1000), 0);
    let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, 3)), Some("Pilot"));
    let streams = ["a.mkv", "b.mkv", "c.mkv"].map(|n| named(&server.url(&format!("/dead/{n}")), n, None)).to_vec();
    let id = start_best(&d, streams, meta).unwrap();
    wait_for("the last failure", 30, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 3);
    assert_eq!(queued(&ctx, &id).filename.as_deref(), Some("a.mkv"));
    d.shutdown();
    drop(d);

    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), refetch.clone()).unwrap();
    assert_eq!(state_of(&d, &id), Some(DownloadState::Failed));
    d.retry(id.clone());
    // One question for the user's retry, then the two others are asked for as before.
    wait_for("the list to end again", 30, || state_of(&d, &id) == Some(DownloadState::Failed) && refetch.calls.load(SeqCst) >= 6);
    assert_eq!(queued(&ctx, &id).filename.as_deref(), Some("a.mkv"));
    d.shutdown();
}

/// The user picked the stream: no other one is downloaded in its place, and a failed clip does
/// not look like a finished download.
#[test]
fn a_stream_the_user_picked_is_not_replaced() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), fresh(None)).unwrap();
    let clip = serve(test_content(120_000), 0);
    let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, 3)), Some("Pilot"));
    let id = start(&d, named(&clip.url("/live/a.mp4"), "a.mkv", Some(1_400_000_000)), meta).unwrap();
    wait_for("the failure", 30, || state_of(&d, &id) == Some(DownloadState::Failed));
    let item = item_of(&d, &id);
    assert!(item.error.unwrap().contains("not ready yet"));
    assert_eq!((item.downloaded_bytes, item.progress), (0, 0.0));
    d.shutdown();
}

/// What may take a stream's place: never the same one, and a torrent only for a torrent.
#[test]
fn a_link_is_not_replaced_by_a_torrent() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    let d = Downloads::with_refetch(ctx.clone(), Offline::open(ctx.clone()).unwrap(), fresh(None)).unwrap();
    let link = |n: &str| named(&format!("https://files.example/{n}"), n, None);
    let torrent = stream(StreamSource::Torrent { info_hash: "a".repeat(40), file_idx: None, trackers: vec![] }, Some("t.mkv"));
    let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, 3)), Some("Pilot"));
    let mut streams = vec![link("a"), link("a"), torrent, link("b"), link("b")];
    streams.extend(["c", "d", "e", "f"].map(link));
    let id = start_best(&d, streams, meta).unwrap();
    let row = Offline::open(ctx.clone()).unwrap().db().get(&id).unwrap().unwrap();
    let others: Vec<_> = stored::others_from_json(&row.stream_json).into_iter().filter_map(|s| s.filename).collect();
    assert_eq!(others, ["b", "c", "d", "e"]);
    assert!(start_best(&d, vec![], snapshot("tt9", "movie", "None", None, None, None)).is_err());
    d.shutdown();
}

/// The arrow on a stream row downloads that stream: a second, different stream of a video that
/// is already queued is refused (not silently mapped to the first one).
#[test]
fn another_stream_of_a_queued_video_is_refused() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    ctx.set_online(false);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let meta = snapshot("tt1", "series", "Show", Some(2008), Some((1, 3)), Some("Pilot"));
    let a = stream(StreamSource::Url { url: "http://127.0.0.1:9/a.mkv".into() }, Some("Show.S01E03.720p.mkv"));
    let id = start(&d, a.clone(), meta.clone()).unwrap();
    // The same stream with a newly signed link: the same download.
    let again = StreamItem { source: StreamSource::Url { url: "http://127.0.0.1:9/a.mkv?sig=2".into() }, ..a.clone() };
    assert_eq!(start(&d, again, meta.clone()).unwrap(), id);
    // Another stream of the same episode: refused, the queue is unchanged.
    let b = stream(StreamSource::Url { url: "http://127.0.0.1:9/b.mkv".into() }, Some("Show.S01E03.1080p.mkv"));
    assert!(matches!(start(&d, b, meta.clone()), Err(CoreError::InvalidInput { .. })));
    // The same file name with another size is another file, and its row has another key: it
    // is refused as well, not taken for the queued one (its row would show no download).
    let sized = StreamItem { size_bytes: Some(700_000_000), ..a.clone() };
    assert_ne!(stream_key(&sized), stream_key(&a));
    assert!(matches!(start(&d, sized, meta.clone()), Err(CoreError::InvalidInput { .. })));
    // A row that only opens a page never shares a key with a link of the same file name.
    let page = StreamItem { source: StreamSource::External { url: "http://127.0.0.1:9/a.mkv".into() }, ..a.clone() };
    assert_ne!(stream_key(&page), stream_key(&a));
    assert_eq!(d.list().len(), 1);
    d.cancel(id);
    d.shutdown();
}

#[test]
fn torrent_stream_is_queued_and_waits_for_torrents_to_be_on() {
    let tmp = tempfile::tempdir().unwrap();
    let hash = "0123456789abcdef0123456789abcdef01234567";
    let torrent = || stream(StreamSource::Torrent { info_hash: hash.into(), file_idx: Some(1), trackers: vec![] }, Some("Show.S01E01.mkv"));
    let ep = snapshot("tt40", "series", "Torrent Show", Some(2022), Some((1, 1)), Some("One"));

    let (ctx, _events) = test_ctx(tmp.path());
    ctx.set_online(false);
    ctx.set_torrent_options(torrents(true));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let id = start(&d, torrent(), ep.clone()).unwrap();
    std::thread::sleep(Duration::from_millis(600));
    let item = d.list().remove(0);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some("Waiting for a network connection")));
    assert_eq!(item.subtitle, "S01E01 - One");
    let row = offline.db().get(&id).unwrap().unwrap();
    assert!(row.stream_json.contains(hash));
    d.shutdown();

    // Restart with torrents off, after it failed for that reason with a part of the file there as
    // a plain download. The part goes, the download waits.
    offline.db().set_state(&id, RowState::Failed, Some("Torrents are off. Turn them on in Settings")).unwrap();
    let staging = paths::staging_dir(&ctx.downloads_dir, &id);
    std::fs::create_dir_all(&staging).unwrap();
    std::fs::write(staging.join("Show.S01E01.mkv.part"), b"a part").unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    ctx.set_online(false);
    ctx.set_torrent_options(torrents(false));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let item = d.list().remove(0);
    assert_eq!(item.id, id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Failed, Some("Torrents are off. Turn them on in Settings")));
    assert!(!d.has_active() && !staging.exists());
    // Turned on: it is queued again by itself.
    ctx.set_torrent_options(torrents(true));
    d.torrent_options_changed();
    assert_eq!(state_of(&d, &id), Some(DownloadState::Queued));
    assert!(d.has_active());
    d.cancel(id.clone());
    assert!(d.list().is_empty() && offline.db().queue().unwrap().is_empty());
    d.shutdown();
}

/// Paused by the user: turning torrents off and on does not start it, also with the app started in
/// between.
#[test]
fn a_paused_torrent_stays_paused_while_torrents_are_off() {
    let tmp = tempfile::tempdir().unwrap();
    let hash = "0123456789abcdef0123456789abcdef01234567";
    let torrent = stream(StreamSource::Torrent { info_hash: hash.into(), file_idx: Some(1), trackers: vec![] }, Some("Show.S01E01.mkv"));
    let ep = snapshot("tt42", "series", "Paused Show", Some(2022), Some((1, 1)), Some("One"));
    let open = |on: bool| {
        let (ctx, _events) = test_ctx(tmp.path());
        ctx.set_online(false);
        ctx.set_torrent_options(torrents(on));
        let offline = Offline::open(ctx.clone()).unwrap();
        (ctx.clone(), Downloads::with_refetch(ctx, offline, fresh(None)).unwrap())
    };
    let set = |ctx: &Ctx, d: &Downloads, on: bool| {
        ctx.set_torrent_options(torrents(on));
        d.torrent_options_changed();
    };

    let (ctx, d) = open(true);
    let id = start(&d, torrent, ep).unwrap();
    d.pause(id.clone());
    for on in [false, true, false] {
        set(&ctx, &d, on);
        assert_eq!(state_of(&d, &id), Some(DownloadState::Paused), "torrents on: {on}");
    }
    d.shutdown();
    drop(d);

    let (ctx, d) = open(false);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused), "started with torrents off");
    set(&ctx, &d, true);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused), "turned on after the start");
    assert!(!d.has_active());
    // Resumed while they are off: it says why, and goes on once they are on.
    set(&ctx, &d, false);
    d.resume(id.clone());
    let item = d.list().remove(0);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Failed, Some("Torrents are off. Turn them on in Settings")));
    set(&ctx, &d, true);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Queued));
    d.shutdown();
}

/// The storage key cannot be read at one start (the Keystore did not answer): that run cannot
/// open the stream of an unfinished download. It must leave the row and the partial file
/// alone, so that the next start, which has the key again, continues the download.
#[test]
fn a_run_without_the_storage_key_keeps_the_queue() {
    let tmp = tempfile::tempdir().unwrap();
    let hash = "0123456789abcdef0123456789abcdef01234567";
    let torrent = stream(StreamSource::Torrent { info_hash: hash.into(), file_idx: Some(1), trackers: vec![] }, Some("Show.S01E01.mkv"));
    let ep = snapshot("tt41", "series", "Kept Show", Some(2022), Some((1, 1)), Some("One"));

    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    ctx.set_torrent_options(torrents(true));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let id = start(&d, torrent.clone(), ep.clone()).unwrap();
    d.shutdown();
    drop((d, offline));
    let staging = paths::staging_dir(&ctx.downloads_dir, &id);
    std::fs::create_dir_all(&staging).unwrap();
    std::fs::write(staging.join("part"), b"what was downloaded so far").unwrap();

    // The run with no storage key: the download is not in the queue, and nothing of it is gone.
    let (keyless, _events) = test_ctx_with(tmp.path(), false, None);
    keyless.set_torrent_options(torrents(true));
    let offline = Offline::open(keyless.clone()).unwrap();
    let d = Downloads::with_refetch(keyless, offline.clone(), fresh(None)).unwrap();
    assert!(d.list().is_empty());
    assert_eq!(offline.db().queue().unwrap().len(), 1, "the row stays");
    assert!(staging.join("part").exists(), "the partial file stays");
    // Asked for again in this run, with the same stream or another one: refused, and the row of
    // the earlier run is neither replaced nor removed.
    let other = stream(StreamSource::Url { url: "https://cdn.example/Show.S01E01.mkv".into() }, Some("Show.S01E01.mkv"));
    for picked in [torrent.clone(), other] {
        let refused = start(&d, picked, ep.clone());
        assert!(matches!(refused, Err(CoreError::Storage { .. })), "{refused:?}");
    }
    assert!(d.list().is_empty());
    let rows = offline.db().queue().unwrap();
    assert_eq!(rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec![id.as_str()], "the row stays");
    assert!(staging.join("part").exists(), "the partial file stays");
    d.shutdown();
    drop((d, offline));

    // The next run has the key: the download is back, with its stream and its partial file.
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    ctx.set_torrent_options(torrents(true));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx, offline.clone(), fresh(None)).unwrap();
    let item = d.list().remove(0);
    assert_eq!((item.id.as_str(), item.state), (id.as_str(), DownloadState::Queued));
    assert!(offline.db().get(&id).unwrap().unwrap().stream_json.contains(hash));
    assert!(staging.join("part").exists());
    d.shutdown();
}

/// With no network a torrent is not looked for: the answer comes at once.
#[test]
fn a_torrent_fails_fast_with_no_network() {
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    ctx.set_torrent_options(torrents(true));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    let hash = "0123456789abcdef0123456789abcdef01234567";
    let torrent = stream(StreamSource::Torrent { info_hash: hash.into(), file_idx: Some(1), trackers: vec![] }, None);
    let started = Instant::now();
    let rt = crate::ctx::runtime();
    assert!(matches!(rt.block_on(d.resolve_stream(torrent)), Err(CoreError::Network { .. })));
    assert!(started.elapsed() < Duration::from_secs(2));
    // What needs no network still answers: a direct link.
    assert!(rt.block_on(d.resolve_stream(url_stream("http://127.0.0.1:9/a.mkv"))).is_ok());
    d.shutdown();
}

/// The supervisor looks at the Manager only while a download can change by itself: not with an
/// empty queue, not while everything waits for the network or is paused. A change wakes it.
#[test]
fn the_supervisor_sleeps_while_nothing_can_change() {
    let content = test_content(24 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    let asleep = |what: &str| {
        std::thread::sleep(Duration::from_millis(1200));
        let looks = d.looks();
        std::thread::sleep(Duration::from_millis(1200));
        assert_eq!(d.looks(), looks, "the supervisor should sleep: {what}");
    };
    asleep("the queue is empty");

    // No network: the download waits, and nothing is looked at.
    let movie = snapshot("tt45", "movie", "Sleeper", None, None, None);
    let id = start(&d, url_stream(&server.url("/live/sleeper.mkv")), movie).unwrap();
    asleep("the only download waits for the network");
    assert_eq!(item_of(&d, &id).error.as_deref(), Some(WAITING));

    // The network is back: it wakes up and follows the download.
    set_online(&ctx, &d, true);
    wait_for("bytes to arrive", 30, || item_of(&d, &id).downloaded_bytes > 0);
    let looks = d.looks();
    d.pause(id.clone());
    asleep("the only download is paused");
    assert!(d.looks() > looks, "the pause is followed until the transfer has stopped");
    let paused_at = item_of(&d, &id).downloaded_bytes;
    assert!(paused_at > 0);

    d.resume(id.clone());
    wait_for("the download to finish", 60, || d.list().is_empty());
    assert_eq!(std::fs::metadata(ctx.downloads_dir.join("Movies").join("Sleeper").join("Sleeper.mkv")).unwrap().len(), content.len() as u64);
    asleep("everything is downloaded");
    d.shutdown();
}

/// The fresh link comes with request headers of its own: they replace the old ones.
#[test]
fn a_fresh_link_brings_its_own_headers() {
    let content = test_content(300 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(Some(&server.url("/live/movie.mkv")));
    refetch.headers.lock().unwrap().insert("X-StreamDL-Test".into(), "yes".into());
    let d = Downloads::with_refetch(ctx.clone(), offline, refetch.clone()).unwrap();
    let movie = snapshot("tt44", "movie", "Fresh Headers", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/movie.mkv")), movie).unwrap();
    wait_for("the fresh link to be downloaded", 60, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 1);
    assert!(server.with_header.load(SeqCst) >= 1, "the fresh link's request headers must be sent");
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Fresh Headers").join("Fresh Headers.mkv")).unwrap(), *content);
    d.shutdown();
}

/// Retry while the addon cannot be reached although the app thinks it is online: it is asked
/// once, the old link is tried once more, and that failure ends the retry.
#[test]
fn a_retry_with_an_unreachable_addon_asks_it_once() {
    let server = serve(test_content(1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    refetch.set(Reply::Unreachable);
    let d = Downloads::with_refetch(ctx.clone(), offline, refetch.clone()).unwrap();
    let movie = snapshot("tt43", "movie", "Unreachable", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/movie.mkv")), movie).unwrap();
    wait_for("the dead link to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 1);

    d.retry(id.clone());
    wait_for("the retry to ask the addon", 10, || refetch.calls.load(SeqCst) == 2);
    wait_for("the retry to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    std::thread::sleep(Duration::from_millis(1200));
    assert_eq!(state_of(&d, &id), Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 2, "the old link's failure must not ask the addon again");
    d.shutdown();
}

fn torrents(on: bool) -> TorrentOptions {
    TorrentOptions { enabled: on, accepted: on, mobile_data: false }
}

// ---- the network goes away, the addon is asked again: the states in between ----------------------

fn item_of(d: &Downloads, id: &str) -> DownloadItem {
    d.list().into_iter().find(|i| i.id == id).expect("the download is in the queue")
}

fn set_online(ctx: &Ctx, d: &Downloads, online: bool) {
    ctx.set_online(online);
    d.online_changed();
}

const WAITING: &str = "Waiting for a network connection";

/// The app starts with no network (`BridgeConfig.online` = false): a new download and the
/// restored queue wait, nothing is requested, no retries are used up. Online: they run.
#[test]
fn an_offline_start_waits_for_the_network() {
    let content = test_content(300 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_with(tmp.path(), false, Some(vec![7u8; 32]));
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let movie = snapshot("tt40", "movie", "Offline Start", None, None, None);
    let link = server.url("/live/not-a-real-token/offline.mkv");
    let id = start(&d, url_stream(&link), movie).unwrap();
    std::thread::sleep(Duration::from_millis(700));
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some(WAITING)));
    assert!(d.has_active(), "a waiting download keeps the background work alive");

    // "The app is killed and started again", still with no network.
    d.shutdown();
    std::thread::sleep(Duration::from_millis(500));
    // The picked stream is in the database, but not readable there.
    for name in ["streamdl.db", "streamdl.db-wal"] {
        let bytes = std::fs::read(ctx.data_dir.join(name)).unwrap_or_default();
        assert!(!bytes.windows(16).any(|w| w == b"not-a-real-token"), "the link is in {name}");
    }
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    std::thread::sleep(Duration::from_millis(700));
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some(WAITING)));
    assert_eq!(server.live_bytes.load(SeqCst), 0, "nothing may be requested while offline");

    set_online(&ctx, &d, true);
    wait_for("the download to finish once online", 60, || d.list().is_empty());
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Offline Start").join("Offline Start.mkv")).unwrap(), *content);
    assert_eq!(refetch.calls.load(SeqCst), 0);
    d.shutdown();
}

/// Retry of a failed direct link with no network: it waits (the dead link is not started, the
/// addon is not "asked"), and asks the addon when the network is back.
#[test]
fn a_retry_while_offline_asks_the_addon_when_online_again() {
    let content = test_content(300 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt41", "movie", "Offline Retry", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/movie.mkv")), movie).unwrap();
    wait_for("the dead link to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 1);

    set_online(&ctx, &d, false);
    refetch.set(Reply::Link(server.url("/live/movie.mkv")));
    d.retry(id.clone());
    std::thread::sleep(Duration::from_millis(700));
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some(WAITING)));
    assert!(d.has_active());
    assert_eq!(refetch.calls.load(SeqCst), 1, "the addon cannot be asked without a network");
    // Pause and resume while it waits: still waiting, still not asked.
    d.pause(id.clone());
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused));
    d.resume(id.clone());
    assert_eq!(item_of(&d, &id).error.as_deref(), Some(WAITING));
    assert_eq!(refetch.calls.load(SeqCst), 1);

    set_online(&ctx, &d, true);
    wait_for("the fresh link to be downloaded", 60, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 2);
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Offline Retry").join("Offline Retry.mkv")).unwrap(), *content);
    d.shutdown();
}

/// Pause and resume while the addon is being asked: the answer is neither lost nor asked for
/// twice, and the dead link is not started again.
#[test]
fn pause_and_resume_while_the_addon_is_asked() {
    let content = test_content(300 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(Some(&server.url("/live/movie.mkv")));
    refetch.hold(true);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();

    // Resumed before the answer is there.
    let movie = snapshot("tt42", "movie", "Asked One", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/one.mkv")), movie).unwrap();
    wait_for("the addon to be asked", 60, || refetch.calls.load(SeqCst) == 1);
    wait_for("the state to show it", 10, || state_of(&d, &id) == Some(DownloadState::Preparing));
    d.pause(id.clone());
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused));
    d.resume(id.clone());
    assert_eq!(state_of(&d, &id), Some(DownloadState::Preparing), "resumed: it waits for the answer again");
    std::thread::sleep(Duration::from_millis(600));
    assert_eq!(state_of(&d, &id), Some(DownloadState::Preparing), "the dead link must not be started");
    refetch.hold(false);
    wait_for("the fresh link to be downloaded", 60, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 1, "one question, one answer");
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Asked One").join("Asked One.mkv")).unwrap(), *content);

    // The answer arrives while it is paused: it stays paused, and resume uses the fresh link.
    refetch.hold(true);
    let before = server.live_bytes.load(SeqCst);
    let movie = snapshot("tt43", "movie", "Asked Two", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/two.mkv")), movie).unwrap();
    wait_for("the addon to be asked", 60, || refetch.calls.load(SeqCst) == 2);
    d.pause(id.clone());
    refetch.hold(false);
    std::thread::sleep(Duration::from_millis(800));
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused));
    assert_eq!(server.live_bytes.load(SeqCst), before, "a paused download must not start");
    d.resume(id.clone());
    wait_for("the fresh link to be downloaded", 60, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 2);
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Asked Two").join("Asked Two.mkv")).unwrap(), *content);
    d.shutdown();
}

/// The network goes away while the addon is asked: the download waits for the network, it does
/// not fail. And when the addon is not reached although the app thinks it is online, the failed
/// download is tried again the next time the network comes back.
#[test]
fn a_network_drop_waits_instead_of_failing() {
    let content = test_content(300 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    refetch.set(Reply::Unreachable);
    refetch.hold(true);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();

    // Android reports "offline" while the question is on its way.
    let movie = snapshot("tt44", "movie", "Dropped One", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/one.mkv")), movie).unwrap();
    wait_for("the addon to be asked", 60, || refetch.calls.load(SeqCst) == 1);
    set_online(&ctx, &d, false);
    refetch.hold(false);
    wait_for("the download to wait for the network", 10, || item_of(&d, &id).error.as_deref() == Some(WAITING));
    std::thread::sleep(Duration::from_millis(600));
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some(WAITING)));
    assert_eq!(offline.db().queue().unwrap()[0].state, RowState::Queued, "not saved as failed");
    refetch.set(Reply::Link(server.url("/live/one.mkv")));
    set_online(&ctx, &d, true);
    wait_for("the fresh link to be downloaded", 60, || {
        assert_ne!(state_of(&d, &id), Some(DownloadState::Failed), "{:?}", d.list()[0].error);
        d.list().is_empty()
    });
    assert_eq!(refetch.calls.load(SeqCst), 2);
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Dropped One").join("Dropped One.mkv")).unwrap(), *content);

    // The addon is not reached while the app still thinks it is online: failed for now...
    refetch.set(Reply::Unreachable);
    let movie = snapshot("tt45", "movie", "Dropped Two", None, None, None);
    let id = start(&d, url_stream(&server.url("/dead/two.mkv")), movie).unwrap();
    wait_for("the download to fail", 60, || state_of(&d, &id) == Some(DownloadState::Failed));
    assert_eq!(refetch.calls.load(SeqCst), 3);
    // ... "online" told again changes nothing (no loop of questions) ...
    set_online(&ctx, &d, true);
    std::thread::sleep(Duration::from_millis(400));
    assert_eq!((state_of(&d, &id), refetch.calls.load(SeqCst)), (Some(DownloadState::Failed), 3));
    // ... and when the network has been away and comes back, the addon is asked again.
    set_online(&ctx, &d, false);
    refetch.set(Reply::Link(server.url("/live/two.mkv")));
    set_online(&ctx, &d, true);
    wait_for("the fresh link to be downloaded", 60, || d.list().is_empty());
    assert_eq!(refetch.calls.load(SeqCst), 4);
    assert_eq!(std::fs::read(ctx.downloads_dir.join("Movies").join("Dropped Two").join("Dropped Two.mkv")).unwrap(), *content);
    d.shutdown();
}

// ---- subtitles saved with a download ------------------------------------------------------------

/// A film that needs the whole line holds the downloads. A finished file that has to be copied waits
/// for the end of any film, one that is only renamed does not.
#[test]
fn downloads_make_room_for_a_film() {
    let content = test_content(8 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx_config(tmp.path(), |c| c.library_dir = Some(fake::ROOT.into()));
    let card = fake::FakeFolders::new(&tmp.path().join("card"));
    let offline = Offline::open_with(ctx.clone(), Some(card.clone())).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let play = |playing: Playing| {
        ctx.set_playing(playing);
        d.online_changed();
    };
    let id = start(&d, url_stream(&server.url("/live/one.mkv")), snapshot("tt46", "movie", "Beside One", None, None, None)).unwrap();
    let state = || {
        let item = item_of(&d, &id);
        (item.state, item.error)
    };
    let held = (DownloadState::Queued, Some("Goes on after the film".to_string()));
    play(Playing::Film);
    wait_for("it runs beside a film", 30, || item_of(&d, &id).downloaded_bytes > 0);
    play(Playing::NeedsAll);
    assert_eq!(state(), held);
    d.pause(id.clone());
    d.resume(id.clone());
    std::thread::sleep(Duration::from_millis(600));
    let sent = server.live_bytes.load(SeqCst);
    assert!(sent < content.len() as u64);
    std::thread::sleep(Duration::from_millis(600));
    assert_eq!((state(), server.live_bytes.load(SeqCst)), (held.clone(), sent));

    play(Playing::Film);
    wait_for("the whole file", 30, || item_of(&d, &id).downloaded_bytes == content.len() as i64 && state() == held);
    let on_card = card.dir.join("Movies/Beside One/Beside One.mkv");
    std::thread::sleep(Duration::from_millis(300));
    assert!(!on_card.exists() && d.has_active());
    play(Playing::Nothing);
    wait_for("the copy", 30, || d.list().is_empty());
    assert_eq!(std::fs::read(&on_card).unwrap(), *content);

    play(Playing::Film);
    offline.set_library(ctx.downloads_dir.to_string_lossy().into_owned());
    start(&d, url_stream(&server.url("/live/two.mkv")), snapshot("tt47", "movie", "Beside Two", None, None, None)).unwrap();
    wait_for("the rename", 30, || d.list().is_empty());
    // What is on the card is copied after the film.
    let mover = std::thread::spawn({ let offline = offline.clone(); move || offline.move_all().unwrap() });
    std::thread::sleep(Duration::from_millis(300));
    assert!(offline.is_moving() && on_card.exists());
    play(Playing::Nothing);
    assert_eq!((mover.join().unwrap(), on_card.exists()), (1, false));
    d.shutdown();
}

fn subtitle(lang: &str, url: String) -> SubtitleTrack {
    SubtitleTrack { id: url.clone(), lang: lang.into(), label: None, url, addon_name: "Subs".into() }
}

const SRT: &[u8] = b"1\r\n00:00:01,000 --> 00:00:02,000\r\nHello\r\n";

fn srt(line: &str) -> String {
    format!("1\r\n00:00:01,000 --> 00:00:02,000\r\n{line}\r\n")
}

/// Gives each address a subtitle of its own, which says that address. "/same/": all the same; "/page/": a page in the place
/// of it; "/dead/": nothing; "/hangs/": no answer.
struct SubtitleSite {
    port: u16,
    asked: Arc<Mutex<Vec<String>>>,
    /// Requests at a time, the most there were.
    most: Arc<AtomicUsize>,
}

impl SubtitleSite {
    fn new() -> Self {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let site = Self { port: listener.local_addr().unwrap().port(), asked: Arc::default(), most: Arc::default() };
        let (asked, most, now) = (site.asked.clone(), site.most.clone(), Arc::new(AtomicUsize::new(0)));
        std::thread::spawn(move || {
            for mut conn in listener.incoming().flatten() {
                let (asked, most, now) = (asked.clone(), most.clone(), now.clone());
                std::thread::spawn(move || {
                    let mut head = Vec::new();
                    let mut byte = [0u8; 1];
                    while !head.ends_with(b"\r\n\r\n") && conn.read(&mut byte).is_ok_and(|n| n == 1) {
                        head.push(byte[0]);
                    }
                    let path = String::from_utf8_lossy(&head).split(' ').nth(1).unwrap_or_default().to_owned();
                    asked.lock().unwrap().push(path.clone());
                    most.fetch_max(now.fetch_add(1, SeqCst) + 1, SeqCst);
                    std::thread::sleep(if path.contains("/hangs/") { Duration::from_secs(90) } else { Duration::from_millis(40) });
                    now.fetch_sub(1, SeqCst);
                    let (status, body) = match path.as_str() {
                        p if p.contains("/dead/") => ("404 Not Found", String::new()),
                        p if p.contains("/page/") => ("200 OK", "<html>Too many requests</html>".into()),
                        p if p.contains("/same/") => ("200 OK", srt("The same")),
                        p => ("200 OK", srt(p)),
                    };
                    let _ = conn.write_all(format!("HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len()).as_bytes());
                });
            }
        });
        site
    }

    fn url(&self, path: &str) -> String {
        format!("http://127.0.0.1:{}{path}", self.port)
    }

    /// The files of an addon in a language: "/<place>/<addon><n>.srt".
    fn of(&self, addon: &str, lang: &str, place: &str, count: usize) -> Vec<SubtitleTrack> {
        let one = |n| SubtitleTrack { addon_name: addon.into(), ..subtitle(lang, self.url(&format!("/{place}/{addon}-{lang}{n}.srt"))) };
        (1..=count).map(one).collect()
    }
}

#[test]
fn subtitles_are_saved_with_a_download_and_go_with_it() {
    let subs = SubtitleSite::new();
    let video = serve(test_content(4 * 1024 * 1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    *addon.subtitles.lock().unwrap() = vec![
        subtitle("spa", subs.url("/live/es.srt")),
        subtitle("eng", subs.url("/dead/en.srt")),
        subtitle("eng", subs.url("/live/1.srt")),
        subtitle("English", subs.url("/live/2.srt")),
        subtitle("en", subs.url("/live/3.srt")),
        subtitle("en", subs.url("/live/4.srt")),
    ];
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon).unwrap();
    let save = |id: &str| crate::ctx::runtime().block_on(d.save_subtitles(id, "en"));

    let show = || snapshot("tt60", "series", "Subbed", None, Some((1, 1)), None);
    let id = start(&d, url_stream(&video.url("/live/a.mkv")), show()).unwrap();
    // English only, the dead link skipped; there already while it downloads.
    assert_eq!(save(&id).unwrap(), 4);
    let saved = offline.saved_subtitles("tt60", "tt60:1:1");
    assert_eq!(saved.iter().map(|t| t.lang.as_str()).collect::<Vec<_>>(), vec!["eng", "English", "en", "en"]);
    let texts: Vec<_> = saved.iter().map(|t| std::fs::read_to_string(&t.url).unwrap()).collect();
    assert_eq!(texts, (1..5).map(|n| srt(&format!("/live/{n}.srt"))).collect::<Vec<_>>());
    assert!(saved.iter().all(|t| t.addon_name == "Subs"));
    assert!(offline.saved_subtitles("tt60", "tt60:1:2").is_empty());
    let index = std::fs::read_to_string(offline.subs_dir(&id).join("index.json")).unwrap();
    assert!(!index.contains("http"), "a link was stored: {index}");
    // Asked again: they are there.
    assert_eq!(save(&id).unwrap(), 4);

    wait_for("the download", 60, || d.list().is_empty());
    assert_eq!(offline.saved_subtitles("tt60", "tt60:1:1").len(), 4);
    offline.delete(vec![id.clone()]).unwrap();
    assert!(!offline.subs_dir(&id).exists());
    assert!(matches!(save(&id), Err(CoreError::NotFound { .. })));

    // A cancelled download takes them along too.
    let id = start(&d, url_stream(&video.url("/live/a.mkv")), show()).unwrap();
    assert_eq!(save(&id).unwrap(), 4);
    d.cancel(id.clone());
    assert!(!offline.subs_dir(&id).exists());
    d.shutdown();
}

#[test]
fn missing_subtitles_are_asked_for_again_when_the_download_is_finished() {
    let subs = serve(Arc::new(SRT.to_vec()), 0);
    let video = serve(test_content(2 * 1024 * 1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon.clone()).unwrap();
    let movie = snapshot("tt61", "movie", "Late Subs", None, None, None);
    let id = start(&d, url_stream(&video.url("/live/a.mkv")), movie).unwrap();
    // The addons have nothing yet.
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "en")).unwrap(), 0);
    *addon.subtitles.lock().unwrap() = vec![subtitle("eng", subs.url("/live/1.srt"))];
    wait_for("the subtitles", 60, || offline.saved_subtitles("tt61", "tt61").len() == 1);
    assert!(d.list().is_empty());

    // Not asked for: none are fetched.
    let movie = snapshot("tt62", "movie", "No Subs", None, None, None);
    let id = start(&d, url_stream(&video.url("/live/b.mkv")), movie).unwrap();
    wait_for("the download", 60, || d.list().is_empty());
    std::thread::sleep(Duration::from_millis(300));
    assert!(!offline.subs_dir(&id).exists());
    d.shutdown();
}

/// Several languages: each has its files, and the one that was not there at first is looked for again at the end.
#[test]
fn each_language_has_its_own_subtitles() {
    let subs = SubtitleSite::new();
    let video = serve(test_content(2 * 1024 * 1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    let english = (1..13).map(|i| subtitle("eng", subs.url(&format!("/live/en{i}.srt"))));
    *addon.subtitles.lock().unwrap() = english.clone().collect();
    addon.hold(true);
    addon.set(Reply::Link(video.url("/live/a.mkv")));
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon.clone()).unwrap();
    let id = start(&d, url_stream(&video.url("/dead/a.mkv")), snapshot("tt68", "movie", "Two Languages", None, None, None)).unwrap();
    let save = || crate::ctx::runtime().block_on(d.save_subtitles(&id, "ro,en")).unwrap();
    assert_eq!(save(), 10);
    let mut all: Vec<_> = english.collect();
    all.extend(["por", "rum", "Romanian"].map(|lang| subtitle(lang, subs.url(&format!("/live/{lang}.srt")))));
    *addon.subtitles.lock().unwrap() = all;
    addon.hold(false);
    let langs = || offline.saved_subtitles("tt68", "tt68").into_iter().map(|t| t.lang).collect::<Vec<_>>();
    wait_for("the subtitles", 60, || d.list().is_empty() && langs() == [["eng"; 10].as_slice(), &["rum", "Romanian"]].concat());
    // Nothing is missing: nothing is fetched twice.
    assert_eq!(save(), 12);
    d.shutdown();
}

/// An old file is saved in UTF-8 and out of its archive: every player shows its letters.
#[test]
fn saved_subtitles_have_the_letters_of_their_language() {
    use std::io::Write;
    let text = "1\r\n00:00:01,000 --> 00:00:02,000\r\nÎnţelegi? Şi-a pus mâna pe faţă.\r\n";
    let mut packed = flate2::write::GzEncoder::new(Vec::new(), Default::default());
    packed.write_all(&encoding_rs::WINDOWS_1250.encode(text).0).unwrap();
    let subs = serve(Arc::new(packed.finish().unwrap()), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    *addon.subtitles.lock().unwrap() = vec![subtitle("Română", subs.url("/live/1.gz"))];
    addon.hold(true);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon).unwrap();
    let id = start(&d, url_stream(&subs.url("/dead/a.mkv")), snapshot("tt69", "movie", "Old Letters", None, None, None)).unwrap();
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "ro")).unwrap(), 1);
    let saved = offline.saved_subtitles("tt69", "tt69").remove(0);
    assert_eq!(std::fs::read_to_string(&saved.url).unwrap(), text);
    assert_eq!(offline.saved_subtitle(&saved.url), Some(saved.url.clone().into()));
    assert_eq!(offline.saved_subtitle(&format!("{}/../../x", offline.subs_dir(&id).display())), None);
    assert_eq!(offline.saved_subtitle("/etc/passwd"), None);
    d.shutdown();
}

/// The stream's own files come before the addons', and a link with them keeps them in the queue.
#[test]
fn the_subtitles_of_a_stream_are_saved_first() {
    let subs = SubtitleSite::new();
    let video = serve(test_content(2 * 1024 * 1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    *addon.subtitles.lock().unwrap() = (1..5).map(|i| subtitle("eng", subs.url(&format!("/live/{i}.srt")))).collect();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon.clone()).unwrap();
    let own = |lang: &str, url: String| SubtitleTrack { addon_name: "Addon".into(), ..subtitle(lang, url) };
    let mut s = url_stream(&video.url("/live/a.mkv"));
    s.subtitles = vec![own("pol", subs.url("/live/pl.srt")), own("English", subs.url("/live/own.srt"))];
    let id = start(&d, s, snapshot("tt63", "movie", "Own Subs", None, None, None)).unwrap();
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "en")).unwrap(), 5);
    let from = |meta: &str| offline.saved_subtitles(meta, meta).into_iter().map(|t| t.addon_name).collect::<Vec<_>>();
    assert_eq!(from("tt63"), ["Addon", "Subs", "Subs", "Subs", "Subs"]);
    wait_for("the download", 60, || d.list().is_empty());
    assert_eq!(from("tt63"), ["Addon", "Subs", "Subs", "Subs", "Subs"]);

    // They could not be fetched at the start: those of the stream are asked for again at the end.
    addon.subtitles.lock().unwrap().clear();
    addon.hold(true);
    addon.set(Reply::Link(video.url("/live/b.mkv")));
    let mut s = url_stream(&video.url("/dead/b.mkv"));
    s.subtitles = vec![own("eng", subs.url("/live/own.srt"))];
    let id = start(&d, s, snapshot("tt64", "movie", "Late Own Subs", None, None, None)).unwrap();
    subs::write(&offline.subs_dir(&id), &subs::Index { language: "en".into(), files: Vec::new() }).unwrap();
    addon.hold(false);
    wait_for("the subtitles", 60, || from("tt64") == ["Addon"]);
    d.shutdown();
}

/// Ten of each language: the stream's first, then of the addons in turns. The same file counts once, and a page or a dead link
/// does not count.
#[test]
fn ten_subtitles_of_all_addons_are_saved() {
    let (one, two) = (SubtitleSite::new(), SubtitleSite::new());
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    addon.hold(true);
    let mut offered = one.of("One", "por", "live", 2);
    offered.extend(one.of("One", "pob", "live", 30));
    offered.extend(two.of("Two", "pt-BR", "same", 5));
    offered.extend(two.of("Two", "pt-BR", "page", 1));
    offered.extend(two.of("Two", "pt-BR", "dead", 1));
    offered.extend(two.of("Three", "Português (Brasil)", "live", 3));
    *addon.subtitles.lock().unwrap() = offered;
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon).unwrap();
    let mut s = url_stream("http://127.0.0.1:1/a.mkv");
    s.subtitles = two.of("Addon", "pob", "live", 2);
    let id = start(&d, s, snapshot("tt70", "movie", "Ten", None, None, None)).unwrap();
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "pt-br")).unwrap(), 10);
    let saved = offline.saved_subtitles("tt70", "tt70");
    let from: Vec<_> = saved.iter().map(|t| t.addon_name.as_str()).collect();
    assert_eq!(from[..5], ["Addon", "Addon", "One", "Two", "Three"]);
    let count = |name: &str| from.iter().filter(|f| **f == name).count();
    assert_eq!((count("Addon"), count("One"), count("Two"), count("Three")), (2, 4, 1, 3));
    assert!(saved.iter().all(|t| t.lang != "por"), "another kind of the language is only for the places that are left");
    assert!(one.most.load(SeqCst) + two.most.load(SeqCst) <= 4);
    d.shutdown();
}

/// Servers that say nothing, or are not there, hold up nobody.
#[test]
fn a_slow_server_does_not_hold_up_the_subtitles_of_another() {
    let (site, slow) = (SubtitleSite::new(), SubtitleSite::new());
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let addon = fresh(None);
    addon.hold(true);
    let gone = |n| SubtitleTrack { addon_name: "Gone".into(), ..subtitle("ron", format!("http://127.0.0.1:1/{n}.srt")) };
    *addon.subtitles.lock().unwrap() = [slow.of("Slow", "ron", "hangs", 20), (1..20).map(gone).collect(), site.of("Good", "ron", "live", 20), site.of("Good", "eng", "live", 3)].concat();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), addon).unwrap();
    let id = start(&d, url_stream("http://127.0.0.1:1/a.mkv"), snapshot("tt71", "movie", "Slow Server", None, None, None)).unwrap();
    let began = Instant::now();
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "ro,en")).unwrap(), 13);
    assert!(began.elapsed() < Duration::from_secs(12), "{:?}", began.elapsed());
    assert!(offline.saved_subtitles("tt71", "tt71").iter().all(|t| t.addon_name == "Good"));
    assert_eq!(slow.asked.lock().unwrap().len(), 2);
    d.shutdown();
}

/// The download goes on with another stream: the subtitles made for the first one do not stay.
#[test]
fn the_subtitles_go_with_their_stream() {
    let subs = serve(Arc::new(SRT.to_vec()), 0);
    let server = serve(test_content(600_000), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    refetch.hold(true);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let with = |path: &str, name: &str| {
        let mut s = named(&server.url(path), name, None);
        s.subtitles = vec![SubtitleTrack { label: Some(name.into()), ..subtitle("eng", subs.url("/live/x.srt")) }];
        s
    };
    let labels = || offline.saved_subtitles("tt65", "tt65").into_iter().filter_map(|t| t.label).collect::<Vec<_>>();
    let id = start_best(&d, vec![with("/dead/a.mkv", "a.mkv"), with("/live/b.mkv", "b.mkv")], snapshot("tt65", "movie", "Two", None, None, None)).unwrap();
    assert_eq!(crate::ctx::runtime().block_on(d.save_subtitles(&id, "en")).unwrap(), 1);
    assert_eq!(labels(), ["a.mkv"]);
    refetch.hold(false);
    wait_for("the second stream and its subtitles", 60, || d.list().is_empty() && labels() == ["b.mkv"]);
    d.shutdown();
}

/// The old stream's subtitles arrive when those of the new one are saved: they are left out.
#[test]
fn late_subtitles_of_another_stream_replace_nothing() {
    let subs = serve(Arc::new(SRT.to_vec()), 0);
    let server = serve(test_content(600_000), 0);
    let slow = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let slow_url = format!("http://{}/x.srt", slow.local_addr().unwrap());
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    refetch.hold(true);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let with = |path: &str, name: &str, url: String| {
        let mut s = named(&server.url(path), name, None);
        s.subtitles = vec![SubtitleTrack { label: Some(name.into()), ..subtitle("eng", url) }];
        s
    };
    let labels = || offline.saved_subtitles("tt66", "tt66").into_iter().filter_map(|t| t.label).collect::<Vec<_>>();
    let streams = vec![with("/dead/a.mkv", "a.mkv", slow_url), with("/live/b.mkv", "b.mkv", subs.url("/live/x.srt"))];
    let id = start_best(&d, streams, snapshot("tt66", "movie", "Slow", None, None, None)).unwrap();
    let first = std::thread::spawn({
        let (d, id) = (d.clone(), id.clone());
        move || crate::ctx::runtime().block_on(d.save_subtitles(&id, "en"))
    });
    let (mut conn, _) = slow.accept().unwrap();
    refetch.hold(false);
    wait_for("the second stream and its subtitles", 15, || d.list().is_empty() && labels() == ["b.mkv"]);
    conn.write_all(format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", SRT.len()).as_bytes()).unwrap();
    conn.write_all(SRT).unwrap();
    assert_eq!(first.join().unwrap().unwrap(), 1);
    assert_eq!(labels(), ["b.mkv"]);
    d.shutdown();
}

/// Three episodes at once: their poster is fetched once, and it is whole.
#[test]
fn a_poster_is_fetched_once_for_all_episodes() {
    let image = serve(test_content(300_000), 0);
    let video = serve(test_content(600_000), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    for episode in 1..=3 {
        let mut show = snapshot("tt67", "series", "Posters", None, Some((1, episode)), None);
        show.poster = Some(image.url("/live/poster.jpg"));
        start(&d, url_stream(&video.url(&format!("/live/{episode}.mkv"))), show).unwrap();
    }
    wait_for("the downloads", 60, || d.list().is_empty());
    let poster = offline.poster_file("tt67");
    wait_for("the poster", 10, || poster.exists());
    std::thread::sleep(Duration::from_millis(300));
    assert_eq!(std::fs::read(&poster).unwrap(), *test_content(300_000));
    assert_eq!(image.live_bytes.load(SeqCst), 300_000);
    d.shutdown();
}

// ---- external transfers (iOS) ------------------------------------------------------------------

fn transfers(events: &Events) -> Vec<Transfer> {
    engine::transfers_in(&events.lock().unwrap())
}

fn controls(events: &Events) -> Vec<(String, TransferAction)> {
    events
        .lock()
        .unwrap()
        .iter()
        .filter_map(|e| match e {
            CoreEvent::TransferControl { download_id, action } => Some((download_id.clone(), *action)),
            _ => None,
        })
        .collect()
}

/// What the app does with a transfer: downloads the URL (with the headers) to `staging_path`.
fn fetch_to_staging(ctx: &Ctx, t: &Transfer) {
    let mut req = ctx.http.get(&t.url);
    for (k, v) in &t.headers {
        req = req.header(k.as_str(), v.as_str());
    }
    let bytes = crate::ctx::runtime().block_on(async { req.send().await.unwrap().error_for_status().unwrap().bytes().await.unwrap() });
    std::fs::write(&t.staging_path, &bytes).unwrap();
}

#[test]
fn external_transfer_end_to_end() {
    let content = test_content(256 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(None);
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt30", "movie", "Handed Over", Some(2021), None, None);
    let mut s = url_stream(&server.url("/live/Handed.Over.2021.1080p.mkv"));
    s.headers = HashMap::from([("X-StreamDL-Test".to_string(), "yes".to_string())]);
    let id = start(&d, s, movie).unwrap();

    // Rust resolves the link and hands it over: Rust itself downloads nothing.
    wait_for("TransferReady", 20, || !transfers(&events).is_empty());
    let t = transfers(&events).remove(0);
    assert_eq!(t.download_id, id);
    assert_eq!(t.url, server.url("/live/Handed.Over.2021.1080p.mkv"));
    assert_eq!(t.headers.get("X-StreamDL-Test").map(String::as_str), Some("yes"));
    assert_eq!(t.expected_size, Some(content.len() as i64));
    assert!(t.staging_path.ends_with("Handed.Over.2021.1080p.mkv"), "{}", t.staging_path);
    assert!(server.live_bytes.load(SeqCst) <= 1, "only the 1-byte probe");
    assert_eq!(d.active_transfers(), vec![t.clone()]);

    // Progress reports show in the queue.
    d.transfer_progress(id.clone(), 1000, Some(content.len() as i64));
    wait_for("the progress to show", 10, || item_of(&d, &id).downloaded_bytes == 1000);
    assert_eq!(item_of(&d, &id).state, DownloadState::Downloading);

    // The app finishes: the file goes into the library like any download.
    fetch_to_staging(&ctx, &t);
    d.transfer_finished(id.clone(), t.staging_path.clone()).unwrap();
    wait_for("the download to finish", 30, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Handed Over (2021)").join("Handed Over (2021).mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content);
    assert!(d.active_transfers().is_empty());
    assert!(matches!(d.transfer_finished(id, t.staging_path), Err(CoreError::NotFound { .. })));
    assert_eq!(refetch.calls.load(SeqCst), 0);
    d.shutdown();
}

#[test]
fn external_transfer_pause_resume_fail_and_cancel() {
    let content = test_content(64 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let refetch = fresh(Some(&server.url("/live/fresh.mkv")));
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), refetch.clone()).unwrap();
    let movie = snapshot("tt31", "movie", "Controlled", None, None, None);
    let id = start(&d, url_stream(&server.url("/live/first.mkv")), movie).unwrap();
    wait_for("TransferReady", 20, || transfers(&events).len() == 1);

    // Pause: the app is told to stop (and keep its resume data). Resume: a new TransferReady.
    d.pause(id.clone());
    assert_eq!(controls(&events), vec![(id.clone(), TransferAction::Pause)]);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Paused));
    assert!(d.active_transfers().is_empty());
    d.transfer_progress(id.clone(), 5, None); // late report of the stopped task: ignored
    d.resume(id.clone());
    wait_for("TransferReady after resume", 20, || transfers(&events).len() == 2);
    assert_eq!(transfers(&events)[1].url, server.url("/live/first.mkv"));

    // A 5xx: the same link again, later (no addon question).
    d.transfer_failed(id.clone(), Some(503), "Service Unavailable".into());
    assert!(d.active_transfers().is_empty());
    assert_eq!(refetch.calls.load(SeqCst), 0);

    // A 403 (the link expired): the addon is asked, and its fresh link is handed over.
    wait_for("TransferReady after the 503", 20, || transfers(&events).len() == 3);
    d.transfer_failed(id.clone(), Some(403), "Forbidden".into());
    wait_for("the fresh link", 20, || transfers(&events).iter().any(|t| t.url.ends_with("/live/fresh.mkv")));
    assert_eq!(refetch.calls.load(SeqCst), 1);

    // Cancel: the app drops the task; the download is gone.
    d.cancel(id.clone());
    assert!(controls(&events).contains(&(id.clone(), TransferAction::Cancel)));
    assert!(d.list().is_empty());
    assert!(d.active_transfers().is_empty());
    d.shutdown();
}

#[test]
fn external_transfer_follows_redirects_and_drops_headers_across_servers() {
    let content = test_content(16 * 1024);
    let server = serve(content.clone(), 0);
    // A second server that redirects every request to the first one.
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let target = server.url("/live/Final.Name.mkv");
    std::thread::spawn(move || {
        for conn in listener.incoming() {
            let Ok(mut conn) = conn else { continue };
            let mut buf = [0u8; 4096];
            let _ = conn.read(&mut buf);
            let reply = format!("HTTP/1.1 302 Found\r\nLocation: {target}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            let _ = conn.write_all(reply.as_bytes());
        }
    });
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let mut s = url_stream(&format!("http://127.0.0.1:{port}/redirect/start"));
    s.headers = HashMap::from([("X-StreamDL-Test".to_string(), "yes".to_string())]);
    let id = start(&d, s, snapshot("tt32", "movie", "Moved", None, None, None)).unwrap();
    wait_for("TransferReady", 20, || !transfers(&events).is_empty());
    let t = transfers(&events).remove(0);
    assert_eq!((t.download_id.as_str(), t.url.as_str()), (id.as_str(), server.url("/live/Final.Name.mkv").as_str()));
    assert!(t.headers.is_empty(), "headers must not go to another server");
    assert_eq!(server.with_header.load(SeqCst), 0);
    assert!(t.staging_path.ends_with("Final.Name.mkv"));
    d.shutdown();
}

#[test]
fn external_transfer_finishing_after_a_relaunch_is_taken() {
    let content = test_content(32 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let id = start(&d, url_stream(&server.url("/live/Relaunch.mkv")), snapshot("tt33", "movie", "Relaunch", None, None, None)).unwrap();
    wait_for("TransferReady", 20, || !transfers(&events).is_empty());
    let t = transfers(&events).remove(0);
    // "The app is killed"; the background session finishes the file while it is not running.
    d.shutdown();
    std::thread::sleep(Duration::from_millis(500));
    drop(offline);

    // Relaunched (here with no network, so nothing is resolved again): the report is taken.
    let (ctx, _events) = test_ctx_full(tmp.path(), false, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    assert_eq!(d.list().len(), 1);
    assert!(d.active_transfers().is_empty());
    fetch_to_staging(&ctx, &t);
    d.transfer_finished(id.clone(), t.staging_path.clone()).unwrap();
    wait_for("the download to finish", 30, || d.list().is_empty());
    let file = ctx.downloads_dir.join("Movies").join("Relaunch").join("Relaunch.mkv");
    assert_eq!(std::fs::read(&file).unwrap(), *content);
    d.shutdown();
}

/// The app ended after its transfer was complete, before the file was in the library: it is not
/// downloaded again. Nor is one whose way into the library failed.
/// Its way into the library failed, and the same stream is picked again.
#[test]
fn a_complete_transfer_is_not_downloaded_again_when_its_stream_is_picked_again() {
    let content = test_content(256 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, events) = test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true);
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    std::fs::write(ctx.downloads_dir.join("Movies"), b"").unwrap();
    let (s, m) = (url_stream(&server.url("/live/film.mkv")), snapshot("tt35", "movie", "Picked twice", None, None, None));
    let id = start(&d, s.clone(), m.clone()).unwrap();
    wait_for("the transfer", 20, || !transfers(&events).is_empty());
    let t = transfers(&events).remove(0);
    fetch_to_staging(&ctx, &t);
    d.transfer_finished(id.clone(), t.staging_path.clone()).unwrap();
    wait_for("the move to fail", 10, || state_of(&d, &id) == Some(DownloadState::Failed));
    std::fs::remove_file(ctx.downloads_dir.join("Movies")).unwrap();
    assert_eq!(start(&d, s, m).unwrap(), id);
    wait_for("the film", 10, || d.list().is_empty());
    assert_eq!(std::fs::read(&offline.library().movies[0].file_path).unwrap(), *content);
    assert_eq!(transfers(&events).len(), 1);
    d.shutdown();
}

#[test]
fn a_complete_transfer_is_not_downloaded_again() {
    let server = serve(test_content(256 * 1024), 0);
    let tmp = tempfile::tempdir().unwrap();
    let open = |online: bool| {
        let (ctx, events) = test_ctx_full(tmp.path(), online, Some(vec![7u8; 32]), true);
        let offline = Offline::open(ctx.clone()).unwrap();
        (Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap(), offline, ctx, events)
    };
    let (d, _, ctx, events) = open(true);
    let id = start(&d, url_stream(&server.url("/live/film.mkv")), snapshot("tt30", "movie", "Whole", None, None, None)).unwrap();
    wait_for("the transfer", 20, || !transfers(&events).is_empty());
    let t = transfers(&events).remove(0);
    d.shutdown();
    std::thread::sleep(Duration::from_millis(400));
    fetch_to_staging(&ctx, &t);

    // The library cannot be used at first.
    std::fs::write(ctx.downloads_dir.join("Movies"), b"").unwrap();
    let (d, offline, ctx, events) = open(false);
    wait_for("the move to fail", 10, || state_of(&d, &id) == Some(DownloadState::Failed));
    std::fs::remove_file(ctx.downloads_dir.join("Movies")).unwrap();
    d.retry(id);
    wait_for("the library", 10, || d.list().is_empty());
    assert_eq!(offline.library().movies.len(), 1);
    assert!(transfers(&events).is_empty());
    d.shutdown();
}

// ---- in the background --------------------------------------------------------------------------

/// The system ends the app's background work: the downloads wait and say so, they are not paused,
/// and go on by themselves, also when the app was ended meanwhile. What the user paused stays paused.
#[test]
fn what_the_system_stops_is_not_paused() {
    let content = test_content(8 * 1024 * 1024);
    let server = serve(content.clone(), 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let stopped = |ctx: &Ctx, d: &Downloads, stopped: bool| {
        ctx.set_stopped_by_system(stopped);
        d.online_changed();
    };
    let movie = |n: u32| snapshot(&format!("tt6{n}"), "movie", &format!("Secret Title {n}"), None, None, None);
    let id = start(&d, url_stream(&server.url("/live/one.mkv?key=hidden")), movie(1)).unwrap();
    let other = start(&d, url_stream(&server.url("/live/two.mkv")), movie(2)).unwrap();
    d.pause(other.clone());
    wait_for("the first bytes", 30, || item_of(&d, &id).downloaded_bytes > 0);
    stopped(&ctx, &d, true);
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.error.as_deref()), (DownloadState::Queued, Some("Stopped by the system for now")));
    assert!(d.has_active(), "the background work is wanted again");
    std::thread::sleep(Duration::from_millis(700));
    let sent = server.live_bytes.load(SeqCst);
    std::thread::sleep(Duration::from_millis(500));
    assert_eq!(server.live_bytes.load(SeqCst), sent, "nothing is transferred meanwhile");
    assert!(sent < content.len() as u64);

    // The app is ended and started again.
    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    wait_for("it to go on", 30, || item_of(&d, &id).state == DownloadState::Downloading);
    stopped(&ctx, &d, true);
    assert_eq!(state_of(&d, &id), Some(DownloadState::Queued));
    stopped(&ctx, &d, false);
    wait_for("the end", 60, || d.list().len() == 1);
    assert_eq!(state_of(&d, &other), Some(DownloadState::Paused));

    d.log("the screen went off");
    let diary = d.read_log();
    assert!(diary.contains("the screen went off; ") && diary.contains("Queued (Stopped by the system for now)"), "{diary}");
    for secret in ["Secret", "127.0.0.1", "hidden", ".mkv", "Addon"] {
        assert!(!diary.contains(secret), "{secret} in the diary:\n{diary}");
    }
    d.shutdown();
}

/// A download over which nothing comes says so, with no speed and no time left; and goes on over new
/// connections as soon as those bring something.
#[test]
fn a_download_that_stands_still_says_so() {
    let size = 6 * 1024 * 1024usize;
    let mute = Arc::new(AtomicBool::new(false));
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let silent = mute.clone();
    std::thread::spawn(move || {
        for conn in listener.incoming().flatten() {
            let silent = silent.clone();
            std::thread::spawn(move || {
                let mut conn = conn;
                let mut head = Vec::new();
                let mut byte = [0u8; 1];
                while !head.ends_with(b"\r\n\r\n") {
                    if !matches!(conn.read(&mut byte), Ok(1)) {
                        return;
                    }
                    head.push(byte[0]);
                }
                let head = String::from_utf8_lossy(&head).to_ascii_lowercase();
                let (from, to) = head.split_once("bytes=").and_then(|(_, r)| r.lines().next()?.split_once('-')).unwrap();
                let (from, to): (usize, usize) = (from.parse().unwrap(), to.trim().parse::<usize>().unwrap().min(size - 1));
                let _ = write!(conn, "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes {from}-{to}/{size}\r\nConnection: close\r\n\r\n", to + 1 - from);
                for chunk in vec![7u8; to + 1 - from].chunks(8 * 1024) {
                    while silent.load(SeqCst) {
                        std::thread::sleep(Duration::from_millis(50));
                    }
                    if conn.write_all(chunk).is_err() {
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
            });
        }
    });
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    let id = start(&d, url_stream(&format!("http://127.0.0.1:{port}/one.mkv")), snapshot("tt70", "movie", "Silent One", None, None, None)).unwrap();
    wait_for("a speed", 30, || item_of(&d, &id).speed_bps > 0);
    mute.store(true, SeqCst);
    wait_for("it to say that nothing comes", 15, || item_of(&d, &id).error.as_deref() == Some("Waiting for the network"));
    let item = item_of(&d, &id);
    assert_eq!((item.state, item.speed_bps, item.eta_secs), (DownloadState::Downloading, 0, None));
    mute.store(false, SeqCst);
    wait_for("it to go on", 15, || item_of(&d, &id).error.is_none());
    wait_for("the end", 60, || d.list().is_empty());
    d.shutdown();
}

// ---- the order ----------------------------------------------------------------------------------

/// Titles as they were asked for, the episodes of each as they are watched, whatever was pressed
/// first; the first ones run. The same after the app was started again, and when some are done.
#[test]
fn downloads_go_in_order() {
    let content = test_content(40 * 1024 * 1024);
    let server = serve(content, 0);
    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    let begin = |d: &Arc<Downloads>, name: &str| {
        let (title, rest) = name.split_at(1);
        let episode = rest.split_once('x').map(|(s, e)| (s.parse().unwrap(), e.parse().unwrap()));
        let kind = if episode.is_some() { "series" } else { "movie" };
        let mut meta = snapshot(&format!("tt8{title}"), kind, name, None, episode, None);
        meta.video_id = format!("tt8{name}");
        start(d, url_stream(&server.url(&format!("/live/slow/{name}.mkv"))), meta).unwrap()
    };
    let names = |d: &Arc<Downloads>| d.list().iter().map(|i| i.video_id[3..].to_string()).collect::<Vec<_>>();
    let ids: Vec<String> = ["a1x3", "f", "a2x1", "a0x1", "a1x2", "b1x1", "a1x10"].iter().map(|n| begin(&d, n)).collect();
    let order = ["a1x2", "a1x3", "a1x10", "a2x1", "a0x1", "f", "b1x1"];
    assert_eq!(names(&d), order);
    let runs = |d: &Arc<Downloads>| d.list().iter().filter(|i| i.state == DownloadState::Downloading).map(|i| i.video_id[3..].to_string()).collect::<Vec<_>>();
    wait_for("the first three to run", 20, || runs(&d) == ["a1x2", "a1x3", "a1x10"]);
    // An earlier episode that is asked for later goes first, and the last one makes room for it.
    begin(&d, "a1x1");
    wait_for("it to go first", 20, || runs(&d) == ["a1x1", "a1x2", "a1x3"]);
    // A paused one lets the next go on.
    let a12 = ids[4].clone();
    d.pause(a12.clone());
    wait_for("the next to take its place", 20, || runs(&d) == ["a1x1", "a1x3", "a1x10"]);
    d.resume(a12);
    wait_for("it to be back", 20, || runs(&d) == ["a1x1", "a1x2", "a1x3"]);

    crate::ctx::runtime().block_on(d.stop());
    drop(d);
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline, fresh(None)).unwrap();
    assert_eq!(names(&d), ["a1x1", "a1x2", "a1x3", "a1x10", "a2x1", "a0x1", "f", "b1x1"]);
    // The series keeps its place when its first episodes are gone.
    for name in ["a1x1", "a1x2", "a1x3"] {
        let id = d.list().iter().find(|i| i.video_id == format!("tt8{name}")).unwrap().id.clone();
        d.cancel(id);
    }
    begin(&d, "a1x4");
    assert_eq!(names(&d), ["a1x4", "a1x10", "a2x1", "a0x1", "f", "b1x1"]);
    d.shutdown();
}

#[test]
fn hls_vod_downloads_as_ts_with_limits_and_is_rejected_for_external_transfers() {
    let seg: Vec<u8> = (0..10 * 188).map(|k| if k % 188 == 0 { 0x47 } else { (k * 13) as u8 }).collect();
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let seg_data = seg.clone();
    std::thread::spawn(move || {
        for conn in listener.incoming().flatten() {
            let seg = seg_data.clone();
            std::thread::spawn(move || {
                let mut conn = conn;
                let mut head = Vec::new();
                let mut byte = [0u8; 1];
                while !head.ends_with(b"\r\n\r\n") {
                    if !matches!(conn.read(&mut byte), Ok(1)) {
                        return;
                    }
                    head.push(byte[0]);
                }
                let line = String::from_utf8_lossy(&head);
                let path = line.lines().next().and_then(|l| l.split_whitespace().nth(1)).unwrap_or("/");
                let (kind, body): (&str, Vec<u8>) = match path {
                    "/master.m3u8" => (
                        "application/vnd.apple.mpegurl",
                        b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080\nv1080.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720\nv720.m3u8\n".to_vec(),
                    ),
                    "/v720.m3u8" => (
                        "application/vnd.apple.mpegurl",
                        b"#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\ns0.ts\n#EXTINF:2.0,\ns1.ts\n#EXT-X-ENDLIST\n".to_vec(),
                    ),
                    "/s0.ts" | "/s1.ts" => ("video/mp2t", seg),
                    _ => ("text/plain", Vec::new()),
                };
                let status = if body.is_empty() { "404 Not Found" } else { "200 OK" };
                let _ = write!(
                    conn,
                    "HTTP/1.1 {status}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = conn.write_all(&body);
            });
        }
    });

    let tmp = tempfile::tempdir().unwrap();
    let (ctx, _events) = test_ctx(tmp.path());
    let offline = Offline::open(ctx.clone()).unwrap();
    let d = Downloads::with_refetch(ctx.clone(), offline.clone(), fresh(None)).unwrap();
    let mut stream = url_stream(&format!("http://127.0.0.1:{port}/master.m3u8"));
    stream.filename = Some("Show.mkv".into());
    let meta = snapshot("tt90", "movie", "Hls Film", Some(2026), None, None);
    crate::ctx::runtime()
        .block_on(d.start_best_limited(vec![stream.clone()], meta.clone(), 720, Some(1_000_000)))
        .unwrap();
    wait_for("hls download to finish", 30, || d.list().is_empty());
    let saved = offline.library().movies;
    assert_eq!(saved.len(), 1);
    assert!(saved[0].file_path.ends_with(".ts"), "expected .ts, got {}", saved[0].file_path);
    let data = std::fs::read(&saved[0].file_path).unwrap();
    assert_eq!(data.len(), seg.len() * 2);
    assert_eq!(&data[..seg.len()], seg.as_slice());
    assert_eq!(&data[seg.len()..], seg.as_slice());
    d.shutdown();

    // External transfers (iOS) must reject HLS playlists before queueing.
    let tmp2 = tempfile::tempdir().unwrap();
    let (ctx2, _events2) = test_ctx_full(tmp2.path(), true, Some(vec![7u8; 32]), true);
    let offline2 = Offline::open(ctx2.clone()).unwrap();
    let d2 = Downloads::with_refetch(ctx2.clone(), offline2, fresh(None)).unwrap();
    let err = crate::ctx::runtime().block_on(d2.start_best_limited(vec![stream], meta, 720, None)).unwrap_err();
    assert!(err.to_string().contains("only be played"), "{err}");
    d2.shutdown();
}
