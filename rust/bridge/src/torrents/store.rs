//! What the torrent engine keeps on disk, one folder per torrent:
//!   .torrents/<info hash>/info.torrent   its list of files and checksums
//!   .torrents/<info hash>/have           which pieces are there (one bit each)
//!   .torrents/<info hash>/<n>            the data of file n, with holes where pieces are missing
//!   .torrents/<info hash>/watched        its time: when the torrent was last watched
//! A data file is made when the first piece of it arrives. When a download is complete, its file
//! is taken out (`Store::move_out`): it is on the same disk, so nothing is copied.

use std::collections::HashMap;
use std::fs::{File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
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

fn write_whole(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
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

    /// Bytes its files take on the disk (without the holes).
    pub fn size(&self, hash: &str) -> u64 {
        let Ok(rd) = std::fs::read_dir(self.of(hash)) else { return 0 };
        rd.flatten().filter_map(|e| Some(fastdl::platform::allocated(&e.path(), &e.metadata().ok()?))).sum()
    }
}

/// The files of one torrent. The engine and the library have the same one (`handle`).
pub(super) struct Store {
    dir: PathBuf,
    open: Mutex<HashMap<usize, Arc<File>>>,
}

impl Store {
    pub fn new(dir: PathBuf) -> Arc<Store> {
        Arc::new(Store { dir, open: Mutex::default() })
    }

    /// For `AddTorrentOptions::storage_factory`.
    pub fn factory(self: &Arc<Self>) -> BoxStorageFactory {
        Factory(self.clone()).boxed()
    }

    fn lock(&self) -> MutexGuard<'_, HashMap<usize, Arc<File>>> {
        self.open.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn path(&self, file: usize) -> PathBuf {
        self.dir.join(file.to_string())
    }

    fn file(&self, file: usize, create: bool) -> std::io::Result<Arc<File>> {
        let mut open = self.lock();
        if let Some(f) = open.get(&file) {
            return Ok(f.clone());
        }
        let f = Arc::new(OpenOptions::new().read(true).write(true).create(create).truncate(false).open(self.path(file))?);
        if create {
            // Pieces arrive in any order: what is not there yet takes no room. (Windows has to be told.)
            let _ = fastdl::platform::set_sparse(&f, true);
        }
        open.insert(file, f.clone());
        Ok(f)
    }

    /// Waits until the file's data is on the disk. Can take a while.
    pub fn sync(&self, file: usize) -> std::io::Result<()> {
        self.file(file, false)?.sync_all()
    }

    /// Takes a complete file out of the store.
    pub fn move_out(&self, file: usize, to: &Path) -> std::io::Result<()> {
        let mut open = self.lock();
        open.remove(&file);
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

    /// Deletes the data of a file that nobody needs any more.
    pub fn delete(&self, file: usize) -> std::io::Result<()> {
        let mut open = self.lock();
        open.remove(&file);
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
        let any_data = std::fs::read_dir(&self.dir)?.flatten().any(|e| e.file_name().to_string_lossy().bytes().all(|b| b.is_ascii_digit()));
        if !any_data {
            std::fs::write(self.dir.join(HAVE), vec![0u8; have_bytes]).context("cannot save the torrent's state")?;
        }
        Ok(())
    }
}

struct Factory(Arc<Store>);

impl StorageFactory for Factory {
    type Storage = Handle;

    fn create(&self, _: &ManagedTorrentShared, m: &TorrentMetadata) -> anyhow::Result<Handle> {
        self.0.prepare(&m.torrent_bytes, m.lengths().piece_bitfield_bytes())?;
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
        self.0.file(file, false)?.pread_exact(offset, buf)
    }

    fn pwrite_all(&self, file: usize, offset: u64, buf: &[u8]) -> anyhow::Result<()> {
        self.0.file(file, true)?.pwrite_all(offset, buf)
    }

    fn pwrite_all_vectored(&self, file: usize, offset: u64, bufs: [std::io::IoSlice<'_>; 2]) -> anyhow::Result<usize> {
        self.0.file(file, true)?.pwrite_all_vectored(offset, bufs)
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

    /// A film of 60 GB whose last bytes are written first: the disk does not fill it with zeros
    /// up to there, and every byte has its place, also past 4 GB.
    #[test]
    fn a_big_file_takes_only_what_has_arrived() {
        const END: u64 = 60_000_000_000;
        let tmp = tempfile::tempdir().unwrap();
        let store = Store::new(tmp.path().to_path_buf());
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
}
