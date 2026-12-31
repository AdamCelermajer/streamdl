use std::{
    collections::{HashMap, VecDeque},
    io::SeekFrom,
    ops::Range,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    task::{Poll, Waker},
    time::{Duration, Instant},
};

use anyhow::Context;
use dashmap::DashMap;
use parking_lot::Mutex;

use librqbit_core::lengths::{CurrentPiece, Lengths, ValidPieceIndex};
use tokio::{
    io::{AsyncRead, AsyncSeek},
    sync::Notify,
};
use tracing::{debug, trace};

use crate::{ManagedTorrent, file_info::FileInfo, piece_tracker::Wanted, storage::TorrentStorage};

use super::{ManagedTorrentHandle, TorrentMetadata};

type StreamId = usize;

// StreamDL (CHANGES.md): upstream always fetches 32 MB ahead of the reader.
/// How far ahead of the reader the file is fetched: this part of it, ...
const LOOK_AHEAD_PART: u64 = 25;
/// ... but at least and at most this much.
const LOOK_AHEAD: std::ops::Range<u64> = 48 * MB..160 * MB;
/// What the reader needs next: the peers are asked twice for it rather than wait.
const URGENT: u64 = 2 * MB;
/// The end of the file is fetched early when it is opened at the start: players look there for
/// the index (Matroska, MP4).
const TAIL: u64 = MB;
const TAIL_WHILE_BEFORE: u64 = 16 * MB;
/// Players close one stream and open another to jump: nobody is sent away in between, nor in the
/// moment between the opening of a torrent and its first stream.
const REOPENED_WITHIN: Duration = Duration::from_secs(30);
/// What a player needs first after a jump is there by then, mostly.
const JUST_JUMPED: Duration = Duration::from_secs(2);
/// While a video starts, players read its begin, its end and its begin again: that is no jump yet.
const STARTS: Duration = Duration::from_secs(5);
const MB: u64 = 1024 * 1024;

/// How far ahead of the reader a file of this length is fetched.
pub fn look_ahead(file_len: u64) -> u64 {
    (file_len / LOOK_AHEAD_PART).clamp(LOOK_AHEAD.start, LOOK_AHEAD.end)
}

struct StreamState {
    file_id: usize,
    file_len: u64,
    file_abs_offset: u64,
    position: u64,
    /// Not more than this is fetched ahead (`ManagedTorrent::limit_look_ahead`).
    limit: u64,
    /// Up to here the file is fetched. It moves on when half of what is ahead of the reader is
    /// used up, not with every byte: so the line has pauses, and a phone's radio can sleep.
    fetch_to: u64,
    waker: Option<Waker>,
}

impl StreamState {
    fn new(file_id: usize, file_len: u64, file_abs_offset: u64, position: u64, limit: u64) -> Self {
        let mut s = StreamState { file_id, file_len, file_abs_offset, position, limit, fetch_to: 0, waker: None };
        s.fetch_to = position + s.look_ahead();
        s
    }

    fn look_ahead(&self) -> u64 {
        look_ahead(self.file_len).min(self.limit)
    }

    /// The reader is at `position` now. What that changes: nothing, more to fetch, or everything.
    fn move_to(&mut self, position: u64) -> Moved {
        let old = std::mem::replace(&mut self.position, position);
        let ahead = self.look_ahead();
        if position < old || position > self.fetch_to {
            self.fetch_to = position + ahead;
            Moved::Jumped
        } else if self.fetch_to < self.file_len && self.fetch_to - position < ahead / 2 {
            self.fetch_to = position + ahead;
            Moved::FetchMore
        } else {
            Moved::On
        }
    }

    fn current_piece(&self, lengths: &Lengths) -> Option<CurrentPiece> {
        lengths.compute_current_piece(self.position, self.file_abs_offset)
    }

    fn range(&self, from: u64, to: u64, lengths: &Lengths) -> Range<u64> {
        let dpl = lengths.default_piece_length() as u64;
        let to = to.min(self.file_len);
        if from < to { (self.file_abs_offset + from) / dpl..(self.file_abs_offset + to).div_ceil(dpl) } else { 0..0 }
    }

