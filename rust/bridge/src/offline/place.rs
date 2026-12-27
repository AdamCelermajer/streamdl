//! A folder finished downloads are in: one with a plain path, or one the user picked with the
//! system's folder picker (Android), which the app may use only through the system
//! (`PickedFolders`). Files in it are named by `rel`: names joined with `/`, seen from the folder.
//!
//! `address`: what is stored for a video and played: a plain path, or `content://...`.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use percent_encoding::{percent_decode_str, utf8_percent_encode, AsciiSet, NON_ALPHANUMERIC};

use super::info::{Files, Item, PlainFiles};

/// Kept free on a volume a video is copied to.
const SPARE_BYTES: u64 = 100 * 1024 * 1024;
/// `Place::put` would have to copy, and may not now.
pub const COPY_LATER: &str = "The video is copied later";

/// What Android's `Uri.encode` leaves as it is.
const DOCUMENT: &AsciiSet =
    &NON_ALPHANUMERIC.remove(b'_').remove(b'-').remove(b'!').remove(b'.').remove(b'~').remove(b'\'').remove(b'(').remove(b')').remove(b'*');

/// One file or folder in a picked folder.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PickedFile {
    pub name: String,
    pub is_dir: bool,
    pub size: i64,
}

/// Bytes on the volume of a picked folder; 0: not known.
#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct PickedSpace {
    pub free: i64,
    pub total: i64,
}

/// Implemented by Kotlin (Android's Storage Access Framework). Every address is a document's
/// (`content://<provider>/tree/<id>/document/<id>`), whose id is a path below the picked folder.
/// Called from worker threads, may block. Never throws: what does not work is false or none.
#[uniffi::export(with_foreign)]
pub trait PickedFolders: Send + Sync {
    /// None: it could not be read, which is not the same as an empty one.
    fn list(&self, folder: String) -> Option<Vec<PickedFile>>;
    /// None: not there, not readable, or longer than `max`.
    fn read(&self, file: String, max: i32) -> Option<Vec<u8>>;
    /// Makes or replaces a small file.
    fn write(&self, folder: String, name: String, bytes: Vec<u8>) -> bool;
    /// True when the folder is there afterwards.
    fn make_folder(&self, folder: String, name: String) -> bool;
    /// Makes a new, empty file. Its address, which can end in another name; none: it failed.
    fn create(&self, folder: String, name: String) -> Option<String>;
    /// Copies a file (a plain path or an address) into the one at `to`, which is there.
    fn copy_in(&self, from: String, to: String) -> bool;
    /// Copies a file to a plain path.
    fn copy_out(&self, file: String, to: String) -> bool;
    /// Removes a file, or a folder with all that is in it.
    fn remove(&self, address: String) -> bool;
    fn space(&self, folder: String) -> PickedSpace;
}

pub fn is_picked(address: &str) -> bool {
    address.starts_with("content://")
}

/// "Season 01/S01E01.mkv" -> ("Season 01", "S01E01.mkv")
pub fn split(rel: &str) -> (&str, &str) {
    rel.rsplit_once('/').unwrap_or(("", rel))
}

pub fn join(dir: &str, name: &str) -> String {
    if dir.is_empty() { name.to_owned() } else { format!("{dir}/{name}") }
}

/// The system does not tell big letters from small ones in a path. (Not said of shared storage on
/// Android, where only the app names the folders.)
const ANY_CASE: bool = cfg!(any(windows, target_os = "macos"));

/// The names of `path` below `root`. None: it is not in there. `any_case`: "c:\\videos" is "C:\\Videos".
fn below<'a>(root: &Path, path: &'a Path, any_case: bool) -> Option<Vec<&'a str>> {
    let mut rest = path.components();
    for part in root.components() {
        let (a, b) = (part.as_os_str(), rest.next()?.as_os_str());
        if a != b && !(any_case && a.to_string_lossy().to_lowercase() == b.to_string_lossy().to_lowercase()) {
            return None;
        }
    }
    rest.map(|c| if let std::path::Component::Normal(p) = c { p.to_str() } else { None }).collect()
}

