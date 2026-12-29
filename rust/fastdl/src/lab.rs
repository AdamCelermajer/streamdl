//! A server on this computer that behaves like those out there, and what a list of downloads makes
//! of it: how steady the bytes come, how long the pauses are, when each file is done. The
//! measurements are `#[ignore]`d (minutes): `cargo test --release -p fastdl lab -- --ignored --nocapture --test-threads 1`

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::Ordering::Relaxed;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

use crate::engine;
use crate::manager::{Manager, Mode, Settings, Status};

pub const MB: u64 = 1_000_000;
/// What is sent in one go.
const PIECE: u64 = 16 * 1024;

/// How the server and the way to it behave.
#[derive(Clone)]
pub struct Rules {
    /// Bytes a second of the whole line, by the time since the start.
    pub line: fn(f64) -> f64,
    /// ...of one connection, one file.
    pub per_conn: Option<f64>,
    pub per_file: Option<f64>,
    /// Requests at once for one file, for all files. One too many is answered with `refusal`.
    pub conns_per_file: usize,
    pub conns: usize,
    pub refusal: u16,
    /// To the server and back: also how fast a new connection gets going.
    pub rtt: Duration,
    /// Before the server answers a request.
    pub think: Duration,
    /// A connection is cut after this many bytes.
    pub cut_after: Option<u64>,
    /// At these times (seconds) every open connection goes silent for good.
    pub changes: Vec<f64>,
    /// The list is told of them.
    pub told: bool,
    /// Every n-th connection is only this fast.
    pub lame: Option<(usize, f64)>,
}

impl Default for Rules {
    fn default() -> Rules {
        Rules {
            line: |_| 10e6,
            per_conn: None,
            per_file: None,
            conns_per_file: usize::MAX,
            conns: usize::MAX,
            refusal: 429,
            rtt: Duration::from_millis(60),
            think: Duration::from_millis(100),
            cut_after: None,
            changes: Vec::new(),
            told: false,
            lame: None,
        }
    }
}

/// Lets through so many bytes a second, first come, first served.
#[derive(Default)]
struct Gate(Mutex<Option<Instant>>);

impl Gate {
    async fn pass(&self, bytes: u64, rate: f64) {
        let at = {
            let mut free = self.0.lock().unwrap();
            let now = Instant::now();
            let from = free.map_or(now, |f| f.max(now - Duration::from_millis(20)));
            let at = from + Duration::from_secs_f64(bytes as f64 / rate);
            *free = Some(at);
            at
        };
        tokio::time::sleep_until(at.into()).await;
    }
}

pub struct Lab {
    pub port: u16,
    rules: Rules,
    begun: Instant,
    line: Gate,
    files: Mutex<HashMap<String, Arc<Gate>>>,
    open: Mutex<HashMap<String, usize>>,
    /// Most requests at once, all of them, refusals, connections.
    pub peak: Mutex<usize>,
    pub asked: Mutex<usize>,
    pub refused: Mutex<usize>,
    pub connected: Mutex<usize>,
}

fn byte_at(offset: u64) -> u8 {
    ((offset >> 9) ^ (offset & 0xff)) as u8
}

struct Counted<'a>(&'a Lab, String);
impl Drop for Counted<'_> {
    fn drop(&mut self) {
        *self.0.open.lock().unwrap().get_mut(&self.1).unwrap() -= 1;
    }
}

impl Lab {
    pub async fn start(rules: Rules) -> Arc<Lab> {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let lab = Arc::new(Lab {
            port: listener.local_addr().unwrap().port(),
            rules,
            begun: Instant::now(),
            line: Gate::default(),
            files: Mutex::default(),
            open: Mutex::default(),
            peak: Mutex::default(),
            asked: Mutex::default(),
            refused: Mutex::default(),
            connected: Mutex::default(),
        });
        let me = lab.clone();
        tokio::spawn(async move {
            loop {
                let Ok((s, _)) = listener.accept().await else { return };
                let me = me.clone();
                tokio::spawn(async move { me.serve(s).await });
            }
        });
        lab
    }

