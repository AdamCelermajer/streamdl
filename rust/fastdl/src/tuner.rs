//! Automatic speed tuning: decides how many connections to use in total (the budget) by
//! measuring what extra connections bring, and shares them out between the files being
//! downloaded. When the running files can't use the whole budget, more files are started.
//!
//! The budget starts at 16 and doubles while that brings at least 30% more speed, then grows by
//! a quarter while that brings at least 8%. When more connections bring nothing, it goes back to
//! the last step that helped and holds. While holding, it tries one step up after 20 s (then 40,
//! 80, up to 120 s while that doesn't help), or right away when the speed drops a lot (the
//! servers or the line changed). Decisions are only taken while the budget is really in use: a
//! budget the downloads can't use (server limits, not enough work) tells nothing.
//!
//! When the very first doubling brings nothing (the line is already full with the starting
//! budget), the budget is halved while that keeps at least 95% of the speed, down to 4
//! connections: fewer connections for the same speed are kinder to the servers.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::Ordering::Relaxed;
use std::time::{Duration, Instant};

use crate::engine::{MAX_CONNS_PER_FILE, MIN_SPLIT};
use crate::hosts::Hosts;
use crate::progress::FileProgress;

pub const B_INIT: usize = 16;
/// Halving stops here.
pub const B_MIN: usize = 4;
/// Halve the budget while the speed stays at least this share of the best one measured.
const SHRINK_KEEP: f64 = 0.95;
/// While shrinking, a measurement counts only once the connections in use came down to about
/// the budget (connections leave between two requests, which can take several seconds).
const SHRINK_UTIL_MAX: f64 = 1.25;
/// A file with less than this many seconds of work left per connection (at the measured speed of
/// one connection) is finishing: it keeps its connections (they leave by themselves when their
/// last requests end), but they count as free for starting the next file, so the next file
/// starts while the last requests of this one are still arriving: no pause between files. Not
/// when the server is at its connection limit.
const HANDOVER_SECS: f64 = 1.0;
pub const B_MAX: usize = 128;
/// Most files downloading at the same time.
pub const MAX_FILES: usize = 64;
/// Keep doubling while a doubling brings at least this much more speed...
const RAMP_GAIN: f64 = 0.30;
/// ...then keep adding a quarter while that brings at least this much.
const STEP_GAIN: f64 = 0.08;
/// The budget counts as used when the connections in use average at least this share of it.
const BUSY_UTIL: f64 = 0.8;
const HOLD_MIN: Duration = Duration::from_secs(20);
const HOLD_MAX: Duration = Duration::from_secs(120);
/// While holding, a speed below this share of the usual one (twice in a row) means things
/// changed: try more connections right away.
const DROP_FACTOR: f64 = 0.7;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum State {
    RampUp,
    Step,
    /// The starting budget already filled the line: halving while the speed stays.
    Shrink,
    Hold,
}

/// A file being downloaded, as the tuner sees it.
pub struct Load<'a> {
    pub fp: &'a FileProgress,
    pub host: &'a str,
}

pub struct Plan {
    /// Connections for each file, in the order given.
    pub targets: Vec<usize>,
    /// How many more files to start.
    pub new_files: usize,
    /// Connections to give a file that is just starting.
    pub reserve: usize,
}

pub struct Tuner {
    budget: usize,
    state: State,
    epoch_start: Instant,
    /// (time, bytes received so far, connections in use)
    samples: VecDeque<(Instant, u64, usize)>,
    /// Budget and speed of the last step that was kept.
    prev: Option<(usize, f64)>,
    hold_rate: f64,
    /// Speed to keep while shrinking.
    shrink_ref: f64,
    hold_wait: Duration,
    next_try: Instant,
    drops: u32,
    /// How many connections a newly started file ends up wanting, on average.
    demand: f64,
    seen: HashSet<u64>,
    /// Speed of one connection (bytes/s), averaged.
    conn_rate: f64,
    /// FASTDL_TUNER_TRACE set: every decision is written to stderr (for the acceptance tests).
    trace: Option<Instant>,
}

impl Default for Tuner {
    fn default() -> Self {
        Tuner::new()
    }
}

