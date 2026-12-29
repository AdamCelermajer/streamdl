//! Where a category of channels belongs. Providers write the country into its name, each in a way of its own:
//! "EU | FR | NEWS", "AM | MEXICO PRIME PPV", "|EU| FRANCE SPORTS", "UK: MOVIES". And the names of the channels
//! themselves: "FR - 6TER FHD" and "FR: 6ter HEVC" are the same one.

use std::cmp::Ordering;
use std::collections::{HashMap, HashSet};
use std::sync::LazyLock;

use super::names::{decomposed, is_letter, is_non_spacing, is_word};

pub(super) const VIP: &str = "VIP";
pub(super) const OTHER: &str = "Other";
const GENERAL: &str = "General";

/// Of a category: its country (or the region, where no country is named), and what is left of the name.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct Place {
    pub land: String,
    pub group: String,
}

const AREAS: [(&str, &str); 15] = [
    ("EU", "Europe"), ("EUROPE", "Europe"), ("AM", "Americas"), ("AMERICA", "Americas"), ("AS", "Asia"), ("AF", "Africa"), ("AR", "Arabic"), ("ARAB", "Arabic"),
    ("NA", "North America"), ("SA", "Latin America"), ("LA", "Latin America"), ("LATAM", "Latin America"), ("BLN", "Balkans"), ("OC", "Oceania"), ("VIP", VIP),
];

/// Names that are spelled another way, languages that stand for a country, and what is no country by itself.
const ALSO: &[(&str, &str)] = &[
    ("United Kingdom", "UK ENGLAND BRITAIN GREATBRITAIN SCOTLAND"), ("United States", "USA US AMERICAN UNITEDSTATESOFAMERICA"), ("Switzerland", "SWISS SUISSE"),
    ("Germany", "GERMAN DEUTSCHLAND"), ("France", "FRENCH"), ("Spain", "SPANISH ESPANA"), ("Italy", "ITALIAN ITALIA"), ("Portugal", "PORTUGUESE"),
    ("Netherlands", "DUTCH HOLLAND NEDERLAND"), ("Belgium", "BELGIQUE BELGIE"), ("Greece", "GREEK"), ("Poland", "POLISH POLSKA"), ("Sweden", "SWEDISH SVERIGE"),
    ("Norway", "NORWEGIAN NORGE"), ("Denmark", "DANISH DANMARK"), ("Finland", "FINNISH SUOMI"), ("Turkey", "TURKISH TURKEY TURKIYE TR"), ("Israel", "HEBREW ISRAELI IL"),
    ("Russia", "RUSSIAN RUSSIA"), ("Ukraine", "UKRAIN UKRAINIAN"), ("Romania", "ROMANIAN"), ("Hungary", "HUNGARIAN HUNGARIA MAGYAR"),
    ("Czech Republic", "CZECH CZECHIA CZECHREPUBLIC CZ"), ("Albania", "ALBANIAN ALB SHQIP"), ("Bulgaria", "BULGARIAN"), ("Ex-Yugoslavia", "EXYU EXYUGOSLAVIA YUGOSLAVIA"),
    ("Bosnia", "BOSNA BOSNIA BOSNIAHERZEGOVINA BA"), ("Croatia", "CROATIAN HRVATSKA"), ("Serbia", "SERBIAN SRBIJA"), ("North Macedonia", "MACEDONIA MAKEDONIJA NORTHMACEDONIA MK"),
    ("Slovenia", "SLOVENIJA"), ("Montenegro", "CRNAGORA"), ("Brazil", "BRASIL BRAZILIAN"), ("Mexico", "MEXICAN"), ("El Salvador", "SALVADOR"),
    ("Latin America", "LATINO LATIN LATAM LATINAMERICA"), ("Caribbean", "CARIBBIEAN CARIBBEAN CARRIBEAN"), ("Canada", "CANADIAN"), ("Quebec", "QUEBEC"), ("Syria", "SYRYA SYRIA"),
    ("Palestine", "PALESTINE PS"), ("United Arab Emirates", "UAE EMIRATES"), ("Saudi Arabia", "SAUDI KSA"), ("Ivory Coast", "COTEDIVOIRE IVORYCOAST CI"), ("Congo", "CONGO"),
    ("Kazakhstan", "KAZAHKSTAN"), ("Kurdistan", "KURDISTAN KURDISH KURD"), ("Iran", "IRANIAN PERSIAN FARSI"), ("Afghanistan", "AFGHAN"), ("India", "INDIAN HINDI"),
    ("Pakistan", "PAKISTANI"), ("Bangladesh", "BANGLADESHI"), ("Philippines", "FILIPINO PILIPINAS"), ("Vietnam", "VIETNAMESE VIETNAM VN"), ("Thailand", "THAI"),
    ("South Korea", "KOREA KOREAN SOUTHKOREA KR"), ("Hong Kong", "HONGKONG HK"), ("China", "CHINESE"), ("Japan", "JAPANESE"), ("Indonesia", "INDONESIAN"), ("Malaysia", "MALAY"),
    ("Somalia", "SOMALI"), ("Armenia", "ARMENIAN"), ("Azerbaijan", "AZERI"), ("Georgia", "GEORGIAN"), ("Arabic", "ARABIC ARAB"), ("Africa", "AFRICA AFRICAN"), ("Asia", "ASIA ASIAN"),
    ("Europe", "EUROPE"), ("Scandinavia", "SCANDINAVIA NORDIC"), ("Balkans", "BALKAN BALKANS"),
];

