//! How much is asked of a peer at a time. StreamDL: new (CHANGES.md); upstream keeps 128 requests
//! (2 MB) waiting at every peer, which on a phone's line is many seconds of data that a jump in
//! the video then has to wait for.
//!
//! Here a peer owes us what it sends in its answer time plus a little: enough that it never runs
//! dry, little enough that something new gets through soon. `window = rate * (latency + QUEUE)`
//! grows by itself while the line is not full (more requests bring more data in the same time)
//! and stops growing once they only wait longer.

use std::time::{Duration, Instant};

/// How long requests may wait behind each other: while somebody watches, ...
const QUEUE_STREAM: Duration = Duration::from_millis(500);
/// ... in the first moments after a jump: whoever is asked to help out must not have much else to send before, ...
const QUEUE_JUMP: Duration = Duration::from_millis(200);
/// ... and while files are only downloaded.
const QUEUE_DOWNLOAD: Duration = Duration::from_secs(2);
const FIRST_WINDOW: usize = 3;
/// What is assumed of a peer that has not sent anything yet: the time to the first chunk (16 KB)
/// and between two.
const UNKNOWN_LATENCY: Duration = Duration::from_millis(400);
const UNKNOWN_EACH: Duration = Duration::from_millis(100);
/// Rates are measured over at least this long.
const SAMPLE: Duration = Duration::from_millis(300);
/// The least that a peer that sends nothing is waited for.
const STALLED: Duration = Duration::from_secs(2);

/// What the peers are asked for now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Need {
    Jump,
    Stream,
    Download,
}

/// Chunks per second, and how it was measured.
#[derive(Debug, Default)]
struct Meter {
    rate: Option<f64>,
    from: Option<Instant>,
    chunks: u32,
    /// The time between two chunks, as long as there is no rate yet.
    so_far: Option<Duration>,
}

impl Meter {
    /// `full`: it had as much to do as it could; else the measured rate is only a lower bound.
    fn chunk(&mut self, now: Instant, full: bool) {
        let Some(from) = self.from else {
            self.from = Some(now);
            self.chunks = 0;
            return;
        };
        self.chunks += 1;
        let took = now.saturating_duration_since(from);
        if took < SAMPLE {
            self.so_far = Some(took / self.chunks);
            return;
        }
        let sample = f64::from(self.chunks) / took.as_secs_f64();
        self.rate = Some(match self.rate {
            Some(r) if !full && sample < r => r,
            Some(r) => r * 0.6 + sample * 0.4,
            None => sample,
        });
        self.from = Some(now);
        self.chunks = 0;
    }
}

#[derive(Debug)]
pub(super) struct Pace {
    choked: Option<Instant>,
    /// The most requests it accepts.
    cap: usize,
    /// Until its rate is known this grows with every chunk.
    starting: Option<usize>,
    meter: Meter,
    latency: Option<Duration>,
    /// Since when it has owed us something without sending anything.
    waiting_since: Option<Instant>,
    stalled: bool,
    /// Its window was full since the last chunk came.
    full: bool,
}

impl Pace {
    pub fn new(cap: usize) -> Self {
        Pace {
            choked: Some(Instant::now()),
            cap,
            starting: Some(FIRST_WINDOW),
            meter: Meter::default(),
            latency: None,
            waiting_since: None,
            stalled: false,
            full: false,
        }
    }

    pub fn set_cap(&mut self, cap: usize) {
        self.cap = cap.max(1);
    }

    pub fn set_choked(&mut self, choked: bool) {
        match (choked, self.choked) {
            (true, None) => self.choked = Some(Instant::now()),
            (true, Some(_)) => {}
            (false, _) => self.choked = None,
        }
        self.waiting_since = None;
    }

    pub fn is_choked(&self) -> bool {
        self.choked.is_some()
    }

    pub fn choked_for(&self) -> Duration {
        self.choked.map(|c| c.elapsed()).unwrap_or_default()
    }

