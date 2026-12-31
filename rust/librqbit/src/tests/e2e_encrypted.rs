//! StreamDL: people who accept encrypted connections only (`mse.rs`), and networks that cut the others.

use std::{
    net::{Ipv4Addr, SocketAddr},
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering::Relaxed},
    },
    time::{Duration, Instant},
};

use tempfile::TempDir;
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt, copy_bidirectional, join},
    net::{TcpListener, TcpStream},
    time::timeout,
};

use super::{
    mse_answer::answer,
    test_util::{create_default_random_dir_with_torrents, setup_test_logging},
};
use crate::{
    AddTorrent, AddTorrentOptions, CreateTorrentOptions, ListenerOptions, ManagedTorrent, PeerConnectionOptions, Session, SessionOptions, create_torrent,
    mse::{Decrypted, Encrypted, PLAIN, RC4, Secret},
    spawn_utils::BlockingSpawner,
};

/// What somebody does when a plain call comes.
#[derive(Clone, Copy, PartialEq)]
enum Plain {
    Accept,
    /// Ends the connection, or cuts it (that happens when something was not read).
    HangUp,
    Cut,
    Ignore,
}

#[derive(Default)]
struct Calls {
    plain: AtomicUsize,
    encrypted: AtomicUsize,
}

impl Calls {
    /// (plain, encrypted)
    fn count(&self) -> (usize, usize) {
        (self.plain.load(Relaxed), self.encrypted.load(Relaxed))
    }
}

/// Somebody who has the file.
struct Seeder {
    _session: Arc<Session>,
    _files: TempDir,
    torrent: Vec<u8>,
    magnet: String,
    info_hash: [u8; 20],
    content: Vec<u8>,
    addr: SocketAddr,
}

async fn seeder() -> anyhow::Result<Seeder> {
    setup_test_logging();
    let files = create_default_random_dir_with_torrents(1, 300_000, Some("test_encrypted"));
    let options = CreateTorrentOptions { piece_length: Some(65536), ..Default::default() };
    let torrent = create_torrent(files.path(), options, &BlockingSpawner::new(1)).await?;
    let listen = ListenerOptions { listen_addr: (Ipv4Addr::LOCALHOST, 0).into(), ..Default::default() };
    let session = Session::new_with_opts(files.path().into(), SessionOptions { dht: None, listen: Some(listen), ..Default::default() }).await?;
    let options = AddTorrentOptions { output_folder: Some(files.path().to_str().unwrap().to_owned()), overwrite: true, ..Default::default() };
    let there = session.add_torrent(AddTorrent::from_bytes(torrent.as_bytes()?), Some(options)).await?.into_handle().unwrap();
    timeout(Duration::from_secs(5), there.wait_until_completed()).await??;
    Ok(Seeder {
        addr: (Ipv4Addr::LOCALHOST, session.listen_addr().unwrap().port()).into(),
        _session: session,
        torrent: torrent.as_bytes()?.to_vec(),
        magnet: format!("magnet:?xt=urn:btih:{}", torrent.info_hash().as_string()),
        info_hash: torrent.info_hash().0,
        content: std::fs::read(files.path().join("0.data"))?,
        _files: files,
    })
}

/// Another address for the seeder. Encrypted calls are answered with `choose`.
async fn front(seeder: &Seeder, plain: Plain, choose: Option<u32>, calls: &Arc<Calls>) -> SocketAddr {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
    let addr = listener.local_addr().unwrap();
    let (behind, info_hash, calls) = (seeder.addr, seeder.info_hash, calls.clone());
    tokio::spawn(async move {
        while let Ok((mut conn, _)) = listener.accept().await {
            let calls = calls.clone();
            tokio::spawn(async move {
                let mut first = [0; 20];
                conn.peek(&mut first).await?;
                let is_plain = first[0] == 19;
                (if is_plain { &calls.plain } else { &calls.encrypted }).fetch_add(1, Relaxed);
                match (is_plain, choose) {
                    (true, _) if plain == Plain::HangUp => {
                        conn.read_exact(&mut [0; 68]).await?;
                    }
                    (true, _) if plain == Plain::Cut => {}
                    (true, _) if plain == Plain::Ignore => std::future::pending().await,
                    (true, _) => {
                        copy_bidirectional(&mut conn, &mut TcpStream::connect(behind).await?).await?;
                    }
                    (false, None) => {}
                    (false, Some(choose)) => {
                        let mut buf = vec![0; 4096];
                        let (there, keys) = answer(&mut conn, Secret::new(), &info_hash, choose, &mut buf).await?;
                        let mut seeder = TcpStream::connect(behind).await?;
                        seeder.write_all(&buf[there]).await?;
                        if let Some(keys) = keys {
                            let (read, write) = conn.into_split();
                            let mut conn = join(Decrypted { from: read, key: keys.receive }, Encrypted::new(write, keys.send));
                            copy_bidirectional(&mut conn, &mut seeder).await?;
                        } else {
                            copy_bidirectional(&mut conn, &mut seeder).await?;
                        }
                    }
                }
                std::io::Result::Ok(())
            });
        }
    });
    addr
}

struct Viewer {
    session: Arc<Session>,
    _dir: TempDir,
}

impl Viewer {
    async fn new() -> anyhow::Result<Self> {
        let dir = TempDir::with_prefix("test_encrypted_viewer")?;
        Ok(Viewer { session: Session::new_with_opts(dir.path().into(), SessionOptions { dht: None, ..Default::default() }).await?, _dir: dir })
    }