    fn pieces<'a>(&self, from: u64, to: u64, lengths: &'a Lengths) -> impl Iterator<Item = ValidPieceIndex> + use<'a> {
        self.range(from, to, lengths).filter_map(|i| lengths.validate_piece_index(i.try_into().ok()?))
    }

    /// From here on the end of the file is fetched too.
    fn tail(&self) -> u64 {
        if self.position < TAIL_WHILE_BEFORE { self.file_len.saturating_sub(TAIL) } else { self.file_len }
    }

    /// The same pieces as in `queue`.
    fn wants(&self, pieces: &Range<u32>, lengths: &Lengths) -> bool {
        let (first, end) = (u64::from(pieces.start), u64::from(pieces.end));
        [self.range(self.position, self.fetch_to, lengths), self.range(self.tail(), self.file_len, lengths)]
            .iter()
            .any(|r| r.start.max(first) < r.end.min(end))
    }

    fn queue<'a>(&self, lengths: &'a Lengths) -> impl Iterator<Item = Wanted> + use<'a> {
        let near = (self.position + URGENT).min(self.fetch_to);
        let tail = self.tail();
        // (Pieces that come twice do no harm.)
        self.pieces(self.position, near, lengths)
            .chain(self.pieces(tail, self.file_len, lengths))
            .map(|piece| Wanted { piece, urgent: true })
            .chain(self.pieces(near, self.fetch_to, lengths).map(|piece| Wanted { piece, urgent: false }))
    }
}

#[derive(Debug, PartialEq, Eq)]
enum Moved {
    On,
    FetchMore,
    Jumped,
}

pub(crate) struct TorrentStreams {
    next_stream_id: AtomicUsize,
    streams: DashMap<StreamId, StreamState>,
    /// There may be something new to ask the peers for.
    pub(crate) changed: Notify,
    /// See `StreamState::limit`: for each file that has one.
    limits: Mutex<HashMap<usize, u64>>,
    /// When the last stream was closed; at first, when the torrent was opened.
    last_closed: Mutex<Instant>,
    /// When a stream was opened or jumped: for the first time, and the last time.
    jumps: Mutex<Option<(Instant, Instant)>>,
}

impl Default for TorrentStreams {
    fn default() -> Self {
        TorrentStreams { next_stream_id: Default::default(), streams: Default::default(), changed: Notify::new(), limits: Default::default(), last_closed: Mutex::new(Instant::now()), jumps: Default::default() }
    }
}

impl TorrentStreams {
    fn next_id(&self) -> usize {
        self.next_stream_id.fetch_add(1, Ordering::Relaxed)
    }

    fn register_waker(&self, stream_id: StreamId, waker: Waker) {
        if let Some(mut s) = self.streams.get_mut(&stream_id) {
            let vm = s.value_mut();
            vm.waker = Some(waker);
        }
    }

