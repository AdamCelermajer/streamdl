//! The built-in torrent engine against a made-up torrent on this machine: a seeder (the library
//! itself, sharing files of numbers) and a tracker that knows only it. No internet.

use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::SocketAddr;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::SeqCst};

use async_trait::async_trait;
use librqbit::spawn_utils::BlockingSpawner;
use librqbit::{CreateTorrentOptions, ListenerOptions};

use super::*;
use crate::downloads::{Downloads, Refetch};
use crate::offline::tests::{snapshot, test_ctx, test_ctx_full, Events};
use crate::offline::Offline;

#[cfg(target_os = "linux")]
mod big;

const PIECE: u32 = 64 * 1024;

struct NoAddon;

#[async_trait]
impl Refetch for NoAddon {
    async fn refetch(&self, _: &StreamItem) -> CoreResult<StreamItem> {
        Err(CoreError::not_found("no longer offered"))
    }
}

fn block_on<T>(f: impl std::future::Future<Output = T>) -> T {
    runtime().block_on(f)
}

fn wait_for(what: &str, mut f: impl FnMut() -> bool) {
    let start = Instant::now();
    while !f() {
        assert!(start.elapsed() < Duration::from_secs(30), "timed out waiting for: {what}");
        std::thread::sleep(Duration::from_millis(20));
    }
}

/// The bytes of a made-up file: every file and every place is different.
fn content(file: usize, len: usize) -> Vec<u8> {
    let mut out = vec![0u8; len];
    for (i, c) in out.chunks_mut(8).enumerate() {
        let mut z = ((file as u64) << 40 | i as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15);
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        c.copy_from_slice(&(z ^ (z >> 27)).to_le_bytes()[..c.len()]);
    }
    out
}

/// Somebody who shares a torrent, and the tracker that tells about them.
struct Seeder {
    session: Arc<Session>,
    handle: Arc<ManagedTorrent>,
    tracker: String,
    asked: Arc<AtomicUsize>,
    _dir: tempfile::TempDir,
}

impl Seeder {
    /// `bps`: at most this many bytes per second.
    fn new(files: &[(&str, usize)], bps: Option<u32>) -> Seeder {
        Self::with_pieces(files, bps, PIECE)
    }

    fn with_pieces(files: &[(&str, usize)], bps: Option<u32>, piece: u32) -> Seeder {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("Pack");
        for (i, (name, len)) in files.iter().enumerate() {
            let path = root.join(name);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(path, content(i, *len)).unwrap();
        }
        let asked = Arc::new(AtomicUsize::new(0));
        let (session, handle, port) = block_on(async {
            let options = CreateTorrentOptions { name: Some("Pack"), trackers: vec![], piece_length: Some(piece) };
            let torrent = librqbit::create_torrent(&root, options, &BlockingSpawner::new(2)).await.unwrap().as_bytes().unwrap();
            let session = Session::new_with_opts(
                dir.path().to_path_buf(),
                SessionOptions {
                    dht: None,
                    disable_trackers: true,
                    listen: Some(ListenerOptions { listen_addr: ([127, 0, 0, 1], 0).into(), ipv4_only: true, ..Default::default() }),
                    ratelimits: LimitsConfig { upload_bps: bps.and_then(NonZeroU32::new), download_bps: None },
                    http_client: Some(fastdl::net::client_builder().build().unwrap()),
                    ..Default::default()
                },
            )
            .await
            .unwrap();
            let options = AddTorrentOptions { overwrite: true, output_folder: Some(root.to_string_lossy().into_owned()), ..Default::default() };
            let handle = session.add_torrent(AddTorrent::from_bytes(torrent), Some(options)).await.unwrap().into_handle().unwrap();
            handle.wait_until_initialized().await.unwrap();
            assert!(handle.stats().finished, "the seeder has everything");
            let port = session.listen_addr().unwrap().port();
            (session, handle, port)
        });
        let tracker = tracker(vec![([127, 0, 0, 1], port).into()], asked.clone());
        Seeder { session, handle, tracker, asked, _dir: dir }
    }

    /// The place of a file in the torrent's own list (not that of `new`).
    fn index(&self, name: &str) -> usize {
        self.handle.with_metadata(|m| m.file_infos.iter().position(|f| f.relative_filename.ends_with(name)).unwrap()).unwrap()
    }

    fn stream(&self, name: &str, video_id: &str) -> StreamItem {
        stream(&self.handle.info_hash().as_string(), Some(self.index(name) as i32), Some(name), &self.tracker, video_id)
    }

    fn sent(&self) -> u64 {
        self.handle.stats().uploaded_bytes
    }

    fn people(&self) -> usize {
        self.handle.stats().live.map(|l| l.snapshot.peer_stats.live as usize).unwrap_or(0)
    }

    fn stop(&self) {
        block_on(self.session.stop());
    }
}

fn stream(hash: &str, index: Option<i32>, name: Option<&str>, tracker: &str, video_id: &str) -> StreamItem {
    StreamItem {
        id: "s1".into(),
        name: Some("Addon\n1080p".into()),
        description: None,
        source: StreamSource::Torrent { info_hash: hash.into(), file_idx: index, trackers: vec![tracker.into()] },
        filename: name.map(String::from),
        size_bytes: None,
        headers: HashMap::new(),
        binge_group: None,
        addon_url: "https://addon.example/manifest.json".into(),
        addon_name: "Addon".into(),
        kind: "series".into(),
        meta_id: "tt1".into(),
        video_id: video_id.into(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    }
}

/// A tracker that always names the same people.
fn tracker(people: Vec<SocketAddr>, asked: Arc<AtomicUsize>) -> String {
    tracker_every(600, people, asked)
}

/// ...and wants to be asked again after so many seconds.
fn tracker_every(seconds: u32, people: Vec<SocketAddr>, asked: Arc<AtomicUsize>) -> String {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let url = format!("http://{}/announce", listener.local_addr().unwrap());
    std::thread::spawn(move || {
        for conn in listener.incoming().flatten() {
            let mut conn = conn;
            let _ = conn.set_read_timeout(Some(Duration::from_secs(5)));
            let mut head = Vec::new();
            let mut byte = [0u8];
            while !head.ends_with(b"\r\n\r\n") && matches!(conn.read(&mut byte), Ok(1)) {
                head.push(byte[0]);
            }
            asked.fetch_add(1, SeqCst);
            let mut body = format!("d8:intervali{seconds}e5:peers{}:", people.len() * 6).into_bytes();
            for p in &people {
                if let SocketAddr::V4(p) = p {
                    body.extend_from_slice(&p.ip().octets());
                    body.extend_from_slice(&p.port().to_be_bytes());
                }
            }
            body.push(b'e');
            let _ = conn.write_all(format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len()).as_bytes());
            let _ = conn.write_all(&body);
        }
    });
    url
}

fn rules() -> Rules {
    Rules {
        public: false,
        silence: Duration::from_secs(4),
        give_up: Duration::from_secs(12),
        linger: Duration::from_millis(300),
        idle_player: Duration::from_secs(5),
        idle_session: Duration::from_secs(600),
        tick: Duration::from_millis(100),
        spare_bytes: MB,
        part_bytes: MB / 2,
        ..Default::default()
    }
}

struct App {
    ctx: Arc<Ctx>,
    downloads: Arc<Downloads>,
    offline: Arc<Offline>,
    events: Events,
}

fn options() -> TorrentOptions {
    TorrentOptions { enabled: true, accepted: true, mobile_data: false }
}

fn app(root: &Path, rules: Rules) -> App {
    app_on(test_ctx(root), rules)
}

fn app_on((ctx, events): (Arc<Ctx>, Events), rules: Rules) -> App {
    ctx.set_torrent_options(options());
    let offline = Offline::open(ctx.clone()).unwrap();
    let downloads = Downloads::with_rules(ctx.clone(), offline.clone(), Arc::new(NoAddon), rules).unwrap();
    App { ctx, downloads, offline, events }
}

