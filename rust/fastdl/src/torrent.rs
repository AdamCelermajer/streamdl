//! A torrent stream as the app gets it from an addon: an info hash, and what says which file of
//! the torrent is meant. As text it is a magnet link, which is how the download queue keeps it.
//! Fetching it is not done here (the app has its own torrent engine).

use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};

/// What identifies the file to get.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TorrentRequest {
    /// 40 hex characters (or the 32-character base32 form).
    pub info_hash: String,
    /// Index of the file inside the torrent (Stremio's `fileIdx`). It picks
    /// between videos, never a file that is no video.
    pub file_idx: Option<u32>,
    /// The file's name, or its path inside the torrent: what picks the file.
    pub filename_hint: Option<String>,
    pub trackers: Vec<String>,
}

/// `magnet:?xt=urn:btih:<hash>[&dn=<hint>][&so=<file_idx>][&tr=<tracker>]...`
/// (`so` = "select only", BEP 53: here always a single index.)
pub fn magnet_link(req: &TorrentRequest) -> String {
    let mut s = format!("magnet:?xt=urn:btih:{}", req.info_hash.to_ascii_lowercase());
    if let Some(name) = req.filename_hint.as_deref().filter(|n| !n.is_empty()) {
        s.push_str(&format!("&dn={}", utf8_percent_encode(name, NON_ALPHANUMERIC)));
    }
    if let Some(idx) = req.file_idx {
        s.push_str(&format!("&so={idx}"));
    }
    for tr in &req.trackers {
        s.push_str(&format!("&tr={}", utf8_percent_encode(tr, NON_ALPHANUMERIC)));
    }
    s
}

/// The reverse of `magnet_link`. None if `link` is not a magnet with a btih info hash.
pub fn parse_magnet(link: &str) -> Option<TorrentRequest> {
    use percent_encoding::percent_decode_str;
    let query = link.strip_prefix("magnet:?")?;
    let mut req = TorrentRequest { info_hash: String::new(), file_idx: None, filename_hint: None, trackers: Vec::new() };
    for pair in query.split('&') {
        let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
        let v = percent_decode_str(v).decode_utf8_lossy().into_owned();
        match k {
            "xt" => {
                if let Some(h) = v.strip_prefix("urn:btih:") {
                    req.info_hash = h.to_ascii_lowercase();
                }
            }
            "dn" if !v.is_empty() => req.filename_hint = Some(v),
            "so" => req.file_idx = v.parse().ok(),
            "tr" if !v.is_empty() => req.trackers.push(v),
            _ => {}
        }
    }
    (!req.info_hash.is_empty()).then_some(req)
}

/// The info hash as 40 hex characters, lower case: from that form (any case) or from the
/// base32 form (32 characters). None for anything else.
pub fn clean_hash(h: &str) -> Option<String> {
    let h = h.trim();
    if h.len() == 40 && h.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Some(h.to_ascii_lowercase());
    }
    if h.len() != 32 {
        return None;
    }
    // Base32 (RFC 4648): 5 bits per character, 160 bits in all.
    let (mut bits, mut n, mut out) = (0u32, 0u32, String::with_capacity(40));
    for c in h.bytes() {
        let v = match c.to_ascii_uppercase() {
            u @ b'A'..=b'Z' => u - b'A',
            d @ b'2'..=b'7' => d - b'2' + 26,
            _ => return None,
        };
        bits = ((bits << 5) | v as u32) & 0xfff;
        n += 5;
        while n >= 4 {
            n -= 4;
            out.push(char::from_digit((bits >> n) & 0xf, 16)?);
        }
    }
    Some(out)
}

/// The season and episode a file name says: "S01E02" (also "s1.e2", "S01 E02") or "1x02".
pub fn episode_of(name: &str) -> Option<(u32, u32)> {
    let b = name.as_bytes();
    // The number of 1 to `max` digits at `from`, and where it ends.
    let num = |from: usize, max: usize| -> Option<(u32, usize)> {
        let end = (from..b.len()).find(|&i| !b[i].is_ascii_digit()).unwrap_or(b.len());
        (end > from && end - from <= max).then(|| (name[from..end].parse().unwrap_or(0), end))
    };
    for i in 0..b.len() {
        if i > 0 && b[i - 1].is_ascii_alphanumeric() {
            continue;
        }
        if b[i].eq_ignore_ascii_case(&b's') {
            let Some((season, mut k)) = num(i + 1, 4) else { continue };
            if k < b.len() && matches!(b[k], b' ' | b'.' | b'_' | b'-') {
                k += 1;
            }
            if k < b.len() && b[k].eq_ignore_ascii_case(&b'e') {
                if let Some((episode, _)) = num(k + 1, 4) {
                    return Some((season, episode));
                }
            }
        } else if b[i].is_ascii_digit() {
            let Some((season, k)) = num(i, 2) else { continue };
            if k < b.len() && b[k].eq_ignore_ascii_case(&b'x') {
                if let Some((episode, end)) = num(k + 1, 3) {
                    if end - (k + 1) >= 2 && !b.get(end).is_some_and(|c| c.is_ascii_alphanumeric()) {
                        return Some((season, episode));
                    }
                }
            }
        }
    }
    None
}
