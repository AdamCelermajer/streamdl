//! Who gets one of the places for connections. StreamDL: new (CHANGES.md); upstream gives a place to
//! an address before it calls it. Most addresses never answer, and each of them held a place for as
//! long as it was waited for: with 60 places, 50 were taken by nobody while a video started.
//!
//! Here an address that is called takes no place, and more are called than places are free. A place
//! is taken by who has answered. When all are taken and what they send is not enough, the slowest
//! make room for others.

use std::{
    collections::HashMap,
    sync::{
        Arc, Weak,
        atomic::{AtomicBool, AtomicUsize, Ordering},
    },
    time::{Duration, Instant},
};

use parking_lot::Mutex;
use tokio::sync::{Notify, OwnedSemaphorePermit};
use tracing::debug;

use super::TorrentStateLive;
use crate::{peer_connection::WriterRequest, type_aliases::PeerHandle};

/// How often the slowest are looked for.
const ROUND: Duration = Duration::from_secs(10);
/// Nobody is slow before this: a connection needs time to get going.
const TRIAL: Duration = Duration::from_secs(20);
/// What the peers send is not enough: for this long there was always something left to ask for.
const HUNGRY: Duration = Duration::from_secs(15);
/// Others are tried for this many rounds. When that brings nothing (the line itself may be full), not
/// again until so many have passed.
const TRIES: u32 = 6;
const PAUSE: u32 = 36;
/// Those who have everything stay when there are not more of them: others may lack a piece.
const SEEDERS: usize = 5;

pub(super) struct Places {
    limit: usize,
    /// Addresses that are being called.
    calling: AtomicUsize,
    /// One more may be called, perhaps.
    changed: Notify,
    /// When everything that is wanted was there or on its way, the last time.
    enough: Mutex<Instant>,
}

impl Places {
    pub fn new(limit: usize) -> Self {
        Places { limit, calling: AtomicUsize::new(0), changed: Notify::new(), enough: Mutex::new(Instant::now()) }
    }

    /// Somebody who has everything could not be asked for anything.
    pub fn has_enough(&self) {
        *self.enough.lock() = Instant::now();
    }

    /// Look again who may be called.
    pub fn look_again(&self) {
        self.changed.notify_one();
    }
}

/// How many addresses are called at a time. At most one in four answers, often one in fifteen.
fn calls(free: usize, limit: usize, finished: bool) -> usize {
    // (With everything there, others are only called to give them something: one after the other.)
    let most = if finished { 1 } else { limit * 5 / 2 };
    (free * 4).min(most)
}

/// What a connection holds: first it only calls, then it has a place.
pub(super) struct Seat {
    state: Arc<TorrentStateLive>,
    calling: AtomicBool,
    place: Mutex<Option<OwnedSemaphorePermit>>,
}

impl Seat {
    pub fn taken(state: Arc<TorrentStateLive>, place: OwnedSemaphorePermit) -> Self {
        Seat { state, calling: AtomicBool::new(false), place: Mutex::new(Some(place)) }
    }

    /// It has answered. False: no place is left.
    pub fn sit(&self) -> bool {
        let mut place = self.place.lock();
        if place.is_none() {
            *place = self.state.peer_semaphore.clone().try_acquire_owned().ok();
        }
        self.called();
        place.is_some()
    }

    fn called(&self) {
        if self.calling.swap(false, Ordering::Relaxed) {
            self.state.places.calling.fetch_sub(1, Ordering::Relaxed);
        }
        self.state.places.look_again();
    }
}

impl Drop for Seat {
    fn drop(&mut self) {
        drop(self.place.lock().take());
        self.called();
    }
}

/// Of those who had time to show what they can, who makes room: the slowest tenth, if they brought
/// less than the average. `brought`: bytes, and if it has everything.
fn too_slow(mut brought: Vec<(PeerHandle, u64, bool)>, average: u64, mut seeders: usize) -> Vec<PeerHandle> {
    let most = brought.len().div_ceil(10);
    brought.retain(|(_, bytes, _)| *bytes < average);
    brought.sort_unstable_by_key(|(_, bytes, _)| *bytes);
    let may_go = brought.into_iter().filter(|(_, _, seeder)| {
        let goes = seeders > SEEDERS || (!seeder && seeders == SEEDERS);
        seeders -= usize::from(goes && *seeder);
        goes
    });
    may_go.take(most).map(|(peer, ..)| peer).collect()
}

#[derive(Default)]
struct Rounds {
    /// What everybody had sent by the last time.
    sent: HashMap<PeerHandle, u64>,
    /// The most that all sent in a round, and for how many rounds it has not become more.
    best: u64,
    no_gain: u32,
}

impl Rounds {
    fn is_worth_it(&mut self, all: u64) -> bool {
        if all > self.best + self.best / 10 || self.no_gain >= PAUSE {
            (self.best, self.no_gain) = (all, 0);
        }
        self.no_gain += 1;
        self.no_gain <= TRIES
    }
}