impl Tuner {
    pub fn new() -> Tuner {
        let now = Instant::now();
        Tuner {
            budget: B_INIT,
            state: State::RampUp,
            epoch_start: now,
            samples: VecDeque::new(),
            prev: None,
            hold_rate: 0.0,
            shrink_ref: 0.0,
            hold_wait: HOLD_MIN,
            next_try: now,
            drops: 0,
            demand: B_INIT as f64,
            seen: HashSet::new(),
            conn_rate: 0.0,
            trace: std::env::var_os("FASTDL_TUNER_TRACE").map(|_| now),
        }
    }

    pub fn budget(&self) -> usize {
        self.budget
    }

    /// Speed per connection over the last second.
    fn note_conn_rate(&mut self, now: Instant) {
        let from = now - Duration::from_secs(1);
        let w: Vec<&(Instant, u64, usize)> = self.samples.iter().filter(|s| s.0 >= from).collect();
        let (Some(first), Some(last)) = (w.first(), w.last()) else { return };
        let secs = last.0.duration_since(first.0).as_secs_f64();
        let conns = w.iter().map(|s| s.2 as f64).sum::<f64>() / w.len() as f64;
        if w.len() < 3 || secs < 0.5 || conns < 1.0 {
            return;
        }
        let r = last.1.saturating_sub(first.1) as f64 / secs / conns;
        self.conn_rate = if self.conn_rate == 0.0 { r } else { self.conn_rate * 0.7 + r * 0.3 };
    }

    /// Settling time after a change, then measuring time.
    fn windows(&self) -> (Duration, Duration) {
        match self.state {
            // Short while ramping up, and while trying fewer connections: a step that turns out
            // too small costs speed only for a moment.
            State::RampUp | State::Shrink => (Duration::from_millis(500), Duration::from_millis(1000)),
            _ => (Duration::from_millis(1000), Duration::from_millis(2000)),
        }
    }

    /// Records the bytes received so far and the connections in use; adjusts the budget at the
    /// end of each measuring period.
    pub fn observe(&mut self, now: Instant, net_bytes: u64, used: usize) {
        self.samples.push_back((now, net_bytes, used));
        while self.samples.len() > 2 && now.duration_since(self.samples[0].0) > Duration::from_secs(10) {
            self.samples.pop_front();
        }
        self.note_conn_rate(now);
        let (settle, measure) = self.windows();
        if now.duration_since(self.epoch_start) < settle + measure {
            return;
        }
        let from = now - measure;
        let window: Vec<&(Instant, u64, usize)> = self.samples.iter().filter(|s| s.0 >= from).collect();
        let (Some(first), Some(last)) = (window.first(), window.last()) else { return };
        let secs = last.0.duration_since(first.0).as_secs_f64();
        if window.len() < 2 || secs <= 0.0 {
            return;
        }
        let rate = last.1.saturating_sub(first.1) as f64 / secs;
        let util = window.iter().map(|s| s.2 as f64).sum::<f64>() / window.len() as f64 / self.budget as f64;
        self.decide(now, rate, util);
    }

    fn decide(&mut self, now: Instant, rate: f64, util: f64) {
        let before = (self.budget, self.state);
        self.decide_inner(now, rate, util);
        if let Some(t0) = self.trace {
            eprintln!(
                "[tuner] t={:.1} rate={:.1}MB/s util={:.2} {:?}/{} -> {:?}/{}",
                now.duration_since(t0).as_secs_f64(),
                rate / 1e6,
                util,
                before.1,
                before.0,
                self.state,
                self.budget
            );
        }
    }

