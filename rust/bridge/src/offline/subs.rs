//! Subtitle files saved with a download: `<data_dir>/subs/<download id>/`, the files
//! (`0.srt`, `1.vtt`, ...) and `index.json`, which says what they are. File names in the index
//! are relative: iOS moves the app's folders on updates.
//!
//! The index holds no link: a subtitle link can carry a token, and it is not needed again.

use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::types::SubtitleTrack;

const INDEX: &str = "index.json";

#[derive(Debug, Default, Clone, PartialEq, Serialize, Deserialize)]
pub struct Index {
    /// The language that was asked for ("en"). With no `files` the subtitles are still missing.
    pub language: String,
    pub files: Vec<SavedFile>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SavedFile {
    pub file: String,
    pub lang: String,
    pub label: Option<String>,
    pub addon_name: String,
    /// It came with the stream, not from a subtitle addon: it fits that file only.
    #[serde(default)]
    pub of_stream: bool,
}

impl Index {
    /// The files that are really there, as the player gets them.
    pub fn tracks(&self, dir: &Path) -> Vec<SubtitleTrack> {
        self.files
            .iter()
            .enumerate()
            .map(|(i, f)| (i, f, dir.join(&f.file)))
            .filter(|(_, _, path)| path.is_file())
            .map(|(i, f, path)| SubtitleTrack {
                id: format!("saved-{i}"),
                lang: f.lang.clone(),
                label: f.label.clone(),
                url: path.to_string_lossy().into_owned(),
                addon_name: f.addon_name.clone(),
            })
            .collect()
    }
}

/// The index of a download; an empty one when there is none.
pub fn read(dir: &Path) -> Index {
    std::fs::read(dir.join(INDEX)).ok().and_then(|json| serde_json::from_slice(&json).ok()).unwrap_or_default()
}

pub fn write(dir: &Path, index: &Index) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    let tmp = dir.join("index.json.tmp");
    std::fs::write(&tmp, serde_json::to_vec(index).map_err(std::io::Error::other)?)?;
    fastdl::platform::rename(&tmp, &dir.join(INDEX))
}

/// The download goes on with another stream: subtitles made for the old one are asked for again
/// when it is finished.
pub fn forget_stream(dir: &Path) {
    let mut index = read(dir);
    if index.files.iter().any(|f| f.of_stream) {
        index.files.clear();
        let _ = write(dir, &index);
    }
}

/// The languages Settings offers, with the ways addons name them (ISO 639-2 codes, words,
/// OpenSubtitles' own codes).
const LANGUAGES: &[(&str, &[&str])] = &[
    ("en", &["eng", "english"]),
    ("es", &["spa", "spl", "spn", "ea", "spanish"]),
    ("fr", &["fre", "fra", "french"]),
    ("de", &["ger", "deu", "german"]),
    ("it", &["ita", "italian"]),
    ("pt", &["por", "pob", "pb", "portuguese"]),
    ("pl", &["pol", "polish"]),
    ("nl", &["dut", "nld", "dutch"]),
    ("he", &["heb", "iw", "hebrew"]),
    ("ar", &["ara", "arabic"]),
    ("ru", &["rus", "russian"]),
    ("tr", &["tur", "turkish"]),
];

/// True if an addon's language ("eng", "en-US", "English") is `wanted` ("en").
pub fn is_language(lang: &str, wanted: &str) -> bool {
    let lang = lang.trim().to_lowercase();
    let wanted = wanted.trim().to_lowercase();
    let base = lang.split(['-', '_', ' ', '(']).next().unwrap_or("");
    if wanted.is_empty() || base.is_empty() {
        return false;
    }
    let names = LANGUAGES.iter().find(|(code, _)| *code == wanted).map(|(_, names)| *names).unwrap_or(&[]);
    [lang.as_str(), base].iter().any(|l| *l == wanted || names.contains(l))
}

/// The file extension for what an addon sent, or None if it is no subtitle file (an error page,
/// an archive, an empty answer).
pub fn extension(bytes: &[u8]) -> Option<&'static str> {
    // Only what the checks need: the start of the text, whatever its encoding (UTF-16 has NULs).
    let head: String =
        bytes.iter().take(64 * 1024).filter(|b| **b != 0).map(|b| if b.is_ascii() { *b as char } else { '?' }).collect();
    let head = head.trim_start_matches(['?', ' ', '\r', '\n', '\t']);
    if head.starts_with("WEBVTT") {
        Some("vtt")
    } else if head.contains("[Script Info]") {
        Some("ass")
    } else if head.starts_with('<') {
        None
    } else {
        head.contains("-->").then_some("srt")
    }
}

#[cfg(test)]
mod unit {
    use super::*;

    #[test]
    fn languages_are_recognised_however_addons_write_them() {
        for lang in ["eng", "en", "EN", "English", "en-US", "en_GB", "English (SDH)"] {
            assert!(is_language(lang, "en"), "{lang}");
        }
        for lang in ["", "spa", "ger", "enm", "french"] {
            assert!(!is_language(lang, "en"), "{lang}");
        }
        assert!(is_language("pob", "pt") && is_language("pt-br", "pt"));
        assert!(!is_language("eng", ""));
        // A language with no names of its own here still matches its code.
        assert!(is_language("ja", "ja"));
    }

    #[test]
    fn only_subtitle_files_are_kept() {
        assert_eq!(extension(b"\xef\xbb\xbf1\r\n00:00:01,000 --> 00:00:02,000\r\nHi\r\n"), Some("srt"));
        assert_eq!(extension(b"WEBVTT\n\n00:01.000 --> 00:02.000\nHi"), Some("vtt"));
        assert_eq!(extension(b"\xef\xbb\xbf[Script Info]\nTitle: x"), Some("ass"));
        let utf16: Vec<u8> = "\u{feff}1\n00:00:01,000 --> 00:00:02,000\nHi".encode_utf16().flat_map(u16::to_le_bytes).collect();
        assert_eq!(extension(&utf16), Some("srt"));
        assert_eq!(extension(b"<!DOCTYPE html><html>--></html>"), None);
        assert_eq!(extension(b"PK\x03\x04 zip"), None);
        assert_eq!(extension(b""), None);
    }

    #[test]
    fn the_index_lists_what_is_on_disk() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().join("d1");
        assert_eq!(read(&dir), Index::default());
        let file = |name: &str| SavedFile { file: name.into(), lang: "eng".into(), label: None, addon_name: "Subs".into(), of_stream: false };
        let index = Index { language: "en".into(), files: vec![file("0.srt"), file("1.srt")] };
        write(&dir, &index).unwrap();
        std::fs::write(dir.join("1.srt"), b"x").unwrap();
        assert_eq!(read(&dir), index);
        let tracks = read(&dir).tracks(&dir);
        assert_eq!(tracks.len(), 1);
        assert_eq!((tracks[0].id.as_str(), tracks[0].url.as_str()), ("saved-1", dir.join("1.srt").to_string_lossy().as_ref()));
    }
}