/// Makes or replaces a small file in one step. The app's own notes (".streamdl.json") are hidden,
/// also where a dot in front does not do that.
pub(super) fn write_whole(tmp: &str, to: &str, bytes: &[u8]) -> std::io::Result<()> {
    let mut new = std::fs::OpenOptions::new();
    new.write(true).create(true).truncate(true);
    #[cfg(windows)]
    if to.rsplit(['/', '\\']).next().is_some_and(|name| name.starts_with('.')) {
        std::os::windows::fs::OpenOptionsExt::attributes(&mut new, 2); // FILE_ATTRIBUTE_HIDDEN
    }
    let done = new.open(tmp).and_then(|mut f| std::io::Write::write_all(&mut f, bytes)).and_then(|()| fastdl::platform::rename(tmp.as_ref(), to.as_ref()));
    if done.is_err() {
        let _ = std::fs::remove_file(tmp);
    }
    done
}

/// A video was brought into a place.
pub struct Put {
    pub rel: String,
    pub address: String,
    pub size: u64,
    /// The file itself moved. False: it was copied, and the caller removes the old one once the
    /// new one is recorded.
    pub moved: bool,
}

#[derive(Clone)]
pub enum Place {
    Plain(PathBuf),
    Picked { root: String, folders: Arc<dyn PickedFolders> },
}

impl Place {
    /// None: a picked folder, and nobody to ask for it.
    pub fn of(root: &str, folders: Option<&Arc<dyn PickedFolders>>) -> Option<Place> {
        if is_picked(root) {
            Some(Place::Picked { root: root.to_owned(), folders: folders?.clone() })
        } else {
            Some(Place::Plain(PathBuf::from(root)))
        }
    }

    pub fn same_as(&self, other: &Place) -> bool {
        match (self, other) {
            (Place::Plain(a), Place::Plain(b)) => a == b || (ANY_CASE && below(a, b, true).is_some_and(|rest| rest.is_empty())),
            (Place::Picked { root: a, .. }, Place::Picked { root: b, .. }) => a == b,
            _ => false,
        }
    }

    pub fn address(&self, rel: &str) -> String {
        match self {
            Place::Plain(root) => rel.split('/').filter(|p| !p.is_empty()).fold(root.clone(), |path, p| path.join(p)).to_string_lossy().into_owned(),
            Place::Picked { root, .. } if rel.is_empty() => root.clone(),
            // (A card's own top folder is "1234-5678:", with no slash after it.)
            Place::Picked { root, .. } => {
                let slash = if root.ends_with("%3A") { "" } else { "%2F" };
                format!("{root}{slash}{}", utf8_percent_encode(rel, DOCUMENT))
            }
        }
    }

    /// The reverse of `address`. None: not in this place.
    pub fn rel_of(&self, address: &str) -> Option<String> {
        let rel = match self {
            Place::Plain(root) => below(root, Path::new(address), ANY_CASE)?.join("/"),
            Place::Picked { root, .. } => {
                let rest = address.strip_prefix(root.as_str())?;
                let rest = if root.ends_with("%3A") { rest } else { rest.strip_prefix("%2F")? };
                percent_decode_str(rest).decode_utf8().ok()?.into_owned()
            }
        };
        (!rel.is_empty() && rel.split('/').all(|p| !p.is_empty() && p != "." && p != "..")).then_some(rel)
    }

    /// None: that cannot be told now (the card is out, the system does not answer).
    pub fn has_file(&self, rel: &str) -> Option<bool> {
        self.has(rel, false)
    }

    fn has(&self, rel: &str, folder: bool) -> Option<bool> {
        match self {
            Place::Plain(_) => match std::fs::metadata(self.address(rel)) {
                Ok(m) => Some(m.is_dir() == folder),
                Err(e) if matches!(e.kind(), std::io::ErrorKind::NotFound | std::io::ErrorKind::NotADirectory) => Some(false),
                Err(_) => None,
            },
            Place::Picked { .. } => {
                let (dir, name) = split(rel);
                match self.list(dir) {
                    Some(items) => Some(items.iter().any(|i| i.is_dir == folder && i.name == name)),
                    // Not readable because it is gone itself?
                    None if !dir.is_empty() && self.has(dir, true) == Some(false) => Some(false),
                    None => None,
                }
            }
        }
    }

