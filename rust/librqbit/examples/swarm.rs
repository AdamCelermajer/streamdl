//! How fast a video starts and jumps, measured with made-up seeders on this machine: every seeder
//! has its own speed and answers after a round trip, and all of them share one line (the phone's
//! connection). No network, no real torrent; the same every time (give or take the scheduler).
//!
//! `cargo run --release -p librqbit --example swarm -- [scenario ...]`
//!
//! For each scenario: the time to the first 2 MB, to the end of the file (where Matroska keeps
//! its index) and back; then the video is played at its own rate and the stalls are added up; then
//! three jumps, each until 3 MB are there. The last scenario, `nobody`, measures the processor time
//! used while no one sends anything.

use std::{
    collections::VecDeque,
    net::SocketAddr,
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering::Relaxed},
    },
    time::{Duration, Instant},
};

use librqbit::{AddTorrent, AddTorrentOptions, Session, SessionOptions};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncSeekExt, AsyncWrite, AsyncWriteExt},
    net::{TcpListener, TcpStream},
};

// (The other side of encrypted connections is not a part of the library.)
#[allow(dead_code)]
#[path = "../src/mse.rs"]
mod mse;
#[path = "../src/tests/mse_answer.rs"]
mod mse_answer;
#[allow(dead_code)]
#[path = "../src/vectored_traits.rs"]
mod vectored_traits;

const BLOCK: usize = 16 * 1024;

/// The bytes of the made-up video at `offset` (a multiple of 8).
fn content(offset: u64, buf: &mut [u8]) {
    for (i, c) in buf.chunks_mut(8).enumerate() {
        let mut z = (offset / 8 + i as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15);
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z ^= z >> 27;
        c.copy_from_slice(&z.to_le_bytes()[..c.len()]);
    }
}

struct Torrent {
    info_hash: [u8; 20],
    file: Vec<u8>,
    size: u64,
    piece: u64,
}

fn make_torrent(size: u64, piece: u64) -> Torrent {
    use sha1w::{ISha1, Sha1};
    let count = size.div_ceil(piece);
    let threads = 8;
    let mut hashes = vec![[0u8; 20]; count as usize];
    std::thread::scope(|s| {
        for (t, part) in hashes.chunks_mut((count as usize).div_ceil(threads)).enumerate() {
            let first = t * (count as usize).div_ceil(threads);
            s.spawn(move || {
                let mut buf = vec![0u8; 256 * 1024];
                for (i, out) in part.iter_mut().enumerate() {
                    let mut at = (first + i) as u64 * piece;
                    let end = (at + piece).min(size);
                    let mut h = Sha1::new();
                    while at < end {
                        let n = (buf.len() as u64).min(end - at) as usize;
                        content(at, &mut buf[..n]);
                        h.update(&buf[..n]);
                        at += n as u64;
                    }
                    *out = h.finish();
                }
            });
        }
    });
    let mut info = format!("d6:lengthi{size}e4:name9:video.mkv12:piece lengthi{piece}e6:pieces{}:", count * 20).into_bytes();
    hashes.iter().for_each(|h| info.extend_from_slice(h));
    info.push(b'e');
    let mut h = Sha1::new();
    h.update(&info);
    let mut file = b"d4:info".to_vec();
    file.extend_from_slice(&info);
    file.push(b'e');
    Torrent { info_hash: h.finish(), file, size, piece }
}

/// The one line all seeders share: a block waits until those before it have gone through.
struct Line {
    bytes_per_sec: f64,
    free_at: Mutex<Instant>,
    sent: AtomicU64,
}

impl Line {
    async fn send(&self, bytes: usize) {
        self.sent.fetch_add(bytes as u64, Relaxed);
        let until = {
            let mut free = self.free_at.lock().unwrap();
            *free = (*free).max(Instant::now()) + Duration::from_secs_f64(bytes as f64 / self.bytes_per_sec);
            *free
        };
        tokio::time::sleep_until(until.into()).await;
    }
}

#[derive(Clone, Copy)]
struct Seeder {
    /// Bytes per second.
    rate: f64,
    round_trip: Duration,
    /// Stops sending after this many blocks, without closing the connection.
    stalls_after: Option<usize>,
    plain: Plain,
}