    /// `/<name>/<size>`
    pub fn url(&self, name: &str, size: u64) -> String {
        format!("http://127.0.0.1:{}/{name}/{size}", self.port)
    }

    /// Requests it serves now.
    fn serves(&self) -> usize {
        self.open.lock().unwrap().values().sum()
    }

    /// Silent for good: opened before a change of the network that has come.
    fn is_dead(&self, opened: f64) -> bool {
        let now = self.begun.elapsed().as_secs_f64();
        self.rules.changes.iter().any(|&t| opened < t && t <= now)
    }

    async fn serve(self: Arc<Self>, mut s: TcpStream) {
        let _ = s.set_nodelay(true);
        let nth = {
            let mut n = self.connected.lock().unwrap();
            *n += 1;
            *n
        };
        let opened = self.begun.elapsed().as_secs_f64();
        let lame = self.rules.lame.filter(|(every, _)| nth % every == 0).map(|(_, rate)| rate);
        // As much as may be on its way at once, doubled with each round trip.
        let mut window = 14_600f64;
        let mut sent_in_all = 0u64;
        tokio::time::sleep(self.rules.rtt).await;
        loop {
            let mut head = Vec::new();
            while !head.ends_with(b"\r\n\r\n") {
                match s.read_u8().await {
                    Ok(b) => head.push(b),
                    Err(_) => return,
                }
            }
            if self.is_dead(opened) {
                tokio::time::sleep(Duration::from_secs(3600)).await;
            }
            let head = String::from_utf8_lossy(&head).to_ascii_lowercase();
            let path = head.split(' ').nth(1).unwrap().to_string();
            let mut parts = path.trim_start_matches('/').split('/');
            let (name, size): (String, u64) = (parts.next().unwrap().into(), parts.next().unwrap().parse().unwrap());
            let range = head.lines().find_map(|l| l.strip_prefix("range: bytes=")).unwrap_or("0-").trim().to_string();
            let (a, b) = range.split_once('-').unwrap();
            let from: u64 = a.parse().unwrap();
            let to = b.parse().unwrap_or(size - 1).min(size - 1);
            *self.asked.lock().unwrap() += 1;
            tokio::time::sleep(self.rules.rtt + self.rules.think).await;
            let fits = {
                let mut open = self.open.lock().unwrap();
                let all: usize = open.values().sum();
                let mine = open.entry(name.clone()).or_default();
                let fits = *mine < self.rules.conns_per_file && all < self.rules.conns;
                if fits {
                    *mine += 1;
                    let mut peak = self.peak.lock().unwrap();
                    *peak = (*peak).max(all + 1);
                }
                fits
            };
            if !fits {
                *self.refused.lock().unwrap() += 1;
                let _ = s.write_all(format!("HTTP/1.1 {} No\r\ncontent-length: 0\r\n\r\n", self.rules.refusal).as_bytes()).await;
                continue;
            }
            let _counted = Counted(&self, name.clone());
            let gate = self.files.lock().unwrap().entry(name).or_default().clone();
            let head = format!("HTTP/1.1 206 Partial Content\r\ncontent-length: {}\r\ncontent-range: bytes {from}-{to}/{size}\r\netag: \"x{size}\"\r\n\r\n", to - from + 1);
            if s.write_all(head.as_bytes()).await.is_err() {
                return;
            }
            let own = Gate::default();
            let mut at = from;
            let mut round = Instant::now();
            while at <= to {
                let n = PIECE.min(to - at + 1);
                let mut rate = window / self.rules.rtt.as_secs_f64().max(0.001);
                rate = rate.min(self.rules.per_conn.unwrap_or(f64::MAX)).min(lame.unwrap_or(f64::MAX));
                own.pass(n, rate).await;
                if let Some(most) = self.rules.per_file {
                    gate.pass(n, most).await;
                }
                self.line.pass(n, (self.rules.line)(self.begun.elapsed().as_secs_f64()).max(1.0)).await;
                if round.elapsed() >= self.rules.rtt {
                    round = Instant::now();
                    window = (window * 2.0).min(4e6);
                }
                if self.is_dead(opened) {
                    tokio::time::sleep(Duration::from_secs(3600)).await;
                }
                let bytes: Vec<u8> = (at..at + n).map(byte_at).collect();
                // (Also ends when the other side is gone.)
                if s.write_all(&bytes).await.is_err() {
                    return;
                }
                at += n;
                sent_in_all += n;
                if self.rules.cut_after.is_some_and(|most| sent_in_all >= most) {
                    return;
                }
            }
        }
    }
}

