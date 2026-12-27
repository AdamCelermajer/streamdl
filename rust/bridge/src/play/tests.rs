use std::ffi::CString;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use super::http::Film;
use super::{streamdl_film, streamdl_is_playlist, streamdl_open, streamdl_stop, Bytes, Info};

const LEN: usize = 40_000_000;

fn byte(at: usize) -> u8 {
    (at * 7 + (at >> 8) * 3 + (at >> 16)) as u8
}

struct Request {
    path: String,
    /// All of it, in small letters.
    head: String,
    connection: usize,
}

/// A server on this computer: the first part of the path says how it behaves.
struct Server {
    url: String,
    seen: Arc<Mutex<Vec<Request>>>,
}

impl Server {
    fn new() -> Server {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let seen: Arc<Mutex<Vec<Request>>> = Arc::default();
        let (known, busy) = (seen.clone(), Arc::new(AtomicUsize::new(0)));
        std::thread::spawn(move || {
            for (n, socket) in listener.incoming().flatten().enumerate() {
                let (known, busy) = (known.clone(), busy.clone());
                std::thread::spawn(move || while answer(&socket, n, &known, &busy).is_some() {});
            }
        });
        Server { url, seen }
    }

    fn film(&self, path: &str, headers: &str) -> Arc<Film> {
        Film::new(&format!("{}{path}", self.url), headers).unwrap()
    }

    fn asked(&self, path: &str) -> usize {
        self.seen.lock().unwrap().iter().filter(|r| r.path == path).count()
    }
}

fn answer(socket: &TcpStream, connection: usize, seen: &Mutex<Vec<Request>>, busy: &AtomicUsize) -> Option<()> {
    let mut head = String::new();
    let mut lines = BufReader::new(socket);
    while !head.ends_with("\r\n\r\n") {
        if lines.read_line(&mut head).ok()? == 0 {
            return None;
        }
    }
    let path = head.split(' ').nth(1)?.to_string();
    let head = head.to_ascii_lowercase();
    let range = head.lines().find_map(|l| l.strip_prefix("range: bytes=")).and_then(|r| r.split_once('-')).unwrap();
    let (from, end) = match range {
        ("", last) => (LEN - last.parse::<usize>().ok()?, LEN),
        (from, to) => (from.parse().ok()?, (to.parse::<usize>().ok()? + 1).min(LEN)),
    };
    let is_index = head.contains("range: bytes=-");
    let nth = {
        let mut seen = seen.lock().unwrap();
        seen.push(Request { path: path.clone(), head, connection });
        seen.iter().filter(|r| r.path == path).count()
    };
    let write = |bytes: &[u8]| (&*socket).write_all(bytes).ok();
    let say = |text: String| write(text.as_bytes());
    let what = path.split('/').nth(1)?;
    match what {
        "list" => return say("HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\n#EXTM3U\n".into()),
        "silent" => std::thread::sleep(Duration::from_secs(60)),
        "radio" => {
            say("ICY 200 OK\r\nicy-name: Station\r\n\r\n".into())?;
            return write(&[0xff; 5000]).and(None);
        }
        "packed" => return say("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 3\r\n\r\n\x1f\x08\0".into()),
        "around" => return say(format!("HTTP/1.1 302 Found\r\nLocation: {path}\r\nContent-Length: 0\r\n\r\n")),
        // To another server, or to an address here that is good for two requests.
        "away" => return say(format!("HTTP/1.1 302 Found\r\nLocation: http://{}\r\nContent-Length: 0\r\n\r\n", path.strip_prefix("/away/")?)),
        "link" => return say(format!("HTTP/1.1 302 Found\r\nLocation: /short/{nth}\r\nContent-Length: 0\r\n\r\n")),
        "short" if nth > 2 => return say("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".into()),
        _ => {}
    }
    let (from, end) = if what == "whole" || what == "allindex" && is_index { (0, LEN) } else { (from, end) };
    let total = if what == "endless" { "*".to_string() } else { LEN.to_string() };
    let others = busy.fetch_add(1, SeqCst);
    let sent = (|| {
        if what == "single" && others > 0 {
            return say("HTTP/1.1 429 Too Many Requests\r\nContent-Length: 0\r\n\r\n".into());
        }
        let status = if what == "whole" { "200 OK".into() } else { format!("206 Partial Content\r\nContent-Range: bytes {from}-{}/{total}", end - 1) };
        let more = if what == "close" { "Connection: close\r\n" } else { "" };
        say(format!("HTTP/1.1 {status}\r\nContent-Type: video/x-matroska\r\n{more}Content-Length: {}\r\n\r\n", end - from))?;
        for (i, at) in (from..end).step_by(50_000).enumerate() {
            if what == "cut" && i == 20 {
                socket.shutdown(std::net::Shutdown::Both).ok();
                return None;
            }
            let part: Vec<u8> = (at..end.min(at + 50_000)).map(byte).collect();
            write(&part)?;
        }
        Some(())
    })();
    busy.fetch_sub(1, SeqCst);
    if what == "close" {
        socket.shutdown(std::net::Shutdown::Both).ok();
        return None;
    }
    sent
}

