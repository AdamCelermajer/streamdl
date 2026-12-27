//! A film on a web server, read from wherever the player is.
//!
//! A new connection is what costs time: three trips to the server before the first byte, and then
//! it starts slowly. So the film is asked for in pieces, on two connections that stay open: a jump
//! finds one that is free, or nearly. The next piece is asked for just before the one at hand ends,
//! so the line is never idle while the player wants more.

use std::collections::VecDeque;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock, Weak};
use std::time::{Duration, Instant};

use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT_ENCODING, ACCEPT_RANGES, CONNECTION, CONTENT_ENCODING, CONTENT_LENGTH, CONTENT_RANGE, LOCATION, RANGE};
use reqwest::{Client, Response, StatusCode, Url, Version};
use tokio::runtime::Handle;
use tokio::sync::Notify;
use tokio::task::AbortHandle;

use super::Bytes;

const KB: u64 = 1024;
const MB: u64 = 1024 * KB;
/// The first piece of a film, of which often only its beginning is needed; the first after a jump, enough for a picture of a
/// very large film; and the largest. Later ones are what comes in [PIECE_S]: after a jump the one on its way is to end soon.
const FIRST: u64 = MB;
const PIECE: std::ops::Range<u64> = 4 * MB..16 * MB;
const PIECE_S: f64 = 0.2;
/// What the player has not taken yet; then the server has to wait.
const KEEP: u64 = 4 * MB;
/// The player may come back to what it has just taken, by this much.
const BEHIND: u64 = 2 * MB;
/// To the very start of a film it does come back, when it has seen the first whole picture (of 8K one has 10 MB): that is kept until it is further than this.
const START: u64 = 16 * MB;
/// A piece nobody needs any more comes to its end when no more than this is missing: then its connection can be used again.
const LET_END: u64 = MB;
/// The player reads the start of a film, then looks elsewhere (its index): until it has read this much, only the first piece is loaded.
const LOOK: u64 = 256 * KB;
/// The index of an mkv is at its end: loaded side by side with its start.
const INDEX: u64 = 512 * KB;
/// The place in use and the one before. (A film with its index at the end, or with the sound far from the picture, is read in two places.)
const PLACES: usize = 2;
/// A server that says nothing for so long is asked again.
const SILENCE: Duration = Duration::from_secs(12);
/// A line can become slow at once: what it has brought in this time counts.
const MOMENT: Duration = Duration::from_millis(100);
/// While the player has enough, a portion is fetched at a time, and what comes meanwhile waits in the system: this is woken up seldom.
const PORTION: u64 = 512 * KB;
const REST: Duration = Duration::from_millis(25);
const MAX_REDIRECTS: usize = 10;
/// Headers that hold no secret. (`isSecretHeader` in PlayerRules.kt.)
const HARMLESS: [&str; 6] = ["user-agent", "referer", "origin", "accept", "accept-language", "accept-encoding"];

pub(super) struct Film {
    me: Weak<Film>,
    /// Each has one connection, and one answer comes at a time.
    lines: [(Client, tokio::sync::Mutex<()>); 2],
    home: Url,
    headers: HeaderMap,
    /// Those of [headers] that may go to any server.
    harmless: HeaderMap,
    state: Mutex<State>,
    /// The player waits for this.
    moved: Condvar,
}

#[derive(PartialEq, Clone, Copy)]
enum Answer {
    Waiting,
    Film,
    /// A playlist, or an answer that is not understood here: mpv reads it by itself.
    NotForThis,
    Failed,
}

