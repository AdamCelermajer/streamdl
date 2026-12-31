//! What the torrent engine keeps on disk, one folder per torrent:
//!   .torrents/<info hash>/info.torrent   its list of files and checksums
//!   .torrents/<info hash>/have           which pieces are there (one bit each)
//!   .torrents/<info hash>/<n>            the data of file n, with holes where pieces are missing
//!   .torrents/<info hash>/<n>-<k>        or part k of it (`Store::split`)
//!   .torrents/<info hash>/watched        its time: when the torrent was last watched
//! A data file is made when the first piece of it arrives. When a download is complete, its file
//! is taken out (`Store::move_out`): it is on the same disk, so nothing is copied.
//!
//! A video that is only watched, on a disk that is too small for it, is kept in parts: each is a file of
//! its own, deleted when it was watched. (Not holes in one file: the shared storage of older Android
//! versions, and memory cards, cannot give the middle of a file back.)

use std::collections::{BTreeSet, HashMap, HashSet, VecDeque};
use std::fs::{File, OpenOptions};
use std::io::{Read, Write};
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, SystemTime};

use anyhow::Context;
use bitvec::boxed::BitBox;
use bitvec::order::Msb0;
use bitvec::slice::BitSlice;
use librqbit::api::TorrentIdOrHash;
use librqbit::bitv::BitV;
use librqbit::bitv_factory::BitVFactory;
use librqbit::storage::filesystem::OurFileExt;
use librqbit::storage::{BoxStorageFactory, StorageFactory, StorageFactoryExt, TorrentStorage};
use librqbit::{ManagedTorrentShared, TorrentMetadata};

type Bits = BitBox<u8, Msb0>;

const INFO: &str = "info.torrent";
const HAVE: &str = "have";
const WATCHED: &str = "watched";

/// Parts that stay open: a player reads at one or two places, and as many are written.
const OPEN_PARTS: usize = 8;

/// `<n>-<k>`: part k of file n.
fn part_name(name: &str) -> Option<(usize, u64)> {
    let (file, part) = name.split_once('-')?;
    Some((file.parse().ok()?, part.parse().ok()?))
}

fn names(dir: &Path) -> std::io::Result<Vec<String>> {
    std::fs::read_dir(dir)?.map(|e| Ok(e?.file_name().to_string_lossy().into_owned())).collect()
}

pub(super) fn write_whole(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, bytes)?;
    fastdl::platform::rename(&tmp, path)
}

/// The folders of all torrents.
#[derive(Clone)]
pub(super) struct Folders {
    root: PathBuf,
    /// Where torrents were kept before, on other drives: what was begun there stays there.
    before: Vec<PathBuf>,
}

