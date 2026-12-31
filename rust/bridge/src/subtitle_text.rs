//! Subtitle files as every player can show them: out of their archive, and in UTF-8. Many are older than that and written in the
//! encoding of their language; a player that takes those for UTF-8 shows holes in the place of letters.

use std::borrow::Cow;
use std::io::Read;
use std::time::Duration;

use chardetng::{EncodingDetector, Iso2022JpDetection, Utf8Detection};
use encoding_rs::*;

use crate::offline::subs;

const FILE_TIMEOUT: Duration = Duration::from_secs(20);
/// A server that has too much to do is asked once more after this.
const AGAIN_AFTER: Duration = Duration::from_secs(2);
/// A subtitle file is some 100 KB.
const MAX_BYTES: usize = 10 * 1024 * 1024;

/// Why a file was not to be had.
#[derive(Debug, PartialEq)]
pub enum Missing {
    /// The server is not there, or says nothing: its other files are not to be had, either.
    Server,
    File,
}

/// The file behind a link (which is never logged: it can carry a token).
pub async fn fetch(http: &reqwest::Client, url: &str, lang: &str) -> Result<String, Missing> {
    let bytes = match load(http, url).await {
        Err(None) => {
            tokio::time::sleep(AGAIN_AFTER).await;
            load(http, url).await.map_err(|why| why.unwrap_or(Missing::File))?
        }
        Err(Some(why)) => return Err(why),
        Ok(bytes) => bytes,
    };
    let lang = lang.to_owned();
    tokio::task::spawn_blocking(move || read(&bytes, &lang)).await.ok().flatten().ok_or(Missing::File)
}

/// Err(None): not now.
async fn load(http: &reqwest::Client, url: &str) -> Result<Vec<u8>, Option<Missing>> {
    let broken = |e: reqwest::Error| Some(if e.is_timeout() || e.is_connect() { Missing::Server } else { Missing::File });
    let mut resp = http.get(url).timeout(FILE_TIMEOUT).send().await.map_err(broken)?;
    if matches!(resp.status().as_u16(), 429 | 502 | 503) {
        return Err(None);
    }
    if !resp.status().is_success() {
        return Err(Some(Missing::File));
    }
    let mut bytes = Vec::new();
    while let Some(piece) = resp.chunk().await.map_err(broken)? {
        if bytes.len() + piece.len() > MAX_BYTES {
            return Err(Some(Missing::File));
        }
        bytes.extend_from_slice(&piece);
    }
    Ok(bytes)
}

/// The text of a file in `lang` (an addon's word for it: "ron", "Romanian"). None: there is none in it.
pub fn read(bytes: &[u8], lang: &str) -> Option<String> {
    let bytes = unpacked(bytes)?;
    let text = decoded(&bytes, lang);
    (!text.trim().is_empty()).then_some(text)
}

fn unpacked(bytes: &[u8]) -> Option<Cow<'_, [u8]>> {
    if bytes.starts_with(&[0x1f, 0x8b]) {
        return Some(Cow::Owned(all_of(flate2::read::MultiGzDecoder::new(bytes))?));
    }
    if bytes.starts_with(b"PK\x03\x04") {
        return Some(Cow::Owned(from_zip(bytes)?));
    }
    Some(Cow::Borrowed(bytes))
}

fn all_of(packed: impl Read) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    packed.take(MAX_BYTES as u64 + 1).read_to_end(&mut out).ok()?;
    (out.len() <= MAX_BYTES).then_some(out)
}

/// The first subtitle file in a zip archive.
fn from_zip(zip: &[u8]) -> Option<Vec<u8>> {
    let short = |at: usize| Some(u16::from_le_bytes(zip.get(at..at + 2)?.try_into().ok()?) as usize);
    let long = |at: usize| Some(u32::from_le_bytes(zip.get(at..at + 4)?.try_into().ok()?) as usize);
    // Its list of files is at the end, and before that end at most a remark of 64 KB.
    let from = zip.len().saturating_sub(22 + 0xffff);
    let end = from + zip[from..].windows(4).rposition(|w| w == b"PK\x05\x06")?;
    let mut at = long(end + 16)?;
    for _ in 0..short(end + 10)? {
        if zip.get(at..at + 4)? != b"PK\x01\x02" {
            return None;
        }
        let (method, size, name) = (short(at + 10)?, long(at + 20)?, short(at + 28)?);
        let file = String::from_utf8_lossy(zip.get(at + 46..at + 46 + name)?).to_lowercase();
        if [".srt", ".vtt", ".ass", ".ssa"].iter().any(|end| file.ends_with(end)) && !file.starts_with("__macosx") {
            let head = long(at + 42)?;
            let data = head + 30 + short(head + 26)? + short(head + 28)?;
            let packed = zip.get(data..data.checked_add(size)?)?;
            return match method {
                0 => Some(packed.to_vec()),
                8 => all_of(flate2::read::DeflateDecoder::new(packed)),
                _ => None,
            };
        }
        at += 46 + name + short(at + 30)? + short(at + 32)?;
    }
    None
}