impl App {
    fn torrents(&self) -> &Arc<Torrents> {
        self.downloads.torrents()
    }

    fn close(self) {
        self.downloads.shutdown();
        block_on(self.torrents().stop());
    }

    fn start(&self, s: &StreamItem, episode: i32) -> String {
        let meta = snapshot("tt1", "series", "The Show", Some(2019), Some((1, episode)), None);
        block_on(self.downloads.start(s.clone(), meta)).unwrap()
    }

    fn item(&self, id: &str) -> Option<DownloadItem> {
        self.downloads.list().into_iter().find(|i| i.id == id)
    }

    /// The finished file of an episode.
    fn finished(&self, video_id: &str) -> Option<std::path::PathBuf> {
        let badge = self.downloads.badges("tt1".into()).into_iter().find(|b| b.video_id == video_id)?;
        badge.file_path.map(Into::into)
    }

    fn folder(&self, s: &StreamItem) -> std::path::PathBuf {
        let StreamSource::Torrent { info_hash, .. } = &s.source else { unreachable!() };
        self.torrents().folders.of(info_hash)
    }

    fn is_open(&self) -> bool {
        !self.torrents().lock().slots.is_empty()
    }
}

/// One request; returns the status, the headers (lower case) and the body.
fn get(url: &str, method: &str, range: Option<&str>) -> (u16, String, Vec<u8>) {
    let rest = url.strip_prefix("http://").unwrap();
    let (host, path) = rest.split_once('/').unwrap();
    let mut conn = std::net::TcpStream::connect(host).unwrap();
    conn.set_read_timeout(Some(Duration::from_secs(20))).unwrap();
    let range = range.map(|r| format!("Range: {r}\r\n")).unwrap_or_default();
    conn.write_all(format!("{method} /{path} HTTP/1.1\r\nHost: {host}\r\n{range}\r\n").as_bytes()).unwrap();
    let mut all = Vec::new();
    let _ = conn.read_to_end(&mut all);
    let end = all.windows(4).position(|w| w == b"\r\n\r\n").expect("an answer") + 4;
    let head = String::from_utf8_lossy(&all[..end]).to_lowercase();
    let status = head.split(' ').nth(1).unwrap().parse().unwrap();
    (status, head, all[end..].to_vec())
}

const FILES: &[(&str, usize)] = &[
    ("Show.S01E01.mkv", 3_000_001),
    ("Show.S01E02.mkv", 5_000_003),
    ("Show.S01E03.mkv", 2_000_005),
    ("readme.txt", 1000),
];

#[test]
fn a_video_is_watched_while_it_arrives() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    assert_eq!(app.downloads.torrent_status(&s), None);
    let video = block_on(app.downloads.resolve_stream(s.clone())).unwrap();
    assert!(video.url.starts_with("http://127.0.0.1:") && video.url.ends_with("/video.mkv") && video.headers.is_empty());
    assert!(!format!("{video:?}", video = video.url).contains("S01E02"), "no file name in the address");
    let status = app.downloads.torrent_status(&s).unwrap();
    assert!(status.found && status.people == 1, "{status:?}");
    assert!(status.size == 5_000_003 && (1..=status.size).contains(&status.loaded) && (1..=status.loaded).contains(&status.ahead), "{status:?}");

    // What a player asks for.
    let want = content(1, 5_000_003);
    let (code, head, body) = get(&video.url, "HEAD", None);
    assert_eq!((code, body.len()), (200, 0));
    assert!(head.contains("content-length: 5000003\r\n") && head.contains("accept-ranges: bytes\r\n") && head.contains("content-type: video/x-matroska\r\n"), "{head}");
    let (code, head, body) = get(&video.url, "GET", Some("bytes=4000000-4000999"));
    assert_eq!(code, 206);
    assert!(head.contains("content-range: bytes 4000000-4000999/5000003\r\n") && head.contains("content-length: 1000\r\n"), "{head}");
    assert!(body == want[4_000_000..4_001_000]);
    let (code, _, body) = get(&video.url, "GET", Some("bytes=-10"));
    assert!(code == 206 && body == want[want.len() - 10..]);
    let (code, head, _) = get(&video.url, "GET", Some("bytes=5000003-"));
    assert!(code == 416 && head.contains("content-range: bytes */5000003\r\n"), "{head}");
    let (code, _, body) = get(&video.url, "GET", None);
    assert!(code == 200 && body == want, "the whole video, {} bytes", body.len());
    // All of it is there: what follows on what was read last is the rest of the file.
    get(&video.url, "GET", Some("bytes=1000000-1000999"));
    let status = app.downloads.torrent_status(&s).unwrap();
    assert_eq!((status.loaded, status.ahead, status.size), (5_000_003, 5_000_003 - 1_001_000, 5_000_003));
    assert_eq!(status.start, 1.);

    // Nobody else gets it: another path, or another method.
    let wrong = video.url.replace("/video.mkv", "9/video.mkv");
    assert_eq!(get(&wrong, "GET", None).0, 404);
    let secret = video.url.split('/').nth(3).unwrap();
    assert_eq!(get(&video.url.replace(secret, "0123456789abcdef0123456789abcdef"), "GET", None).0, 404);
    assert_eq!(get(&video.url, "POST", None).0, 400);

    // Watched to the end: soon nothing is connected any more, and the data is gone.
    let folder = app.folder(&s);
    assert!(folder.is_dir());
    app.downloads.release_stream("https://other.example/x.mkv", true);
    assert_eq!(get(&video.url, "HEAD", None).0, 200);
    app.downloads.release_stream(&video.url, true);
    assert_eq!(get(&video.url, "HEAD", None).0, 404);
    wait_for("the torrent is closed", || !app.is_open() && !folder.exists());
    wait_for("the seeder is alone", || seeder.people() == 0);
    assert_eq!(app.downloads.torrent_status(&s), None);
    app.close();
}

/// The only one who shares it is found and lost again in the moment the torrent opens, before
/// anything of it is asked for: it must be called back. (Many times: it is a matter of milliseconds.)
#[test]
fn it_starts_every_time() {
    let seeder = Seeder::new(FILES, None);
    let mut slow = Vec::new();
    for i in 0..8 {
        let tmp = tempfile::tempdir().unwrap();
        let app = app(tmp.path(), rules());
        let s = seeder.stream(FILES[i % 3].0, "tt1:1:1");
        let begun = Instant::now();
        let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap_or_else(|e| panic!("round {i}: {e}")).url;
        slow.push(begun.elapsed());
        assert_eq!(get(&url, "GET", Some("bytes=0-9")).0, 206);
        app.close();
    }
    slow.sort();
    assert!(slow[slow.len() - 1] < Duration::from_secs(3), "{slow:?}");
}

/// Episodes of one torrent, one after the other: the next one is asked for before the first is over.
#[test]
fn the_next_episode_of_the_same_torrent() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let (one, two) = (seeder.stream("Show.S01E01.mkv", "tt1:1:1"), seeder.stream("Show.S01E02.mkv", "tt1:1:2"));
    let first = block_on(app.downloads.resolve_stream(one.clone())).unwrap().url;
    assert!(get(&first, "GET", None).2 == content(0, 3_000_001));
    let second = block_on(app.downloads.resolve_stream(two.clone())).unwrap().url;
    let data = |s: &StreamItem, name: &str| app.folder(s).join(seeder.index(name).to_string());
    assert!(data(&one, "Show.S01E01.mkv").is_file());

    // The first one was watched to its end: only its data goes, the second one plays on.
    app.downloads.release_stream(&first, true);
    // (A piece of both episodes can bring a bit of the first one back.)
    let left = || on_disk(&data(&one, "Show.S01E01.mkv"));
    wait_for("the data of the first episode is gone", || left() <= 2 * PIECE as u64);
    assert!(get(&second, "GET", None).2 == content(1, 5_000_003));
    // (Windows counts a file that was just given back as large for a moment.)
    wait_for("the data of the first episode stays away", || left() <= 2 * PIECE as u64);

    // It can be watched again.
    let again = block_on(app.downloads.resolve_stream(one.clone())).unwrap().url;
    assert!(get(&again, "GET", None).2 == content(0, 3_000_001));

    // Both watched to the end: nothing stays.
    app.downloads.release_stream(&again, true);
    app.downloads.release_stream(&second, true);
    let folder = app.folder(&one);
    wait_for("the torrent is closed", || !app.is_open() && !folder.exists());
    app.close();
}

