//! What we know about each server: how many connections we have open to it, and how many it
//! accepts. When a server refuses a connection while it is serving others of ours, the number
//! it was serving becomes its limit. After a pause, one connection over the limit is tried: if
//! the server accepts it the limit goes up and the next try comes soon, if not the pause
//! doubles (15 s up to 5 min). Always one extra connection at a time, never a burst.
//!
//! With a list that is worked on in order (`Hosts::with_total`) there is also a most for all
//! servers together, and a server's limit for each file is told from its limit for all of them.

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Most connections to one server, when it never refused any.
pub const MAX_CONNS_PER_HOST: usize = 64;
const BACKOFF_MIN: Duration = Duration::from_secs(15);
/// With a list in order the first tries come sooner: whoever has the room there is matters more.
const BACKOFF_MIN_IN_ORDER: Duration = Duration::from_secs(3);
const BACKOFF_MAX: Duration = Duration::from_secs(300);
/// A server may still count a connection that was closed this short a time ago: a refusal then
/// says nothing about its limits.
const JUST_CLOSED: Duration = Duration::from_secs(1);
/// After the server accepted one more connection, the next one is tried this much later.
const NEXT_TRY_AFTER_SUCCESS: Duration = Duration::from_secs(2);

#[derive(Default)]
pub struct Hosts {
    map: Mutex<HashMap<String, HostState>>,
    /// Most connections to all servers together (`with_total`).
    most: Option<usize>,
    /// Permits there are now.
    open: AtomicUsize,
}

/// The connections of one file to a server.
#[derive(Default, Clone, Copy)]
struct FileConns {
    active: usize,
    established: usize,
}

/// The most connections a server accepts for one file, once it refused one because of that.
#[derive(Default)]
struct EachFile {
    ceiling: Option<usize>,
    backoff: Duration,
    try_more_at: Option<Instant>,
    /// The file that tries one more now.
    tries: Option<u64>,
}

impl EachFile {
    fn limit(&self, now: Instant) -> usize {
        match self.ceiling {
            None => MAX_CONNS_PER_HOST,
            Some(c) => c + usize::from(self.try_more_at.is_some_and(|t| now >= t)),
        }
    }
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
    /// One is being tried.
    tries: bool,
    /// The ceiling may come from a refusal that was about one file only.
    unsure: bool,
    /// A fixed most connections, for a connection group (see `try_acquire_capped`).
    cap: Option<usize>,
    /// Most connections open at once so far (for tests).
    peak: usize,
    files: HashMap<u64, FileConns>,
    each_file: EachFile,
    /// When a connection to it was last closed.
    closed_at: Option<Instant>,
    /// No new connection before this.
    rest_until: Option<Instant>,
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
    /// The file it is for, and whether it is the one tried over the limit for each file.
    file: Option<u64>,
    file_probe: bool,
}

impl Hosts {
    pub fn new() -> Arc<Hosts> {
        Arc::new(Hosts::default())
    }

    /// Never more than `most` connections, all servers and files together; and what a server
    /// allows for each file is learned (`limit_each`).
    pub fn with_total(most: usize) -> Arc<Hosts> {
        Arc::new(Hosts { most: Some(most), ..Hosts::default() })
    }

    /// See `with_total`.
    pub fn in_order(&self) -> bool {
        self.most.is_some()
    }

    /// The first pause before one connection over a limit is tried.
    fn backoff_min(&self) -> Duration {
        if self.in_order() { BACKOFF_MIN_IN_ORDER } else { BACKOFF_MIN }
    }

    /// The most connections `file` should get from `host` right now, with the one it tries.
    pub fn limit_each(&self, host: &str, file: u64) -> usize {
        let now = Instant::now();
        let map = self.map.lock().unwrap();
        map.get(host).map_or(MAX_CONNS_PER_HOST, |st| st.each_file.limit(now) + usize::from(st.each_file.tries == Some(file)))
    }

