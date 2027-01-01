//! HLS downloads end to end, against a small local server of their own (its own port, so these
//! tests run beside the others).

use crate::live::HlsLimits;
use crate::manager::{ItemView, Manager, Mode, Settings, Status};
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering::Relaxed;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const SEGMENTS: usize = 12;

#[derive(Default)]
struct Log {
    /// Part answers with data, per quality.
    parts: HashMap<u32, usize>,
    active: usize,
    max_active: usize,
    /// The token that works now, and how many parts it still may serve (`None`: no end).
    token: u32,
    left: Option<usize>,
}

#[derive(Clone)]
struct Server {
    port: u16,
    /// 188-byte packets per part.
    packets: usize,
    log: Arc<Mutex<Log>>,
}

/// Byte `k` of part `i` of quality `h`: a sync byte at every packet start.
fn byte(h: u32, i: usize, k: usize) -> u8 {
    if k % 188 == 0 { 0x47 } else { (k as u32 ^ (i as u32).wrapping_mul(131) ^ h.wrapping_mul(7)) as u8 }
}

fn part(h: u32, i: usize, packets: usize) -> Vec<u8> {
    (0..packets * 188).map(|k| byte(h, i, k)).collect()
}

fn whole(h: u32, packets: usize) -> Vec<u8> {
    (0..SEGMENTS).flat_map(|i| part(h, i, packets)).collect()
}

impl Server {
    fn start(packets: usize, expire_after: Option<usize>) -> Server {
        let l = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let log = Log { token: 1, left: expire_after, ..Default::default() };
        let s = Server { port: l.local_addr().unwrap().port(), packets, log: Arc::new(Mutex::new(log)) };
        let me = s.clone();
        std::thread::spawn(move || {
            for c in l.incoming().flatten() {
                let me = me.clone();
                std::thread::spawn(move || me.handle(c));
            }
        });
        s
    }

    fn url(&self, path: &str) -> String {
        format!("http://127.0.0.1:{}{path}", self.port)
    }

    fn parts(&self, h: u32) -> usize {
        self.log.lock().unwrap().parts.get(&h).copied().unwrap_or(0)
    }

    fn handle(&self, mut c: TcpStream) {
        let mut r = BufReader::new(c.try_clone().unwrap());
        let mut line = String::new();
        if r.read_line(&mut line).is_err() {
            return;
        }
        loop {
            let mut h = String::new();
            if r.read_line(&mut h).map_or(true, |n| n == 0) || h.trim().is_empty() {
                break;
            }
        }
        let target = line.split_whitespace().nth(1).unwrap_or("/").to_string();
        let (path, query) = target.split_once('?').unwrap_or((&target, ""));
        let tok: u32 = query.strip_prefix("tok=").and_then(|t| t.parse().ok()).unwrap_or(0);
        let q = if tok > 0 { format!("?tok={tok}") } else { String::new() };
        let text = |body: String| (200, "application/vnd.apple.mpegurl", body.into_bytes());
        let list = || {
            let mut s = String::from("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n");
            for i in 0..SEGMENTS {
                s += &format!("#EXTINF:2.0,\nseg{i}.ts{q}\n");
            }
            s + "#EXT-X-ENDLIST\n"
        };
        if tok > 0 && tok != self.log.lock().unwrap().token {
            return respond(&mut c, 403, "text/plain", b"expired");
        }
        let (status, kind, body) = match path {
            // 24 s long: 720p announces 1 Mbit/s (3 MB), 1080p 4 Mbit/s (12 MB).
            "/master.m3u8" => text(format!(
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080\nv1080/index.m3u8{q}\n\
                 #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS=\"avc1.4d401f,mp4a.40.2\"\nv720/index.m3u8{q}\n"
            )),
            "/v720/index.m3u8" => text(list()),
            "/v1080/index.m3u8" => text(list()),
            "/plain.m3u8" => text(list().replace("seg", "v720/seg")),
            "/enc.m3u8" => text(list().replace("#EXT-X-VERSION:3", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"")),
            "/film.m3u8" => text(format!(
                "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,NAME=\"One\",URI=\"film/a.m3u8{q}\"\n\
                 #EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=1920x1080,AUDIO=\"a\"\nfilm/v.m3u8{q}\n"
            )),
            p if p.starts_with("/film/") => {
                let data = testdata(&p[6..]);
                if p.ends_with(".m3u8") {
                    let names = String::from_utf8(data).unwrap().replace(".m4s", &format!(".m4s{q}")).replace(".mp4", &format!(".mp4{q}"));
                    text(names)
                } else {
                    let mut log = self.log.lock().unwrap();
                    if log.left == Some(0) {
                        log.token += 1;
                        log.left = None;
                        drop(log);
                        return respond(&mut c, 403, "text/plain", b"expired");
                    }
                    log.left = log.left.map(|n| n - 1);
                    *log.parts.entry(0).or_default() += 1;
                    drop(log);
                    (200, "video/mp4", data)
                }
            }
            p => match p.strip_prefix("/v").and_then(|p| p.split_once("/seg")) {
                Some((h, i)) => {
                    let (h, i): (u32, usize) = (h.parse().unwrap(), i.trim_end_matches(".ts").parse().unwrap());
                    {
                        let mut log = self.log.lock().unwrap();
                        if let Some(left) = log.left.as_mut() {
                            if *left == 0 {
                                log.token += 1;
                                log.left = None;
                                drop(log);
                                return respond(&mut c, 403, "text/plain", b"expired");
                            }
                            *left -= 1;
                        }
                        *log.parts.entry(h).or_default() += 1;
                        log.active += 1;
                        log.max_active = log.max_active.max(log.active);
                    }
                    // Slow enough that the parts overlap.
                    std::thread::sleep(Duration::from_millis(40));
                    let body = part(h, i, self.packets);
                    respond(&mut c, 200, "video/mp2t", &body);
                    self.log.lock().unwrap().active -= 1;
                    return;
                }
                None => (404, "text/plain", Vec::new()),
            },
        };
        respond(&mut c, status, kind, &body)
    }
}