    async fn open(&self, torrent: AddTorrent<'_>, people: Vec<SocketAddr>) -> anyhow::Result<Arc<ManagedTorrent>> {
        let peer_opts = Some(PeerConnectionOptions { read_write_timeout: Some(Duration::from_secs(1)), ..Default::default() });
        let options = AddTorrentOptions { only_files: Some(vec![]), initial_peers: Some(people), disable_trackers: true, overwrite: true, peer_opts, ..Default::default() };
        let handle = self.session.add_torrent(torrent, Some(options)).await?.into_handle().unwrap();
        handle.wait_until_initialized().await?;
        Ok(handle)
    }
}

async fn watch(handle: &Arc<ManagedTorrent>, content: &[u8]) -> anyhow::Result<()> {
    let mut all = Vec::new();
    timeout(Duration::from_secs(8), handle.clone().stream(0).await?.read_to_end(&mut all)).await??;
    anyhow::ensure!(all == content, "the contents differ");
    Ok(())
}

/// The video plays, and so does a magnet link, whose list of files has to come first.
#[tokio::test(flavor = "multi_thread")]
async fn who_accepts_encrypted_connections_only() -> anyhow::Result<()> {
    let seeder = seeder().await?;
    for (choose, plain) in [(RC4, Plain::HangUp), (PLAIN, Plain::Cut)] {
        for magnet in [false, true] {
            let calls = Default::default();
            let addr = front(&seeder, plain, Some(choose), &calls).await;
            let viewer = Viewer::new().await?;
            let torrent = if magnet { AddTorrent::from_url(&seeder.magnet) } else { AddTorrent::from_bytes(seeder.torrent.clone()) };
            let handle = timeout(Duration::from_secs(5), viewer.open(torrent, vec![addr])).await??;
            watch(&handle, &seeder.content).await?;
            let people = handle.live().unwrap().stats_snapshot().peer_stats;
            assert_eq!((people.live, people.live_encrypted, people.live_tcp), (1, 1, 0));
            // (The list of files is asked for in a connection of its own. Then it is known how to call.)
            assert_eq!(calls.count(), (1, 1 + usize::from(magnet)));
        }
    }
    Ok(())
}

/// Nobody who accepts plain connections is called in another way, and nobody more than twice at once.
#[tokio::test(flavor = "multi_thread")]
async fn only_who_hangs_up_is_called_again() -> anyhow::Result<()> {
    let seeder = seeder().await?;
    let calls: [Arc<Calls>; 4] = Default::default();
    let people = vec![
        front(&seeder, Plain::Accept, Some(RC4), &calls[0]).await,
        front(&seeder, Plain::HangUp, None, &calls[1]).await,
        front(&seeder, Plain::Cut, None, &calls[2]).await,
        front(&seeder, Plain::Ignore, Some(RC4), &calls[3]).await,
    ];
    let viewer = Viewer::new().await?;
    let handle = viewer.open(AddTorrent::from_bytes(seeder.torrent.clone()), people).await?;
    watch(&handle, &seeder.content).await?;
    tokio::time::sleep(Duration::from_millis(1500)).await;
    assert_eq!(calls.each_ref().map(|c| c.count()), [(1, 0), (1, 1), (1, 1), (1, 0)]);
    let people = handle.live().unwrap().stats_snapshot().peer_stats;
    assert_eq!((people.live, people.live_encrypted, people.connecting), (1, 0, 0));
    Ok(())
}

/// A network that cuts plain connections: after a while the encrypted one comes first. In one where it is the
/// other way round, the plain one works all the same.
#[tokio::test(flavor = "multi_thread")]
async fn a_network_that_cuts_plain_connections() -> anyhow::Result<()> {
    let seeder = seeder().await?;
    let viewer = Viewer::new().await?;
    let mut people = Vec::new();
    for _ in 0..10 {
        people.push(front(&seeder, Plain::Cut, Some(RC4), &Default::default()).await);
    }
    let handle = viewer.open(AddTorrent::from_bytes(seeder.torrent.clone()), people).await?;
    let live = handle.live().unwrap();
    let wait_for = async |all: u32| {
        let began = Instant::now();
        while live.stats_snapshot().peer_stats.live < all {
            assert!(began.elapsed() < Duration::from_secs(5));
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    };
    wait_for(10).await;
    // Known by now: this one is not even tried the other way.
    let calls: [Arc<Calls>; 3] = Default::default();
    live.add_peer_if_not_seen(front(&seeder, Plain::Cut, Some(RC4), &calls[0]).await)?;
    wait_for(11).await;
    // Somebody who hangs up on what is encrypted is reached too, and then the plain one comes first again.
    live.add_peer_if_not_seen(front(&seeder, Plain::Accept, None, &calls[1]).await)?;
    wait_for(12).await;
    live.add_peer_if_not_seen(front(&seeder, Plain::Accept, None, &calls[2]).await)?;
    wait_for(13).await;
    assert_eq!(calls.each_ref().map(|c| c.count()), [(0, 1), (1, 1), (1, 0)]);
    Ok(())
}

/// A network in which nothing ever comes after the usual first words.
#[tokio::test(flavor = "multi_thread")]
async fn a_network_that_swallows_plain_connections() -> anyhow::Result<()> {
    let seeder = seeder().await?;
    let calls = Default::default();
    let mut people = Vec::new();
    for _ in 0..22 {
        people.push(front(&seeder, Plain::Ignore, Some(RC4), &calls).await);
    }
    let handle = Viewer::new().await?;
    let handle = handle.open(AddTorrent::from_bytes(seeder.torrent.clone()), people).await?;
    watch(&handle, &seeder.content).await?;
    assert_eq!(calls.count(), (22, 3));
    Ok(())
}
