//! The picked stream as it is kept in the queue table (JSON), the link fastdl gets for it, and
//! the cleaning of texts that reach the user.

use std::collections::HashMap;

use fastdl::live::HlsLimits;
use fastdl::torrent::{magnet_link, TorrentRequest};
use serde::{Deserialize, Serialize};

use crate::types::{stream_key, StreamItem, StreamSource, SubtitleTrack};

/// `StreamItem` for the database. No `Debug` (the link may work only for this user).
#[derive(Serialize, Deserialize)]
struct Stored {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    hls: Option<HlsLimits>,
    id: String,
    name: Option<String>,
    description: Option<String>,
    source: StoredSource,
    filename: Option<String>,
    size_bytes: Option<i64>,
    #[serde(default)]
    headers: HashMap<String, String>,
    binge_group: Option<String>,
    addon_url: String,
    addon_name: String,
    kind: String,
    meta_id: String,
    video_id: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    subtitles: Vec<StoredSubtitle>,
    /// The streams to try when this one is of no use (`others_from_json`).
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    others: Vec<Stored>,
}

/// A `SubtitleTrack` that came with the stream (its addon is the stream's).
#[derive(Serialize, Deserialize)]
struct StoredSubtitle {
    id: String,
    lang: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    label: Option<String>,
    url: String,
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "lowercase")]
enum StoredSource {
    Url {
        url: String,
    },
    Torrent {
        info_hash: String,
        file_idx: Option<i32>,
        #[serde(default)]
        trackers: Vec<String>,
    },
}

/// None for a stream that cannot be downloaded (external page, unsupported).
pub fn to_json(s: &StreamItem) -> Option<String> {
    serde_json::to_string(&pack(s)?).ok()
}

/// `to_json` with the streams to try after it.
pub fn to_json_with<'a>(s: &StreamItem, others: impl IntoIterator<Item = &'a StreamItem>, hls: HlsLimits) -> Option<String> {
    let mut stored = pack(s)?;
    stored.hls = (hls != HlsLimits::default()).then_some(hls);
    stored.others = others.into_iter().filter_map(pack).collect();
    serde_json::to_string(&stored).ok()
}

fn pack(s: &StreamItem) -> Option<Stored> {
    let source = match &s.source {
        StreamSource::Url { url } => StoredSource::Url { url: url.clone() },
        StreamSource::Torrent { info_hash, file_idx, trackers } => {
            StoredSource::Torrent { info_hash: info_hash.clone(), file_idx: *file_idx, trackers: trackers.clone() }
        }
        StreamSource::External { .. } | StreamSource::Unsupported { .. } => return None,
    };
    Some(Stored {
        hls: None,
        id: s.id.clone(),
        name: s.name.clone(),
        description: s.description.clone(),
        source,
        filename: s.filename.clone(),
        size_bytes: s.size_bytes,
        headers: s.headers.clone(),
        binge_group: s.binge_group.clone(),
        addon_url: s.addon_url.clone(),
        addon_name: s.addon_name.clone(),
        kind: s.kind.clone(),
        meta_id: s.meta_id.clone(),
        video_id: s.video_id.clone(),
        subtitles: s
            .subtitles
            .iter()
            .map(|t| StoredSubtitle { id: t.id.clone(), lang: t.lang.clone(), label: t.label.clone(), url: t.url.clone() })
            .collect(),
        others: Vec::new(),
    })
}

pub fn from_json(json: &str) -> Option<StreamItem> {
    serde_json::from_str(json).ok().map(unpack)
}

/// Restore the chosen stream, alternatives and limits in one pass.
pub fn queued(json: &str) -> Option<(StreamItem, Vec<StreamItem>, HlsLimits)> {
    let mut stored: Stored = serde_json::from_str(json).ok()?;
    let others = std::mem::take(&mut stored.others).into_iter().map(unpack).collect();
    let limits = stored.hls.unwrap_or_default();
    Some((unpack(stored), others, limits))
}

#[cfg(test)]
pub fn others_from_json(json: &str) -> Vec<StreamItem> {
    serde_json::from_str::<Stored>(json).map(|s| s.others.into_iter().map(unpack).collect()).unwrap_or_default()
}