impl Folders {
    pub fn new(root: PathBuf, before: Vec<PathBuf>) -> Folders {
        Folders { root, before }
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn of(&self, hash: &str) -> PathBuf {
        let here = self.root.join(hash);
        let there = || self.before.iter().map(|root| root.join(hash)).find(|dir| dir.is_dir());
        if here.is_dir() { here } else { there().unwrap_or(here) }
    }

    /// The torrents that have a folder.
    pub fn hashes(&self) -> Vec<String> {
        let Ok(rd) = std::fs::read_dir(&self.root) else { return Vec::new() };
        rd.flatten().filter(|e| e.path().is_dir()).map(|e| e.file_name().to_string_lossy().into_owned()).collect()
    }

    pub fn info(&self, hash: &str) -> Option<Vec<u8>> {
        std::fs::read(self.of(hash).join(INFO)).ok()
    }

    /// The saved details are of no use: they are fetched again, and the data that is there is checked.
    pub fn forget_info(&self, hash: &str) {
        let dir = self.of(hash);
        let _ = std::fs::remove_file(dir.join(INFO));
        let _ = std::fs::remove_file(dir.join(HAVE));
    }

    /// (Everywhere: downloads of one torrent can have begun on two drives.)
    pub fn remove(&self, hash: &str) {
        for dir in std::iter::once(&self.root).chain(&self.before).map(|root| root.join(hash)).filter(|dir| dir.exists()) {
            if let Err(e) = std::fs::remove_dir_all(&dir) {
                log::warn!("removing the data of a torrent failed: {}", e.kind());
            }
        }
    }

    /// Remembers that the torrent is watched now: its data stays for a while after that.
    pub fn mark_watched(&self, hash: &str) {
        let dir = self.of(hash);
        let _ = std::fs::create_dir_all(&dir).and_then(|_| std::fs::write(dir.join(WATCHED), b""));
    }

    pub fn unmark_watched(&self, hash: &str) {
        let _ = std::fs::remove_file(self.of(hash).join(WATCHED));
    }

    /// How long ago it was last watched. None: never, or its data need not stay.
    pub fn watched_ago(&self, hash: &str) -> Option<Duration> {
        let at = std::fs::metadata(self.of(hash).join(WATCHED)).ok()?.modified().ok()?;
        Some(SystemTime::now().duration_since(at).unwrap_or_default())
    }

    /// Something of it is kept in parts.
    pub fn has_parts(&self, hash: &str) -> bool {
        names(&self.of(hash)).is_ok_and(|names| names.iter().any(|n| part_name(n).is_some()))
    }

    /// Bytes its files take on the disk (without the holes).
    pub fn size(&self, hash: &str) -> u64 {
        let Ok(rd) = std::fs::read_dir(self.of(hash)) else { return 0 };
        rd.flatten().filter_map(|e| Some(fastdl::platform::allocated(&e.path(), &e.metadata().ok()?))).sum()
    }
}

/// The files of one torrent. The engine and the library have the same one (`handle`).
pub(super) struct Store {
    dir: PathBuf,
    files: Mutex<Files>,
    /// How long a part is at least.
    part: u64,
    plan: OnceLock<Plan>,
}

#[derive(Default)]
struct Files {
    /// Open ones.
    whole: HashMap<usize, Arc<File>>,
    /// Open ones, the last that was used at the end.
    parts: VecDeque<((usize, u64), Arc<File>)>,
    /// All parts that are there.
    there: BTreeSet<(usize, u64)>,
    in_parts: HashSet<usize>,
    /// They stay whole (`keep_whole`).
    whole_only: HashSet<usize>,
}

/// Where the parts begin: where a piece begins, seen from the start of the torrent. So each piece is in
/// one part (of each file that it belongs to).
struct Plan {
    piece: u64,
    part: u64,
    /// Where each file begins in the torrent, and its length.
    files: Vec<(u64, u64)>,
}

/// A part of a file that is there.
pub(super) struct Part {
    pub number: u64,
    /// Its place in the file.
    pub bytes: Range<u64>,
    /// The pieces that have a bit of it.
    pub pieces: Range<u32>,
}

impl Plan {
    fn part(&self, file: usize, number: u64) -> Option<Part> {
        let (start, len) = *self.files.get(file)?;
        let (from, to) = ((number * self.part).max(start), ((number + 1) * self.part).min(start + len));
        let pieces = u32::try_from(from / self.piece).ok()?..u32::try_from(to.div_ceil(self.piece)).ok()?;
        (from < to).then(|| Part { number, bytes: from - start..to - start, pieces })
    }
}

impl Store {
    /// `part`: how long a part is at least, when a file is kept in parts.
    pub fn new(dir: PathBuf, part: u64) -> Arc<Store> {
        // (No folder yet. One that cannot be read: `prepare` says so.)
        let there: BTreeSet<_> = names(&dir).unwrap_or_default().iter().filter_map(|n| part_name(n)).collect();
        let in_parts = there.iter().map(|(file, _)| *file).collect();
        Arc::new(Store { dir, files: Mutex::new(Files { there, in_parts, ..Default::default() }), part, plan: OnceLock::new() })
    }

    /// For `AddTorrentOptions::storage_factory`.
    pub fn factory(self: &Arc<Self>) -> BoxStorageFactory {
        Factory(self.clone()).boxed()
    }

    fn lock(&self) -> MutexGuard<'_, Files> {
        self.files.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn path(&self, file: usize) -> PathBuf {
        self.dir.join(file.to_string())
    }

