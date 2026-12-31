//! Who is asked for what. StreamDL: rewritten (CHANGES.md); upstream gives a whole piece to one
//! peer, here a piece is shared out block by block ("chunk", 16 KB), so that the piece the player
//! waits for comes from everybody at once.
//!
//! A piece is in exactly one of these states:
//! - HAVE: complete and verified (`ChunkTracker`)
//! - STARTED: some of its chunks were asked for (`started` here); it stays there while requests
//!   are cancelled or their peer goes, so nothing that has arrived is lost
//! - QUEUED: selected for download, not started (`ChunkTracker`)
//! - none of these: not selected; a stream can still ask for it

use std::{
    collections::{HashMap, HashSet},
    ops::Range,
    time::{Duration, Instant},
};

use librqbit_core::lengths::ValidPieceIndex;

use crate::{
    chunk_tracker::ChunkTracker,
    type_aliases::{FileInfos, FilePriorities, PeerHandle},
};

/// Unverified pieces a peer can take part in before it is held responsible.
const MAX_SUSPICION: u8 = 3;
/// A chunk that has not come this long after it was due is asked of another peer too.
const OVERDUE: Duration = Duration::from_millis(500);
/// Where a stream reads next it is this long, ...
const OVERDUE_URGENT: Duration = Duration::from_millis(250);
/// ... and this long after it was asked of a peer that has not sent anything yet: many never do.
const UNPROVEN: Duration = Duration::from_millis(300);
/// The same for a piece no stream waits for.
const OVERDUE_DOWNLOAD: Duration = Duration::from_secs(5);
/// A piece without overdue chunks is not looked at again for this long.
const LOOK_AGAIN: Duration = Duration::from_millis(100);
/// How exact times are.
const SLACK: Duration = Duration::from_millis(100);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Ask {
    peer: PeerHandle,
    /// When the chunk should be here, as far as the peer's speed so far tells.
    due: Instant,
    /// From then on another peer is asked too, if a stream reads it next.
    help_at: Instant,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Chunk {
    Missing,
    /// Asked of a peer, and of a second one when the first took too long: the first answer counts.
    Asked(Ask, Option<Ask>),
    /// It has come from this peer and is being written to the file. No other copy of it is taken
    /// now, so nothing is written to a piece after its hash was checked.
    Writing(PeerHandle),
    Written,
}

#[derive(Debug)]
struct Started {
    since: Instant,
    chunks: Box<[Chunk]>,
    missing: usize,
    written: usize,
    /// Who sent chunks of it.
    from: Vec<PeerHandle>,
    /// Its hash was wrong and more than one peer had sent chunks: now all of it comes from one
    /// peer, so that the next failure has a culprit. (`Some(None)`: from whoever asks first.)
    only_from: Option<Option<PeerHandle>>,
    /// Nothing is overdue before.
    look_again: Instant,
}

impl Started {
    fn new(chunks: usize) -> Self {
        let now = Instant::now();
        Started {
            since: now,
            look_again: now,
            chunks: vec![Chunk::Missing; chunks].into_boxed_slice(),
            missing: chunks,
            written: 0,
            from: Vec::new(),
            only_from: None,
        }
    }

    fn may_ask(&self, peer: PeerHandle) -> bool {
        match self.only_from {
            Some(Some(only)) => only == peer,
            _ => true,
        }
    }

    /// Takes back what was asked of `peer`. How many chunks are missing again.
    fn release(&mut self, peer: PeerHandle) -> usize {
        let before = self.missing;
        for c in self.chunks.iter_mut() {
            if let Chunk::Asked(first, second) = c {
                match second {
                    _ if first.peer == peer => {
                        *c = match *second {
                            Some(s) => Chunk::Asked(s, None),
                            None => {
                                self.missing += 1;
                                Chunk::Missing
                            }
                        }
                    }
                    Some(s) if s.peer == peer => *second = None,
                    _ => {}
                }
            }
        }
        if self.only_from == Some(Some(peer)) {
            // What it sent cannot be told from what the next one sends: from the start.
            self.reset();
            self.only_from = Some(None);
        }
        self.missing - before.min(self.missing)
    }

    fn reset(&mut self) {
        self.chunks.fill(Chunk::Missing);
        self.missing = self.chunks.len();
        self.written = 0;
        self.from.clear();
    }
}

/// What a peer that has room for requests is asked for next.
#[derive(Debug, PartialEq, Eq)]
pub struct Work {
    pub piece: ValidPieceIndex,
    /// Chunk numbers in the piece.
    pub chunks: Vec<u32>,
    /// They were asked of somebody else before, who takes too long.
    pub late: bool,
}

/// There is nothing to ask this peer for now.
#[derive(Debug, PartialEq, Eq)]
pub struct NoWork {
    /// Others still owe us something that a stream reads soon: worth asking again in a moment.
    pub waiting: bool,
}

/// What a stream reads next.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Wanted {
    pub piece: ValidPieceIndex,
    /// Right at the place the stream reads from.
    pub urgent: bool,
}

