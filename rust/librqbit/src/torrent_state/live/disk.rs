//! StreamDL: how what has arrived gets into the files.
//!
//! Nobody reads a piece before all of it is there and checked. So its blocks wait in memory until it
//! is complete, or until there are many of them, and then one thread writes them together. (Upstream
//! writes every block of 16 KB by itself, from whatever thread has received it: thousands of times a
//! second a network thread is held up by the disk and another one takes over its work.)

use std::{collections::HashSet, sync::Arc};

use anyhow::Context;
use librqbit_core::{
    constants::CHUNK_SIZE,
    lengths::{ChunkInfo, ValidPieceIndex},
};
use parking_lot::{Mutex, MutexGuard};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};
use tracing::{error, trace, warn};

use super::TorrentStateLive;
use crate::{
    peer_connection::WriterRequest,
    piece_tracker::Claim,
    type_aliases::PeerHandle,
};

/// Blocks of unfinished pieces that wait for more.
const TOGETHER: usize = 128;
/// Blocks in memory in all. A disk that is slower than the line makes the peers wait.
const ROOM: usize = 4 * TOGETHER;
/// The longest single write.
const LONGEST: usize = 64 * CHUNK_SIZE as usize;

struct Block {
    chunk: ChunkInfo,
    from: PeerHandle,
    data: Box<[u8]>,
    _room: OwnedSemaphorePermit,
}

#[derive(Default)]
struct Queue {
    blocks: Vec<Block>,
    /// Pieces that have all their blocks.
    complete: HashSet<ValidPieceIndex>,
    writing: bool,
}

impl Queue {
    fn is_due(&self) -> bool {
        !self.complete.is_empty() || self.blocks.len() >= TOGETHER
    }

    /// What is written now, in the order of the file.
    fn take(&mut self) -> Vec<Block> {
        let complete = std::mem::take(&mut self.complete);
        let all = self.blocks.len() >= TOGETHER;
        let mut blocks: Vec<_> = self.blocks.extract_if(.., |b| all || complete.contains(&b.chunk.piece_index)).collect();
        blocks.sort_unstable_by_key(|b| (b.chunk.piece_index.get(), b.chunk.chunk_index));
        blocks
    }
}

pub(super) struct Disk {
    queue: Mutex<Queue>,
    /// Held while the files are written.
    files: Mutex<()>,
    room: Arc<Semaphore>,
}

impl Default for Disk {
    fn default() -> Self {
        Disk { queue: Default::default(), files: Default::default(), room: Arc::new(Semaphore::new(ROOM)) }
    }
}

impl Disk {
    /// Waits for the write that is under way. What the piece tracker has given up before is not
    /// written any more after it.
    pub fn settle(&self) {
        drop(self.hold());
    }

    /// The same, and nothing is written as long as this is held. (To be asked for before the torrent's
    /// state is locked.)
    pub fn hold(&self) -> MutexGuard<'_, ()> {
        self.files.lock()
    }
}

impl TorrentStateLive {
    /// Takes over a block that `from` has sent, if it is still needed.
    pub(super) async fn block_arrived(self: &Arc<Self>, chunk: ChunkInfo, from: PeerHandle, data: [&[u8]; 2]) -> anyhow::Result<()> {
        let room = self.disk.room.clone().acquire_owned().await?;
        let data = data.concat().into_boxed_slice();
        let (also_asked, start) = {
            // (Held until the block is in the queue: who claims the last one finds all others there.)
            let mut q = self.disk.queue.lock();
            // From here on nobody else brings this block.
            let Claim::Write { also_asked, last } =
                self.lock_write("claim_chunk").get_pieces_mut()?.claim_chunk(chunk.piece_index, chunk.chunk_index, from)
            else {
                trace!("chunk {chunk:?} is there already");
                return Ok(());
            };
            q.blocks.push(Block { chunk, from, data, _room: room });
            if last {
                q.complete.insert(chunk.piece_index);
            }
            (also_asked, q.is_due() && !std::mem::replace(&mut q.writing, true))
        };
        if start {
            let state = self.clone();
            tokio::task::spawn_blocking(move || state.write_what_is_due());
        }
        if let Some(other) = also_asked {
            self.peers.with_live_mut(other, "cancel_late", |live| live.cancel_requests(|c| *c == chunk));
        }
        Ok(())
    }