    fn decide_inner(&mut self, now: Instant, rate: f64, util: f64) {
        if util < BUSY_UTIL {
            // The budget was not the limit: measure again.
            self.epoch_start = now;
            if self.state == State::Hold {
                self.drops = 0;
            }
            return;
        }
        match self.state {
            State::RampUp | State::Step => match self.prev {
                None => {
                    self.prev = Some((self.budget, rate));
                    self.grow(now);
                }
                Some((budget, prev_rate)) => {
                    let gain = if prev_rate > 0.0 { rate / prev_rate - 1.0 } else { f64::INFINITY };
                    if self.state == State::RampUp && gain >= RAMP_GAIN {
                        self.prev = Some((self.budget, rate));
                        self.grow(now);
                    } else if gain >= STEP_GAIN {
                        self.prev = Some((self.budget, rate));
                        self.state = State::Step;
                        self.hold_wait = HOLD_MIN;
                        self.grow(now);
                    } else if self.state == State::RampUp && budget == B_INIT && budget / 2 >= B_MIN {
                        // The starting budget already filled the line: try fewer connections.
                        self.shrink_ref = prev_rate.max(rate);
                        self.prev = Some((budget, prev_rate));
                        self.state = State::Shrink;
                        self.budget = budget / 2;
                        self.epoch_start = now;
                    } else {
                        // More connections brought nothing: back to the last budget that helped.
                        self.budget = budget;
                        self.hold(now, prev_rate);
                    }
                }
            },
            State::Shrink if util > SHRINK_UTIL_MAX => {
                self.epoch_start = now;
            }
            State::Shrink => {
                let (bigger, bigger_rate) = self.prev.unwrap_or((self.budget, rate));
                if rate >= SHRINK_KEEP * self.shrink_ref {
                    if self.budget / 2 >= B_MIN {
                        self.prev = Some((self.budget, rate));
                        self.budget /= 2;
                        self.epoch_start = now;
                    } else {
                        self.hold(now, rate);
                    }
                } else {
                    // That was too few: back to the last budget that kept the speed.
                    self.budget = bigger;
                    self.hold(now, bigger_rate);
                }
            }
            State::Hold => {
                if rate < DROP_FACTOR * self.hold_rate {
                    self.drops += 1;
                } else {
                    self.drops = 0;
                    self.hold_rate = self.hold_rate * 0.8 + rate * 0.2;
                }
                if self.drops >= 2 {
                    self.hold_wait = HOLD_MIN;
                }
                if self.drops >= 2 || now >= self.next_try {
                    self.drops = 0;
                    self.prev = Some((self.budget, rate));
                    self.state = State::Step;
                    self.grow(now);
                } else {
                    self.epoch_start = now;
                }
            }
        }
    }

    fn grow(&mut self, now: Instant) {
        if self.budget >= B_MAX {
            let rate = self.prev.map_or(0.0, |p| p.1);
            self.hold(now, rate);
            return;
        }
        let next = match self.state {
            State::RampUp => self.budget * 2,
            _ => self.budget + (self.budget / 4).max(2),
        };
        self.budget = next.min(B_MAX);
        self.epoch_start = now;
    }

    fn hold(&mut self, now: Instant, rate: f64) {
        self.state = State::Hold;
        self.hold_rate = rate;
        self.next_try = now + self.hold_wait;
        self.hold_wait = (self.hold_wait * 2).min(HOLD_MAX);
        self.prev = None;
        self.drops = 0;
        self.epoch_start = now;
    }

    /// Shares the budget out: every file gets one connection, the rest goes evenly (one at a
    /// time, older files first) to files that can use more, within each server's limit. A file
    /// can use one connection per MiB it still needs, up to its maximum. What is left starts
    /// more files; so do the connections of files about to finish (see HANDOVER_SECS).
    pub fn allocate(&mut self, files: &[Load], hosts: &Hosts, max_files: usize) -> Plan {
        self.learn_demand(files, hosts);
        let reserve = (self.demand.round() as usize).clamp(1, MAX_CONNS_PER_FILE);
        let n = files.len();
        let mut targets = vec![1usize; n];
        let mut caps = vec![1usize; n];
        let mut host_left: HashMap<&str, usize> = HashMap::new();
        let mut used = 0usize;
        let mut connecting = 0usize;
        let per_conn = MIN_SPLIT.max((self.conn_rate * HANDOVER_SECS) as u64);
        let mut soon = vec![usize::MAX; n];
        for (i, f) in files.iter().enumerate() {
            let left = host_left.entry(f.host).or_insert_with(|| hosts.limit(f.host));
            *left = left.saturating_sub(1);
            let max = f.fp.max_conns.load(Relaxed);
            if max == 0 {
                // Still connecting: keep room for what it will probably want.
                connecting += 1;
                used += reserve;
                continue;
            }
            used += 1;
            let Some(r) = f.fp.remaining() else { continue };
            caps[i] = max.min(r.div_ceil(MIN_SPLIT).max(1) as usize);
            soon[i] = max.min(r.div_ceil(per_conn).max(1) as usize);
            let has = f.fp.workers.load(Relaxed).clamp(1, caps[i]);
            if soon[i] < has {
                // Finishing (less than HANDOVER_SECS of work for each of its connections): keeps
                // the connections it has.
                let keep = has.min(*left + 1);
                *left -= keep - 1;
                used += keep - 1;
                targets[i] = keep;
            }
        }
        let budget = self.budget;
        while used < budget {
            let mut gave = false;
            for i in 0..n {
                if used >= budget {
                    break;
                }
                if targets[i] >= caps[i] {
                    continue;
                }
                let left = host_left.get_mut(files[i].host).expect("host counted above");
                if *left == 0 {
                    continue;
                }
                *left -= 1;
                targets[i] += 1;
                used += 1;
                gave = true;
            }
            if !gave {
                break;
            }
        }
        // Connections of finishing files count as free for starting more files, unless their
        // server is at its limit: a new file would then take the slot the finishing file needs
        // to split its last slow requests.
        let soon_free: usize = (0..n)
            .filter(|&i| host_left.get(files[i].host).is_some_and(|&l| l > 0))
            .map(|i| targets[i].saturating_sub(soon[i]))
            .sum();
        let leftover = budget.saturating_sub(used - soon_free);
        let mut new_files = leftover / reserve;
        if leftover > 0 && connecting == 0 {
            new_files = new_files.max(1);
        }
        Plan { targets, new_files: new_files.min(max_files.saturating_sub(n)), reserve }
    }