    /// Time between two chunks.
    pub fn each(&self) -> Duration {
        match self.meter.rate {
            Some(r) => Duration::from_secs_f64(1.0 / r.max(0.02)),
            None => self.meter.so_far.map_or(UNKNOWN_EACH, |e| e.min(UNKNOWN_EACH)),
        }
    }

    fn first(&self) -> Duration {
        self.latency.map(|l| l.max(self.each())).unwrap_or(UNKNOWN_LATENCY)
    }

    /// It has sent something.
    pub fn is_proven(&self) -> bool {
        self.latency.is_some() && !self.stalled
    }

    /// How long a single chunk takes, asked of the peer when it has nothing else to do.
    pub fn alone(&self) -> Duration {
        // (Nobody should wait for one that has stopped sending.)
        if self.stalled { Duration::from_secs(30) } else { self.first() }
    }

    /// When a chunk should be here that is asked now of a peer that owes `owed` others.
    pub fn next(&self, owed: usize) -> Duration {
        self.first() + self.each() * u32::try_from(owed).unwrap_or(u32::MAX)
    }

    fn window(&self, need: Need) -> usize {
        if self.stalled {
            return 1;
        }
        let steady = self.meter.rate.zip(self.latency).map(|(r, l)| {
            let queue = match need {
                Need::Jump => QUEUE_JUMP,
                Need::Stream => QUEUE_STREAM,
                Need::Download => QUEUE_DOWNLOAD,
            };
            #[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
            let w = (r * (l + queue).as_secs_f64()).ceil() as usize;
            // (Two, so that the next one is under way when one arrives.)
            w.max(if r < 1.0 { 1 } else { 2 })
        });
        match (self.starting, steady) {
            (Some(s), Some(w)) => s.max(w),
            (Some(s), None) => s,
            (None, w) => w.unwrap_or(FIRST_WINDOW),
        }
        .min(self.cap)
    }

    /// How many more chunks it can be asked for. Not every single one: a few at a time.
    pub fn room(&mut self, owed: usize, need: Need) -> usize {
        if self.is_choked() {
            return 0;
        }
        let window = self.window(need);
        let room = window.saturating_sub(owed);
        if room < (window / 8).max(1) {
            self.full = true;
            return 0;
        }
        room
    }

    /// It is asked for more.
    pub fn asked(&mut self) {
        if self.waiting_since.is_none() {
            let now = Instant::now();
            self.waiting_since = Some(now);
            // It had nothing to do: that time says nothing about its speed.
            if self.meter.from.is_some_and(|f| now > f + SAMPLE) {
                self.meter.from = None;
            }
        }
    }

    /// A chunk came; `waited` since it was asked for, if that is known. `owed`: what is still to
    /// come.
    pub fn came(&mut self, waited: Option<Duration>, owed: usize, need: Need) {
        let now = Instant::now();
        self.stalled = false;
        self.waiting_since = (owed > 0).then_some(now);
        if let Some(w) = waited {
            self.latency = Some(self.latency.map_or(w, |l| l.min(w)));
        }
        let full = std::mem::take(&mut self.full);
        self.meter.chunk(now, full);
        if let Some(s) = self.starting {
            self.starting = None;
            let steady = self.window(need);
            if self.meter.rate.is_none() || s < steady {
                self.starting = Some(if full { s + 1 } else { s });
            }
        }
    }

    /// True once: it owes us something and has sent nothing for much longer than usual. Until it
    /// sends again it is asked for one chunk at a time.
    pub fn has_stalled(&mut self) -> bool {
        let usual = self.latency.map(|l| l + self.each()).unwrap_or(UNKNOWN_LATENCY);
        if self.stalled || self.silent_for() < STALLED.max(usual * 4) {
            return false;
        }
        self.stalled = true;
        true
    }

    /// How long we have waited for anything at all from it.
    pub fn silent_for(&self) -> Duration {
        self.waiting_since.map(|w| w.elapsed()).unwrap_or_default()
    }

