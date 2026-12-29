//! Who gets how many connections when a list is worked on in its order (`Mode::InOrder`): the
//! first download most of them, so that it is done soon; those after it a few, so that there is
//! always something next, and whatever the first cannot use.

use std::collections::HashMap;
use std::time::{Duration, Instant};

/// Connections of the downloads that run, by their place. What one cannot use goes on to the next.
const SHARES: [usize; 3] = [8, 3, 1];
/// Never more for one file: servers count.
const MOST_EACH: usize = 8;

/// A download that runs or could.
#[derive(Clone, Debug)]
pub struct Ask {
    /// Where it is in the list.
    pub at: usize,
    pub id: u64,
    pub host: String,
    pub runs: bool,
    /// It has an answer from its server.
    pub begun: bool,
    /// It is not to be stopped (it could not go on, or is all but done).
    pub stays: bool,
    /// The most connections its file and server take.
    pub most: usize,
    /// Connections that bring something now, and how much they bring together.
    pub conns: usize,
    pub bps: f64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Share {
    Runs(usize),
    /// It runs, and makes room for one before it.
    Makes,
    Waits,
}

#[cfg(not(test))]
fn shares_of() -> [usize; 3] {
    SHARES
}

/// Others can be measured (`lab::sharing`).
#[cfg(test)]
fn shares_of() -> [usize; 3] {
    let given = std::env::var("LAB_SHARES").ok().map(|s| s.split('/').map(|n| n.parse().unwrap()).collect::<Vec<usize>>());
    given.map_or(SHARES, |s| s.try_into().unwrap())
}

/// `room`: connections a server takes in all. `most`: what one of them can use (`Knees`).
pub fn share(asks: &[Ask], files: usize, connections: usize, room: impl Fn(&str) -> usize, most: impl Fn(&Ask) -> usize) -> Vec<Share> {
    let mut shares = vec![Share::Waits; asks.len()];
    let mut left = connections;
    let mut hosts: HashMap<&str, usize> = HashMap::new();
    for a in asks {
        hosts.entry(&a.host).or_insert_with(|| room(&a.host));
    }
    let mut give = |k: usize, n: usize, left: &mut usize, shares: &mut Vec<Share>| {
        let host = hosts.get_mut(asks[k].host.as_str()).unwrap();
        let has = if let Share::Runs(has) = shares[k] { has } else { 0 };
        let n = n.min(*left).min(*host).min(most(&asks[k]).clamp(1, shares_of()[0]).saturating_sub(has));
        if n > 0 {
            shares[k] = Share::Runs(has + n);
            *left -= n;
            *host -= n;
        }
    };
    // Those that are not stopped, wherever they are.
    for k in (0..asks.len()).filter(|&k| asks[k].stays) {
        give(k, 1, &mut left, &mut shares);
    }
    let mut chosen = Vec::new();
    for k in 0..asks.len() {
        if chosen.len() == files {
            break;
        }
        let first = shares_of().get(chosen.len()).copied().unwrap_or(1) - usize::from(asks[k].stays);
        give(k, first, &mut left, &mut shares);
        if shares[k] != Share::Waits {
            chosen.push(k);
        }
    }
    for &k in &chosen {
        give(k, MOST_EACH, &mut left, &mut shares);
    }
    // The others stop when all that go first have begun; until then they keep one connection, if
    // there is one that nobody before them needs.
    let begun = chosen.iter().all(|&k| asks[k].begun);
    for k in 0..asks.len() {
        if !asks[k].runs || shares[k] != Share::Waits {
            continue;
        }
        if begun {
            shares[k] = Share::Makes;
            continue;
        }
        let of_last = chosen.iter().copied().filter(|&c| matches!(shares[c], Share::Runs(n) if n > 1)).next_back();
        match of_last.filter(|&c| asks[c].host == asks[k].host || left == 0) {
            Some(c) if left == 0 => {
                if let Share::Runs(n) = &mut shares[c] {
                    *n -= 1;
                }
                shares[k] = Share::Runs(1);
            }
            _ => {
                give(k, 1, &mut left, &mut shares);
                if shares[k] == Share::Waits {
                    shares[k] = Share::Makes;
                }
            }
        }
    }
    shares
}

/// How long the first download must be far slower per connection than the next before some of its
/// connections go there, and how long it takes until that shows.
const SLOW_FOR: Duration = Duration::from_secs(6);
const SHOWS_AFTER: Duration = Duration::from_secs(8);
const SLOWER: f64 = 0.6;
/// What it may lose by that.
const STILL_GOOD: f64 = 0.85;
/// What was found out is good for this long; what was wrong is not tried again for that long.
const KEPT: Duration = Duration::from_secs(600);

#[derive(Default)]
struct Knee {
    /// Connections beyond this bring a file nothing more.
    most: Option<usize>,
    until: Option<Instant>,
    slow_since: Option<(u64, Instant)>,
    /// The file it is tried with, since when, and its speed before.
    trial: Option<(u64, Instant, f64)>,
    not_before: Option<Instant>,
}

/// Servers that give each file only so much, however many connections it has: the first download
/// keeps as many as it can use, the others go to the next.
#[derive(Default)]
pub struct Knees(HashMap<String, Knee>);

impl Knees {
    pub fn most(&self, ask: &Ask, now: Instant) -> usize {
        let known = self.0.get(&ask.host).filter(|k| k.until.is_some_and(|t| now < t)).and_then(|k| k.most);
        known.unwrap_or(usize::MAX).min(ask.most)
    }

