//! Fragmented MP4 parts become one ordinary MP4. The parts are saved one after another exactly as
//! they came, inside one large `mdat`; in the end their own small indexes are read back from the
//! file, and one index (`moov`) for all of it is written behind them. So nothing is copied or
//! encoded again, a download that was interrupted needs no more than the places where its parts
//! end, and the file can be searched by every player.

use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};

/// What stands before the first part: `ftyp`, and the head of the `mdat` with a 64-bit size.
pub(super) const HEAD: u64 = 28 + 16;
const MAX_INDEX: u64 = 16 * 1024 * 1024;
const BROKEN: &str = "The parts of this HLS video cannot be read";
const ENCRYPTED: &str = "Encrypted HLS streams cannot be downloaded";

type Res<T> = Result<T, Problem>;

#[derive(Debug)]
pub(super) enum Problem {
    Disk(io::Error),
    Video(&'static str),
}

impl From<io::Error> for Problem {
    fn from(e: io::Error) -> Self {
        Problem::Disk(e)
    }
}

fn broken<T>() -> Res<T> {
    Err(Problem::Video(BROKEN))
}

// ---- While it arrives --------------------------------------------------------------------------

/// Follows the boxes of one part as its bytes come by: a page of text, or half a part, is none.
#[derive(Default)]
pub(super) struct Boxes {
    head: [u8; 16],
    have: usize,
    left: u64,
    useful: bool,
}

impl Boxes {
    /// False: these are not boxes.
    pub(super) fn take(&mut self, mut data: &[u8]) -> bool {
        while !data.is_empty() {
            if self.left > 0 {
                let n = self.left.min(data.len() as u64);
                self.left -= n;
                data = &data[n as usize..];
                continue;
            }
            let need = if self.have >= 8 { 16 } else { 8 };
            let n = (need - self.have).min(data.len());
            self.head[self.have..self.have + n].copy_from_slice(&data[..n]);
            self.have += n;
            data = &data[n..];
            if self.have < need {
                return true;
            }
            let short = u32_at(&self.head, 0).unwrap_or(0) as u64;
            let kind = &self.head[4..8];
            if !kind.iter().all(|b| (0x20..0x7f).contains(b)) {
                return false;
            }
            if short == 1 && need == 8 {
                continue;
            }
            let size = if short == 1 { u64_at(&self.head, 8).unwrap_or(0) } else { short };
            if size < need as u64 {
                return false;
            }
            self.useful |= kind == b"moof" || kind == b"moov";
            self.left = size - need as u64;
            self.have = 0;
        }
        true
    }

    pub(super) fn complete(&self) -> bool {
        self.useful && self.left == 0 && self.have == 0
    }
}

// ---- Reading -----------------------------------------------------------------------------------

fn bytes<const N: usize>(data: &[u8], at: usize) -> Option<[u8; N]> {
    data.get(at..at.checked_add(N)?)?.try_into().ok()
}
fn u32_at(data: &[u8], at: usize) -> Option<u32> {
    bytes(data, at).map(u32::from_be_bytes)
}
fn u64_at(data: &[u8], at: usize) -> Option<u64> {
    bytes(data, at).map(u64::from_be_bytes)
}

/// The boxes in `data`, each with its name, all of it, and what is in it.
fn children(mut data: &[u8]) -> Res<Vec<([u8; 4], &[u8], &[u8])>> {
    let mut list = Vec::new();
    while !data.is_empty() {
        let (Some(short), Some(kind)) = (u32_at(data, 0), bytes(data, 4)) else { return broken() };
        let (head, size) = match short {
            0 => (8, data.len() as u64),
            1 => (16, u64_at(data, 8).unwrap_or(0)),
            n => (8, n as u64),
        };
        if size < head as u64 || size > data.len() as u64 {
            return broken();
        }
        let (whole, rest) = data.split_at(size as usize);
        list.push((kind, whole, &whole[head..]));
        data = rest;
    }
    Ok(list)
}

fn child<'a>(data: &'a [u8], kind: &[u8; 4]) -> Res<Option<&'a [u8]>> {
    Ok(children(data)?.into_iter().find(|c| &c.0 == kind).map(|c| c.2))
}

fn need<'a>(data: &'a [u8], kind: &[u8; 4]) -> Res<&'a [u8]> {
    child(data, kind)?.ok_or(Problem::Video(BROKEN))
}

