//! A torrent's video for the player of a computer, which takes the bytes from here (`play`)
//! instead of asking the server on this device for them.

use std::io::SeekFrom;
use std::sync::atomic::Ordering::SeqCst;
use std::sync::{Arc, Mutex, MutexGuard, Weak};

use librqbit::FileStream;
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio::sync::watch as signal;

use super::server::{Counted, SILENT_WAIT};
use super::watch::{unless_silent, Watch};
use super::{Ready, Torrents};
use crate::ctx::runtime;
use crate::play::Bytes;

static ENGINES: Mutex<Vec<Weak<Torrents>>> = Mutex::new(Vec::new());

fn engines() -> MutexGuard<'static, Vec<Weak<Torrents>>> {
    ENGINES.lock().unwrap_or_else(|e| e.into_inner())
}

/// Its addresses can be read from now on.
pub(super) fn serves(torrents: &Arc<Torrents>) {
    let mut engines = engines();
    engines.retain(|e| e.strong_count() > 0);
    engines.push(Arc::downgrade(torrents));
}

fn find(url: &str) -> Option<(Arc<Torrents>, u64)> {
    let engines: Vec<_> = engines().iter().filter_map(Weak::upgrade).collect();
    engines.into_iter().find_map(|t| {
        let id = t.server.get()?.watch_in(url)?;
        Some((t, id))
    })
}

pub(crate) fn is_ours(url: &str) -> bool {
    find(url).is_some()
}

/// None: the address was given back.
pub(crate) fn read(url: &str) -> Option<Arc<dyn Bytes>> {
    let (torrents, id) = find(url)?;
    let watch = torrents.watch_of(id)?;
    Some(Arc::new(Reader { torrents, watch, at: Mutex::new(At { pos: 0, begun: false }), closed: signal::channel(false).0 }))
}

/// The video as it is read. (The [Watch] has it: it closes it when the player is paused for long.)
pub(super) struct Open {
    video: FileStream,
    ready: Arc<Ready>,
}

struct Reader {
    torrents: Arc<Torrents>,
    watch: Arc<Watch>,
    at: Mutex<At>,
    closed: signal::Sender<bool>,
}

struct At {
    pos: u64,
    /// Something was read.
    begun: bool,
}

impl Reader {
    fn at(&self) -> MutexGuard<'_, At> {
        self.at.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// None: nobody sends.
    async fn next(&self, pos: u64, into: &mut [u8]) -> Option<std::io::Result<usize>> {
        let (w, silence) = (&*self.watch, self.torrents.rules.silence);
        let wait = if w.silent.load(SeqCst) { SILENT_WAIT.min(silence) } else { silence };
        let mut open = match w.reader().take() {
            Some(open) => open,
            None => {
                let ready = self.torrents.torrent_of(w, wait).await?;
                match ready.handle.clone().stream_from(w.file, pos).await {
                    Ok(video) => Open { video, ready },
                    Err(e) => return Some(Err(std::io::Error::other(e))),
                }
            }
        };
        w.started();
        if open.video.position() != pos {
            if let Err(e) = open.video.seek(SeekFrom::Start(pos)).await {
                return Some(Err(e));
            }
        }
        let n = unless_silent(&open.ready, wait, w.file, pos, open.video.read(into)).await?;
        if n.is_ok() {
            *w.reader() = Some(open);
        }
        Some(n)
    }
}

impl Bytes for Reader {
    fn read(&self, into: &mut [u8]) -> i64 {
        let mut at = self.at();
        if into.is_empty() || at.pos >= self.watch.len {
            return 0;
        }
        let _counted = Counted::new(&self.watch);
        let (mut closed, mut ended) = (self.closed.subscribe(), self.watch.ended.subscribe());
        let mut failed = false;
        loop {
            let read = runtime().block_on(async {
                tokio::select! {
                    biased;
                    _ = closed.wait_for(|c| *c) => Err(()),
                    _ = ended.wait_for(|e| *e) => Err(()),
                    r = self.next(at.pos, into) => Ok(r),
                }
            });
            match read {
                Err(()) => return -1,
                Ok(Some(Ok(n))) => {
                    self.watch.silent.store(false, SeqCst);
                    self.watch.touch();
                    at.pos += n as u64;
                    at.begun = true;
                    self.watch.read_to.store(at.pos, SeqCst);
                    return n as i64;
                }
                // (In the middle of a video the player waits, and shows that nobody sends.)
                Ok(None) => {
                    self.watch.silent.store(true, SeqCst);
                    if !at.begun {
                        return -1;
                    }
                }
                // Once more: the torrent may have been opened anew.
                Ok(Some(Err(_))) if !failed => failed = true,
                Ok(Some(Err(_))) => return -1,
            }
        }
    }
    fn seek(&self, to: u64) -> bool {
        let can = to <= self.watch.len;
        if can {
            self.at().pos = to;
            // (Now, not with the first byte: after a jump nothing of the old place counts.)
            self.watch.reads_from(to);
        }
        can
    }
    fn len(&self) -> Option<u64> {
        Some(self.watch.len)
    }
    fn cancel(&self) {
        self.closed.send_replace(true);
    }
}