fn decoded(bytes: &[u8], lang: &str) -> String {
    if let Some((encoding, mark)) = Encoding::for_bom(bytes) {
        return encoding.decode_without_bom_handling(&bytes[mark..]).0.into_owned();
    }
    if let Some(wide) = wide(bytes) {
        return wide.decode_without_bom_handling(bytes).0.into_owned();
    }
    // UTF-8 with a fault in it is still that.
    let text = String::from_utf8_lossy(bytes);
    let faults = text.matches('\u{fffd}').count();
    if faults == 0 || text.chars().filter(|c| !c.is_ascii()).count() > 3 * faults {
        return text.into_owned();
    }
    encoding_of(bytes, lang).decode_without_bom_handling(bytes).0.into_owned()
}

/// UTF-16 that does not say so: every second byte of its times and line ends is 0.
fn wide(bytes: &[u8]) -> Option<&'static Encoding> {
    let head = &bytes[..bytes.len().min(400)];
    let zeros = |odd: usize| head.iter().skip(odd).step_by(2).filter(|b| **b == 0).count() * 4 > head.len();
    if zeros(1) {
        Some(UTF_16LE)
    } else if zeros(0) {
        Some(UTF_16BE)
    } else {
        None
    }
}

/// The addon says the language, which tells more than the bytes: those of Romanian are good French, too. Where a language has
/// been written in several ways, the bytes decide.
fn encoding_of(bytes: &[u8], lang: &str) -> &'static Encoding {
    match subs::tag(lang).split('-').next().unwrap_or_default() {
        // (Without those of Windows, but with the letters ą ś ź ľ š ť ž where only the other one has them.)
        "pl" | "cs" | "sk" | "sl" | "hr" | "bs" | "ro" | "hu" | "sq" => {
            let windows = bytes.iter().any(|b| (0x80..0xa0).contains(b));
            let iso = bytes.iter().any(|b| matches!(b, 0xa6 | 0xa9 | 0xab | 0xac | 0xae | 0xb1 | 0xb5 | 0xb6 | 0xb9 | 0xbb | 0xbc | 0xbe));
            if windows || !iso { WINDOWS_1250 } else { ISO_8859_2 }
        }
        "el" => WINDOWS_1253,
        "tr" | "az" => WINDOWS_1254,
        "he" => WINDOWS_1255,
        "ar" | "fa" | "ur" => WINDOWS_1256,
        "lt" | "lv" | "et" => WINDOWS_1257,
        "vi" => WINDOWS_1258,
        "th" => WINDOWS_874,
        "en" | "fr" | "de" | "es" | "pt" | "it" | "nl" | "sv" | "da" | "no" | "nn" | "fi" | "is" | "ca" | "gl" | "eu" | "id" | "ms" => WINDOWS_1252,
        _ => {
            let mut detector = EncodingDetector::new(Iso2022JpDetection::Deny);
            detector.feed(bytes, true);
            detector.guess(None, Utf8Detection::Deny)
        }
    }
}

#[cfg(test)]
mod unit {
    use super::*;

    fn srt(text: &str) -> String {
        format!("1\r\n00:00:01,000 --> 00:00:02,000\r\n{text}\r\n")
    }