/// Reads `n` bytes from `at` on and compares them.
fn check(film: &Film, at: usize, n: usize) {
    assert!(film.seek(at as u64));
    let mut buffer = vec![0; 130_000];
    let mut read = 0;
    while read < n {
        let k = film.read(&mut buffer);
        assert!(k > 0, "{k} at {}", at + read);
        assert!(buffer[..k as usize].iter().enumerate().all(|(i, b)| *b == byte(at + read + i)), "wrong bytes near {}", at + read);
        read += k as usize;
    }
}

#[test]
fn all_of_it_and_jumps() {
    let server = Server::new();
    let film = server.film("/film", "");
    assert!(film.is_film());
    assert_eq!(film.len(), Some(LEN as u64));
    check(&film, 0, LEN);
    assert_eq!(film.read(&mut [0; 10]), 0);
    for at in [30_000_000, 5_000_000, 5_900_000, 4_500_000, LEN - 10, 0, 12_345_678] {
        check(&film, at, 3_000_000.min(LEN - at));
    }
    // (Whatever is asked for: over few connections. Each jump may cost one.)
    let seen = server.seen.lock().unwrap();
    let connections = seen.iter().map(|r| r.connection).collect::<std::collections::HashSet<_>>().len();
    assert!(connections <= 8, "{connections} connections for {} requests", seen.len());
}

#[test]
fn the_index_comes_with_the_start() {
    let server = Server::new();
    let film = server.film("/film.mkv", "");
    assert!(film.is_film());
    check(&film, 0, 1000);
    check(&film, LEN - 400_000, 400_000);
    check(&film, 1000, 2_000_000);
    let seen = server.seen.lock().unwrap();
    assert_eq!(seen.iter().filter(|r| r.head.contains("range: bytes=-524288")).count(), 1);
    assert!(!seen.iter().any(|r| r.head.contains(&format!("range: bytes={}", LEN - 400_000))));
}

/// The player reads as far as the end of the first whole picture, then the index, and begins again at the start.
#[test]
fn the_start_is_not_loaded_twice() {
    let server = Server::new();
    let film = server.film("/film.mkv", "");
    assert!(film.is_film());
    check(&film, 0, 6_000_000);
    check(&film, LEN - 400_000, 400_000);
    check(&film, 3405, 6_000_000);
    let start = |r: &Request| r.head.lines().filter_map(|l| l.strip_prefix("range: bytes=")?.split_once('-')?.0.parse::<usize>().ok()).any(|from| from < 1_000_000);
    assert_eq!(server.seen.lock().unwrap().iter().filter(|r| start(r)).count(), 1);
    // Later as little stays behind as ever.
    check(&film, 6_003_405, 24_000_000);
    assert!(film.kept() < 12_000_000, "{}", film.kept());
}

#[test]
fn secrets_stay_with_their_server() {
    let (home, other) = (Server::new(), Server::new());
    let headers = "Authorization: Basic abc\nX-Key: abc\nUser-Agent: me\nReferer: http://here/\n";
    let film = home.film(&format!("/away/{}/film.mkv", other.url.strip_prefix("http://").unwrap()), headers);
    assert!(film.is_film());
    check(&film, 0, 2_000_000);
    check(&film, 20_000_000, 9_000_000);
    let near = home.film("/film.mkv", headers);
    assert!(near.is_film());
    check(&near, 9_000_000, 9_000_000);
    let secret = |r: &Request| r.head.contains("abc");
    let (home, other) = (home.seen.lock().unwrap(), other.seen.lock().unwrap());
    assert!(home.iter().all(secret));
    assert!(other.len() > 3 && !other.iter().any(secret));
    assert!(other.iter().all(|r| r.head.contains("user-agent: me") && r.head.contains("referer: http://here/")));
    // The link is asked where it leads to for the start and for the index, and never again.
    assert!(home.iter().filter(|r| r.path.starts_with("/away")).count() <= 2);
}