/// What happens to a plain call. (Whoever does not take it takes an encrypted one.)
#[derive(Clone, Copy, PartialEq)]
enum Plain {
    Taken,
    HungUp,
    Cut,
    /// Never answered.
    Swallowed,
}

/// Takes a call, and is a seeder then.
async fn take_call(mut sock: TcpStream, me: Seeder, t: Arc<Torrent>, line: Arc<Line>, id: u8) -> std::io::Result<()> {
    sock.set_nodelay(true)?;
    if me.plain == Plain::Taken {
        let (read, write) = sock.into_split();
        return seed(read, write, me, t, line, id).await;
    }
    let mut first = [0];
    sock.peek(&mut first).await?;
    // (To take the call, and to answer.)
    tokio::time::sleep(me.round_trip * 2).await;
    if first[0] == 19 {
        match me.plain {
            Plain::Swallowed => std::future::pending::<()>().await,
            // (The connection is cut, not ended, when something was not read.)
            Plain::Cut => {}
            _ => _ = sock.read_exact(&mut [0; 68]).await?,
        }
        return Ok(());
    }
    let mut buf = vec![0; 4096];
    let (there, keys) = mse_answer::answer(&mut sock, mse::Secret::new(), &t.info_hash, mse::RC4, &mut buf).await?;
    let keys = keys.unwrap();
    tokio::time::sleep(me.round_trip).await;
    let (read, write) = sock.into_split();
    let read = buf[there].chain(mse::Decrypted { from: read, key: keys.receive });
    seed(read, mse::Encrypted::new(write, keys.send), me, t, line, id).await
}

async fn seed(mut read: impl AsyncRead + Unpin, mut write: impl AsyncWrite + Unpin, me: Seeder, t: Arc<Torrent>, line: Arc<Line>, id: u8) -> std::io::Result<()> {
    let mut hs = [0u8; 68];
    read.read_exact(&mut hs).await?;
    if hs[28..48] != t.info_hash {
        return Ok(());
    }
    let mut out = vec![19u8];
    out.extend_from_slice(b"BitTorrent protocol");
    out.extend_from_slice(&[0; 8]);
    out.extend_from_slice(&t.info_hash);
    out.extend_from_slice(b"-SW0001-");
    out.extend_from_slice(&[b'a' + id % 26; 11]);
    out.push(id);
    // Bitfield (everything), unchoke.
    let pieces = t.size.div_ceil(t.piece) as usize;
    let mut bits = vec![0u8; pieces.div_ceil(8)];
    (0..pieces).for_each(|i| bits[i / 8] |= 0x80 >> (i % 8));
    out.extend_from_slice(&(bits.len() as u32 + 1).to_be_bytes());
    out.push(5);
    out.extend_from_slice(&bits);
    out.extend_from_slice(&[0, 0, 0, 1, 1]);
    write.write_all(&out).await?;

    let queue: Arc<Mutex<VecDeque<(Instant, u32, u32, u32)>>> = Default::default();
    let wake = Arc::new(tokio::sync::Notify::new());
    let (q, w) = (queue.clone(), wake.clone());
    let reader = async move {
        loop {
            let len = read.read_u32().await? as usize;
            let mut msg = vec![0u8; len];
            read.read_exact(&mut msg).await?;
            if len == 13 && (msg[0] == 6 || msg[0] == 8) {
                let n = |i: usize| u32::from_be_bytes(msg[i..i + 4].try_into().unwrap());
                let (piece, begin, size) = (n(1), n(5), n(9));
                let mut q = q.lock().unwrap();
                if msg[0] == 6 {
                    q.push_back((Instant::now() + me.round_trip, piece, begin, size));
                } else {
                    q.retain(|r| (r.1, r.2) != (piece, begin));
                }
                drop(q);
                w.notify_one();
            }
        }
        #[allow(unreachable_code)]
        Ok::<_, std::io::Error>(())
    };
    let writer = async move {
        let mut free_at = Instant::now();
        let mut blocks = 0;
        let mut buf = vec![0u8; BLOCK + 13];
        loop {
            let next = queue.lock().unwrap().front().copied();
            let Some((at, ..)) = next else {
                wake.notified().await;
                continue;
            };
            tokio::time::sleep_until(at.max(free_at).into()).await;
            // (It can have been cancelled meanwhile.)
            let Some((_, piece, begin, size)) = queue.lock().unwrap().pop_front() else { continue };
            if me.stalls_after.is_some_and(|n| blocks >= n) {
                std::future::pending::<()>().await;
            }
            blocks += 1;
            free_at = Instant::now().max(free_at) + Duration::from_secs_f64(size as f64 / me.rate);
            line.send(size as usize).await;
            buf[..4].copy_from_slice(&(size + 9).to_be_bytes());
            buf[4] = 7;
            buf[5..9].copy_from_slice(&piece.to_be_bytes());
            buf[9..13].copy_from_slice(&begin.to_be_bytes());
            content(piece as u64 * t.piece + begin as u64, &mut buf[13..13 + size as usize]);
            write.write_all(&buf[..13 + size as usize]).await?;
        }
        #[allow(unreachable_code)]
        Ok::<_, std::io::Error>(())
    };
    tokio::select! { r = reader => r, r = writer => r }
}

