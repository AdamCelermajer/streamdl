//! Where finished downloads live under `downloads_dir`, and how names are made safe:
//!   Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>   (+ poster.jpg in the show folder)
//!   Movies/<Movie (Year)>/<Movie (Year)>.<ext>                      (+ poster.jpg)

use std::path::{Path, PathBuf};

use crate::types::MetaSnapshot;

/// Longest name part we create, in bytes (file systems allow 255; the extension, " (2)" and
/// `.part.meta` need room). Shorter on Windows: many programs, Explorer too, take only paths of up
/// to 259 characters, and a title's name is in the path twice.
pub(crate) const MAX_NAME_BYTES: usize = if cfg!(windows) { 80 } else { 120 };

/// Extension used when neither the downloaded file nor the stream names one.
const DEFAULT_EXT: &str = "mp4";

/// Makes `name` safe as a file or folder name on Android's external storage (FAT/sdcardfs
/// rules, which are also Windows' rules): no `<>:"/\|?*`, no control characters, no leading or
/// trailing dots/spaces, single spaces, at most `MAX_NAME_BYTES` bytes. Never empty.
pub fn sanitize(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    let mut last_space = true; // drops leading spaces
    for c in name.chars() {
        let c = match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => ' ',
            c if c.is_control() => ' ',
            c if c.is_whitespace() => ' ',
            c => c,
        };
        if c == ' ' {
            if !last_space {
                out.push(' ');
            }
            last_space = true;
        } else {
            out.push(c);
            last_space = false;
        }
    }
    let mut s = out.trim_matches([' ', '.']).to_string();
    if s.len() > MAX_NAME_BYTES {
        let mut end = MAX_NAME_BYTES;
        while !s.is_char_boundary(end) {
            end -= 1;
        }
        s.truncate(end);
        s = s.trim_end_matches([' ', '.']).to_string();
    }
    if s.is_empty() {
        s = "Untitled".to_string();
    }
    s
}

/// `name` (a whole file or folder name) as Windows takes it: "Con", "Nul.mkv" and the like are
/// devices there, and get a `_` in front.
pub(crate) fn no_device(name: String, windows: bool) -> String {
    if windows && fastdl::naming::is_reserved(&name) { format!("_{name}") } else { name }
}

/// An episode of a show (goes under `Shows/`), as opposed to a single video (`Movies/`).
pub fn is_episode(meta: &MetaSnapshot) -> bool {
    meta.kind == "series" || (meta.season.is_some() && meta.episode.is_some())
}

/// "Show (2019)", or "Show" when the year is unknown.
pub fn title_folder_name(name: &str, year: Option<i32>) -> String {
    let name = match year.filter(|y| *y > 0) {
        Some(y) => format!("{} ({y})", sanitize(name)),
        None => sanitize(name),
    };
    no_device(name, cfg!(windows))
}

/// The title's folder: `Shows/<Show (Year)>` or `Movies/<Movie (Year)>`.
pub fn title_dir(downloads_dir: &Path, meta: &MetaSnapshot) -> PathBuf {
    let top = if is_episode(meta) { "Shows" } else { "Movies" };
    downloads_dir.join(top).join(title_folder_name(&meta.name, meta.year))
}

pub fn poster_path(downloads_dir: &Path, meta: &MetaSnapshot) -> PathBuf {
    title_dir(downloads_dir, meta).join("poster.jpg")
}

/// "S01E03" (season/episode default to 1 when the addon gave none).
pub fn episode_code(meta: &MetaSnapshot) -> String {
    format!("S{:02}E{:02}", meta.season.unwrap_or(1).max(0), meta.episode.unwrap_or(1).max(0))
}

/// "S01E03 - Episode title", or "S01E03" when the episode has no title.
pub fn episode_label(meta: &MetaSnapshot) -> String {
    let code = episode_code(meta);
    match meta.episode_title.as_deref().map(str::trim).filter(|t| !t.is_empty()) {
        Some(t) => format!("{code} - {t}"),
        None => code,
    }
}

/// The extension (lowercase, no dot) of a file name, if it looks like one ("mkv", "mp4").
pub fn extension_of(file_name: &str) -> Option<String> {
    let (stem, ext) = file_name.rsplit_once('.')?;
    if stem.is_empty() || ext.is_empty() || ext.len() > 5 || !ext.chars().all(|c| c.is_ascii_alphanumeric()) {
        return None;
    }
    Some(ext.to_ascii_lowercase())
}

/// The extension for the final file: the downloaded file's, else the stream's file name hint's,
/// else "mp4". Only a video's (or a sound's): nothing else that others say gets into the library.
pub fn pick_extension(downloaded_name: &str, hint: Option<&str>) -> String {
    let media = |name: &str| extension_of(name).filter(|e| fastdl::naming::is_media(e));
    media(downloaded_name).or_else(|| hint.and_then(media)).unwrap_or_else(|| DEFAULT_EXT.to_string())
}