/// Names of services that are of one country.
const BRANDS: [(&str, &str); 2] = [("KAYO", "Australia"), ("STAN", "Australia")];

/// Stay in capitals.
const CAPITALS: &str = "PPV DAZN BBC TNT HBO UEFA UFC MMA NBA NHL NFL MLB MLS NCAAF NCAAB WNBA AHL ABC CBS NBC PBS ESPN MY TV UHD FHD HD SD VIP TDT FEF SPFL PDC PSF LBA DYN MBC OSN \
    ART TOD STC MYHD SA UAE TSN CBC DSTV VGTV MTV RTL RAI UK USA EU LFP IPTV AFC NPO ORF ZDF ARD SVT AMC MILB BTN";
const SMALL: [&str; 11] = ["und", "e", "et", "de", "y", "i", "of", "in", "and", "the", "to"];

struct Atlas {
    /// "FR", "FRA" → "France".
    codes: HashMap<&'static str, &'static str>,
    /// "FRANCE", "FRENCH" → "France".
    names: HashMap<String, &'static str>,
    capitals: HashSet<&'static str>,
}

static ATLAS: LazyLock<Atlas> = LazyLock::new(|| {
    let (mut codes, mut names) = (HashMap::new(), HashMap::new());
    // "FR FRA France", as the ISO names them.
    for line in include_str!("countries.txt").lines() {
        let mut parts = line.splitn(3, ' ');
        let (Some(two), Some(three), Some(name)) = (parts.next(), parts.next(), parts.next()) else { continue };
        codes.extend([(two, name), (three, name)]);
        names.insert(key(name), name);
    }
    for &(name, others) in ALSO {
        names.insert(key(name), name);
        for other in others.split(' ') {
            names.insert(key(other), name);
            if other.len() < 4 {
                codes.insert(other, name);
            }
        }
    }
    for name in codes.values_mut() {
        *name = names.get(&key(name)).copied().unwrap_or(name);
    }
    Atlas { codes, names, capitals: CAPITALS.split_whitespace().collect() }
});

fn area(code: &str) -> Option<&'static str> {
    AREAS.iter().find(|(of, _)| *of == code).map(|(_, name)| *name)
}

/// Letters only: "Côte d'Ivoire" is "COTEDIVOIRE".
fn key(text: &str) -> String {
    let letters: String = if text.is_ascii() { text.to_owned() } else { decomposed(text) }.chars().filter(|&c| is_letter(c)).collect();
    letters.to_uppercase()
}

fn is_bar(c: char) -> bool {
    matches!(c, '|' | '\u{2502}' | '\u{2503}' | '\u{258E}' | '\u{258F}' | '\u{2759}' | '\u{275A}')
}

/// "UK: MOVIES", "FR - SPORTS": the code, and the rest.
fn lead(part: &str) -> Option<(&str, &str)> {
    let end = part.find(|c| !is_letter(c))?;
    let (code, rest) = part.split_at(end);
    let sign = rest.trim_ascii_start();
    let after = sign.strip_prefix(':').or_else(|| sign.strip_prefix('-').filter(|_| sign.len() < rest.len()))?.trim_ascii();
    ((2..=4).contains(&code.chars().count()) && !after.is_empty() && (ATLAS.codes.contains_key(code) || area(code).is_some())).then_some((code, after))
}

