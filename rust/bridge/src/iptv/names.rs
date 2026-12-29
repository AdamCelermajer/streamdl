//! Names as IPTV providers write them ("4K-EN - Dune: Part Two (2024)", "VOD - ACTION [FR]", "|EU| FRANCE SPORTS"):
//! what stands in front, the title, the language, and whether it is a film that is known by its title and year.

use std::collections::{HashMap, HashSet};
use std::sync::LazyLock;

use icu_normalizer::DecomposingNormalizerBorrowed;
use icu_properties::props::GeneralCategory as Gc;
use icu_properties::CodePointMapData;

use super::Kind;

fn category(c: char) -> Gc {
    CodePointMapData::<Gc>::new().get(c)
}

pub(super) fn is_letter(c: char) -> bool {
    if c.is_ascii() {
        return c.is_ascii_alphabetic();
    }
    matches!(category(c), Gc::UppercaseLetter | Gc::LowercaseLetter | Gc::TitlecaseLetter | Gc::ModifierLetter | Gc::OtherLetter)
}

fn is_number(c: char) -> bool {
    if c.is_ascii() {
        return c.is_ascii_digit();
    }
    matches!(category(c), Gc::DecimalNumber | Gc::LetterNumber | Gc::OtherNumber)
}

/// A letter or a digit of any script.
pub(super) fn is_word(c: char) -> bool {
    is_letter(c) || if c.is_ascii() { c.is_ascii_digit() } else { category(c) == Gc::DecimalNumber }
}

fn is_mark(c: char) -> bool {
    !c.is_ascii() && matches!(category(c), Gc::NonspacingMark | Gc::SpacingMark | Gc::EnclosingMark)
}

fn is_upper(c: char) -> bool {
    if c.is_ascii() {
        return c.is_ascii_uppercase();
    }
    category(c) == Gc::UppercaseLetter
}

/// "é" as "e" and its accent.
pub(super) fn decomposed(text: &str) -> String {
    DecomposingNormalizerBorrowed::new_nfd().normalize(text).into_owned()
}

/// In small letters and without accents: as names are stored and searched.
pub(super) fn plain(text: &str) -> String {
    let low = text.to_lowercase();
    if low.is_ascii() {
        return low;
    }
    decomposed(&low).chars().filter(|&c| !is_mark(c)).collect()
}

pub(super) fn is_non_spacing(c: char) -> bool {
    !c.is_ascii() && category(c) == Gc::NonspacingMark
}

// ---- titles ---------------------------------------------------------------------------------

/// "FR - Heart of the Beast (2026)": what stands in front, and the rest.
fn tagged(name: &str) -> Option<(&str, &str)> {
    let text = name.trim_ascii_start();
    let end = text.find(|c: char| !c.is_ascii_uppercase() && !c.is_ascii_digit())?;
    let rest = text[end..].trim_ascii_start().strip_prefix(['-', '|', ':'])?;
    let title = rest.trim_ascii_start();
    ((2..=4).contains(&end) && title.len() < rest.len() && !title.is_empty()).then(|| (&text[..end], title.trim_ascii_end()))
}

pub(super) fn tag(name: &str) -> &str {
    tagged(name).map_or("", |(tag, _)| tag)
}

pub(super) fn title(name: &str) -> &str {
    tagged(name).map_or(name.trim_ascii(), |(_, title)| title)
}

// ---- categories -----------------------------------------------------------------------------

/// Codes of languages in the names of categories: "VOD - ACTION [FR]".
const LANGUAGES: [(&str, &str); 25] = [
    ("FR", "French"), ("EN", "English"), ("ES", "Spanish"), ("DE", "German"), ("IT", "Italian"), ("NL", "Dutch"), ("PT", "Portuguese"),
    ("PL", "Polish"), ("GR", "Greek"), ("AR", "Arabic"), ("TR", "Turkish"), ("RU", "Russian"), ("AL", "Albanian"), ("RO", "Romanian"),
    ("BG", "Bulgarian"), ("HU", "Hungarian"), ("DK", "Danish"), ("NO", "Norwegian"), ("FI", "Finnish"), ("IS", "Icelandic"),
    ("IR", "Persian"), ("AF", "African"), ("EXYU", "Ex-Yugoslavia"), ("QC", "Québécois"), ("SO", "Somali"),
];

/// The language of a code ("EN"), or "" when it is none.
pub(super) fn language(code: &str) -> &'static str {
    match code {
        "MU" => "Scandinavian",
        _ => LANGUAGES.iter().find(|(of, _)| *of == code).map_or("", |(_, name)| name),
    }
}

/// "|EU| FRANCE SPORTS": the region in front, and the rest.
fn region(category: &str) -> Option<(&str, &str)> {
    let (inside, rest) = category.trim_ascii_start().strip_prefix('|')?.split_once('|')?;
    let code = inside.trim_ascii();
    (inside.chars().count() >= 2 && code.chars().count() <= 6).then_some((code, rest))
}