/// The final file of a download (not created, not checked for collisions):
/// `Shows/<Show (Year)>/Season 01/S01E03 - <Episode title>.<ext>` or
/// `Movies/<Movie (Year)>/<Movie (Year)>.<ext>`.
pub fn target_path(downloads_dir: &Path, meta: &MetaSnapshot, ext: &str) -> PathBuf {
    let dir = title_dir(downloads_dir, meta);
    let ext = if ext.is_empty() { DEFAULT_EXT } else { ext };
    if is_episode(meta) {
        let season = format!("Season {:02}", meta.season.unwrap_or(1).max(0));
        dir.join(season).join(format!("{}.{ext}", sanitize(&episode_label(meta))))
    } else {
        dir.join(format!("{}.{ext}", title_folder_name(&meta.name, meta.year)))
    }
}

/// `target_path` and `title_dir` seen from the library folder, with `/` between the names.
pub fn rel_target(meta: &MetaSnapshot, ext: &str) -> String {
    slashes(&target_path(Path::new(""), meta, ext))
}

pub fn rel_title_dir(meta: &MetaSnapshot) -> String {
    slashes(&title_dir(Path::new(""), meta))
}

fn slashes(path: &Path) -> String {
    path.components().map(|c| c.as_os_str().to_string_lossy()).collect::<Vec<_>>().join("/")
}

/// `path`, or `<stem> (2).<ext>`, `(3)`... if something else already has that name.
pub fn free_path(path: PathBuf) -> PathBuf {
    if !path.exists() {
        return path;
    }
    let stem = path.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let ext = path.extension().map(|s| s.to_string_lossy().into_owned());
    for i in 2..1000 {
        let name = match &ext {
            Some(e) => format!("{stem} ({i}).{e}"),
            None => format!("{stem} ({i})"),
        };
        let candidate = path.with_file_name(name);
        if !candidate.exists() {
            return candidate;
        }
    }
    path
}

/// Where a download is kept while fastdl works on it (fastdl names the file itself).
pub fn staging_root(downloads_dir: &Path) -> PathBuf {
    downloads_dir.join(".staging")
}

pub fn staging_dir(downloads_dir: &Path, download_id: &str) -> PathBuf {
    staging_root(downloads_dir).join(download_id)
}

/// The folder in a library on another drive that has a folder for each installation of the app, which
/// is its `downloads_dir`. In an older version it was the `downloads_dir` of all of them.
const SHARED: &str = ".unfinished";

/// Where an older version kept unfinished downloads, of this and maybe of other installations.
pub fn shared_before(downloads_dir: &Path) -> Option<&Path> {
    downloads_dir.parent().filter(|p| is_shared(p))
}

pub fn is_shared(downloads_dir: &Path) -> bool {
    downloads_dir.file_name().is_some_and(|n| n == SHARED)
}

/// What the built-in torrent engine has of the torrents it fetches (`crate::torrents`).
pub fn torrents_root(downloads_dir: &Path) -> PathBuf {
    downloads_dir.join(".torrents")
}

/// Total size of the files under `dir` (0 if it does not exist).
pub fn dir_size(dir: &Path) -> u64 {
    let Ok(rd) = std::fs::read_dir(dir) else { return 0 };
    let mut total = 0;
    for e in rd.flatten() {
        match e.file_type() {
            Ok(t) if t.is_dir() => total += dir_size(&e.path()),
            // (The list of what is in a title's folder is not a download.)
            Ok(t) if t.is_file() && super::info::is_info(&e.file_name().to_string_lossy()) => {}
            Ok(t) if t.is_file() => total += e.metadata().map(|m| m.len()).unwrap_or(0),
            _ => {}
        }
    }
    total
}