/// Takes one field after the other.
struct Fields<'a>(&'a [u8]);

impl Fields<'_> {
    fn u32(&mut self) -> Res<u32> {
        let v = u32_at(self.0, 0).ok_or(Problem::Video(BROKEN))?;
        self.0 = &self.0[4..];
        Ok(v)
    }
    fn u64(&mut self) -> Res<u64> {
        Ok((self.u32()? as u64) << 32 | self.u32()? as u64)
    }
    /// The one that is as long as the version of its box says.
    fn long(&mut self, version: u32) -> Res<u64> {
        if version == 1 { self.u64() } else { Ok(self.u32()? as u64) }
    }
    fn optional(&mut self, there: bool, or: u32) -> Res<u32> {
        if there { self.u32() } else { Ok(or) }
    }
}

// ---- Tracks ------------------------------------------------------------------------------------

#[derive(Clone, Copy, Default)]
struct Defaults {
    description: u32,
    duration: u32,
    size: u32,
    flags: u32,
}

const NOT_SYNC: u32 = 0x10000;

struct Track {
    /// The playlist it comes from, and its number there.
    source: usize,
    id: u32,
    video: bool,
    timescale: u32,
    language: [u8; 2],
    /// The end of its `tkhd`: layer, volume, matrix, size.
    shape: Vec<u8>,
    handler: Vec<u8>,
    /// What is in its `minf` beside the tables, and what describes its pictures or sounds.
    media: Vec<u8>,
    stsd: Vec<u8>,
    /// What comes before this is not meant to be shown.
    skip: i64,
    defaults: Defaults,

    first: Option<u64>,
    end: u64,
    durations: Vec<u32>,
    sizes: Vec<u32>,
    offsets: Vec<i32>,
    /// The samples (from 1) where decoding can begin.
    sync: Vec<u32>,
    chunks: Vec<(u64, u32, u32)>,
}

fn tracks(init: &[u8], source: usize, sources: usize) -> Res<Vec<Track>> {
    let moov = need(init, b"moov")?;
    let mut defaults = Vec::new();
    if let Some(mvex) = child(moov, b"mvex")? {
        for (_, _, trex) in children(mvex)?.into_iter().filter(|c| &c.0 == b"trex") {
            let mut f = Fields(trex);
            f.u32()?;
            defaults.push((f.u32()?, Defaults { description: f.u32()?, duration: f.u32()?, size: f.u32()?, flags: f.u32()? }));
        }
    }
    let mut list = Vec::new();
    for (_, _, trak) in children(moov)?.into_iter().filter(|c| &c.0 == b"trak") {
        let mdia = need(trak, b"mdia")?;
        let hdlr = need(mdia, b"hdlr")?;
        let video = match hdlr.get(8..12) {
            Some(b"vide") => true,
            Some(b"soun") => false,
            _ => continue,
        };
        // With a playlist for each, each gives what it is there for.
        if sources > 1 && video != (source == 0) {
            continue;
        }
        let tkhd = need(trak, b"tkhd")?;
        let mut f = Fields(tkhd);
        let version = f.u32()? >> 24;
        (f.long(version)?, f.long(version)?);
        let id = f.u32()?;
        let mut f = Fields(need(mdia, b"mdhd")?);
        let version = f.u32()? >> 24;
        (f.long(version)?, f.long(version)?);
        let timescale = f.u32()?;
        f.long(version)?;
        let language = bytes(f.0, 0).ok_or(Problem::Video(BROKEN))?;
        let minf = need(mdia, b"minf")?;
        let stsd = need(need(minf, b"stbl")?, b"stsd")?;
        let entries = children(stsd.get(8..).unwrap_or(&[]))?;
        if entries.is_empty() || timescale == 0 || tkhd.len() < 60 {
            return broken();
        }
        if entries.iter().any(|e| matches!(&e.0, b"encv" | b"enca")) {
            return Err(Problem::Video(ENCRYPTED));
        }
        let mut skip = 0;
        if let Some(elst) = child(trak, b"edts")?.map(|e| need(e, b"elst")).transpose()? {
            let mut f = Fields(elst);
            let version = f.u32()? >> 24;
            for _ in 0..f.u32()? {
                f.long(version)?;
                let at = if version == 1 { f.u64()? as i64 } else { f.u32()? as i32 as i64 };
                f.u32()?;
                // (-1: nothing is shown for a while.)
                if at >= 0 {
                    skip = at;
                    break;
                }
            }
        }
        list.push(Track {
            source, id, video, timescale, language, skip,
            shape: tkhd[tkhd.len() - 60..].to_vec(),
            handler: hdlr.to_vec(),
            media: children(minf)?.into_iter().filter(|c| &c.0 != b"stbl").flat_map(|c| c.1.to_vec()).collect(),
            stsd: stsd.to_vec(),
            defaults: defaults.iter().find(|d| d.0 == id).map(|d| d.1).unwrap_or(Defaults { description: 1, ..Default::default() }),
            first: None, end: 0, durations: Vec::new(), sizes: Vec::new(), offsets: Vec::new(), sync: Vec::new(), chunks: Vec::new(),
        });
    }
    Ok(list)
}

