//! Addresses that are for playing only: playlists (HLS, DASH) and radio streams without an end.
//! Saved like a file, a playlist would be a few lines of text and a radio stream would go on
//! until the storage is full.

use reqwest::header::{HeaderMap, CONTENT_TYPE};
use reqwest::Url;

const PLAYLIST_ENDINGS: [&str; 7] = [".m3u8", ".m3u", ".mpd", ".pls", ".ism", ".isml", "/manifest"];

const PLAYLIST_TYPES: [&str; 7] = [
    "application/vnd.apple.mpegurl",
    "application/x-mpegurl",
    "audio/mpegurl",
    "audio/x-mpegurl",
    "application/dash+xml",
    "application/vnd.ms-sstr+xml",
    "audio/x-scpls",
];

/// The address names a playlist ("https://host/live/index.m3u8?token=...").
pub fn is_playlist_address(url: &Url) -> bool {
    let path = url.path().to_ascii_lowercase();
    PLAYLIST_ENDINGS.iter().any(|end| path.ends_with(end)) && !(path.ends_with("/manifest") && !path.contains(".ism"))
}

/// Why the answer with these headers is no file; None: it may be one. `size`: the length the
/// server named.
pub fn not_a_file(headers: &HeaderMap, size: Option<u64>) -> Option<&'static str> {
    let kind = headers.get(CONTENT_TYPE).and_then(|v| v.to_str().ok()).unwrap_or("");
    let kind = kind.split(';').next().unwrap_or("").trim().to_ascii_lowercase();
    if PLAYLIST_TYPES.contains(&kind.as_str()) {
        return Some("This stream can only be watched: it is a playlist, not a file");
    }
    // Shoutcast and Icecast name the station. (Some music servers do that for files too, with a length.)
    if size.is_none() && headers.keys().any(|name| name.as_str().starts_with("icy-")) {
        return Some("This is a live stream: it has no end, so it cannot be downloaded");
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn headers(list: &[(&'static str, &'static str)]) -> HeaderMap {
        list.iter().map(|(k, v)| (reqwest::header::HeaderName::from_static(k), reqwest::header::HeaderValue::from_static(v))).collect()
    }

    #[test]
    fn playlists_are_known_by_their_address() {
        let playlist = |u: &str| is_playlist_address(&Url::parse(u).unwrap());
        assert!(playlist("https://a.example/live/index.m3u8?token=x.mp4"));
        assert!(playlist("http://a.example/LISTEN.M3U"));
        assert!(playlist("http://a.example/listen.pls"));
        assert!(playlist("https://a.example/x/stream.mpd"));
        assert!(playlist("https://a.example/x.ism/manifest"));
        assert!(!playlist("https://a.example/film.mp4?from=index.m3u8"));
        assert!(!playlist("https://a.example/files/manifest"));
        assert!(!playlist("https://a.example/live"));
    }

    #[test]
    fn what_is_no_file_is_known_by_its_headers() {
        assert!(not_a_file(&headers(&[("content-type", "Application/Vnd.Apple.MpegURL; charset=utf-8")]), Some(200)).is_some());
        assert!(not_a_file(&headers(&[("content-type", "audio/mpeg"), ("icy-name", "Station")]), None).is_some());
        // An episode of a podcast from an Icecast server has a length.
        assert!(not_a_file(&headers(&[("content-type", "audio/mpeg"), ("icy-name", "Station")]), Some(9_000_000)).is_none());
        // A video whose server names no length.
        assert!(not_a_file(&headers(&[("content-type", "video/mp4")]), None).is_none());
        assert!(not_a_file(&headers(&[]), None).is_none());
    }
}
