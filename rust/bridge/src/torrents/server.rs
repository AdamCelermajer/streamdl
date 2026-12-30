//! The address the player opens: a small HTTP server on this device only (127.0.0.1). The path
//! has a secret, so that no other app can read along. One request per connection; ranges are
//! answered, which is how a player jumps.

use std::io::SeekFrom;
use std::sync::atomic::Ordering::SeqCst;
use std::sync::Arc;
use std::time::Duration;

use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::tcp::{ReadHalf, WriteHalf};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::Notify;

use super::watch::{unless_silent, Watch};
use super::Torrents;
use crate::ctx::runtime;

const MAX_HEAD: usize = 16 * 1024;
const BUFFER: usize = 128 * 1024;
const MAX_CONNECTIONS: usize = 200;
/// After nobody had sent anything for long: how long the next request waits for bytes.
pub(super) const SILENT_WAIT: Duration = Duration::from_secs(10);

pub(super) struct Address {
    port: u16,
    secret: String,
    /// The server opens its port once more.
    again: Arc<Notify>,
}

impl Address {
    pub fn url(&self, watch: u64, name: &str) -> String {
        format!("http://127.0.0.1:{}/{}/{watch}/{name}", self.port, self.secret)
    }

    /// Whether a player would get an answer.
    pub async fn is_there(&self) -> bool {
        let connect = TcpStream::connect(("127.0.0.1", self.port));
        matches!(tokio::time::timeout(Duration::from_secs(1), connect).await, Ok(Ok(_)))
    }

    /// The system has closed the port (`Torrents::wake_up`): it is opened again, the same one, as players have
    /// the address. False, as it was gone.
    pub async fn open_again(&self) -> bool {
        self.again.notify_one();
        for _ in 0..20 {
            tokio::time::sleep(Duration::from_millis(20)).await;
            if self.is_there().await {
                break;
            }
        }
        false
    }

    /// The watch an address of this server belongs to.
    pub fn watch_in(&self, url: &str) -> Option<u64> {
        self.watch_at(url.strip_prefix(&format!("http://127.0.0.1:{}", self.port))?)
    }

    fn watch_at(&self, path: &str) -> Option<u64> {
        let rest = path.strip_prefix('/')?.strip_prefix(self.secret.as_str())?.strip_prefix('/')?;
        rest.split('/').next()?.parse().ok()
    }
}

pub(super) async fn start(torrents: Arc<Torrents>) -> std::io::Result<Address> {
    use ring::rand::SecureRandom;
    let mut secret = [0u8; 16];
    ring::rand::SystemRandom::new().fill(&mut secret).map_err(|_| std::io::Error::other("no random numbers"))?;
    let listener = TcpListener::bind("127.0.0.1:0").await?;
    let port = listener.local_addr()?.port();
    let address = Address { port, secret: hex::encode(secret), again: Arc::default() };
    let again = address.again.clone();
    // (Weak: the server must not keep the engine alive.)
    let weak = Arc::downgrade(&torrents);
    let places = Arc::new(tokio::sync::Semaphore::new(MAX_CONNECTIONS));
    runtime().spawn(async move {
        let mut listener = Some(listener);
        let mut failures = 0;
        loop {
            let (accepted, gone) = match &listener {
                Some(l) => tokio::select! {
                    r = l.accept() => (r.ok(), false),
                    _ = again.notified() => (None, true),
                },
                None => (None, true),
            };
            let Some((sock, _)) = accepted else {
                failures += 1;
                if gone || failures > 1 {
                    drop(listener.take());
                    listener = TcpListener::bind(("127.0.0.1", port)).await.ok();
                }
                if !gone || listener.is_none() {
                    tokio::time::sleep(Duration::from_millis(200)).await;
                }
                continue;
            };
            failures = 0;
            let Some(torrents) = weak.upgrade() else { return };
            // (Another app on this device can connect too, and say nothing.)
            let Ok(place) = places.clone().try_acquire_owned() else { continue };
            runtime().spawn(async move {
                let _place = place;
                let _ = torrents.answer(sock).await;
            });
        }
    });
    Ok(address)
}

struct Request {
    head_only: bool,
    path: String,
    range: Option<String>,
}