    // Interleave 1st, 2nd etc pieces from each active stream in turn.
    pub(crate) fn iter_next_pieces<'a>(
        &'a self,
        lengths: &'a Lengths,
    ) -> impl Iterator<Item = Wanted> + 'a {
        struct Interleave<I> {
            all: VecDeque<I>,
        }

        impl<I: Iterator<Item = Wanted>> Iterator for Interleave<I> {
            type Item = Wanted;

            fn next(&mut self) -> Option<Self::Item> {
                while let Some(mut it) = self.all.pop_front() {
                    if let Some(piece) = it.next() {
                        self.all.push_back(it);
                        return Some(piece);
                    }
                }
                None
            }
        }

        let mut all: Vec<_> = self.streams.iter().map(|s| s.queue(lengths)).collect();

        // Shuffle to decrease determinism and make queueing fairer.
        use rand::seq::SliceRandom;
        all.shuffle(&mut rand::rng());

        Interleave { all: all.into() }
    }

    pub(crate) fn wake_streams_on_piece_completed(
        &self,
        piece_id: ValidPieceIndex,
        lengths: &Lengths,
    ) {
        for mut w in self.streams.iter_mut() {
            if w.value().current_piece(lengths).map(|p| p.id) == Some(piece_id)
                && let Some(waker) = w.value_mut().waker.take()
            {
                debug!(
                    stream_id = *w.key(),
                    piece_id = piece_id.get(),
                    "waking stream"
                );
                waker.wake();
            }
        }
    }

    fn drop_stream(&self, stream_id: StreamId) -> Option<StreamState> {
        debug!(stream_id, "dropping stream");
        let s = self.streams.remove(&stream_id).map(|s| s.1);
        *self.last_closed.lock() = Instant::now();
        s
    }

    /// A stream reads one of these pieces, or soon will.
    pub(crate) fn want(&self, pieces: &Range<u32>, lengths: &Lengths) -> bool {
        self.streams.iter().any(|s| s.wants(pieces, lengths))
    }

    pub(crate) fn is_streaming(&self) -> bool {
        !self.streams.is_empty()
    }

    pub(crate) fn has_just_jumped(&self) -> bool {
        self.jumps.lock().is_some_and(|(first, last)| last.elapsed() < JUST_JUMPED && last > first + STARTS)
    }

    /// No stream is open, but there was one a moment ago, or the torrent has just been opened: the
    /// people it finds first are not sent away before anything is asked for.
    pub(crate) fn may_reopen(&self) -> bool {
        self.last_closed.lock().elapsed() < REOPENED_WITHIN
    }

    pub(crate) fn streamed_file_ids(&self) -> impl Iterator<Item = usize> + '_ {
        self.streams.iter().map(|s| s.value().file_id)
    }
}

pub struct FileStream {
    torrent: ManagedTorrentHandle,
    metadata: Arc<TorrentMetadata>,
    streams: Arc<TorrentStreams>,
    stream_id: usize,
    file_id: usize,
    position: u64,

    // file params
    file_len: u64,
    file_torrent_abs_offset: u64,
}

macro_rules! map_io_err {
    ($e:expr) => {
        $e.map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))
    };
}

macro_rules! poll_try_io {
    ($e:expr) => {{
        let e = map_io_err!($e);
        match e {
            Ok(r) => r,
            Err(e) => {
                debug!("stream error {e:#}");
                return Poll::Ready(Err(e));
            }
        }
    }};
}

impl AsyncRead for FileStream {
    fn poll_read(
        mut self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
        tbuf: &mut tokio::io::ReadBuf<'_>,
    ) -> Poll<std::io::Result<()>> {
        // if the file is over, return 0
        if self.position == self.file_len {
            debug!(
                stream_id = self.stream_id,
                file_id = self.file_id,
                "stream completed, EOF"
            );
            return Poll::Ready(Ok(()));
        }

        let current = poll_try_io!(
            self.metadata
                .lengths()
                .compute_current_piece(self.position, self.file_torrent_abs_offset)
                .context("invalid position")
        );

        // if the piece is not there, register to wake when it is
        // check if we have the piece for real
        let have = poll_try_io!(self.torrent.with_chunk_tracker(|ct| {
            let have = ct.get_have_pieces().as_slice()[current.id.get() as usize];
            if !have {
                self.streams
                    .register_waker(self.stream_id, cx.waker().clone());
            }
            have
        }));
        if !have {
            debug!(stream_id = self.stream_id, file_id = self.file_id, piece_id = %current.id, "poll pending, not have");
            return Poll::Pending;
        }

        // actually stream the piece
        let buf = tbuf.initialize_unfilled();
        let file_remaining = self.file_len - self.position;
        let bytes_to_read: usize = poll_try_io!(
            (buf.len() as u64)
                .min(current.piece_remaining as u64)
                .min(file_remaining)
                .try_into()
        );

        let buf = &mut buf[..bytes_to_read];

        let start = Instant::now();
        poll_try_io!(poll_try_io!(self.torrent.shared.spawner.block_in_place(
            || {
                self.torrent.with_storage_and_file(
                    self.file_id,
                    |files, _fi| {
                        files.pread_exact(self.file_id, self.position, buf)?;
                        Ok::<_, anyhow::Error>(())
                    },
                    &self.metadata,
                )
            }
        )));

        trace!(
            buflen = buf.len(),
            stream_id = self.stream_id,
            file_id = self.file_id,
            read_time = ?start.elapsed(),
            "will write bytes"
        );

        self.as_mut().advance(bytes_to_read as u64);
        tbuf.advance(bytes_to_read);

        Poll::Ready(Ok(()))
    }
}