struct State {
    answer: Answer,
    /// Where the link led to.
    at: Option<Url>,
    len: Option<u64>,
    /// It sends any part of the film.
    ranges: bool,
    /// It takes one connection only.
    alone: bool,
    /// It ends each connection after one answer.
    closes: bool,
    closed: bool,
    /// Answers with the index that are on their way.
    index: usize,
    pos: u64,
    /// The player takes less than the server could send.
    calm: bool,
    /// When the thread slept last: what came meanwhile says nothing about the line.
    rested: Option<Instant>,
    /// What each connection was asked for last.
    last: [Option<(u64, AbortHandle)>; 2],
    /// The connections that are open and have brought something: they are fast.
    warm: [bool; 2],
    /// Where the film is read; the last one is in use.
    places: Vec<Place>,
    next_id: u64,
    /// Until then what is on its way for another place may come to its end.
    patience: Instant,
    /// Bytes per second, and seconds until an answer begins.
    speed: f64,
    delay: f64,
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
    data: VecDeque<bytes::Bytes>,
    task: AbortHandle,
    room: Arc<Notify>,
}

impl Piece {
    fn left(&self) -> u64 {
        self.end - self.got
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

    fn take(&self, at: u64, into: &mut [u8]) -> usize {
        let mut n = 0;
        for p in &self.pieces {
            let mut from = p.from;
            for part in &p.data {
                let to = from + part.len() as u64;
                let want = at + n as u64;
                if from <= want && want < to {
                    let part = &part[(want - from) as usize..];
                    let k = part.len().min(into.len() - n);
                    into[n..n + k].copy_from_slice(&part[..k]);
                    n += k;
                }
                from = to;
            }
        }
        n
    }

    /// The player is at `at`: what lies far behind goes.
    fn drop_before(&mut self, at: u64, warm: &mut [bool; 2]) {
        let keep = if self.start == 0 && at <= START { 0 } else { at.saturating_sub(BEHIND) };
        while self.pieces.front().is_some_and(|p| p.end <= keep) {
            if let Some(p) = self.pieces.pop_front() {
                let_go(&p, ends_soon, warm);
            }
        }
        let Some(p) = self.pieces.front_mut() else { return };
        while p.data.front().is_some_and(|part| p.from + part.len() as u64 <= keep) {
            p.from += p.data.pop_front().map_or(0, |part| part.len() as u64);
        }
    }

    /// Nobody reads here now: it keeps what it has, and what of the rest is to come to its end.
    fn rest(&mut self, ends: impl Fn(&Piece) -> bool, warm: &mut [bool; 2]) {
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
fn let_go(p: &Piece, ends: impl Fn(&Piece) -> bool, warm: &mut [bool; 2]) {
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

/// One thread for all that comes: with several, each small part would wake up two of them.
fn runtime() -> &'static Handle {
    static RUNTIME: OnceLock<Handle> = OnceLock::new();
    RUNTIME.get_or_init(|| {
        let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("cannot start the tokio runtime");
        let handle = runtime.handle().clone();
        let run = move || runtime.block_on(std::future::pending::<()>());
        std::thread::Builder::new().name("streamdl-film".into()).spawn(run).expect("cannot start a thread");
        handle
    })
}

fn clients() -> [Client; 2] {
    static CLIENTS: OnceLock<[Client; 2]> = OnceLock::new();
    CLIENTS.get_or_init(|| [new_client(), new_client()]).clone()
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
        .connect_timeout(Duration::from_secs(15))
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

enum Problem {
    /// The server said no.
    Refused,
    /// It did not answer.
    Lost,
    /// It did, with something else than HTTP/1.1, or with nothing.
    Strange,
}

impl Film {
    /// Asks for the start of the film. None: not a link for this.
    pub fn new(url: &str, headers: &str) -> Option<Arc<Film>> {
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
        let film = Arc::new_cyclic(|me| Film {
            me: me.clone(),
            lines: clients().map(|c| (c, Default::default())),
            home,
            headers: all,
            harmless,
            state: Mutex::new(State {
                answer: Answer::Waiting,
                at: None,
                len: None,
                ranges: false,
                alone: false,
                closes: false,
                closed: false,
                index: 0,
                pos: 0,
                calm: false,
                rested: None,
                last: [None, None],
                warm: [false; 2],
                places: Vec::new(),
                next_id: 0,
                patience: Instant::now(),
                speed: 5e6,
                delay: 0.2,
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
    pub fn is_film(&self) -> bool {
        let mut s = self.lock();
        while s.answer == Answer::Waiting && !s.closed {
            s = self.wait(s);
        }
        s.answer == Answer::Film && !s.closed
    }

    #[cfg(test)]
    pub fn kept(&self) -> usize {
        self.lock().places.iter().flat_map(|p| &p.pieces).flat_map(|p| &p.data).map(|part| part.len()).sum()
    }

    pub fn is_playlist(&self) -> bool {
        self.lock().answer == Answer::NotForThis
    }

    /// A new place to read at, which is in use now.
    fn go_to(&self, s: &mut State, at: u64) {
        // What is on its way comes to its end, if a new connection would need longer to be as fast: about ten trips.
        let new = s.delay * 10.;
        s.patience = Instant::now() + Duration::from_secs_f64(new);
        let cost = |line: usize| if s.is_idle(line) { if s.warm[line] { 0. } else { new } } else { s.lasts(line).min(new) };
        let line = if cost(1) < cost(0) { 1 } else { 0 };
        let wait = [s.lasts(0) < new, s.lasts(1) < new];
        s.calm = false;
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
            Some(place) if place.asked > place.start => ((s.speed * PIECE_S) as u64).clamp(PIECE.start, PIECE.end),
            Some(place) if place.start == 0 => FIRST,
            _ => PIECE.start,
        };
        let (Some(me), Some(place)) = (self.me.upgrade(), s.places.last_mut()) else { return };
        let (id, from, room, before) = (s.next_id, place.asked, Arc::new(Notify::new()), s.last[line].take());
        let end = from.saturating_add(size).min(len);
        s.next_id += 1;
        place.asked = end;
        let task = runtime().spawn(me.load(id, line, from, end, room.clone(), before)).abort_handle();
        s.last[line] = Some((id, task.clone()));
        place.pieces.push_back(Piece { id, line, from, got: from, end, since: None, speed: None, data: VecDeque::new(), task, room });
    }

    /// Asks for more in time: when the next piece would begin to arrive, this one is at its end.
    fn load_on(&self, s: &mut State) {
        let early = ((s.speed * s.delay * 1.5) as u64).max(256 * KB);
        while let (Some(place), Some(len)) = (s.places.last(), s.len) {
            let looks = place.start == 0 && s.pos < LOOK;
            let ahead = place.ahead(s.pos);
            let left: u64 = place.pieces.iter().map(Piece::left).sum();
            if !s.ranges || looks || place.asked >= len || ahead >= KEEP || left > early {
                return;
            }
            // A new connection beside a fast one stays slow as long as that one fills the line: it is made when there is time.
            let idle = |line: &usize| s.is_idle(*line);
            let line = (0..2).find(|line| idle(line) && s.warm[*line]).or((0..2).find(idle).filter(|_| left == 0 || s.calm));
            match line {
                Some(line) if !s.alone || idle(&0) && idle(&1) => self.ask(s, line),
                _ => return,
            }
        }
    }

    /// Loads one piece, however often the server has to be asked for it.
    async fn load(self: Arc<Self>, id: u64, line: usize, mut from: u64, mut end: u64, room: Arc<Notify>, before: Option<(u64, AbortHandle)>) {
        // (The one before it on this connection may only just have ended.)
        let patience = self.lock().patience.max(Instant::now() + 2 * MOMENT);
        let free = tokio::time::timeout_at(patience.into(), self.lines[line].1.lock()).await.ok();
        let _one = match (free, before) {
            (Some(one), _) => one,
            (None, before) => {
                // Nothing comes any more there.
                if let Some((id, task)) = before {
                    task.abort();
                    self.stops_here(id);
                }
                self.lock().warm[line] = false;
                self.lines[line].1.lock().await
            }
        };
        let mut pause = Duration::from_millis(250);
        while from < end {
            let asked = Instant::now();
            let first = from;
            // A connection from before can be stuck, in a line that was gone for a moment: a new one is not.
            let (warm, soon) = {
                let s = self.lock();
                (s.warm[line], Duration::from_secs_f64((s.delay * 8.).clamp(1.5, 12.)))
            };
            let mut answer = self.request(line, from, end, if warm { soon } else { 2 * SILENCE }).await;
            if warm && matches!(answer, Err(Problem::Lost | Problem::Strange)) {
                self.lock().warm[line] = false;
                answer = self.request(line, from, end, 2 * SILENCE).await;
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
                        let Ok(Ok(Some(part))) = tokio::time::timeout(SILENCE, answer.chunk()).await else { break };
                        from += self.arrived(id, part);
                        if from < end && self.is_late(id) {
                            self.lock().warm[line] = false;
                            return self.stops_here(id);
                        }
                    }
                    let took = begun.elapsed().as_secs_f64();
                    if self.ends_here(id, from) {
                        return;
                    }
                    if from < end && !waited {
                        // (Some servers end the first connection for the second.)
                        let mut s = self.lock();
                        s.alone |= s.others(id);
                    } else if from >= end && stays && matches!(tokio::time::timeout(SILENCE, answer.chunk()).await, Ok(Ok(None))) {
                        self.is_warm(line);
                    }
                    if !waited && from - first >= 512 * KB && took > 0. {
                        self.learn(|s| &mut s.speed, (from - first) as f64 / took, begun);
                    }
                }
                Err(problem) => {
                    let mut s = self.lock();
                    if matches!(problem, Problem::Refused) && (s.others(id) || s.answer == Answer::Waiting && s.places.len() > 1) {
                        s.alone = true;
                    } else if s.answer == Answer::Waiting {
                        s.answer = if matches!(problem, Problem::Strange) { Answer::NotForThis } else { Answer::Failed };
                        drop(s);
                        return self.moved.notify_all();
                    }
                }
            }
            if from == first {
                tokio::time::sleep(pause).await;
                pause = (pause * 2).min(Duration::from_secs(4));
            } else {
                pause = Duration::from_millis(250);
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
        let whole = answer.status() != StatusCode::PARTIAL_CONTENT;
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
        drop(s);
        self.moved.notify_all();
        film.then_some(part)
    }

    /// One answer with the bytes from `from` on, from wherever the link leads.
    async fn request(&self, line: usize, from: u64, end: u64, limit: Duration) -> Result<Response, Problem> {
        let known = self.lock().at.clone();
        if let Some(at) = known {
            match self.follow(line, at, from, end, limit).await {
                // Such addresses run out, and some are good for once only: the link leads to a new one.
                Err(Problem::Refused) if self.lock().at.take().is_some_and(|at| at != self.home) => {}
                done => return done,
            }
        }
        self.follow(line, self.home.clone(), from, end, limit).await
    }

    async fn follow(&self, line: usize, mut to: Url, from: u64, end: u64, limit: Duration) -> Result<Response, Problem> {
        for _ in 0..=MAX_REDIRECTS {
            let begins = |s: &State| s.answer == Answer::Waiting && !s.alone;
            if from == 0 && to.path().ends_with(".mkv") && begins(&self.lock()) {
                if let Some(me) = self.me.upgrade() {
                    self.lock().index += 1;
                    let (tell, handle) = tokio::sync::oneshot::channel();
                    let _ = tell.send(runtime().spawn(me.load_index(to.clone(), handle)).abort_handle());
                }
            }
            let answer = self.send(line, &to, format!("bytes={from}-{}", end - 1), limit).await?;
            let status = answer.status();
            if status.is_redirection() {
                let next = answer.headers().get(LOCATION).and_then(|v| to.join(std::str::from_utf8(v.as_bytes()).ok()?).ok());
                to = next.filter(|u| matches!(u.scheme(), "http" | "https")).ok_or(Problem::Refused)?;
                continue;
            }
            let right = match status {
                StatusCode::PARTIAL_CONTENT => content_range(answer.headers()).map_or(from == 0, |(start, _)| start == from),
                _ => status.is_success() && from == 0,
            };
            if !right {
                return Err(Problem::Refused);
            }
            self.lock().at = Some(to);
            return Ok(answer);
        }
        // (It may want its cookies back.)
        Err(Problem::Strange)
    }

    async fn send(&self, line: usize, to: &Url, range: String, limit: Duration) -> Result<Response, Problem> {
        let headers = if may_know(&self.home, to) { &self.headers } else { &self.harmless };
        let sent = self.lines[line].0.get(to.clone()).headers(headers.clone()).header(RANGE, range).send();
        tokio::time::timeout(limit, sent).await.map_err(|_| Problem::Lost)?.map_err(|e| if e.is_connect() || e.is_timeout() { Problem::Lost } else { Problem::Strange })
    }

    /// The last part of the film. (If this does not work, the player asks for it when it needs it.)
    async fn load_index(self: Arc<Self>, at: Url, handle: tokio::sync::oneshot::Receiver<AbortHandle>) {
        let _one = self.lines[1].1.lock().await;
        let answer = self.send(1, &at, format!("bytes=-{INDEX}"), 2 * SILENCE).await.ok().filter(|a| a.status() == StatusCode::PARTIAL_CONTENT);
        let place = answer.as_ref().and_then(|a| content_range(a.headers()));
        let handle = handle.await;
        let id = {
            let mut s = self.lock();
            s.index -= 1;
            let id = s.next_id;
            s.next_id += 1;
            // (Some send all of the film instead.)
            let place = place.and_then(|(from, len)| Some((from, len?))).filter(|(from, end)| end.checked_sub(*from).is_some_and(|n| n <= INDEX));
            if let (Some((from, end)), Ok(task), false) = (place, handle, s.closed || s.places.len() >= PLACES) {
                let piece = Piece { id, line: 1, from, got: from, end, since: None, speed: None, data: VecDeque::new(), task, room: Arc::new(Notify::new()) };
                s.places.insert(0, Place { start: from, pieces: [piece].into(), asked: end });
            }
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
            *value = (*value + new) / 2.;
        }
    }

    /// Returns how many bytes that were.
    fn arrived(&self, id: u64, mut part: bytes::Bytes) -> u64 {
        let n = part.len() as u64;
        let mut s = self.lock();
        if let Some(piece) = s.piece(id) {
            // (A server may send more than it was asked for.)
            part.truncate(piece.left().min(n) as usize);
            let (since, at) = *piece.since.get_or_insert((Instant::now(), piece.got));
            piece.got += part.len() as u64;
            if since.elapsed() >= MOMENT {
                piece.speed = Some((piece.got - at) as f64 / since.elapsed().as_secs_f64());
                piece.since = Some((Instant::now(), piece.got));
            }
            if !part.is_empty() {
                piece.data.push_back(part);
            }
            drop(s);
            self.moved.notify_all();
        }
        n
    }

    /// The player has enough for now. (What it reads next is never held up by what comes after it.)
    fn is_full(&self, id: u64) -> bool {
        let s = &mut *self.lock();
        // (What still comes for another place is to end soon.)
        let pos = s.pos;
        let Some(place) = s.places.last_mut() else { return false };
        let to = pos + place.ahead(pos);
        let Some(piece) = place.pieces.iter_mut().find(|p| p.id == id) else { return false };
        // (One that lies behind a gap has a limit of its own: it must not hold up the one that fills it.)
        let behind_gap = piece.from > to;
        let kept = if behind_gap { piece.got - piece.from } else { piece.got.min(to).saturating_sub(pos) };
        if kept < KEEP {
            return false;
        }
        // (How fast it comes is measured anew when it goes on.)
        piece.since = None;
        s.calm |= !behind_gap;
        true
    }

    /// No more comes for this piece: the player has to ask for the rest.
    fn stops_here(&self, id: u64) {
        let mut s = self.lock();
        for place in &mut s.places {
            if let Some(i) = place.pieces.iter().position(|p| p.id == id) {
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
        self.lock().warm[line] = true;
        self.moved.notify_all();
    }

    /// The line has become so slow that this piece holds up what is needed now.
    fn is_late(&self, id: u64) -> bool {
        let s = self.lock();
        !s.places.last().is_some_and(|p| p.pieces.iter().any(|p| p.id == id)) && Instant::now() > s.patience
    }

    fn is_wanted(&self, id: u64) -> bool {
        self.lock().piece(id).is_some()
    }
}

impl State {
    fn piece(&mut self, id: u64) -> Option<&mut Piece> {
        self.places.iter_mut().flat_map(|p| &mut p.pieces).find(|p| p.id == id)
    }

    fn on(&self, line: usize) -> impl Iterator<Item = &Piece> {
        self.places.iter().flat_map(|p| &p.pieces).filter(move |p| p.line == line && p.left() > 0)
    }

    fn is_idle(&self, line: usize) -> bool {
        self.on(line).next().is_none() && (line == 0 || self.index == 0)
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

    /// Something else is on its way beside this piece.
    fn others(&self, id: u64) -> bool {
        self.index > 0 || self.places.iter().flat_map(|p| &p.pieces).any(|p| p.id != id && p.left() > 0)
    }
}

impl Bytes for Film {
    fn read(&self, into: &mut [u8]) -> i64 {
        let mut s = self.lock();
        loop {
            if s.closed {
                return -1;
            }
            let at = s.pos;
            if into.is_empty() || s.len.is_some_and(|len| at >= len) {
                return 0;
            }
            // (No more than a piece: one that ends far before this place would be dropped as soon as it was asked for.)
            let near = ((s.speed * s.delay) as u64).clamp(256 * KB, PIECE.start);
            match s.places.iter().rposition(|p| p.reaches(at, near)) {
                Some(i) if i + 1 == s.places.len() => {}
                Some(i) => {
                    let place = s.places.remove(i);
                    s.patience = Instant::now() + Duration::from_secs_f64(s.delay * 10.);
                    let State { places, warm, .. } = &mut *s;
                    places.iter_mut().for_each(|p| p.rest(ends_soon, warm));
                    s.places.push(place);
                }
                None if s.index > 0 && s.len.is_some_and(|len| len - at <= INDEX) => {
                    s = self.wait(s);
                    continue;
                }
                None if s.ranges => self.go_to(&mut s, at),
                None => return -1,
            }
            let mut n = 0;
            let State { places, warm, .. } = &mut *s;
            if let Some(place) = places.last_mut() {
                n = place.take(at, into);
                place.drop_before(at, warm);
                // (Once: each time would wake up the other thread.)
                if place.ahead(at + n as u64) < KEEP / 2 && place.ahead(at) >= KEEP / 2 {
                    place.pieces.iter().for_each(|p| p.room.notify_one());
                }
            }
            s.pos += n as u64;
            self.load_on(&mut s);
            if n > 0 {
                return n as i64;
            }
            if std::mem::take(&mut s.calm) {
                self.moved.notify_all();
            }
            s = self.wait(s);
        }
    }
    fn seek(&self, to: u64) -> bool {
        let mut s = self.lock();
        let can = s.ranges || to == s.pos;
        if can {
            s.pos = to;
        }
        can
    }
    fn jumps(&self) -> bool {
        self.lock().ranges
    }
    fn len(&self) -> Option<u64> {
        self.lock().len
    }
    fn cancel(&self) {
        let mut s = self.lock();
        s.closed = true;
        s.places.drain(..).flat_map(|p| p.pieces).for_each(|p| p.task.abort());
        self.moved.notify_all();
    }
}
