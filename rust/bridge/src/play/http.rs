//! A film on a web server, read from wherever the player is.
//!
//! A new connection is what costs time: three trips to the server before the first byte, and then
//! it starts slowly. So the film is asked for in pieces, on two connections that stay open: a jump
//! finds one that is free, or nearly. The next piece is asked for just before the one at hand ends,
//! so the line is never idle while the player wants more. How much is kept for the player is its own
//! choice ([Room]): mpv has a reserve itself, on Android this is the reserve. Where it runs low because
//! the server gives each connection little, more of them load at once ([Share]).

use std::collections::{BTreeSet, VecDeque};
use std::future::Future;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock, Weak};
use std::time::{Duration, Instant};

use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT_ENCODING, ACCEPT_RANGES, CONNECTION, CONTENT_ENCODING, CONTENT_LENGTH, CONTENT_RANGE, CONTENT_TYPE, LOCATION, RANGE};
use reqwest::{Client, Response, StatusCode, Url, Version};
use tokio::runtime::Handle;
use tokio::sync::Notify;
use tokio::task::AbortHandle;

#[cfg(not(target_os = "android"))]
use super::Bytes;

const KB: u64 = 1024;
const MB: u64 = 1024 * KB;
/// The first piece of a film, of which often only its beginning is needed; the first after a jump, enough for a picture of a
/// very large film; and the largest. Later ones are what comes in [PIECE_S]: after a jump the one on its way is to end soon.
const FIRST: u64 = MB;
const PIECE: std::ops::Range<u64> = 4 * MB..16 * MB;
const PIECE_S: f64 = 0.2;
/// In a large reserve ([Room::is_large]) a piece lasts longer: mostly one connection loads, and from the end of a piece until the next begins it brings nothing.
const LONG: u64 = 64 * MB;
const LONG_S: f64 = 2.;
/// What is kept is in blocks of this size: none is held by a small rest, and any place in it is found at once.
const BLOCK: usize = 256 * 1024;
/// To the very start of a film it does come back, when it has seen the first whole picture (of 8K one has 10 MB): that is kept until it is further than this.
const START: u64 = 16 * MB;
/// A piece nobody needs any more comes to its end when no more than this is missing: then its connection can be used again.
const LET_END: u64 = MB;
/// The player reads the start of a film, then looks elsewhere (its index): until it has read this much, only the first piece is loaded.
const LOOK: u64 = 256 * KB;
/// The index of an mkv is at its end: loaded side by side with its start.
const INDEX: u64 = 512 * KB;
/// What an mkv begins with.
pub(super) const MKV: [u8; 4] = [0x1a, 0x45, 0xdf, 0xa3];
/// The place in use and the one before. (A film with its index at the end, or with the sound far from the picture, is read in two places.)
const PLACES: usize = 2;
/// A server that says nothing for so long is asked again.
const SILENCE: Duration = Duration::from_secs(12);
/// Some have to fetch the film themselves first. (As long as Android's own ways wait.)
const FIRST_SILENCE: Duration = if cfg!(target_os = "android") { Duration::from_secs(40) } else { Duration::from_secs(24) };
/// A line can become slow at once: what it has brought in this time counts.
const MOMENT: Duration = Duration::from_millis(100);
/// While the player has enough, a portion is fetched at a time, and what comes meanwhile waits in the system: this is woken up seldom.
const PORTION: u64 = 512 * KB;
const REST: Duration = Duration::from_millis(25);
/// While a large reserve fills, the whole thread sleeps so long when nothing is there: awake for every few packets it would
/// cost a slow processor a third of a core. The system keeps what comes meanwhile. Not for the first of a place: the picture waits for that.
const GATHER: Duration = Duration::from_millis(4);
const ENOUGH: u64 = 2 * MB;
/// And not before the film can play: a fast line brings half as much while this sleeps, and of a very large film [ENOUGH] is not even a third of a second.
const ENOUGH_S: f64 = 1.5;
/// A connection can get stuck at a small part of what the line brings, for seconds (packets were lost at its start), while another one
/// is as fast as ever. Where the player waits, one that has brought less than this part for so long, and for ten trips, is left.
const STUCK: f64 = 0.25;
const STUCK_FOR: Duration = Duration::from_millis(400);
/// Where a link has led to is good for a while: who comes back to a film, or has only looked at it, need not wait for the link again.
const LED_FOR: Duration = Duration::from_secs(2 * 3600);
const LED_MOST: usize = 16;
/// Not for a short one: a server that still has to get the film may send a clip that says so.
const LED_LEAST: u64 = 100 * MB;
/// Such an address may be gone: it is not waited for as long as the link would be.
const LED_SILENCE: Duration = Duration::from_secs(4);
/// A film that was asked for ahead and has not begun after this long is asked for anew when it is opened: the network may be another one.
#[cfg(not(target_os = "android"))]
const NOBODY: Duration = Duration::from_secs(8);
/// Who has read nothing for so long is paused.
const UNUSED: Duration = Duration::from_secs(30);
const MAX_REDIRECTS: usize = 10;
/// Connections at most. Two are usual, of which one loads: the other brings the index, or the next piece in time.
const LINES: usize = 4;
/// One more is worth it if all of them bring this much more than before; if not, that is not tried again for so many times [Room::trial].
const WORTH: f64 = 1.25;
const NOT_WORTH: u32 = 40;
/// The line is no faster than this many times the film: then a small reserve stays small, or runs out.
const TIGHT: f64 = 1.2;
/// Headers that hold no secret. (`isSecretHeader` in PlayerRules.kt.)
#[cfg(not(target_os = "android"))]
const HARMLESS: [&str; 6] = ["user-agent", "referer", "origin", "accept", "accept-language", "accept-encoding"];
/// (There no other than these has ever gone to another server.)
#[cfg(target_os = "android")]
const HARMLESS: [&str; 2] = ["user-agent", "accept-encoding"];

/// How much of the film is kept in memory.
#[derive(Clone, Copy)]
pub(super) struct Room {
    /// What the player has not taken yet; then the server has to wait.
    pub ahead: u64,
    /// The player may come back to what it has just taken, by this much.
    pub behind: u64,
    /// How long is measured before another connection is tried, and whether it helped.
    pub trial: Duration,
}

impl Room {
    /// For a player with a reserve of its own.
    pub const SMALL: Room = Room { ahead: 4 * MB, behind: 2 * MB, trial: Duration::from_secs(3) };

    /// It holds several pieces: one is asked for only when it fits, and no answer has to wait halfway.
    fn is_large(&self) -> bool {
        self.ahead >= PIECE.end
    }

    /// An answer that had to wait goes on when no more than this is there. `rate`: a server that cannot send for long hangs up.
    fn again(&self, rate: f64) -> u64 {
        let most = if rate > 0. && self.is_large() { ((rate * 4.) as u64).clamp(MB, PIECE.end) } else { PIECE.end };
        (self.ahead / 2).max(self.ahead.saturating_sub(most))
    }
}

pub(super) struct Film {
    me: Weak<Film>,
    runtime: Handle,
    /// Each has one connection, and one answer comes at a time.
    lines: [(Client, tokio::sync::Mutex<()>); LINES],
    home: Url,
    headers: HeaderMap,
    /// Those of [headers] that may go to any server.
    harmless: HeaderMap,
    state: Mutex<State>,
    /// The player waits for this.
    moved: Condvar,
}

#[derive(PartialEq, Clone, Copy, Debug)]
pub(super) enum Answer {
    Waiting,
    Film,
    /// A playlist, or an answer that is not understood here: mpv reads it by itself.
    NotForThis,
    Failed,
}

/// How the index of an mkv, which comes beside its start, was asked for.
#[derive(PartialEq, Clone, Copy)]
enum Index {
    Not,
    /// As the last part of the film, however long that is.
    Last,
    /// The server does not know what that is, or only leads to the film: there, or by its place, as soon as the length is known.
    Due,
    /// By its place. If that is no use either, the player asks for it when it needs it.
    Placed,
}

/// How many connections load at once.
pub(super) struct Share {
    pub lines: usize,
    /// Since when is measured (or from when on), and what has come since.
    since: Instant,
    got: u64,
    /// It was too little the last time, too. (The first time is no measure: a connection begins slowly.)
    short: bool,
    /// The speed before the last one was added: whether it helps is not known yet.
    before: Option<f64>,
    not_until: Option<Instant>,
}