    /// Makes the folder and those above it.
    fn ensure(&self, dir: &str) -> bool {
        match self {
            Place::Plain(_) => std::fs::create_dir_all(self.address(dir)).is_ok(),
            Place::Picked { folders, .. } => {
                let mut at = String::new();
                for name in dir.split('/').filter(|p| !p.is_empty()) {
                    if !folders.make_folder(self.address(&at), name.to_owned()) {
                        return false;
                    }
                    at = join(&at, name);
                }
                true
            }
        }
    }

    /// Makes or replaces a small file, in one step where that is possible.
    pub fn write(&self, rel: &str, bytes: &[u8]) -> bool {
        let (dir, name) = split(rel);
        if !self.ensure(dir) {
            return false;
        }
        match self {
            Place::Plain(_) => {
                write_whole(&self.address(&join(dir, &format!(".{name}.tmp"))), &self.address(rel), bytes).is_ok()
            }
            Place::Picked { folders, .. } => folders.write(self.address(dir), name.to_owned(), bytes.to_vec()),
        }
    }

    /// Removes a file. True when it is gone, also if it was not there (a folder of that name is not it).
    pub fn remove(&self, rel: &str) -> bool {
        match self {
            Place::Plain(_) => match std::fs::remove_file(self.address(rel)) {
                Ok(()) => true,
                Err(e) => e.kind() == std::io::ErrorKind::NotFound,
            },
            // (The system would remove a folder with all that is in it.)
            Place::Picked { folders, .. } => match self.has_file(rel) {
                Some(true) => folders.remove(self.address(rel)) || self.has_file(rel) == Some(false),
                there => there == Some(false),
            },
        }
    }

    pub fn remove_if_empty(&self, dir: &str) {
        if dir.is_empty() {
            return;
        }
        match self {
            Place::Plain(_) => super::paths::remove_if_empty(Path::new(&self.address(dir))),
            Place::Picked { folders, .. } => {
                // The system removes a folder with what is in it: only one that is there and empty.
                let (above, name) = split(dir);
                let there = self.list(above).is_some_and(|l| l.iter().any(|i| i.is_dir && i.name == name));
                if there && self.list(dir).is_some_and(|l| l.is_empty()) {
                    folders.remove(self.address(dir));
                }
            }
        }
    }

    /// Free bytes and the size of the volume; 0: not known.
    pub fn space(&self) -> (u64, u64) {
        match self {
            Place::Plain(root) => {
                // (The folder may not be made yet.)
                let there = root.ancestors().find(|p| p.is_dir()).unwrap_or(root);
                (fastdl::platform::free_space(there).unwrap_or(0), fastdl::platform::total_space(there).unwrap_or(0))
            }
            Place::Picked { root, folders } => {
                let s = folders.space(root.clone());
                (s.free.max(0) as u64, s.total.max(0) as u64)
            }
        }
    }

    /// `rel`, or "<name> (2).mkv" when there is something of that name. It is the caller's until
    /// `Reserved` is dropped: two videos that arrive at once never get the same one.
    fn free_name(&self, rel: &str) -> Option<(String, Reserved)> {
        let (dir, name) = split(rel);
        let mut reserved = RESERVED.lock().unwrap_or_else(|e| e.into_inner());
        // (Shared storage does not tell big letters from small ones.)
        let taken: std::collections::HashSet<String> = self.list(dir)?.into_iter().map(|i| i.name.to_lowercase()).collect();
        let key = |name: &str| self.address(&join(dir, name)).to_lowercase();
        // A file of another app, or of this one before it was installed anew, is not in the list.
        let there = |name: &str| {
            taken.contains(&name.to_lowercase())
                || reserved.contains(&key(name))
                || (matches!(self, Place::Plain(_)) && std::fs::symlink_metadata(self.address(&join(dir, name))).is_ok())
        };
        let (stem, ext) = name.rsplit_once('.').map(|(s, e)| (s, format!(".{e}"))).unwrap_or((name, String::new()));
        let free = std::iter::once(name.to_owned()).chain((2..1000).map(|i| format!("{stem} ({i}){ext}"))).find(|n| !there(n))?;
        let key = key(&free);
        reserved.insert(key.clone());
        Some((join(dir, &free), Reserved(key)))
    }