pub(super) fn of(category: &str) -> Place {
    let category = category.replace('\u{a0}', " ");
    let mut parts: Vec<&str> = category.split(is_bar).map(str::trim_ascii).filter(|p| !p.is_empty()).collect();
    if let [one] = parts[..] {
        if let Some((code, rest)) = lead(one) {
            parts = vec![code, rest];
        }
    }
    let Some(first) = parts.first() else { return Place { land: OTHER.to_owned(), group: GENERAL.to_owned() } };
    let area = if parts.len() > 1 { area(&first.to_uppercase()) } else { None };
    if area == Some(VIP) {
        return place(VIP, "", &parts[1..]);
    }
    let parts = if area.is_some() { &parts[1..] } else { &parts[..] };
    let (part, after) = (parts[0], &parts[1..]);
    let whole = key(part);
    // (A code alone could be any word: "IT", "NO", "ART".)
    let land = ATLAS.names.get(&whole).or_else(|| ATLAS.codes.get(part.to_uppercase().as_str()).filter(|_| !after.is_empty()));
    if let Some(land) = land {
        return place(land, "", after);
    }
    // "MEXICO PRIME PPV": the longest beginning that is a country.
    let words: Vec<&str> = part.split_ascii_whitespace().collect();
    for n in (1..=words.len().saturating_sub(1).min(4)).rev() {
        let start = key(&words[..n].concat());
        if start.chars().count() > 3 || start == "UK" || start == "USA" {
            if let Some(land) = ATLAS.names.get(&start) {
                return place(land, &words[n..].join(" "), after);
            }
        }
    }
    let brand = key(words[0]);
    if let Some((_, land)) = BRANDS.iter().find(|(name, _)| *name == brand) {
        return place(land, "", parts);
    }
    match area {
        Some(_) if !after.is_empty() && whole.chars().count() == part.chars().count() => place(&cased(part), "", after),
        Some(area) => place(area, "", parts),
        None => Place { land: OTHER.to_owned(), group: cased(&parts.join(" ")) },
    }
}

/// The group is what is left of the name. "SWEDEN 8K" of Sweden is "8K".
fn place(land: &str, first: &str, rest: &[&str]) -> Place {
    let left: Vec<&str> = std::iter::once(first).chain(rest.iter().copied()).flat_map(str::split_ascii_whitespace).collect();
    let own = key(land);
    let again = (1..=left.len().min(3)).rev().find(|&n| key(&left[..n].concat()) == own);
    // (Only without the name in it do the words stand as they were written.)
    let group = match again {
        Some(n) => left[n..].join(" "),
        None => std::iter::once(first).chain(rest.iter().copied()).filter(|p| !p.is_empty()).collect::<Vec<_>>().join(" "),
    };
    Place { land: land.to_owned(), group: if group.is_empty() { GENERAL.to_owned() } else { cased(&group) } }
}

/// "CANAL+ SPORTS" reads "Canal+ Sports"; short names stay ("DAZN PPV"), and so does what is not all in capitals.
fn cased(text: &str) -> String {
    if text != text.to_uppercase() {
        return text.to_owned();
    }
    let mut out = String::with_capacity(text.len());
    for word in text.split_ascii_whitespace() {
        let (low, bare) = (word.to_lowercase(), word.chars().filter(|&c| is_word(c)).collect::<String>());
        let stays = ATLAS.capitals.contains(bare.as_str()) || word.contains(|c: char| c.is_ascii_digit()) || bare.chars().all(|c| c.is_ascii_uppercase() && !"AEIOUY".contains(c));
        if !out.is_empty() {
            out.push(' ');
        }
        if bare == "BEIN" {
            out.push_str("beIN");
        } else if stays {
            out.push_str(word);
        } else if !out.is_empty() && SMALL.contains(&low.as_str()) {
            out.push_str(&low);
        } else {
            let mut chars = word.chars();
            out.extend(chars.next());
            out.push_str(&chars.as_str().to_lowercase());
        }
    }
    out
}

/// The countries by name, behind what is of no country.
pub(super) fn by_name(a: &str, b: &str) -> Ordering {
    let place = |land: &str| if land == VIP { 0 } else if land == OTHER { 2 } else { 1 };
    place(a).cmp(&place(b)).then_with(|| a.to_lowercase().cmp(&b.to_lowercase()))
}

// ---- channels -------------------------------------------------------------------------------