    /// The most connections `host` should get in total right now, with the one that is tried.
    pub fn limit(&self, host: &str) -> usize {
        let now = Instant::now();
        self.map.lock().unwrap().get(host).map_or(MAX_CONNS_PER_HOST, |st| st.limit(now) + usize::from(st.tries))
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
        self.acquire(host, None)
    }

    /// `try_acquire` for a connection of `file`: also within the limit for each file.
    pub fn try_acquire_for(self: &Arc<Self>, host: &str, file: u64) -> Option<HostPermit> {
        self.acquire(host, Some(file).filter(|_| self.in_order()))
    }

    fn acquire(self: &Arc<Self>, host: &str, file: Option<u64>) -> Option<HostPermit> {
        let now = Instant::now();
        let mut map = self.map.lock().unwrap();
        if self.most.is_some_and(|most| self.open.load(SeqCst) >= most) {
            return None;
        }
        let st = map.entry(host.to_string()).or_default();
        if st.active >= st.limit(now) || st.rest_until.is_some_and(|t| now < t) {
            return None;
        }
        let mut file_probe = false;
        if let Some(file) = file {
            let mine = st.files.get(&file).copied().unwrap_or_default().active;
            if mine >= st.each_file.limit(now) {
                return None;
            }
            file_probe = st.each_file.ceiling.is_some_and(|c| mine >= c);
            if file_probe {
                st.each_file.try_more_at = None;
                st.each_file.tries = Some(file);
            }
            st.files.entry(file).or_default().active += 1;
        }
        let probe = st.ceiling.is_some_and(|c| st.active >= c);
        if probe {
            st.try_more_at = None; // one try at a time
            st.tries = true;
        }
        st.active += 1;
        st.peak = st.peak.max(st.active);
        self.open.fetch_add(1, SeqCst);
        Some(HostPermit { hosts: self.clone(), host: host.to_string(), established: false, probe, file, file_probe })
    }
}

impl Hosts {
    /// Like `try_acquire`, for a connection group (e.g. a CDN server shared by many
    /// files): never more than `cap` connections at once in `group`, across all files.
    pub fn try_acquire_capped(self: &Arc<Self>, group: &str, cap: usize) -> Option<HostPermit> {
        self.map.lock().unwrap().entry(group.to_string()).or_default().cap = Some(cap.max(1));
        self.try_acquire(group)
    }