async fn read_request(sock: &mut TcpStream) -> std::io::Result<Option<Request>> {
    let mut buf = Vec::new();
    while !buf.windows(4).any(|w| w == b"\r\n\r\n") {
        if buf.len() > MAX_HEAD || sock.read_buf(&mut buf).await? == 0 {
            return Ok(None);
        }
    }
    let text = String::from_utf8_lossy(&buf);
    let mut lines = text.split("\r\n");
    let mut first = lines.next().unwrap_or_default().split(' ');
    let (method, path) = (first.next().unwrap_or_default(), first.next().unwrap_or_default());
    if method != "GET" && method != "HEAD" {
        return Ok(None);
    }
    let range = lines.filter_map(|l| l.split_once(':')).find(|(k, _)| k.eq_ignore_ascii_case("range")).map(|(_, v)| v.trim().to_string());
    Ok(Some(Request { head_only: method == "HEAD", path: path.to_string(), range }))
}

/// The bytes a `Range` header asks for: (first, end). Err: the file has no such bytes. None:
/// everything (no range, or one this server does not know).
fn parse_range(range: &str, len: u64) -> Result<Option<(u64, u64)>, ()> {
    let Some((from, to)) = range.strip_prefix("bytes=").and_then(|r| r.split_once('-')) else { return Ok(None) };
    let (from, to) = (from.trim(), to.trim());
    let range = match (from.parse::<u64>(), to.parse::<u64>()) {
        (Ok(a), Ok(b)) if a <= b => (a, b.saturating_add(1).min(len)),
        (Ok(a), Err(_)) if to.is_empty() => (a, len),
        (Err(_), Ok(last)) if from.is_empty() => (len.saturating_sub(last), len),
        _ => return Ok(None),
    };
    if range.0 < range.1 { Ok(Some(range)) } else { Err(()) }
}

async fn refuse(out: &mut WriteHalf<'_>, status: &str, more: &str) -> std::io::Result<()> {
    out.write_all(format!("HTTP/1.1 {status}\r\n{more}Content-Length: 0\r\nConnection: close\r\n\r\n").as_bytes()).await?;
    out.shutdown().await
}

/// Returns when the player has closed its side. (It sends nothing after its request.)
async fn closed(input: &mut ReadHalf<'_>) {
    let mut rest = [0u8; 256];
    while matches!(input.read(&mut rest).await, Ok(n) if n > 0) {}
}

pub(super) struct Counted<'a>(&'a Watch);

impl<'a> Counted<'a> {
    pub fn new(w: &'a Watch) -> Counted<'a> {
        w.open.fetch_add(1, SeqCst);
        w.touch();
        Counted(w)
    }
}

impl Drop for Counted<'_> {
    fn drop(&mut self) {
        self.0.open.fetch_sub(1, SeqCst);
    }
}

impl Torrents {
    async fn answer(self: Arc<Self>, mut sock: TcpStream) -> std::io::Result<()> {
        sock.set_nodelay(true)?;
        let Ok(request) = tokio::time::timeout(Duration::from_secs(10), read_request(&mut sock)).await else { return Ok(()) };
        let request = request?;
        let (mut input, mut out) = sock.split();
        let Some(request) = request else { return refuse(&mut out, "400 Bad Request", "").await };
        let id = self.server.get().and_then(|s| s.watch_at(&request.path));
        let Some(watch) = id.and_then(|id| self.watch_of(id)) else { return refuse(&mut out, "404 Not Found", "").await };
        let _counted = Counted::new(&watch);
        let mut ended = watch.ended.subscribe();
        tokio::select! {
            _ = ended.wait_for(|e| *e) => Ok(()),
            _ = watch.anew.notified() => Ok(()),
            r = self.send(&watch, &request, &mut input, &mut out) => r,
        }
    }