pub fn folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("fastdl-lab-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

/// Every byte is the right one.
pub fn is_whole(file: &std::path::Path, size: u64) -> bool {
    let got = std::fs::read(file).unwrap_or_default();
    got.len() as u64 == size && got.iter().enumerate().all(|(i, b)| *b == byte_at(i as u64))
}

pub struct Run {
    /// When each file was done (seconds), in the order they were added. NaN: not at all.
    pub done: Vec<f64>,
    /// Bytes in each quarter of a second.
    pub samples: Vec<u64>,
    /// Processor time of this process (with the server's).
    pub cpu: f64,
}

impl Run {
    /// Megabytes a second on average; how much each second differs from that, in percent; the
    /// longest time without a byte, in seconds. Without the first second and the last two.
    pub fn steady(&self) -> (f64, f64, f64) {
        let of = &self.samples[4.min(self.samples.len())..self.samples.len().saturating_sub(8).max(4.min(self.samples.len()))];
        let seconds: Vec<f64> = of.chunks_exact(4).map(|c| c.iter().sum::<u64>() as f64 / 1e6).collect();
        let mean = seconds.iter().sum::<f64>() / seconds.len().max(1) as f64;
        let spread = (seconds.iter().map(|s| (s - mean).powi(2)).sum::<f64>() / seconds.len().max(1) as f64).sqrt();
        let (mut pause, mut longest) = (0, 0);
        for s in of {
            pause = if *s == 0 { pause + 1 } else { 0 };
            longest = longest.max(pause);
        }
        (mean, spread / mean * 100.0, longest as f64 / 4.0)
    }
}

fn cpu_seconds() -> f64 {
    #[cfg(target_os = "linux")]
    {
        let stat = std::fs::read_to_string("/proc/self/stat").unwrap();
        let after: Vec<&str> = stat.rsplit(") ").next().unwrap().split(' ').collect();
        (after[11].parse::<f64>().unwrap() + after[12].parse::<f64>().unwrap()) / 100.0
    }
    #[cfg(not(target_os = "linux"))]
    0.0
}

/// Downloads `files` files of `size` bytes from a server with these rules.
pub async fn run(name: &str, mode: Mode, rules: Rules, files: usize, size: u64, secs: u64) -> (Run, Arc<Lab>) {
    let changes = if rules.told { rules.changes.clone() } else { Vec::new() };
    let lab = Lab::start(rules).await;
    let dir = folder(name);
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<String>();
    let tell = std::env::var_os("LAB_LOG").is_some();
    tokio::spawn(async move {
        while let Some(line) = rx.recv().await {
            if tell {
                eprintln!("{line}");
            }
        }
    });
    let m = Manager::new(Settings { mode, retries: 5 }, engine::build_client().unwrap(), tx);
    (1..=files).for_each(|i| std::fs::create_dir_all(dir.join(i.to_string())).unwrap());
    let ids: Vec<u64> = (0..files).map(|i| m.add(&[lab.url(&format!("e{}", i + 1), size)], &dir.join(format!("{}", i + 1)))[0]).collect();
    for at in changes {
        let m = m.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_secs_f64(at + 0.3)).await;
            m.network_changed();
        });
    }
    let (begun, cpu) = (Instant::now(), cpu_seconds());
    let work = tokio::spawn(m.clone().run(false));
    let mut run = Run { done: vec![f64::NAN; files], samples: Vec::new(), cpu: 0.0 };
    let mut before = 0;
    let mut tick = tokio::time::interval(Duration::from_millis(250));
    while begun.elapsed().as_secs() < secs && run.done.iter().any(|d| d.is_nan()) {
        tick.tick().await;
        let now = m.stats().net_bytes.load(Relaxed);
        run.samples.push(now - before);
        if run.samples.len() % 4 == 0 && std::env::var_os("LAB_TRACE").is_some() {
            let each: Vec<String> = m.snapshot().iter().map(|v| {
                let p = &v.progress;
                format!("{}/{} {:>4.1} {:>4.1}", p.conns.load(Relaxed), p.target_conns.load(Relaxed), v.speed_bps as f64 / 1e6, p.received.load(Relaxed) as f64 / 1e6)
            }).collect();
            println!("{name:<6}{:>3} {} || {}", run.samples.len() / 4, each.join(" | "), m.hosts().told());
        }
        before = now;
        for v in m.snapshot() {
            let i = ids.iter().position(|id| *id == v.id).unwrap();
            assert!(v.status != Status::Failed, "{name}: {}", v.message);
            if v.status == Status::Done && run.done[i].is_nan() {
                run.done[i] = begun.elapsed().as_secs_f64();
            }
        }
    }
    run.cpu = cpu_seconds() - cpu;
    m.shutdown();
    work.await.unwrap();
    for (i, done) in run.done.iter().enumerate() {
        let file = dir.join(format!("{}", i + 1)).join(size.to_string());
        assert!(done.is_nan() || is_whole(&file, size), "{name}: file {} is not what the server sent", i + 1);
    }
    let _ = std::fs::remove_dir_all(&dir);
    (run, lab)
}