impl Share {
    /// All of them have brought `speed`, and that was too little (`short`). True: there is one more now.
    pub fn judge(&mut self, speed: f64, short: bool, now: Instant, trial: Duration) -> bool {
        let before = self.before.take();
        if before.is_some_and(|before| speed < before * WORTH) {
            self.lines -= 1;
            self.not_until = Some(now + trial * NOT_WORTH);
        }
        let short = short && self.lines < LINES && self.not_until.is_none_or(|t| now > t);
        let again = std::mem::replace(&mut self.short, short) || before.is_some();
        if !short || !again {
            return false;
        }
        self.lines += 1;
        self.before = Some(speed);
        true
    }

    pub fn new() -> Share {
        Share { lines: 1, since: Instant::now(), got: 0, short: false, before: None, not_until: None }
    }

    fn measure(&mut self) {
        (self.since, self.got) = (Instant::now(), 0);
    }
}

/// Where a link has led to, in this run of the app.
struct Led {
    link: Url,
    to: Url,
    /// How long the film was there: with another length it is another film, or none.
    len: u64,
    since: Instant,
}

fn led() -> MutexGuard<'static, VecDeque<Led>> {
    static LED: Mutex<VecDeque<Led>> = Mutex::new(VecDeque::new());
    LED.lock().unwrap_or_else(|e| e.into_inner())
}

fn forget(link: &Url) {
    led().retain(|l| l.link != *link);
}

/// How it went, for the log. Never where.
struct Tale {
    born: Instant,
    /// How often the link led on, when it did so last, when the film's own server answered, and when its first bytes were there.
    steps: u32,
    link: Duration,
    answered: Option<Duration>,
    first: Option<Duration>,
    /// Where the link leads was known from before; or it was, and is no more.
    known: bool,
    old: bool,
    /// All that has come, the most bytes per second over all connections, and the most of those.
    got: u64,
    best: f64,
    most: usize,
    /// Connections that were stuck.
    left: u32,
}

struct State {
    answer: Answer,
    /// What went wrong last, and how often something did.
    problem: Problem,
    problems: u32,
    /// The player waits, and this many of [problems] it knows of.
    waits: Option<u32>,
    /// What the server calls the film.
    kind: String,
    room: Room,
    /// Bytes per second of the film; 0: not known.
    rate: f64,
    share: Share,
    /// The player has seen the index, or does not need it.
    looked: bool,
    /// Where the link led to.
    at: Option<Url>,
    /// That is known from before ([Led]), with this length, and nobody has answered there yet.
    led: Option<u64>,
    tale: Tale,
    len: Option<u64>,
    /// It sends any part of the film.
    ranges: bool,
    /// It said so, but sent all of it when it was asked for a part.
    whole: bool,
    /// It takes one connection only. If it only looks so, because connections broke: until then, and how often they did.
    alone: bool,
    alone_until: Option<Instant>,
    breaks: u32,
    /// It ends each connection after one answer.
    closes: bool,
    closed: bool,
    /// Answers with the index that are on their way.
    index: usize,
    indexed: Index,
    pos: u64,
    /// When the player read last.
    used: Instant,
    /// The player takes less than the server could send.
    calm: bool,
    /// When the thread slept last: what came meanwhile says nothing about the line.
    rested: Option<Instant>,
    /// What each connection was asked for and has not brought yet.
    last: [Vec<(u64, AbortHandle)>; LINES],
    /// The connections that are open and have brought something: they are fast.
    warm: [bool; LINES],
    /// Where the film is read; the last one is in use.
    places: Vec<Place>,
    next_id: u64,
    /// Until then what is on its way for another place may come to its end.
    patience: Instant,
    /// Bytes per second, and seconds until an answer begins.
    speed: f64,
    delay: f64,
    /// As [speed], without the guess that one begins with; 0: nothing was measured yet.
    measured: f64,
}

/// A stretch of the film, loaded piece by piece.
struct Place {
    start: u64,
    pieces: VecDeque<Piece>,
    /// The end of the last piece.
    asked: u64,
}

struct Piece {
    id: u64,
    line: usize,
    /// The first byte that is kept, the next one from the server, and the end.
    from: u64,
    got: u64,
    end: u64,
    /// A moment ago: when that was, and what had come. And the bytes per second before that.
    since: Option<(Instant, u64)>,
    speed: Option<f64>,
    /// From [from] on; each is full, except the last one.
    data: VecDeque<Vec<u8>>,
    task: AbortHandle,
    room: Arc<Notify>,
    /// The server was asked for it last without getting any of it.
    in_vain: bool,
}

impl Piece {
    fn new(id: u64, line: usize, from: u64, end: u64, task: AbortHandle, room: Arc<Notify>) -> Piece {
        Piece { id, line, from, got: from, end, since: None, speed: None, data: VecDeque::new(), task, room, in_vain: false }
    }

    fn left(&self) -> u64 {
        self.end - self.got
    }

    fn add(&mut self, mut part: &[u8]) {
        self.got += part.len() as u64;
        self.in_vain &= part.is_empty();
        while !part.is_empty() {
            if self.data.back().is_none_or(|b| b.len() == BLOCK) {
                let rest = self.left().saturating_add(part.len() as u64);
                self.data.push_back(Vec::with_capacity(rest.min(BLOCK as u64) as usize));
            }
            let Some(block) = self.data.back_mut() else { return };
            let (now, later) = part.split_at(part.len().min(BLOCK - block.len()));
            block.extend_from_slice(now);
            part = later;
        }
    }
}

impl Place {
    /// What is there for the player from `at` on, without a gap.
    fn ahead(&self, at: u64) -> u64 {
        let mut to = at;
        for p in &self.pieces {
            if p.from <= to && to < p.got {
                to = p.got;
            }
        }
        to - at
    }

    /// `at` is here or comes within `near` bytes.
    fn reaches(&self, at: u64, near: u64) -> bool {
        at >= self.asked && at - self.asked <= near || self.pieces.iter().any(|p| p.from <= at && at < p.end && at <= p.got.saturating_add(near))
    }

    /// Hands over at most `max` bytes from `at` on: `put` gets where each part belongs, and the part.
    fn take(&self, at: u64, max: usize, put: &mut dyn FnMut(usize, &[u8])) -> usize {
        let mut n = 0;
        for p in &self.pieces {
            while n < max && p.from <= at + n as u64 && at + (n as u64) < p.got {
                let there = (at + n as u64 - p.from) as usize;
                let part = &p.data[there / BLOCK][there % BLOCK..];
                let part = &part[..part.len().min(max - n)];
                put(n, part);
                n += part.len();
            }
        }
        n
    }

    /// The player is at `at`: what lies far behind goes.
    fn drop_before(&mut self, at: u64, behind: u64, warm: &mut [bool; LINES]) {
        let keep = if self.start == 0 && at <= START { 0 } else { at.saturating_sub(behind) };
        while self.pieces.front().is_some_and(|p| p.end <= keep) {
            if let Some(p) = self.pieces.pop_front() {
                let_go(&p, ends_soon, warm);
            }
        }
        let Some(p) = self.pieces.front_mut() else { return };
        while p.data.front().is_some_and(|block| block.len() == BLOCK && p.from + BLOCK as u64 <= keep) {
            p.data.pop_front();
            p.from += BLOCK as u64;
        }
    }

    /// Nobody reads here now: it keeps what it has, and what of the rest is to come to its end.
    fn rest(&mut self, ends: impl Fn(&Piece) -> bool, warm: &mut [bool; LINES]) {
        while let Some(mut p) = self.pieces.pop_back_if(|p| !ends(p)) {
            let_go(&p, &ends, warm);
            self.asked = p.got;
            if p.got > p.from {
                p.end = p.got;
                self.pieces.push_back(p);
                break;
            }
        }
        self.pieces.iter().for_each(|p| p.room.notify_one());
    }
}

/// Its piece is not in the list any more: what still comes is thrown away ([Film::load]), or its connection is closed.
fn let_go(p: &Piece, ends: impl Fn(&Piece) -> bool, warm: &mut [bool; LINES]) {
    if p.left() == 0 || ends(p) {
        p.room.notify_one();
    } else {
        p.task.abort();
        warm[p.line] = false;
    }
}

fn ends_soon(p: &Piece) -> bool {
    p.left() <= LET_END
}