/// Takes what the index of a fragment says. It stands at `at` in the file, and its part goes to `end`.
fn fragment(tracks: &mut [Track], source: usize, moof: &[u8], at: u64, end: u64) -> Res<()> {
    // Where the samples go on when nothing else is said.
    let mut next = at;
    for (_, _, traf) in children(moof)?.into_iter().filter(|c| &c.0 == b"traf") {
        let mut f = Fields(need(traf, b"tfhd")?);
        let flags = f.u32()?;
        let id = f.u32()?;
        let Some(t) = tracks.iter_mut().find(|t| t.source == source && t.id == id) else { continue };
        if flags & 1 != 0 {
            return Err(Problem::Video("This type of HLS stream can only be played"));
        }
        let base = if flags & 0x20000 != 0 { at } else { next };
        let normal = Defaults {
            description: f.optional(flags & 2 != 0, t.defaults.description)?,
            duration: f.optional(flags & 8 != 0, t.defaults.duration)?,
            size: f.optional(flags & 0x10 != 0, t.defaults.size)?,
            flags: f.optional(flags & 0x20 != 0, t.defaults.flags)?,
        };
        if let Some(tfdt) = child(traf, b"tfdt")? {
            let mut f = Fields(tfdt);
            let version = f.u32()? >> 24;
            t.goes_on_at(f.long(version)?)?;
        } else if t.first.is_none() {
            t.first = Some(0);
        }
        next = base;
        for (_, _, trun) in children(traf)?.into_iter().filter(|c| &c.0 == b"trun") {
            let mut f = Fields(trun);
            let flags = f.u32()?;
            let count = f.u32()?;
            if flags & 1 != 0 {
                next = base.checked_add_signed(f.u32()? as i32 as i64).ok_or(Problem::Video(BROKEN))?;
            }
            let first = f.optional(flags & 4 != 0, normal.flags)?;
            let fields = [0x100, 0x200, 0x400, 0x800].iter().filter(|b| flags & **b != 0).count();
            // (Without any, the number alone could claim more than there can be.)
            if count as usize > if fields == 0 { 1 << 16 } else { f.0.len() / (4 * fields) } {
                return broken();
            }
            let begin = next;
            for i in 0..count {
                let duration = f.optional(flags & 0x100 != 0, normal.duration)?;
                let size = f.optional(flags & 0x200 != 0, normal.size)?;
                let kind = f.optional(flags & 0x400 != 0, if i == 0 { first } else { normal.flags })?;
                let offset = f.optional(flags & 0x800 != 0, 0)?;
                t.durations.push(duration);
                t.sizes.push(size);
                t.offsets.push(offset as i32);
                if kind & NOT_SYNC == 0 {
                    t.sync.push(t.sizes.len() as u32);
                }
                t.end = t.end.checked_add(duration as u64).ok_or(Problem::Video(BROKEN))?;
                next += size as u64;
            }
            if begin < at || next > end {
                return broken();
            }
            if count > 0 {
                t.chunks.push((begin, count, normal.description));
            }
        }
    }
    Ok(())
}

