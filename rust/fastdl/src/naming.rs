//! Working out a safe Windows file name for a download.

use percent_encoding::percent_decode_str;
use reqwest::Url;

/// Longest name we create, in UTF-16 units. Leaves room for " (123)" and ".part.meta.tmp"
/// within Windows' 255-unit limit for a single path component.
const MAX_NAME: usize = 180;
/// The same in bytes, where the system counts those: a name may have 255, and one letter takes up to 4.
/// (Not on Windows: a half-finished file with a long name in another script would lose its name.)
const MAX_BYTES: usize = if cfg!(windows) { usize::MAX } else { 240 };

/// The endings of videos and sound: a finished file has one of these, or `.bin`.
const MEDIA: [&str; 96] = [
    "mkv", "mk3d", "mka", "webm", "weba", "mp4", "m4v", "mp4v", "m4a", "m4b", "m4p", "mov", "qt", "3gp", "3gpp", "3g2", "3gp2", "f4v",
    "f4a", "flv", "avi", "divx", "xvid", "wmv", "wma", "asf", "wtv", "ogg", "ogv", "oga", "ogm", "ogx", "opus", "spx", "mpg", "mpeg",
    "mpe", "mpv", "m1v", "m2v", "m2p", "m4e", "mp1", "mp2", "mp3", "mpa", "mpga", "ts", "m2ts", "m2t", "mts", "tp", "trp",
    "vob", "vro", "evo", "evob", "mod", "tod", "rec", "rm", "rmvb", "rv", "ra", "mxf", "gxf", "dv", "dif", "nut", "nsv", "amv", "y4m",
    "ivf", "obu", "h264", "264", "avc", "h265", "265", "hevc", "vc1", "flac", "wav", "w64", "aif", "aiff", "aac", "ac3", "eac3", "ec3",
    "dts", "ape", "wv", "tta", "caf", "amr",
];

/// `ending`: in lower case, without the dot.
pub fn is_media(ending: &str) -> bool {
    MEDIA.contains(&ending)
}

/// The name a finished file gets: the server or the addon names it, and what looks like a video must
/// not be a program that a click starts. Any ending that is not a video's gets `.bin` behind it.
pub fn finished(name: &str) -> String {
    match name.rsplit_once('.') {
        Some((_, ending)) if ending != "bin" && !is_media(&ending.to_ascii_lowercase()) => format!("{name}.bin"),
        _ => name.to_string(),
    }
}

/// File name from a Content-Disposition header (RFC 6266), if it has one.
/// `filename*` (RFC 5987, percent-encoded with a charset) wins over plain `filename`.
pub fn from_content_disposition(raw: &[u8]) -> Option<String> {
    let header = match std::str::from_utf8(raw) {
        Ok(s) => s.to_string(),
        Err(_) => raw.iter().map(|&b| b as char).collect(), // Latin-1
    };
    let mut plain = None;
    let mut extended = None;
    for (key, value) in params(&header) {
        match key.as_str() {
            "filename*" if extended.is_none() => extended = decode_extended(&value),
            "filename" if plain.is_none() => plain = Some(maybe_percent_decode(&unquote(&value))),
            _ => {}
        }
    }
    let name = extended.filter(|n| !n.trim().is_empty()).or(plain)?;
    let name = last_component(&name).trim().to_string();
    if name.is_empty() {
        None
    } else {
        Some(name)
    }
}

/// File name from the last path segment of a URL, if there is one.
pub fn from_url(url: &Url) -> Option<String> {
    let seg = url.path_segments()?.filter(|s| !s.is_empty()).last()?;
    let decoded = percent_decode_str(seg).decode_utf8_lossy();
    let name = last_component(&decoded).trim().to_string();
    if name.is_empty() {
        None
    } else {
        Some(name)
    }
}

/// Picks the best raw name: Content-Disposition, then the final URL (after redirects),
/// then the original URL. A name with an extension beats one without.
pub fn choose(content_disposition: Option<String>, final_url: &Url, original: &Url) -> String {
    if let Some(n) = content_disposition {
        return n;
    }
    let a = from_url(final_url);
    let b = from_url(original);
    let has_ext = |n: &Option<String>| n.as_deref().is_some_and(|s| s.contains('.'));
    if has_ext(&a) {
        return a.unwrap();
    }
    if has_ext(&b) {
        return b.unwrap();
    }
    a.or(b).unwrap_or_else(|| "download".to_string())
}