    /// A copy that is whole gets its name: `rel`, or a free one next to it when another file has taken
    /// that meanwhile (a copy takes minutes).
    fn publish(&self, part: &str, rel: &str, note: &dyn Fn(Note)) -> Option<(String, String)> {
        let mut rel = rel.to_owned();
        let mut _name = None;
        for _ in 0..3 {
            let to = self.address(&rel);
            if std::fs::symlink_metadata(&to).is_err() {
                note(Note { made: vec![part.to_owned(), to.clone()], ..Note::default() });
                match fastdl::platform::rename_new(part.as_ref(), to.as_ref()) {
                    Ok(()) => return Some((rel, to)),
                    // (What is there now is not a copy of the app's.)
                    Err(_) => note(Note { made: vec![part.to_owned()], ..Note::default() }),
                }
            }
            let (free, reserved) = self.free_name(&rel)?;
            (rel, _name) = (free, Some(reserved));
        }
        None
    }

    /// Brings the file at `from` (an address or a plain path, `size` bytes) here as `rel`, or with
    /// a free name next to it. Whatever fails, nothing is left here and `from` is untouched.
    /// `note`: called with what is about to be made or renamed, before it is. Not `copies`: it is
    /// `COPY_LATER` where a rename does not do.
    pub fn put(&self, from: &str, size: u64, rel: &str, folders: Option<&Arc<dyn PickedFolders>>, copies: bool, note: &dyn Fn(Note)) -> Result<Put, String> {
        const UNUSABLE: &str = "The download folder cannot be used";
        let (dir, _) = split(rel);
        if !self.ensure(dir) {
            return Err(UNUSABLE.into());
        }
        let (rel, _name) = self.free_name(rel).ok_or(UNUSABLE)?;
        let (dir, name) = split(&rel);
        let to = self.address(&rel);
        if let Place::Plain(_) = self {
            if !is_picked(from) {
                note(Note { renamed: Some((from.to_owned(), to.clone())), ..Note::default() });
                // A second look: the file can be locked for a moment (a scanner).
                let rename = || fastdl::platform::rename_new(from.as_ref(), to.as_ref()).is_ok();
                if rename() || { std::thread::sleep(Duration::from_millis(200)); rename() } {
                    return Ok(Put { address: to, rel, size, moved: true });
                }
            }
        }
        let (free, _) = self.space();
        if free > 0 && free < size.saturating_add(SPARE_BYTES) {
            return Err("There is not enough space in the download folder".into());
        }
        if !copies {
            return Err(COPY_LATER.into());
        }
        let copied = match self {
            Place::Plain(_) => {
                // Under a name of its own until it is whole.
                let mut parts = (1..100).map(|i| self.address(&join(dir, &format!(".{name}{}.part", if i > 1 { format!(" ({i})") } else { String::new() }))));
                let part = parts.find(|p| std::fs::symlink_metadata(p).is_err()).ok_or(UNUSABLE)?;
                note(Note { made: vec![part.clone()], ..Note::default() });
                if std::fs::File::create_new(&part).is_err() {
                    note(Note::default());
                    return Err(UNUSABLE.into());
                }
                let copied = if is_picked(from) {
                    folders.is_some_and(|f| f.copy_out(from.to_owned(), part.clone()))
                } else {
                    std::fs::copy(from, &part).is_ok()
                };
                // On the disk, and not only on its way there: the original goes after this.
                let done = copied && std::fs::OpenOptions::new().write(true).open(&part).and_then(|f| f.sync_all()).is_ok();
                let whole = done && std::fs::metadata(&part).is_ok_and(|m| m.len() == size);
                let put = whole.then(|| self.publish(&part, &rel, note)).flatten();
                if put.is_none() {
                    let _ = std::fs::remove_file(&part);
                }
                put
            }
            // (Only what was made here is ever written down, and removed: it can have another name.)
            Place::Picked { folders, .. } => folders.create(self.address(dir), name.to_owned()).and_then(|address| {
                note(Note { made: vec![address.clone()], ..Note::default() });
                let rel = self.rel_of(&address);
                let whole = rel.as_deref().is_some_and(|rel| {
                    let (dir, name) = split(rel);
                    folders.copy_in(from.to_owned(), address.clone())
                        && self.list(dir).is_some_and(|l| l.iter().any(|i| i.name == name && i.size == size))
                });
                if !whole {
                    folders.remove(address.clone());
                }
                rel.filter(|_| whole).map(|rel| (rel, address))
            }),
        };
        let (rel, address) = copied.ok_or("The video could not be copied to the download folder")?;
        Ok(Put { rel, address, size, moved: false })
    }
}