/// The name of a channel without the country in front of it: "FR - 6TER HD", "FR: 6TER HD" and "|FR| 6TER HD" are "6TER HD".
pub(super) fn title(name: &str) -> String {
    let name = with_hevc(name);
    let from = name.find(is_word).unwrap_or(name.len());
    let text = &name[from..];
    let end = text.find(|c| !is_letter(c)).unwrap_or(text.len());
    let (tag, rest) = text.split_at(end);
    let sign = rest.trim_start_matches(' ');
    let whole = || name.trim_ascii().to_owned();
    let Some(mark) = sign.chars().next().filter(|_| (2..=4).contains(&tag.chars().count())) else { return whole() };
    let divides = matches!(mark, ':' | '|' | '\u{2500}'..='\u{259F}') || (mark == '-' && sign.len() < rest.len());
    if !divides || !(ATLAS.codes.contains_key(tag) || area(tag).is_some()) {
        return whole();
    }
    match sign.trim_start_matches([mark, ' ']) {
        "" => whole(),
        title => title.trim_ascii().to_owned(),
    }
}

/// "H.265" is one word for the picture.
fn with_hevc(name: &str) -> String {
    let mut out = name.to_owned();
    let mut from = 0;
    while let Some(at) = out[from..].to_ascii_lowercase().find("h.265").map(|at| at + from) {
        let edge = |c: Option<char>| !c.is_some_and(|c| c.is_ascii_alphanumeric() || c == '_');
        if edge(out[..at].chars().next_back()) && edge(out[at + 5..].chars().next()) {
            out.replace_range(at..at + 5, "HEVC");
        }
        from = at + 4;
    }
    out
}

/// What a channel is sorted by: its title without accents, and with 2 before 10.
fn sort_key(name: &str) -> String {
    let low = title(name).to_lowercase();
    let low = if low.is_ascii() { low } else { decomposed(&low) };
    let mut rest = low.trim_start_matches(|c| !is_word(c));
    let mut out = String::with_capacity(rest.len() + 16);
    while let Some(c) = rest.chars().next() {
        if c.is_ascii_digit() {
            let end = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
            out.extend(std::iter::repeat_n('0', 8usize.saturating_sub(end)));
            out.push_str(&rest[..end]);
            rest = &rest[end..];
        } else {
            if !is_non_spacing(c) {
                out.push(c);
            }
            rest = &rest[c.len_utf8()..];
        }
    }
    out
}

/// What the last words of a name can say of its picture, the best first. A name that says nothing is as "HD".
const PICTURES: [&[&str]; 5] = [
    &["4k", "uhd", "8k", "3840p", "2160p"], &["fhd", "1080p"], &["hd", "720p", "50fps", "60fps", "raw"], &["hevc", "h265", "x265"], &["sd", "lq", "480p", "576p"],
];
const PLAIN: usize = 2;

/// The length of the title without the words for the picture at its end, and the signs behind them.
fn bare(title: &str) -> usize {
    let mut end = title.len();
    loop {
        let text = title[..end].trim_end_matches(|c| !is_word(c) && c != '+' && c != ')');
        let from = text.trim_end_matches(is_word).len();
        let word = text[from..].to_lowercase();
        // (Something has to be left: a channel can be called "4K".)
        if !PICTURES.iter().any(|some| some.contains(&word.as_str())) || text[..from].trim_ascii().is_empty() {
            return text.len();
        }
        end = from;
    }
}

/// "6TER FHD", "6TER HEVC" and "6TER SD" are the same channel: this is the same of all of them, and what they are sorted by.
pub(super) fn channel(name: &str) -> String {
    let title = title(name);
    sort_key(&title[..bare(&title)])
}

/// How good the picture is by the name: less is better.
pub(super) fn picture(name: &str) -> usize {
    let title = title(name);
    let rest = title[bare(&title)..].to_lowercase();
    let says = rest.split(|c: char| !c.is_ascii_alphanumeric()).filter_map(|word| PICTURES.iter().position(|some| some.contains(&word)));
    says.max().unwrap_or(PLAIN)
}

/// What the name says of its picture: "FHD".
pub(super) fn picture_words(name: &str) -> String {
    let title = title(name);
    let words = title[bare(&title)..].split(|c: char| !super::names::is_letter(c) && !c.is_numeric()).filter(|w| !w.is_empty());
    words.collect::<Vec<_>>().join(" ")
}