/// Makes a name safe to use as a Windows file name.
pub fn sanitize(name: &str) -> String {
    let replaced: String = name
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if (c as u32) < 0x20 || c == '\u{7f}' => '_',
            c => c,
        })
        .collect();
    // Windows silently drops trailing dots and spaces, so never create names that end in them.
    let mut s = replaced
        .trim_matches(' ')
        .trim_end_matches(['.', ' '])
        .to_string();
    if s.is_empty() {
        s = "download".to_string();
    }
    if is_reserved(&s) {
        s.insert(0, '_');
    }
    limit_len(s, MAX_BYTES)
}

/// `name`, or `name (i).ext` for i > 0.
pub fn with_index(name: &str, i: usize) -> String {
    if i == 0 {
        return name.to_string();
    }
    let (stem, ext) = split_ext(name);
    format!("{stem} ({i}){ext}")
}

pub fn is_html_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    [".htm", ".html", ".xhtml", ".shtml", ".mht", ".mhtml"]
        .iter()
        .any(|e| lower.ends_with(e))
}

fn split_ext(name: &str) -> (&str, &str) {
    if let Some(i) = name.rfind('.') {
        let ext = &name[i + 1..];
        if i > 0 && !ext.is_empty() && ext.chars().count() <= 10 && !ext.contains(' ') {
            return (&name[..i], &name[i..]);
        }
    }
    (name, "")
}

/// "CON", "nul.txt": the name of a device on Windows, never of a file.
pub fn is_reserved(name: &str) -> bool {
    let stem: String = name
        .split('.')
        .next()
        .unwrap_or("")
        .trim_end_matches(' ')
        .to_ascii_uppercase();
    if matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$") {
        return true;
    }
    let chars: Vec<char> = stem.chars().collect();
    chars.len() == 4
        && (stem.starts_with("COM") || stem.starts_with("LPT"))
        && (chars[3].is_ascii_digit() || matches!(chars[3], '¹' | '²' | '³'))
}

fn limit_len(name: String, max_bytes: usize) -> String {
    if name.encode_utf16().count() <= MAX_NAME && name.len() <= max_bytes {
        return name;
    }
    let (stem, ext) = split_ext(&name);
    let budget = MAX_NAME.saturating_sub(ext.encode_utf16().count()).max(1);
    let mut out = String::new();
    let mut used = 0;
    for c in stem.chars() {
        if used + c.len_utf16() > budget || out.len() + c.len_utf8() + ext.len() > max_bytes {
            break;
        }
        out.push(c);
        used += c.len_utf16();
    }
    let out = out.trim_end_matches(['.', ' ']);
    let out = if out.is_empty() { "download" } else { out };
    format!("{out}{ext}")
}

/// Last component of something that may look like a path ("../../x.exe" -> "x.exe").
fn last_component(s: &str) -> &str {
    s.rsplit(['/', '\\']).find(|p| !p.trim().is_empty()).unwrap_or("")
}

/// Splits "attachment; filename=\"a;b.zip\"; size=3" into lower-cased key/value pairs,
/// honouring quoted strings.
fn params(s: &str) -> Vec<(String, String)> {
    let mut parts = Vec::new();
    let mut cur = String::new();
    let mut in_quotes = false;
    let mut escaped = false;
    for c in s.chars() {
        if in_quotes {
            cur.push(c);
            if escaped {
                escaped = false;
            } else if c == '\\' {
                escaped = true;
            } else if c == '"' {
                in_quotes = false;
            }
        } else if c == '"' {
            in_quotes = true;
            cur.push(c);
        } else if c == ';' {
            parts.push(std::mem::take(&mut cur));
        } else {
            cur.push(c);
        }
    }
    parts.push(cur);
    parts
        .into_iter()
        .filter_map(|p| {
            let (k, v) = p.split_once('=')?;
            Some((k.trim().to_ascii_lowercase(), v.trim().to_string()))
        })
        .collect()
}

fn unquote(v: &str) -> String {
    let v = v.trim();
    if v.len() >= 2 && v.starts_with('"') && v.ends_with('"') {
        let mut out = String::new();
        let mut escaped = false;
        for c in v[1..v.len() - 1].chars() {
            if escaped {
                out.push(c);
                escaped = false;
            } else if c == '\\' {
                escaped = true;
            } else {
                out.push(c);
            }
        }
        out
    } else {
        v.to_string()
    }
}

/// RFC 5987 value: charset'language'percent-encoded-bytes
fn decode_extended(v: &str) -> Option<String> {
    let v = unquote(v);
    let mut it = v.splitn(3, '\'');
    let charset = it.next()?.trim().to_ascii_lowercase();
    let _language = it.next()?;
    let encoded = it.next()?;
    let bytes: Vec<u8> = percent_encoding::percent_decode_str(encoded).collect();
    Some(if charset == "iso-8859-1" || charset == "latin1" {
        bytes.iter().map(|&b| b as char).collect()
    } else {
        String::from_utf8_lossy(&bytes).into_owned()
    })
}