/// All peers together.
#[derive(Debug, Clone, Copy)]
pub struct Line {
    pub chunks_per_sec: f64,
    /// How long a chunk takes the peers that most of them come from.
    pub typical: Duration,
}

pub struct WorkRequest<'a, I, P>
where
    I: Iterator<Item = Wanted>,
    P: Fn(ValidPieceIndex) -> bool,
{
    pub peer: PeerHandle,
    /// At most this many chunks.
    pub max_chunks: usize,
    /// When the first chunk asked now would be here, and how much longer each further one takes.
    pub first_in: Duration,
    pub each_in: Duration,
    /// The same as `first_in` if the peer had nothing else to send before.
    pub alone_in: Duration,
    /// It has sent something: the times above are measured, not guessed.
    pub proven: bool,
    /// None: nothing is known yet.
    pub line: Option<Line>,
    /// What the streams read next, the most urgent first.
    pub priority_pieces: I,
    pub file_priorities: &'a FilePriorities,
    pub file_infos: &'a FileInfos,
    pub peer_has_piece: P,
}

impl<I, P> WorkRequest<'_, I, P>
where
    I: Iterator<Item = Wanted>,
    P: Fn(ValidPieceIndex) -> bool,
{
    fn ask(&self, now: Instant, due: Instant) -> Ask {
        Ask { peer: self.peer, due, help_at: if self.proven { due + OVERDUE_URGENT } else { now + UNPROVEN } }
    }
}

/// What to do with a chunk that has arrived.
#[derive(Debug, PartialEq, Eq)]
pub enum Claim {
    /// Write it, then call `chunk_written`. The peer it was also asked of, if any.
    /// `last`: nothing of the piece is still to come.
    Write { also_asked: Option<PeerHandle>, last: bool },
    /// It is there already, or nobody wants it any more.
    NotNeeded,
}

/// Peers whose pieces did not pass the check.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Blame(pub Vec<PeerHandle>);

pub struct PieceTracker {
    chunks: ChunkTracker,
    started: HashMap<ValidPieceIndex, Started>,
    /// Takes part in pieces that fail their check: how often in a row.
    suspicion: HashMap<PeerHandle, u8>,
}

impl PieceTracker {
    pub fn new(chunks: ChunkTracker) -> Self {
        Self { chunks, started: HashMap::new(), suspicion: HashMap::new() }
    }

    /// Read-only access to the underlying ChunkTracker.
    pub fn chunks(&self) -> &ChunkTracker {
        &self.chunks
    }

    /// Blocks of an unfinished piece that have arrived. They are not checked yet.
    pub fn arrived(&self, piece: ValidPieceIndex) -> usize {
        let arrived = |c: &&Chunk| matches!(c, Chunk::Writing(_) | Chunk::Written);
        self.started.get(&piece).map_or(0, |s| s.chunks.iter().filter(arrived).count())
    }

    /// The torrent is paused: what was started goes back into the queue.
    pub fn into_chunks(mut self) -> ChunkTracker {
        for piece in self.started.into_keys() {
            self.chunks.requeue_piece(piece);
        }
        self.chunks
    }

    // === WHAT TO ASK FOR ===