struct Scenario {
    name: &'static str,
    size_mb: u64,
    piece_kb: u64,
    /// The phone's line, Mbit/s.
    line_mbit: f64,
    /// The video's own rate, Mbit/s.
    video_mbit: f64,
    /// (how many, Mbit/s each, round trip ms, stalls after n blocks)
    seeders: &'static [(usize, f64, u64, Option<usize>)],
    /// For each seeder, so many addresses before it that never answer.
    silent: usize,
    /// How long the video is played.
    seconds: u32,
    /// For each seeder, so many addresses before it that hang up on everybody.
    hang_up: usize,
    /// So do the first seeders of all, on plain calls: so many, or the network does it for them.
    encrypted_only: usize,
    network: Plain,
}

const OPEN: Scenario = Scenario { name: "", size_mb: 1500, piece_kb: 2048, line_mbit: 100.0, video_mbit: 5.0, seeders: &[], silent: 0, seconds: 5, hang_up: 0, encrypted_only: 0, network: Plain::Taken };

const SCENARIOS: &[Scenario] = &[
    Scenario {
        name: "phone: 25 Mbit line, 60 seeders",
        size_mb: 1500,
        piece_kb: 2048,
        line_mbit: 25.0,
        video_mbit: 5.0,
        seeders: &[(60, 4.0, 60, None)],
        silent: 0,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "phone, big pieces: 25 Mbit line, 60 seeders, 8 MB pieces",
        size_mb: 4000,
        piece_kb: 8192,
        line_mbit: 25.0,
        video_mbit: 8.0,
        seeders: &[(60, 4.0, 60, None)],
        silent: 0,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "home: 200 Mbit line, 40 seeders of all kinds",
        size_mb: 3000,
        piece_kb: 4096,
        line_mbit: 200.0,
        video_mbit: 10.0,
        seeders: &[(5, 40.0, 30, None), (15, 5.0, 80, None), (20, 0.5, 150, None)],
        silent: 0,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "few: 6 seeders, 12 Mbit together",
        size_mb: 1500,
        piece_kb: 4096,
        line_mbit: 50.0,
        video_mbit: 5.0,
        seeders: &[(6, 2.0, 80, None)],
        silent: 0,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "bad ones: 10 good, 20 that stop sending, 10 very slow",
        size_mb: 1500,
        piece_kb: 2048,
        line_mbit: 50.0,
        video_mbit: 5.0,
        seeders: &[(10, 3.0, 60, None), (20, 3.0, 60, Some(8)), (10, 0.1, 200, None)],
        silent: 0,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "silent: 40 seeders among 600 addresses",
        size_mb: 3000,
        piece_kb: 4096,
        line_mbit: 100.0,
        video_mbit: 20.0,
        seeders: &[(40, 2.0, 80, None)],
        silent: 14,
        seconds: 25,
        ..OPEN
    },
    Scenario {
        name: "uneven: 3 fast ones among 50",
        size_mb: 1500,
        piece_kb: 512,
        line_mbit: 300.0,
        video_mbit: 10.0,
        seeders: &[(20, 0.3, 250, None), (3, 80.0, 50, None), (12, 3.0, 100, None), (15, 0.3, 250, None)],
        silent: 5,
        seconds: 5,
        ..OPEN
    },
    Scenario {
        name: "three: only the 3 fast ones",
        size_mb: 1500,
        piece_kb: 512,
        line_mbit: 300.0,
        video_mbit: 10.0,
        seeders: &[(3, 80.0, 50, None)],
        silent: 0,
        seconds: 5,
        ..OPEN
    },
    Scenario {
        name: "popular: 200 seeders, the first 100 slow",
        size_mb: 3000,
        piece_kb: 4096,
        line_mbit: 100.0,
        video_mbit: 20.0,
        seeders: &[(100, 0.1, 80, None), (100, 2.0, 80, None)],
        silent: 0,
        seconds: 90,
        ..OPEN
    },
    Scenario {
        name: "hang-ups: 40 seeders among 600 addresses, 160 hang up, 6 seeders encrypted only",
        seeders: &[(40, 2.0, 80, None)],
        silent: 10,
        hang_up: 4,
        encrypted_only: 6,
        ..OPEN
    },
    Scenario {
        name: "encrypted: all of 10 seeders take encrypted calls only",
        seeders: &[(10, 4.0, 80, None)],
        encrypted_only: 10,
        ..OPEN
    },
    Scenario {
        name: "cut: a network that cuts plain connections, 40 seeders among 200",
        seeders: &[(40, 2.0, 80, None)],
        silent: 4,
        network: Plain::Cut,
        ..OPEN
    },
    Scenario {
        name: "swallowed: a network that lets plain connections wait for ever, 40 seeders among 200",
        seeders: &[(40, 2.0, 80, None)],
        silent: 4,
        network: Plain::Swallowed,
        ..OPEN
    },
];