/// What a file takes on the disk, without its holes.
fn on_disk(path: &Path) -> u64 {
    std::fs::metadata(path).map_or(0, |m| fastdl::platform::allocated(path, &m))
}

/// The player that closes late must not end the video of the one that was opened after it.
#[test]
fn each_player_has_its_own_address() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E01.mkv", "tt1:1:1");
    let first = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    let second = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert_ne!(first, second);
    app.downloads.release_stream(&first, false);
    std::thread::sleep(Duration::from_millis(800));
    assert_eq!(get(&second, "GET", Some("bytes=0-9")).0, 206);
    assert_eq!(get(&first, "GET", None).0, 404);
    // Not watched to the end: the data stays, and the next time needs no tracker.
    app.downloads.release_stream(&second, false);
    wait_for("the torrent is closed", || !app.is_open());
    assert!(app.folder(&s).join("info.torrent").is_file());
    app.close();

    // The next start keeps it too (it was watched just now)...
    let sent = seeder.sent();
    let app = self::app(tmp.path(), rules());
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    let (code, _, body) = get(&url, "GET", None);
    assert!(code == 200 && body == content(0, 3_000_001));
    let again = seeder.sent() - sent;
    assert!(again < 1_500_000, "most of it was still there, {again} bytes were sent again");
    let folder = app.folder(&s);
    app.close();
    // ...but not forever.
    let app = self::app(tmp.path(), Rules { keep_watched: Duration::ZERO, ..rules() });
    wait_for("old data is removed", || !folder.exists());
    app.close();
}

/// A player that is paused for long: the torrent is closed, and opened again when it reads on.
#[test]
fn a_paused_player_needs_nobody() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { idle_player: Duration::from_millis(700), ..rules() });
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert_eq!(get(&url, "GET", Some("bytes=0-99")).0, 206);
    wait_for("the torrent is closed", || !app.is_open());
    wait_for("the seeder is alone", || seeder.people() == 0);
    let (code, _, body) = get(&url, "GET", Some("bytes=3000000-"));
    assert!(code == 206 && body == content(1, 5_000_003)[3_000_000..]);
    app.close();
}

/// An iPhone stops the app and takes its connections. The player and a download go on where they were.
#[test]
fn it_goes_on_after_the_app_was_stopped() {
    let seeder = Seeder::new(FILES, Some(1_500_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    let id = app.start(&seeder.stream("Show.S01E01.mkv", "tt1:1:1"), 1);
    assert_eq!(get(&url, "GET", Some("bytes=0-99999")).2, content(1, 5_000_003)[..100_000]);
    wait_for("the download has begun", || app.item(&id).is_some_and(|i| i.downloaded_bytes > 0));
    let session = || block_on(async { app.torrents().session.lock().await.as_ref().map(Arc::as_ptr) });
    let before = session();

    // Nothing has happened: nothing is made anew.
    block_on(app.torrents().wake_up());
    assert_eq!(session(), before);

    // As if nobody had looked for a minute, in the middle of an answer.
    let answer = std::thread::spawn({
        let url = url.clone();
        move || get(&url, "GET", Some("bytes=100000-")).2
    });
    std::thread::sleep(Duration::from_millis(300));
    let naps = app.torrents().lock().naps;
    app.torrents().lock().naps += 1;
    block_on(app.torrents().wake_up());
    assert_eq!(app.torrents().lock().naps, naps + 1);
    assert_ne!(session(), before, "the library was started anew");
    let part = answer.join().unwrap();
    assert!(part.len() < 4_900_003, "the old connection has ended");
    assert!(part == content(1, 5_000_003)[100_000..100_000 + part.len()]);
    let (code, _, rest) = get(&url, "GET", Some(&format!("bytes={}-", 100_000 + part.len())));
    assert!(code == 206 && rest == content(1, 5_000_003)[100_000 + part.len()..]);
    wait_for("the download is finished", || app.finished("tt1:1:1").is_some());
    assert!(std::fs::read(app.finished("tt1:1:1").unwrap()).unwrap() == content(0, 3_000_001));
    app.close();
}

/// Time that passed while the app was stopped is not time in which nobody answered.
#[test]
fn a_stopped_app_notices_that_time_has_passed() {
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { asleep: Duration::from_secs(5), ..rules() });
    let t = app.torrents();
    assert_eq!((t.naps(), t.naps()), (0, 0));
    // (Without a torrent nobody looks, and nothing has to go on.)
    t.lock().looked -= Duration::from_secs(60);
    assert_eq!(t.naps(), 0);
    {
        let mut st = t.lock();
        st.kept = true;
        st.looked -= Duration::from_secs(60);
    }
    assert_eq!((t.naps(), t.naps()), (1, 1));
    app.close();
}

/// The system has closed the port of the server on this device: the player finds it at the same address again.
#[test]
fn the_address_of_a_video_stays() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let url = block_on(app.downloads.resolve_stream(seeder.stream("Show.S01E03.mkv", "tt1:1:3"))).unwrap().url;
    let server = app.torrents().server.get().unwrap();
    assert!(block_on(server.is_there()));
    assert!(!block_on(server.open_again()));
    assert!(block_on(server.is_there()));
    let (code, _, body) = get(&url, "GET", None);
    assert!(code == 200 && body == content(2, 2_000_005));
    app.close();
}

/// The player of a computer takes the bytes without the server on this device.
#[test]
#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn a_player_without_the_server() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { idle_player: Duration::from_millis(700), ..rules() });
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    let want = content(1, 5_000_003);
    assert!(is_ours(&url) && !is_ours(&url.replace("/video", "9/video").replace("127.0.0.1", "127.0.0.2")));
    let video = read(&url).unwrap();
    assert_eq!(video.len(), Some(5_000_003));
    let check = |from: usize, n: usize| {
        assert!(video.seek(from as u64));
        let mut got = Vec::new();
        let mut buf = vec![0; 100_000];
        while got.len() < n {
            let k = video.read(&mut buf);
            assert!(k > 0, "{k} at {}", from + got.len());
            got.extend_from_slice(&buf[..k as usize]);
        }
        assert!(got[..n] == want[from..from + n], "at {from}");
    };
    check(0, 200_000);
    check(4_900_000, 100_003);
    assert_eq!(video.read(&mut [0; 10]), 0);
    check(200_000, 1_000_000);
    // Paused for long: the torrent is closed, and opened again when it reads on.
    wait_for("the torrent is closed", || !app.is_open());
    check(3_000_000, 500_000);
    assert!(app.is_open());
    // Given back: it ends, wherever it is.
    app.downloads.release_stream(&url, false);
    assert_eq!(video.read(&mut [0; 10]), -1);
    assert!(read(&url).is_none());
    wait_for("the torrent is closed", || !app.is_open());
    app.close();
}