    /// Chunks for this peer to send, all of one piece. In this order:
    /// 1. what the streams read next: missing chunks, and chunks that this peer would bring
    ///    sooner than the one that was asked. A peer keeps out of pieces that the others will
    ///    have finished before it brings anything;
    /// 2. missing chunks of selected pieces that were started;
    /// 3. a new piece of the selected files;
    /// 4. chunks another peer has owed for too long.
    pub fn next_work<I, P>(&mut self, mut req: WorkRequest<I, P>) -> Result<Work, NoWork>
    where
        I: Iterator<Item = Wanted>,
        P: Fn(ValidPieceIndex) -> bool,
    {
        let mut waiting = false;
        let now = Instant::now();
        let mut before = 0;
        let mut left_to_others = Vec::new();
        while let Some(Wanted { piece, urgent }) = req.priority_pieces.next() {
            if self.chunks.is_piece_have(piece) {
                continue;
            }
            waiting = true;
            before += self.chunks_to_come(piece);
            if !(req.peer_has_piece)(piece) {
                continue;
            }
            let mut max = req.max_chunks;
            if let Some(line) = req.line {
                let done_in = Duration::from_secs_f64((before as f64 / line.chunks_per_sec.max(0.1)).min(3600.0)) + line.typical + SLACK;
                // (What a slow peer still has to send counts. A fast one is needed here, whatever it has to do.)
                let is_slow = req.alone_in > line.typical * 3;
                if (if is_slow { req.first_in } else { req.alone_in }) > done_in + line.typical {
                    left_to_others.push(piece);
                    continue;
                }
                // Not more than it brings by then: the rest is for others, who bring it at the
                // same time.
                let fit = done_in.saturating_sub(req.first_in).as_secs_f64() / req.each_in.as_secs_f64().max(1e-6);
                #[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
                let fit = 1 + fit as usize;
                max = max.min(fit);
            }
            if let Some(work) = self.take_missing(piece, &req, max, now) {
                return Ok(work);
            }
            let patience = if urgent { None } else { Some(OVERDUE) };
            if let Some(work) = self.take_late(piece, &req, now, patience) {
                return Ok(work);
            }
        }

        // Selected files: pieces that were started, the lowest first.
        let next_started = self
            .started
            .iter()
            .filter(|(p, s)| {
                s.missing > 0 && s.may_ask(req.peer) && self.chunks.is_piece_selected(**p) && (req.peer_has_piece)(**p) && !left_to_others.contains(p)
            })
            .map(|(p, _)| *p)
            .min_by_key(|p| p.get());
        if let Some(work) = next_started.and_then(|p| self.take_missing(p, &req, req.max_chunks, now)) {
            return Ok(work);
        }
        let next_new = self
            .chunks
            .iter_queued_pieces(req.file_priorities, req.file_infos)
            .find(|p| (req.peer_has_piece)(*p) && !left_to_others.contains(p));
        if let Some(work) = next_new.and_then(|p| self.take_missing(p, &req, req.max_chunks, now)) {
            return Ok(work);
        }

        // Nothing else to do for a slow peer: it helps at the front after all.
        for piece in left_to_others {
            if let Some(work) = self.take_missing(piece, &req, req.max_chunks, now) {
                return Ok(work);
            }
        }
        let owed: Vec<ValidPieceIndex> = self
            .started
            .iter()
            .filter(|(p, s)| s.missing == 0 && self.chunks.is_piece_selected(**p) && (req.peer_has_piece)(**p))
            .map(|(p, _)| *p)
            .collect();
        owed.into_iter().find_map(|p| self.take_late(p, &req, now, Some(OVERDUE_DOWNLOAD))).ok_or(NoWork { waiting })
    }

    fn chunks_to_come(&self, piece: ValidPieceIndex) -> usize {
        match self.started.get(&piece) {
            Some(s) => s.chunks.len() - s.written,
            None => self.chunks.get_lengths().chunks_per_piece(piece) as usize,
        }
    }

    /// Missing chunks of `piece`, which is started if it was not.
    fn take_missing<I, P>(&mut self, piece: ValidPieceIndex, req: &WorkRequest<I, P>, max: usize, now: Instant) -> Option<Work>
    where
        I: Iterator<Item = Wanted>,
        P: Fn(ValidPieceIndex) -> bool,
    {
        let count = self.chunks.get_lengths().chunks_per_piece(piece) as usize;
        let s = self.started.entry(piece).or_insert_with(|| {
            self.chunks.reserve_needed_piece(piece);
            Started::new(count)
        });
        if s.missing == 0 || max == 0 || !s.may_ask(req.peer) {
            return None;
        }
        if s.only_from == Some(None) {
            s.only_from = Some(Some(req.peer));
        }
        let mut chunks = Vec::with_capacity(max.min(s.missing));
        for (i, c) in s.chunks.iter_mut().enumerate().filter(|(_, c)| **c == Chunk::Missing).take(max) {
            let due = now + req.first_in + req.each_in * chunks.len() as u32;
            *c = Chunk::Asked(req.ask(now, due), None);
            #[allow(clippy::cast_possible_truncation)]
            chunks.push(i as u32);
        }
        s.missing -= chunks.len();
        Some(Work { piece, chunks, late: false })
    }