/// "VOD - ACTION [FR]": "FR".
fn language_code(category: &str) -> Option<&str> {
    let rest = category.trim_ascii_end().strip_suffix(']')?;
    let inside = &rest[rest.rfind(']').map_or(0, |at| at + 1)..];
    inside.match_indices('[').map(|(at, _)| &inside[at + 1..]).find(|code| (2..=10).contains(&code.chars().count()))
}

/// The region (channels) or the language (films, series) code of a category, or "" when it has none.
pub(super) fn code(kind: Kind, category: &str) -> String {
    if kind == Kind::Live {
        return region(category).map_or(String::new(), |(code, _)| code.to_uppercase());
    }
    if let Some(code) = language_code(category) {
        let code = code.trim_ascii().to_uppercase();
        return if code == "ALB" { "AL".to_owned() } else { code };
    }
    if category.chars().any(|c| ('\u{600}'..='\u{6FF}').contains(&c)) { "AR".to_owned() } else { String::new() }
}

/// The category without the provider's bookkeeping: "VOD - ACTION [EN]" is "ACTION [EN]".
pub(super) fn clean(kind: Kind, category: &str) -> &str {
    let name = category.trim_ascii();
    let rest = if kind == Kind::Live {
        region(name).map_or(name, |(_, rest)| rest.trim_ascii())
    } else {
        ["VOD", "SRS"].iter().find_map(|of| name.strip_prefix(of)?.trim_ascii_start().strip_prefix('-')).map_or(name, str::trim_ascii_start)
    };
    if rest.is_empty() { category } else { rest }
}

/// A category for adults only.
pub(super) fn adult(category: &str) -> bool {
    let low = category.to_ascii_lowercase();
    let of_age = |(at, _): (usize, &str)| low[..at].trim_ascii_end().ends_with('+') || low[at + 2..].trim_ascii_start().starts_with('+');
    ["adult", "xxx", "porn"].iter().any(|word| low.contains(word)) || low.match_indices("18").any(of_age)
}

// ---- is it this film? -----------------------------------------------------------------------

/// How sure it is that a name is the film or series that is looked for.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum Match {
    No,
    /// The title, without a year.
    NoYear,
    /// The title, and the year beside the one asked for.
    Near,
    Yes,
}

/// What is looked for. `year`, `tmdb` (the id at The Movie Database): 0 when not known.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct Wanted {
    pub title: String,
    pub year: i32,
    pub tmdb: i64,
}

/// What may stand beside a title: the picture and the file, the cut, the language.
static BESIDE: LazyLock<HashSet<&str>> = LazyLock::new(|| {
    "4k 8k uhd fhd qhd hd sd hq lq hdr hdr10 hdr10plus dv dovi dolby vision atmos 2160p 1440p 1080p 720p 576p 480p 1080i 2160 1080 720 60fps 50fps 3d \
     hevc x264 x265 h264 h265 h 264 265 av1 10bit 8bit aac ac3 eac3 dts dd5 ddp5 5 1 7 bluray blu ray bdrip brrip web webdl webrip dl rip hdtv dvdrip dvd remux \
     cam hdcam ts hdts telesync vod mkv mp4 \
     imax extended uncut unrated remastered remaster restored theatrical directors director s cut edition version final special anniversary \
     multi multisub multisubs multilang dual audio sub subs subbed subtitle subtitles subtitled dub dubbed original vo vf vff vfq vostfr vost truefrench \
     en eng english fr fre french de ger german it ita italian es esp spa spanish lat latino pt por portuguese br nl dutch pl polish tr turkish ar ara arabic \
     he heb hebrew il ru rus russian gr greek ro romanian hu hungarian cz czech se swedish no norwegian dk danish fi finnish is in hindi hin us uk usa ca au qc exyu al bg"
        .split_whitespace()
        .collect()
});

static NUMBERS: LazyLock<HashMap<&str, &str>> = LazyLock::new(|| {
    [
        ("two", "2"), ("ii", "2"), ("three", "3"), ("iii", "3"), ("four", "4"), ("iv", "4"), ("five", "5"), ("six", "6"), ("vi", "6"), ("seven", "7"),
        ("vii", "7"), ("eight", "8"), ("viii", "8"), ("nine", "9"), ("ix", "9"), ("ten", "10"),
    ]
    .into()
});

/// The words of a name, as they are compared: "Schindler’s List II" is "schindlers", "list", "2".
pub(super) fn words(text: &str) -> Vec<String> {
    let text: String = plain(text).chars().filter(|c| !matches!(c, '\'' | '’' | '‘' | '`' | '´')).collect();
    let text = text.replace('&', " and ");
    let words = text.split(|c| !is_letter(c) && !is_number(c)).filter(|w| !w.is_empty());
    words.map(|w| NUMBERS.get(w).copied().unwrap_or(w).to_owned()).collect()
}

