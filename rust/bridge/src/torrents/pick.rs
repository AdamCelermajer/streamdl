//! Which file of a torrent is the video.

use fastdl::torrent::{episode_of, TorrentRequest};

/// A file of a torrent, at its place in the torrent's own list.
#[derive(Clone, Debug)]
pub(super) struct TorrentFile {
    /// Its path inside the torrent, with `/`.
    pub path: String,
    pub len: u64,
    /// Not a real file: it only fills up a piece.
    pub padding: bool,
}

impl TorrentFile {
    pub fn name(&self) -> &str {
        self.path.rsplit('/').next().unwrap_or(&self.path)
    }

    /// The extension in lower case ("mkv").
    pub fn extension(&self) -> Option<String> {
        let (_, e) = self.name().rsplit_once('.')?;
        ((2..=5).contains(&e.len()) && e.bytes().all(|b| b.is_ascii_alphanumeric())).then(|| e.to_ascii_lowercase())
    }

    fn is_video(&self) -> bool {
        const EXT: [&str; 16] =
            ["mkv", "mp4", "avi", "mov", "wmv", "flv", "webm", "m4v", "mpg", "mpeg", "ts", "m2ts", "3gp", "ogv", "divx", "vob"];
        !self.padding && self.len > 0 && self.extension().is_some_and(|e| EXT.contains(&e.as_str()))
    }
}

/// The video to fetch. In this order:
/// 1. the video the addon names by its place in the list (`file_idx`), unless its name is
///    another one than the addon says and that name is there too;
/// 2. the video with the name the addon says;
/// 3. a video of the episode in that name ("S01E02"), the largest;
/// 4. the largest video.
///
/// None: the torrent has no video (archives, music, pictures).
pub(super) fn pick(files: &[TorrentFile], req: &TorrentRequest) -> Option<usize> {
    let lower = |s: &str| s.rsplit(['/', '\\']).next().unwrap_or(s).trim().to_lowercase();
    let hint = req.filename_hint.as_deref().map(lower).filter(|h| !h.is_empty());
    let named = |i: usize| hint.as_deref().is_some_and(|h| lower(&files[i].path) == h);
    let videos: Vec<usize> = (0..files.len()).filter(|&i| files[i].is_video()).collect();
    let largest = |of: Vec<usize>| of.into_iter().max_by_key(|&i| files[i].len);

    let by_name: Vec<usize> = videos.iter().copied().filter(|&i| named(i)).collect();
    if let Some(i) = req.file_idx.map(|i| i as usize).filter(|i| videos.contains(i)) {
        if named(i) || by_name.is_empty() {
            return Some(i);
        }
    }
    if !by_name.is_empty() {
        return largest(by_name);
    }
    if let Some(episode) = hint.as_deref().and_then(episode_of) {
        let of_episode: Vec<usize> = videos.iter().copied().filter(|&i| episode_of(files[i].name()) == Some(episode)).collect();
        if !of_episode.is_empty() {
            return largest(of_episode);
        }
    }
    largest(videos)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn files(list: &[(&str, u64)]) -> Vec<TorrentFile> {
        list.iter().map(|(p, len)| TorrentFile { path: p.to_string(), len: *len, padding: p.starts_with(".pad/") }).collect()
    }

    fn req(idx: Option<u32>, name: Option<&str>) -> TorrentRequest {
        TorrentRequest { info_hash: "00".into(), file_idx: idx, filename_hint: name.map(String::from), trackers: vec![] }
    }

    #[test]
    fn picks_the_right_video() {
        let pack = files(&[
            ("Show/readme.txt", 10),
            ("Show/Show.S01E01.mkv", 500),
            (".pad/12", 12),
            ("Show/Show.S01E02.mkv", 400),
            ("Show/Show.S01E02.sample.mkv", 20),
            ("Show/Extras/Making of.mp4", 900),
        ]);
        // The place in the list, counted as the torrent counts.
        assert_eq!(pick(&pack, &req(Some(3), None)), Some(3));
        assert_eq!(pick(&pack, &req(Some(3), Some("Show.S01E02.mkv"))), Some(3));
        // The place is wrong (counted without the filler), the name is right.
        assert_eq!(pick(&pack, &req(Some(2), Some("Show.S01E02.mkv"))), Some(3));
        assert_eq!(pick(&pack, &req(Some(1), Some("show/show.s01e02.MKV"))), Some(3));
        // A name that is not there does not overrule the place; without a place, its episode does.
        assert_eq!(pick(&pack, &req(Some(1), Some("Other name.mkv"))), Some(1));
        assert_eq!(pick(&pack, &req(None, Some("Renamed 1x02 720p.mkv"))), Some(3));
        // Never a text file, never nothing while there is a video.
        assert_eq!(pick(&pack, &req(Some(0), None)), Some(5));
        assert_eq!(pick(&pack, &req(Some(99), None)), Some(5));
        assert_eq!(pick(&pack, &req(None, None)), Some(5));
        assert_eq!(pick(&files(&[("a.rar", 500), ("b.mkv", 0)]), &req(Some(0), None)), None);
        assert_eq!(files(&[("x/Movie.2010.MKV", 1)])[0].extension().as_deref(), Some("mkv"));
        assert_eq!(files(&[("x/Movie 2010.", 1)])[0].extension(), None);
    }
}