impl AsyncSeek for FileStream {
    fn start_seek(
        mut self: std::pin::Pin<&mut Self>,
        position: std::io::SeekFrom,
    ) -> std::io::Result<()> {
        let end_i64 = map_io_err!(TryInto::<i64>::try_into(self.file_len))?;
        let new_pos: i64 = match position {
            SeekFrom::Start(s) => map_io_err!(s.try_into())?,
            SeekFrom::End(e) => map_io_err!(TryInto::<i64>::try_into(self.file_len))? + e,
            SeekFrom::Current(o) => map_io_err!(TryInto::<i64>::try_into(self.position))? + o,
        };

        if new_pos < 0 || new_pos > end_i64 {
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidInput,
                anyhow::anyhow!("invalid seek"),
            ));
        }

        self.as_mut().set_position(map_io_err!(new_pos.try_into())?);
        debug!(stream_id = self.stream_id, position = self.position, "seek");
        Ok(())
    }

    fn poll_complete(
        self: std::pin::Pin<&mut Self>,
        _cx: &mut std::task::Context<'_>,
    ) -> Poll<std::io::Result<u64>> {
        Poll::Ready(Ok(self.position))
    }
}

impl Drop for FileStream {
    fn drop(&mut self) {
        self.streams.drop_stream(self.stream_id);
    }
}

impl ManagedTorrent {
    fn with_storage_and_file<F, R>(
        &self,
        file_id: usize,
        f: F,
        metadata: &TorrentMetadata,
    ) -> anyhow::Result<R>
    where
        F: FnOnce(&dyn TorrentStorage, &FileInfo) -> R,
    {
        self.with_state(|s| {
            let files = match s {
                crate::ManagedTorrentState::Paused(p) => &*p.files,
                crate::ManagedTorrentState::Live(l) => &*l.files,
                s => anyhow::bail!("with_storage_and_file: invalid state: {}", s.name()),
            };
            let fi = metadata.file_infos.get(file_id).context("invalid file")?;
            Ok(f(files, fi))
        })
    }

    fn streams(&self) -> anyhow::Result<Arc<TorrentStreams>> {
        self.with_state(|s| match s {
            crate::ManagedTorrentState::Paused(p) => Ok(p.streams.clone()),
            crate::ManagedTorrentState::Live(l) => Ok(l.streams.clone()),
            s => anyhow::bail!("streams: invalid state {}", s.name()),
        })
    }

    fn maybe_reconnect_needed_peers_for_file(&self, file_id: usize) -> bool {
        // If we have the full file, don't bother.
        if self.is_file_finished(file_id) {
            return false;
        }
        self.with_state(|state| {
            if let crate::ManagedTorrentState::Live(l) = &state {
                l.reconnect_all_not_needed_peers();
            }
        });
        true
    }

    fn is_file_finished(&self, file_id: usize) -> bool {
        let metadata = self.metadata.load();
        let metadata = match metadata.as_ref() {
            Some(r) => r,
            None => return false,
        };
        // TODO: would be nice to remove locking
        self.with_chunk_tracker(|ct| ct.is_file_finished(&metadata.file_infos[file_id]))
            .unwrap_or(false)
    }

    /// StreamDL: streams of this file fetch at most so much ahead of the reader from now on. (What they have
    /// asked for already still comes.)
    pub fn limit_look_ahead(&self, file_id: usize, limit: u64) {
        let Ok(streams) = self.streams() else { return };
        if streams.limits.lock().insert(file_id, limit) != Some(limit) {
            streams.streams.iter_mut().filter(|s| s.file_id == file_id).for_each(|mut s| s.limit = limit);
        }
    }