    fn file(&self, file: usize, create: bool) -> std::io::Result<Arc<File>> {
        let mut files = self.lock();
        if let Some(f) = files.whole.get(&file) {
            return Ok(f.clone());
        }
        let f = open(&self.path(file), create)?;
        files.whole.insert(file, f.clone());
        Ok(f)
    }

    fn part_path(&self, file: usize, part: u64) -> PathBuf {
        self.dir.join(format!("{file}-{part}"))
    }

    fn part_file(&self, file: usize, part: u64, create: bool) -> std::io::Result<Arc<File>> {
        let mut files = self.lock();
        let key = (file, part);
        let known = files.parts.iter().position(|(k, _)| *k == key).and_then(|i| files.parts.remove(i));
        let f = match known {
            Some((_, f)) => f,
            None => open(&self.part_path(file, part), create)?,
        };
        if create {
            files.there.insert(key);
        }
        if files.parts.len() >= OPEN_PARTS {
            files.parts.pop_front();
        }
        files.parts.push_back((key, f.clone()));
        Ok(f)
    }

    /// Calls `each` for the file with the bytes from `offset` on, or for each of its parts: with it, the
    /// place in it, and which of the `len` bytes are there.
    fn at(&self, file: usize, offset: u64, len: usize, create: bool, mut each: impl FnMut(&File, u64, Range<usize>) -> anyhow::Result<()>) -> anyhow::Result<()> {
        if !self.is_in_parts(file) {
            return each(&*self.file(file, create)?, offset, 0..len);
        }
        let plan = self.plan.get().context("no torrent yet")?;
        let start = plan.files.get(file).context("no such file")?.0;
        let mut done = 0;
        while done < len {
            let at = start + offset + done as u64;
            let part = at / plan.part;
            let left = usize::try_from((part + 1) * plan.part - at).unwrap_or(usize::MAX);
            let n = left.min(len - done);
            each(&*self.part_file(file, part, create)?, at - (part * plan.part).max(start), done..done + n)?;
            done += n;
        }
        Ok(())
    }

    // ---- files in parts ----------------------------------------------------------------------

    pub fn is_in_parts(&self, file: usize) -> bool {
        self.lock().in_parts.contains(&file)
    }

    pub fn in_parts(&self) -> Vec<usize> {
        self.lock().in_parts.iter().copied().collect()
    }

    /// The file is kept in parts from now on. What is there of it is deleted: the library has to know
    /// (`ManagedTorrent::forget_files_and`), as for all that deletes here. Not for one that is downloaded.
    pub fn split(&self, file: usize) -> std::io::Result<()> {
        if self.lock().whole_only.contains(&file) {
            return Err(std::io::ErrorKind::ResourceBusy.into());
        }
        let _ = self.delete(file);
        self.lock().in_parts.insert(file);
        Ok(())
    }

    /// The file is downloaded: as long as the torrent is open it is not split. True: it is in parts now,
    /// and has to be deleted.
    pub fn keep_whole(&self, file: usize) -> bool {
        let mut files = self.lock();
        files.whole_only.insert(file);
        files.in_parts.contains(&file)
    }

    /// How long a part is. 0: no torrent yet.
    pub fn part_len(&self) -> u64 {
        self.plan.get().map_or(0, |p| p.part)
    }

    /// The parts of the file that are there.
    pub fn parts(&self, file: usize) -> Vec<Part> {
        let Some(plan) = self.plan.get() else { return Vec::new() };
        self.lock().there.range((file, 0)..=(file, u64::MAX)).filter_map(|(_, k)| plan.part(file, *k)).collect()
    }

    pub fn delete_part(&self, file: usize, part: &Part) -> std::io::Result<()> {
        let mut files = self.lock();
        let key = (file, part.number);
        files.parts.retain(|(k, _)| *k != key);
        match std::fs::remove_file(self.part_path(file, part.number)) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err(e),
            _ => files.there.remove(&key),
        };
        Ok(())
    }

    // ---- whole files -------------------------------------------------------------------------

    /// Waits until the file's data is on the disk. Can take a while.
    pub fn sync(&self, file: usize) -> std::io::Result<()> {
        self.file(file, false)?.sync_all()
    }

