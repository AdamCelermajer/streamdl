//! Live numbers shared between the engine, the tuner and the user interfaces.

use std::sync::atomic::{AtomicBool, AtomicU64, AtomicU8, AtomicUsize, Ordering::Relaxed};
use std::sync::Mutex;
use std::time::Duration;

use tokio::sync::mpsc;

/// Receives the lines of the activity log ("[done] ...", "[retry] ...").
pub type Logger = mpsc::UnboundedSender<String>;

pub const UNKNOWN: u64 = u64::MAX;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Phase {
    Connecting = 0,
    Downloading = 1,
    Finishing = 2,
}

/// Live numbers for one file. Lives as long as its link is in the list.
pub struct FileProgress {
    pub id: u64,
    name: Mutex<String>,
    /// `name` is the file's name (until it is known, `name` is the link).
    named: AtomicBool,
    size: AtomicU64,
    /// Bytes of the file we have (on disk or about to be written).
    pub received: AtomicU64,
    /// Connections receiving data right now.
    pub conns: AtomicUsize,
    /// Connections open or being opened (what the tuner counts).
    pub workers: AtomicUsize,
    /// Connections the tuner wants this file to use.
    pub target_conns: AtomicUsize,
    /// Most connections the file can use: 0 while not known yet, 1 for a single stream.
    pub max_conns: AtomicUsize,
    phase: AtomicU8,
    /// What is happening besides receiving data, for the UI. Empty when there is nothing to say.
    note: Mutex<String>,
    /// Plugins are being asked about the link: the file waits, it does not download yet.
    resolving: AtomicBool,
    /// See `early`; 0: never.
    early_below: AtomicU64,
}

impl FileProgress {
    pub fn new(id: u64, name: String) -> Self {
        FileProgress {
            id,
            name: Mutex::new(name),
            named: AtomicBool::new(false),
            size: AtomicU64::new(UNKNOWN),
            received: AtomicU64::new(0),
            conns: AtomicUsize::new(0),
            workers: AtomicUsize::new(0),
            target_conns: AtomicUsize::new(1),
            max_conns: AtomicUsize::new(0),
            phase: AtomicU8::new(Phase::Connecting as u8),
            note: Mutex::new(String::new()),
            resolving: AtomicBool::new(false),
            early_below: AtomicU64::new(0),
        }
    }
    /// The file can be had elsewhere and not much of it is here: a server that does not send it
    /// is given up soon.
    pub fn early(&self) -> bool {
        self.received.load(Relaxed) < self.early_below.load(Relaxed)
    }
    /// `early` while there are fewer bytes than `below`; 0: never.
    pub fn set_early_below(&self, below: u64) {
        self.early_below.store(below, Relaxed);
    }
    /// See the field `resolving`.
    pub fn resolving(&self) -> bool {
        self.resolving.load(Relaxed)
    }
    pub fn set_resolving(&self, on: bool) {
        self.resolving.store(on, Relaxed);
    }
    pub fn note(&self) -> String {
        self.note.lock().unwrap().clone()
    }
    pub fn set_note(&self, note: &str) {
        let mut n = self.note.lock().unwrap();
        if *n != note {
            *n = note.to_string();
        }
    }
    pub fn name(&self) -> String {
        self.name.lock().unwrap().clone()
    }
    pub fn set_name(&self, name: &str) {
        *self.name.lock().unwrap() = name.to_string();
        self.named.store(true, Relaxed);
    }
    /// The file's name on disk (inside the item's folder), once it is known. (`name` is the
    /// link until then.)
    pub fn file_name(&self) -> Option<String> {
        self.named.load(Relaxed).then(|| self.name())
    }
    pub fn size(&self) -> Option<u64> {
        match self.size.load(Relaxed) {
            UNKNOWN => None,
            s => Some(s),
        }
    }
    pub fn set_size(&self, size: Option<u64>) {
        self.size.store(size.unwrap_or(UNKNOWN), Relaxed);
    }
    pub fn set_phase(&self, p: Phase) {
        self.phase.store(p as u8, Relaxed);
    }
    pub fn phase(&self) -> Phase {
        match self.phase.load(Relaxed) {
            1 => Phase::Downloading,
            2 => Phase::Finishing,
            _ => Phase::Connecting,
        }
    }
    /// Bytes still to download, if the size is known.
    pub fn remaining(&self) -> Option<u64> {
        self.size().map(|s| s.saturating_sub(self.received.load(Relaxed)))
    }
}

/// Counters for the whole program.
#[derive(Default)]
pub struct Stats {
    /// Bytes received from the network.
    pub net_bytes: AtomicU64,
    /// Connections given up because nothing, or far less than over the others, came over them.
    pub replaced: AtomicU64,
}

pub fn fmt_bytes(n: u64) -> String {
    const K: f64 = 1024.0;
    let f = n as f64;
    if f < K {
        format!("{n} B")
    } else if f < K * K {
        format!("{:.1} KB", f / K)
    } else if f < K * K * K {
        format!("{:.1} MB", f / (K * K))
    } else if f < K * K * K * K {
        format!("{:.2} GB", f / (K * K * K))
    } else {
        format!("{:.2} TB", f / (K * K * K * K))
    }
}

pub fn fmt_duration(d: Duration) -> String {
    let s = d.as_secs();
    if s < 60 {
        format!("{s}s")
    } else if s < 3600 {
        format!("{}m{:02}s", s / 60, s % 60)
    } else {
        format!("{}h{:02}m", s / 3600, (s % 3600) / 60)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formatting() {
        assert_eq!(fmt_bytes(0), "0 B");
        assert_eq!(fmt_bytes(1536), "1.5 KB");
        assert_eq!(fmt_bytes(3 * 1024 * 1024 * 1024), "3.00 GB");
        assert_eq!(fmt_duration(Duration::from_secs(59)), "59s");
        assert_eq!(fmt_duration(Duration::from_secs(62)), "1m02s");
        assert_eq!(fmt_duration(Duration::from_secs(3720)), "1h02m");
    }
}