/// One thread for all that comes: with several, each small part would wake up two of them. (In tests many films are read at
/// once, and one must not wait for the rests of another: each has its own.)
fn runtime() -> Handle {
    static RUNTIME: OnceLock<Handle> = OnceLock::new();
    if cfg!(test) { new_runtime() } else { RUNTIME.get_or_init(new_runtime).clone() }
}

fn new_runtime() -> Handle {
    let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("cannot start the tokio runtime");
    let handle = runtime.handle().clone();
    let run = move || {
        // The picture and the sound go first. (Before the rest of the core all the same: they wait for this.)
        #[cfg(target_os = "android")]
        // SAFETY: plain numbers; 0 is this thread.
        unsafe {
            libc::setpriority(libc::PRIO_PROCESS, 0, 2);
        }
        runtime.block_on(std::future::pending::<()>())
    };
    std::thread::Builder::new().name("streamdl-film".into()).spawn(run).expect("cannot start a thread");
    handle
}

fn clients() -> [Client; LINES] {
    static CLIENTS: OnceLock<[Client; LINES]> = OnceLock::new();
    CLIENTS.get_or_init(|| std::array::from_fn(|_| new_client())).clone()
}

fn new_client() -> Client {
    let builder = fastdl::net::client_builder();
    #[cfg(test)]
    let builder = builder.no_proxy();
    builder
        .http1_only()
        .no_gzip()
        .user_agent("libmpv")
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(if cfg!(target_os = "android") { 10 } else { 15 }))
        .pool_idle_timeout(Duration::from_secs(60))
        .pool_max_idle_per_host(1)
        .build()
        .expect("an HTTP client")
}

/// `addonHeadersGoTo` in PlayerRules.kt: the link's own server, and it on https.
fn may_know(home: &Url, to: &Url) -> bool {
    home.host_str() == to.host_str()
        && if home.scheme() == to.scheme() {
            home.port_or_known_default() == to.port_or_known_default()
        } else {
            home.scheme() == "http" && to.scheme() == "https" && home.port_or_known_default() == Some(80) && to.port_or_known_default() == Some(443)
        }
}

/// The servers whose links to an mkv only lead to another server: asked for the index as well, they would say the same once more.
fn leading() -> MutexGuard<'static, BTreeSet<String>> {
    static LEADING: Mutex<BTreeSet<String>> = Mutex::new(BTreeSet::new());
    LEADING.lock().unwrap_or_else(|e| e.into_inner())
}

fn server(of: &Url) -> String {
    of.origin().ascii_serialization()
}

/// "bytes 5-9/100": where it starts, and of how much.
fn content_range(headers: &HeaderMap) -> Option<(u64, Option<u64>)> {
    let (range, len) = headers.get(CONTENT_RANGE)?.to_str().ok()?.trim().strip_prefix("bytes")?.trim().split_once('/')?;
    Some((range.split_once('-')?.0.trim().parse().ok()?, len.trim().parse().ok()))
}

fn stays_open(answer: &Response) -> bool {
    answer.version() >= Version::HTTP_11 && !answer.headers().get(CONNECTION).is_some_and(|v| v.as_bytes().eq_ignore_ascii_case(b"close"))
}

/// Playlists are text, a film never is.
fn is_text(start: &[u8]) -> bool {
    !start.is_empty() && start.iter().take(512).all(|b| *b >= 32 || matches!(b, b'\t' | b'\n' | b'\r'))
}

#[derive(PartialEq, Clone, Copy, Debug)]
pub(super) enum Problem {
    /// The server said no, with this status. (One of a success: it sent something else than it was asked for.)
    Refused(u16),
    /// It could not be reached, or broke off.
    Lost,
    /// It took too long.
    Silent,
    /// It did, with something else than HTTP/1.1, or with nothing.
    Strange,
}