/// The names that are being written to now.
static RESERVED: Mutex<std::collections::BTreeSet<String>> = Mutex::new(std::collections::BTreeSet::new());

struct Reserved(String);

impl Drop for Reserved {
    fn drop(&mut self) {
        RESERVED.lock().unwrap_or_else(|e| e.into_inner()).remove(&self.0);
    }
}

/// What `put` does to files, for the next start if the app ends before the video is recorded.
#[derive(Debug, Default, Clone, PartialEq, Serialize, Deserialize)]
pub struct Note {
    /// Copies: they go.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub made: Vec<String>,
    /// From, to: it goes back.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub renamed: Option<(String, String)>,
}

impl Files for Place {
    fn list(&self, rel: &str) -> Option<Vec<Item>> {
        match self {
            Place::Plain(root) => PlainFiles(root).list(rel),
            Place::Picked { folders, .. } => {
                let there = folders.list(self.address(rel))?.into_iter().filter(|f| !f.name.is_empty() && !f.name.contains('/'));
                Some(there.map(|f| Item { name: f.name, is_dir: f.is_dir, size: f.size.max(0) as u64 }).collect())
            }
        }
    }

    fn read(&self, rel: &str, max: usize) -> Option<Vec<u8>> {
        match self {
            Place::Plain(root) => PlainFiles(root).read(rel, max),
            Place::Picked { folders, .. } => folders.read(self.address(rel), max.min(i32::MAX as usize) as i32).filter(|b| b.len() <= max),
        }
    }
}

#[cfg(test)]
pub(crate) mod fake {
    //! `PickedFolders` over a real folder, as Android's provider for shared storage behaves.
    use super::*;

    pub(crate) const ROOT: &str = "content://com.android.externalstorage.documents/tree/ABCD-1234%3AVideos/document/ABCD-1234%3AVideos";

    pub(crate) struct FakeFolders {
        pub dir: PathBuf,
        /// The card is out, or the permission is gone.
        pub gone: std::sync::atomic::AtomicBool,
        pub free: std::sync::atomic::AtomicI64,
        /// Folders (the end of their path) that cannot be listed, files that cannot be read.
        pub broken: Mutex<Vec<String>>,
    }

    impl FakeFolders {
        pub fn new(dir: &Path) -> Arc<FakeFolders> {
            std::fs::create_dir_all(dir).unwrap();
            Arc::new(FakeFolders { dir: dir.to_owned(), gone: false.into(), free: (1i64 << 40).into(), broken: Mutex::default() })
        }

        fn is_broken(&self, path: &Path) -> bool {
            self.broken.lock().unwrap().iter().any(|b| path.ends_with(b))
        }