    /// Chunks of `piece` that were asked of somebody else and that this peer would probably bring
    /// first. `patience` None: as soon as that is so; else only what is overdue by that much.
    fn take_late<I, P>(&mut self, piece: ValidPieceIndex, req: &WorkRequest<I, P>, now: Instant, patience: Option<Duration>) -> Option<Work>
    where
        I: Iterator<Item = Wanted>,
        P: Fn(ValidPieceIndex) -> bool,
    {
        let s = self.started.get_mut(&piece)?;
        if s.only_from.is_some() || (patience.is_some() && now < s.look_again) {
            return None;
        }
        let mut chunks = Vec::new();
        for (i, c) in s.chunks.iter_mut().enumerate() {
            if chunks.len() == req.max_chunks {
                break;
            }
            let Chunk::Asked(first, second) = c else { continue };
            let mine = now + req.first_in + req.each_in * chunks.len() as u32;
            // Clearly sooner, not just by a little: both copies may have to be paid for.
            let sooner = patience.is_none() && mine + req.first_in / 2 + SLACK < first.due;
            let overdue = now > patience.map_or(first.help_at, |p| first.due + p);
            if first.peer == req.peer || !(overdue || sooner) {
                continue;
            }
            match second {
                Some(s) if s.peer == req.peer || now < patience.map_or(s.help_at, |_| s.due + OVERDUE) => continue,
                // Both keep us waiting: the second one's place is taken.
                _ => *second = Some(req.ask(now, mine)),
            }
            #[allow(clippy::cast_possible_truncation)]
            chunks.push(i as u32);
        }
        if chunks.is_empty() {
            s.look_again = now + LOOK_AGAIN;
            return None;
        }
        Some(Work { piece, chunks, late: true })
    }

    // === WHAT CAME ===

    /// A chunk has arrived from `peer`. (Also one whose request was cancelled meanwhile.)
    pub fn claim_chunk(&mut self, piece: ValidPieceIndex, chunk: u32, peer: PeerHandle) -> Claim {
        let Some(s) = self.started.get_mut(&piece) else { return Claim::NotNeeded };
        if s.only_from.is_some_and(|only| only != Some(peer)) {
            return Claim::NotNeeded;
        }
        let Some(c) = s.chunks.get_mut(chunk as usize) else { return Claim::NotNeeded };
        let also_asked = match *c {
            Chunk::Writing(_) | Chunk::Written => return Claim::NotNeeded,
            Chunk::Missing => {
                s.missing -= 1;
                None
            }
            Chunk::Asked(first, second) if first.peer == peer => second.map(|s| s.peer),
            // (A second peer that was replaced can still come first.)
            Chunk::Asked(first, _) => Some(first.peer),
        };
        *c = Chunk::Writing(peer);
        if !s.from.contains(&peer) {
            s.from.push(peer);
        }
        let last = s.missing == 0 && !s.chunks.iter().any(|c| matches!(c, Chunk::Asked(..)));
        Claim::Write { also_asked, last }
    }

    /// The chunk that was claimed for `peer` is still to be written.
    pub fn is_writing(&self, piece: ValidPieceIndex, chunk: u32, peer: PeerHandle) -> bool {
        self.started.get(&piece).and_then(|s| s.chunks.get(chunk as usize)) == Some(&Chunk::Writing(peer))
    }

    /// The claimed chunk is in the file. True: the piece is complete, check its hash and call
    /// `piece_verified` or `piece_failed`.
    pub fn chunk_written(&mut self, piece: ValidPieceIndex, chunk: u32, peer: PeerHandle) -> bool {
        let Some(s) = self.started.get_mut(&piece) else { return false };
        match s.chunks.get_mut(chunk as usize) {
            Some(c) if *c == Chunk::Writing(peer) => *c = Chunk::Written,
            _ => return false,
        }
        s.written += 1;
        s.written == s.chunks.len()
    }

    /// All of the piece is in the file, and nobody has given it up since.
    pub fn is_written(&self, piece: ValidPieceIndex) -> bool {
        self.started.get(&piece).is_some_and(|s| s.written == s.chunks.len())
    }

    /// How long the piece took. None: it was given up while its hash was checked, its file may be gone.
    pub fn piece_verified(&mut self, piece: ValidPieceIndex, file_infos: &FileInfos) -> Option<Duration> {
        if !self.is_written(piece) {
            return None;
        }
        self.chunks.mark_piece_downloaded(piece);
        // (In one go with the line above: it can be given up again at any time.)
        // (Empty files have no pieces, wherever they stand: they do not end the search.)
        let files = file_infos.iter().enumerate().take_while(|(_, f)| f.piece_range.start <= piece.get());
        for (id, file) in files.filter(|(_, f)| f.piece_range.contains(&piece.get())) {
            self.chunks.update_file_have_on_piece_completed(piece, id, file);
        }
        let s = self.started.remove(&piece)?;
        for peer in &s.from {
            self.suspicion.remove(peer);
        }
        Some(s.since.elapsed())
    }