/// Whoever sends goes away: at the start that is an error, in the middle the player waits until it is closed.
#[test]
#[cfg(not(any(target_os = "android", target_os = "ios")))]
fn a_player_without_the_server_waits() {
    let seeder = Seeder::new(&[("Movie.mkv", 40_000_000)], Some(3_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { silence: Duration::from_millis(500), ..rules() });
    let url = block_on(app.downloads.resolve_stream(seeder.stream("Movie.mkv", "tt1"))).unwrap().url;
    let video = read(&url).unwrap();
    assert!(video.read(&mut [0; 1000]) > 0);
    seeder.stop();
    assert!(video.seek(36_000_000));
    let closes = {
        let video = video.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_secs(3));
            video.cancel();
        })
    };
    let begun = Instant::now();
    assert_eq!(video.read(&mut [0; 1000]), -1);
    assert!(begun.elapsed() > Duration::from_millis(2800), "{:?}", begun.elapsed());
    closes.join().unwrap();
    let late = read(&url).unwrap();
    assert!(late.seek(36_000_000));
    assert_eq!(late.read(&mut [0; 1000]), -1);
    app.close();
}

/// The second time nobody has to name the people who sent it the first time.
#[test]
fn people_are_known_the_second_time() {
    let seeder = Seeder::new(&[("Movie.mkv", 3_000_000)], None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let mut s = seeder.stream("Movie.mkv", "tt1");
    let watch = |s: &StreamItem| {
        let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
        assert_eq!(get(&url, "GET", None).2, content(0, 3_000_000));
        app.downloads.release_stream(&url, true);
        wait_for("the torrent to close", || !app.is_open() && app.torrents().lock().closing.is_empty());
    };
    watch(&s);
    assert!(!app.folder(&s).exists(), "it was watched to its end");
    let nobody = Arc::new(AtomicUsize::new(0));
    s.source = StreamSource::Torrent {
        info_hash: seeder.handle.info_hash().as_string(),
        file_idx: Some(0),
        trackers: vec![tracker(vec![], nobody)],
    };
    watch(&s);

    // Torrents are turned off: nothing about them stays.
    let file = app.ctx.data_dir.join("torrent-people");
    assert!(file.exists());
    app.ctx.set_torrent_options(TorrentOptions { enabled: false, accepted: false, mobile_data: false });
    app.downloads.torrent_options_changed();
    assert!(!file.exists());
    app.close();
}

#[test]
fn nobody_shares_it() {
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { silence: Duration::from_secs(1), give_up: Duration::from_secs(3), ..rules() });
    let asked = Arc::new(AtomicUsize::new(0));
    let s = stream("00112233445566778899aabbccddeeff00112233", Some(0), None, &tracker(vec![], asked.clone()), "tt1:1:1");
    let started = Instant::now();
    match block_on(app.downloads.resolve_stream(s.clone())) {
        Err(CoreError::Network { reason }) => assert!(reason.contains("Nobody is sharing"), "{reason}"),
        _ => panic!("nobody has it"),
    }
    assert!(started.elapsed() < Duration::from_secs(3) && asked.load(SeqCst) > 0);
    wait_for("the search is over", || !app.is_open());

    // The user closed the sheet: the search ends at once.
    let me = app.downloads.clone();
    let search = runtime().spawn({
        let s = s.clone();
        async move { me.resolve_stream(s).await }
    });
    wait_for("it is looked for", || app.is_open());
    assert_eq!(app.downloads.torrent_status(&s), Some(TorrentStatus { found: false, people: 0, speed_bps: 0, loaded: 0, ahead: 0, start: 0., size: 0 }));
    search.abort();
    wait_for("the search is over", || !app.is_open());

    // A download says that it waits, then why it failed.
    let id = app.start(&s, 1);
    wait_for("it says what it waits for", || app.item(&id).unwrap().error.as_deref() == Some("Waiting for people who share this"));
    assert_eq!(app.item(&id).unwrap().state, DownloadState::Preparing);
    wait_for("it fails", || app.item(&id).unwrap().state == DownloadState::Failed);
    assert!(app.item(&id).unwrap().error.unwrap().contains("Nobody is sharing"));
    assert!(!app.is_open() || { wait_for("closed", || !app.is_open()); true });
    // A retry looks again.
    app.downloads.retry(id.clone());
    wait_for("it is looked for again", || app.is_open());
    app.downloads.cancel(id);
    wait_for("cancelled", || !app.is_open());
    app.close();
}

/// A tracker that says "ask again at once" is not asked without a pause.
#[test]
fn a_tracker_is_not_asked_all_the_time() {
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { silence: Duration::from_secs(2), ..rules() });
    let asked = Arc::new(AtomicUsize::new(0));
    let s = stream("00112233445566778899aabbccddeeff00112233", Some(0), None, &tracker_every(0, vec![], asked.clone()), "tt1:1:1");
    assert!(block_on(app.downloads.resolve_stream(s)).is_err());
    let asked = asked.load(SeqCst);
    assert!((1..=3).contains(&asked), "asked {asked} times");
    app.close();
}

/// Another app has the port that was used last time: torrents work all the same.
#[test]
fn the_last_port_is_taken() {
    let tmp = tempfile::tempdir().unwrap();
    let start = || async {
        let mut dht = directory(tmp.path());
        // (Nobody on the internet is asked in the tests.)
        dht.bootstrap_addrs = Some(vec![]);
        dht.persistence.as_mut().unwrap().dump_interval = Some(Duration::from_millis(50));
        let http_client = Some(fastdl::net::client_builder().build().unwrap());
        let options = SessionOptions { dht: Some(dht), http_client, ..Default::default() };
        Session::new_with_opts(tmp.path().to_path_buf(), options).await.map_err(|e| format!("{e:#}"))
    };
    block_on(async {
        let first = start().await.unwrap();
        while !tmp.path().join("torrent-dht.json").exists() {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        first.stop().await;
        let saved: serde_json::Value = serde_json::from_slice(&std::fs::read(tmp.path().join("torrent-dht.json")).unwrap()).unwrap();
        let port = saved["addr"].as_str().unwrap().parse::<SocketAddr>().unwrap().port();
        let _other = std::net::UdpSocket::bind(("0.0.0.0", port)).unwrap();
        start().await.expect("it starts").stop().await;
    });
}

/// Whoever sends goes away while the video plays: the player gets an error it can act on, and
/// the next request finds out sooner.
#[test]
fn the_only_seeder_leaves() {
    let seeder = Seeder::new(&[("Movie.mkv", 40_000_000)], Some(3_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { silence: Duration::from_secs(2), ..rules() });
    let s = seeder.stream("Movie.mkv", "tt1");
    let url = block_on(app.downloads.resolve_stream(s)).unwrap().url;
    assert_eq!(get(&url, "GET", Some("bytes=0-999")).0, 206);
    seeder.stop();
    let started = Instant::now();
    let (code, _, body) = get(&url, "GET", Some("bytes=30000000-"));
    assert!((code == 503 || code == 206) && body.len() < 10_000_000, "{code}, {} bytes", body.len());
    assert!(started.elapsed() < Duration::from_secs(12));
    let (code, ..) = get(&url, "GET", Some("bytes=36000000-"));
    assert_eq!(code, 503);
    app.close();
}

#[test]
fn downloads_end_in_the_library() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let two = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let id = app.start(&two, 2);
    assert_eq!(app.item(&id).unwrap().stream_key, stream_key(&two));
    wait_for("episode 2", || app.finished("tt1:1:2").is_some());
    let file = app.finished("tt1:1:2").unwrap();
    assert!(file.ends_with("Shows/The Show (2019)/Season 01/S01E02.mkv"), "{file:?}");
    assert!(std::fs::read(&file).unwrap() == content(1, 5_000_003));
    // Only that file was fetched, nothing of the torrent is left, nobody is connected.
    assert!(seeder.sent() < 5_600_000, "{}", seeder.sent());
    let folder = app.folder(&two);
    wait_for("the torrent is closed", || !app.is_open() && !folder.exists());
    wait_for("the seeder is alone", || seeder.people() == 0);
    assert_eq!(app.offline.storage_stats().downloads_bytes, 5_000_003);

    // Two episodes of the same torrent at once, one of them already begun by watching it.
    let one = seeder.stream("Show.S01E01.mkv", "tt1:1:1");
    let three = seeder.stream("Show.S01E03.mkv", "tt1:1:3");
    let url = block_on(app.downloads.resolve_stream(three.clone())).unwrap().url;
    let id3 = app.start(&three, 3);
    app.start(&one, 1);
    wait_for("episode 1", || app.finished("tt1:1:1").is_some());
    assert!(std::fs::read(app.finished("tt1:1:1").unwrap()).unwrap() == content(0, 3_000_001));
    // Episode 3 is still being watched: the file stays where the player reads it.
    wait_for("all of episode 3 is there", || app.item(&id3).is_some_and(|i| i.downloaded_bytes == 2_000_005));
    std::thread::sleep(Duration::from_millis(700));
    assert!(app.finished("tt1:1:3").is_none());
    assert_eq!(app.item(&id3).unwrap().state, DownloadState::Downloading);
    let (code, _, body) = get(&url, "GET", None);
    assert!(code == 200 && body == content(2, 2_000_005));
    app.downloads.release_stream(&url, false);
    wait_for("episode 3", || app.finished("tt1:1:3").is_some());
    assert!(std::fs::read(app.finished("tt1:1:3").unwrap()).unwrap() == content(2, 2_000_005));
    wait_for("nothing is left", || !app.is_open() && !folder.exists());
    assert!(!app.downloads.has_active());
    assert!(app.events.lock().unwrap().iter().any(|e| matches!(e, CoreEvent::OfflineLibraryChanged)));
    app.close();
}

/// Large pieces on a slow line: nothing is finished for seconds, but it is seen that it arrives.
/// An iPhone downloads links in a session of the system, and torrents here.
#[test]
fn an_iphone_downloads_both() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app_on(test_ctx_full(tmp.path(), true, Some(vec![7u8; 32]), true), rules());
    // (Nobody answers there: it stays in the queue.)
    let link = StreamItem { source: StreamSource::Url { url: "http://127.0.0.1:9/film.mkv".into() }, ..seeder.stream("Show.S01E01.mkv", "tt1:1:1") };
    let linked = app.start(&link, 1);
    let id = app.start(&seeder.stream("Show.S01E02.mkv", "tt1:1:2"), 2);
    wait_for("the torrent's download", || app.finished("tt1:1:2").is_some());
    assert!(std::fs::read(app.finished("tt1:1:2").unwrap()).unwrap() == content(1, 5_000_003));
    assert!(app.item(&id).is_none() && app.item(&linked).is_some());
    assert!(app.downloads.active_transfers().iter().all(|t| t.download_id != id));
    app.downloads.cancel(linked);
    app.close();
}