        fn path(&self, address: &str) -> Option<PathBuf> {
            if self.gone.load(std::sync::atomic::Ordering::SeqCst) {
                return None;
            }
            let id = percent_decode_str(address.rsplit_once("/document/").unwrap().1).decode_utf8().unwrap().into_owned();
            let rel = id.strip_prefix("ABCD-1234:Videos").expect("inside the picked folder");
            Some(rel.split('/').filter(|p| !p.is_empty()).fold(self.dir.clone(), |a, p| a.join(p)))
        }
    }

    impl PickedFolders for FakeFolders {
        fn list(&self, folder: String) -> Option<Vec<PickedFile>> {
            let rd = std::fs::read_dir(self.path(&folder).filter(|p| !self.is_broken(p))?).ok()?;
            Some(rd.flatten()
                .map(|e| {
                    let m = e.metadata().unwrap();
                    PickedFile { name: e.file_name().into_string().unwrap(), is_dir: m.is_dir(), size: if m.is_dir() { 0 } else { m.len() as i64 } }
                })
                .collect())
        }
        fn read(&self, file: String, max: i32) -> Option<Vec<u8>> {
            std::fs::read(self.path(&file).filter(|p| !self.is_broken(p))?).ok().filter(|b| b.len() <= max as usize)
        }
        fn write(&self, folder: String, name: String, bytes: Vec<u8>) -> bool {
            self.path(&folder).is_some_and(|p| std::fs::write(p.join(name), bytes).is_ok())
        }
        fn make_folder(&self, folder: String, name: String) -> bool {
            self.path(&folder).is_some_and(|p| p.join(&name).is_dir() || std::fs::create_dir(p.join(&name)).is_ok())
        }
        fn create(&self, folder: String, name: String) -> Option<String> {
            // (As the system does it: never one that is there.)
            let dir = self.path(&folder)?;
            let name = if dir.join(&name).exists() { format!("{name} (1)") } else { name };
            std::fs::File::create_new(dir.join(&name)).ok()?;
            Some(format!("{folder}%2F{}", utf8_percent_encode(&name, DOCUMENT)))
        }
        fn copy_in(&self, from: String, to: String) -> bool {
            let from = if is_picked(&from) { self.path(&from) } else { Some(PathBuf::from(from)) };
            from.zip(self.path(&to)).is_some_and(|(from, to)| std::fs::copy(from, to).is_ok())
        }
        fn copy_out(&self, file: String, to: String) -> bool {
            self.path(&file).is_some_and(|p| std::fs::copy(p, to).is_ok())
        }
        fn remove(&self, address: String) -> bool {
            self.path(&address).is_some_and(|p| if p.is_dir() { std::fs::remove_dir_all(p).is_ok() } else { std::fs::remove_file(p).is_ok() })
        }
        fn space(&self, _: String) -> PickedSpace {
            let total = if self.gone.load(std::sync::atomic::Ordering::SeqCst) { 0 } else { 1 << 41 };
            PickedSpace { free: self.free.load(std::sync::atomic::Ordering::SeqCst).min(total), total }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::fake::*;
    use super::*;

    fn both(tmp: &Path) -> Vec<(Place, Arc<dyn PickedFolders>, PathBuf)> {
        let fake: Arc<dyn PickedFolders> = FakeFolders::new(&tmp.join("card"));
        vec![
            (Place::of(&tmp.join("plain").to_string_lossy(), Some(&fake)).unwrap(), fake.clone(), tmp.join("plain")),
            (Place::of(ROOT, Some(&fake)).unwrap(), fake.clone(), tmp.join("card")),
        ]
    }

    #[test]
    fn addresses_there_and_back() {
        let tmp = tempfile::tempdir().unwrap();
        for (place, ..) in both(tmp.path()) {
            for rel in ["Movies/Film (2008)/Film (2008).mp4", "Shows/Été 100% & #1/S01E01 - What's up.mkv", "a"] {
                assert_eq!(place.rel_of(&place.address(rel)).as_deref(), Some(rel));
            }
            assert_eq!(place.rel_of(&place.address("")), None);
            assert_eq!(place.rel_of("/elsewhere/a.mkv"), None);
            assert_eq!(place.rel_of(&format!("{}/../../x", place.address("a"))), None);
        }
        let fake: Arc<dyn PickedFolders> = FakeFolders::new(tmp.path());
        let place = Place::of(ROOT, Some(&fake)).unwrap();
        assert_eq!(place.address("Movies/A b.mp4"), format!("{ROOT}%2FMovies%2FA%20b.mp4"));
        assert_eq!(place.rel_of(&format!("{ROOT}%2F..%2Fx")), None);
        assert_eq!(place.rel_of(&format!("{ROOT}2%2Fx")), None);
        let card = Place::of("content://p/tree/AB-12%3A/document/AB-12%3A", Some(&fake)).unwrap();
        assert_eq!(card.address("Movies/a"), "content://p/tree/AB-12%3A/document/AB-12%3AMovies%2Fa");
        assert_eq!(card.rel_of(&card.address("Movies/a")).as_deref(), Some("Movies/a"));
        assert!(Place::of(ROOT, None).is_none());
    }

    #[test]
    fn a_path_is_found_below_its_folder_whatever_its_letters() {
        let rel = |root: &str, path: &'static str, any_case| below(Path::new(root), Path::new(path), any_case).map(|p| p.join("/"));
        assert_eq!(rel("/Vids/StreamDL", "/vids/streamdl/Movies/A.mkv", true).as_deref(), Some("Movies/A.mkv"));
        assert_eq!(rel("/Vids/StreamDL", "/vids/streamdl/Movies/A.mkv", false), None);
        assert_eq!(rel("/Vids/StreamDL/", "/Vids/StreamDL/A.mkv", false).as_deref(), Some("A.mkv"));
        assert_eq!(rel("/Vids", "/VidsToo/A.mkv", true), None);
        assert_eq!(rel("/Vids", "/Vids", true).as_deref(), Some(""));
        assert_eq!(rel("/Vids/StreamDL", "/Vids", true), None);
        assert_eq!(rel("/Vids", "/Vids/../etc", true), None);
    }

    /// Runs where paths look like this.
    #[cfg(windows)]
    #[test]
    fn drives_and_backslashes() {
        let place = Place::of("D:\\Videos\\StreamDL", None).unwrap();
        assert_eq!(place.address("Movies/A (2000)/A.mkv"), "D:\\Videos\\StreamDL\\Movies\\A (2000)\\A.mkv");
        assert_eq!(place.rel_of("d:\\videos\\StreamDL\\Movies\\A (2000)\\A.mkv").as_deref(), Some("Movies/A (2000)/A.mkv"));
        assert_eq!(place.rel_of("C:\\Videos\\StreamDL\\A.mkv"), None);
        assert!(place.same_as(&Place::of("d:/videos/streamdl", None).unwrap()));
    }

    #[test]
    fn a_video_is_put_removed_and_never_replaces_another() {
        let tmp = tempfile::tempdir().unwrap();
        for (i, (place, folders, dir)) in both(tmp.path()).into_iter().enumerate() {
            let from = tmp.path().join(format!("from{i}.mkv"));
            std::fs::write(&from, b"first").unwrap();
            let one = place.put(&from.to_string_lossy(), 5, "Movies/A (2000)/A.mkv", Some(&folders), true, &|_| ()).unwrap();
            assert_eq!(one.rel, "Movies/A (2000)/A.mkv");
            assert_eq!(one.moved, i == 0);
            assert_eq!(from.exists(), i == 1);
            std::fs::write(&from, b"second").unwrap();
            let two = place.put(&from.to_string_lossy(), 6, "Movies/A (2000)/a.mkv", Some(&folders), true, &|_| ()).unwrap();
            assert_eq!(two.rel, "Movies/A (2000)/a (2).mkv");
            assert_eq!(std::fs::read(dir.join("Movies/A (2000)/A.mkv")).unwrap(), b"first");
            assert_eq!(std::fs::read(dir.join("Movies/A (2000)/a (2).mkv")).unwrap(), b"second");
            assert!(place.has_file(&two.rel) == Some(true));

            place.remove_if_empty("Movies/A (2000)");
            assert!(place.has_file(&one.rel) == Some(true), "a folder with something in it stays");
            assert!(place.remove(&one.rel) && place.remove(&two.rel) && place.remove("Movies/never.mkv"));
            place.remove_if_empty("Movies/A (2000)");
            assert!(!dir.join("Movies/A (2000)").exists() && dir.join("Movies").exists());

            assert!(place.write("Movies/B/.x.json", b"1") && place.write("Movies/B/.x.json", b"2"));
            assert_eq!(place.read("Movies/B/.x.json", 10).as_deref(), Some(&b"2"[..]));
            assert_eq!(place.read("Movies/B/.x.json", 0), None);
            assert_eq!(place.list("Movies/B").unwrap().len(), 1);
        }
    }

    /// Other programs write into the folder as well.
    #[test]
    fn a_copy_replaces_nothing_that_is_not_the_apps() {
        let tmp = tempfile::tempdir().unwrap();
        let [(plain, ..), (card, folders, card_dir)] = both(tmp.path()).try_into().ok().unwrap();
        let dir = tmp.path().join("plain/Movies/A");
        for d in [&dir, &card_dir] {
            std::fs::create_dir_all(d).unwrap();
        }
        std::fs::write(card_dir.join("v.mkv"), b"video").unwrap();
        std::fs::write(dir.join(".A.mkv.part"), b"theirs").unwrap();
        let noted = std::cell::Cell::new(false);
        let appears = |n: Note| {
            // Known before it is there: the app can end at any moment.
            if let ([part], false) = (n.made.as_slice(), noted.replace(true)) {
                assert!(!Path::new(part).exists());
            }
            // (While it is copied. What is there from then on is never noted down as a copy.)
            if n.made.len() == 1 && !dir.join("A.mkv").exists() {
                std::fs::write(dir.join("A.mkv"), b"theirs too").unwrap();
            }
            assert!(!n.made.contains(&plain.address("Movies/A/A.mkv")));
        };
        let put = plain.put(&card.address("v.mkv"), 5, "Movies/A/A.mkv", Some(&folders), true, &appears).unwrap();
        assert_eq!((put.rel.as_str(), put.moved), ("Movies/A/A (2).mkv", false));
        assert_eq!(std::fs::read(dir.join("A.mkv")).unwrap(), b"theirs too");
        assert_eq!(std::fs::read(dir.join(".A.mkv.part")).unwrap(), b"theirs");
        assert_eq!(std::fs::read(dir.join("A (2).mkv")).unwrap(), b"video");
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 3);
    }