impl Track {
    /// A fragment begins at `time`: the sample before it lasts until then.
    fn goes_on_at(&mut self, time: u64) -> Res<()> {
        if self.first.is_none() {
            self.first = Some(time);
        } else if let Some(last) = self.durations.last_mut() {
            let gap = time as i128 - self.end as i128;
            if gap < -(self.timescale as i128) {
                return Err(Problem::Video("The parts of this HLS video are not in order"));
            }
            *last = u32::try_from((*last as i128 + gap).max(0)).map_err(|_| Problem::Video(BROKEN))?;
            if gap < 0 {
                return Ok(());
            }
        }
        self.end = time;
        Ok(())
    }

    fn length(&self) -> u64 {
        self.durations.iter().map(|d| *d as u64).sum()
    }

    /// Where its last picture or sound ends, from its first sample on.
    fn last(&self) -> u64 {
        let mut at = self.length() as i64;
        let mut last = 0;
        for (duration, offset) in self.durations.iter().zip(&self.offsets).rev().take(64) {
            last = last.max(at + *offset as i64);
            at -= *duration as i64;
        }
        last as u64
    }

    /// When (s) its first sample is shown, and how far that is into the track (in its own measure).
    fn start(&self) -> (f64, u64) {
        let first = self.first.unwrap_or(0) as i64;
        let mut at = first;
        let mut shown = i64::MAX;
        for (duration, offset) in self.durations.iter().zip(&self.offsets).take(64) {
            shown = shown.min(at + *offset as i64);
            at += *duration as i64;
        }
        let shown = shown.max(self.skip).max(first);
        ((shown - self.skip) as f64 / self.timescale as f64, (shown - first) as u64)
    }

    fn write(&self, out: &mut Vec<u8>, number: u32, begin: f64) -> u64 {
        let (start, into) = self.start();
        let wait = ((start - begin) * MOVIE as f64).round() as u64;
        let length = self.length();
        let shown = (self.last().saturating_sub(into) as u128 * MOVIE as u128 / self.timescale as u128) as u64;
        boxed(out, b"trak", |out| {
            boxed(out, b"tkhd", |out| {
                // (In use, and in the film.)
                put(out, &[0x0100_0003, 0, 0, 0, 0, number, 0]);
                out.extend((wait + shown).to_be_bytes());
                out.extend(&self.shape);
            });
            boxed(out, b"edts", |out| boxed(out, b"elst", |out| {
                put(out, &[0x0100_0000, 1 + (wait > 0) as u32]);
                if wait > 0 {
                    out.extend(wait.to_be_bytes());
                    out.extend((-1i64).to_be_bytes());
                    put(out, &[0x10000]);
                }
                out.extend(shown.to_be_bytes());
                out.extend(into.to_be_bytes());
                put(out, &[0x10000]);
            }));
            boxed(out, b"mdia", |out| {
                boxed(out, b"mdhd", |out| {
                    put(out, &[0x0100_0000, 0, 0, 0, 0, self.timescale]);
                    out.extend(length.to_be_bytes());
                    out.extend(self.language);
                    out.extend([0, 0]);
                });
                boxed(out, b"hdlr", |out| out.extend(&self.handler));
                boxed(out, b"minf", |out| {
                    out.extend(&self.media);
                    boxed(out, b"stbl", |out| self.tables(out));
                });
            });
        });
        wait + shown
    }

    fn tables(&self, out: &mut Vec<u8>) {
        boxed(out, b"stsd", |out| out.extend(&self.stsd));
        boxed(out, b"stts", |out| runs(out, 0, self.durations.iter().copied()));
        if self.offsets.iter().any(|o| *o != 0) {
            let signed = self.offsets.iter().any(|o| *o < 0) as u32;
            boxed(out, b"ctts", |out| runs(out, signed << 24, self.offsets.iter().map(|o| *o as u32)));
        }
        if self.video && !self.sync.is_empty() && self.sync.len() < self.sizes.len() {
            boxed(out, b"stss", |out| {
                put(out, &[0, self.sync.len() as u32]);
                put(out, &self.sync);
            });
        }
        boxed(out, b"stsc", |out| {
            let mut list = Vec::new();
            let mut before = None;
            for (i, (_, count, description)) in self.chunks.iter().enumerate() {
                if before != Some((count, description)) {
                    list.extend([i as u32 + 1, *count, *description]);
                    before = Some((count, description));
                }
            }
            put(out, &[0, list.len() as u32 / 3]);
            put(out, &list);
        });
        boxed(out, b"stsz", |out| {
            put(out, &[0, 0, self.sizes.len() as u32]);
            put(out, &self.sizes);
        });
        boxed(out, b"co64", |out| {
            put(out, &[0, self.chunks.len() as u32]);
            self.chunks.iter().for_each(|c| out.extend(c.0.to_be_bytes()));
        });
    }
}