/// 4 s of a test picture with its sound apart, each in parts of 1 s.
fn testdata(name: &str) -> Vec<u8> {
    std::fs::read(Path::new(env!("CARGO_MANIFEST_DIR")).join("src/engine/hls/testdata").join(name)).unwrap()
}

fn respond(c: &mut TcpStream, status: u16, kind: &str, body: &[u8]) {
    let head = format!("HTTP/1.1 {status} X\r\nConnection: close\r\nContent-Type: {kind}\r\nContent-Length: {}\r\n\r\n", body.len());
    let _ = c.write_all(head.as_bytes()).and_then(|_| c.write_all(body));
}

fn test_dir(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("fastdl-hls-test-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn manager() -> Arc<Manager> {
    let (tx, _rx) = tokio::sync::mpsc::unbounded_channel();
    Manager::new(Settings { mode: Mode::Fixed { parallel: 1, connections: 4 }, retries: 0 }, crate::engine::build_client().unwrap(), tx)
}

async fn wait(m: &Arc<Manager>, done: impl Fn(&ItemView) -> bool) -> ItemView {
    let until = Instant::now() + Duration::from_secs(60);
    loop {
        let v = m.snapshot().remove(0);
        if done(&v) || Instant::now() > until {
            return v;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

fn ended(v: &ItemView) -> bool {
    matches!(v.status, Status::Done | Status::Failed)
}

fn only_file(dir: &Path) -> Vec<String> {
    let mut names: Vec<_> = std::fs::read_dir(dir).unwrap().map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect();
    names.sort();
    names
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn the_best_quality_under_the_cap_is_saved_in_order() {
    let s = Server::start(2000, None);
    let dir = test_dir("cap");
    let m = manager();
    m.add_limited(&s.url("/master.m3u8"), &dir, &[], HlsLimits { max_height: 720, max_bytes: None }).unwrap();
    let task = tokio::spawn(m.clone().run(false));
    let v = wait(&m, ended).await;
    m.shutdown();
    task.await.unwrap();
    assert_eq!(v.status, Status::Done, "{}", v.message);
    assert_eq!(only_file(&dir), ["video.ts"]);
    assert!(std::fs::read(dir.join("video.ts")).unwrap() == whole(720, 2000), "the parts are not in order");
    assert_eq!((s.parts(720), s.parts(1080)), (SEGMENTS, 0));
    assert!(s.log.lock().unwrap().max_active > 1, "the parts were not fetched side by side");
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn the_size_limit_picks_a_smaller_quality_and_is_never_passed() {
    // 24 s: 1080p announces 12 MB, 720p 3 MB. With 5 MB, 720p is taken without asking for a 1080p part.
    let s = Server::start(100, None);
    let dir = test_dir("size");
    let m = manager();
    m.add_limited(&s.url("/master.m3u8"), &dir, &[], HlsLimits { max_height: 2160, max_bytes: Some(5_000_000) }).unwrap();
    let task = tokio::spawn(m.clone().run(false));
    let v = wait(&m, ended).await;
    assert_eq!(v.status, Status::Done, "{}", v.message);
    assert_eq!((s.parts(720), s.parts(1080)), (SEGMENTS, 0));
    assert!(std::fs::read(dir.join("video.ts")).unwrap() == whole(720, 100));

    // Without qualities to choose from the size is learned only while writing: it stops at the limit.
    let dir2 = test_dir("size2");
    let limit = 5 * 100 * 188 + 50;
    let id = m.add_limited(&s.url("/plain.m3u8"), &dir2, &[], HlsLimits { max_height: 2160, max_bytes: Some(limit) }).unwrap();
    let until = Instant::now() + Duration::from_secs(60);
    while m.view(id).is_some_and(|v| !ended(&v)) && Instant::now() < until {
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    let v = m.view(id).unwrap();
    m.shutdown();
    task.await.unwrap();
    assert_eq!(v.status, Status::Failed);
    assert!(v.message.contains("size limit"), "{}", v.message);
    let kept = std::fs::metadata(dir2.join("video.ts.part")).map(|m| m.len()).unwrap_or(0);
    assert!(kept <= limit, "{kept} bytes were kept with a limit of {limit}");
    let _ = std::fs::remove_dir_all(&dir);
    let _ = std::fs::remove_dir_all(&dir2);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn a_fresh_link_continues_the_partial_file() {
    // The token expires after 6 parts (a 403), the addon's fresh link signs every part anew.
    let s = Server::start(3000, Some(6));
    let dir = test_dir("relink");
    let m = manager();
    let id = m.add_limited(&s.url("/master.m3u8?tok=1"), &dir, &[], HlsLimits { max_height: 720, max_bytes: None }).unwrap();
    let task = tokio::spawn(m.clone().run(false));
    let v = wait(&m, ended).await;
    assert_eq!(v.status, Status::Failed, "{}", v.message);
    assert!(v.message.contains("403"), "{}", v.message);
    let have = v.progress.received.load(Relaxed);
    assert!(have > 0, "nothing was kept");
    assert!(m.replace_link(id, &s.url("/master.m3u8?tok=2")));
    let v = wait(&m, |v| v.status == Status::Done || (v.status == Status::Failed && v.link.contains("tok=2"))).await;
    m.shutdown();
    task.await.unwrap();
    assert_eq!(v.status, Status::Done, "{}", v.message);
    assert_eq!(only_file(&dir), ["video.ts"]);
    assert!(std::fs::read(dir.join("video.ts")).unwrap() == whole(720, 3000));
    // Only parts in flight at the 403 are asked for twice, never those already saved (from
    // zero again it would be 6 + 12).
    assert!(s.parts(720) <= SEGMENTS + 4, "{} part answers", s.parts(720));
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn an_encrypted_playlist_fails_before_any_part() {
    let s = Server::start(100, None);
    let dir = test_dir("enc");
    let m = manager();
    m.add_limited(&s.url("/enc.m3u8"), &dir, &[], HlsLimits::default()).unwrap();
    let task = tokio::spawn(m.clone().run(false));
    let v = wait(&m, ended).await;
    m.shutdown();
    task.await.unwrap();
    assert_eq!(v.status, Status::Failed);
    assert!(v.message.contains("Encrypted"), "{}", v.message);
    assert_eq!(s.parts(720), 0);
    assert!(only_file(&dir).is_empty(), "{:?}", only_file(&dir));
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn separate_picture_and_sound_become_one_mp4_also_after_a_fresh_link() {
    let mut files = Vec::new();
    for (name, expires) in [("mp4", None), ("mp4-relink", Some(7))] {
        let s = Server::start(0, expires);
        let dir = test_dir(name);
        let m = manager();
        let id = m.add_limited(&s.url("/film.m3u8?tok=1"), &dir, &[], HlsLimits::default()).unwrap();
        let task = tokio::spawn(m.clone().run(false));
        let mut v = wait(&m, ended).await;
        if expires.is_some() {
            assert!(v.status == Status::Failed && v.message.contains("403"), "{}", v.message);
            assert!(m.replace_link(id, &s.url("/film.m3u8?tok=2")));
            v = wait(&m, |v| v.status == Status::Done || (v.status == Status::Failed && v.link.contains("tok=2"))).await;
            // (11 parts; from the beginning again it would be 7 + 11.)
            assert!(s.parts(0) < 18, "{} part answers", s.parts(0));
        }
        m.shutdown();
        task.await.unwrap();
        assert_eq!(v.status, Status::Done, "{}", v.message);
        assert_eq!(only_file(&dir), ["video.mp4"]);
        files.push(std::fs::read(dir.join("video.mp4")).unwrap());
        if let Ok(to) = std::env::var("KEEP_TEST_FILM") {
            std::fs::copy(dir.join("video.mp4"), to).unwrap();
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
    assert!(files[0] == files[1], "it is another file after a fresh link");
    let samples = super::mp4::tests::samples(&files[0]);
    assert_eq!(samples.len(), 2);
    // All 100 pictures and no less are shown, 4 s from the first to the end of the last.
    assert_eq!(super::mp4::tests::shown_ms(&files[0])[0], 4000);
    for (track, (kind, parts)) in samples.iter().zip([("v", 4), ("a", 5)]) {
        let original: Vec<u8> = (0..parts).flat_map(|i| super::mp4::tests::content(&testdata(&format!("{kind}{i}.m4s")))).collect();
        assert!(*track == original, "the samples of {kind} are not those of its parts");
    }
}
