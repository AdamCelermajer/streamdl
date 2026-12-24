//! What we know about each server: how many connections we have open to it, and how many it
//! accepts. When a server refuses a connection while it is serving others of ours, the number
//! it was serving becomes its limit. After a pause, one connection over the limit is tried: if
//! the server accepts it the limit goes up and the next try comes soon, if not the pause
//! doubles (15 s up to 5 min). Always one extra connection at a time, never a burst.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Most connections to one server, when it never refused any.
pub const MAX_CONNS_PER_HOST: usize = 64;
const BACKOFF_MIN: Duration = Duration::from_secs(15);
const BACKOFF_MAX: Duration = Duration::from_secs(300);
/// After the server accepted one more connection, the next one is tried this much later.
const NEXT_TRY_AFTER_SUCCESS: Duration = Duration::from_secs(2);

#[derive(Default)]
pub struct Hosts {
    map: Mutex<HashMap<String, HostState>>,
}

#[derive(Default)]
struct HostState {
    /// Connections open or being opened.
    active: usize,
    /// Connections the server accepted (answered with data).
    established: usize,
    /// Most connections the server accepts, once it refused one.
    ceiling: Option<usize>,
    backoff: Duration,
    /// From then on, one connection over the ceiling may be tried.
    try_more_at: Option<Instant>,
    /// A fixed most connections, for a connection group (see `try_acquire_capped`).
    cap: Option<usize>,
    /// Most connections open at once so far (for tests).
    peak: usize,
}

impl HostState {
    fn limit(&self, now: Instant) -> usize {
        let learned = match self.ceiling {
            None => MAX_CONNS_PER_HOST,
            Some(c) if self.try_more_at.is_some_and(|t| now >= t) => (c + 1).min(MAX_CONNS_PER_HOST),
            Some(c) => c,
        };
        self.cap.map_or(learned, |cap| learned.min(cap))
    }
}

/// The right to keep one connection open to a server. Dropping it frees the slot.
pub struct HostPermit {
    hosts: Arc<Hosts>,
    host: String,
    established: bool,
    /// This connection is the one tried over the server's known limit.
    probe: bool,
}

impl Hosts {
    pub fn new() -> Arc<Hosts> {
        Arc::new(Hosts::default())
    }

    /// The most connections `host` should get in total right now.
    pub fn limit(&self, host: &str) -> usize {
        let now = Instant::now();
        self.map.lock().unwrap().get(host).map_or(MAX_CONNS_PER_HOST, |st| st.limit(now))
    }

    /// How many more connections `host` may get right now.
    pub fn room(&self, host: &str) -> usize {
        let now = Instant::now();
        self.map
            .lock()
            .unwrap()
            .get(host)
            .map_or(MAX_CONNS_PER_HOST, |st| st.limit(now).saturating_sub(st.active))
    }

    /// A slot for a new connection, if the server's limit allows one.
    pub fn try_acquire(self: &Arc<Self>, host: &str) -> Option<HostPermit> {
        let now = Instant::now();
        let mut map = self.map.lock().unwrap();
        let st = map.entry(host.to_string()).or_default();
        if st.active >= st.limit(now) {
            return None;
        }
        let probe = st.ceiling.is_some_and(|c| st.active >= c);
        if probe {
            st.try_more_at = None; // one try at a time
        }
        st.active += 1;
        st.peak = st.peak.max(st.active);
        Some(HostPermit { hosts: self.clone(), host: host.to_string(), established: false, probe })
    }
}

impl Hosts {
    /// Like `try_acquire`, for a connection group (e.g. a CDN server shared by many
    /// files): never more than `cap` connections at once in `group`, across all files.
    pub fn try_acquire_capped(self: &Arc<Self>, group: &str, cap: usize) -> Option<HostPermit> {
        self.map.lock().unwrap().entry(group.to_string()).or_default().cap = Some(cap.max(1));
        self.try_acquire(group)
    }

    /// Most connections `host` had open at once.
    #[cfg(test)]
    pub fn peak(&self, host: &str) -> usize {
        self.map.lock().unwrap().get(host).map_or(0, |st| st.peak)
    }
}

impl HostPermit {
    pub fn host(&self) -> &str {
        &self.host
    }

    /// The server answered this connection with data.
    pub fn accepted(&mut self) {
        if self.established {
            return;
        }
        self.established = true;
        let now = Instant::now();
        let mut map = self.hosts.map.lock().unwrap();
        let st = map.entry(self.host.clone()).or_default();
        st.established += 1;
        if let Some(c) = st.ceiling {
            if st.established > c {
                st.ceiling = Some(st.established.min(MAX_CONNS_PER_HOST));
            }
        }
        if self.probe {
            self.probe = false;
            st.backoff = BACKOFF_MIN;
            st.try_more_at = Some(now + NEXT_TRY_AFTER_SUCCESS);
        }
    }

