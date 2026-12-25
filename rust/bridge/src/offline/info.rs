//! What a title's folder says about its videos: `.streamdl.json` next to the poster. With it the
//! downloads are found again when the folder was moved or renamed, or the app was installed anew
//! (its database is gone then).
//!
//! The file lies where other apps can read and change it. So it holds no link of any kind (also
//! a poster's address can carry a key), and what it says is not trusted: a video counts only if
//! it is in the listing of that folder, with the size it had when it was finished.

use std::collections::HashSet;
use std::path::Path;

use serde::{Deserialize, Serialize};

use super::place::join;
use crate::types::MetaSnapshot;

pub const FILE: &str = ".streamdl.json";

/// `.streamdl.json`, or `.streamdl-2.json`: beside one that an earlier installation of the app
/// wrote, and this one may not touch.
pub fn is_info(name: &str) -> bool {
    name.starts_with(".streamdl") && name.ends_with(".json")
}

/// The names to try for a new one.
pub fn names() -> impl Iterator<Item = String> {
    std::iter::once(FILE.to_owned()).chain((2..=9).map(|i| format!(".streamdl-{i}.json")))
}

const VERSION: u32 = 1;
/// Longer than any real one; a bigger file is not ours.
pub const MAX_BYTES: usize = 8 * 1024 * 1024;
const MAX_TEXT: usize = 10_000;
/// `Shows/<Show>/Season 01` below the chosen folder, and two folders of the user's around it.
const MAX_DEPTH: usize = 5;
const MAX_FOLDERS: usize = 5_000;

/// One file or folder of a listing.
#[derive(Debug, Clone, PartialEq)]
pub struct Item {
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
}

/// A folder that can be looked through. `rel`: names joined with `/`; "" is the folder itself.
pub trait Files {
    /// None: it could not be read, which is not the same as an empty one.
    fn list(&self, rel: &str) -> Option<Vec<Item>>;
    /// None: not there, not readable, or longer than `max`.
    fn read(&self, rel: &str, max: usize) -> Option<Vec<u8>>;
}

/// A folder with a plain path.
pub struct PlainFiles<'a>(pub &'a Path);

impl PlainFiles<'_> {
    fn at(&self, rel: &str) -> std::path::PathBuf {
        rel.split('/').filter(|p| !p.is_empty()).fold(self.0.to_path_buf(), |path, p| path.join(p))
    }
}

impl Files for PlainFiles<'_> {
    fn list(&self, rel: &str) -> Option<Vec<Item>> {
        let item = |e: std::fs::DirEntry| {
            let kind = e.file_type().ok()?;
            // (No links: they could lead out of the folder, or in a circle.)
            (kind.is_dir() || kind.is_file()).then_some(())?;
            let size = if kind.is_file() { e.metadata().ok()?.len() } else { 0 };
            Some(Item { name: e.file_name().into_string().ok()?, is_dir: kind.is_dir(), size })
        };
        Some(std::fs::read_dir(self.at(rel)).ok()?.flatten().filter_map(item).collect())
    }

    fn read(&self, rel: &str, max: usize) -> Option<Vec<u8>> {
        let path = self.at(rel);
        let len = std::fs::metadata(&path).ok()?.len();
        if len > max as u64 {
            return None;
        }
        std::fs::read(path).ok()
    }
}

#[derive(Debug, Default, Clone, PartialEq, Serialize, Deserialize)]
struct Info {
    version: u32,
    #[serde(default)]
    videos: Vec<Video>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Video {
    /// Seen from the title's folder: "Season 01/S01E03 - Pilot.mkv".
    file: String,
    size: u64,
    completed_at: i64,
    meta_id: String,
    kind: String,
    video_id: String,
    name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    year: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    season: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    episode: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    episode_title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    episode_overview: Option<String>,
}

impl Video {
    fn of(file: &str, size: u64, completed_at: i64, m: &MetaSnapshot) -> Video {
        // (Longer ones would not be read again: `usable`.)
        let short = |t: &Option<String>| t.as_ref().map(|t| t[..t.floor_char_boundary(MAX_TEXT)].to_owned());
        Video {
            file: file.into(),
            size,
            completed_at,
            meta_id: m.meta_id.clone(),
            kind: m.kind.clone(),
            video_id: m.video_id.clone(),
            name: m.name.clone(),
            year: m.year,
            description: short(&m.description),
            season: m.season,
            episode: m.episode,
            episode_title: short(&m.episode_title),
            episode_overview: short(&m.episode_overview),
        }
    }