const LIMIT: Duration = Duration::from_secs(60);

fn show(t: Option<Duration>) -> String {
    t.map(|t| format!("{:.1} s", t.as_secs_f64())).unwrap_or_else(|| "over 60 s".into())
}

async fn read(s: &mut (impl AsyncReadExt + Unpin), n: u64) -> Option<Duration> {
    let started = Instant::now();
    let mut buf = vec![0u8; 256 * 1024];
    let all = async {
        let mut left = n;
        while left > 0 {
            let k = (buf.len() as u64).min(left) as usize;
            match s.read(&mut buf[..k]).await.expect("reading the stream failed") {
                0 => break,
                r => left -= r as u64,
            }
        }
    };
    tokio::time::timeout(LIMIT, all).await.ok().map(|_| started.elapsed())
}

async fn run(sc: &Scenario) -> anyhow::Result<()> {
    let t = Arc::new(make_torrent(sc.size_mb << 20, sc.piece_kb << 10));
    let line = Arc::new(Line { bytes_per_sec: sc.line_mbit * 125_000.0, free_at: Mutex::new(Instant::now()), sent: AtomicU64::new(0) });
    let mut peers: Vec<SocketAddr> = Vec::new();
    let mut seeders = 0;
    for (count, mbit, round_trip, stalls_after) in sc.seeders {
        for _ in 0..*count {
            let round_trip = Duration::from_millis(*round_trip);
            for _ in 0..sc.hang_up {
                let l = TcpListener::bind("127.0.0.1:0").await?;
                peers.push(l.local_addr()?);
                tokio::spawn(async move {
                    while let Ok((sock, _)) = l.accept().await {
                        tokio::spawn(async move {
                            tokio::time::sleep(round_trip * 2).await;
                            drop(sock);
                        });
                    }
                });
            }
            seeders += 1;
            let plain = if seeders <= sc.encrypted_only { Plain::HungUp } else { sc.network };
            let me = Seeder { rate: mbit * 125_000.0, round_trip, stalls_after: *stalls_after, plain };
            let l = TcpListener::bind("127.0.0.1:0").await?;
            let id = peers.len() as u8;
            // (Networks for documentation only.)
            let nets = [[192, 0, 2], [198, 51, 100], [203, 0, 113]];
            let there = peers.len();
            peers.extend((there..there + sc.silent).map(|n| {
                let [a, b, c] = nets[n / 250 % 3];
                SocketAddr::from(([a, b, c, 1 + (n % 250) as u8], 6881))
            }));
            peers.push(l.local_addr()?);
            let (t, line) = (t.clone(), line.clone());
            tokio::spawn(async move {
                while let Ok((sock, _)) = l.accept().await {
                    tokio::spawn(take_call(sock, me, t.clone(), line.clone(), id));
                }
            });
        }
    }
    let dir = tempfile::tempdir()?;
    let session = Session::new_with_opts(
        dir.path().to_owned(),
        SessionOptions { dht: None, disable_trackers: true, ..Default::default() },
    )
    .await?;
    let limit = std::env::var("PEERS").ok().and_then(|p| p.parse().ok());
    println!("\n{}{}", sc.name, limit.map(|l: usize| format!(" (at most {l} connected)")).unwrap_or_default());
    let handle = session
        .add_torrent(
            AddTorrent::from_bytes(t.file.clone()),
            Some(AddTorrentOptions { overwrite: true, initial_peers: Some(peers), peer_limit: limit, only_files: Some(vec![]), ..Default::default() }),
        )
        .await?
        .into_handle()
        .unwrap();
    handle.wait_until_initialized().await?;

    let started = Instant::now();
    let mut s = handle.clone().stream(0).await?;
    let head = read(&mut s, 2 << 20).await;
    drop(s);
    if head.is_none() {
        println!("  start: nothing for 60 s");
        session.stop().await;
        return Ok(());
    }
    let mut s = handle.clone().stream(0).await?;
    s.seek(std::io::SeekFrom::Start(t.size - (1 << 20))).await?;
    let tail = read(&mut s, 1 << 20).await;
    drop(s);
    let mut s = handle.clone().stream(0).await?;
    let back = read(&mut s, 4 << 20).await;
    println!("  start: first 2 MB {}, the end {}, 4 MB again {}; the video can start after {:.1} s", show(head), show(tail), show(back), started.elapsed().as_secs_f64());

    // The video, 1 s of it at a time.
    let second = (sc.video_mbit * 125_000.0) as u64;
    let (mut stalls, mut stalled) = (0, Duration::ZERO);
    let mut clock = Instant::now();
    for _ in 0..sc.seconds {
        clock += Duration::from_secs(1);
        read(&mut s, second).await;
        let late = Instant::now().saturating_duration_since(clock);
        if late > Duration::from_millis(100) {
            stalls += 1;
            stalled += late;
            clock += late;
        }
        tokio::time::sleep_until(clock.into()).await;
    }
    println!("  {} s of the video: {stalls} stalls, {:.1} s", sc.seconds, stalled.as_secs_f64());

    let mut jumps = Vec::new();
    for pct in [50, 85, 25] {
        drop(s);
        s = handle.clone().stream(0).await?;
        s.seek(std::io::SeekFrom::Start(t.size * pct / 100)).await?;
        jumps.push(show(read(&mut s, 3 << 20).await));
    }
    println!("  jumps: {}", jumps.join(", "));
    let useful = handle.stats().progress_bytes.max(handle.stats().file_progress.iter().sum());
    println!("  over the line {} MB, kept {} MB", line.sent.load(Relaxed) >> 20, useful >> 20);
    drop(s);
    session.stop().await;
    Ok(())
}