impl TorrentStateLive {
    /// Waits until one more address may be called.
    pub(super) async fn may_call(self: &Arc<Self>) -> Seat {
        let places = &self.places;
        loop {
            let most = calls(self.peer_semaphore.available_permits(), places.limit, self.is_finished_and_no_active_streams());
            // (Only this task adds to it.)
            if places.calling.load(Ordering::Relaxed) < most {
                places.calling.fetch_add(1, Ordering::Relaxed);
                return Seat { state: self.clone(), calling: AtomicBool::new(true), place: Mutex::new(None) };
            }
            places.changed.notified().await;
        }
    }

    /// Everybody who has sent something, and how many bytes.
    pub fn who_sent(&self) -> Vec<(PeerHandle, u64)> {
        let sent = |p: &super::peer::Peer| p.stats.counters.fetched_bytes.load(Ordering::Relaxed);
        self.peers.states.iter().map(|p| (*p.key(), sent(p.value()))).filter(|(_, bytes)| *bytes > 0).collect()
    }

    pub(super) async fn task_slow_peers(state: Weak<Self>) -> crate::Result<()> {
        let mut rounds = Rounds::default();
        loop {
            tokio::time::sleep(ROUND).await;
            let Some(state) = state.upgrade() else { return Ok(()) };
            state.replace_slow_peers(&mut rounds);
        }
    }

    fn replace_slow_peers(&self, rounds: &mut Rounds) {
        let (mut now, mut brought, mut all, mut seeders) = (HashMap::new(), Vec::new(), 0, 0);
        for p in &self.peers.states {
            let Some(live) = p.value().get_live() else { continue };
            let bytes = p.value().stats.counters.fetched_bytes.load(Ordering::Relaxed);
            now.insert(*p.key(), bytes);
            seeders += usize::from(live.seeder);
            let new = bytes.saturating_sub(rounds.sent.get(p.key()).copied().unwrap_or(bytes));
            all += new;
            if live.since.elapsed() > TRIAL {
                brought.push((*p.key(), new, live.seeder));
            }
        }
        let average = all / now.len().max(1) as u64;
        rounds.sent = now;
        let full = self.peer_semaphore.available_permits() == 0;
        if full && self.peers.stats().queued > 0 && self.places.enough.lock().elapsed() > HUNGRY && rounds.is_worth_it(all) {
            for peer in too_slow(brought, average, seeders) {
                debug!(?peer, "a slow peer makes room for others");
                self.peers.with_peer_mut(peer, "replace_slow_peers", |p| {
                    // (Not again for some minutes.)
                    p.stats.backoff.by_ref().take(2).for_each(drop);
                    if let Some(live) = p.get_live() {
                        let _ = live.tx.send(WriterRequest::Disconnect(Err(anyhow::anyhow!("it is slower than the others"))));
                    }
                });
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn how_many_are_called() {
        assert_eq!(calls(60, 60, false), 150);
        assert_eq!(calls(10, 60, false), 40);
        assert_eq!(calls(0, 60, false), 0);
        assert_eq!(calls(60, 60, true), 1);
        assert_eq!(calls(1, 1, false), 2);
    }

    #[test]
    fn who_makes_room() {
        let peer = |n: u16| PeerHandle::from(([1, 2, 3, 4], n));
        // 3 bring nearly everything, like in real life.
        let brought = |seeder: bool| -> Vec<_> {
            (1..=60).map(|n| (peer(n), if n <= 3 { 10_000 } else { u64::from(n) }, seeder)).collect()
        };
        let average = 30_000 / 60;
        assert_eq!(too_slow(brought(true), average, 60), (4..=9).map(peer).collect::<Vec<_>>());
        // Too few have everything: they stay, and so does everybody when there are fewer still.
        assert_eq!(too_slow(brought(true), average, 7).len(), 2);
        assert_eq!(too_slow(brought(false), average, 5).len(), 6);
        assert!(too_slow(brought(false), average, 4).is_empty());
        // Never one that is as fast as the average, or when nobody sends anything.
        let same = |bytes| (1..=60).map(|n| (peer(n), bytes, true)).collect::<Vec<_>>();
        assert!(too_slow(same(100), 100, 60).is_empty() && too_slow(same(0), 0, 60).is_empty());
    }

    #[test]
    fn it_stops_when_it_brings_nothing() {
        let mut rounds = Rounds::default();
        let worth = |rounds: &mut Rounds, all, n| (0..n).filter(|_| rounds.is_worth_it(all)).count();
        assert_eq!(worth(&mut rounds, 1000, 4), 4);
        // More than before: it goes on. The same: it waits, and tries again later.
        assert_eq!(worth(&mut rounds, 1200, 36), 6);
        assert_eq!(worth(&mut rounds, 1200, 36), 6);
        assert_eq!(worth(&mut rounds, 2000, 1), 1);
    }
}