    /// Takes a complete file out of the store.
    pub fn move_out(&self, file: usize, to: &Path) -> std::io::Result<()> {
        let mut files = self.lock();
        files.whole.remove(&file);
        if let Some(dir) = to.parent() {
            std::fs::create_dir_all(dir)?;
        }
        fastdl::platform::rename(&self.path(file), to)
    }

    /// `move_out` to another drive: a whole copy is made there, and the file stays (`delete`). Takes
    /// minutes. `stop`: true ends it, with nothing left.
    pub fn copy_out(&self, file: usize, to: &Path, stop: &AtomicBool) -> std::io::Result<()> {
        // One at a time: the one before, for the same file, may only just have been told to stop.
        static COPYING: Mutex<()> = Mutex::new(());
        let _one = COPYING.lock().unwrap_or_else(|e| e.into_inner());
        let go_on = || if stop.load(SeqCst) { Err(std::io::Error::from(std::io::ErrorKind::Interrupted)) } else { Ok(()) };
        go_on()?;
        if let Some(dir) = to.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let mut part = to.as_os_str().to_owned();
        part.push(".part");
        let copy = || {
            let (mut from, mut out) = (File::open(self.path(file))?, File::create(&part)?);
            let mut buf = vec![0u8; 1024 * 1024];
            loop {
                go_on()?;
                match from.read(&mut buf)? {
                    0 => break,
                    n => out.write_all(&buf[..n])?,
                }
            }
            out.sync_all()?;
            drop(out);
            fastdl::platform::rename(part.as_ref(), to)
        };
        copy().inspect_err(|_| {
            let _ = std::fs::remove_file(&part);
        })
    }

    /// Deletes the data of a file that nobody needs any more, also its parts.
    pub fn delete(&self, file: usize) -> std::io::Result<()> {
        let mut files = self.lock();
        if files.in_parts.remove(&file) {
            files.parts.retain(|((f, _), _)| *f != file);
            let parts: Vec<_> = files.there.range((file, 0)..=(file, u64::MAX)).copied().collect();
            for (_, part) in parts {
                let _ = std::fs::remove_file(self.part_path(file, part));
                files.there.remove(&(file, part));
            }
            return Ok(());
        }
        files.whole.remove(&file);
        std::fs::remove_file(self.path(file))
    }

    /// Before the library looks at the folder: the torrent's details are saved, and a torrent
    /// that has no data yet gets a list that says so (else every file would be read to find out).
    fn prepare(&self, torrent: &[u8], have_bytes: usize) -> anyhow::Result<()> {
        std::fs::create_dir_all(&self.dir).context("cannot create the torrent's folder")?;
        let info = self.dir.join(INFO);
        if !info.exists() {
            write_whole(&info, torrent).context("cannot save the torrent's details")?;
        }
        // (Not known is not the same as empty: then what is there would be fetched again.)
        let any_data = names(&self.dir)?.iter().any(|n| n.bytes().all(|b| b.is_ascii_digit()) || part_name(n).is_some());
        if !any_data {
            std::fs::write(self.dir.join(HAVE), vec![0u8; have_bytes]).context("cannot save the torrent's state")?;
        }
        Ok(())
    }
}

/// Opens a data file. `create`: also one that is not there yet.
fn open(path: &Path, create: bool) -> std::io::Result<Arc<File>> {
    let f = OpenOptions::new().read(true).write(true).create(create).truncate(false).open(path)?;
    if create {
        // Pieces arrive in any order: what is not there yet takes no room. (Windows has to be told.)
        let _ = fastdl::platform::set_sparse(&f, true);
    }
    Ok(Arc::new(f))
}

struct Factory(Arc<Store>);

impl StorageFactory for Factory {
    type Storage = Handle;

    fn create(&self, _: &ManagedTorrentShared, m: &TorrentMetadata) -> anyhow::Result<Handle> {
        self.0.prepare(&m.torrent_bytes, m.lengths().piece_bitfield_bytes())?;
        let piece = u64::from(m.lengths().default_piece_length());
        let part = self.0.part.div_ceil(piece).max(1) * piece;
        let _ = self.0.plan.set(Plan { piece, part, files: m.file_infos.iter().map(|f| (f.offset_in_torrent, f.len)).collect() });
        Ok(Handle(self.0.clone()))
    }

