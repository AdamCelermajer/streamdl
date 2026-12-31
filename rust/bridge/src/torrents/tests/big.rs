//! What a film of 60 GB costs: processor time, memory and what is read again, for a torrent and
//! for a link. The film is a file of zeros with no data on the disk; what is downloaded of it does
//! take its place there. Two processes, so that the numbers are those of the app alone:
//!
//!   export BIG_DIR=/some/folder BIG_GB=60 BIG_PART_GB=8
//!   cargo test --release -p bridge --lib big::seed -- --ignored --nocapture &
//!   cargo test --release -p bridge --lib big::a_torrent -- --ignored --nocapture
//!   BIG_LINK=http://127.0.0.1:8080/film.mkv cargo test --release -p bridge --lib big::a_link ...
//!
//! BIG_PART_GB: stop after this much (0: the whole film). Linux only (`/proc`).

use std::path::PathBuf;
use std::process::{Child, Command};

use super::*;

const GB: u64 = 1_000_000_000;

fn env(name: &str) -> Option<String> {
    std::env::var(name).ok()
}

fn number(name: &str, usual: u64) -> u64 {
    env(name).map_or(usual, |v| v.parse().unwrap())
}

fn dir() -> PathBuf {
    env("BIG_DIR").expect("BIG_DIR").into()
}

/// What this process has used so far.
#[derive(Clone, Copy)]
struct Used {
    at: Instant,
    cpu: f64,
    read: u64,
    written: u64,
}

fn used() -> Used {
    let stat = std::fs::read_to_string("/proc/self/stat").unwrap();
    let after: Vec<&str> = stat.rsplit(')').next().unwrap().split_whitespace().collect();
    let ticks: f64 = after[11].parse::<f64>().unwrap() + after[12].parse::<f64>().unwrap();
    let io = std::fs::read_to_string("/proc/self/io").unwrap();
    let of = |key: &str| io.lines().find_map(|l| l.strip_prefix(key)).unwrap().trim().parse().unwrap();
    Used { at: Instant::now(), cpu: ticks / 100., read: of("rchar:"), written: of("wchar:") }
}

fn memory() -> String {
    let status = std::fs::read_to_string("/proc/self/status").unwrap();
    let of = |key: &str| status.lines().find_map(|l| l.strip_prefix(key)).unwrap().trim().trim_end_matches(" kB").parse::<u64>().unwrap() / 1024;
    format!("{} MB now, {} MB at most, {} threads", of("RssAnon:"), of("VmHWM:"), status.lines().find_map(|l| l.strip_prefix("Threads:")).unwrap().trim())
}

fn report(what: &str, from: Used, bytes: u64) {
    let now = used();
    let (wall, cpu) = (now.at.duration_since(from.at).as_secs_f64(), now.cpu - from.cpu);
    let speed = bytes as f64 / 1e6 / wall;
    let per = if bytes > 0 { format!(", {:.0} % of one core for each 100 MB/s", cpu / (bytes as f64 / 1e8) * 100.) } else { String::new() };
    println!(
        "{what}: {:.2} GB in {wall:.1} s ({speed:.0} MB/s), processor {cpu:.2} s{per}; read {} MB, wrote {} MB; memory {}",
        bytes as f64 / 1e9,
        (now.read - from.read) / 1_000_000,
        (now.written - from.written) / 1_000_000,
        memory(),
    );
}

/// A player that reads at the rate of a film of 100 Mbit/s (another process).
fn player(url: &str, from: u64, limit: Option<&str>, upto: Option<u64>) -> Child {
    let mut c = Command::new("curl");
    c.args(["-s", "-o", "/dev/null", "-r", &format!("{from}-{}", upto.map(|u| (u - 1).to_string()).unwrap_or_default())]);
    if let Some(limit) = limit {
        c.args(["--limit-rate", limit]);
    }
    c.arg(url).spawn().unwrap()
}

fn wait_long(what: &str, mut f: impl FnMut() -> bool) {
    let start = Instant::now();
    while !f() {
        assert!(start.elapsed() < Duration::from_secs(1200), "timed out waiting for: {what}");
        std::thread::sleep(Duration::from_millis(100));
    }
}

