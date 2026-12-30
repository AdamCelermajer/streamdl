use std::ffi::CString;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use super::http::{Answer, Film, Problem, Read, Room, Share, MKV};
use super::{streamdl_failed, streamdl_film, streamdl_is_playlist, streamdl_open, streamdl_stop, Bytes, Info};

const LEN: usize = 40_000_000;
/// Of a film with "big" in its path.
const BIG: usize = 200_000_000;
/// And with "little".
const LITTLE: usize = 1_500_000;

fn byte(at: usize) -> u8 {
    (at * 7 + (at >> 8) * 3 + (at >> 16)) as u8
}

static MOVES: Mutex<String> = Mutex::new(String::new());
/// The same for "movesto".
static MOVES_TO: Mutex<String> = Mutex::new(String::new());
/// Where "/leads" leads, and the server that answers nothing any more.
static LEADS_TO: Mutex<String> = Mutex::new(String::new());
static HUSHED: Mutex<String> = Mutex::new(String::new());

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
    /// It breaks off what it sends, and answers nothing.
    away: Arc<AtomicBool>,
    /// It breaks off what it sends, and refuses everything.
    expired: Arc<AtomicBool>,
    /// What it sends now is shorter.
    shorter: Arc<AtomicBool>,
}

impl Server {
    fn new() -> Server {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let seen: Arc<Mutex<Vec<Request>>> = Arc::default();
        let (known, busy, away) = (seen.clone(), Arc::new(AtomicUsize::new(0)), Arc::<AtomicBool>::default());
        let (gone, expired) = (away.clone(), Arc::<AtomicBool>::default());
        let refuses = expired.clone();
        let shorter = Arc::<AtomicBool>::default();
        let shrinks = shorter.clone();
        std::thread::spawn(move || {
            for (n, socket) in listener.incoming().flatten().enumerate() {
                let (known, busy, gone, refuses, shrinks) = (known.clone(), busy.clone(), gone.clone(), refuses.clone(), shrinks.clone());
                std::thread::spawn(move || {
                    while answer(&socket, n, &known, &busy, &gone, &refuses, &shrinks).is_some() {}
                    socket.shutdown(std::net::Shutdown::Both).ok();
                });
            }
        });
        Server { url, seen, away, expired, shorter }
    }

    fn film(&self, path: &str, headers: &str) -> Arc<Film> {
        Film::new(&format!("{}{path}", self.url), headers, Room::SMALL).unwrap()
    }

    /// With a reserve of `ahead` MB, and `behind`.
    fn large(&self, path: &str, ahead: u64, behind: u64) -> Arc<Film> {
        let film = Film::new(&format!("{}{path}", self.url), "", large(ahead, behind)).unwrap();
        assert_eq!(film.answer(Instant::now() + Duration::from_secs(10)).0, Answer::Film);
        film
    }

    /// How many requests there were, and how many connections.
    fn count(&self) -> (usize, usize) {
        let seen = self.seen.lock().unwrap();
        (seen.len(), seen.iter().map(|r| r.connection).collect::<std::collections::HashSet<_>>().len())
    }

    fn asked(&self, path: &str) -> usize {
        self.seen.lock().unwrap().iter().filter(|r| r.path == path).count()
    }

    /// How often it was asked for the index: as the last part of the film, and by its place.
    fn asked_index(&self) -> (usize, usize) {
        let seen = self.seen.lock().unwrap();
        let asked = |range: String| seen.iter().filter(|r| r.head.contains(&format!("range: bytes={range}\r\n"))).count();
        (asked("-524288".into()), asked(format!("{}-{}", LEN - 524_288, LEN - 1)))
    }
}

fn large(ahead: u64, behind: u64) -> Room {
    Room { ahead: ahead << 20, behind: behind << 20, trial: Duration::from_millis(800) }
}

