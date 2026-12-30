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
    /// The languages that were asked for ("ro,en"). The subtitles of one with no file in `files` are still missing.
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
    /// The languages there is no file for.
    pub fn missing(&self, dir: &Path) -> Vec<String> {
        let there: Vec<_> = self.files.iter().filter(|f| dir.join(&f.file).is_file()).collect();
        languages(&self.language).into_iter().filter(|wanted| !there.iter().any(|f| closeness(&f.lang, wanted).is_some())).collect()
    }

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

/// Each language: its 2-letter code, its 3-letter ones, its name (`LanguageNames.kt` has the same list).
const LANGUAGES: &str = "\
    af afr Afrikaans|am amh Amharic|an arg Aragonese|ar ara Arabic|as asm Assamese|ast ast Asturian|\
    az aze Azerbaijani|be bel Belarusian|bg bul Bulgarian|bn ben Bengali|bo bod,tib Tibetan|\
    br bre Breton|bs bos Bosnian|ca cat Catalan|cs ces,cze Czech|cy cym,wel Welsh|da dan Danish|\
    de deu,ger German|dz dzo Dzongkha|el ell,gre Greek|en eng English|eo epo Esperanto|es spa Spanish|\
    et est Estonian|eu eus,baq Basque|fa fas,per Persian|fi fin Finnish|fil fil Filipino|fo fao Faroese|\
    fr fra,fre French|fy fry Frisian|ga gle Irish|gd gla Scottish Gaelic|gl glg Galician|\
    gu guj Gujarati|ha hau Hausa|he heb Hebrew|hi hin Hindi|hr hrv Croatian|ht hat Haitian Creole|\
    hu hun Hungarian|hy hye,arm Armenian|ia ina Interlingua|id ind Indonesian|ig ibo Igbo|\
    is isl,ice Icelandic|it ita Italian|ja jpn Japanese|jv jav Javanese|ka kat,geo Georgian|\
    kk kaz Kazakh|kl kal Greenlandic|km khm Khmer|kn kan Kannada|ko kor Korean|ku kur Kurdish|\
    ky kir Kyrgyz|la lat Latin|lb ltz Luxembourgish|lo lao Lao|lt lit Lithuanian|lv lav Latvian|\
    me mne Montenegrin|mg mlg Malagasy|mi mri,mao Maori|mk mkd,mac Macedonian|ml mal Malayalam|\
    mn mon Mongolian|mni mni Manipuri|mr mar Marathi|ms msa,may Malay|mt mlt Maltese|my mya,bur Burmese|\
    ne nep Nepali|nl nld,dut Dutch|nn nno Norwegian Nynorsk|no nor Norwegian|nv nav Navajo|\
    oc oci Occitan|or ori Odia|pa pan Punjabi|pl pol Polish|ps pus Pashto|pt por Portuguese|\
    qu que Quechua|rm roh Romansh|ro ron,rum Romanian|ru rus Russian|rw kin Kinyarwanda|sa san Sanskrit|\
    sat sat Santali|sd snd Sindhi|se sme Northern Sami|si sin Sinhala|sk slk,slo Slovak|\
    sl slv Slovenian|sm smo Samoan|so som Somali|sq sqi,alb Albanian|sr srp Serbian|su sun Sundanese|\
    sv swe Swedish|sw swa Swahili|syr syr Syriac|ta tam Tamil|te tel Telugu|tg tgk Tajik|th tha Thai|\
    ti tir Tigrinya|tk tuk Turkmen|tl tgl Tagalog|tr tur Turkish|tt tat Tatar|ug uig Uyghur|\
    uk ukr Ukrainian|ur urd Urdu|uz uzb Uzbek|vi vie Vietnamese|wo wol Wolof|xh xho Xhosa|\
    yi yid Yiddish|yo yor Yoruba|yue yue Cantonese|zh zho,chi Chinese|zu zul Zulu";

/// Codes that only subtitle addons use.
const OWN_CODES: &[(&str, &str)] = &[
    ("pob", "pt-br"),
    ("pb", "pt-br"),
    ("brazilian", "pt-br"),
    ("zht", "zh-hant"),
    ("cht", "zh-hant"),
    ("zhs", "zh-hans"),
    ("chs", "zh-hans"),
    ("zhc", "zh-hans"),
    ("cn", "zh-hans"),
    ("zhe", "zh"),
    ("ze", "zh"),
    ("ea", "es-419"),
    ("spl", "es-419"),
    ("spn", "es"),
    ("scc", "sr"),
    ("scr", "hr"),
    ("nob", "no"),
    ("nb", "no"),
    ("iw", "he"),
    ("in", "id"),
];