/// Processor time this process has used.
fn cpu_time() -> Option<Duration> {
    // Linux: utime and stime, in 1/100 s, 12 fields after the name in brackets.
    let stat = std::fs::read_to_string("/proc/self/stat").ok()?;
    let mut fields = stat.rsplit_once(')')?.1.split_whitespace().skip(11);
    let ticks = fields.next()?.parse::<u64>().ok()? + fields.next()?.parse::<u64>().ok()?;
    Some(Duration::from_millis(ticks * 10))
}

/// Somebody who has nothing of the torrent, or has it all and sends nothing.
async fn useless(mut sock: TcpStream, t: Arc<Torrent>, has_it: bool, id: u8) -> std::io::Result<()> {
    let mut hs = [0u8; 68];
    sock.read_exact(&mut hs).await?;
    let mut out = vec![19u8];
    out.extend_from_slice(b"BitTorrent protocol");
    out.extend_from_slice(&[0; 8]);
    out.extend_from_slice(&t.info_hash);
    out.extend_from_slice(b"-SW0002-");
    out.extend_from_slice(&[b'a' + id % 26; 11]);
    out.push(id);
    let pieces = t.size.div_ceil(t.piece) as usize;
    let mut bits = vec![0u8; pieces.div_ceil(8)];
    if has_it {
        (0..pieces).for_each(|i| bits[i / 8] |= 0x80 >> (i % 8));
    }
    out.extend_from_slice(&(bits.len() as u32 + 1).to_be_bytes());
    out.push(5);
    out.extend_from_slice(&bits);
    sock.write_all(&out).await?;
    let mut sink = vec![0u8; 4096];
    while sock.read(&mut sink).await? > 0 {}
    Ok(())
}