    /// Learns how many connections newly started files want, from the files whose size just
    /// became known.
    fn learn_demand(&mut self, files: &[Load], hosts: &Hosts) {
        for f in files {
            let max = f.fp.max_conns.load(Relaxed);
            if max == 0 || !self.seen.insert(f.fp.id) {
                continue;
            }
            let by_size = f.fp.size().map_or(1, |s| s.div_ceil(MIN_SPLIT).max(1) as usize);
            let want = max.min(by_size).min(hosts.limit(f.host)).max(1);
            self.demand = self.demand * 0.5 + want as f64 * 0.5;
        }
        if self.seen.len() > 4 * MAX_FILES {
            let ids: HashSet<u64> = files.iter().map(|f| f.fp.id).collect();
            self.seen.retain(|id| ids.contains(id));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn feed(t: &mut Tuner, start: Instant, secs: f64, rate_for: impl Fn(usize) -> f64, used_share: f64) -> Instant {
        // Simulate `secs` seconds in 250 ms ticks with a speed depending on the budget.
        let mut now = start;
        let mut bytes = 0u64;
        let steps = (secs * 4.0) as usize;
        for _ in 0..steps {
            now += Duration::from_millis(250);
            bytes += (rate_for(t.budget) / 4.0) as u64;
            let used = (t.budget as f64 * used_share) as usize;
            t.observe(now, bytes, used);
        }
        now
    }

    #[test]
    fn ramps_up_while_connections_help_and_stops_at_the_line_speed() {
        // Each connection gets 2 MB/s, the line carries 100 MB/s: best is ~50 connections.
        let mut t = Tuner::new();
        let line = |b: usize| (b as f64 * 2e6).min(100e6);
        feed(&mut t, Instant::now(), 30.0, line, 1.0);
        assert!(t.budget() >= 50 && t.budget() <= 80, "budget {}", t.budget());
        assert_eq!(t.state, State::Hold);
    }

    #[test]
    fn uses_fewer_connections_when_the_line_is_already_full() {
        let mut t = Tuner::new();
        feed(&mut t, Instant::now(), 20.0, |_| 50e6, 1.0);
        assert_eq!(t.budget(), B_MIN);
        assert_eq!(t.state, State::Hold);
    }

    #[test]
    fn stops_shrinking_when_the_speed_drops() {
        // 5 MB/s per connection, line 50 MB/s: 16 fill it, 8 don't.
        let mut t = Tuner::new();
        feed(&mut t, Instant::now(), 20.0, |b| (b as f64 * 5e6).min(50e6), 1.0);
        assert_eq!(t.budget(), B_INIT);
        assert_eq!(t.state, State::Hold);
    }

    #[test]
    fn unused_budget_changes_nothing() {
        let mut t = Tuner::new();
        feed(&mut t, Instant::now(), 10.0, |b| b as f64 * 1e6, 0.3);
        assert_eq!(t.budget(), B_INIT);
        assert_eq!(t.state, State::RampUp);
    }

    #[test]
    fn tries_again_after_holding() {
        let mut t = Tuner::new();
        let now = feed(&mut t, Instant::now(), 10.0, |_| 50e6, 1.0);
        assert_eq!(t.state, State::Hold);
        // Later the servers become per-connection limited: holding tries more and keeps it.
        feed(&mut t, now, 60.0, |b| (b as f64 * 1e6).min(64e6), 1.0);
        assert!(t.budget() > B_INIT, "budget {}", t.budget());
    }

    #[test]
    fn shares_connections_and_starts_files_with_what_is_left() {
        let hosts = Hosts::new();
        let mut t = Tuner::new();
        let big = FileProgress::new(1, "big".into());
        big.set_size(Some(1 << 30));
        big.max_conns.store(32, Relaxed);
        let small = FileProgress::new(2, "small".into());
        small.set_size(Some(100_000));
        small.max_conns.store(1, Relaxed);
        let files = [Load { fp: &big, host: "a" }, Load { fp: &small, host: "b" }];
        let plan = t.allocate(&files, &hosts, MAX_FILES);
        assert_eq!(plan.targets, vec![15, 1]);
        assert_eq!(plan.new_files, 0);
        // A file near its end can't use many connections: the rest starts another file.
        big.received.store((1 << 30) - 3 * MIN_SPLIT, Relaxed);
        let plan = t.allocate(&files, &hosts, MAX_FILES);
        assert_eq!(plan.targets, vec![3, 1]);
        assert!(plan.new_files >= 1);
    }

    #[test]
    fn starts_the_next_file_about_a_second_before_the_running_one_ends() {
        let hosts = Hosts::new();
        let mut t = Tuner::new();
        // 4 connections bring 100 MB/s: 25 MB/s each.
        let start = Instant::now();
        for k in 1..=8u64 {
            t.observe(start + Duration::from_millis(250 * k), k * 25_000_000, 4);
        }
        t.budget = 4;
        let f = FileProgress::new(1, "f".into());
        f.set_size(Some(1 << 30));
        f.max_conns.store(32, Relaxed);
        f.received.store((1 << 30) - 50_000_000, Relaxed); // 0.5 s of work left at 100 MB/s
        f.workers.store(4, Relaxed);
        let plan = t.allocate(&[Load { fp: &f, host: "h" }], &hosts, MAX_FILES);
        // It keeps its 4 connections, but the next file starts already.
        assert_eq!(plan.targets, vec![4]);
        assert!(plan.new_files >= 1);
        // With a second of work left per connection or more, nothing changes.
        f.received.store((1 << 30) - 200_000_000, Relaxed);
        let plan = t.allocate(&[Load { fp: &f, host: "h" }], &hosts, MAX_FILES);
        assert_eq!((plan.targets[0], plan.new_files), (4, 0));
        // At the server's limit, the finishing file's connections are not given away.
        let mut held: Vec<_> = (0..4).map(|_| hosts.try_acquire("h").unwrap()).collect();
        for p in held.iter_mut() {
            p.accepted();
        }
        let mut extra = hosts.try_acquire("h").unwrap();
        assert!(extra.refused());
        drop(extra);
        f.received.store((1 << 30) - 50_000_000, Relaxed);
        let plan = t.allocate(&[Load { fp: &f, host: "h" }], &hosts, MAX_FILES);
        assert_eq!((plan.targets[0], plan.new_files), (4, 0));
        drop(held);
    }

    #[test]
    fn respects_server_limits() {
        let hosts = Hosts::new();
        // Teach the host a limit of 2 connections.
        let mut a = hosts.try_acquire("h").unwrap();
        a.accepted();
        let mut b = hosts.try_acquire("h").unwrap();
        b.accepted();
        let mut c = hosts.try_acquire("h").unwrap();
        assert!(c.refused());
        drop(c);
        let mut t = Tuner::new();
        let f = FileProgress::new(1, "f".into());
        f.set_size(Some(1 << 30));
        f.max_conns.store(32, Relaxed);
        let plan = t.allocate(&[Load { fp: &f, host: "h" }], &hosts, MAX_FILES);
        assert_eq!(plan.targets, vec![2]);
        drop((a, b));
    }
}