// ---- Writing -----------------------------------------------------------------------------------

/// The film's own measure of time, by the second.
const MOVIE: u32 = 1000;

fn put(out: &mut Vec<u8>, values: &[u32]) {
    values.iter().for_each(|v| out.extend(v.to_be_bytes()));
}

fn boxed(out: &mut Vec<u8>, kind: &[u8; 4], content: impl FnOnce(&mut Vec<u8>)) {
    let at = out.len();
    out.extend([0; 4]);
    out.extend(kind);
    content(out);
    let size = (out.len() - at) as u32;
    out[at..at + 4].copy_from_slice(&size.to_be_bytes());
}

/// Equal values that follow each other are written once, with their number.
fn runs(out: &mut Vec<u8>, version: u32, values: impl Iterator<Item = u32>) {
    let mut list: Vec<(u32, u32)> = Vec::new();
    for v in values {
        match list.last_mut() {
            Some((count, last)) if *last == v => *count += 1,
            _ => list.push((1, v)),
        }
    }
    put(out, &[version, list.len() as u32]);
    list.iter().for_each(|(count, v)| put(out, &[*count, *v]));
}

fn read(mut file: &File, at: u64, size: u64) -> Res<Vec<u8>> {
    if size > MAX_INDEX {
        return broken();
    }
    let mut data = vec![0; size as usize];
    file.seek(SeekFrom::Start(at))?;
    file.read_exact(&mut data)?;
    Ok(data)
}

/// The head of the file and the index that goes behind its parts. `ends`: where each part ends;
/// `sources`: the playlist each is from. The first ones are the beginnings of those playlists.
pub(super) fn index(file: &File, ends: &[u64], sources: &[usize]) -> Res<(Vec<u8>, Vec<u8>)> {
    let lists = sources.iter().max().map_or(0, |n| n + 1);
    let mut all: Vec<Track> = Vec::new();
    let mut at = HEAD;
    for (i, (&end, &source)) in ends.iter().zip(sources).enumerate() {
        if i < lists {
            all.extend(tracks(&read(file, at, end.saturating_sub(at))?, source, lists)?);
            at = end;
            continue;
        }
        while at < end {
            let head = read(file, at, 16.min(end - at))?;
            let size = match u32_at(&head, 0) {
                Some(1) => u64_at(&head, 8).unwrap_or(0),
                n => n.unwrap_or(0) as u64,
            };
            if size < 8 || size > end - at {
                return broken();
            }
            if &head[4..8] == b"moof" {
                fragment(&mut all, source, &read(file, at, size)?[8..], at, end)?;
            }
            at += size;
        }
    }
    // (One that is described and never comes.)
    all.retain(|t| !t.sizes.is_empty());
    if (0..lists).any(|s| !all.iter().any(|t| t.source == s)) {
        return broken();
    }

    let begin = all.iter().map(|t| t.start().0).fold(f64::INFINITY, f64::min);
    let mut moov = Vec::new();
    boxed(&mut moov, b"moov", |out| {
        let mut traks = Vec::new();
        let length = all.iter().enumerate().map(|(i, t)| t.write(&mut traks, i as u32 + 1, begin)).max().unwrap_or(0);
        boxed(out, b"mvhd", |out| {
            put(out, &[0x0100_0000, 0, 0, 0, 0, MOVIE]);
            out.extend(length.to_be_bytes());
            put(out, &[0x10000, 0x0100_0000, 0, 0]);
            put(out, &[0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000]);
            put(out, &[0, 0, 0, 0, 0, 0, all.len() as u32 + 1]);
        });
        out.extend(traks);
    });

    let mut head = Vec::new();
    boxed(&mut head, b"ftyp", |out| out.extend(b"isom\0\0\x02\0isomiso6mp41"));
    put(&mut head, &[1, u32::from_be_bytes(*b"mdat")]);
    head.extend((at - 28).to_be_bytes());
    debug_assert_eq!(head.len() as u64, HEAD);
    Ok((head, moov))
}

#[cfg(test)]
pub(super) mod tests {
    use super::*;