/// The length of "|EN| ", "[4K] ", "EN - ", "4K-EN: " or "NF | " in front of a title, 0 without one.
fn front(name: &str) -> usize {
    let of_tag = |c: char| is_upper(c) || c.is_ascii_digit() || c == '+';
    let rest = name.trim_ascii_start();
    let end = if let Some(inside) = rest.strip_prefix(['|', '[', '(']) {
        let Some((text, after)) = inside.split_once(['|', ']', ')']) else { return 0 };
        let core = text.trim_ascii();
        if !core.chars().all(|c| of_tag(c) || matches!(c, ' ' | '.' | '/' | '-')) || text.chars().count() < 2 || core.chars().count() > 12 {
            return 0;
        }
        let after = after.trim_ascii_start();
        after.strip_prefix(['-', ':', '|']).unwrap_or(after)
    } else {
        let word = |text: &str| Some(text.find(|c| !of_tag(c)).unwrap_or(text.len())).filter(|&end| (2..=6).contains(&text[..end].chars().count()));
        // " - ", " | ", ": " and "| ", with something behind.
        let sign = |text: &str| {
            let sign = text.trim_ascii_start();
            let apart = sign.len() < text.len();
            let after = sign.strip_prefix(['|', ':']).or_else(|| sign.strip_prefix(['-', '–']).filter(|_| apart))?;
            after.starts_with(|c: char| c.is_ascii_whitespace()).then_some(after.len())
        };
        let Some(one) = word(rest) else { return 0 };
        let rest = &rest[one..];
        let two = rest.strip_prefix(['-', '/', ' ']).and_then(|more| Some(&more[word(more)?..]));
        let Some(left) = two.and_then(sign).or_else(|| sign(rest)) else { return 0 };
        &name[name.len() - left..]
    };
    name.len() - end.trim_ascii_start().len()
}

/// Whether the provider's `name` is what is `wanted`. Everything beside the title has to be a year, a language or a word
/// about the file: "Alien Romulus" is not "Alien". `year`: what the provider's list says beside the name, or 0.
pub(super) fn matches(name: &str, year: i32, wanted: &Wanted) -> Match {
    let want = words(&wanted.title).concat();
    if want.is_empty() {
        return Match::No;
    }
    let (mut name, mut best) = (name, Match::No);
    // With what looks like a tag first: "IT: Chapter Two" is a title.
    for _ in 0..4 {
        best = best.max(behind(&words(name), &want, year, wanted.year));
        let tag = front(name);
        if best == Match::Yes || tag == 0 || tag >= name.len() {
            break;
        }
        name = &name[tag..];
    }
    best
}

/// The title is compared without its spaces: "Spider-Man" and "Spiderman" are the same.
fn behind(words: &[String], want: &str, listed: i32, wanted: i32) -> Match {
    let (mut left, mut words) = (want, words.iter());
    while !left.is_empty() {
        let Some(rest) = words.next().and_then(|word| left.strip_prefix(word.as_str())) else { return Match::No };
        left = rest;
    }
    let mut year = 0;
    for word in words {
        if word.len() == 4 && self::year(word) != 0 {
            year = self::year(word);
        } else if !BESIDE.contains(word.as_str()) {
            return Match::No;
        }
    }
    let year = if year == 0 { listed } else { year };
    match (year - wanted).abs() {
        _ if year == 0 || wanted == 0 => Match::NoYear,
        0 => Match::Yes,
        // Films come out a year later in some countries.
        1 => Match::Near,
        _ => Match::No,
    }
}

/// What the database looks for before the names are compared: at least every name that matches. As names are stored
/// (`plain`), with "%" for what can be written in more than one way.
pub(super) fn like(title: &str) -> String {
    let text = plain(title);
    let is_figure = |w: &str| NUMBERS.contains_key(w) || NUMBERS.values().any(|n| *n == w);
    let words = text.split(|c| !is_letter(c) && !is_number(c)).filter(|w| !w.is_empty() && *w != "and" && !is_figure(w));
    let out = words.fold("%".to_owned(), |out, word| out + word + "%");
    // "Nine" is only a number: then as it is written.
    if out.len() > 1 { out } else { format!("%{}%", text.trim_ascii().replace(['%', '_'], "")) }
}

/// The first year in "2008–2013" or "2024-03-01", or 0.
pub(super) fn year(text: &str) -> i32 {
    let bytes = text.as_bytes();
    let four = bytes.windows(4).find(|w| (w.starts_with(b"19") || w.starts_with(b"20")) && w.iter().all(u8::is_ascii_digit));
    four.map_or(0, |w| w.iter().fold(0, |n, d| n * 10 + i32::from(d - b'0')))
}