#[test]
fn how_far_the_start_is() {
    let seeder = Seeder::with_pieces(&[("Film.mkv", 12_000_000)], Some(1_500_000), 4 << 20);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Film.mkv", "tt9");
    let me = app.downloads.clone();
    let opening = runtime().spawn({
        let s = s.clone();
        async move { me.resolve_stream(s).await }
    });
    let mut seen = vec![];
    wait_for("the first piece", || {
        if let Some(status) = app.downloads.torrent_status(&s).filter(|t| t.found && t.loaded == 0) {
            seen.push((status.start, status.speed_bps));
        }
        opening.is_finished()
    });
    block_on(opening).unwrap().unwrap();
    assert!(seen.windows(2).all(|w| w[0].0 <= w[1].0), "never less: {seen:?}");
    assert!(seen.iter().any(|(start, _)| (0.1..0.9).contains(start)), "{seen:?}");
    let last = seen.last().unwrap();
    assert!(last.0 > 0.5 && last.1 > 200_000, "{last:?}");
}

/// Watched for a while, closed, then downloaded: what was kept for watching goes too.
#[test]
fn a_watched_video_is_downloaded() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert_eq!(get(&url, "GET", Some("bytes=0-9")).0, 206);
    app.downloads.release_stream(&url, false);
    wait_for("the torrent is closed", || !app.is_open());
    let folder = app.folder(&s);
    assert!(folder.join("watched").is_file());
    app.start(&s, 2);
    wait_for("the video", || app.finished("tt1:1:2").is_some());
    assert!(std::fs::read(app.finished("tt1:1:2").unwrap()).unwrap() == content(1, 5_000_003));
    wait_for("nothing is left", || !app.is_open() && !folder.exists());
    app.close();
}