impl Film {
    /// Asks for the start of the film. None: not a link for this.
    pub fn new(url: &str, headers: &str, room: Room) -> Option<Arc<Film>> {
        let home = Url::parse(url).ok().filter(|u| matches!(u.scheme(), "http" | "https"))?;
        let mut all = HeaderMap::new();
        for (name, value) in headers.lines().filter_map(|l| l.split_once(':')) {
            if let (Ok(name), Ok(value)) = (HeaderName::from_bytes(name.trim().as_bytes()), HeaderValue::from_bytes(value.trim().as_bytes())) {
                all.append(name, value);
            }
        }
        // (Compressed, the places in it would be others.)
        all.insert(ACCEPT_ENCODING, HeaderValue::from_static("identity"));
        all.remove(RANGE);
        let harmless = all.iter().filter(|(name, _)| HARMLESS.contains(&name.as_str())).map(|(n, v)| (n.clone(), v.clone())).collect();
        let known = led().iter().find(|l| l.link == home && l.since.elapsed() < LED_FOR).map(|l| (l.to.clone(), l.len));
        let film = Arc::new_cyclic(|me| Film {
            me: me.clone(),
            runtime: runtime(),
            lines: clients().map(|c| (c, Default::default())),
            home,
            headers: all,
            harmless,
            state: Mutex::new(State {
                answer: Answer::Waiting,
                problem: Problem::Lost,
                problems: 0,
                waits: None,
                kind: String::new(),
                room,
                rate: 0.,
                share: Share::new(),
                looked: false,
                led: known.as_ref().map(|(_, len)| *len),
                at: known.map(|(to, _)| to),
                tale: Tale {
                    born: Instant::now(),
                    steps: 0,
                    link: Duration::ZERO,
                    answered: None,
                    first: None,
                    known: false,
                    old: false,
                    got: 0,
                    best: 0.,
                    most: 1,
                    left: 0,
                },
                len: None,
                ranges: false,
                whole: false,
                alone: false,
                alone_until: None,
                breaks: 0,
                closes: false,
                closed: false,
                index: 0,
                indexed: Index::Not,
                pos: 0,
                used: Instant::now(),
                calm: false,
                rested: None,
                last: [const { Vec::new() }; LINES],
                warm: [false; LINES],
                places: Vec::new(),
                next_id: 0,
                patience: Instant::now(),
                speed: 5e6,
                delay: 0.2,
                measured: 0.,
            }),
            moved: Condvar::new(),
        });
        film.go_to(&mut film.lock(), 0);
        Some(film)
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn wait<'a>(&self, state: MutexGuard<'a, State>) -> MutexGuard<'a, State> {
        self.moved.wait(state).unwrap_or_else(|e| e.into_inner())
    }

    /// Waits for the answer. False: it is no film, or there is none.
    #[cfg(not(target_os = "android"))]
    pub fn is_film(&self) -> bool {
        let mut s = self.lock();
        while s.answer == Answer::Waiting && !s.closed {
            s = self.wait(s);
        }
        s.answer == Answer::Film && !s.closed
    }

    #[cfg(test)]
    pub fn kept(&self) -> usize {
        self.lock().places.iter().flat_map(|p| &p.pieces).flat_map(|p| &p.data).map(Vec::len).sum()
    }

    #[cfg(not(target_os = "android"))]
    pub fn has_failed(&self) -> bool {
        let s = self.lock();
        s.answer == Answer::Failed || s.answer == Answer::Waiting && s.tale.born.elapsed() > NOBODY
    }

    #[cfg(not(target_os = "android"))]
    pub fn is_playlist(&self) -> bool {
        self.lock().answer == Answer::NotForThis
    }

    /// A new place to read at, which is in use now.
    fn go_to(&self, s: &mut State, at: u64) {
        // What is on its way comes to its end, if a new connection would need longer to be as fast: about ten trips.
        let new = s.delay * 10.;
        s.patience = Instant::now() + Duration::from_secs_f64(new);
        let cost = |line: usize| if s.is_idle(line) { if s.warm[line] { 0. } else { new } } else { s.lasts(line).min(new) };
        let line = (1..s.lines()).fold(0, |best, line| if cost(line) < cost(best) { line } else { best });
        let wait: [bool; LINES] = std::array::from_fn(|line| s.lasts(line) < new);
        s.calm = false;
        s.share.measure();
        let ends = |p: &Piece| wait[p.line] || ends_soon(p);
        while s.places.len() >= PLACES {
            s.places.remove(0).pieces.iter().for_each(|p| let_go(p, ends, &mut s.warm));
        }
        s.places.iter_mut().for_each(|p| p.rest(ends, &mut s.warm));
        s.places.push(Place { start: at, pieces: VecDeque::new(), asked: at });
        self.ask(s, line);
        self.moved.notify_all();
    }

    /// The next piece of the place in use.
    fn ask(&self, s: &mut State, line: usize) {
        let len = s.len.unwrap_or(u64::MAX);
        let size = match s.places.last() {
            // (Where each answer costs a connection: one long answer.)
            _ if s.closes => len,
            // (Who watches on and on needs one request: the server has to wait while the reserve is full. Some count requests, and some
            // links run out: what has begun goes on.)
            Some(place) if s.room.is_large() && s.share.lines == 1 && place.asked - place.start >= LONG => len,
            Some(place) if place.asked > place.start && s.room.is_large() => {
                let fits = (s.room.ahead + s.pos).saturating_sub(place.asked).min(if s.share.lines > 1 { s.part() } else { LONG });
                ((s.speed * LONG_S) as u64).min(fits).max(PIECE.start)
            }
            Some(place) if place.asked > place.start => ((s.speed * PIECE_S) as u64).clamp(PIECE.start, PIECE.end),
            Some(place) if place.start == 0 => FIRST,
            _ => PIECE.start,
        };
        let (Some(me), Some(place)) = (self.me.upgrade(), s.places.last_mut()) else { return };
        let (id, from, room, before) = (s.next_id, place.asked, Arc::new(Notify::new()), s.last[line].clone());
        let end = from.saturating_add(size).min(len);
        s.next_id += 1;
        place.asked = end;
        let task = self.runtime.spawn(me.load(id, line, from, end, room.clone(), before)).abort_handle();
        s.last[line].retain(|(_, task)| !task.is_finished());
        s.last[line].push((id, task.clone()));
        place.pieces.push_back(Piece::new(id, line, from, end, task, room));
    }

    /// Asks for more in time: when the next piece would begin to arrive, this one is at its end.
    fn load_on(&self, s: &mut State) {
        let early = ((s.speed * s.delay * 1.5) as u64).max(256 * KB);
        while let (Some(place), Some(len)) = (s.places.last(), s.len) {
            let looks = place.start == 0 && s.pos < LOOK && place.asked > LOOK && !(s.looked && s.room.is_large());
            // (It waits for the index, which comes by itself.)
            let elsewhere = s.pos > place.asked.saturating_add(PIECE.start);
            let left: u64 = place.pieces.iter().map(Piece::left).sum();
            let busy = match s.share.lines {
                1 => left > early,
                n => place.pieces.iter().filter(|p| p.left() > early).count() >= n,
            };
            if !s.ranges || looks || elsewhere || place.asked >= len || busy {
                return;
            }
            let full = if s.room.is_large() { place.asked + s.part() > s.pos + s.room.ahead } else { place.ahead(s.pos) >= s.room.ahead };
            if full {
                // (What comes from now on says nothing about the line; and it was fast enough.)
                s.share.before = None;
                return s.share.measure();
            }
            // A new connection beside a fast one stays slow as long as that one fills the line: it is made when there is time.
            let idle = |line: &usize| s.is_idle(*line);
            let makes = left == 0 || s.calm || s.share.lines > 1;
            let line = (0..s.lines()).find(|line| idle(line) && s.warm[*line]).or((0..s.lines()).find(idle).filter(|_| makes));
            match line {
                Some(line) if !s.alone || (0..LINES).all(|line| idle(&line)) => self.ask(s, line),
                _ => return,
            }
        }
    }

    /// Loads one piece, however often the server has to be asked for it.
    async fn load(self: Arc<Self>, id: u64, line: usize, mut from: u64, mut end: u64, room: Arc<Notify>, before: Vec<(u64, AbortHandle)>) {
        // (The one before it on this connection may only just have ended.)
        let patience = self.lock().patience.max(Instant::now() + 2 * MOMENT);
        let free = tokio::time::timeout_at(patience.into(), self.lines[line].1.lock()).await.ok();
        let _one = match free {
            Some(one) => one,
            None => {
                // Nothing comes any more there.
                for (id, task) in before {
                    task.abort();
                    self.stops_here(id);
                }
                self.lock().warm[line] = false;
                self.lines[line].1.lock().await
            }
        };
        let shortly = Duration::from_millis(250);
        let mut pause = shortly;
        'piece: while from < end {
            let asked = Instant::now();
            let first = from;
            let mut tell = true;
            // A connection from before can be stuck, in a line that was gone for a moment: a new one is not.
            let (warm, soon) = {
                let s = self.lock();
                (s.warm[line], Duration::from_secs_f64((s.delay * 8.).clamp(1.5, 12.)))
            };
            let mut answer = self.request(line, from, end, warm, if warm { soon } else if self.lock().answer == Answer::Waiting { FIRST_SILENCE } else { 2 * SILENCE }).await;
            if warm && matches!(answer, Err(Problem::Lost | Problem::Silent | Problem::Strange)) {
                self.lock().warm[line] = false;
                answer = self.request(line, from, end, false, 2 * SILENCE).await;
            }
            match answer {
                Ok(mut answer) => {
                    let stays = stays_open(&answer);
                    let begun = Instant::now();
                    let mut waited = false;
                    match self.begins(id, &mut answer, &mut end).await {
                        Some(part) => from += self.arrived(id, part),
                        None => return,
                    }
                    self.learn(|s| &mut s.delay, (begun - asked).as_secs_f64(), asked);
                    let (mut portion, mut rests) = (from, 0);
                    while from < end {
                        if from - portion >= PORTION && self.lock().calm {
                            waited = true;
                            self.rest();
                            portion = from;
                        }
                        if self.is_full(id) {
                            waited = true;
                            // (After a while nothing more fits into the system's part, and nothing wakes this up. And while the
                            // player waits for another piece, that one needs the thread.)
                            rests += 1;
                            if rests < 40 && self.lock().calm { self.rest() } else { room.notified().await }
                            continue;
                        }
                        rests = 0;
                        let Some(part) = self.next_part(&mut answer).await else { break };
                        from += self.arrived(id, part);
                        end = self.end_of(id).map_or(end, |now| now.min(end));
                        if from < end && self.is_late(id) {
                            self.lock().warm[line] = false;
                            return self.stops_here(id);
                        }
                        if from < end && self.is_stuck(id, from - first, begun) {
                            if self.leave(id, line, (from - first) as f64 / begun.elapsed().as_secs_f64()) {
                                pause = shortly;
                                continue 'piece;
                            }
                            return;
                        }
                    }
                    let took = begun.elapsed().as_secs_f64();
                    if self.ends_here(id, from) {
                        return;
                    }
                    if from == first {
                        self.lock().problem = Problem::Lost;
                    }
                    if from < end && !waited {
                        // (Some servers end the first connection for the second.)
                        let mut s = self.lock();
                        if !s.alone && s.others(id) {
                            s.alone = true;
                            s.breaks += 1;
                            // (Or the network was gone for a moment. On a computer this one is enough for the film: it stays so.)
                            s.alone_until = s.room.is_large().then(|| Instant::now() + s.room.trial * NOT_WORTH * s.breaks);
                        }
                    } else if from >= end && stays && matches!(tokio::time::timeout(SILENCE, answer.chunk()).await, Ok(Ok(None))) {
                        self.is_warm(line);
                    }
                    if !waited && from - first >= 512 * KB && took > 0. {
                        let speed = (from - first) as f64 / took;
                        self.learn(|s| &mut s.speed, speed, begun);
                        self.learn(|s| &mut s.measured, speed, begun);
                    }
                }
                Err(problem) => {
                    // (It may only not have noticed yet that the connection before this one has ended.)
                    tell = pause > 2 * shortly || !matches!(problem, Problem::Refused(429 | 503));
                    let mut s = self.lock();
                    s.problem = problem;
                    // (Refused beside the index, also if that was no use and is gone already.)
                    let index = s.places.len() > 1 || s.indexed == Index::Due && !s.alone;
                    if matches!(problem, Problem::Refused(_)) && (s.others(id) || s.answer == Answer::Waiting && index) {
                        (s.alone, s.alone_until) = (true, None);
                        (s.share.lines, s.share.before) = (1, None);
                        tell = pause > 2 * shortly && s.in_vain(id);
                    } else if s.answer == Answer::Waiting {
                        s.answer = if matches!(problem, Problem::Strange) { Answer::NotForThis } else { Answer::Failed };
                        drop(s);
                        return self.moved.notify_all();
                    }
                }
            }
            if from == first {
                {
                    let mut s = self.lock();
                    s.problems += u32::from(tell);
                    if let Some(piece) = s.piece(id) {
                        piece.in_vain = true;
                    }
                }
                self.moved.notify_all();
                // (Who waits for this may ask for it at once.)
                let asked = tokio::time::timeout(pause, room.notified()).await.is_ok();
                // (Nobody reads: the player is paused. It wakes this up.)
                let most = if self.lock().is_unused() { 60 } else { 4 };
                pause = if asked { shortly } else { (pause * 2).min(Duration::from_secs(most)) };
            } else {
                pause = shortly;
            }
            if from < end && !self.is_wanted(id) {
                return;
            }
        }
    }

    /// The first bytes of an answer. None: this is not a film.
    async fn begins(&self, id: u64, answer: &mut Response, end: &mut u64) -> Option<bytes::Bytes> {
        let part = tokio::time::timeout(SILENCE, answer.chunk()).await.ok().and_then(Result::ok).flatten().unwrap_or_default();
        let mut s = self.lock();
        if s.answer != Answer::Waiting {
            return Some(part);
        }
        s.tale.first = Some(s.tale.born.elapsed());
        let headers = answer.headers();
        let length = headers.get(CONTENT_LENGTH).and_then(|v| v.to_str().ok()?.parse().ok());
        if answer.status() == StatusCode::PARTIAL_CONTENT {
            s.len = content_range(headers).and_then(|(_, len)| len);
            s.ranges = s.len.is_some();
        } else {
            // All of it, however little was asked for.
            s.len = length;
            s.ranges = length.is_some() && headers.get(ACCEPT_RANGES).is_some_and(|v| v.as_bytes().eq_ignore_ascii_case(b"bytes"));
        }
        s.closes = !stays_open(answer);
        s.kind = headers.get(CONTENT_TYPE).and_then(|v| v.to_str().ok()).unwrap_or_default().to_owned();
        let whole = answer.status() != StatusCode::PARTIAL_CONTENT;
        s.whole = whole;
        let len = s.len;
        // (A part of nobody knows how much: the rest would never be asked for. Compressed: the places in it are others.)
        let strange = !whole && len.is_none() || headers.get(CONTENT_ENCODING).is_some_and(|v| !v.as_bytes().eq_ignore_ascii_case(b"identity"));
        let is_list = fastdl::live::not_a_file(headers, Some(1)).is_some() || is_text(&part);
        s.answer = if strange || is_list { Answer::NotForThis } else { Answer::Film };
        if let Some(place) = s.places.last_mut() {
            if let Some(piece) = place.pieces.iter_mut().find(|p| p.id == id) {
                piece.end = if whole { len.unwrap_or(u64::MAX) } else { piece.end.min(len.unwrap_or(piece.end)) };
                (*end, place.asked) = (piece.end, piece.end);
            }
        }
        let film = s.answer == Answer::Film;
        // (Its address did not say that it is an mkv.)
        let late = film && s.room.is_large() && s.ranges && s.indexed == Index::Not && !s.alone && part.starts_with(&MKV);
        if let Some(at) = s.at.clone().filter(|_| late && len.is_some_and(|len| len > FIRST + INDEX)) {
            self.ask_index(&mut s, at, None);
        }
        self.ask_index_again(&mut s);
        self.remember(&s);
        drop(s);
        self.moved.notify_all();
        film.then_some(part)
    }

    /// Where the link has led to, for the next time.
    fn remember(&self, s: &State) {
        let (Some(at), Some(len)) = (&s.at, s.len) else { return };
        if *at != self.home && s.answer == Answer::Film && s.ranges && !s.whole && len >= LED_LEAST {
            forget(&self.home);
            let mut led = led();
            led.truncate(LED_MOST - 1);
            led.push_front(Led { link: self.home.clone(), to: at.clone(), len, since: Instant::now() });
        }
    }

    /// One answer with the bytes from `from` on, from wherever the link leads.
    /// `warm`: over a connection from before, of which nobody knows whether it still works.
    async fn request(&self, line: usize, from: u64, end: u64, warm: bool, limit: Duration) -> Result<Response, Problem> {
        let (known, led) = {
            let s = self.lock();
            (s.at.clone(), s.led)
        };
        if let Some(at) = known {
            let mut answer = self.follow(line, at.clone(), from, end, if led.is_some() { limit.min(LED_SILENCE) } else { limit }).await;
            if let Some(len) = led {
                let same = |a: &Response| content_range(a.headers()).is_some_and(|(_, there)| there == Some(len));
                answer = answer.and_then(|a| if same(&a) { Ok(a) } else { Err(Problem::Refused(a.status().as_u16())) });
                let mut s = self.lock();
                s.led = None;
                (s.tale.known, s.tale.old) = (answer.is_ok(), answer.is_err());
                if s.tale.old {
                    s.tale.answered = None;
                }
            }
            if answer.is_err() {
                forget(&self.home);
            }
            match answer {
                // Such addresses run out, and some are good for once only: the link leads to a new one.
                Err(Problem::Refused(_)) if self.lock().at.take().is_some_and(|at| at != self.home) => {}
                // That server is gone: the link may lead to another one now. (On a computer one that was there is asked again as before.)
                Err(_) if !warm && at != self.home && (led.is_some() || self.lock().room.is_large()) => {
                    let mut s = self.lock();
                    if s.at.as_ref() == Some(&at) {
                        s.at = None;
                    }
                }
                done => return done,
            }
        }
        let answer = self.follow(line, self.home.clone(), from, end, limit).await;
        if answer.is_ok() {
            // (Before the first answer has begun nothing is known of the film: then it is remembered there.)
            self.remember(&self.lock());
        }
        answer
    }

    async fn follow(&self, line: usize, mut to: Url, from: u64, end: u64, limit: Duration) -> Result<Response, Problem> {
        for _ in 0..=MAX_REDIRECTS {
            // (Where a link leads to, the address may say nothing.)
            let is_mkv = to.path().ends_with(".mkv") || self.lock().indexed == Index::Due;
            if from == 0 && is_mkv {
                let mut s = self.lock();
                if s.answer == Answer::Waiting && !s.alone {
                    if leading().contains(&server(&to)) { s.indexed = Index::Due } else { self.ask_index(&mut s, to.clone(), None) }
                }
            }
            let answer = self.send(line, &to, format!("bytes={from}-{}", end - 1), limit).await?;
            let status = answer.status();
            if status.is_redirection() {
                let next = answer.headers().get(LOCATION).and_then(|v| to.join(std::str::from_utf8(v.as_bytes()).ok()?).ok());
                let next = next.filter(|u| matches!(u.scheme(), "http" | "https")).ok_or(Problem::Refused(status.as_u16()))?;
                {
                    let mut s = self.lock();
                    if s.tale.answered.is_none() {
                        s.tale.steps += 1;
                        s.tale.link = s.tale.born.elapsed();
                    }
                }
                if is_mkv && next.origin() != to.origin() {
                    leading().insert(server(&to));
                }
                to = next;
                continue;
            }
            let right = match status {
                StatusCode::PARTIAL_CONTENT => content_range(answer.headers()).map_or(from == 0, |(start, _)| start == from),
                _ => status.is_success() && from == 0,
            };
            if !right {
                return Err(Problem::Refused(status.as_u16()));
            }
            if is_mkv {
                // (Some have only a part of their films elsewhere.)
                leading().remove(&server(&to));
            }
            let mut s = self.lock();
            s.at = Some(to);
            if s.tale.answered.is_none() {
                s.tale.answered = Some(s.tale.born.elapsed());
            }
            return Ok(answer);
        }
        // (It may want its cookies back.)
        Err(Problem::Strange)
    }

    async fn send(&self, line: usize, to: &Url, range: String, limit: Duration) -> Result<Response, Problem> {
        let headers = if may_know(&self.home, to) { &self.headers } else { &self.harmless };
        let sent = self.lines[line].0.get(to.clone()).headers(headers.clone()).header(RANGE, range).send();
        tokio::time::timeout(limit, sent).await.map_err(|_| Problem::Silent)?.map_err(|e| match () {
            _ if e.is_timeout() => Problem::Silent,
            _ if e.is_connect() => Problem::Lost,
            _ => Problem::Strange,
        })
    }

    /// `len`: how long the film is, if that is to be said to the server.
    fn ask_index(&self, s: &mut State, at: Url, len: Option<u64>) {
        let Some(me) = self.me.upgrade() else { return };
        s.index += 1;
        s.indexed = if len.is_some() { Index::Placed } else { Index::Last };
        let (tell, handle) = tokio::sync::oneshot::channel();
        let _ = tell.send(self.runtime.spawn(me.load_index(at, len, s.led, handle)).abort_handle());
    }

    /// By its place, where that is due: what every server understands that sends parts at all. Once only, and not beside the start where that is refused.
    fn ask_index_again(&self, s: &mut State) {
        let (Some(at), Some(len)) = (s.at.clone(), s.len.filter(|len| *len > FIRST + INDEX)) else { return };
        // (With two places it is there, or the player has asked for it itself.)
        let helps = s.answer == Answer::Film && s.ranges && !s.whole && !s.alone && !s.closed && s.places.len() < PLACES;
        if helps && s.indexed == Index::Due && s.index == 0 {
            self.ask_index(s, at, Some(len));
        }
    }

    /// The last part of the film. (If this does not work, the player asks for it when it needs it.)
    /// `led`: `at` is only known from before, when the film was this long.
    async fn load_index(self: Arc<Self>, at: Url, len: Option<u64>, led: Option<u64>, handle: tokio::sync::oneshot::Receiver<AbortHandle>) {
        let _one = self.lines[1].1.lock().await;
        let range = len.map_or(format!("bytes=-{INDEX}"), |len| format!("bytes={}-{}", len - INDEX, len - 1));
        let answer = self.send(1, &at, range, if led.is_some() { LED_SILENCE } else { 2 * SILENCE }).await.ok();
        let status = answer.as_ref().map(Response::status);
        let answer = answer.filter(|a| a.status() == StatusCode::PARTIAL_CONTENT);
        // (Some send all of the film instead.)
        let place = answer.as_ref().and_then(|a| content_range(a.headers())).and_then(|(from, len)| Some((from, len?))).filter(|(from, end)| end.checked_sub(*from).is_some_and(|n| n <= INDEX) && led.is_none_or(|len| len == *end));
        // (Whoever refuses it for another reason may do so because of the start beside it: that one is not asked again.)
        let strange = place.is_none() && status.is_some_and(|s| s.is_success() || s.is_redirection() || matches!(s.as_u16(), 400 | 416 | 501));
        let handle = handle.await;
        let id = {
            let mut s = self.lock();
            s.index -= 1;
            let id = s.next_id;
            s.next_id += 1;
            if let (Some((from, end)), Ok(task), false) = (place, handle, s.closed || s.places.len() >= PLACES) {
                let piece = Piece::new(id, 1, from, end, task, Arc::new(Notify::new()));
                s.places.insert(0, Place { start: from, pieces: [piece].into(), asked: end });
            }
            // (Where the link leads on, it may be on its way from there.)
            if strange && s.indexed == Index::Last && s.index == 0 {
                s.indexed = Index::Due;
            }
            self.ask_index_again(&mut s);
            id
        };
        self.moved.notify_all();
        let Some(mut answer) = answer.filter(|_| self.is_wanted(id)) else { return };
        let stays = stays_open(&answer);
        let mut n = 0;
        while let Ok(Ok(Some(part))) = tokio::time::timeout(SILENCE, answer.chunk()).await {
            n += self.arrived(id, part);
            if n > INDEX {
                return self.stops_here(id);
            }
        }
        self.stops_here(id);
        if stays {
            self.is_warm(1);
        }
    }

    /// What has come of an answer. None: it broke off, or nothing came for long.
    async fn next_part(&self, answer: &mut Response) -> Option<bytes::Bytes> {
        let mut part = std::pin::pin!(answer.chunk());
        let there = std::future::poll_fn(|cx| std::task::Poll::Ready(part.as_mut().poll(cx))).await;
        if let std::task::Poll::Ready(part) = there {
            return part.ok().flatten();
        }
        if self.can_gather() {
            std::thread::sleep(GATHER);
        }
        tokio::time::timeout(SILENCE, part).await.ok()?.ok().flatten()
    }

    /// There is a large reserve to fill, and the player has more than the first of what it jumped to: the rest can come in larger parts.
    fn can_gather(&self) -> bool {
        let s = self.lock();
        let enough = ENOUGH.max((s.rate * ENOUGH_S) as u64);
        s.room.is_large() && s.places.last().is_some_and(|p| s.pos + p.ahead(s.pos) >= p.start + enough)
    }

    /// The whole thread sleeps, unless the player needs something: asleep in the runtime, each packet would wake it up.
    fn rest(&self) {
        let s = self.lock();
        if s.calm && !s.closed {
            let (mut s, _) = self.moved.wait_timeout(s, REST).unwrap_or_else(|e| e.into_inner());
            s.rested = Some(Instant::now());
        }
    }

    /// `since`: when the measuring began.
    fn learn(&self, what: impl Fn(&mut State) -> &mut f64, new: f64, since: Instant) {
        let mut s = self.lock();
        if s.rested.is_none_or(|at| at < since) {
            let value = what(&mut s);
            *value = if *value == 0. { new } else { (*value + new) / 2. };
        }
    }

    /// Returns how many bytes that were.
    fn arrived(&self, id: u64, part: bytes::Bytes) -> u64 {
        let n = part.len() as u64;
        let mut s = self.lock();
        s.tale.got += n;
        if s.share.since <= Instant::now() {
            if s.share.got == 0 {
                s.share.since = Instant::now();
            }
            s.share.got += n;
        }
        if let Some(piece) = s.piece(id) {
            let (since, at) = *piece.since.get_or_insert((Instant::now(), piece.got));
            // (A server may send more than it was asked for.)
            piece.add(&part[..piece.left().min(n) as usize]);
            if since.elapsed() >= MOMENT {
                piece.speed = Some((piece.got - at) as f64 / since.elapsed().as_secs_f64());
                piece.since = Some((Instant::now(), piece.got));
            }
            // (What was refused beside this one can be had now.)
            if piece.left() == 0 && s.alone {
                s.wake();
            }
            // (The player takes nothing while its own part is full: this goes on by itself.)
            if s.shares() || s.room.is_large() {
                self.load_on(&mut s);
            }
            s.fits();
            drop(s);
            self.moved.notify_all();
        }
        n
    }

    /// The player has enough for now. (What it reads next is never held up by what comes after it.)
    fn is_full(&self, id: u64) -> bool {
        let s = &mut *self.lock();
        // (What still comes for another place is to end soon.)
        let (pos, most) = (s.pos, s.room.ahead);
        let Some(place) = s.places.last_mut() else { return false };
        let to = pos + place.ahead(pos);
        let Some(piece) = place.pieces.iter_mut().find(|p| p.id == id) else { return false };
        // (One that lies behind a gap has a limit of its own: it must not hold up the one that fills it.)
        let behind_gap = piece.from > to;
        let kept = if behind_gap { piece.got - piece.from } else { piece.got.min(to).saturating_sub(pos) };
        if kept < most {
            return false;
        }
        // (How fast it comes is measured anew when it goes on.)
        piece.since = None;
        s.calm |= !behind_gap;
        if !behind_gap && s.room.is_large() {
            // (This says nothing about the line; and it was fast enough.)
            s.share.before = None;
            s.share.measure();
        }
        true
    }

    /// No more comes for this piece: the player has to ask for the rest. (If there is none, what comes after it stays.)
    fn stops_here(&self, id: u64) {
        let mut s = self.lock();
        for place in &mut s.places {
            if let Some(i) = place.pieces.iter().position(|p| p.id == id && p.left() > 0) {
                place.pieces.truncate(i + 1);
                place.asked = place.pieces[i].got;
                place.pieces[i].end = place.asked;
            }
        }
        drop(s);
        self.moved.notify_all();
    }

    /// A server that sends all or nothing has sent what there is.
    fn ends_here(&self, id: u64, at: u64) -> bool {
        let mut s = self.lock();
        if s.ranges {
            return false;
        }
        s.len = Some(at);
        if let Some(piece) = s.piece(id) {
            piece.end = piece.got;
        }
        drop(s);
        self.moved.notify_all();
        true
    }

    /// A connection has brought all it was asked for.
    fn is_warm(&self, line: usize) {
        let mut s = self.lock();
        s.warm[line] = true;
        if s.room.is_large() {
            self.load_on(&mut s);
        }
        drop(s);
        self.moved.notify_all();
    }

    /// The line has become so slow that this piece holds up what is needed now.
    fn is_late(&self, id: u64) -> bool {
        let s = self.lock();
        !s.places.last().is_some_and(|p| p.pieces.iter().any(|p| p.id == id)) && Instant::now() > s.patience
    }

    /// `got`: what has come since the answer `begun`.
    fn is_stuck(&self, id: u64, got: u64, begun: Instant) -> bool {
        let s = self.lock();
        let took = begun.elapsed();
        if s.calm || s.alone || s.closes || !s.ranges || took < STUCK_FOR.max(Duration::from_secs_f64(s.delay * 10.)) {
            return false;
        }
        let Some(place) = s.places.last() else { return false };
        // (Or what comes after it is on its way already, and the player gets to this one first.)
        let next = place.pieces.iter().find(|p| p.left() > 0).filter(|p| p.id == id);
        let Some(piece) = next.or(place.pieces.back()).filter(|p| p.id == id && p.left() > LET_END) else { return false };
        // (Twice as fast as the film is fast enough, whatever the line can do.)
        let slow = if s.rate > 0. { (s.measured * STUCK).min(s.rate * 2.) } else { s.measured * STUCK };
        let little = ENOUGH.max((s.rate * 2.) as u64);
        (got as f64) < slow * took.as_secs_f64() && piece.speed.is_some_and(|now| now < slow) && place.ahead(s.pos) < little
    }

    /// Another connection is asked for the rest of this piece. True: a new one in place of this. (The others bring what comes after the piece.)
    fn leave(&self, id: u64, line: usize, speed: f64) -> bool {
        let is_between = self.lock().places.last().is_some_and(|p| p.pieces.iter().rev().skip(1).any(|p| p.id == id));
        if !is_between {
            self.stops_here(id);
        }
        // (The next time the link may lead to a better server.)
        forget(&self.home);
        let mut s = self.lock();
        s.tale.left += 1;
        s.warm[line] = false;
        // (If it is the whole line that has become slow, that is known after two or three.)
        s.speed = (s.speed + speed) / 2.;
        s.measured = (s.measured + speed) / 2.;
        if !is_between {
            self.load_on(&mut s);
        }
        is_between
    }

    /// Where a piece ends now: it can be cut while it comes ([State::cut]).
    fn end_of(&self, id: u64) -> Option<u64> {
        self.lock().piece(id).map(|p| p.end)
    }

    fn is_wanted(&self, id: u64) -> bool {
        self.lock().piece(id).is_some()
    }
}