fn unpack(s: Stored) -> StreamItem {
    let subtitles = s
        .subtitles
        .into_iter()
        .map(|t| SubtitleTrack { id: t.id, lang: t.lang, label: t.label, url: t.url, addon_name: s.addon_name.clone() })
        .collect();
    StreamItem {
        id: s.id,
        name: s.name,
        description: s.description,
        source: match s.source {
            StoredSource::Url { url } => StreamSource::Url { url },
            StoredSource::Torrent { info_hash, file_idx, trackers } => StreamSource::Torrent { info_hash, file_idx, trackers },
        },
        filename: s.filename,
        size_bytes: s.size_bytes,
        headers: s.headers,
        binge_group: s.binge_group,
        addon_url: s.addon_url,
        addon_name: s.addon_name,
        kind: s.kind,
        meta_id: s.meta_id,
        video_id: s.video_id,
        playable: true,
        downloadable: true,
        subtitles,
    }
}

pub fn torrent_request(info_hash: &str, file_idx: Option<i32>, filename: Option<&str>, trackers: &[String]) -> TorrentRequest {
    TorrentRequest {
        info_hash: info_hash.trim().to_ascii_lowercase(),
        file_idx: file_idx.and_then(|i| u32::try_from(i).ok()),
        filename_hint: filename.map(str::trim).filter(|n| !n.is_empty()).map(String::from),
        trackers: trackers.to_vec(),
    }
}

pub fn is_torrent(s: &StreamItem) -> bool {
    matches!(s.source, StreamSource::Torrent { .. })
}

/// The request headers the addon asks for with a direct link (they go to that link's server
/// only). None for a torrent: it has no link.
pub fn link_headers(s: &StreamItem) -> Vec<(String, String)> {
    if is_torrent(s) {
        return Vec::new();
    }
    s.headers.iter().map(|(k, v)| (k.clone(), v.clone())).collect()
}

/// True if `a` and `b` are the same stream of the same addon (asked for at different times: a
/// direct link is signed anew on every request, so the links alone do not tell). Exactly the
/// rule of `stream_key`, which the app uses to show which stream row a download belongs to: if
/// the two differed, a second stream could be taken for the queued one ("already downloading")
/// while its own row shows no download.
pub fn same_stream(a: &StreamItem, b: &StreamItem) -> bool {
    stream_key(a) == stream_key(b)
}

/// The link the engine gets: the stream's http(s) URL, or a magnet link for the torrent engine.
/// None: not downloadable.
pub fn link_of(s: &StreamItem) -> Option<String> {
    match &s.source {
        StreamSource::Url { url } => {
            let u = url.trim();
            let lower = u.to_ascii_lowercase();
            (lower.starts_with("http://") || lower.starts_with("https://")).then(|| u.to_string())
        }
        StreamSource::Torrent { info_hash, file_idx, trackers } => {
            let req = torrent_request(info_hash, *file_idx, s.filename.as_deref(), trackers);
            (req.info_hash.len() >= 32).then(|| magnet_link(&req))
        }
        StreamSource::External { .. } | StreamSource::Unsupported { .. } => None,
    }
}

/// A text from fastdl or reqwest made safe to show: `token=` values hidden, links cut down to `scheme://host/...` (stream and CDN links are signed), one line,
/// not too long.
pub fn clean(msg: &str) -> String {
    let s = fastdl::net::redact(msg);
    let mut out = String::with_capacity(s.len());
    for (i, word) in s.split_whitespace().enumerate() {
        if i > 0 {
            out.push(' ');
        }
        out.push_str(&shorten_link(word));
    }
    if out.len() > 300 {
        let mut end = 300;
        while !out.is_char_boundary(end) {
            end -= 1;
        }
        out.truncate(end);
        out.push_str("...");
    }
    out
}