/// Paused, resumed, and the app restarted in the middle: nothing is fetched twice.
#[test]
fn a_download_goes_on_where_it_was() {
    const LEN: usize = 24_000_000;
    let seeder = Seeder::new(&[("Movie.mkv", LEN)], Some(6_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Movie.mkv", "tt1:1:1");
    let id = app.start(&s, 1);
    let at = |app: &App, n: i64| app.item(&id).is_some_and(|i| i.state == DownloadState::Downloading && i.downloaded_bytes > n);
    wait_for("some of it", || at(&app, 4_000_000));
    let i = app.item(&id).unwrap();
    assert!(i.total_bytes == Some(LEN as i64) && i.progress > 0.1 && i.progress < 0.9, "{}", i.progress);
    app.downloads.pause(id.clone());
    assert_eq!(app.item(&id).unwrap().state, DownloadState::Paused);
    wait_for("nobody is connected while it is paused", || seeder.people() == 0 && !app.is_open());
    let asked = seeder.asked.load(SeqCst);
    app.downloads.resume(id.clone());
    wait_for("more of it", || at(&app, 9_000_000));
    assert!(seeder.asked.load(SeqCst) > asked);
    app.close();

    let app = self::app(tmp.path(), rules());
    assert!(app.item(&id).unwrap().downloaded_bytes > 4_000_000, "the numbers of the last run are shown");
    wait_for("the video", || app.finished("tt1:1:1").is_some());
    assert!(std::fs::read(app.finished("tt1:1:1").unwrap()).unwrap() == content(0, LEN));
    assert!(seeder.sent() < LEN as u64 * 13 / 10, "sent {} for {LEN}", seeder.sent());
    app.close();
}

/// The saved list of files is damaged: it is fetched again, what had arrived of the video is not.
#[test]
fn damaged_details_do_not_cost_what_has_arrived() {
    const LEN: usize = 24_000_000;
    let seeder = Seeder::new(&[("Movie.mkv", LEN)], Some(8_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Movie.mkv", "tt1:1:1");
    let id = app.start(&s, 1);
    wait_for("more than half of it", || app.item(&id).is_some_and(|i| i.downloaded_bytes > 14_000_000));
    app.downloads.pause(id.clone());
    wait_for("it is closed", || !app.is_open());
    std::fs::write(app.folder(&s).join("info.torrent"), b"damaged").unwrap();
    app.downloads.resume(id.clone());
    wait_for("the video", || app.finished("tt1:1:1").is_some());
    assert!(std::fs::read(app.finished("tt1:1:1").unwrap()).unwrap() == content(0, LEN));
    assert!(seeder.sent() < LEN as u64 * 13 / 10, "sent {} for {LEN}", seeder.sent());
    app.close();
}

/// Nobody has the video, but another file of the torrent arrives all the time: the player is told.
#[test]
fn a_video_that_nobody_has_is_not_waited_for_without_end() {
    let seeder = Seeder::new(&[("Show.S01E01.mkv", 40_000_000), ("Show.S01E02.mkv", 5_000_003)], Some(2_000_000));
    let missing = seeder.index("Show.S01E02.mkv");
    seeder.handle.forget_files(&HashSet::from([missing])).unwrap();
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { silence: Duration::from_secs(2), ..rules() });
    let id = app.start(&seeder.stream("Show.S01E01.mkv", "tt1:1:1"), 1);
    wait_for("the other one arrives", || app.item(&id).is_some_and(|i| i.downloaded_bytes > 1_000_000));
    let started = Instant::now();
    let missing = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let watched = block_on(async { tokio::time::timeout(Duration::from_secs(15), app.downloads.resolve_stream(missing)).await });
    assert!(watched.expect("an answer").is_err());
    assert!(started.elapsed() >= Duration::from_secs(3), "{:?}", started.elapsed());
    assert_eq!(app.item(&id).unwrap().state, DownloadState::Downloading, "the other one goes on");
    app.close();
}

/// Two episodes of one torrent, begun on two drives: both get into the library.
#[cfg(target_os = "linux")]
#[test]
fn one_torrent_on_two_drives() {
    use std::os::unix::fs::MetadataExt;
    let (near, far) = (tempfile::tempdir().unwrap(), tempfile::tempdir_in("/dev/shm").unwrap());
    let drive_of = |p: &Path| std::fs::metadata(p).unwrap().dev();
    if drive_of(near.path()) == drive_of(far.path()) {
        return;
    }
    let seeder = Seeder::new(&[("Show.S01E01.mkv", 12_000_000), ("Show.S01E02.mkv", 12_000_001)], Some(6_000_000));
    let (drive, away) = (far.path().join("drive"), far.path().join("away"));
    std::fs::create_dir_all(&drive).unwrap();
    let open = |plugged: bool| {
        let (ctx, events) = crate::offline::tests::test_ctx_config(near.path(), |c| {
            c.library_dir = Some(near.path().join("library").to_string_lossy().into_owned());
            c.library_roots = vec![drive.to_string_lossy().into_owned(), c.downloads_dir.clone()];
            if plugged {
                c.downloads_dir = drive.to_string_lossy().into_owned();
            }
        });
        ctx.set_torrent_options(options());
        let offline = Offline::open(ctx.clone()).unwrap();
        let downloads = Downloads::with_rules(ctx.clone(), offline.clone(), Arc::new(NoAddon), rules()).unwrap();
        App { ctx, downloads, offline, events }
    };
    let begin = |app: &App, n: i32| {
        let id = app.start(&seeder.stream(&format!("Show.S01E0{n}.mkv"), &format!("tt1:1:{n}")), n);
        wait_for("some of it", || app.item(&id).is_some_and(|i| i.downloaded_bytes > 2_000_000));
    };
    let stop = |app: App| block_on(app.downloads.stop());
    let app = open(true);
    begin(&app, 1);
    stop(app);
    std::fs::rename(&drive, &away).unwrap();
    let app = open(false);
    begin(&app, 2);
    stop(app);
    std::fs::rename(&away, &drive).unwrap();

    let app = open(true);
    wait_for("both", || app.downloads.list().is_empty());
    for (n, len) in [(1, 12_000_000), (2, 12_000_001)] {
        assert!(std::fs::read(app.finished(&format!("tt1:1:{n}")).unwrap()).unwrap() == content(n - 1, len));
    }
    let empty = |root: &Path| std::fs::read_dir(root.join(".torrents")).is_ok_and(|mut d| d.next().is_none());
    wait_for("nothing is left of the torrent", || empty(&drive) && empty(&near.path().join("Downloads")));
    app.close();
}

/// Paused while it is copied to the other drive: nothing is left of the copy.
#[test]
fn a_copy_to_another_drive_can_be_stopped() {
    let tmp = tempfile::tempdir().unwrap();
    let store = super::store::Store::new(tmp.path().to_path_buf(), MB);
    std::fs::write(tmp.path().join("3"), content(0, 5_000_000)).unwrap();
    let to = tmp.path().join("staging/film.mkv");
    let stop = std::sync::atomic::AtomicBool::new(true);
    assert!(store.copy_out(3, &to, &stop).is_err());
    assert!(!to.parent().unwrap().exists());
    stop.store(false, SeqCst);
    store.copy_out(3, &to, &stop).unwrap();
    assert!(std::fs::read(&to).unwrap() == content(0, 5_000_000) && tmp.path().join("3").exists());
    assert_eq!(std::fs::read_dir(to.parent().unwrap()).unwrap().count(), 1);
}

#[test]
fn a_cancelled_download_leaves_nothing() {
    let seeder = Seeder::new(&[("Movie.mkv", 30_000_000)], Some(4_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Movie.mkv", "tt1:1:1");
    let id = app.start(&s, 1);
    wait_for("some of it", || app.item(&id).is_some_and(|i| i.downloaded_bytes > 2_000_000));
    wait_for("its room is counted", || app.offline.storage_stats().downloads_bytes > 1_000_000);
    app.downloads.cancel(id);
    wait_for("it is gone", || !app.is_open() && !app.folder(&s).exists());
    wait_for("no room is used", || app.offline.storage_stats().downloads_bytes == 0);
    app.close();
}

#[test]
fn downloads_wait_for_wifi() {
    let seeder = Seeder::new(&[("Movie.mkv", 30_000_000)], Some(4_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let metered = |on: bool| {
        app.ctx.set_metered(on);
        app.downloads.online_changed();
    };
    metered(true);
    let s = seeder.stream("Movie.mkv", "tt1:1:1");
    let id = app.start(&s, 1);
    let state = || app.item(&id).map(|i| (i.state, i.error)).unwrap();
    let waits = (DownloadState::Queued, Some("Waiting for Wi-Fi".to_string()));
    assert_eq!(state(), waits);
    std::thread::sleep(Duration::from_millis(600));
    assert!(state() == waits && !app.is_open());

    metered(false);
    wait_for("it runs on Wi-Fi", || app.item(&id).unwrap().downloaded_bytes > 1_000_000);
    metered(true);
    assert_eq!(state(), waits);
    wait_for("nobody is connected on mobile data", || seeder.people() == 0);
    // No network at all is another reason, and comes back to this one.
    app.ctx.set_online(false);
    app.downloads.online_changed();
    assert_eq!(state(), (DownloadState::Queued, Some("Waiting for a network connection".to_string())));
    app.ctx.set_online(true);
    app.downloads.online_changed();
    assert_eq!(state(), waits);
    // Paused and resumed by the user: it still waits.
    app.downloads.pause(id.clone());
    app.downloads.resume(id.clone());
    wait_for("it waits again", || state() == waits);

    // Allowed on mobile data.
    app.ctx.set_torrent_options(TorrentOptions { mobile_data: true, ..options() });
    app.downloads.torrent_options_changed();
    wait_for("it runs on mobile data", || app.item(&id).unwrap().state == DownloadState::Downloading);
    app.close();
}

/// The storage was full (or refused a write) while a video was watched: once there is room again
/// the next try works, also at once.
#[test]
fn a_video_can_be_watched_again_after_a_write_failed() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules { linger: Duration::from_secs(60), ..rules() });
    let s = seeder.stream("Show.S01E01.mkv", "tt1:1:1");
    // Nothing can be written there: a folder has the name of the file.
    let in_the_way = app.folder(&s).join(seeder.index("Show.S01E01.mkv").to_string());
    // (Marked as watched, else the tidying at the start may remove it.)
    app.torrents().folders.mark_watched(in_the_way.parent().unwrap().file_name().unwrap().to_str().unwrap());
    std::fs::create_dir_all(&in_the_way).unwrap();
    assert!(block_on(app.downloads.resolve_stream(s.clone())).is_err());
    std::fs::remove_dir(&in_the_way).unwrap();
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert!(get(&url, "GET", None).2 == content(0, 3_000_001));

    // The same in the middle of a video: the address the player has works again.
    let file = seeder.index("Show.S01E01.mkv");
    let store = app.torrents().clone();
    let ready = block_on(store.lease(&hash_of(&seeder.handle.info_hash().as_string()).unwrap(), &[], Duration::ZERO).ready(Duration::from_secs(1)));
    let Ok(ready) = ready else { panic!("it is open") };
    ready.store.delete(file).unwrap();
    ready.handle.forget_files(&HashSet::from([file])).unwrap();
    std::fs::create_dir(&in_the_way).unwrap();
    // (The connection just ends.)
    assert!(std::panic::catch_unwind(|| get(&url, "GET", None)).map_or(true, |(_, _, body)| body.len() < 3_000_001));
    std::fs::remove_dir(&in_the_way).unwrap();
    assert!(get(&url, "GET", None).2 == content(0, 3_000_001));
    app.close();
}

#[test]
fn the_way_can_be_changed() {
    let seeder = Seeder::new(&[("Movie.mkv", 30_000_000)], Some(4_000_000));
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let set = |o: TorrentOptions| {
        app.ctx.set_torrent_options(o);
        app.downloads.torrent_options_changed();
    };
    let s = seeder.stream("Movie.mkv", "tt1:1:1");
    // The notice was not accepted yet.
    set(TorrentOptions { accepted: false, ..options() });
    assert!(app.ctx.torrents_usable());
    assert!(matches!(block_on(app.downloads.resolve_stream(s.clone())), Err(CoreError::Unsupported { .. })));
    let meta = snapshot("tt1", "series", "The Show", Some(2019), Some((1, 1)), None);
    assert!(matches!(block_on(app.downloads.start(s.clone(), meta)), Err(CoreError::Unsupported { .. })));

    set(options());
    let id = app.start(&s, 1);
    wait_for("it runs", || app.item(&id).unwrap().downloaded_bytes > 1_000_000);
    // Turned off: it cannot go on.
    set(TorrentOptions { enabled: false, ..options() });
    assert!(!app.ctx.torrents_usable());
    let i = app.item(&id).unwrap();
    assert!(i.state == DownloadState::Failed && i.error.unwrap().contains("Torrents are off"));
    wait_for("nobody is connected", || seeder.people() == 0);
    // And back.
    set(options());
    wait_for("it runs again", || app.item(&id).unwrap().state == DownloadState::Downloading);
    app.close();
}

/// Room for a video is made by deleting what was only watched.
#[test]
fn what_was_watched_makes_room() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E01.mkv", "tt1:1:1");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    // Not while it is open.
    let t = app.torrents().clone();
    t.sweep(0);
    assert_eq!(get(&url, "GET", Some("bytes=0-9")).0, 206);
    app.downloads.release_stream(&url, false);
    wait_for("the torrent is closed", || !app.is_open());
    let folder = app.folder(&s);
    t.sweep(100 * MB);
    std::thread::sleep(Duration::from_millis(200));
    assert!(folder.exists());
    match block_on(t.make_room(u64::MAX / 2, 0)) {
        Err(m) => assert!(m.contains("Not enough free space"), "{m}"),
        Ok(()) => panic!("no disk is that big"),
    }
    assert!(!folder.exists());
    app.close();
}

/// A disk of this size that has only the torrents.
fn small_disk(bytes: u64, spare_bytes: u64) -> (Rules, Arc<AtomicU64>) {
    let disk = Arc::new(AtomicU64::new(bytes));
    (Rules { spare_bytes, disk: Some(disk.clone()), ..rules() }, disk)
}

/// What was watched takes at most a quarter of the room until it is deleted.
#[test]
fn a_small_disk_keeps_little() {
    let seeder = Seeder::new(&[("Movie.mkv", 3_000_000)], None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Movie.mkv", "tt1");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert_eq!(get(&url, "GET", None).0, 200);
    app.downloads.release_stream(&url, false);
    let folder = app.folder(&s);
    app.close();
    for (disk, stays) in [(13 * MB, true), (11 * MB, false)] {
        let app = self::app(tmp.path(), small_disk(disk, MB).0);
        std::thread::sleep(Duration::from_millis(300));
        wait_for("the torrents were looked through", || app.torrents().lock().closing.is_empty());
        assert_eq!(folder.exists(), stays, "{disk}");
        app.close();
    }
}

fn is_same(url: &str, film: &[u8], bytes: std::ops::Range<usize>) -> bool {
    let (code, _, body) = get(url, "GET", Some(&format!("bytes={}-{}", bytes.start, bytes.end - 1)));
    code == 206 && body == film[bytes]
}

/// A film that is larger than the disk plays from its start to its end, with jumps, and is gone after that.
#[test]
fn a_film_that_does_not_fit_is_watched() {
    const LEN: usize = 40_000_000;
    const DISK: u64 = 34 * MB;
    let seeder = Seeder::new(&[("Film.mkv", LEN)], Some(20_000_000));
    let film = content(0, LEN);
    let tmp = tempfile::tempdir().unwrap();
    let (rules, disk) = small_disk(12 * MB, 18 * MB);
    let app = app(tmp.path(), rules);
    let s = seeder.stream("Film.mkv", "tt1:1:1");
    // Not even the part around the player fits: said, with the room that this takes.
    match block_on(app.downloads.resolve_stream(s.clone())) {
        Err(CoreError::Storage { reason }) => assert!(reason.contains("Not enough free space"), "{reason}"),
        other => panic!("{:?}", other.map(|_| ())),
    }
    disk.store(DISK, SeqCst);
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;

    let (torrents, hash) = (app.torrents().clone(), hash_of(&seeder.handle.info_hash().as_string()).unwrap());
    let used = || torrents.folders.size(&hash);
    let done = AtomicBool::new(false);
    let most = std::thread::scope(|scope| {
        let looks = scope.spawn(|| {
            let mut most = 0;
            while !done.load(SeqCst) {
                most = most.max(used());
                std::thread::sleep(Duration::from_millis(5));
            }
            most
        });
        let plays = std::panic::catch_unwind(|| {
            assert!(get(&url, "GET", None).2 == film, "from the start to the end");
            // To the index at the end, back to what is gone, on, and back again.
            for at in [LEN - 1_000_000, 0, 5_000_000, 5_100_000, 23_000_000, 10_000_001, 9_800_000, 18_000_000, 5] {
                assert!(is_same(&url, &film, at..(at + 2_000_000).min(LEN)), "at {at}");
            }
        });
        done.store(true, SeqCst);
        (looks.join().unwrap(), plays)
    });
    assert!(most.1.is_ok());
    assert!(most.0 <= DISK, "{} MB of {} MB were used", most.0 / MB, DISK / MB);
    println!("the film of {} MB took {} MB of the disk at most", LEN as u64 / MB, most.0 / MB);
    // It used the room there was.
    assert!(most.0 > 14 * MB && used() > 12 * MB, "{} MB, {} MB", most.0 / MB, used() / MB);
    // Something else takes room on the disk: the video gives it back, and plays on with what there is.
    disk.store(14 * MB, SeqCst);
    wait_for("the video gives room back", || used() <= 9 * MB);
    assert!(is_same(&url, &film, 14_000_000..18_000_000));
    disk.store(DISK, SeqCst);
    // Nobody was sent away for asking, and nothing wrong came.
    assert_eq!(seeder.people(), 1);

    // Another player for it, as after "Try again"; the first one is gone.
    let again = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    app.downloads.release_stream(&url, false);
    assert!(is_same(&again, &film, 12_000_000..14_000_000));
    // The connections are made anew (an iPhone comes back): what is there stays.
    let there = used();
    block_on(torrents.connect_anew());
    assert!(used() + 3 * MB > there, "{} MB are left of {} MB", used() / MB, there / MB);
    assert!(is_same(&again, &film, 14_000_000..16_000_000));
    // The player is paused for long, and a download needs the room: it goes on in parts all the same.
    block_on(torrents.connect_anew());
    wait_for("the torrent is closed", || !app.is_open() && torrents.lock().closing.is_empty());
    torrents.sweep(0);
    wait_for("its data is gone", || used() == 0);
    assert!(is_same(&again, &film, 18_000_000..20_000_000));
    assert!(torrents.folders.has_parts(&hash));

    // Closed in the middle: nothing stays but the list of files, for the next time.
    app.downloads.release_stream(&again, false);
    wait_for("the torrent is closed", || !app.is_open() && torrents.lock().closing.is_empty());
    assert!(used() < 100_000, "{} KB", used() / 1024);
    assert!(app.folder(&s).join("info.torrent").is_file());
    app.close();
}

/// There is room again: the film is downloaded while it is being watched in parts.
#[test]
fn a_film_in_parts_is_downloaded() {
    let seeder = Seeder::new(&[("Film.mkv", 25_000_000)], None);
    let film = content(0, 25_000_000);
    let tmp = tempfile::tempdir().unwrap();
    let (rules, disk) = small_disk(16 * MB, 6 * MB);
    let app = app(tmp.path(), rules);
    let s = seeder.stream("Film.mkv", "tt1:1:1");
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    assert!(is_same(&url, &film, 8_000_000..10_000_000));
    let folder = app.folder(&s);
    assert!(app.torrents().folders.has_parts(&hash_of(&seeder.handle.info_hash().as_string()).unwrap()));

    // Not yet: a download needs all of it.
    let id = app.start(&s, 1);
    wait_for("the download says so", || app.item(&id).is_some_and(|i| i.state == DownloadState::Failed));
    assert!(app.item(&id).unwrap().error.unwrap().contains("Not enough free space"));
    assert!(is_same(&url, &film, 10_000_000..12_000_000));

    disk.store(1000 * MB, SeqCst);
    app.downloads.resume(id.clone());
    wait_for("all of it is there", || app.item(&id).unwrap().downloaded_bytes == 25_000_000);
    assert!(is_same(&url, &film, 0..25_000_000));
    app.downloads.release_stream(&url, false);
    wait_for("the film", || app.finished("tt1:1:1").is_some());
    assert!(std::fs::read(app.finished("tt1:1:1").unwrap()).unwrap() == film);
    wait_for("nothing is left", || !app.is_open() && !folder.exists());
    app.close();
}

/// Two episodes of one torrent, one after the other, each larger than what is free.
#[test]
fn the_next_episode_does_not_fit_either() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let (rules, disk) = small_disk(5 * MB, 3 * MB);
    let app = app(tmp.path(), rules);
    let (one, two) = (seeder.stream("Show.S01E01.mkv", "tt1:1:1"), seeder.stream("Show.S01E02.mkv", "tt1:1:2"));
    let folder = app.folder(&one);
    let parts = |name: &str| {
        let begin = format!("{}-", seeder.index(name));
        std::fs::read_dir(&folder).unwrap().flatten().filter(|e| e.file_name().to_string_lossy().starts_with(&begin)).count()
    };
    let first = block_on(app.downloads.resolve_stream(one.clone())).unwrap().url;
    assert!(get(&first, "GET", None).2 == content(0, 3_000_001));
    assert!(parts("Show.S01E01.mkv") > 0);
    // (Of the first one 1.3 to 3 MB are still there: with all of that the second one fits in parts, and with the least of it not whole.)
    disk.store(8 * MB + 800_000, SeqCst);
    // (Parts are given up all the time while it is opened.)
    let opened = AtomicBool::new(false);
    let second = std::thread::scope(|scope| {
        scope.spawn(|| {
            while !opened.load(SeqCst) {
                block_on(app.torrents().drop_watched_parts());
            }
        });
        let second = block_on(app.downloads.resolve_stream(two.clone()));
        opened.store(true, SeqCst);
        second.unwrap().url
    });
    assert!(get(&second, "GET", None).2 == content(1, 5_000_003));
    assert!(!folder.join(seeder.index("Show.S01E02.mkv").to_string()).exists(), "it is in parts");
    // The first one was left in the middle: it goes, the second one plays on.
    app.downloads.release_stream(&first, false);
    wait_for("the first episode is gone", || parts("Show.S01E01.mkv") == 0);
    assert!(parts("Show.S01E02.mkv") > 0 && get(&second, "GET", None).2 == content(1, 5_000_003));

    // The app is ended in the middle of it: the next start finds the parts, and removes them.
    app.close();
    assert!(!app_left_something(&folder));
    std::fs::write(folder.join("1-0"), b"a part").unwrap();
    let app = self::app(tmp.path(), self::rules());
    wait_for("the folder is gone", || !folder.exists());
    app.close();
}

fn app_left_something(folder: &Path) -> bool {
    std::fs::read_dir(folder).is_ok_and(|mut d| d.any(|e| e.unwrap().file_name().to_string_lossy().contains('-')))
}

/// Real people, a real network: Tears of Steel (CC-BY, Blender Foundation).
#[test]
#[ignore = "watches a freely licensed film over the internet"]
fn a_real_film() {
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), Rules::default());
    let mut s = stream("209c8226b299b308beaf2b9cd3fb49212dbd13ec", None, None, "udp://tracker.opentrackr.org:1337/announce", "tt2285752");
    s.kind = "movie".into();
    let started = Instant::now();
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    println!("the player can start after {:.1} s", started.elapsed().as_secs_f64());
    let at = |range: &str| {
        let t = Instant::now();
        let (code, head, body) = get(&url, "GET", Some(range));
        println!("{range}: {code}, {} KB after {:.1} s, {:?}", body.len() / 1024, t.elapsed().as_secs_f64(), app.downloads.torrent_status(&s));
        assert_eq!(code, 206, "{head}");
        head
    };
    let head = at("bytes=0-1999999");
    let len: u64 = head.split("content-range: bytes 0-1999999/").nth(1).unwrap().lines().next().unwrap().trim().parse().unwrap();
    at(&format!("bytes={}-", len - 1_000_000));
    at(&format!("bytes={}-{}", len / 2, len / 2 + 2_999_999));
    at(&format!("bytes={}-{}", len / 5 * 4, len / 5 * 4 + 2_999_999));
    app.downloads.release_stream(&url, true);
    app.close();
}

#[test]
fn turned_off_while_watching() {
    let seeder = Seeder::new(FILES, None);
    let tmp = tempfile::tempdir().unwrap();
    let app = app(tmp.path(), rules());
    let s = seeder.stream("Show.S01E02.mkv", "tt1:1:2");
    let video = block_on(app.downloads.resolve_stream(s.clone())).unwrap();
    app.ctx.set_torrent_options(TorrentOptions { enabled: false, accepted: false, mobile_data: false });
    app.downloads.torrent_options_changed();
    assert!(block_on(app.downloads.resolve_stream(s)).is_err());
    wait_for("the torrent to close", || !app.is_open());
    wait_for("the connections to end", || seeder.people() == 0);
    // The address of the player is dead as well.
    let (code, _, _) = get(&video.url, "GET", Some("bytes=4000000-4000999"));
    assert_eq!(code, 404);
    assert!(!app.is_open());
    app.close();
}

#[test]
fn trackers_at_home_are_not_asked() {
    let ok = |t| super::tracker_allowed(t, true);
    assert!(ok("udp://tracker.example.org:1337/announce") && ok("https://t.example.org/announce"));
    for bad in ["http://192.168.1.1/reboot", "udp://127.0.0.1:53", "http://localhost/x", "http://router/", "http://[::1]/", "http://[::ffff:10.0.0.1]/", "http://0.0.0.0/", "wss://t.example.org", "file:///x", "x"] {
        assert!(!ok(bad), "{bad}");
    }
    assert!(super::tracker_allowed("http://127.0.0.1:1/announce", false));
    // A name that leads home is not found, and a redirect there is not followed.
    let client = fastdl::net::client_builder()
        .dns_resolver(Arc::new(super::Outside { public: true }))
        .redirect(super::outside_only(true))
        .build()
        .unwrap();
    assert!(block_on(client.get("http://localhost:1/announce").send()).unwrap_err().is_connect());
}