impl State {
    /// So many connections are used: the one that is free next loads the next piece, or the index.
    fn lines(&self) -> usize {
        self.share.lines.max(2)
    }

    /// The largest piece in a large reserve where several come at once: there is one for each connection, and the next.
    fn part(&self) -> u64 {
        (self.room.ahead / (self.share.lines as u64 + 1)).clamp(PIECE.start, PIECE.end)
    }

    /// Looks from time to time whether more connections are needed, and whether the last one helped. True: there is one more now.
    fn shares(&mut self) -> bool {
        let took = self.share.since.elapsed();
        let ahead = self.places.last().map_or(0, |p| p.ahead(self.pos));
        // (There is no time for a long look where the player is about to stop.)
        let dry = self.share.before.is_none() && (ahead as f64) < self.rate / 2.;
        if took < if dry { self.room.trial / 2 } else { self.room.trial } {
            return false;
        }
        let speed = self.share.got as f64 / took.as_secs_f64();
        self.tale.best = self.tale.best.max(speed);
        if self.alone_until.is_some_and(|t| Instant::now() > t) {
            (self.alone, self.alone_until) = (false, None);
        }
        let may = self.ranges && !self.alone && !self.closes;
        let low = ahead < self.room.ahead / 4;
        self.share.measure();
        let more = self.share.judge(speed, may && low && speed < self.rate * TIGHT, Instant::now(), self.room.trial);
        if more {
            self.tale.most = self.tale.most.max(self.share.lines);
            self.cut();
            // (It begins slowly, or with what the server had ready.)
            self.share.since += self.room.trial / 2;
        }
        more
    }