    /// StreamDL: how many bytes of the file from `position` on are there and checked, up to the
    /// first piece that is missing.
    pub fn bytes_ahead(&self, file_id: usize, position: u64) -> u64 {
        let metadata = self.metadata.load();
        let Some(metadata) = metadata.as_ref() else { return 0 };
        let Some(file) = metadata.file_infos.get(file_id) else { return 0 };
        if position >= file.len {
            return 0;
        }
        let piece_len = u64::from(metadata.info.lengths().default_piece_length());
        let from = file.offset_in_torrent + position;
        let first = (from / piece_len) as usize;
        let there = self
            .with_chunk_tracker(|ct| {
                let have = ct.get_have_pieces().as_slice();
                (first..file.piece_range_usize().end).take_while(|i| have.get(*i).is_some_and(|b| *b)).count()
            })
            .unwrap_or(0) as u64;
        ((first as u64 + there) * piece_len).min(file.offset_in_torrent + file.len).saturating_sub(from)
    }

    /// StreamDL: how much of the pieces with the `len` bytes from `position` on has arrived, 0 to 1.
    /// Counted in blocks, also of pieces that are not finished: those are up to 16 MB large.
    pub fn arrived_ahead(&self, file_id: usize, position: u64, len: u64) -> f32 {
        let metadata = self.metadata.load();
        let Some(metadata) = metadata.as_ref() else { return 0. };
        let Some(file) = metadata.file_infos.get(file_id) else { return 0. };
        let lengths = metadata.info.lengths();
        let end = position.saturating_add(len).min(file.len);
        if position >= end {
            return 0.;
        }
        let pieces = lengths.iter_pieces_within_offset(file.offset_in_torrent + position, end - position);
        let live = self.live();
        let live = live.as_ref().map(|l| l.lock_read("arrived_ahead"));
        let arrived = |piece| live.as_ref().and_then(|l| l.pieces.as_ref()).map_or(0, |p| p.arrived(piece));
        let pieces: Vec<_> = pieces
            .filter_map(|p| lengths.validate_piece_index(p))
            .map(|p| (p.get_usize(), lengths.chunks_per_piece(p) as usize, arrived(p)))
            .collect();
        drop(live);
        let all: usize = pieces.iter().map(|(_, blocks, _)| blocks).sum();
        let there = self
            .with_chunk_tracker(|ct| {
                let have = ct.get_have_pieces().as_slice();
                pieces.iter().map(|(i, blocks, arrived)| if have.get(*i).is_some_and(|b| *b) { *blocks } else { *arrived.min(blocks) }).sum()
            })
            .unwrap_or(0usize);
        if all == 0 { 0. } else { there as f32 / all as f32 }
    }

    pub async fn stream(self: Arc<Self>, file_id: usize) -> anyhow::Result<FileStream> {
        self.stream_from(file_id, 0).await
    }

    /// StreamDL: opened where it will be read, so that the start of the file is not asked for on
    /// the way there.
    pub async fn stream_from(self: Arc<Self>, file_id: usize, position: u64) -> anyhow::Result<FileStream> {
        // Streams need live or paused state, so wait out the initial check
        // of existing data instead of failing while it runs.
        self.wait_until_initialized().await?;
        let metadata = self
            .metadata
            .load_full()
            .context("torrent metadata is not resolved")?;
        let (fd_len, fd_offset) = self.with_storage_and_file(
            file_id,
            |_fd, fi| (fi.len, fi.offset_in_torrent),
            &metadata,
        )?;
        let position = position.min(fd_len);
        let streams = self.streams()?;
        // (Upstream holds one of the few permits for blocking work as long as the stream is open:
        // eight open streams stop all downloads.)
        let s = FileStream {
            stream_id: streams.next_id(),
            streams: streams.clone(),
            file_id,
            position,

            file_len: fd_len,
            file_torrent_abs_offset: fd_offset,
            torrent: self,
            metadata,
        };
        let limit = streams.limits.lock().get(&file_id).copied().unwrap_or(u64::MAX);
        streams.streams.insert(s.stream_id, StreamState::new(file_id, fd_len, fd_offset, position, limit));
        s.torrent.maybe_reconnect_needed_peers_for_file(file_id);
        s.on_jump();

        debug!(stream_id = s.stream_id, file_id, position, "started stream");

        Ok(s)
    }
}