/// How steady one download is, with four connections; `LAB_ORDER`: with as many as the list gives it.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "a measurement of some minutes"]
async fn steadiness() {
    let mode = if std::env::var_os("LAB_ORDER").is_some() { IN_ORDER } else { FOUR };
    let base = Rules { line: |_| 5e6, ..Rules::default() };
    let cases: Vec<(&str, Rules)> = vec![
        ("an even line", base.clone()),
        ("answers take 0.7 s", Rules { think: Duration::from_millis(700), ..base.clone() }),
        ("1.2 MB/s for each connection, 0.7 s", Rules { think: Duration::from_millis(700), per_conn: Some(1.2e6), line: |_| 20e6, ..base.clone() }),
        ("cut every 8 MB", Rules { cut_after: Some(8 * MB), per_conn: Some(1.5e6), ..base.clone() }),
        ("the network changes, and it is told", Rules { changes: vec![10.0, 18.0], told: true, ..base.clone() }),
        ("the network changes twice", Rules { changes: vec![10.0, 25.0], ..base.clone() }),
        ("every third connection is lame", Rules { lame: Some((3, 60e3)), per_conn: Some(1.5e6), line: |_| 20e6, ..base.clone() }),
        ("the line goes up and down", Rules { line: |t| if (t / 7.0) as u64 % 2 == 0 { 8e6 } else { 1.5e6 }, ..base.clone() }),
        ("a server that takes 2 connections", Rules { conns_per_file: 2, per_conn: Some(2e6), ..base.clone() }),
    ];
    println!("{:<38}{:>8}{:>9}{:>9}{:>8}{:>7}{:>8}", "", "MB/s", "spread%", "pause s", "done s", "cpu s", "asked");
    let only = std::env::var("CASE").ok();
    for (name, rules) in cases.into_iter().filter(|(n, _)| only.as_ref().is_none_or(|o| n.contains(o.as_str()))) {
        let (r, lab) = run("steady", mode, rules, 1, 130 * MB, 100).await;
        let (mean, spread, pause) = r.steady();
        println!("{name:<38}{mean:>8.2}{spread:>9.1}{pause:>9.2}{:>8.1}{:>7.2}{:>8}", r.done[0], r.cpu, lab.asked.lock().unwrap());
        if std::env::var_os("LAB_SAMPLES").is_some() {
            println!("{:?}", r.samples.chunks(4).map(|c| c.iter().sum::<u64>() / 100_000).collect::<Vec<_>>());
        }
    }
}