    async fn send(&self, w: &Watch, request: &Request, input: &mut ReadHalf<'_>, out: &mut WriteHalf<'_>) -> std::io::Result<()> {
        let range = match parse_range(request.range.as_deref().unwrap_or_default(), w.len) {
            Ok(range) => range,
            Err(()) => return refuse(out, "416 Range Not Satisfiable", &format!("Content-Range: bytes */{}\r\n", w.len)).await,
        };
        let (from, end) = range.unwrap_or((0, w.len));
        let mut head = format!(
            "HTTP/1.1 {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n",
            if range.is_some() { "206 Partial Content" } else { "200 OK" },
            w.mime,
            end - from,
        );
        if range.is_some() {
            head.push_str(&format!("Content-Range: bytes {from}-{}/{}\r\n", end - 1, w.len));
        }
        head.push_str("\r\n");
        if request.head_only {
            return out.write_all(head.as_bytes()).await;
        }

        // (Now, not with the first byte: after a jump nothing of the old place counts.)
        w.reads_from(from);
        // The answer begins with the first bytes: until then "nobody sends" can still be said.
        let wait = if w.silent.load(SeqCst) { SILENT_WAIT.min(self.rules.silence) } else { self.rules.silence };
        let Some(ready) = (tokio::select! {
            _ = closed(input) => return Ok(()),
            r = self.torrent_of(w, wait) => r,
        }) else {
            w.silent.store(true, SeqCst);
            return refuse(out, "503 Service Unavailable", "").await;
        };
        let mut video = ready.handle.clone().stream_from(w.file, from).await.map_err(std::io::Error::other)?;
        if video.position() != from {
            video.seek(SeekFrom::Start(from)).await?;
        }
        w.started();
        let mut buf = vec![0u8; BUFFER];
        let mut left = end - from;
        let mut head = Some(head);
        while left > 0 {
            let part = left.min(BUFFER as u64) as usize;
            let wait = if head.is_some() { wait } else { self.rules.silence };
            let read = tokio::select! {
                _ = closed(input) => return Ok(()),
                r = unless_silent(&ready, wait, w.file, end - left, video.read(&mut buf[..part])) => r,
            };
            let n = match read {
                Some(n) => n?,
                None => {
                    w.silent.store(true, SeqCst);
                    // In the middle of the answer only the connection can be ended: the player
                    // asks again from where it was.
                    return if head.is_some() { refuse(out, "503 Service Unavailable", "").await } else { Ok(()) };
                }
            };
            if n == 0 {
                break;
            }
            w.silent.store(false, SeqCst);
            // A paused player stops reading. After a while the connection ends, and the torrent
            // can be closed (`Watch::rest_if_idle`).
            let write = async {
                if let Some(head) = head.take() {
                    out.write_all(head.as_bytes()).await?;
                }
                out.write_all(&buf[..n]).await
            };
            match tokio::time::timeout(self.rules.idle_player, write).await {
                Ok(done) => done?,
                Err(_) => return Ok(()),
            }
            w.touch();
            left -= n as u64;
            w.read_to.store(end - left, SeqCst);
        }
        out.shutdown().await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ranges() {
        assert_eq!(parse_range("", 100), Ok(None));
        assert_eq!(parse_range("bytes=0-", 100), Ok(Some((0, 100))));
        assert_eq!(parse_range("bytes=10-19", 100), Ok(Some((10, 20))));
        assert_eq!(parse_range("bytes=10-1000", 100), Ok(Some((10, 100))));
        assert_eq!(parse_range("bytes=-5", 100), Ok(Some((95, 100))));
        assert_eq!(parse_range("bytes=-500", 100), Ok(Some((0, 100))));
        assert_eq!(parse_range("bytes=100-", 100), Err(()));
        assert_eq!(parse_range("bytes=-0", 100), Err(()));
        assert_eq!(parse_range("bytes=9-3", 100), Ok(None));
        assert_eq!(parse_range("lines=1-2", 100), Ok(None));
        // Several ranges: the whole file is a right answer too.
        assert_eq!(parse_range("bytes=0-1,5-6", 100), Ok(None));
    }

    #[test]
    fn addresses() {
        let a = Address { port: 7, secret: "abc".into(), again: Arc::default() };
        assert_eq!(a.watch_in(&a.url(12, "video.mkv")), Some(12));
        assert_eq!(a.watch_in("http://127.0.0.1:7/abd/12/video.mkv"), None);
        assert_eq!(a.watch_in("http://127.0.0.1:8/abc/12/video.mkv"), None);
        assert_eq!(a.watch_in("https://cdn.example/abc/12/video.mkv"), None);
        assert_eq!(a.watch_at("/abc"), None);
    }
}