    /// The server refused this connection ("too many connections/requests"). Returns true when
    /// that is the server's connection limit (it is serving other connections of ours), false
    /// when it refuses everything right now.
    pub fn refused(&mut self) -> bool {
        let now = Instant::now();
        let mut map = self.hosts.map.lock().unwrap();
        let st = map.entry(self.host.clone()).or_default();
        let others = st.established - usize::from(self.established);
        if others == 0 {
            return false;
        }
        st.ceiling = Some(others);
        st.backoff = if self.probe { (st.backoff * 2).clamp(BACKOFF_MIN, BACKOFF_MAX) } else { st.backoff.max(BACKOFF_MIN) };
        st.try_more_at = Some(now + st.backoff);
        self.probe = false;
        true
    }
}

impl Drop for HostPermit {
    fn drop(&mut self) {
        let mut map = self.hosts.map.lock().unwrap();
        if let Some(st) = map.get_mut(&self.host) {
            st.active = st.active.saturating_sub(1);
            if self.established {
                st.established = st.established.saturating_sub(1);
            }
            if self.probe && st.try_more_at.is_none() {
                // The try ended without an answer either way: allow another one soon.
                st.try_more_at = Some(Instant::now() + Duration::from_secs(1));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn state<R>(hosts: &Hosts, f: impl FnOnce(&mut HostState) -> R) -> R {
        f(hosts.map.lock().unwrap().get_mut("h").unwrap())
    }

    #[test]
    fn learns_the_limit_then_tries_one_more_at_a_time() {
        let hosts = Hosts::new();
        let mut a = hosts.try_acquire("h").unwrap();
        let mut b = hosts.try_acquire("h").unwrap();
        let mut c = hosts.try_acquire("h").unwrap();
        a.accepted();
        b.accepted();
        // The third is refused while two others work: the limit is 2.
        assert!(c.refused());
        drop(c);
        assert_eq!(hosts.limit("h"), 2);
        assert_eq!(hosts.room("h"), 0);
        assert!(hosts.try_acquire("h").is_none());
        // After the pause exactly one more may be tried.
        state(&hosts, |st| st.try_more_at = Some(Instant::now()));
        let mut d = hosts.try_acquire("h").unwrap();
        assert!(d.probe);
        assert!(hosts.try_acquire("h").is_none());
        d.accepted();
        assert_eq!(state(&hosts, |st| st.ceiling), Some(3));
        assert!(state(&hosts, |st| st.try_more_at).is_some());
        // A refused try doubles the pause.
        state(&hosts, |st| st.try_more_at = Some(Instant::now()));
        let mut e = hosts.try_acquire("h").unwrap();
        assert!(e.refused());
        assert_eq!(state(&hosts, |st| st.backoff), BACKOFF_MIN * 2);
        assert_eq!(state(&hosts, |st| st.ceiling), Some(3));
        drop((a, b, d, e));
        assert_eq!(state(&hosts, |st| (st.active, st.established)), (0, 0));
    }

    #[test]
    fn capped_group_never_exceeds_its_cap() {
        let hosts = Hosts::new();
        let permits: Vec<HostPermit> = (0..20).filter_map(|_| hosts.try_acquire_capped("cdn", 16)).collect();
        assert_eq!(permits.len(), 16);
        assert_eq!(hosts.peak("cdn"), 16);
        assert!(hosts.try_acquire_capped("cdn", 16).is_none());
        assert_eq!(hosts.room("cdn"), 0);
        // Other servers are not affected.
        assert!(hosts.try_acquire("h").is_some());
        drop(permits);
        assert_eq!(hosts.room("cdn"), 16);
    }

    #[test]
    fn refusal_with_nothing_else_open_is_not_a_limit() {
        let hosts = Hosts::new();
        let mut a = hosts.try_acquire("h").unwrap();
        assert!(!a.refused());
        assert_eq!(hosts.limit("h"), MAX_CONNS_PER_HOST);
        drop(a);
        assert_eq!(hosts.room("h"), MAX_CONNS_PER_HOST);
    }

    #[test]
    fn a_try_that_ends_without_answer_allows_another() {
        let hosts = Hosts::new();
        let mut a = hosts.try_acquire("h").unwrap();
        a.accepted();
        let mut b = hosts.try_acquire("h").unwrap();
        assert!(b.refused());
        drop(b);
        state(&hosts, |st| st.try_more_at = Some(Instant::now()));
        let c = hosts.try_acquire("h").unwrap();
        assert!(c.probe);
        drop(c);
        assert!(state(&hosts, |st| st.try_more_at).is_some());
        drop(a);
    }
}