const FOUR: Mode = Mode::Fixed { parallel: 3, connections: 4 };

/// A phone goes from one network to another: every connection is dead, and nobody says so.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn dead_connections_are_noticed_soon() {
    let rules = Rules { line: |_| 4e6, changes: vec![3.0], ..Rules::default() };
    let (silent, told) = tokio::join!(run("dead", FOUR, rules.clone(), 1, 25 * MB, 60), run("told", FOUR, Rules { told: true, ..rules }, 1, 25 * MB, 60));
    for ((r, _), most) in [(silent, 7.5), (told, 4.5)] {
        let (_, _, pause) = r.steady();
        assert!(!r.done[0].is_nan() && pause > 0.5 && pause <= most, "nothing came for {pause} s");
    }
}

/// One connection is far slower than the others: a new one takes its place, and it does not hold up
/// the end of the file.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_lame_connection_is_replaced() {
    let rules = Rules { line: |_| 20e6, per_conn: Some(1.5e6), lame: Some((3, 40e3)), ..Rules::default() };
    let (r, _) = run("lame", FOUR, rules, 1, 70 * MB, 60).await;
    assert!(r.done[0] < 21.0, "it took {} s", r.done[0]);
}

// ---- several files, in order -------------------------------------------------------------------

const IN_ORDER: Mode = Mode::InOrder { files: 3, connections: 12 };

/// When each of five files is done, with four connections for each of three files and with the
/// files in order. `CASE`: only that one; `LAB_SHARES=10/1/1`: other shares.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "a measurement"]
async fn sharing() {
    let each = |n: usize, per_conn: f64| Rules { line: |_| 30e6, conns_per_file: n, per_conn: Some(per_conn), ..Rules::default() };
    let all = |n: usize, refusal: u16| Rules { line: |_| 30e6, conns: n, per_conn: Some(2.5e6), refusal, ..Rules::default() };
    let cases: Vec<(&str, Rules)> = vec![
        ("the line is the limit, 8 MB/s", Rules { line: |_| 8e6, ..Rules::default() }),
        ("1 MB/s for each connection", Rules { line: |_| 30e6, per_conn: Some(1e6), ..Rules::default() }),
        ("3 MB/s for each file", Rules { line: |_| 30e6, per_file: Some(3e6), ..Rules::default() }),
        ("1 connection per file (429)", each(1, 3e6)),
        ("2 connections per file (429)", each(2, 1.5e6)),
        ("4 connections per file (429)", each(4, 1e6)),
        ("2 connections per account (429)", all(2, 429)),
        ("4 connections per account (503)", all(4, 503)),
    ];
    let only = std::env::var("CASE").ok();
    for (name, rules) in cases.into_iter().filter(|(n, _)| only.as_ref().is_none_or(|o| n.starts_with(o.as_str()))) {
        let ((old, l0), (new, l1)) = tokio::join!(run("four", FOUR, rules.clone(), 5, 50 * MB, 110), run("order", IN_ORDER, rules, 5, 50 * MB, 110));
        for (what, r, lab) in [("4 each", old, l0), ("in order", new, l1)] {
            let done: String = r.done.iter().map(|d| format!("{d:>6.1}")).collect();
            println!("{name:<34}{what:<10}{done}   peak {:>2}  refused {:>3}  cpu {:.2}", lab.peak.lock().unwrap(), lab.refused.lock().unwrap(), r.cpu);
        }
    }
}

struct List {
    m: Arc<Manager>,
    lab: Arc<Lab>,
    dir: PathBuf,
    ids: Vec<u64>,
}

impl List {
    async fn new(name: &str, rules: Rules) -> List {
        let (tx, _) = tokio::sync::mpsc::unbounded_channel::<String>();
        let m = Manager::new(Settings { mode: IN_ORDER, retries: 5 }, engine::build_client().unwrap(), tx);
        tokio::spawn(m.clone().run(false));
        List { m, lab: Lab::start(rules).await, dir: folder(name), ids: Vec::new() }
    }