    /// The hash is wrong: the piece is downloaded again. The peers to be disconnected: the one
    /// that sent all of it, or those that took part in several such pieces.
    pub fn piece_failed(&mut self, piece: ValidPieceIndex) -> Blame {
        let Some(s) = self.started.get_mut(&piece) else { return Blame::default() };
        let from = std::mem::take(&mut s.from);
        s.reset();
        s.only_from = Some(None);
        if from.len() == 1 {
            return Blame(from);
        }
        Blame(
            from.into_iter()
                .filter(|p| {
                    let n = self.suspicion.entry(*p).or_default();
                    *n += 1;
                    *n >= MAX_SUSPICION
                })
                .collect(),
        )
    }

    // === WHAT IS NOT COMING ===

    /// The peer is gone, or will not send what it was asked for. True: others can take over.
    pub fn release_peer(&mut self, peer: PeerHandle) -> bool {
        let mut released = 0;
        for s in self.started.values_mut() {
            released += s.release(peer);
        }
        released > 0
    }

    /// Takes back every request for a piece that is not `wanted` now (the player has jumped).
    /// What has arrived of these pieces is kept.
    pub fn cancel_unwanted(&mut self, wanted: &HashSet<ValidPieceIndex>) -> Vec<(PeerHandle, ValidPieceIndex, u32)> {
        let mut cancelled = Vec::new();
        for (piece, s) in self.started.iter_mut().filter(|(p, _)| !wanted.contains(*p)) {
            for (i, c) in s.chunks.iter_mut().enumerate() {
                let Chunk::Asked(first, second) = *c else { continue };
                #[allow(clippy::cast_possible_truncation)]
                cancelled.extend([Some(first), second].into_iter().flatten().map(|a| (a.peer, *piece, i as u32)));
                *c = Chunk::Missing;
                s.missing += 1;
            }
        }
        cancelled
    }

    // === PASS-THROUGH ===

    /// Update which files are selected for download.
    pub fn update_only_files(
        &mut self,
        file_infos: &FileInfos,
        new_only_files: &HashSet<usize>,
    ) -> anyhow::Result<crate::chunk_tracker::HaveNeededSelected> {
        let r = self.chunks.update_only_files(file_infos, new_only_files)?;
        // What was started is not in the queue, whatever was selected now.
        for piece in self.started.keys() {
            self.chunks.reserve_needed_piece(*piece);
        }
        Ok(r)
    }

    /// The data of these files is gone: see `ChunkTracker::forget_files`. What is still on its way
    /// for them is not taken any more.
    pub fn forget_files(&mut self, file_infos: &FileInfos, files: &HashSet<usize>) {
        let gone = |p: &ValidPieceIndex| files.iter().filter_map(|f| file_infos.get(*f)).any(|fi| fi.piece_range.contains(&p.get()));
        self.started.retain(|p, _| !gone(p));
        self.chunks.forget_files(file_infos, files);
    }

    /// The data of these pieces goes, also of those that are not finished: see `ChunkTracker::forget_pieces`.
    pub fn forget_pieces(&mut self, file_infos: &FileInfos, pieces: Range<u32>) {
        self.started.retain(|p, _| !pieces.contains(&p.get()));
        self.chunks.forget_pieces(file_infos, pieces);
    }