#[test]
#[ignore = "shares a film of zeros until BIG_DIR/stop is there"]
fn seed() {
    let (dir, size) = (dir(), number("BIG_GB", 60) * GB);
    std::fs::create_dir_all(dir.join("seed")).unwrap();
    let film = dir.join("seed/film.mkv");
    std::fs::File::create(&film).unwrap().set_len(size).unwrap();
    let begun = Instant::now();
    let (session, handle) = block_on(async {
        let options = CreateTorrentOptions { name: None, trackers: vec![], piece_length: Some(number("BIG_PIECE_MB", 8) as u32 * 1024 * 1024) };
        let torrent = librqbit::create_torrent(&film, options, &BlockingSpawner::new(2)).await.unwrap().as_bytes().unwrap();
        let session = Session::new_with_opts(
            dir.join("seed"),
            SessionOptions {
                dht: None,
                disable_trackers: true,
                listen: Some(ListenerOptions { listen_addr: ([127, 0, 0, 1], 0).into(), ipv4_only: true, ..Default::default() }),
                http_client: Some(fastdl::net::client_builder().build().unwrap()),
                ..Default::default()
            },
        )
        .await
        .unwrap();
        let options = AddTorrentOptions { overwrite: true, output_folder: Some(dir.join("seed").to_string_lossy().into_owned()), ..Default::default() };
        let handle = session.add_torrent(AddTorrent::from_bytes(torrent), Some(options)).await.unwrap().into_handle().unwrap();
        handle.wait_until_initialized().await.unwrap();
        (session, handle)
    });
    assert!(handle.stats().finished);
    let tracker = tracker(vec![([127, 0, 0, 1], session.listen_addr().unwrap().port()).into()], Default::default());
    std::fs::write(dir.join("seed.txt.new"), format!("{} {tracker}", handle.info_hash().as_string())).unwrap();
    std::fs::rename(dir.join("seed.txt.new"), dir.join("seed.txt")).unwrap();
    println!("shared after {:.0} s", begun.elapsed().as_secs_f64());
    while !dir.join("stop").exists() {
        std::thread::sleep(Duration::from_millis(500));
    }
    block_on(session.stop());
}

#[test]
#[ignore = "downloads many GB from big::seed"]
fn a_torrent() {
    wait_long("the seeder", || dir().join("seed.txt").exists());
    let line = std::fs::read_to_string(dir().join("seed.txt")).unwrap();
    let (hash, tracker) = line.split_once(' ').unwrap();
    measure(StreamItem { kind: "movie".into(), ..stream(hash, None, None, tracker, "tt1") }, true);
}