    /// What is known of the servers now, for a trace.
    #[cfg(test)]
    pub fn told(&self) -> String {
        let now = Instant::now();
        let secs = |t: Option<Instant>| t.map_or("-".into(), |t| format!("{:.0}", t.saturating_duration_since(now).as_secs_f64()));
        let map = self.map.lock().unwrap();
        map.values().map(|st| format!("open {}/{} of {:?} more {} each {:?} more {}", st.established, st.active, st.ceiling, secs(st.try_more_at), st.each_file.ceiling, secs(st.each_file.try_more_at))).collect()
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
        let least = self.hosts.backoff_min();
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
            st.tries = false;
            st.backoff = least;
            st.try_more_at = Some(now + NEXT_TRY_AFTER_SUCCESS);
            if std::mem::take(&mut st.unsure) {
                (st.ceiling, st.try_more_at) = (None, None);
            }
        }
        if let Some(mine) = self.file.and_then(|f| st.files.get_mut(&f)) {
            mine.established += 1;
            let each = &mut st.each_file;
            if each.ceiling.is_some_and(|c| mine.established > c) {
                each.ceiling = Some(mine.established);
            }
            if std::mem::take(&mut self.file_probe) {
                each.tries = None;
                each.backoff = least;
                each.try_more_at = Some(now + NEXT_TRY_AFTER_SUCCESS);
            }
        }
    }

    /// The server refused this connection ("too many connections/requests"). Returns true when
    /// that is the server's connection limit (it is serving other connections of ours), false
    /// when it refuses everything right now.
    pub fn refused(&mut self) -> bool {
        let known = self.is_limit();
        #[cfg(test)]
        if std::env::var_os("LAB_TRACE").is_some() {
            println!("  refused, file {:?}: {}", self.file, self.hosts.told());
        }
        known
    }

    fn is_limit(&mut self) -> bool {
        let least = self.hosts.backoff_min();
        let now = Instant::now();
        let hosts = self.hosts.clone();
        let mut map = hosts.map.lock().unwrap();
        let st = map.entry(self.host.clone()).or_default();
        let others = st.established - usize::from(self.established);
        if others == 0 {
            return false;
        }
        if self.probe {
            st.tries = false;
        }
        if self.file_probe {
            st.each_file.tries = None;
        }
        if let Some(file) = self.file {
            if st.closed_at.is_some_and(|t| now < t + JUST_CLOSED) {
                st.rest_until = Some(now + JUST_CLOSED);
                self.probe_again(st, now);
                return true;
            }
            // Refused although the server has served more of ours at once: then it is this file
            // that has enough. When no other file is open, it can be either.
            let mine = st.files.get(&file).map_or(0, |f| f.established) - usize::from(self.established);
            let fewer = !self.probe && st.ceiling.is_some_and(|c| others < c);
            // It has as many as the server is known to allow each file.
            let full = st.each_file.ceiling.is_some_and(|c| mine >= c);
            if mine > 0 && (mine == others || fewer || full) {
                let each = &mut st.each_file;
                each.backoff = if self.file_probe { (each.backoff * 2).clamp(least, BACKOFF_MAX) } else { each.backoff.max(least) };
                each.ceiling = Some(mine);
                each.try_more_at = Some(now + each.backoff);
                self.file_probe = false;
                if fewer {
                    // The server's own limit is not known after all: the next file may try.
                    st.try_more_at = Some(now);
                    st.unsure = true;
                    return true;
                }
                if full {
                    // Another file may still get one.
                    if std::mem::take(&mut self.probe) {
                        st.try_more_at = Some(now + NEXT_TRY_AFTER_SUCCESS);
                    }
                    return true;
                }
                if st.ceiling.is_none() {
                    st.ceiling = Some(others);
                    st.unsure = true;
                    st.backoff = least;
                    st.try_more_at = Some(now + NEXT_TRY_AFTER_SUCCESS);
                    return true;
                }
            }
        }
        st.ceiling = Some(others);
        st.unsure = false;
        st.backoff = if self.probe { (st.backoff * 2).clamp(least, BACKOFF_MAX) } else { st.backoff.max(least) };
        st.try_more_at = Some(now + st.backoff);
        self.probe = false;
        true
    }

    /// A try over a limit that ended without an answer either way: another one may follow soon.
    fn probe_again(&mut self, st: &mut HostState, now: Instant) {
        let soon = Some(now + Duration::from_secs(1));
        if std::mem::take(&mut self.probe) {
            st.tries = false;
            st.try_more_at = st.try_more_at.or(soon);
        }
        if std::mem::take(&mut self.file_probe) {
            st.each_file.tries = None;
            st.each_file.try_more_at = st.each_file.try_more_at.or(soon);
        }
    }
}

impl Drop for HostPermit {
    fn drop(&mut self) {
        let hosts = self.hosts.clone();
        let mut map = hosts.map.lock().unwrap();
        if let Some(st) = map.get_mut(&self.host) {
            st.active = st.active.saturating_sub(1);
            if self.established {
                st.established = st.established.saturating_sub(1);
            }
            let now = Instant::now();
            self.probe_again(st, now);
            if let Some(file) = self.file {
                if self.established {
                    st.closed_at = Some(now);
                }
                if let Some(mine) = st.files.get_mut(&file) {
                    mine.active -= 1;
                    mine.established -= usize::from(self.established);
                    if mine.active == 0 {
                        st.files.remove(&file);
                    }
                }
            }
            self.hosts.open.fetch_sub(1, SeqCst);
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
