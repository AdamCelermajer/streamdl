//! The same as `swarm`, but with a real torrent and real people: how soon a video starts and how
//! long jumps take. `cargo run --release -p librqbit --example real -- <magnet link or .torrent file>`
//! (PEERS=n: at most n connected; QUICK=1: only the start and one jump, and the start again with the people who sent something).

use std::{
    io::SeekFrom,
    time::{Duration, Instant},
};

use librqbit::{AddTorrent, AddTorrentOptions, PeerConnectionOptions, Session, SessionOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt};

async fn read(s: &mut (impl AsyncReadExt + Unpin), n: usize) -> String {
    let started = Instant::now();
    let all = async {
        let (mut left, mut buf) = (n, vec![0u8; 256 * 1024]);
        while left > 0 {
            let k = buf.len().min(left);
            match s.read(&mut buf[..k]).await.expect("reading the stream failed") {
                0 => break,
                r => left -= r,
            }
        }
    };
    match tokio::time::timeout(Duration::from_secs(90), all).await {
        Ok(()) => format!("{:.1} s", started.elapsed().as_secs_f32()),
        Err(_) => "over 90 s".into(),
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    if std::env::var("RUST_LOG").is_ok() {
        tracing_subscriber::fmt().with_env_filter(tracing_subscriber::EnvFilter::from_default_env()).init();
    }
    let link = std::env::args().nth(1).expect("a magnet link or the path of a .torrent file");
    let add = if link.starts_with("magnet:") { AddTorrent::from_url(&link) } else { AddTorrent::from_bytes(std::fs::read(&link)?) };
    let dir = tempfile::tempdir()?;
    let peer_limit = std::env::var("PEERS").ok().and_then(|p| p.parse().ok()).or(Some(60));
    let session = Session::new_with_opts(dir.path().into(), SessionOptions { peer_limit, ..Default::default() }).await?;
    let started = Instant::now();
    let peer_opts = Some(PeerConnectionOptions { connect_timeout: Some(Duration::from_secs(4)), ..Default::default() });
    let options = AddTorrentOptions { overwrite: true, only_files: Some(vec![]), peer_opts, ..Default::default() };
    let t = session.add_torrent(add, Some(options)).await?.into_handle().unwrap();
    t.wait_until_initialized().await?;
    println!("file list after {:.1} s", started.elapsed().as_secs_f32());
    let (id, len, piece) = t.with_metadata(|m| {
        let (i, f) = m.file_infos.iter().enumerate().max_by_key(|(_, f)| f.len).unwrap();
        (i, f.len, m.lengths().default_piece_length())
    })?;
    println!("{} MB in pieces of {} KB", len >> 20, piece >> 10);
    // How many answer.
    let people = tokio::spawn({
        let t = t.clone();
        async move {
            let started = Instant::now();
            let mut lines = Vec::new();
            for at in [1, 3, 5, 10, 15] {
                tokio::time::sleep_until((started + Duration::from_secs(at)).into()).await;
                let Some(p) = t.live().map(|l| l.stats_snapshot().peer_stats) else { break };
                lines.push(format!("after {at} s: {} known, {} called, {} connected ({} encrypted)", p.seen, p.connecting, p.live, p.live_encrypted));
            }
            lines.join("\n")
        }
    });

    let opened = Instant::now();
    let mut s = t.clone().stream(id).await?;
    let head = read(&mut s, 2 << 20).await;
    s.seek(SeekFrom::Start(len - (1 << 20))).await?;
    let tail = read(&mut s, 1 << 20).await;
    s.seek(SeekFrom::Start(0)).await?;
    let back = read(&mut s, 4 << 20).await;
    println!("first 2 MB {head}, the end {tail}, 4 MB again {back}: starts after {:.1} s", started.elapsed().as_secs_f32());
    if std::env::var("QUICK").is_ok() {
        // Only the start and one jump, to be repeated often. (Nobody jumps in the first moment.)
        tokio::time::sleep_until((opened + Duration::from_secs(6)).into()).await;
        drop(s);
        s = t.clone().stream_from(id, len / 2).await?;
        println!("jump to 50%: {}", read(&mut s, 3 << 20).await);
        // The same once more, from nothing: with those who sent something, and without.
        let mut sent = t.live().map(|l| l.who_sent()).unwrap_or_default();
        sent.sort_unstable_by_key(|(_, bytes)| std::cmp::Reverse(*bytes));
        let best: Vec<_> = sent.into_iter().take(50).map(|(who, _)| who).collect();
        drop(s);
        session.stop().await;
        let mut turns = [Vec::new(), best];
        if started.elapsed().subsec_nanos() % 2 == 0 {
            turns.reverse();
        }
        for known in turns {
            let dir = tempfile::tempdir()?;
            let session = Session::new_with_opts(dir.path().into(), SessionOptions { peer_limit, ..Default::default() }).await?;
            let started = Instant::now();
            let peer_opts = Some(PeerConnectionOptions { connect_timeout: Some(Duration::from_secs(4)), ..Default::default() });
            let n = known.len();
            let options = AddTorrentOptions { overwrite: true, only_files: Some(vec![]), peer_opts, initial_peers: Some(known), ..Default::default() };
            let t = session.add_torrent(AddTorrent::from_url(&link), Some(options)).await?.into_handle().unwrap();
            t.wait_until_initialized().await?;
            let list = started.elapsed().as_secs_f32();
            let mut s = t.clone().stream(id).await?;
            read(&mut s, 2 << 20).await;
            s.seek(SeekFrom::Start(len - (1 << 20))).await?;
            read(&mut s, 1 << 20).await;
            println!("again, {n} known: file list {list:.1} s, starts after {:.1} s", started.elapsed().as_secs_f32());
            drop(s);
            session.stop().await;
        }
        return Ok(());
    }
    for pct in [50, 85, 25] {
        drop(s);
        s = t.clone().stream_from(id, len * pct / 100).await?;
        println!("jump to {pct}%: {}", read(&mut s, 3 << 20).await);
    }
    let kept = || t.stats().file_progress.iter().sum::<u64>();
    let (before, at) = (kept(), Instant::now());
    drop(s);
    s = t.clone().stream_from(id, len * 60 / 100).await?;
    read(&mut s, 60 << 20).await;
    println!("60 MB in a row: {:.1} Mbit/s", (kept() - before) as f64 / 125_000.0 / at.elapsed().as_secs_f64());
    println!("{}", t.stats());
    println!("{}", people.await?);
    session.stop().await;
    Ok(())
}