    #[test]
    fn no_space_or_no_folder_leaves_everything_as_it_was() {
        let tmp = tempfile::tempdir().unwrap();
        let fake = FakeFolders::new(&tmp.path().join("card"));
        let folders: Arc<dyn PickedFolders> = fake.clone();
        let place = Place::of(ROOT, Some(&folders)).unwrap();
        let from = tmp.path().join("v.mkv");
        std::fs::write(&from, b"video").unwrap();
        fake.free.store(1000, std::sync::atomic::Ordering::SeqCst);
        let err = place.put(&from.to_string_lossy(), 5, "Movies/A/A.mkv", Some(&folders), true, &|_| ()).err().unwrap();
        assert!(err.contains("not enough space"), "{err}");
        fake.gone.store(true, std::sync::atomic::Ordering::SeqCst);
        assert!(place.put(&from.to_string_lossy(), 5, "Movies/A/A.mkv", Some(&folders), true, &|_| ()).is_err());
        // Says it has another size than was copied: not whole.
        fake.gone.store(false, std::sync::atomic::Ordering::SeqCst);
        fake.free.store(0, std::sync::atomic::Ordering::SeqCst);
        assert!(place.put(&from.to_string_lossy(), 6, "Movies/A/A.mkv", Some(&folders), true, &|_| ()).is_err());
        assert!(from.exists() && place.has_file("Movies/A/A.mkv") == Some(false));
    }
}