/// The film is watched on a disk with only this much room (BIG_DISK_MB), as fast as it comes, or half a minute at
/// this rate (BIG_RATE_MB).
#[test]
#[ignore = "watches many GB from big::seed"]
fn a_small_disk() {
    wait_long("the seeder", || dir().join("seed.txt").exists());
    let line = std::fs::read_to_string(dir().join("seed.txt")).unwrap();
    let (hash, tracker) = line.split_once(' ').unwrap();
    let s = StreamItem { kind: "movie".into(), ..stream(hash, None, None, tracker, "tt1") };
    let (size, room) = (number("BIG_GB", 60) * GB, number("BIG_DISK_MB", 1000) * 1_000_000);
    let root = dir().join("app");
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(&root).unwrap();
    let app = app(&root, Rules { public: false, disk: Some(Arc::new(AtomicU64::new(room))), ..Default::default() });
    let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
    let (from, folder) = (used(), app.torrents().folders.clone());
    let mut most = 0;
    let mut look = |player: &mut Child| {
        while player.try_wait().unwrap().is_none() {
            most = most.max(folder.size(hash));
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(player.wait().unwrap().success());
    };
    let rate = number("BIG_RATE_MB", 0) * 1_000_000;
    let whole = if rate == 0 { size } else { rate * 30 };
    let limit = (rate > 0).then(|| rate.to_string());
    look(&mut player(&url, 0, limit.as_deref(), Some(whole)));
    // Jumps, one right after the other.
    for tenth in [9, 1, 7, 3, 5, 0] {
        let at = size / 10 * tenth;
        look(&mut player(&url, at, None, Some(at + 100_000_000)));
    }
    report("watched on a small disk", from, whole + 600_000_000);
    println!("of {} MB it took {} MB at most", room / 1_000_000, most / 1_000_000);
    assert!(most < room);
    app.close();
}

#[test]
#[ignore = "downloads many GB from BIG_LINK"]
fn a_link() {
    let url = env("BIG_LINK").expect("BIG_LINK");
    measure(StreamItem { kind: "movie".into(), source: StreamSource::Url { url }, ..stream("", None, None, "", "tt1") }, false);
}

fn measure(s: StreamItem, torrent: bool) {
    let size = number("BIG_GB", 60) * GB;
    let part = match number("BIG_PART_GB", 8) * GB {
        0 => size,
        n => n,
    };
    let root = dir().join("app");
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(&root).unwrap();
    let rules = || Rules { public: false, spare_bytes: MB, ..Default::default() };
    let meta = snapshot("tt1", "movie", "The Film", Some(2019), None, None);

    let from = used();
    let app = app(&root, rules());
    let id = block_on(app.downloads.start(s.clone(), meta)).unwrap();
    let got = |app: &App| app.item(&id).map_or(size, |i| i.downloaded_bytes as u64);
    let failed = |app: &App| {
        if let Some(i) = app.item(&id) {
            assert!(i.state != DownloadState::Failed, "{:?}", i.error);
        }
    };
    let reach = |app: &App, n: u64| {
        wait_long("the download", || {
            failed(app);
            got(app) >= n
        })
    };
    reach(&app, 100 * MB);
    println!("the first 100 MB after {:.1} s", from.at.elapsed().as_secs_f64());

    let (from, before) = (used(), got(&app));
    reach(&app, part / 3);
    report("downloading", from, got(&app) - before);

    if torrent {
        let url = block_on(app.downloads.resolve_stream(s.clone())).unwrap().url;
        let begun = Instant::now();
        assert!(player(&url, size - 5_000_000, None, Some(size - 1_000_000)).wait().unwrap().success());
        println!("4 MB near the end of the film after {:.2} s", begun.elapsed().as_secs_f64());
        let (from, before) = (used(), got(&app));
        let mut watching = player(&url, 0, Some("12500000"), None);
        reach(&app, part * 2 / 3);
        report("downloading and watching at 100 Mbit/s", from, got(&app) - before);
        assert!(watching.try_wait().unwrap().is_none(), "the player still reads");
        let _ = watching.kill();
        let _ = watching.wait();

        app.downloads.pause(id.clone());
        std::thread::sleep(Duration::from_secs(2));
        let from = used();
        std::thread::sleep(Duration::from_secs(5));
        report("paused, 5 s", from, 0);
        let (from, some) = (used(), part / 4);
        assert!(player(&url, 0, None, Some(some)).wait().unwrap().success());
        report("the server alone, as fast as it can", from, some);
        let from = used();
        assert!(player(&url, 0, Some("12500000"), Some(125_000_000)).wait().unwrap().success());
        report("the server alone, 100 Mbit/s", from, 125_000_000);
        app.downloads.release_stream(&url, false);
        app.downloads.resume(id.clone());
    }

    // Closed and opened again in the middle.
    reach(&app, part * 3 / 4);
    let from = used();
    block_on(app.downloads.stop());
    drop(app);
    report("closing", from, 0);
    let from = used();
    let app = self::app(&root, rules());
    let before = got(&app);
    report(&format!("opened again with {:.2} GB", before as f64 / 1e9), from, 0);
    app.downloads.resume(id.clone());
    wait_long("more of it", || {
        failed(&app);
        got(&app) >= before + 20 * MB
    });
    report("until 20 MB more had come", from, got(&app) - before);
    if part < size {
        app.close();
        return;
    }
    reach(&app, size - 200 * MB);
    let (from, before) = (used(), got(&app));
    wait_long("the finished film", || {
        failed(&app);
        app.item(&id).is_none()
    });
    report("the last bytes and the move into the library", from, size - before);
    let target = app.downloads.badges("tt1".into()).into_iter().find_map(|b| b.file_path).expect("in the library");
    let md = std::fs::metadata(&target).unwrap();
    println!("in the library: {} bytes", md.len());
    assert_eq!(md.len(), size);
    app.close();
    let from = used();
    let app = self::app(&root, rules());
    assert!(app.downloads.badges("tt1".into()).iter().any(|b| b.file_path.is_some()));
    report("opened again with the film in the library", from, 0);
    app.close();
}