    /// Compares the first download with the next one from the same server.
    pub fn look(&mut self, asks: &[Ask], now: Instant) {
        let Some(first) = asks.iter().find(|a| a.begun && a.bps > 0.0) else { return };
        let knee = self.0.entry(first.host.clone()).or_default();
        if knee.until.is_some_and(|t| now >= t) {
            *knee = Knee::default();
        }
        if let Some((id, since, before)) = knee.trial {
            if id != first.id {
                knee.trial = None;
            } else if now.duration_since(since) < SHOWS_AFTER {
                return;
            } else {
                knee.trial = None;
                if first.bps < before * STILL_GOOD {
                    knee.most = None;
                    knee.until = None;
                    knee.not_before = Some(now + KEPT);
                }
            }
            return;
        }
        if knee.most.is_some() || knee.not_before.is_some_and(|t| now < t) {
            return;
        }
        let per = |a: &Ask| a.bps / a.conns.max(1) as f64;
        // (The next one is held back by the same limit when it has as many: then it says nothing.)
        let next = asks.iter().find(|a| a.id != first.id && a.host == first.host && a.begun && a.conns > 0 && a.conns < first.conns && a.bps > 0.0);
        let slow = next.is_some_and(|n| first.conns > 2 && per(first) < per(n) * SLOWER);
        match (slow, knee.slow_since.filter(|(id, _)| *id == first.id)) {
            (false, _) => knee.slow_since = None,
            (true, None) => knee.slow_since = Some((first.id, now)),
            (true, Some((_, since))) if now.duration_since(since) >= SLOW_FOR => {
                let enough = (first.bps / per(next.unwrap())).ceil() as usize + 1;
                knee.slow_since = None;
                if enough < first.conns {
                    knee.most = Some(enough);
                    knee.until = Some(now + KEPT);
                    knee.trial = Some((first.id, now, first.bps));
                }
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Share::*;

    fn ask(id: u64) -> Ask {
        Ask { at: id as usize, id, host: "a".into(), runs: true, begun: true, stays: false, most: usize::MAX, conns: 0, bps: 0.0 }
    }

    fn plan(asks: &[Ask], room: usize) -> Vec<Share> {
        let shares = share(asks, 3, 12, |_| room, |a| a.most);
        let all: usize = shares.iter().map(|s| if let Runs(n) = s { *n } else { 0 }).sum();
        assert!(all <= 12.min(room), "{shares:?}");
        shares
    }

    #[test]
    fn the_first_gets_most() {
        assert_eq!(plan(&[ask(1)], 64), [Runs(8)]);
        assert_eq!(plan(&[ask(1), ask(2)], 64), [Runs(8), Runs(4)]);
        assert_eq!(plan(&[ask(1), ask(2), ask(3), Ask { runs: false, begun: false, ..ask(4) }], 64), [Runs(8), Runs(3), Runs(1), Waits]);
        // One that takes a single connection leaves the rest to the next.
        assert_eq!(plan(&[Ask { most: 1, ..ask(1) }, ask(2), ask(3)], 64), [Runs(1), Runs(8), Runs(3)]);
        // Two for each file, as many files as today.
        let two = |id| Ask { most: 2, ..ask(id) };
        assert_eq!(plan(&[two(1), two(2), two(3), two(4)], 64), [Runs(2), Runs(2), Runs(2), Makes]);
    }

    #[test]
    fn a_server_with_little_room_serves_the_first() {
        assert_eq!(plan(&[ask(1), ask(2), ask(3)], 4), [Runs(4), Makes, Makes]);
        assert_eq!(plan(&[Ask { runs: false, begun: false, ..ask(1) }, ask(2)], 1), [Runs(1), Makes]);
        // Another server has room for the next one.
        let other = Ask { host: "b".into(), ..ask(3) };
        assert_eq!(share(&[ask(1), ask(2), other], 3, 12, |_| 4, |a| a.most), [Runs(4), Makes, Runs(4)]);
    }

    #[test]
    fn one_that_comes_before_the_others_takes_its_place() {
        let new = Ask { runs: false, begun: false, ..ask(1) };
        // Until it has begun the last one keeps a connection, then it waits.
        assert_eq!(plan(&[new.clone(), ask(2), ask(3), ask(4)], 64), [Runs(8), Runs(2), Runs(1), Runs(1)]);
        assert_eq!(plan(&[ask(1), ask(2), ask(3), ask(4)], 64), [Runs(8), Runs(3), Runs(1), Makes]);
        // Nearly done, or not to be continued: it stays.
        assert_eq!(plan(&[ask(1), ask(2), ask(3), Ask { stays: true, ..ask(4) }], 64)[3], Runs(1));
    }

    #[test]
    fn what_a_file_cannot_use_goes_to_the_next() {
        let begin = Instant::now();
        let at = |s: u64| begin + Duration::from_secs(s);
        let first = |conns, bps| Ask { conns, bps, ..ask(1) };
        let next = |conns, bps| Ask { conns, bps, ..ask(2) };
        let mut knees = Knees::default();
        // The line is the limit: every connection brings the same.
        (0..20).for_each(|s| knees.look(&[first(8, 8e6), next(4, 4e6)], at(s)));
        assert_eq!(knees.most(&first(8, 8e6), at(20)), usize::MAX);
        // The file is: it keeps what it needs, and that stays so.
        (20..60).for_each(|s| knees.look(&[first(8, 3e6), next(3, 3e6)], at(s)));
        assert_eq!(knees.most(&first(8, 3e6), at(60)), 4);
        assert_eq!(knees.most(&next(3, 3e6), at(700)), usize::MAX, "asked anew after a while");
        // It was not: it gets them back, and is left alone.
        let mut knees = Knees::default();
        (0..7).for_each(|s| knees.look(&[first(8, 3e6), next(3, 3e6)], at(s)));
        assert_eq!(knees.most(&first(8, 3e6), at(7)), 4);
        (7..40).for_each(|s| knees.look(&[first(4, 1.5e6), next(3, 3e6)], at(s)));
        assert_eq!(knees.most(&first(4, 1.5e6), at(40)), usize::MAX);
    }
}