/// Nobody sends anything: 20 that have nothing, 20 that never let us ask, 100 that are not there.
/// A stream waits for its first bytes meanwhile. How much processor time that takes (a report of
/// 100% with the upstream library: rqbit issue 753).
async fn nobody() -> anyhow::Result<()> {
    const SECS: u64 = 60;
    let t = Arc::new(make_torrent(1500 << 20, 1 << 20));
    let mut peers: Vec<SocketAddr> = Vec::new();
    for i in 0..40u8 {
        let l = TcpListener::bind("127.0.0.1:0").await?;
        peers.push(l.local_addr()?);
        let t = t.clone();
        tokio::spawn(async move {
            while let Ok((sock, _)) = l.accept().await {
                tokio::spawn(useless(sock, t.clone(), i % 2 == 0, i));
            }
        });
    }
    // Refused at once, and (192.0.2.0/24: for documentation only) never answered.
    peers.extend((0..50).map(|i| SocketAddr::from(([127, 0, 0, 1], 2 + i))));
    peers.extend((0..50).map(|i| SocketAddr::from(([192, 0, 2, 1 + i], 6881))));
    let dir = tempfile::tempdir()?;
    let session = Session::new_with_opts(
        dir.path().to_owned(),
        SessionOptions { dht: None, disable_trackers: true, ..Default::default() },
    )
    .await?;
    println!("\nnobody: 140 addresses, none of them sends anything");
    let options = AddTorrentOptions { overwrite: true, initial_peers: Some(peers), only_files: Some(vec![]), ..Default::default() };
    let handle = session.add_torrent(AddTorrent::from_bytes(t.file.clone()), Some(options)).await?.into_handle().unwrap();
    handle.wait_until_initialized().await?;
    let mut s = handle.clone().stream(0).await?;
    let before = cpu_time();
    let _ = tokio::time::timeout(Duration::from_secs(SECS), s.read_u8()).await;
    if let (Some(a), Some(b)) = (before, cpu_time()) {
        println!("  processor time in {SECS} s: {:.2} s ({:.1}%)", (b - a).as_secs_f64(), (b - a).as_secs_f64() * 100.0 / SECS as f64);
    }
    drop(s);
    session.stop().await;
    Ok(())
}

fn main() -> anyhow::Result<()> {
    if std::env::var("RUST_LOG").is_ok() {
        tracing_subscriber::fmt().with_env_filter(tracing_subscriber::EnvFilter::from_default_env()).init();
    }
    let wanted: Vec<String> = std::env::args().skip(1).collect();
    tokio::runtime::Builder::new_multi_thread().worker_threads(6).enable_all().build()?.block_on(async {
        for sc in SCENARIOS.iter().filter(|s| wanted.is_empty() || wanted.iter().any(|w| s.name.starts_with(w.as_str()))) {
            run(sc).await?;
        }
        if wanted.is_empty() || wanted.iter().any(|w| "nobody".starts_with(w.as_str())) {
            nobody().await?;
        }
        Ok(())
    })
}