    fn clone_box(&self) -> BoxStorageFactory {
        Factory(self.0.clone()).boxed()
    }
}

struct Handle(Arc<Store>);

impl TorrentStorage for Handle {
    fn init(&mut self, _: &ManagedTorrentShared, _: &TorrentMetadata) -> anyhow::Result<()> {
        Ok(())
    }

    fn pread_exact(&self, file: usize, offset: u64, buf: &mut [u8]) -> anyhow::Result<()> {
        self.0.at(file, offset, buf.len(), false, |f, at, bytes| f.pread_exact(at, &mut buf[bytes]))
    }

    fn pwrite_all(&self, file: usize, offset: u64, buf: &[u8]) -> anyhow::Result<()> {
        self.0.at(file, offset, buf.len(), true, |f, at, bytes| f.pwrite_all(at, &buf[bytes]))
    }

    // (The app deletes the folder, not the library.)
    fn remove_file(&self, _: usize, _: &Path) -> anyhow::Result<()> {
        Ok(())
    }

    fn remove_directory_if_empty(&self, _: &Path) -> anyhow::Result<()> {
        Ok(())
    }

    /// Nothing is reserved: a file takes only the room of the pieces that are there.
    fn ensure_file_length(&self, _: usize, _: u64) -> anyhow::Result<()> {
        Ok(())
    }

    fn take(&self) -> anyhow::Result<Box<dyn TorrentStorage>> {
        Ok(Box::new(Handle(self.0.clone())))
    }
}

/// The file `have` of each torrent, for the library.
pub(super) struct HaveFiles(pub Folders);

impl HaveFiles {
    fn path(&self, id: TorrentIdOrHash) -> Option<PathBuf> {
        match id {
            TorrentIdOrHash::Hash(h) => Some(self.0.of(&h.as_string()).join(HAVE)),
            TorrentIdOrHash::Id(_) => None,
        }
    }
}

#[async_trait::async_trait]
impl BitVFactory for HaveFiles {
    async fn load(&self, id: TorrentIdOrHash) -> anyhow::Result<Option<Box<dyn BitV>>> {
        let Some(path) = self.path(id) else { return Ok(None) };
        let Ok(bytes) = std::fs::read(&path) else { return Ok(None) };
        Ok(Some(Box::new(Have::open(path, BitBox::from_boxed_slice(bytes.into_boxed_slice()))?)))
    }

    async fn clear(&self, id: TorrentIdOrHash) -> anyhow::Result<()> {
        if let Some(path) = self.path(id) {
            let _ = std::fs::remove_file(path);
        }
        Ok(())
    }

    async fn store_initial_check(&self, id: TorrentIdOrHash, bits: Bits) -> anyhow::Result<Box<dyn BitV>> {
        let Some(path) = self.path(id) else { return Ok(Box::new(bits)) };
        std::fs::write(&path, bits.as_raw_slice())?;
        Ok(Box::new(Have::open(path, bits)?))
    }
}

/// The bits in memory, written to their file at every `flush` and at the end. (They are a few
/// hundred bytes, written into the system's cache: no reason to do it in the background, as the
/// library does, and then a torrent opened again at once finds them complete.)
struct Have {
    bits: Bits,
    file: File,
}

impl Have {
    fn open(path: PathBuf, bits: Bits) -> anyhow::Result<Have> {
        Ok(Have { bits, file: OpenOptions::new().write(true).open(path)? })
    }
}

impl BitV for Have {
    fn as_slice(&self) -> &BitSlice<u8, Msb0> {
        self.bits.as_bitslice()
    }
    fn as_slice_mut(&mut self) -> &mut BitSlice<u8, Msb0> {
        self.bits.as_mut_bitslice()
    }
    fn into_dyn(self) -> Box<dyn BitV> {
        Box::new(self)
    }
    fn as_bytes(&self) -> &[u8] {
        self.bits.as_raw_slice()
    }
    fn flush(&mut self, _: bool) -> anyhow::Result<()> {
        self.file.pwrite_all(0, self.bits.as_raw_slice())
    }
}