    fn add(&mut self, size: u64) -> u64 {
        let n = self.ids.len() + 1;
        let dir = self.dir.join(n.to_string());
        std::fs::create_dir_all(&dir).unwrap();
        self.ids.push(self.m.add(&[self.lab.url(&format!("e{n}"), size)], &dir)[0]);
        self.ids[n - 1]
    }

    fn status(&self, id: u64) -> Status {
        self.m.view(id).unwrap().status
    }

    /// Connections that receive something, by file.
    fn conns(&self) -> Vec<usize> {
        self.ids.iter().map(|id| self.m.view(*id).unwrap().progress.conns.load(Relaxed)).collect()
    }

    async fn until(&self, what: &str, secs: u64, is: impl Fn(&List) -> bool) {
        let end = Instant::now() + Duration::from_secs(secs);
        while !is(self) {
            let all: Vec<_> = self.m.snapshot().iter().map(|v| (v.id, v.status, v.message.clone())).collect();
            assert!(Instant::now() < end, "waited for {what}: {:?} {all:?}", self.conns());
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    }

    fn end(self) {
        self.m.shutdown();
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn slow(per_conn: f64) -> Rules {
    Rules { line: |_| 60e6, per_conn: Some(per_conn), rtt: Duration::from_millis(10), think: Duration::from_millis(20), ..Rules::default() }
}

/// Most connections go to the first; when it is paused they go to the next at once, and nobody
/// begins anew. A download that is put before the others takes its turn, the last one waits.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn the_effort_follows_the_order() {
    let mut l = List::new("follows", slow(400e3)).await;
    let (a, b, c, d) = (l.add(60 * MB), l.add(60 * MB), l.add(60 * MB), l.add(60 * MB));
    l.until("8, 3 and 1", 10, |l| l.conns() == [8, 3, 1, 0]).await;
    assert_eq!(l.status(d), Status::Queued);
    let had = l.m.view(b).unwrap().bytes().0;
    l.m.pause(&[a]);
    l.until("the next to get them", 5, |l| l.conns() == [0, 8, 3, 1]).await;
    assert!(l.m.view(b).unwrap().bytes().0 >= had, "nothing is thrown away");
    l.m.resume(&[a]);
    l.until("the first to get them back", 5, |l| l.conns() == [8, 3, 1, 0]).await;
    let had = l.m.view(c).unwrap().bytes().0;
    // The last one goes first now.
    l.m.set_order(&[d, a, b, c]);
    l.until("the new order", 5, |l| l.conns() == [3, 1, 0, 8]).await;
    assert_eq!(l.status(c), Status::Queued);
    assert!(l.m.view(c).unwrap().bytes().0 + 200_000 >= had, "what it has stays");
    // (The server notices a moment later that a connection is closed.)
    l.until("no more than 12 at the server", 3, |l| l.lab.serves() <= 12).await;
    l.end();
}

/// A server that takes few connections for each file, or for all: no file fails, and none is
/// refused again and again.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_server_that_refuses_is_not_pressed() {
    let one = async |name: &str, rules: Rules, most: usize| {
        let mut l = List::new(name, rules).await;
        for _ in 0..4 {
            l.add(12 * MB);
        }
        l.until("all to be done", 60, |l| l.ids.iter().all(|id| l.status(*id) == Status::Done)).await;
        for n in 1..=4 {
            assert!(is_whole(&l.dir.join(format!("{n}/{}", 12 * MB)), 12 * MB), "{name}: file {n}");
        }
        let (refused, peak) = (*l.lab.refused.lock().unwrap(), *l.lab.peak.lock().unwrap());
        assert!(refused <= most, "{name}: refused {refused} times");
        println!("{name}: refused {refused}, peak {peak}");
        l.end();
    };
    tokio::join!(
        one("each1", Rules { conns_per_file: 1, ..slow(3e6) }, 30),
        one("each2", Rules { conns_per_file: 2, ..slow(1.5e6) }, 30),
        one("all1", Rules { conns: 1, refusal: 503, ..slow(3e6) }, 30),
        one("all4", Rules { conns: 4, ..slow(1.5e6) }, 30),
    );
}