/// Some servers percent-encode plain `filename=` values. Decode them (like browsers do)
/// when the result is valid UTF-8.
fn maybe_percent_decode(s: &str) -> String {
    if !s.contains('%') {
        return s.to_string();
    }
    match percent_decode_str(s).decode_utf8() {
        Ok(d) => d.into_owned(),
        Err(_) => s.to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_disposition() {
        let cd = |s: &str| from_content_disposition(s.as_bytes());
        assert_eq!(cd("attachment; filename=\"a b.zip\""), Some("a b.zip".into()));
        assert_eq!(cd("attachment; filename=plain.bin"), Some("plain.bin".into()));
        assert_eq!(
            cd("attachment; filename=\"fallback.txt\"; filename*=UTF-8''%E2%82%AC%20rates.txt"),
            Some("€ rates.txt".into())
        );
        assert_eq!(cd("attachment; filename*=utf-8''na%C3%AFve.txt"), Some("naïve.txt".into()));
        assert_eq!(cd("attachment; filename=\"../../evil.exe\""), Some("evil.exe".into()));
        assert_eq!(cd("attachment; filename=\"a;b.zip\""), Some("a;b.zip".into()));
        assert_eq!(cd("attachment; filename=\"My%20File.zip\""), Some("My File.zip".into()));
        assert_eq!(cd("inline"), None);
        assert_eq!(cd("attachment; filename=\"\""), None);
        // Raw UTF-8 bytes in the header
        assert_eq!(from_content_disposition("attachment; filename=\"日本.rar\"".as_bytes()), Some("日本.rar".into()));
    }

    #[test]
    fn url_names() {
        let u = |s: &str| from_url(&Url::parse(s).unwrap());
        assert_eq!(u("https://x.com/a/b/file%20name.zip?x=1"), Some("file name.zip".into()));
        assert_eq!(u("https://x.com/"), None);
        assert_eq!(u("https://x.com/dir/"), Some("dir".into()));
        let c = |cd: Option<&str>, f: &str, o: &str| choose(cd.map(String::from), &Url::parse(f).unwrap(), &Url::parse(o).unwrap());
        assert_eq!(c(None, "https://cdn/x/abc123", "https://site/movie.mkv"), "movie.mkv");
        assert_eq!(c(None, "https://cdn/x/movie.mkv?t=1", "https://site/dl?id=3"), "movie.mkv");
        assert_eq!(c(None, "https://cdn/", "https://site/"), "download");
        assert_eq!(c(Some("cd.bin"), "https://cdn/x.zip", "https://site/y.zip"), "cd.bin");
    }

    #[test]
    fn sanitizing() {
        assert_eq!(sanitize("a:b*c?.txt"), "a_b_c_.txt");
        assert_eq!(sanitize("con.txt"), "_con.txt");
        assert_eq!(sanitize("COM1"), "_COM1");
        assert_eq!(sanitize("lpt¹.log"), "_lpt¹.log");
        assert_eq!(sanitize("console.txt"), "console.txt");
        assert_eq!(sanitize("name. . "), "name");
        assert_eq!(sanitize(".."), "download");
        assert_eq!(sanitize("   "), "download");
        assert_eq!(sanitize("tab\there"), "tab_here");
        let long = format!("{}.part01.rar", "x".repeat(400));
        let s = sanitize(&long);
        assert!(s.encode_utf16().count() <= MAX_NAME);
        assert!(s.ends_with(".rar"));
        let name = format!("{}.mkv", "映".repeat(100));
        let s = limit_len(name.clone(), 240);
        assert!(s.len() <= 240 && s.starts_with("映映") && s.ends_with("映.mkv"));
        // Windows counts letters.
        assert_eq!(limit_len(name.clone(), usize::MAX), name);
        assert_eq!(sanitize(&name) == name, cfg!(windows));
    }

    #[test]
    fn a_finished_file_is_no_program() {
        for name in ["film.mkv", "Film.M2TS", "song.flac", "film.rmvb", "x.bin", "film", "a.exe.mkv"] {
            assert_eq!(finished(name), name);
        }
        for name in ["evil.exe", "film.mkv.EXE", "film.cmd", "film.lnk", ".url", "a.hta", "page.html", "x.part", "x.iso", "Dr. No"] {
            assert_eq!(finished(name), format!("{name}.bin"));
        }
    }

    #[test]
    fn indexing() {
        assert_eq!(with_index("a.zip", 0), "a.zip");
        assert_eq!(with_index("a.zip", 2), "a (2).zip");
        assert_eq!(with_index("noext", 1), "noext (1)");
        assert_eq!(with_index(".hidden", 1), ".hidden (1)");
    }
}