impl Drop for Have {
    fn drop(&mut self) {
        let _ = self.flush(false);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MB: u64 = 1024 * 1024;

    /// A film of 60 GB whose last bytes are written first: the disk does not fill it with zeros
    /// up to there, and every byte has its place, also past 4 GB.
    #[test]
    fn a_big_file_takes_only_what_has_arrived() {
        const END: u64 = 60_000_000_000;
        let tmp = tempfile::tempdir().unwrap();
        let store = Store::new(tmp.path().to_path_buf(), MB);
        let handle = Handle(store.clone());
        let places = [END - 4096, (1 << 32) - 100, (1 << 32) + 5000, 0];
        for (i, at) in places.into_iter().enumerate() {
            handle.pwrite_all(0, at, &[i as u8 + 1; 4096]).unwrap();
        }
        for (i, at) in places.into_iter().enumerate() {
            let mut back = [0u8; 4096];
            handle.pread_exact(0, at, &mut back).unwrap();
            assert_eq!(back, [i as u8 + 1; 4096], "at {at}");
        }
        let path = store.path(0);
        let md = std::fs::metadata(&path).unwrap();
        assert_eq!(md.len(), END);
        assert!(fastdl::platform::allocated(&path, &md) < 10_000_000);
    }

    #[test]
    fn a_file_in_parts() {
        let tmp = tempfile::tempdir().unwrap();
        let store = |plan: bool| {
            let store = Store::new(tmp.path().to_path_buf(), MB);
            if plan {
                // The second file begins and ends in the middle of a piece, and of a part.
                let files = vec![(0, 1_500_000), (1_500_000, 5_000_000)];
                assert!(store.plan.set(Plan { piece: 512 * 1024, part: MB, files }).is_ok());
            }
            store
        };
        let first = store(true);
        let handle = Handle(first.clone());
        let film: Vec<u8> = (0..5_000_000u32).map(|i| (i / 7) as u8).collect();
        handle.pwrite_all(1, 0, &film[..100]).unwrap();
        first.split(1).unwrap();
        assert!(first.is_in_parts(1) && !tmp.path().join("1").exists());

        // Across several parts, and the parts are not written in their order.
        for bytes in [3_000_000..5_000_000, 0..700_000, 700_000..3_000_000] {
            handle.pwrite_all(1, bytes.start as u64, &film[bytes]).unwrap();
        }
        let same = |handle: &Handle, bytes: Range<usize>| {
            let mut back = vec![0u8; bytes.len()];
            handle.pread_exact(1, bytes.start as u64, &mut back).is_ok() && back == film[bytes]
        };
        assert!(same(&handle, 0..5_000_000) && same(&handle, 597_151..597_153));
        let parts = first.parts(1);
        assert_eq!(parts.len(), 6);
        let mut next = 0;
        for p in &parts {
            assert_eq!(p.bytes.start, next);
            assert_eq!(std::fs::metadata(first.part_path(1, p.number)).unwrap().len(), p.bytes.end - p.bytes.start);
            next = p.bytes.end;
        }
        assert_eq!(next, 5_000_000);
        assert_eq!((parts[0].bytes.clone(), parts[0].pieces.clone(), parts[1].pieces.clone()), (0..597_152, 2..4, 4..6));
        assert_eq!(parts[5].pieces, 12..13);

        // One goes: the others stay, and it can come back.
        first.delete_part(1, &parts[2]).unwrap();
        assert!(!same(&handle, 0..5_000_000) && same(&handle, 0..1_645_728) && same(&handle, 2_694_304..5_000_000));
        let gone = parts[2].bytes.start as usize..parts[2].bytes.end as usize;
        handle.pwrite_all(1, gone.start as u64, &film[gone.clone()]).unwrap();
        assert!(same(&handle, 0..5_000_000));

        // The app was ended meanwhile.
        let again = store(true);
        assert!(again.in_parts() == [1] && again.parts(1).len() == 6 && same(&Handle(again.clone()), 0..5_000_000));
        assert!(!again.keep_whole(0) && again.keep_whole(1));
        assert!(again.split(0).is_err());
        again.delete(1).unwrap();
        assert!(!again.is_in_parts(1) && names(tmp.path()).unwrap().is_empty());
        assert!(store(false).parts(1).is_empty());
    }
}