    /// Flush the have pieces bitfield to disk.
    pub fn flush_have_pieces(&mut self, flush_async: bool) -> anyhow::Result<()> {
        self.chunks.get_have_pieces_mut().flush(flush_async)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{bitv::BitV as BitVTrait, type_aliases::BF};
    use librqbit_core::{constants::CHUNK_SIZE, lengths::Lengths};
    use std::net::{IpAddr, Ipv4Addr, SocketAddr};

    /// Chunks in a piece.
    const PER_PIECE: u32 = 4;

    fn peer(id: u8) -> PeerHandle {
        SocketAddr::new(IpAddr::V4(Ipv4Addr::new(127, 0, 0, id)), 6881)
    }

    struct T {
        t: PieceTracker,
        files: FileInfos,
    }

    /// One file of this many pieces.
    fn tracker(pieces: u32, selected: bool) -> T {
        let piece_length = CHUNK_SIZE * PER_PIECE;
        let total = piece_length as u64 * pieces as u64;
        let lengths = Lengths::new(total, piece_length).unwrap();
        let files = vec![crate::file_info::FileInfo {
            relative_filename: "video.mkv".into(),
            offset_in_torrent: 0,
            len: total,
            piece_range: 0..pieces,
            attrs: Default::default(),
        }];
        let bits = |on: bool| {
            let mut b = BF::from_boxed_slice(vec![0u8; lengths.piece_bitfield_bytes()].into_boxed_slice());
            (0..pieces as usize).for_each(|i| b.set(i, on));
            b
        };
        let chunks = ChunkTracker::new(bits(false).into_dyn(), bits(selected), lengths, &files).unwrap();
        T { t: PieceTracker::new(chunks), files }
    }

    impl T {
        fn piece(&self, i: u32) -> ValidPieceIndex {
            self.t.chunks().get_lengths().validate_piece_index(i).unwrap()
        }

        /// `stream`: the pieces a stream reads next. `first_ms`: how soon this peer delivers.
        fn ask(&mut self, who: u8, max: usize, stream: &[u32], first_ms: u64) -> Option<(u32, Vec<u32>)> {
            self.ask_on(None, who, max, stream, first_ms)
        }

        fn ask_on(&mut self, line: Option<Line>, who: u8, max: usize, stream: &[u32], first_ms: u64) -> Option<(u32, Vec<u32>)> {
            self.ask_as(line, who, max, stream, first_ms, first_ms, true)
        }

        #[allow(clippy::too_many_arguments)]
        fn ask_as(&mut self, line: Option<Line>, who: u8, max: usize, stream: &[u32], first_ms: u64, alone_ms: u64, proven: bool) -> Option<(u32, Vec<u32>)> {
            let priority: Vec<_> = stream.iter().enumerate().map(|(n, i)| Wanted { piece: self.piece(*i), urgent: n < 2 }).collect();
            self.t
                .next_work(WorkRequest {
                    peer: peer(who),
                    max_chunks: max,
                    first_in: Duration::from_millis(first_ms),
                    alone_in: Duration::from_millis(alone_ms),
                    each_in: Duration::from_millis(1),
                    proven,
                    line,
                    priority_pieces: priority.into_iter(),
                    file_priorities: &vec![0],
                    file_infos: &self.files,
                    peer_has_piece: |_| true,
                })
                .ok()
                .map(|w| (w.piece.get(), w.chunks))
        }

        fn come(&mut self, who: u8, piece: u32, chunk: u32) -> (Claim, bool) {
            let p = self.piece(piece);
            let mut claim = self.t.claim_chunk(p, chunk, peer(who));
            let complete = matches!(claim, Claim::Write { .. }) && self.t.chunk_written(p, chunk, peer(who));
            if let Claim::Write { last, .. } = &mut claim {
                assert_eq!(std::mem::take(last), complete);
            }
            (claim, complete)
        }
    }

    const ALONE: Claim = Claim::Write { also_asked: None, last: false };

    #[test]
    fn nothing_more_is_taken_for_a_forgotten_file() {
        let mut t = tracker(2, true);
        assert_eq!(t.ask(1, 8, &[], 50), Some((0, vec![0, 1, 2, 3])));
        assert_eq!(t.come(1, 0, 0).0, ALONE);
        let files = std::mem::take(&mut t.files);
        t.t.update_only_files(&files, &HashSet::new()).unwrap();
        t.t.forget_files(&files, &HashSet::from_iter([0]));
        t.files = files;
        assert_eq!(t.come(1, 0, 1), (Claim::NotNeeded, false));
        assert_eq!(t.ask(1, 8, &[], 50), None);
        // It can be downloaded again.
        let files = std::mem::take(&mut t.files);
        t.t.update_only_files(&files, &HashSet::from_iter([0])).unwrap();
        t.files = files;
        assert_eq!(t.ask(1, 8, &[], 50), Some((0, vec![0, 1, 2, 3])));
    }

    #[test]
    fn a_piece_forgotten_while_it_is_checked_is_not_there() {
        let mut t = tracker(2, true);
        t.ask(1, 8, &[], 50);
        for chunk in 0..4 {
            t.come(1, 0, chunk);
        }
        let (p, files) = (t.piece(0), std::mem::take(&mut t.files));
        assert!(t.t.is_written(p));
        t.t.forget_files(&files, &HashSet::from_iter([0]));
        // Its hash was right, but its file is gone now.
        assert!(!t.t.is_written(p));
        t.t.piece_verified(p, &t.files);
        assert!(!t.t.chunks().is_piece_have(p));
        t.files = files;
        assert_eq!(t.ask(1, 8, &[], 50), Some((0, vec![0, 1, 2, 3])));
        t.t.piece_verified(p, &t.files);
        assert!(!t.t.chunks().is_piece_have(p));
    }

    #[test]
    fn a_piece_is_shared_between_peers() {
        let mut t = tracker(3, false);
        assert_eq!(t.ask(1, 3, &[1, 2], 50), Some((1, vec![0, 1, 2])));
        assert_eq!(t.ask(2, 3, &[1, 2], 50), Some((1, vec![3])));
        assert_eq!(t.ask(2, 2, &[1, 2], 50), Some((2, vec![0, 1])));
        for (who, chunk, complete) in [(1, 0, false), (2, 3, false), (1, 2, false), (1, 1, true)] {
            assert_eq!(t.come(who, 1, chunk), (ALONE, complete));
        }
        let p = t.piece(1);
        t.t.piece_verified(p, &t.files);
        assert!(t.t.chunks().is_piece_have(p));
        // A copy that comes late is of no use, and does not touch the file.
        assert_eq!(t.come(2, 1, 0), (Claim::NotNeeded, false));
        // Nothing is selected: outside what the stream reads there is no work.
        assert_eq!(t.ask(1, 9, &[], 50), None);
    }

    #[test]
    fn a_selected_file_is_downloaded_started_pieces_first() {
        let mut t = tracker(3, true);
        assert_eq!(t.ask(1, 2, &[], 50), Some((0, vec![0, 1])));
        assert_eq!(t.ask(2, 9, &[], 50), Some((0, vec![2, 3])));
        // (The last piece comes second: players look for the index there.)
        assert_eq!(t.ask(2, 9, &[], 50), Some((2, vec![0, 1, 2, 3])));
        // The stream goes before it.
        assert_eq!(t.ask(2, 9, &[1], 50), Some((1, vec![0, 1, 2, 3])));
        assert_eq!(t.ask(3, 9, &[], 50), None);
    }

    #[test]
    fn a_faster_peer_is_asked_too_and_the_first_answer_counts() {
        let mut t = tracker(1, false);
        assert_eq!(t.ask(1, 4, &[0], 2000), Some((0, vec![0, 1, 2, 3])));
        // Not worth it for one that is about as fast.
        assert_eq!(t.ask(2, 4, &[0], 1900), None);
        assert_eq!(t.ask(3, 2, &[0], 50), Some((0, vec![0, 1])));
        // A third copy is not asked for.
        assert_eq!(t.ask(4, 2, &[0], 40), Some((0, vec![2, 3])));
        assert_eq!(t.ask(5, 2, &[0], 40), None);
        assert_eq!(t.come(3, 0, 0).0, Claim::Write { also_asked: Some(peer(1)), last: false });
        assert_eq!(t.come(1, 0, 1).0, Claim::Write { also_asked: Some(peer(3)), last: false });
        assert_eq!(t.come(1, 0, 0).0, Claim::NotNeeded);
    }

    #[test]
    fn a_slow_peer_works_where_it_is_still_in_time() {
        // The others need 0.4 s for a piece.
        let line = Some(Line { chunks_per_sec: 10.0, typical: Duration::from_millis(50) });
        let mut t = tracker(4, false);
        assert_eq!(t.ask_on(line, 1, 4, &[0, 1, 2], 900), Some((1, vec![0, 1, 2, 3])));
        assert_eq!(t.ask_on(line, 1, 4, &[0, 1, 2], 1300), Some((2, vec![0, 1, 2, 3])));
        // Unless there is nothing else for it.
        assert_eq!(t.ask_on(line, 1, 4, &[0], 900), Some((0, vec![0, 1, 2, 3])));
        // A fast one starts at the front, and leaves some of it to the others.
        let mut t = tracker(4, false);
        let line = Some(Line { chunks_per_sec: 2000.0, typical: Duration::from_millis(1) });
        assert_eq!(t.ask_on(line, 2, 4, &[0, 1, 2], 101), Some((0, vec![0, 1, 2])));
    }

    #[test]
    fn what_a_slow_peer_still_has_to_send_counts() {
        let line = Some(Line { chunks_per_sec: 40.0, typical: Duration::from_millis(50) });
        // Alone it would bring something in time, but not after what it owes.
        let mut t = tracker(4, false);
        assert_eq!(t.ask_as(line, 1, 1, &[0, 1, 2], 250, 250, true), Some((0, vec![0])));
        assert_eq!(t.ask_as(line, 1, 1, &[0, 1, 2], 500, 250, true), Some((2, vec![0])));
        // A fast one is needed at the front all the same.
        assert_eq!(t.ask_as(line, 2, 1, &[0, 1, 2], 500, 50, true), Some((0, vec![1])));
    }

    #[test]
    fn one_that_never_sent_anything_is_not_waited_for_long() {
        let mut t = tracker(3, false);
        // (Only the first two pieces are urgent.)
        assert_eq!(t.ask_as(None, 1, 4, &[0, 1, 2], 400, 400, false), Some((0, vec![0, 1, 2, 3])));
        assert_eq!(t.ask(2, 4, &[0, 1, 2], 400), Some((1, vec![0, 1, 2, 3])));
        assert_eq!(t.ask_as(None, 1, 4, &[0, 1, 2], 400, 400, false), Some((2, vec![0, 1, 2, 3])));
        assert_eq!(t.ask(3, 9, &[0, 1, 2], 350), None);
        std::thread::sleep(UNPROVEN + Duration::from_millis(10));
        assert_eq!(t.ask(3, 9, &[0, 1, 2], 350), Some((0, vec![0, 1, 2, 3])));
        assert_eq!(t.ask(3, 9, &[0, 1, 2], 350), None);
    }

    #[test]
    fn a_peer_that_goes_leaves_its_chunks_to_others() {
        let mut t = tracker(1, false);
        t.ask(1, 4, &[0], 50);
        assert_eq!(t.come(1, 0, 0), (ALONE, false));
        assert!(t.t.release_peer(peer(1)));
        assert!(!t.t.release_peer(peer(1)));
        assert_eq!(t.ask(2, 4, &[0], 50), Some((0, vec![1, 2, 3])));
        for (chunk, complete) in [(1, false), (2, false), (3, true)] {
            assert_eq!(t.come(2, 0, chunk), (ALONE, complete));
        }
    }

    #[test]
    fn a_jump_cancels_what_is_behind_and_keeps_what_came() {
        let mut t = tracker(4, false);
        t.ask(1, 4, &[0], 50);
        t.ask(1, 2, &[3], 50);
        t.come(1, 0, 0);
        let wanted = HashSet::from([t.piece(3)]);
        let mut gone = t.t.cancel_unwanted(&wanted);
        gone.sort_by_key(|g| g.2);
        assert_eq!(gone, [1, 2, 3].map(|c| (peer(1), t.piece(0), c)));
        // One that was on its way all the same is used.
        assert_eq!(t.come(1, 0, 1), (ALONE, false));
        // Back again: only the rest is asked for.
        assert_eq!(t.ask(2, 4, &[0], 50), Some((0, vec![2, 3])));
    }

    #[test]
    fn a_wrong_hash_finds_its_culprit() {
        let mut t = tracker(1, false);
        t.ask(1, 2, &[0], 50);
        t.ask(2, 2, &[0], 50);
        for (who, chunk) in [(1, 0), (1, 1), (2, 2), (2, 3)] {
            t.come(who, 0, chunk);
        }
        // One of the two: nobody is blamed yet, and one peer alone sends it now.
        let p = t.piece(0);
        assert_eq!(t.t.piece_failed(p), Blame::default());
        assert_eq!(t.ask(2, 2, &[0], 50), Some((0, vec![0, 1])));
        assert_eq!(t.ask(1, 4, &[0], 50), None);
        assert_eq!(t.come(1, 0, 3).0, Claim::NotNeeded);
        assert_eq!(t.ask(2, 9, &[0], 50), Some((0, vec![2, 3])));
        let all: Vec<_> = (0..4).map(|c| t.come(2, 0, c).1).collect();
        assert_eq!(all, [false, false, false, true]);
        assert_eq!(t.t.piece_failed(p), Blame(vec![peer(2)]));
        // It goes: the other one sends all of it.
        t.t.release_peer(peer(2));
        assert_eq!(t.ask(1, 9, &[0], 50), Some((0, vec![0, 1, 2, 3])));
    }

    #[test]
    fn what_a_peer_left_unwritten_is_not_taken_for_the_next_ones() {
        let mut t = tracker(1, false);
        let p = t.piece(0);
        t.ask(1, 4, &[0], 50);
        for chunk in 0..4 {
            t.come(1, 0, chunk);
        }
        t.t.piece_failed(p);
        // Now one peer alone sends it, and goes before its block is in the file.
        t.ask(2, 4, &[0], 50);
        assert_eq!(t.t.claim_chunk(p, 0, peer(2)), ALONE);
        assert!(t.t.is_writing(p, 0, peer(2)));
        assert_eq!(t.t.arrived(p), 1);
        t.t.release_peer(peer(2));
        assert_eq!(t.ask(3, 4, &[0], 50), Some((0, vec![0, 1, 2, 3])));
        assert_eq!(t.t.claim_chunk(p, 0, peer(3)), ALONE);
        assert!(!t.t.is_writing(p, 0, peer(2)));
        assert!(!t.t.chunk_written(p, 0, peer(2)));
        assert!(t.t.is_writing(p, 0, peer(3)));
    }

    #[test]
    fn pausing_puts_started_pieces_back() {
        let mut t = tracker(2, true);
        t.ask(1, 2, &[], 50);
        let chunks = t.t.into_chunks();
        let queued: Vec<u32> = chunks.iter_queued_pieces(&vec![0], &t.files).map(|p| p.get()).collect();
        assert_eq!(queued, [0, 1]);
        // One that only a stream wanted is not downloaded because of that.
        let mut t = tracker(2, false);
        t.ask(1, 2, &[1], 50);
        assert_eq!(t.t.into_chunks().iter_queued_pieces(&vec![0], &t.files).count(), 0);
    }
}