    fn write_what_is_due(&self) {
        loop {
            let blocks = {
                let mut q = self.disk.queue.lock();
                if !q.is_due() {
                    q.writing = false;
                    return;
                }
                q.take()
            };
            if let Err(e) = self.write_blocks(blocks) {
                // (Paused: the files are somebody else's, and what is unfinished is fetched again.)
                if self.lock_read("write_blocks").get_chunks().is_ok() {
                    error!(id = self.shared.id, info_hash = ?self.shared.info_hash, "FATAL: error writing to disk: {e:#}");
                    let _ = self.on_fatal_error(e);
                }
                return;
            }
        }
    }

    fn write_blocks(&self, mut blocks: Vec<Block>) -> anyhow::Result<()> {
        let files = self.disk.files.lock();
        {
            // Some may not be wanted any more: their file was given up.
            let g = self.lock_read("is_writing");
            let pieces = g.pieces.as_ref().context("paused")?;
            blocks.retain(|b| pieces.is_writing(b.chunk.piece_index, b.chunk.chunk_index, b.from));
        }
        let start = |b: &Block| self.lengths.chunk_absolute_offset(&b.chunk);
        let mut joined = Vec::new();
        for run in blocks.chunk_by(|a, b| start(a) + a.data.len() as u64 == start(b)) {
            for part in run.chunks(LONGEST / CHUNK_SIZE as usize) {
                let data = match part {
                    [one] => &one.data,
                    many => {
                        joined.clear();
                        many.iter().for_each(|b| joined.extend_from_slice(&b.data));
                        joined.as_slice()
                    }
                };
                self.file_ops().write(start(&part[0]), data)?;
            }
        }
        drop(files);
        let complete: Vec<(ValidPieceIndex, PeerHandle)> = {
            let mut g = self.lock_write("chunk_written");
            let pieces = g.get_pieces_mut()?;
            blocks
                .iter()
                .filter(|b| pieces.chunk_written(b.chunk.piece_index, b.chunk.chunk_index, b.from))
                .map(|b| (b.chunk.piece_index, b.from))
                .collect()
        };
        drop(blocks);
        for (piece, from) in complete {
            let checked = self.file_ops().check_piece(piece);
            // (Its file was given up meanwhile, and may be gone.)
            if !self.lock_read("is_written").pieces.as_ref().context("paused")?.is_written(piece) {
                continue;
            }
            if checked.with_context(|| format!("error checking piece={piece}"))? {
                self.on_piece_verified(piece, from)?;
            } else {
                self.on_piece_failed(piece)?;
            }
        }
        Ok(())
    }

    /// `from`: who has sent the end of it.
    fn on_piece_verified(&self, piece: ValidPieceIndex, from: PeerHandle) -> anyhow::Result<()> {
        use std::sync::atomic::Ordering;
        let Some(took) = self.lock_write("piece_verified").get_pieces_mut()?.piece_verified(piece, &self.metadata.file_infos) else { return Ok(()) };
        let len = self.lengths.piece_length(piece) as u64;
        // (These two tell whether the torrent is finished, so with a stronger ordering.)
        self.stats.downloaded_and_checked_bytes.fetch_add(len, Ordering::Release);
        self.stats.downloaded_and_checked_pieces.fetch_add(1, Ordering::Release);
        self.stats.have_bytes.fetch_add(len, Ordering::Relaxed);
        #[allow(clippy::cast_possible_truncation)]
        self.stats.total_piece_download_ms.fetch_add(took.as_millis() as u64, Ordering::Relaxed);
        self.peers.with_peer_mut(from, "piece_verified", |p| {
            p.stats.counters.on_piece_completed(len, took);
            p.stats.reset_backoff();
        });
        trace!(%piece, "successfully downloaded and verified");
        self.on_piece_completed(piece)?;
        self.transmit_haves(piece);
        Ok(())
    }

    fn on_piece_failed(&self, piece: ValidPieceIndex) -> anyhow::Result<()> {
        let blame = self.lock_write("piece_failed").get_pieces_mut()?.piece_failed(piece).0;
        warn!(
            id = self.shared.id,
            info_hash = ?self.shared.info_hash,
            "checksum for piece={piece} did not validate. disconnecting peers: {blame:?}"
        );
        self.streams.changed.notify_waiters();
        for peer in blame {
            self.peers.with_live(peer, |live| {
                let _ = live.tx.send(WriterRequest::Disconnect(Err(anyhow::anyhow!("it sent wrong data"))));
            });
        }
        Ok(())
    }
}