    fn usable(&self) -> bool {
        let texts = [Some(&self.name), self.description.as_ref(), self.episode_title.as_ref(), self.episode_overview.as_ref()];
        self.size > 0
            && [&self.meta_id, &self.kind, &self.video_id, &self.name].iter().all(|s| !s.trim().is_empty() && s.len() < 1_000)
            && texts.into_iter().flatten().all(|s| s.len() <= MAX_TEXT)
    }

    fn meta(self) -> MetaSnapshot {
        MetaSnapshot {
            meta_id: self.meta_id,
            kind: self.kind,
            name: self.name,
            year: self.year,
            poster: None,
            background: None,
            description: self.description,
            video_id: self.video_id,
            season: self.season,
            episode: self.episode,
            episode_title: self.episode_title,
            episode_overview: self.episode_overview,
            episode_thumbnail: None,
        }
    }
}

fn parse(bytes: &[u8]) -> Option<Info> {
    serde_json::from_slice::<Info>(bytes).ok().filter(|i| i.version == VERSION)
}

/// `bytes` (what the title's folder has now, if anything) with this video in it. None: that is
/// nothing the app can read, or it would be too long to be read again.
pub fn with_video(bytes: Option<&[u8]>, file: &str, size: u64, completed_at: i64, meta: &MetaSnapshot) -> Option<Vec<u8>> {
    let mut info = match bytes {
        Some(bytes) => parse(bytes)?,
        None => Info::default(),
    };
    info.version = VERSION;
    info.videos.retain(|v| v.file != file && (v.meta_id != meta.meta_id || v.video_id != meta.video_id));
    info.videos.push(Video::of(file, size, completed_at, meta));
    serde_json::to_vec_pretty(&info).ok().filter(|b| b.len() <= MAX_BYTES)
}

/// Whether the app can read it: another file of that name is left alone.
pub fn is_ours(bytes: &[u8]) -> bool {
    parse(bytes).is_some()
}

/// `bytes` without this video (`video_id` None: without the title). None: nothing is left to say, the file goes.
pub fn without_video(bytes: &[u8], meta_id: &str, video_id: Option<&str>) -> Option<Vec<u8>> {
    let mut info = parse(bytes)?;
    info.videos.retain(|v| v.meta_id != meta_id || video_id.is_some_and(|id| v.video_id != id));
    if info.videos.is_empty() {
        return None;
    }
    serde_json::to_vec_pretty(&info).ok()
}

/// A finished download that lies in the folder.
#[derive(Debug, Clone, PartialEq)]
pub struct Found {
    pub meta: MetaSnapshot,
    /// Seen from the folder that was looked through.
    pub file: String,
    pub size: u64,
    pub completed_at: i64,
}

/// Every download of the app in this folder, however its folders are called now.
pub fn scan(files: &dyn Files) -> Vec<Found> {
    let mut found = Vec::new();
    let mut seen = HashSet::new();
    let mut folders = vec![(String::new(), 0usize)];
    let mut looked = 0;
    while let Some((dir, depth)) = folders.pop() {
        looked += 1;
        if looked > MAX_FOLDERS {
            break;
        }
        let items = files.list(&dir).unwrap_or_default();
        let infos: Vec<Video> = items
            .iter()
            .filter(|i| !i.is_dir && is_info(&i.name))
            .filter_map(|i| parse(&files.read(&join(&dir, &i.name), MAX_BYTES)?))
            .flat_map(|info| info.videos)
            .collect();
        let below: Vec<&Item> = items.iter().filter(|i| i.is_dir && !i.name.starts_with('.')).collect();
        if !infos.is_empty() {
            // The title's own videos: here and in its season folders.
            let mut videos: Vec<(String, u64)> = here(&items, "");
            for season in &below {
                videos.extend(here(&files.list(&join(&dir, &season.name)).unwrap_or_default(), &season.name));
            }
            for (video, file) in matched(infos, videos) {
                if seen.insert((video.meta_id.clone(), video.video_id.clone())) {
                    let (size, completed_at) = (video.size, video.completed_at);
                    found.push(Found { meta: video.meta(), file: join(&dir, &file), size, completed_at });
                }
            }
        } else if depth < MAX_DEPTH {
            folders.extend(below.iter().map(|i| (join(&dir, &i.name), depth + 1)));
        }
    }
    found
}

fn ending(name: &str) -> Option<String> {
    super::place::split(name).1.rsplit_once('.').map(|(_, e)| e.to_lowercase())
}

fn here(items: &[Item], dir: &str) -> Vec<(String, u64)> {
    items.iter().filter(|i| !i.is_dir && i.size > 0 && !i.name.starts_with('.')).map(|i| (join(dir, &i.name), i.size)).collect()
}

/// Which file is which video: the one with its name, else (renamed) the only other one of exactly
/// its size and kind.
fn matched(videos: Vec<Video>, files: Vec<(String, u64)>) -> Vec<(Video, String)> {
    let videos: Vec<Video> = videos.into_iter().filter(Video::usable).collect();
    let mut taken: HashSet<String> = HashSet::new();
    let mut out = Vec::new();
    let mut renamed = Vec::new();
    for v in videos {
        if files.iter().any(|(name, size)| *name == v.file && *size == v.size) && taken.insert(v.file.clone()) {
            let file = v.file.clone();
            out.push((v, file));
        } else {
            renamed.push(v);
        }
    }
    let sizes: Vec<u64> = renamed.iter().map(|v| v.size).collect();
    for v in renamed {
        let mut same = files.iter().filter(|(name, size)| *size == v.size && ending(name) == ending(&v.file) && !taken.contains(name));
        if let (Some((name, _)), None, 1) = (same.next(), same.next(), sizes.iter().filter(|s| **s == v.size).count()) {
            out.push((v, name.clone()));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::super::tests::snapshot;
    use super::*;

    fn put(root: &Path, rel: &str, bytes: &[u8]) {
        let path = PlainFiles(root).at(rel);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, bytes).unwrap();
    }

    fn found(root: &Path) -> Vec<(String, String)> {
        let mut all: Vec<_> = scan(&PlainFiles(root)).into_iter().map(|f| (f.meta.video_id, f.file)).collect();
        all.sort();
        all
    }

    fn pairs(list: &[(&str, &str)]) -> Vec<(String, String)> {
        list.iter().map(|(a, b)| (a.to_string(), b.to_string())).collect()
    }

    #[test]
    fn downloads_are_found_again_also_moved_and_renamed() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        let e1 = snapshot("tt1", "series", "Show", Some(2019), Some((1, 1)), Some("One"));
        let e2 = snapshot("tt1", "series", "Show", Some(2019), Some((1, 2)), Some("Two"));
        let film = snapshot("tt2", "movie", "Film", Some(2008), None, None);
        let one = with_video(None, "Season 01/S01E01 - One.mkv", 3, 10, &e1).unwrap();
        let both = with_video(Some(&one), "Season 01/S01E02 - Two.mkv", 4, 11, &e2).unwrap();
        put(root, "Shows/Show (2019)/.streamdl.json", &both);
        put(root, "Shows/Show (2019)/Season 01/S01E01 - One.mkv", b"abc");
        put(root, "Shows/Show (2019)/Season 01/S01E02 - Two.mkv", b"abcd");
        put(root, "Movies/Film (2008)/.streamdl.json", &with_video(None, "Film (2008).mp4", 5, 12, &film).unwrap());
        put(root, "Movies/Film (2008)/Film (2008).mp4", b"abcde");
        put(root, "Movies/Film (2008)/poster.jpg", b"jpg");
        put(root, "Movies/Own/holiday.mp4", b"mine");
        let expected = pairs(&[
            ("tt1:1:1", "Shows/Show (2019)/Season 01/S01E01 - One.mkv"),
            ("tt1:1:2", "Shows/Show (2019)/Season 01/S01E02 - Two.mkv"),
            ("tt2", "Movies/Film (2008)/Film (2008).mp4"),
        ]);
        assert_eq!(found(root), expected);
        let all = scan(&PlainFiles(root));
        let f = all.iter().find(|f| f.meta.video_id == "tt2").unwrap();
        assert!(f.meta == film && f.size == 5 && f.completed_at == 12);

        // The title's folder, a season and a video got other names, and all of it another place.
        std::fs::create_dir_all(root.join("Mine/TV")).unwrap();
        std::fs::rename(root.join("Shows/Show (2019)"), root.join("Mine/TV/My show")).unwrap();
        std::fs::rename(root.join("Mine/TV/My show/Season 01"), root.join("Mine/TV/My show/S1")).unwrap();
        std::fs::rename(root.join("Mine/TV/My show/S1/S01E02 - Two.mkv"), root.join("Mine/TV/My show/S1/second.mkv")).unwrap();
        assert_eq!(found(root)[..2], pairs(&[("tt1:1:1", "Mine/TV/My show/S1/S01E01 - One.mkv"), ("tt1:1:2", "Mine/TV/My show/S1/second.mkv")]));

        // One that is gone, and one that is not whole.
        std::fs::remove_file(root.join("Mine/TV/My show/S1/second.mkv")).unwrap();
        put(root, "Movies/Film (2008)/Film (2008).mp4", b"ab");
        assert_eq!(found(root), pairs(&[("tt1:1:1", "Mine/TV/My show/S1/S01E01 - One.mkv")]));
    }

    #[test]
    fn two_videos_of_one_size_are_not_mixed_up() {
        let tmp = tempfile::tempdir().unwrap();
        let e = |n| snapshot("tt1", "series", "Show", None, Some((1, n)), None);
        let bytes = with_video(None, "a.mkv", 3, 1, &e(1)).unwrap();
        let bytes = with_video(Some(&bytes), "b.mkv", 3, 1, &e(2)).unwrap();
        put(tmp.path(), "Show/.streamdl.json", &bytes);
        put(tmp.path(), "Show/x.mkv", b"abc");
        put(tmp.path(), "Show/y.mkv", b"abc");
        assert_eq!(found(tmp.path()), vec![]);
        put(tmp.path(), "Show/a.mkv", b"abc");
        std::fs::remove_file(tmp.path().join("Show/y.mkv")).unwrap();
        assert_eq!(found(tmp.path()), pairs(&[("tt1:1:1", "Show/a.mkv"), ("tt1:1:2", "Show/x.mkv")]));
    }

    #[test]
    fn no_address_is_written_and_nothing_strange_is_taken() {
        let mut m = snapshot("tt2", "movie", "Film", None, None, None);
        m.poster = Some("https://images.example/KEY/p.jpg".into());
        m.background = Some("https://images.example/KEY/b.jpg".into());
        m.episode_thumbnail = Some("https://images.example/KEY/t.jpg".into());
        let bytes = with_video(None, "Film.mp4", 5, 1, &m).unwrap();
        assert!(!String::from_utf8_lossy(&bytes).contains("http"));

        let tmp = tempfile::tempdir().unwrap();
        put(tmp.path(), "outside.mp4", b"abcde");
        put(tmp.path(), "dl/Film/.streamdl.json", &with_video(None, "../../outside.mp4", 5, 1, &m).unwrap());
        assert_eq!(found(&tmp.path().join("dl")), vec![]);
        for junk in [&b"not json"[..], b"{}", b"{\"version\":99,\"videos\":[]}", b"[]", b""] {
            put(tmp.path(), "dl/Film/.streamdl.json", junk);
            assert_eq!(found(&tmp.path().join("dl")), vec![]);
        }
        m.name = "  ".into();
        put(tmp.path(), "dl/Film/.streamdl.json", &with_video(None, "Film.mp4", 5, 1, &m).unwrap());
        put(tmp.path(), "dl/Film/Film.mp4", b"abcde");
        assert_eq!(found(&tmp.path().join("dl")), vec![]);
    }

    #[test]
    fn a_deleted_video_leaves_the_file_with_the_last_one_it_goes() {
        let e = |n| snapshot("tt1", "series", "Show", None, Some((1, n)), None);
        let bytes = with_video(None, "a.mkv", 3, 1, &e(1)).unwrap();
        let bytes = with_video(Some(&bytes), "b.mkv", 3, 1, &e(2)).unwrap();
        let rest = without_video(&bytes, "tt1", Some("tt1:1:1")).unwrap();
        assert_eq!(parse(&rest).unwrap().videos.iter().map(|v| v.file.as_str()).collect::<Vec<_>>(), ["b.mkv"]);
        assert_eq!(without_video(&rest, "tt1", Some("tt1:1:2")), None);
        // Downloaded again, under another name: one entry.
        let again = with_video(Some(&bytes), "a (2).mkv", 9, 2, &e(1)).unwrap();
        assert_eq!(parse(&again).unwrap().videos.len(), 2);
    }
}