fn answer(socket: &TcpStream, connection: usize, seen: &Mutex<Vec<Request>>, busy: &AtomicUsize, away: &AtomicBool, expired: &AtomicBool, shorter: &AtomicBool) -> Option<()> {
    let mut head = String::new();
    let mut lines = BufReader::new(socket);
    while !head.ends_with("\r\n\r\n") {
        if lines.read_line(&mut head).ok()? == 0 {
            return None;
        }
    }
    if away.load(SeqCst) {
        return None;
    }
    let path = head.split(' ').nth(1)?.to_string();
    let len = if path.contains("big") && !shorter.load(SeqCst) { BIG } else if path.contains("little") { LITTLE } else { LEN };
    let head = head.to_ascii_lowercase();
    let range = head.lines().find_map(|l| l.strip_prefix("range: bytes=")).and_then(|r| r.split_once('-')).unwrap();
    let (from, end) = match range {
        ("", last) => (len - last.parse::<usize>().ok()?, len),
        (from, to) => (from.parse().ok()?, (to.parse::<usize>().ok()? + 1).min(len)),
    };
    let is_index = head.contains("range: bytes=-");
    let hushed = HUSHED.lock().unwrap().strip_prefix("http://").is_some_and(|host| head.contains(&format!("host: {host}\r\n")));
    let (nth, stuck) = {
        let mut seen = seen.lock().unwrap();
        let stuck = path.contains("stuck") && seen.iter().any(|r| r.connection == connection && r.head.contains("range: bytes=-"));
        seen.push(Request { path: path.clone(), head, connection });
        (seen.iter().filter(|r| r.path == path).count(), stuck)
    };
    let write = |bytes: &[u8]| (&*socket).write_all(bytes).ok();
    let say = |text: String| write(text.as_bytes());
    let what = path.split('/').nth(1)?;
    if expired.load(SeqCst) {
        return say("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".into());
    }
    if hushed {
        std::thread::sleep(Duration::from_secs(60));
    }
    match what {
        // Each answer takes its time: the next piece is asked for long before the one before it is there.
        "far" => std::thread::sleep(Duration::from_millis(300)),
        "lateindex" if is_index => std::thread::sleep(Duration::from_secs(4)),
        "latejump" if from > 0 => std::thread::sleep(Duration::from_secs(4)),
        "list" => return say("HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\n#EXTM3U\n".into()),
        "silent" => std::thread::sleep(Duration::from_secs(60)),
        "strictindex" if is_index => return say("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\n\r\n".into()),
        "radio" => {
            say("ICY 200 OK\r\nicy-name: Station\r\n\r\n".into())?;
            return write(&[0xff; 5000]).and(None);
        }
        "packed" => return say("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 3\r\n\r\n\x1f\x08\0".into()),
        "gone" => return say("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".into()),
        "around" => return say(format!("HTTP/1.1 302 Found\r\nLocation: {path}\r\nContent-Length: 0\r\n\r\n")),
        // To another server, or to an address here that is good for two requests.
        "away" => return say(format!("HTTP/1.1 302 Found\r\nLocation: http://{}\r\nContent-Length: 0\r\n\r\n", path.strip_prefix("/away/")?)),
        // The same, but there the address does not say that it is an mkv.
        "nameless" => return say(format!("HTTP/1.1 302 Found\r\nLocation: http://{}\r\nContent-Length: 0\r\n\r\n", path.strip_prefix("/nameless/")?.strip_suffix("/film.mkv")?)),
        // To the server that is named there now.
        "moves" => return say(format!("HTTP/1.1 302 Found\r\nLocation: {}/film/big\r\nContent-Length: 0\r\n\r\n", MOVES.lock().unwrap())),
        "movesto" => return say(format!("HTTP/1.1 302 Found\r\nLocation: {}/film/big\r\nContent-Length: 0\r\n\r\n", MOVES_TO.lock().unwrap())),
        "leads" => return say(format!("HTTP/1.1 302 Found\r\nLocation: {}/film/big.mkv\r\nContent-Length: 0\r\n\r\n", LEADS_TO.lock().unwrap())),
        "link" => return say(format!("HTTP/1.1 302 Found\r\nLocation: /short/{nth}\r\nContent-Length: 0\r\n\r\n")),
        "short" if nth > 2 => return say("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".into()),
        _ => {}
    }
    let plain = what == "whole" || (what == "plainindex" || what == "narrowindex") && is_index;
    let (from, end) = if plain || what == "liar" || what == "allindex" && is_index { (0, len) } else { (from, end) };
    let total = if what == "endless" { "*".to_string() } else { len.to_string() };
    static LINE: OnceLock<Mutex<Instant>> = OnceLock::new();
    let (line, own) = (LINE.get_or_init(|| Mutex::new(Instant::now())), Mutex::new(Instant::now()));
    let others = busy.fetch_add(1, SeqCst);
    let sent = (|| {
        if (what == "single" || what == "narrow" || what == "narrowindex") && others > 0 {
            return say("HTTP/1.1 429 Too Many Requests\r\nContent-Length: 0\r\n\r\n".into());
        }
        let status = if plain { "200 OK".into() } else if what == "liar" { "200 OK\r\nAccept-Ranges: bytes".into() } else { format!("206 Partial Content\r\nContent-Range: bytes {from}-{}/{total}", end - 1) };
        let more = if what == "close" { "Connection: close\r\n" } else { "" };
        say(format!("HTTP/1.1 {status}\r\nContent-Type: video/x-matroska\r\n{more}Content-Length: {}\r\n\r\n", end - from))?;
        for (i, at) in (from..end).step_by(50_000).enumerate() {
            if what == "cut" && i == 20 {
                socket.shutdown(std::net::Shutdown::Both).ok();
                return None;
            }
            if away.load(SeqCst) || expired.load(SeqCst) {
                return None;
            }
            if what == "drip" && from == 0 && i == 2 {
                std::thread::sleep(Duration::from_secs(30));
            }
            // 1 MB/s for the connection that has brought the index, however fast the others are. (Or a quarter of it.)
            if stuck {
                std::thread::sleep(Duration::from_millis(if what == "far" { 200 } else { 50 }));
            }
            // 5 MB/s for each connection, or for all of them together. (Or one.)
            if what == "slow" || what == "line" || what == "narrow" || what == "narrowindex" || what == "lazy" || what == "later" && at > 90_000_000 {
                let mut next = if what == "line" { line.lock().unwrap() } else { own.lock().unwrap() };
                // (What a busy computer made late is made up for.)
                *next = (*next).max(Instant::now() - Duration::from_millis(50)) + Duration::from_millis(if what == "lazy" { 50 } else { 10 });
                let at = *next;
                drop(next);
                std::thread::sleep(at.saturating_duration_since(Instant::now()));
            }
            let part: Vec<u8> = (at..end.min(at + 50_000)).map(|at| if path.ends_with("/mkv") && at < 4 { MKV[at] } else { byte(at) }).collect();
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

/// Asked for the end of the film it sends all of it, or says no: that is not kept in memory, and it is asked once more, by the place.
#[test]
fn a_server_that_sends_all_for_the_index() {
    for path in ["/allindex/film.mkv", "/plainindex/film.mkv", "/strictindex/film.mkv"] {
        let server = Server::new();
        let film = server.film(path, "");
        assert!(film.is_film());
        std::thread::sleep(Duration::from_millis(500));
        assert!(film.kept() < 3_000_000, "{}", film.kept());
        assert!(until(|| server.asked_index() == (1, 1)), "{path}: {:?}", server.asked_index());
        let asked = server.count().0;
        check(&film, LEN - 400_000, 400_000);
        assert_eq!(server.count().0, asked, "{path}");
        check(&film, 0, 9_000_000);
        check(&film, LEN - 400_000, 400_000);
        assert_eq!(server.asked_index(), (1, 1), "{path}");
    }
}

/// Its address does not say that it is an mkv: that is seen only when the length is known, too.
#[test]
fn it_is_asked_by_the_place_whatever_the_address() {
    let server = Server::new();
    let film = server.large("/plainindex/mkv", 36, 8);
    check_at(&film, LEN - 400_000, 400_000);
    assert_eq!(server.asked_index(), (1, 1));
}

/// Whichever of the two comes first: the start is what is needed, and nothing is asked for beside it again.
#[test]
fn one_connection_and_all_for_the_index() {
    for _ in 0..4 {
        let server = Server::new();
        let film = server.film("/narrowindex/film.mkv", "");
        assert!(film.is_film());
        check(&film, 0, 3_000_000);
        assert_eq!(server.asked_index(), (1, 0));
        check(&film, LEN - 400_000, 400_000);
    }
}

/// From the second film on, a server that only leads to another one is not asked for the index, but the other one at once.
#[test]
fn the_index_is_asked_for_where_the_link_leads_to() {
    let other = Server::new();
    let address = other.url.strip_prefix("http://").unwrap();
    let mut there = 0;
    for path in [format!("/away/{address}/film.mkv"), format!("/nameless/{address}/mkv/film.mkv")] {
        let home = Server::new();
        for n in 1..=3 {
            let film = home.film(&path, "");
            assert!(film.is_film());
            check(&film, LEN - 400_000, 400_000);
            check(&film, 1000, 2_000_000);
            there += 1;
            assert!(until(|| home.asked(&path) == n + 1), "{path}: {} for {n}", home.asked(&path));
            let (last, placed) = other.asked_index();
            assert_eq!(last + placed, there, "{path}");
            // (Only the first may have to wait for the length.)
            assert!(n == 1 || placed <= 1, "{path}");
            film.cancel();
        }
    }
    // Where the film is, it is asked for at once each time: before anything has come of the start.
    for n in 1..=2 {
        let film = other.film("/silent/film.mkv", "");
        assert!(until(|| other.asked("/silent/film.mkv") == 2 * n));
        film.cancel();
    }
}

/// The third film goes straight to where it is, and the one between is not asked for the index either.
#[test]
fn a_link_that_leads_on_twice() {
    let (home, between, other) = (Server::new(), Server::new(), Server::new());
    let address = |s: &Server| s.url.strip_prefix("http://").unwrap().to_owned();
    let path = format!("/nameless/{}/away/{}/mkv/film.mkv", address(&between), address(&other));
    let open = || {
        let film = home.film(&path, "");
        assert!(film.is_film());
        check(&film, LEN - 400_000, 400_000);
        std::thread::sleep(Duration::from_millis(200));
        let (last, placed) = other.asked_index();
        ((home.count().0, between.count().0), last, last + placed)
    };
    let (_, second, third) = (open(), open(), open());
    assert_eq!((third.2, third.1), (3, second.1 + 1));
    assert_eq!(third.0, (second.0 .0 + 1, second.0 .1 + 1));
}

/// One that has led to another server and has this film itself: the index comes with its start all the same.
#[test]
fn a_server_that_has_only_some_films_elsewhere() {
    let (home, other) = (Server::new(), Server::new());
    let path = format!("/away/{}/film.mkv", other.url.strip_prefix("http://").unwrap());
    let away = home.film(&path, "");
    assert!(away.is_film() && until(|| home.asked(&path) == 2));
    let mut asked = home.asked_index();
    for by_place in [1, 0] {
        let film = home.film("/film.mkv", "");
        assert!(film.is_film());
        check(&film, LEN - 400_000, 400_000);
        asked = (asked.0 + 1 - by_place, asked.1 + by_place);
        assert_eq!(home.asked_index(), asked);
    }
}

/// A film that is not much longer than its first piece comes with that.
#[test]
fn a_short_film_is_not_asked_for_its_index_again() {
    let server = Server::new();
    let film = server.film("/plainindex/little.mkv", "");
    assert!(film.is_film());
    std::thread::sleep(Duration::from_millis(300));
    let asked = server.count().0;
    check(&film, 0, LITTLE);
    assert!(asked == 2 && server.count().0 <= 3, "{asked}, {}", server.count().0);
}

#[test]
fn nobody_there() {
    let film = Film::new("http://127.0.0.1:1/film", "", Room::SMALL).unwrap();
    assert!(!film.is_film() && !film.is_playlist());
    assert!(Film::new("file:///etc/hosts", "", Room::SMALL).is_none());
}

#[test]
fn a_server_that_sends_all_or_nothing() {
    let server = Server::new();
    let film = server.film("/whole", "");
    assert!(film.is_film());
    assert!(!film.jumps() && !film.seek(5_000_000));
    assert_eq!(film.len(), Some(LEN as u64));
    check(&film, 0, LEN);
    assert_eq!(film.read(&mut [0; 10]), 0);
    assert!(!film.sends_parts() && server.film("/film", "").is_film() && !server.film("/liar", "").sends_parts());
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
    assert!(!streamdl_is_playlist(id) && !streamdl_failed(id));
    streamdl_stop(id);
}

/// Asked for ahead, and nobody was there: the player asks again and does not take that for an answer.
#[test]
fn what_failed_ahead_of_time_says_so() {
    let id = unsafe { streamdl_film(c"http://127.0.0.1:1/film".as_ptr(), std::ptr::null()) };
    assert!(until(|| streamdl_failed(id)));
    assert!(!streamdl_is_playlist(id));
}

/// Waits until this is so, at most ten seconds.
fn until(mut what: impl FnMut() -> bool) -> bool {
    let end = Instant::now() + Duration::from_secs(10);
    while !what() && Instant::now() < end {
        std::thread::sleep(Duration::from_millis(5));
    }
    what()
}

/// As Android's player reads: from a place it names, and it does not wait long.
fn next(film: &Film, at: usize, into: &mut [u8]) -> Read {
    film.read_at(Some(at as u64), into.len(), Some(Instant::now() + Duration::from_millis(25)), &mut |n, part| into[n..n + part.len()].copy_from_slice(part))
}

fn check_at(film: &Film, at: usize, n: usize) {
    let mut buffer = vec![0; 130_000];
    let mut read = 0;
    while read < n {
        match next(film, at + read, &mut buffer) {
            Read::Bytes(k) => {
                assert!(buffer[..k].iter().enumerate().all(|(i, b)| *b == byte(at + read + i)), "wrong bytes near {}", at + read);
                read += k;
            }
            other => assert_eq!(other, Read::Waits, "at {}", at + read),
        }
    }
}

#[test]
fn a_large_reserve_is_filled_and_no_more() {
    let server = Server::new();
    let film = server.large("/film", 36, 8);
    check_at(&film, 0, 300_000);
    assert!(until(|| film.ahead() > 20 << 20));
    std::thread::sleep(Duration::from_millis(200));
    assert!(film.kept() <= 37 << 20, "{}", film.kept());
    // Jumps in it, ahead and back, are not loaded again.
    let (asked, _) = server.count();
    for at in [9_000_000, 15_000_000, 8_500_000, 300_000] {
        check_at(&film, at, 200_000);
    }
    let last = |s: &Server| s.seen.lock().unwrap()[asked..].iter().all(|r| !r.head.contains("bytes=9000000-") && !r.head.contains("bytes=300000-"));
    assert!(last(&server));
}

#[test]
fn memory_is_given_back() {
    let server = Server::new();
    let film = server.large("/film", 36, 8);
    check_at(&film, 0, 1_000_000);
    assert!(until(|| film.ahead() > 20 << 20));
    film.set_room(large(6, 2));
    assert!(until(|| film.kept() <= 24 << 20), "{}", film.kept());
    check_at(&film, 1_000_000, 30_000_000);
    assert!(film.kept() <= 14 << 20, "{}", film.kept());
    film.set_room(large(36, 8));
    check_at(&film, 31_000_000, LEN - 31_000_000);
    assert_eq!(next(&film, LEN, &mut [0; 10]), Read::End);
    film.cancel();
    assert_eq!(film.kept(), 0);
    assert_eq!(next(&film, 0, &mut [0; 10]), Read::Over);
}

/// The one that is let go may still read for a moment.
#[test]
fn two_read_at_once() {
    let film = Server::new().large("/film", 36, 8);
    let other = film.clone();
    let reads = std::thread::spawn(move || check_at(&other, 1_000_000, 5_000_000));
    check_at(&film, 3_000_000, 20_000_000);
    reads.join().unwrap();
}

#[test]
fn an_index_is_fetched_beside_the_start_whatever_the_address() {
    let server = Server::new();
    let film = server.large("/mkv", 36, 8);
    let mut first = [0; 4];
    assert!(until(|| matches!(next(&film, 0, &mut first), Read::Bytes(4))));
    assert_eq!(first, MKV);
    check_at(&film, LEN - 400_000, 400_000);
    let seen = server.seen.lock().unwrap();
    assert!(seen.iter().any(|r| r.head.contains("range: bytes=-524288")));
    assert!(!seen.iter().any(|r| r.head.contains(&format!("range: bytes={}", LEN - 400_000))));
}

/// What so many connections bring, looked at every three seconds: how many there are after that, each time.
fn lines(brings: impl Fn(usize) -> f64, needed: f64, times: u64) -> Vec<usize> {
    let (mut share, now) = (Share::new(), Instant::now());
    let look = |i| {
        let speed = brings(share.lines);
        share.judge(speed, speed < needed, now + Duration::from_secs(3 * i), Duration::from_secs(3));
        share.lines
    };
    (0..times).map(look).collect()
}

#[test]
fn more_connections_only_where_they_help() {
    // Each brings 5: as many as are needed, and no more than four.
    assert_eq!(lines(|n| 5. * n as f64, 12., 6), [1, 2, 3, 3, 3, 3]);
    assert_eq!(lines(|n| 5. * n as f64, 100., 6), [1, 2, 3, 4, 4, 4]);
    // The line brings no more: back to one, and that is tried again only after two minutes.
    assert_eq!(lines(|_| 5., 12., 42), [&[1, 2][..], &[1; 40]].concat());
    assert_eq!(lines(|_| 5., 12., 46)[42..], [1, 1, 2, 1]);
    // It is fast enough: always one.
    assert_eq!(lines(|_| 15., 12., 5), [1; 5]);
}

#[test]
fn a_server_that_gives_each_connection_little_gets_more_of_them() {
    let server = Server::new();
    let film = server.large("/slow", 36, 8);
    // 20 MB/s are needed.
    film.lasts(LEN as f64 / 20e6);
    assert!(!film.holds(1.));
    check_at(&film, 0, LEN - 100_000);
    let (_, connections) = server.count();
    assert!((2..=4).contains(&connections), "{connections}");
    assert!(until(|| film.holds(1.)));
}

/// Before that it is not known: what the core guesses is its own business.
#[test]
fn how_fast_the_film_comes_is_told_when_it_was_measured() {
    // (No piece is ever complete.)
    let film = Server::new().large("/drip", 36, 8);
    film.lasts(LEN as f64 / 1e6);
    check_at(&film, 0, 50_000);
    assert_eq!(film.pace(), 0.);
    // 1 MB/s, for a film that needs half of it.
    let film = Server::new().large("/lazy", 36, 8);
    check_at(&film, 0, 1_300_000);
    assert_eq!(film.pace(), 0.);
    film.lasts(LEN as f64 / 0.5e6);
    assert!((1.0..2.6).contains(&film.pace()), "{}", film.pace());
    film.lasts(0.);
    assert_eq!(film.pace(), 0.);
}

/// One connection gets stuck, the line is as fast as ever: the rest of its piece comes over another one.
#[test]
fn a_connection_that_is_stuck_is_left() {
    let server = Server::new();
    let film = server.large("/stuck/big/film.mkv", 64, 8);
    film.lasts(20.);
    let begun = Instant::now();
    check_at(&film, 0, 50_000_000);
    assert!(begun.elapsed() < Duration::from_secs(4), "{:?}", begun.elapsed());
    let seen = server.seen.lock().unwrap();
    let index = seen.iter().find(|r| r.head.contains("range: bytes=-")).unwrap().connection;
    assert_eq!(seen.iter().filter(|r| r.connection == index).count(), 2, "it was asked for one piece, and left");
}

/// With a little reserve, too: there the player's own is what must not run dry.
#[test]
fn a_connection_that_is_stuck_is_left_on_a_computer_too() {
    let server = Server::new();
    let film = server.film("/stuck/big/film.mkv", "");
    let begun = Instant::now();
    check(&film, 0, 50_000_000);
    assert!(begun.elapsed() < Duration::from_secs(5), "{:?}", begun.elapsed());
}

/// Also when the piece after it is on its way already, over the other connection.
#[test]
fn a_connection_that_is_stuck_is_left_before_the_end_too() {
    let server = Server::new();
    let film = server.film("/far/stuck/big/film.mkv", "");
    let begun = Instant::now();
    check(&film, 0, 30_000_000);
    // (Its piece takes 16 s and more.)
    assert!(begun.elapsed() < Duration::from_secs(10), "{:?}", begun.elapsed());
}

#[test]
#[ignore = "on a busy computer the second connection can look as if it helped (the rule itself: more_connections_only_where_they_help)"]
fn a_slow_line_stays_with_one() {
    // The second one does not help: from then on one loads, and the other only takes over.
    let lines = || {
        let server = Server::new();
        let film = server.large("/line", 36, 8);
        film.lasts(LEN as f64 / 10e6);
        check_at(&film, 0, 25_000_000);
        film.cancel();
        server.count().1
    };
    assert!((0..3).any(|_| lines() <= 2));
}

#[test]
fn a_server_that_refuses_a_second_connection_keeps_one() {
    let server = Server::new();
    let film = server.large("/single", 36, 8);
    film.lasts(LEN as f64 / 1e12);
    check_at(&film, 0, LEN);
    let refused = server.count().0;
    assert!(refused < 25, "{refused}");
}

/// The reserve goes on, then the player is told, and it goes on where it was when the network is back.
#[test]
fn the_network_goes_and_comes_back() {
    let server = Server::new();
    let film = server.large("/film", 36, 8);
    check_at(&film, 0, 300_000);
    assert!(until(|| film.ahead() > 20 << 20));
    server.away.store(true, SeqCst);
    let there = film.ahead() as usize;
    check_at(&film, 300_000, there);
    let mut at = 300_000 + there;
    let mut buffer = [0; 100_000];
    let begun = Instant::now();
    let told = loop {
        match next(&film, at, &mut buffer) {
            Read::Bytes(n) => at += n,
            Read::Waits => assert!(begun.elapsed() < Duration::from_secs(10)),
            other => break other,
        }
    };
    assert!(matches!(told, Read::Failed(Problem::Lost | Problem::Strange)), "{told:?}");
    server.away.store(false, SeqCst);
    let begun = Instant::now();
    // (What was asked before may still fail.)
    while !matches!(next(&film, at, &mut [0; 1]), Read::Bytes(_)) {}
    check_at(&film, at, 2_000_000);
    assert!(begun.elapsed() < Duration::from_secs(4), "{:?}", begun.elapsed());
}

#[test]
fn a_link_that_is_refused_says_so() {
    let film = Film::new(&format!("{}/away/{}", Server::new().url, "127.0.0.1:1/film"), "", large(36, 8)).unwrap();
    assert_eq!(film.answer(Instant::now() + Duration::from_secs(5)), (Answer::Failed, Problem::Lost));
    let film = Film::new(&format!("{}/gone", Server::new().url), "", large(36, 8)).unwrap();
    assert_eq!(film.answer(Instant::now() + Duration::from_secs(5)), (Answer::Failed, Problem::Refused(404)));
}

/// The server has to wait halfway through an answer, and then the player jumps over most of what is there.
#[test]
fn a_short_jump_ahead_after_a_rest() {
    let film = Server::new().film("/film", "");
    assert!(film.is_film());
    let mut at = 0;
    while film.ahead() < 4 << 20 {
        assert!(at < LEN / 2, "it never had to wait");
        check(&film, at, 300_000);
        at = film.at() as usize;
        std::thread::sleep(Duration::from_millis(100));
    }
    std::thread::sleep(Duration::from_millis(1500));
    let (done, waits) = std::sync::mpsc::channel();
    let other = film.clone();
    std::thread::spawn(move || {
        check(&other, at + 3_500_000, 8_000_000);
        done.send(()).ok();
    });
    let goes_on = waits.recv_timeout(Duration::from_secs(10)).is_ok();
    film.cancel();
    assert!(goes_on, "it waits for ever");
}

/// In a thread of its own: what never ends is an error after so many seconds, not a test that hangs.
fn ends(secs: u64, film: &Arc<Film>, what: impl FnOnce(&Film) + Send + 'static) {
    let (done, waits) = std::sync::mpsc::channel();
    let other = film.clone();
    let run = std::thread::spawn(move || {
        what(&other);
        done.send(()).ok();
    });
    let over = waits.recv_timeout(Duration::from_secs(secs));
    film.cancel();
    assert!(over.is_ok(), "{}", if run.is_finished() { "it failed" } else { "it waits for ever" });
}

#[test]
fn after_a_jump_there_is_no_second_reserve() {
    let film = Server::new().large("/film/big", 36, 8);
    check_at(&film, 0, 12_000_000);
    assert!(until(|| film.ahead() > 20 << 20));
    check_at(&film, 120_000_000, 12_000_000);
    until(|| film.ahead() > 20 << 20);
    std::thread::sleep(Duration::from_millis(300));
    assert!(film.kept() <= 46 << 20, "{}", film.kept());
}

#[test]
fn the_start_waits_while_the_index_does() {
    let film = Server::new().large("/lateindex/big/film.mkv", 36, 8);
    check_at(&film, 0, 4000);
    let (begun, mut most) = (Instant::now(), 0);
    while begun.elapsed() < Duration::from_millis(2500) {
        next(&film, BIG - 400_000, &mut [0; 1000]);
        most = most.max(film.kept());
    }
    assert!(most <= 46 << 20, "{most}");
}

#[test]
fn back_at_a_start_that_was_broken_off() {
    let film = Server::new().film("/drip", "");
    assert!(film.is_film());
    ends(20, &film, |film| {
        check(film, 0, 50_000);
        check(film, 20_000_000, 100_000);
        check(film, 50_000, 3_000_000);
    });
}

/// Two are on their way: each is refused beside the other.
#[test]
fn a_link_that_runs_out_for_good_is_told() {
    let server = Server::new();
    let film = server.large("/slow/big", 36, 8);
    film.lasts(BIG as f64 / 20e6);
    check_at(&film, 0, 20_000_000);
    server.expired.store(true, SeqCst);
    ends(20, &film, |film| {
        let mut at = film.at() as usize;
        loop {
            match next(film, at, &mut [0; 100_000]) {
                Read::Bytes(n) => at += n,
                Read::Waits => {}
                other => return assert!(matches!(other, Read::Failed(Problem::Refused(403) | Problem::Lost)), "{other:?}"),
            }
        }
    });
}

#[test]
fn a_dead_server_is_asked_seldom() {
    let server = Server::new();
    let film = server.film("/slow", "");
    assert!(film.is_film());
    check(&film, 0, 6_000_000);
    server.expired.store(true, SeqCst);
    let (before, other) = (server.count().0, film.clone());
    std::thread::spawn(move || while other.read(&mut [0; 130_000]) > 0 {});
    std::thread::sleep(Duration::from_secs(10));
    let n = server.count().0 - before;
    film.cancel();
    assert!(n <= 14, "{n}");
}

#[test]
fn a_second_connection_that_is_refused_is_not_asked_for_with_each_read() {
    let server = Server::new();
    let film = server.large("/narrow", 36, 8);
    film.lasts(LEN as f64 / 20e6);
    check_at(&film, 0, 35_000_000);
    let asked = server.count().0;
    assert!(asked < 25, "{asked}");
}

#[test]
fn a_break_is_forgotten_after_a_while() {
    let server = Server::new();
    let film = Film::new(&format!("{}/slow/big", server.url), "", Room { trial: Duration::from_millis(100), ..large(36, 8) }).unwrap();
    check_at(&film, 0, 3_000_000);
    film.lasts(BIG as f64 / 50e6);
    // (Several are on their way.)
    let mut at = 3_000_000;
    let begun = Instant::now();
    let mut read = |until: &dyn Fn() -> bool| {
        while !until() && begun.elapsed() < Duration::from_secs(40) {
            if let Read::Bytes(n) = next(&film, at, &mut [0; 100_000]) {
                at += n;
            }
        }
        until()
    };
    assert!(read(&|| server.count().1 >= 3));
    server.away.store(true, SeqCst);
    assert!(read(&|| film.alone()));
    server.away.store(false, SeqCst);
    assert!(read(&|| !film.alone()));
}

#[test]
fn given_back_is_the_middle_of_a_piece_too() {
    let film = Server::new().large("/film/big", 80, 8);
    check_at(&film, 0, 10_000_000);
    assert!(until(|| film.ahead() > 60_000_000));
    film.set_room(large(24, 8));
    std::thread::sleep(Duration::from_millis(500));
    assert!(film.kept() <= 35 << 20, "{}", film.kept());
    check_at(&film, 10_000_000, 60_000_000);
}

/// The player learns how long the film is while it reads the index.
#[test]
fn the_start_stays_when_the_room_is_set_from_the_index() {
    let server = Server::new();
    let film = server.large("/film.mkv", 150, 40);
    check_at(&film, 0, 3000);
    check_at(&film, LEN - 400_000, 1000);
    film.set_room(large(120, 40));
    check_at(&film, 3000, 5_000_000);
    let seen = server.seen.lock().unwrap();
    assert!(!seen.iter().any(|r| r.head.contains("bytes=3000-")));
}

#[test]
fn a_little_reserve_fills_by_itself_too() {
    let film = Server::new().large("/slow", 24, 8);
    film.lasts(LEN as f64 / 12.5e6);
    check_at(&film, 0, 6_000_000);
    assert!(until(|| film.holds(0.8)));
}

/// Each jump waits for its own answer, not for those of the jumps before it.
#[test]
fn many_jumps_in_a_row() {
    let film = Server::new().large("/latejump/big", 36, 8);
    check_at(&film, 0, 1000);
    for i in 1..=4 {
        let begun = Instant::now();
        while begun.elapsed() < Duration::from_millis(400) {
            next(&film, i * 30_000_000, &mut [0; 1000]);
        }
    }
    let begun = Instant::now();
    while !matches!(next(&film, 170_000_000, &mut [0; 1000]), Read::Bytes(_)) {}
    assert!(begun.elapsed() < Duration::from_millis(6500), "{:?}", begun.elapsed());
}

/// The link led to a server that is gone now, and leads to another one.
#[test]
fn the_link_is_asked_again_when_its_server_is_gone() {
    let (link, first, second) = (Server::new(), Server::new(), Server::new());
    *MOVES.lock().unwrap() = first.url.clone();
    let film = link.large("/moves/big", 36, 8);
    check_at(&film, 0, 5_000_000);
    *MOVES.lock().unwrap() = second.url.clone();
    first.away.store(true, SeqCst);
    ends(20, &film, |film| {
        let mut at = 5_000_000;
        while at < 90_000_000 {
            if let Read::Bytes(n) = next(film, at, &mut [0; 100_000]) {
                at += n;
            }
        }
        check_at(film, at, 1_000_000);
    });
    assert!(second.count().0 > 0);
}

/// Watched on and on, with a full reserve: one request, for which the server waits.
#[test]
fn a_film_is_few_requests() {
    let server = Server::new();
    let film = server.large("/film/big", 36, 8);
    film.lasts(BIG as f64 / 5e6);
    for at in (0..150_000_000).step_by(3_000_000) {
        check_at(&film, at, 3_000_000);
        std::thread::sleep(Duration::from_millis(20));
        assert!(film.kept() <= 50 << 20, "{}", film.kept());
    }
    let asked = server.count().0;
    assert!(asked <= 24, "{asked}");
    // A jump, and then the same again.
    check_at(&film, 20_000_000, 90_000_000);
    assert!(server.count().0 <= asked + 24, "{}", server.count().0);
}

/// The server hangs up while the player is paused.
#[test]
fn a_long_pause_with_a_full_reserve() {
    let server = Server::new();
    let film = server.large("/film/big", 36, 8);
    check_at(&film, 0, 90_000_000);
    assert!(until(|| film.ahead() > 34 << 20));
    server.away.store(true, SeqCst);
    std::thread::sleep(Duration::from_millis(1500));
    server.away.store(false, SeqCst);
    ends(20, &film, |film| {
        let mut at = 90_000_000;
        while at < 180_000_000 {
            if let Read::Bytes(n) = next(film, at, &mut [0; 100_000]) {
                at += n;
            }
        }
    });
}

/// The one long answer is on its way when the server becomes slow: what comes after it goes to more connections.
#[test]
#[ignore = "on a busy computer the server is slow for another reason, and more connections do not help"]
fn a_long_answer_is_shared_when_it_becomes_slow() {
    let server = Server::new();
    let film = server.large("/later/big", 36, 8);
    film.lasts(BIG as f64 / 20e6);
    ends(60, &film, |film| check_at(film, 0, 190_000_000));
    // (One, and another for the index or the next piece, are usual.)
    let lines = server.seen.lock().unwrap().iter().filter(|r| r.head.contains("bytes=1") && r.head.contains("-1")).map(|r| r.connection).collect::<std::collections::HashSet<_>>().len();
    assert!(lines >= 2, "{lines}");
}

fn led_to(link: &Server, film: &Server, path: &str) -> String {
    format!("{}/away/{}{path}", link.url, film.url.strip_prefix("http://").unwrap())
}

fn open_large(url: &str) -> (Arc<Film>, Answer) {
    let film = Film::new(url, "", large(36, 8)).unwrap();
    let answer = film.answer(Instant::now() + Duration::from_secs(20)).0;
    (film, answer)
}

/// Who comes back to a film does not wait for its link again.
#[test]
fn where_a_link_led_is_known_the_next_time() {
    let (link, server) = (Server::new(), Server::new());
    let url = led_to(&link, &server, "/film/big");
    let (first, answer) = open_large(&url);
    assert_eq!(answer, Answer::Film);
    assert!(first.tale().starts_with("link ") && first.tale().contains("(1 on)"), "{}", first.tale());
    first.cancel();
    let asked = link.count().0;
    let (again, answer) = open_large(&url);
    assert_eq!(answer, Answer::Film);
    check_at(&again, 0, 3_000_000);
    check_at(&again, 150_000_000, 1_000_000);
    assert_eq!(link.count().0, asked);
    assert!(again.tale().starts_with("link known from before, server "), "{}", again.tale());
}

/// It has run out, or that server is gone, or sends another film: then the link is asked, and what it says now is known.
#[test]
fn an_address_that_is_gone_costs_little() {
    for what in ["expired", "away", "other"] {
        let link = Server::new();
        let (first, second) = (Server::new(), Server::new());
        *MOVES_TO.lock().unwrap() = first.url.clone();
        let url = format!("{}/movesto/big", link.url);
        open_large(&url).0.cancel();
        *MOVES_TO.lock().unwrap() = second.url.clone();
        match what {
            "expired" => first.expired.store(true, SeqCst),
            "away" => first.away.store(true, SeqCst),
            _ => first.shorter.store(true, SeqCst),
        }
        let begun = Instant::now();
        let (film, answer) = open_large(&url);
        assert_eq!(answer, Answer::Film, "{what}");
        assert_eq!(film.len(), Some(BIG as u64), "{what}");
        check_at(&film, 0, 2_000_000);
        assert!(begun.elapsed() < Duration::from_secs(8), "{what}: {:?}", begun.elapsed());
        assert!(film.tale().starts_with("link ") && film.tale().contains("(1 on), what was known of it was old, server "), "{what}: {}", film.tale());
        film.cancel();
        let asked = link.count().0;
        assert_eq!(open_large(&url).1, Answer::Film);
        assert_eq!(link.count().0, asked, "{what}");
    }
}

/// That server says nothing any more: neither the start of the film nor its index is waited for long.
#[test]
fn a_known_server_that_is_silent_holds_up_no_index() {
    let (link, first, second) = (Server::new(), Server::new(), Server::new());
    *LEADS_TO.lock().unwrap() = first.url.clone();
    let url = format!("{}/leads/film.mkv", link.url);
    open_large(&url).0.cancel();
    *LEADS_TO.lock().unwrap() = second.url.clone();
    *HUSHED.lock().unwrap() = first.url.clone();
    let begun = Instant::now();
    let (film, answer) = open_large(&url);
    assert_eq!(answer, Answer::Film);
    check_at(&film, BIG - 200_000, 100_000);
    assert!(begun.elapsed() < Duration::from_secs(9), "{:?}", begun.elapsed());
}

/// A film that has not begun after a while is no use to who opens it: it is asked for anew.
#[test]
fn what_is_silent_ahead_of_time_says_so() {
    let server = Server::new();
    let url = std::ffi::CString::new(format!("{}/silent/ahead.mkv", server.url)).unwrap();
    let id = unsafe { streamdl_film(url.as_ptr(), std::ptr::null()) };
    std::thread::sleep(Duration::from_secs(2));
    assert!(!streamdl_failed(id));
    assert!(until(|| streamdl_failed(id)));
    streamdl_stop(id);
}

/// A clip that says the film is still being fetched is not where the link leads.
#[test]
fn a_short_film_is_not_remembered() {
    let (link, server) = (Server::new(), Server::new());
    let url = led_to(&link, &server, "/film");
    open_large(&url).0.cancel();
    let asked = link.count().0;
    assert_eq!(open_large(&url).1, Answer::Film);
    assert!(link.count().0 > asked);
}

/// On a computer, too; and there as well the link is asked when it leads elsewhere by now.
#[test]
fn a_computer_knows_where_a_link_led() {
    let (link, server) = (Server::new(), Server::new());
    let url = led_to(&link, &server, "/film/big");
    let open = |url: &str| Film::new(url, "", Room::SMALL).unwrap();
    let first = open(&url);
    check(&first, 0, 1_000_000);
    first.cancel();
    let asked = link.count().0;
    let again = open(&url);
    check(&again, 0, 1_000_000);
    check(&again, 150_000_000, 1_000_000);
    assert_eq!(link.count().0, asked);
    again.cancel();
    for what in ["expired", "away"] {
        let (link, server) = (Server::new(), Server::new());
        let url = led_to(&link, &server, "/film/big");
        let first = open(&url);
        check(&first, 0, 1_000_000);
        first.cancel();
        if what == "expired" { server.expired.store(true, SeqCst) } else { server.away.store(true, SeqCst) }
        let asked = link.count().0;
        let film = open(&url);
        assert!(until(|| link.count().0 > asked), "{what}");
        film.cancel();
    }
}