    /// The one long answer ends soon: what comes after it is for the others, too.
    fn cut(&mut self) {
        let part = self.part();
        let Some(place) = self.places.last_mut() else { return };
        if let Some(p) = place.pieces.back_mut().filter(|p| p.left() > LONG) {
            p.end = p.got + part;
            place.asked = p.end;
        }
    }

    /// Each answer that waits looks again whether it may go on.
    fn wake(&self) {
        self.places.iter().flat_map(|p| &p.pieces).filter(|p| p.left() > 0).for_each(|p| p.room.notify_one());
    }

    fn piece(&mut self, id: u64) -> Option<&mut Piece> {
        self.places.iter_mut().flat_map(|p| &mut p.pieces).find(|p| p.id == id)
    }

    fn on(&self, line: usize) -> impl Iterator<Item = &Piece> {
        self.places.iter().flat_map(|p| &p.pieces).filter(move |p| p.line == line && p.left() > 0)
    }

    fn is_idle(&self, line: usize) -> bool {
        self.on(line).next().is_none() && (line != 1 || self.index == 0)
    }

    /// In how many seconds this connection has brought what is on its way.
    fn lasts(&self, line: usize) -> f64 {
        let lasts = |p: &Piece| {
            // (What it brought while the player had enough says nothing.)
            let speed = match p.since {
                Some((since, at)) if !self.calm && since.elapsed() > MOMENT * 3 / 2 => (p.got - at) as f64 / since.elapsed().as_secs_f64(),
                _ if self.calm => self.speed,
                _ => p.speed.unwrap_or(self.speed),
            };
            p.left() as f64 / speed.max(1.)
        };
        self.on(line).map(lasts).sum()
    }