    /// It owes us nothing (any more: requests can be taken back).
    pub fn nothing_owed(&mut self) {
        // (One that has stalled stays silent, however often it is asked.)
        if !self.stalled {
            self.waiting_since = None;
        }
    }
}

/// All peers together, to tell which of them are too slow for what is needed next.
#[derive(Debug, Default)]
pub(super) struct LineMeter {
    meter: Meter,
    /// How long a chunk takes the peers that most chunks come from, in seconds.
    typical: Option<f64>,
    last: Option<Instant>,
}

impl LineMeter {
    pub fn came(&mut self, alone: Duration) {
        let now = Instant::now();
        // A pause is not a slow line.
        if self.last.is_some_and(|l| now > l + Duration::from_secs(1)) {
            self.meter.from = None;
        }
        self.last = Some(now);
        self.meter.chunk(now, true);
        let a = alone.as_secs_f64();
        self.typical = Some(self.typical.map_or(a, |t| t * 0.95 + a * 0.05));
    }

    pub fn line(&self) -> Option<crate::piece_tracker::Line> {
        Some(crate::piece_tracker::Line {
            chunks_per_sec: self.meter.rate?,
            typical: Duration::from_secs_f64(self.typical?),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A peer that sends `rate` chunks a second after `latency`, on made-up time.
    fn window_after(rate: f64, latency: f64, seconds: f64) -> usize {
        let mut p = Pace::new(500);
        p.set_choked(false);
        let start = Instant::now();
        let at = |t: f64| start + Duration::from_secs_f64(t);
        let (mut t, mut free) = (0.0f64, 0.0f64);
        let mut owed = std::collections::VecDeque::<(f64, f64)>::new();
        while t < seconds {
            let room = p.room(owed.len(), Need::Stream);
            for _ in 0..room {
                free = free.max(t + latency) + 1.0 / rate;
                owed.push_back((t, free));
            }
            p.room(owed.len(), Need::Stream);
            let (asked, came) = owed.pop_front().unwrap();
            t = came;
            // (`came` takes the time from the clock, so its parts are called here.)
            let waited = Duration::from_secs_f64(came - asked);
            p.latency = Some(p.latency.map_or(waited, |l| l.min(waited)));
            let full = std::mem::take(&mut p.full);
            p.meter.chunk(at(t), full);
            if let Some(s) = p.starting.take() {
                if p.meter.rate.is_none() || s < p.window(Need::Stream) {
                    p.starting = Some(if full { s + 1 } else { s });
                }
            }
        }
        p.window(Need::Stream)
    }

    #[test]
    fn the_window_fits_the_peer() {
        // 100 chunks a second (13 Mbit), 60 ms: 6 on the way and half a second's worth waiting.
        let w = window_after(100.0, 0.06, 5.0);
        assert!((45..=70).contains(&w), "{w}");
        // A fast and far one.
        let w = window_after(400.0, 0.2, 8.0);
        assert!((220..=330).contains(&w), "{w}");
        // A very slow one is not given a pile of requests.
        let w = window_after(0.7, 0.2, 20.0);
        assert!(w <= 3, "{w}");
    }

    #[test]
    fn choked_and_stalled_peers() {
        let mut p = Pace::new(100);
        assert_eq!(p.room(0, Need::Stream), 0);
        p.set_choked(false);
        assert_eq!(p.room(0, Need::Stream), FIRST_WINDOW);
        p.asked();
        assert!(!p.has_stalled());
        p.waiting_since = Some(Instant::now() - Duration::from_secs(3));
        assert!(p.has_stalled());
        assert!(!p.has_stalled());
        p.nothing_owed();
        assert!(p.silent_for() >= Duration::from_secs(3));
        assert_eq!(p.room(0, Need::Stream), 1);
        p.came(None, 0, Need::Stream);
        assert!(p.room(0, Need::Stream) > 1);
        assert_eq!(p.silent_for(), Duration::ZERO);
    }
}