    /// What is in the `mdat` of a part.
    pub(in super::super) fn content(part: &[u8]) -> Vec<u8> {
        children(part).unwrap().iter().filter(|c| &c.0 == b"mdat").flat_map(|c| c.2.to_vec()).collect()
    }

    fn numbers(table: &[u8], from: usize) -> Vec<u32> {
        table[from..].chunks_exact(4).map(|c| u32::from_be_bytes(c.try_into().unwrap())).collect()
    }

    /// The samples of each track, found by the index of the file as a player does it.
    pub(in super::super) fn samples(film: &[u8]) -> Vec<Vec<u8>> {
        let moov = need(film, b"moov").unwrap();
        let traks: Vec<_> = children(moov).unwrap().into_iter().filter(|c| &c.0 == b"trak").map(|c| c.2).collect();
        traks.iter().map(|trak| {
            let stbl = need(need(need(trak, b"mdia").unwrap(), b"minf").unwrap(), b"stbl").unwrap();
            let sizes = numbers(need(stbl, b"stsz").unwrap(), 12);
            let chunks: Vec<u64> = need(stbl, b"co64").unwrap()[8..].chunks_exact(8).map(|c| u64::from_be_bytes(c.try_into().unwrap())).collect();
            let runs = numbers(need(stbl, b"stsc").unwrap(), 8);
            let times = numbers(need(stbl, b"stts").unwrap(), 8);
            assert_eq!(times.chunks(2).map(|c| c[0]).sum::<u32>() as usize, sizes.len());
            let (mut out, mut next) = (Vec::new(), 0);
            for (i, at) in chunks.iter().enumerate() {
                let count = runs.chunks(3).take_while(|r| r[0] as usize <= i + 1).last().unwrap()[1] as usize;
                let size: u32 = sizes[next..next + count].iter().sum();
                out.extend(&film[*at as usize..*at as usize + size as usize]);
                next += count;
            }
            assert_eq!(next, sizes.len());
            out
        }).collect()
    }

    /// How long each track is shown.
    pub(in super::super) fn shown_ms(film: &[u8]) -> Vec<u64> {
        let traks = children(need(film, b"moov").unwrap()).unwrap().into_iter().filter(|c| &c.0 == b"trak");
        traks.map(|t| need(need(t.2, b"edts").unwrap(), b"elst").unwrap()).map(|e| u64_at(e, e.len() - 20).unwrap()).collect()
    }

    fn follows(data: &[u8], step: usize) -> Option<bool> {
        let mut boxes = Boxes::default();
        data.chunks(step).all(|c| boxes.take(c)).then(|| boxes.complete())
    }

    #[test]
    fn only_whole_parts_are_taken() {
        let mut part = Vec::new();
        boxed(&mut part, b"moof", |out| out.extend([0; 20]));
        part.extend(1u32.to_be_bytes());
        part.extend(b"mdat");
        part.extend(21u64.to_be_bytes());
        part.extend([7; 5]);
        for step in [1, 3, 1000] {
            assert_eq!(follows(&part, step), Some(true));
            assert_eq!(follows(&part[..part.len() - 1], step), Some(false));
            assert_ne!(follows(b"<!DOCTYPE html><html><body>Not found</body></html>", step), Some(true));
        }
    }

    #[test]
    fn a_damaged_index_is_an_error() {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src/engine/hls/testdata");
        let init = std::fs::read(dir.join("vi.mp4")).unwrap();
        let part = std::fs::read(dir.join("v0.m4s")).unwrap();
        // Whatever byte is wrong: an answer, and no panic.
        for at in 0..init.len() {
            for to in [0, 0x7f, 0xff] {
                let mut bad = init.clone();
                bad[at] = to;
                let _ = tracks(&bad, 0, 1);
            }
        }
        let children = children(&part).unwrap();
        let moof = children.iter().find(|c| &c.0 == b"moof").unwrap().2;
        for at in 0..moof.len() {
            for to in [0, 0x7f, 0xff] {
                let mut bad = moof.to_vec();
                bad[at] = to;
                let mut list = tracks(&init, 0, 1).unwrap();
                let _ = fragment(&mut list, 0, &bad, HEAD, 1 << 30);
                let mut out = Vec::new();
                list.iter().for_each(|t| { t.write(&mut out, 1, 0.0); });
            }
        }
    }
}