    fn is_unused(&self) -> bool {
        self.room.is_large() && self.used.elapsed() > UNUSED
    }

    /// None of the other pieces comes either.
    fn in_vain(&self, id: u64) -> bool {
        self.places.iter().flat_map(|p| &p.pieces).all(|p| p.id == id || p.left() == 0 || p.in_vain)
    }

    /// The place before the one in use keeps what it has only as long as both have room. (In a small one it has little.)
    fn fits(&mut self) {
        let kept = |p: &Place| p.pieces.iter().map(|p| p.got - p.from).sum::<u64>();
        let most = self.room.ahead + self.room.behind;
        if self.room.is_large() && self.places.len() > 1 && kept(&self.places[0]) > Room::SMALL.ahead + Room::SMALL.behind && self.places.iter().map(kept).sum::<u64>() > most {
            let old = self.places.remove(0);
            old.pieces.iter().for_each(|p| let_go(p, ends_soon, &mut self.warm));
        }
    }

    /// Something else is on its way beside this piece.
    fn others(&self, id: u64) -> bool {
        self.index > 0 || self.places.iter().flat_map(|p| &p.pieces).any(|p| p.id != id && p.left() > 0)
    }
}

/// What a read has brought.
#[derive(PartialEq, Debug)]
pub(super) enum Read {
    Bytes(usize),
    End,
    /// Nothing yet.
    Waits,
    /// Nothing, and since the player waits for it the server was asked in vain. It is asked again all the same.
    Failed(Problem),
    /// It is closed, or cannot be read from there.
    Over,
}

