//! How long the list of files takes, when all who are asked for it send it over one line.
//! list <people> <pieces of the video> <Mbit/s of the line> <round trip ms>
use std::{net::SocketAddr, sync::{Arc, Mutex}, time::{Duration, Instant}};

use librqbit::{AddTorrent, AddTorrentOptions, Session, SessionOptions};
use sha1w::{ISha1, Sha1};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

struct Line { free: Mutex<Instant>, bytes_per_sec: f64, sent: std::sync::atomic::AtomicUsize }
impl Line {
    async fn send(&self, bytes: usize) {
        self.sent.fetch_add(bytes, std::sync::atomic::Ordering::Relaxed);
        let until = { let mut f = self.free.lock().unwrap(); *f = (*f).max(Instant::now()) + Duration::from_secs_f64(bytes as f64 / self.bytes_per_sec); *f };
        tokio::time::sleep_until(until.into()).await;
    }
}

fn message(kind: u8, body: &[u8]) -> Vec<u8> {
    [&(body.len() as u32 + 2).to_be_bytes()[..], &[20, kind], body].concat()
}

async fn person(mut sock: tokio::net::TcpStream, id: u8, hash: [u8; 20], info: Arc<Vec<u8>>, line: Arc<Line>, trip: Duration) -> std::io::Result<()> {
    sock.set_nodelay(true)?;
    let mut hs = [0u8; 68];
    sock.read_exact(&mut hs).await?;
    tokio::time::sleep(trip).await;
    let hello = format!("d1:md11:ut_metadatai1ee13:metadata_sizei{}ee", info.len());
    sock.write_all(&[&b"\x13BitTorrent protocol"[..], &[0, 0, 0, 0, 0, 0x10, 0, 0], &hash, b"-SW0001-", &[b'a' + id % 26; 11], &[id], &message(0, hello.as_bytes())].concat()).await?;
    let mut theirs = 0u8;
    loop {
        let len = sock.read_u32().await? as usize;
        let mut msg = vec![0u8; len];
        sock.read_exact(&mut msg).await?;
        if len < 3 || msg[0] != 20 { continue; }
        let text = String::from_utf8_lossy(&msg[2..]).into_owned();
        let after = |key: &str| text.split_once(key).and_then(|(_, r)| r.split_once('e')?.0.parse::<usize>().ok());
        if msg[1] == 0 { theirs = after("ut_metadatai").unwrap_or(0) as u8; continue; }
        let Some(n) = after("piecei") else { continue };
        if n == 0 { tokio::time::sleep(trip).await; }
        let data = &info[n * 16384..((n + 1) * 16384).min(info.len())];
        let head = format!("d8:msg_typei1e5:piecei{n}e10:total_sizei{}ee", info.len());
        line.send(data.len()).await;
        sock.write_all(&message(theirs, &[head.as_bytes(), data].concat())).await?;
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let a: Vec<f64> = std::env::args().skip(1).map(|n| n.parse().unwrap()).collect();
    let (count, pieces, line, trip) = (a[0] as usize, a[1] as usize, a[2], Duration::from_millis(a[3] as u64));
    let mut info = format!("d6:lengthi{}e4:name9:video.mkv12:piece lengthi1048576e6:pieces{}:", pieces << 20, pieces * 20).into_bytes();
    info.extend((0..pieces * 20).map(|i| (i * 7 % 251) as u8));
    info.push(b'e');
    let mut h = Sha1::new();
    h.update(&info);
    let (hash, info) = (h.finish(), Arc::new(info));
    let line = Arc::new(Line { free: Mutex::new(Instant::now()), bytes_per_sec: line * 125_000., sent: Default::default() });
    let mut peers: Vec<SocketAddr> = vec![];
    for i in 0..count {
        let l = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
        peers.push(l.local_addr()?);
        let (info, line) = (info.clone(), line.clone());
        tokio::spawn(async move { while let Ok((s, _)) = l.accept().await { tokio::spawn(person(s, i as u8, hash, info.clone(), line.clone(), trip)); } });
    }
    let dir = tempfile::tempdir()?;
    let session = Session::new_with_opts(dir.path().into(), SessionOptions { dht: None, disable_trackers: true, ..Default::default() }).await?;
    let link = format!("magnet:?xt=urn:btih:{}", hash.iter().map(|b| format!("{b:02x}")).collect::<String>());
    let options = AddTorrentOptions { initial_peers: Some(peers), list_only: true, ..Default::default() };
    let at = Instant::now();
    let r = tokio::time::timeout(Duration::from_secs(40), session.add_torrent(AddTorrent::from_url(link), Some(options))).await;
    println!("{count} people, list of {} KB: {:.2} s{}, {} KB over the line", info.len() / 1024, at.elapsed().as_secs_f64(), if matches!(r, Ok(Ok(_))) { "" } else { " FAILED" }, line.sent.load(std::sync::atomic::Ordering::Relaxed) / 1024);
    std::process::exit(0)
}