impl FileStream {
    pub fn position(&self) -> u64 {
        self.position
    }

    fn advance(&mut self, diff: u64) {
        self.set_position(self.position + diff)
    }

    fn set_position(&mut self, new_pos: u64) {
        self.position = new_pos;
        let moved = self.streams.streams.get_mut(&self.stream_id).unwrap().value_mut().move_to(new_pos);
        match moved {
            Moved::On => {}
            Moved::FetchMore => self.streams.changed.notify_waiters(),
            Moved::Jumped => self.on_jump(),
        }
    }

    /// What was asked for at the old place is in the way now.
    fn on_jump(&self) {
        let now = Instant::now();
        self.streams.jumps.lock().get_or_insert((now, now)).1 = now;
        self.torrent.with_state(|s| {
            if let crate::ManagedTorrentState::Live(l) = s {
                l.on_stream_jumped();
            }
        });
    }

    pub fn len(&self) -> u64 {
        self.file_len
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pieces(s: &StreamState, lengths: &Lengths) -> Vec<(u32, bool)> {
        s.queue(lengths).map(|w| (w.piece.get(), w.urgent)).collect()
    }

    #[test]
    fn what_a_stream_wants() {
        // 2000 pieces of 1 MB; the file starts in the middle of piece 10 and has 1500 MB.
        let lengths = Lengths::new(2000 * MB, MB as u32).unwrap();
        let mut s = StreamState::new(0, 1500 * MB, 10 * MB + MB / 2, 0, u64::MAX);
        let p = pieces(&s, &lengths);
        // The first 2 MB, the last one, then 60 MB (a 25th).
        assert_eq!(p[..5], [(10, true), (11, true), (12, true), (1509, true), (1510, true)]);
        assert_eq!(p[5], (12, false));
        assert_eq!(p.last(), Some(&(70, false)));
        let wants = |s: &StreamState, pieces: std::ops::Range<u32>| s.wants(&pieces, &lengths);
        assert!(wants(&s, 0..11) && wants(&s, 70..80) && wants(&s, 1510..1600));
        assert!(!wants(&s, 0..10) && !wants(&s, 71..1509) && !wants(&s, 1511..1600));

        // It is topped up when half of that is read, not before.
        assert_eq!(s.move_to(20 * MB), Moved::On);
        assert_eq!(pieces(&s, &lengths).last(), Some(&(70, false)));
        assert_eq!(s.move_to(31 * MB), Moved::FetchMore);
        let p = pieces(&s, &lengths);
        assert_eq!((p[0], *p.last().unwrap()), ((41, true), (101, false)));
        assert!(p.iter().all(|(p, _)| *p < 1500));
        assert!(!wants(&s, 0..41) && wants(&s, 41..42) && wants(&s, 101..102) && !wants(&s, 102..2000));

        // Less, from when it moves on the next time.
        s.limit = 20 * MB;
        assert_eq!(s.move_to(75 * MB), Moved::On);
        assert_eq!(s.move_to(82 * MB), Moved::FetchMore);
        assert_eq!(pieces(&s, &lengths).last(), Some(&(112, false)));

        s.limit = u64::MAX;
        assert_eq!(s.move_to(1000 * MB), Moved::Jumped);
        assert_eq!(pieces(&s, &lengths)[0], (1010, true));
        assert_eq!(s.move_to(999 * MB), Moved::Jumped);
        // The end.
        assert_eq!(s.move_to(1499 * MB), Moved::Jumped);
        assert_eq!(pieces(&s, &lengths), [(1509, true), (1510, true)]);
        assert_eq!(s.move_to(1500 * MB), Moved::On);
        assert_eq!(pieces(&s, &lengths), []);
    }
}