/// `(https://host/path?sig=...)` -> `(https://host/...)`; `magnet:?...` -> `magnet link`.
fn shorten_link(word: &str) -> String {
    let lower = word.to_ascii_lowercase();
    if let Some(p) = lower.find("magnet:?") {
        return format!("{}magnet link", &word[..p]);
    }
    let Some(p) = lower.find("http://").or_else(|| lower.find("https://")) else { return word.to_string() };
    let rest = &word[p..];
    let after_scheme = rest.find("://").map(|i| i + 3).unwrap_or(0);
    let host_end = rest[after_scheme..]
        .find(['/', '?', '#', ')', ']', '"', '\'', ',', ';'])
        .map(|i| after_scheme + i)
        .unwrap_or(rest.len());
    // Credentials in the authority (`user:pass@host`) go too.
    let authority = &rest[after_scheme..host_end];
    let host = authority.rsplit('@').next().unwrap_or(authority);
    let tail = &rest[host_end..];
    let closing: String = tail.chars().rev().take_while(|c| matches!(c, ')' | ']' | '"' | '\'' | ',' | ';' | '.' | ':')).collect::<Vec<_>>().into_iter().rev().collect();
    let cut = if tail.len() > closing.len() { "/..." } else { "" };
    format!("{}{}{host}{cut}{closing}", &word[..p], &rest[..after_scheme])
}

#[cfg(test)]
mod tests {
    use super::*;

    pub(crate) fn url_stream(url: &str) -> StreamItem {
        StreamItem {
            id: "s1".into(),
            name: Some("Addon\n1080p".into()),
            description: Some("file.mkv\n1.2 GB".into()),
            source: StreamSource::Url { url: url.into() },
            filename: Some("file.mkv".into()),
            size_bytes: Some(1234),
            headers: HashMap::from([("User-Agent".to_string(), "x".to_string())]),
            binge_group: Some("g".into()),
            addon_url: "https://addon.example/manifest.json".into(),
            addon_name: "Addon".into(),
            kind: "series".into(),
            meta_id: "tt1".into(),
            video_id: "tt1:1:3".into(),
            playable: true,
            downloadable: true,
            subtitles: vec![SubtitleTrack { id: "s-0".into(), lang: "eng".into(), label: Some("SDH".into()), url: "https://cdn.example/a.srt".into(), addon_name: "Addon".into() }],
        }
    }

    #[test]
    fn stream_json_round_trip() {
        let s = url_stream("https://cdn.example/a/file.mkv?sig=abc");
        let json = to_json(&s).unwrap();
        assert_eq!(from_json(&json), Some(s.clone()));

        let mut t = s.clone();
        t.source = StreamSource::Torrent {
            info_hash: "0123456789abcdef0123456789abcdef01234567".into(),
            file_idx: Some(2),
            trackers: vec!["udp://t.example:1337/announce".into()],
        };
        assert_eq!(from_json(&to_json(&t).unwrap()), Some(t.clone()));
        let link = link_of(&t).unwrap();
        assert!(link.starts_with("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"));
        assert!(link.contains("&so=2"));

        let mut e = s.clone();
        e.source = StreamSource::External { url: "https://example.org".into() };
        assert_eq!(to_json(&e), None);
        assert_eq!(link_of(&e), None);
        assert_eq!(link_of(&url_stream("ftp://example.org/a")), None);
        assert_eq!(link_of(&s).as_deref(), Some("https://cdn.example/a/file.mkv?sig=abc"));
    }

    #[test]
    fn cleans_messages() {
        let key = "abcdef12-3456-7890";
        let m = clean("network error: error sending request for url (https://cdn.example.org/dl/file.mkv?token=SECRET&x=1): timed out");
        assert_eq!(m, "network error: error sending request for url (https://cdn.example.org/...): timed out");
        let m = clean(&format!("refused at https://user:{key}@api.example/v1?a=b"));
        assert!(!m.contains(key), "{m}");
        assert!(m.ends_with("https://api.example/..."), "{m}");
        assert_eq!(clean("HTTP 403\nfor   magnet:?xt=urn:btih:abc&dn=x"), "HTTP 403 for magnet link");
        assert_eq!(clean("see https://example.org."), "see https://example.org.");
        assert!(clean(&"x".repeat(1000)).len() <= 303);
    }
}