impl Film {
    /// Waits for the first answer, at most until then.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn answer(&self, until: Instant) -> (Answer, Problem) {
        let mut s = self.lock();
        while s.answer == Answer::Waiting && !s.closed && Instant::now() < until {
            s = self.wait_until(s, Some(until));
        }
        (if s.closed { Answer::Failed } else { s.answer }, s.problem)
    }

    /// It sends any part of the film, and has done so.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn sends_parts(&self) -> bool {
        let s = self.lock();
        s.ranges && !s.whole
    }

    /// Where the link has led to, and what the server calls the film.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn about(&self) -> (String, String) {
        let s = self.lock();
        (s.at.as_ref().unwrap_or(&self.home).to_string(), s.kind.clone())
    }

    /// How long the film is, in seconds: how fast it has to come follows from that.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn lasts(&self, secs: f64) {
        let mut s = self.lock();
        s.rate = s.len.filter(|_| secs > 0.).map_or(0., |len| len as f64 / secs);
    }

    /// How many times faster than the film plays its bytes came in, over one connection. 0: nothing was measured yet, or nobody knows how fast it plays.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn pace(&self) -> f64 {
        let s = self.lock();
        if s.rate > 0. { s.measured / s.rate } else { 0. }
    }

    /// In one line, for the log: how long the link took, then the server, how fast the film comes, and what went wrong. No address, no name.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn tale(&self) -> String {
        let s = self.lock();
        let (t, ms) = (&s.tale, |d: Duration| d.as_millis());
        let link = match t.steps {
            _ if t.known => "link known from before".to_owned(),
            0 => "no link before it".to_owned(),
            n => format!("link {} ms ({n} on)", ms(t.link)),
        };
        let old = if t.old { ", what was known of it was old" } else { "" };
        let start = match (t.answered, t.first) {
            (Some(answered), Some(first)) => format!("server {} ms, first bytes {} ms", ms(answered.saturating_sub(t.link)), ms(first.saturating_sub(answered))),
            (Some(answered), None) => format!("server {} ms, no bytes", ms(answered.saturating_sub(t.link))),
            _ => format!("no answer in {} ms", ms(t.born.elapsed())),
        };
        let mbit = |bytes: f64| bytes * 8. / 1e6;
        format!(
            "{link}{old}, {start}; {:.0} Mbit/s, at best {:.0}, needs {:.0}; {} at once, {} stuck, {} problems, {} MB",
            mbit(s.measured), mbit(t.best.max(s.measured)), mbit(s.rate), t.most, t.left, s.problems, t.got / MB,
        )
    }

    /// There is as much for the player as it plays in `secs`, or as much as can be. (Also where nobody knows how much that is.)
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn holds(&self, secs: f64) -> bool {
        let s = self.lock();
        let ahead = s.places.last().map_or(0, |p| p.ahead(s.pos));
        ahead as f64 >= secs * s.rate || ahead >= s.room.ahead / 2 || s.len.is_some_and(|len| s.pos + ahead >= len)
    }

    #[cfg(test)]
    pub fn ahead(&self) -> u64 {
        let s = self.lock();
        s.places.last().map_or(0, |p| p.ahead(s.pos))
    }

    #[cfg(test)]
    pub fn alone(&self) -> bool {
        self.lock().alone
    }

    #[cfg(test)]
    pub fn at(&self) -> u64 {
        self.lock().pos
    }

    /// There is more memory for the film now, or less: then what is needed last goes at once.
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub fn set_room(&self, room: Room) {
        let mut s = self.lock();
        s.room = room;
        s.wake();
        let State { places, warm, pos, .. } = &mut *s;
        if let Some(mut place) = places.pop() {
            place.drop_before(*pos, room.behind, warm);
            while let Some(p) = place.pieces.pop_back_if(|p| p.from > *pos + room.ahead) {
                let_go(&p, |_| false, warm);
                place.asked = p.from;
            }
            let to = *pos + room.ahead;
            if let Some(p) = place.pieces.back_mut().filter(|p| p.got > to) {
                let_go(p, |_| false, warm);
                p.data.truncate((to - p.from).div_ceil(BLOCK as u64) as usize);
                p.got = p.from + p.data.iter().map(|b| b.len() as u64).sum::<u64>();
                (p.end, place.asked) = (p.got, p.got);
            }
            places.push(place);
        }
        s.fits();
        self.load_on(&mut s);
    }

    fn wait_until<'a>(&self, state: MutexGuard<'a, State>, until: Option<Instant>) -> MutexGuard<'a, State> {
        match until {
            None => self.wait(state),
            Some(until) => self.moved.wait_timeout(state, until.saturating_duration_since(Instant::now())).unwrap_or_else(|e| e.into_inner()).0,
        }
    }

    /// Hands at most `max` bytes from `at` on (none: from where the last ones ended) to `put`, once there are some or it is `until`.
    pub fn read_at(&self, at: Option<u64>, max: usize, until: Option<Instant>, put: &mut dyn FnMut(usize, &[u8])) -> Read {
        let mut s = self.lock();
        if s.is_unused() {
            s.wake();
        }
        s.used = Instant::now();
        loop {
            if s.closed {
                return Read::Over;
            }
            let at = at.unwrap_or(s.pos);
            if at != s.pos {
                (s.pos, s.waits) = (at, None);
                s.wake();
            }
            if max == 0 || s.len.is_some_and(|len| at >= len) {
                return Read::End;
            }
            // (No more than a piece: one that ends far before this place would be dropped as soon as it was asked for.)
            let near = ((s.speed * s.delay) as u64).clamp(256 * KB, PIECE.start);
            match s.places.iter().rposition(|p| p.reaches(at, near)) {
                Some(i) if i + 1 == s.places.len() => {}
                Some(i) => {
                    let place = s.places.remove(i);
                    s.patience = Instant::now() + Duration::from_secs_f64(s.delay * 10.);
                    s.looked = true;
                    let State { places, warm, .. } = &mut *s;
                    places.iter_mut().for_each(|p| p.rest(ends_soon, warm));
                    s.places.push(place);
                }
                None if s.index > 0 && s.len.is_some_and(|len| len - at <= INDEX) => {
                    if until.is_some_and(|t| Instant::now() >= t) {
                        return Read::Waits;
                    }
                    s = self.wait_until(s, until);
                    continue;
                }
                None if s.ranges => self.go_to(&mut s, at),
                None => return Read::Over,
            }
            let mut n = 0;
            let (behind, again) = (s.room.behind, s.room.again(s.rate));
            let State { places, warm, .. } = &mut *s;
            if let Some(place) = places.last_mut() {
                n = place.take(at, max, put);
                place.drop_before(at, behind, warm);
                // (Once: each time would wake up the other thread.)
                if place.ahead(at + n as u64) < again && place.ahead(at) >= again {
                    place.pieces.iter().for_each(|p| p.room.notify_one());
                }
            }
            s.pos += n as u64;
            self.load_on(&mut s);
            if n > 0 {
                s.waits = None;
                return Read::Bytes(n);
            }
            if std::mem::take(&mut s.calm) {
                self.moved.notify_all();
            }
            let known = match s.waits {
                Some(known) => known,
                None => {
                    // It may be resting after a try in vain: the network can be back. (Not those after it: they may be refused beside this one.)
                    s.places.last().into_iter().flat_map(|p| &p.pieces).filter(|p| p.left() > 0 && p.from <= at && at < p.end).for_each(|p| p.room.notify_one());
                    s.waits = Some(s.problems);
                    s.problems
                }
            };
            if s.problems != known {
                s.waits = if until.is_some() { None } else { Some(s.problems) };
                if until.is_some() {
                    return Read::Failed(s.problem);
                }
            }
            if until.is_some_and(|t| Instant::now() >= t) {
                return Read::Waits;
            }
            s = self.wait_until(s, until);
        }
    }

    #[cfg(not(target_os = "android"))]
    pub fn jumps(&self) -> bool {
        self.lock().ranges
    }

    pub fn len(&self) -> Option<u64> {
        self.lock().len
    }

    /// What waits for it ends at once, and all it has kept is gone.
    pub fn cancel(&self) {
        let mut s = self.lock();
        s.closed = true;
        s.places.drain(..).flat_map(|p| p.pieces).for_each(|p| p.task.abort());
        self.moved.notify_all();
    }
}

#[cfg(not(target_os = "android"))]
impl Bytes for Film {
    fn read(&self, into: &mut [u8]) -> i64 {
        match self.read_at(None, into.len(), None, &mut |at, part| into[at..at + part.len()].copy_from_slice(part)) {
            Read::Bytes(n) => n as i64,
            Read::End => 0,
            Read::Waits | Read::Failed(_) | Read::Over => -1,
        }
    }
    fn seek(&self, to: u64) -> bool {
        let mut s = self.lock();
        let can = s.ranges || to == s.pos;
        if can {
            s.pos = to;
            s.waits = None;
            s.wake();
        }
        can
    }
    fn jumps(&self) -> bool {
        Film::jumps(self)
    }
    fn len(&self) -> Option<u64> {
        Film::len(self)
    }
    fn cancel(&self) {
        Film::cancel(self)
    }
}