/// Removes `dir` if it is empty (ignores every error).
pub fn remove_if_empty(dir: &Path) {
    let _ = std::fs::remove_dir(dir);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn meta(kind: &str, name: &str, year: Option<i32>) -> MetaSnapshot {
        MetaSnapshot {
            meta_id: "tt1".into(),
            kind: kind.into(),
            name: name.into(),
            year,
            poster: None,
            background: None,
            description: None,
            video_id: "tt1:1:3".into(),
            season: None,
            episode: None,
            episode_title: None,
            episode_overview: None,
            episode_thumbnail: None,
        }
    }

    fn rel(p: PathBuf) -> String {
        p.strip_prefix("/dl").unwrap().to_string_lossy().replace('\\', "/")
    }

    #[test]
    fn sanitizes_names() {
        assert_eq!(sanitize("Mission: Impossible"), "Mission Impossible");
        assert_eq!(sanitize("  What/If...?  "), "What If");
        assert_eq!(sanitize("a<b>c:d\"e/f\\g|h?i*j"), "a b c d e f g h i j");
        assert_eq!(sanitize("tab\there\nnewline"), "tab here newline");
        assert_eq!(sanitize("..."), "Untitled");
        assert_eq!(sanitize(""), "Untitled");
        assert_eq!(sanitize(".hidden"), "hidden");
        assert_eq!(sanitize("Amélie"), "Amélie");
        let long = "é".repeat(200);
        let s = sanitize(&long);
        assert!(s.len() <= MAX_NAME_BYTES && !s.is_empty());
        assert!(s.chars().all(|c| c == 'é'));
    }

    #[test]
    fn names_of_devices_on_windows() {
        let on = |windows: bool| ["Con", "NUL.2019", "Com1", "Con (2019)", "Contact", "aux "].map(|n| no_device(n.to_owned(), windows));
        assert_eq!(on(true), ["_Con", "_NUL.2019", "_Com1", "Con (2019)", "Contact", "_aux "]);
        assert_eq!(on(false), ["Con", "NUL.2019", "Com1", "Con (2019)", "Contact", "aux "]);
    }

    #[test]
    fn episode_layout() {
        let mut m = meta("series", "The Show: Reloaded", Some(2019));
        m.season = Some(1);
        m.episode = Some(3);
        m.episode_title = Some("Pilot / Part 1".into());
        assert_eq!(
            rel(target_path(Path::new("/dl"), &m, "mkv")),
            "Shows/The Show Reloaded (2019)/Season 01/S01E03 - Pilot Part 1.mkv"
        );
        assert_eq!(rel(poster_path(Path::new("/dl"), &m)), "Shows/The Show Reloaded (2019)/poster.jpg");
        assert_eq!(episode_label(&m), "S01E03 - Pilot / Part 1");

        m.season = Some(12);
        m.episode = Some(104);
        m.episode_title = None;
        m.year = None;
        assert_eq!(rel(target_path(Path::new("/dl"), &m, "mp4")), "Shows/The Show Reloaded/Season 12/S12E104.mp4");

        // Specials.
        m.season = Some(0);
        m.episode = Some(2);
        m.episode_title = Some("  ".into());
        assert_eq!(rel(target_path(Path::new("/dl"), &m, "mp4")), "Shows/The Show Reloaded/Season 00/S00E02.mp4");
    }

    #[test]
    fn movie_layout() {
        let m = meta("movie", "Big Buck Bunny", Some(2008));
        assert_eq!(
            rel(target_path(Path::new("/dl"), &m, "mp4")),
            "Movies/Big Buck Bunny (2008)/Big Buck Bunny (2008).mp4"
        );
        assert_eq!(rel(poster_path(Path::new("/dl"), &m)), "Movies/Big Buck Bunny (2008)/poster.jpg");
        let m = meta("movie", "What?", None);
        assert_eq!(rel(target_path(Path::new("/dl"), &m, "")), "Movies/What/What.mp4");
        // Another kind with one video (tv, channel...) is laid out like a movie.
        let m = meta("tv", "News 24/7", None);
        assert_eq!(rel(target_path(Path::new("/dl"), &m, "ts")), "Movies/News 24 7/News 24 7.ts");
        // An "other" kind with season + episode is laid out like a show.
        let mut m = meta("other", "Lectures", Some(2020));
        m.season = Some(2);
        m.episode = Some(1);
        assert!(is_episode(&m));
        assert_eq!(rel(target_path(Path::new("/dl"), &m, "mkv")), "Shows/Lectures (2020)/Season 02/S02E01.mkv");
    }

    #[test]
    fn extensions() {
        assert_eq!(extension_of("Show.S01E01.1080p.WEB.MKV"), Some("mkv".into()));
        assert_eq!(extension_of("no extension"), None);
        assert_eq!(extension_of("weird.this is not an ext"), None);
        assert_eq!(extension_of(".hidden"), None);
        assert_eq!(pick_extension("video.mkv", Some("x.mp4")), "mkv");
        assert_eq!(pick_extension("download", Some("Movie.2008.avi")), "avi");
        assert_eq!(pick_extension("download.bin", Some("Movie.2008.avi")), "avi");
        assert_eq!(pick_extension("download.bin", None), "mp4");
        assert_eq!(pick_extension("film.RMVB", None), "rmvb");
        for name in ["film.exe", "film.exe.bin", "film.lnk", "film.url", "film.html", "film.part"] {
            assert_eq!(pick_extension(name, Some("film.cmd")), "mp4");
            assert_eq!(pick_extension(name, Some("film.webm")), "webm");
        }
        assert_eq!(pick_extension("download", None), "mp4");
    }

    #[test]
    fn free_path_avoids_existing_files() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("Movie (2008).mp4");
        assert_eq!(free_path(p.clone()), p);
        std::fs::write(&p, b"x").unwrap();
        let p2 = free_path(p.clone());
        assert_eq!(p2.file_name().unwrap().to_string_lossy(), "Movie (2008) (2).mp4");
        std::fs::write(&p2, b"x").unwrap();
        assert_eq!(free_path(p).file_name().unwrap().to_string_lossy(), "Movie (2008) (3).mp4");
        assert_eq!(dir_size(dir.path()), 2);
    }
}