    #[test]
    fn letters_are_read_in_the_encoding_of_their_language() {
        let is = |text: &str, encoding: &'static Encoding, lang: &str| {
            let text = srt(text);
            let (bytes, _, lost) = encoding.encode(&text);
            assert!(!lost, "{lang}");
            assert_eq!(read(&bytes, lang).as_deref(), Some(text.as_str()), "{lang} {}", encoding.name());
        };
        // (Older than the letters with a comma below: these are the ones with a cedilla.)
        let romanian = "Ştii că n-aş face aşa ceva. Înţelegi? Şi-a pus mâna pe faţă.";
        for lang in ["ron", "rum", "ro", "ro-RO", "Romanian"] {
            is(romanian, WINDOWS_1250, lang);
            is(romanian, ISO_8859_2, lang);
        }
        is("Zażółć gęślą jaźń", WINDOWS_1250, "pol");
        is("Zażółć gęślą jaźń", ISO_8859_2, "pol");
        is("Příliš žluťoučký kůň", WINDOWS_1250, "cze");
        is("Příliš žluťoučký kůň", ISO_8859_2, "ces");
        is("Árvíztűrő tükörfúrógép", WINDOWS_1250, "hun");
        is("Où est-il allé ? Ça, je ne sais pas.", WINDOWS_1252, "fre");
        is("Δεν ξέρω τι λες.", WINDOWS_1253, "ell");
        is("Şimdi değil, ığdır", WINDOWS_1254, "tur");
        is("אני לא יודע", WINDOWS_1255, "heb");
        is("لا أعرف ماذا تقول", WINDOWS_1256, "ara");
        let russian = "Я не знаю, о чём вы говорите. Пойдёмте отсюда, пока не поздно.";
        is(russian, WINDOWS_1251, "rus");
        is(russian, KOI8_R, "rus");
        is("Не знам за какво говориш. Да вървим.", WINDOWS_1251, "bul");
        is("私はあなたが何を言っているのか分かりません。", SHIFT_JIS, "jpn");
        is("我不知道你在说什么。我们走吧，快点。", GBK, "zho");
        is("我不知道你在說什麼。我們走吧，快點。", BIG5, "zht");
    }

    #[test]
    fn unicode_is_read_in_all_its_forms() {
        let text = srt("Știi că n-aș face așa ceva.");
        let is = |bytes: &[u8]| assert_eq!(read(bytes, "ron").as_deref(), Some(text.as_str()));
        is(text.as_bytes());
        is(format!("\u{feff}{text}").as_bytes());
        let wide = |mark: &str, bytes: fn(u16) -> [u8; 2]| format!("{mark}{text}").encode_utf16().flat_map(bytes).collect::<Vec<u8>>();
        is(&wide("\u{feff}", u16::to_le_bytes));
        is(&wide("\u{feff}", u16::to_be_bytes));
        is(&wide("", u16::to_le_bytes));
        is(&wide("", u16::to_be_bytes));
        // One byte that is none of it does not make another encoding of the rest.
        let mut faulty = text.clone().into_bytes();
        faulty.push(0xff);
        assert_eq!(read(&faulty, "ron"), Some(format!("{text}\u{fffd}")));
    }

    #[test]
    fn a_file_comes_out_of_its_archive() {
        use std::io::Write;
        let text = srt("Hello");
        let mut gz = flate2::write::GzEncoder::new(Vec::new(), Default::default());
        gz.write_all(text.as_bytes()).unwrap();
        assert_eq!(read(&gz.finish().unwrap(), "eng").as_deref(), Some(text.as_str()));
        for packs in [false, true] {
            let zip = zip(&[("read me.txt", "no"), ("__MACOSX/._a.srt", "no"), ("A Film.SRT", &text)], packs);
            assert_eq!(read(&zip, "eng").as_deref(), Some(text.as_str()));
            // Cut off, or without one: nothing, and no crash.
            for end in 0..zip.len() {
                read(&zip[..end], "eng");
            }
        }
        assert_eq!(read(&zip(&[("a.nfo", "no")], true), "eng"), None);
        assert_eq!(read(b"", "eng"), None);
        assert_eq!(read(b"\x1f\x8b broken", "eng"), None);
    }

    fn zip(files: &[(&str, &str)], packs: bool) -> Vec<u8> {
        use std::io::Write;
        let (mut out, mut list) = (Vec::new(), Vec::new());
        for (name, text) in files {
            let mut data = text.as_bytes().to_vec();
            if packs {
                let mut packer = flate2::write::DeflateEncoder::new(Vec::new(), Default::default());
                packer.write_all(&data).unwrap();
                data = packer.finish().unwrap();
            }
            let head = out.len() as u32;
            // Version, flags, method, time and date, sum, sizes, lengths of the name and of what comes after it.
            let mut about = vec![20, 0, 0, 0, if packs { 8 } else { 0 }, 0, 0, 0, 0, 0, 0, 0, 0, 0];
            about.extend((data.len() as u32).to_le_bytes());
            about.extend((text.len() as u32).to_le_bytes());
            about.extend((name.len() as u16).to_le_bytes());
            about.extend([0, 0]);
            out.extend(b"PK\x03\x04");
            out.extend(&about);
            out.extend(name.as_bytes());
            out.extend(&data);
            list.extend(b"PK\x01\x02\x14\x00");
            list.extend(&about);
            list.extend([0; 10]);
            list.extend(head.to_le_bytes());
            list.extend(name.as_bytes());
        }
        let at = out.len() as u32;
        out.extend(&list);
        out.extend(b"PK\x05\x06\0\0\0\0");
        out.extend((files.len() as u16).to_le_bytes());
        out.extend((files.len() as u16).to_le_bytes());
        out.extend((list.len() as u32).to_le_bytes());
        out.extend(at.to_le_bytes());
        out.extend([0, 0]);
        out
    }
}