/// What people tell apart within a language, and the words that say so.
const VARIANTS: &[(&str, &[&str])] = &[
    ("pt-br", &["br", "brazil", "brasil", "brazilian", "brasileiro"]),
    ("zh-hans", &["hans", "cn", "sg", "simplified", "chs"]),
    ("zh-hant", &["hant", "tw", "hk", "mo", "traditional", "cht"]),
    ("es-419", &["419", "la", "mx", "latin", "latam", "latino"]),
    ("fr-ca", &["ca", "canada", "canadian"]),
];

/// An addon's language ("rum", "ro-RO", "Romanian") as the app's code ("ro", "pt-br"). What is not known stays as it is.
fn tag(lang: &str) -> String {
    let text = lang.trim().to_lowercase();
    if let Some((_, tag)) = OWN_CODES.iter().find(|(code, _)| *code == text) {
        return tag.to_string();
    }
    let words: Vec<&str> =
        text.split([' ', '-', '_', '(', ')', '[', ']', ',', '.', '/']).filter(|w| !w.is_empty()).collect();
    let rows = || LANGUAGES.split('|').filter_map(|row| row.split_once(' ').and_then(|(code, rest)| Some((code, rest.split_once(' ')?))));
    let by_code = |word: &str| rows().find(|(code, (long, _))| *code == word || long.split(',').any(|l| l == word));
    let by_name = |name: &str| rows().find(|(_, (_, known))| known.eq_ignore_ascii_case(name));
    let found = words.first().and_then(|first| by_code(first)).or_else(|| by_name(&text)).or_else(|| words.iter().find_map(|w| by_name(w)));
    let Some((base, _)) = found else { return text };
    VARIANTS
        .iter()
        .find(|(tag, names)| tag.split('-').next() == Some(base) && words.iter().any(|w| names.contains(w)))
        .map_or(base, |(tag, _)| tag)
        .to_string()
}

/// How well an addon's language suits `wanted` ("ro", "pt-br"): 0 is the very same, 1 another kind of the same language
/// (that of Portugal for that of Brazil). None: it is another language.
pub fn closeness(lang: &str, wanted: &str) -> Option<u8> {
    let (lang, wanted) = (tag(lang), tag(wanted));
    if lang.is_empty() || wanted.is_empty() {
        return None;
    }
    if lang == wanted {
        return Some(0);
    }
    (lang.split('-').next() == wanted.split('-').next()).then_some(1)
}

/// The languages of an `Index`, the most wanted first.
pub fn languages(list: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for language in list.split(',').map(|l| l.trim().to_lowercase()).filter(|l| !l.is_empty()) {
        if !out.contains(&language) {
            out.push(language);
        }
    }
    out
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
        let is = |lang: &str, wanted: &str| closeness(lang, wanted).is_some();
        for lang in ["eng", "en", "EN", "English", "en-US", "en_GB", "English (SDH)"] {
            assert_eq!(closeness(lang, "en"), Some(0), "{lang}");
        }
        for lang in ["", "spa", "ger", "enm", "french"] {
            assert!(!is(lang, "en"), "{lang}");
        }
        for lang in ["rum", "ron", "ro", "ro-RO", "Romanian"] {
            assert_eq!(closeness(lang, "ro"), Some(0), "{lang}");
        }
        assert!(is("cze", "cs") && is("gre", "el") && is("scc", "sr") && is("per", "fa"));
        assert!(!is("eng", "") && !is("rus", "ro"));
        // A language that is not in the list still matches its code.
        assert!(is("tlh", "tlh"));
    }

    #[test]
    fn a_kind_of_a_language_comes_before_its_others() {
        assert_eq!((closeness("pob", "pt-br"), closeness("por", "pt-br")), (Some(0), Some(1)));
        assert_eq!((closeness("pob", "pt"), closeness("pt-PT", "pt")), (Some(1), Some(0)));
        assert_eq!((closeness("zh-TW", "zh-hant"), closeness("Chinese (Simplified)", "zh-hant")), (Some(0), Some(1)));
    }

    #[test]
    fn several_languages_are_a_list() {
        assert_eq!(languages(" ro, EN,,ro"), ["ro", "en"]);
        assert!(languages(" ").is_empty());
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