#[test]
fn a_playlist_is_not_for_this() {
    let film = Server::new().film("/list", "");
    assert!(!film.is_film());
    assert!(film.is_playlist());
}

/// mpv has other ways with them. (A part of an unknown length was taken for all of the film: it ended after 1 MB.)
#[test]
fn unusual_servers_are_left_to_mpv() {
    let server = Server::new();
    for path in ["/endless", "/radio", "/packed", "/around"] {
        let film = server.film(path, "");
        assert!(!film.is_film() && film.is_playlist(), "{path}");
    }
}

/// Asked for the end of the film it sends all of it: that is not kept in memory.
#[test]
fn a_server_that_sends_all_for_the_index() {
    let film = Server::new().film("/allindex/film.mkv", "");
    assert!(film.is_film());
    std::thread::sleep(Duration::from_millis(500));
    assert!(film.kept() < 3_000_000, "{}", film.kept());
    check(&film, 0, 9_000_000);
    check(&film, LEN - 400_000, 400_000);
}

#[test]
fn nobody_there() {
    let film = Film::new("http://127.0.0.1:1/film", "").unwrap();
    assert!(!film.is_film() && !film.is_playlist());
    assert!(Film::new("file:///etc/hosts", "").is_none());
}

#[test]
fn a_server_that_sends_all_or_nothing() {
    let film = Server::new().film("/whole", "");
    assert!(film.is_film());
    assert!(!film.jumps() && !film.seek(5_000_000));
    assert_eq!(film.len(), Some(LEN as u64));
    check(&film, 0, LEN);
    assert_eq!(film.read(&mut [0; 10]), 0);
}

#[test]
fn connections_that_break() {
    let film = Server::new().film("/cut", "");
    assert!(film.is_film());
    check(&film, 0, 8_000_000);
    check(&film, 20_000_000, 8_000_000);
}

#[test]
fn a_server_that_ends_each_connection() {
    let server = Server::new();
    let film = server.film("/close", "");
    assert!(film.is_film());
    check(&film, 0, 30_000_000);
    check(&film, 5_000_000, 30_000_000);
    assert!(server.asked("/close") <= 5, "{}", server.asked("/close"));
}

#[test]
fn an_address_that_runs_out() {
    let server = Server::new();
    let film = server.film("/link", "");
    assert!(film.is_film());
    check(&film, 0, 1_000_000);
    check(&film, 20_000_000, 8_000_000);
    check(&film, 3_000_000, 8_000_000);
    assert!(server.asked("/link") > 1);
}

#[test]
fn one_connection_at_a_time() {
    let film = Server::new().film("/single/film.mkv", "");
    assert!(film.is_film());
    check(&film, 0, 20_000_000);
    check(&film, 30_000_000, 8_000_000);
}

#[test]
fn it_can_be_closed_while_it_waits() {
    let film = Server::new().film("/silent", "");
    let begun = Instant::now();
    let other = film.clone();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(200));
        other.cancel();
    });
    assert!(!film.is_film());
    assert_eq!(film.read(&mut [0; 10]), -1);
    assert!(begun.elapsed() < Duration::from_secs(5));
}

/// As mpv does it. What it cancels after it has closed it does no harm.
#[test]
fn it_is_closed_and_then_cancelled() {
    let server = Server::new();
    let url = CString::new(format!("{}/film", server.url)).unwrap();
    let id = unsafe { streamdl_film(url.as_ptr(), std::ptr::null()) };
    let address = CString::new(format!("streamdl://{id}")).unwrap();
    let mut info = std::mem::MaybeUninit::<Info>::uninit();
    assert_eq!(unsafe { streamdl_open(std::ptr::null_mut(), address.as_ptr(), info.as_mut_ptr()) }, 0);
    let info = unsafe { info.assume_init() };
    assert_eq!((info.size)(info.cookie), LEN as i64);
    assert_eq!(info.seek.unwrap()(info.cookie, 1000), 1000);
    let mut buffer = [0; 100];
    let n = (info.read)(info.cookie, buffer.as_mut_ptr(), 100);
    assert!(n > 0 && buffer[..n as usize].iter().enumerate().all(|(i, b)| *b == byte(1000 + i)));
    (info.close)(info.cookie);
    (info.cancel)(info.cookie);
    assert_eq!((info.read)(info.cookie, buffer.as_mut_ptr(), 100), -1);
    assert!(!streamdl_is_playlist(id));
    streamdl_stop(id);
}
