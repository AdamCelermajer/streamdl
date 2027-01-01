//! Only complete, continuous HLS recordings whose audio and video travel together.
//! Parse the whole list before asking for any part of it.

use reqwest::Url;
use std::collections::HashMap;

pub(super) const MAX_MANIFEST: usize = 4 * 1024 * 1024;
const MAX_SEGMENTS: usize = 20_000;
const MAX_LINK: usize = 16 * 1024;
const INVALID: &str = "Invalid HLS playlist";
const LARGE: &str = "This HLS playlist is too large";
const ENCRYPTED: &str = "Encrypted HLS streams cannot be downloaded";
const UNSUPPORTED: &str = "This type of HLS stream can only be played";

#[derive(Debug)]
pub(super) enum Plan {
    /// Muxed qualities under the height cap, best first, with their bits per second.
    Variants(Vec<(Url, u64)>),
    /// The parts in playing order and their total length.
    Media { parts: Vec<Url>, seconds: f64 },
}

// CODECS and other quoted attributes may contain commas.
fn attributes(mut s: &str) -> Result<HashMap<&str, &str>, &'static str> {
    let mut attrs = HashMap::new();
    loop {
        let (key, rest) = s.split_once('=').ok_or(INVALID)?;
        let key = key.trim();
        if key.is_empty() || !key.bytes().all(|b| b.is_ascii_uppercase() || b.is_ascii_digit() || b == b'-') {
            return Err(INVALID);
        }
        let rest = rest.trim_start();
        let (value, after) = if let Some(quoted) = rest.strip_prefix('"') {
            let (value, after) = quoted.split_once('"').ok_or(INVALID)?;
            (value, after.trim_start())
        } else {
            rest.split_at(rest.find(',').unwrap_or(rest.len()))
        };
        if attrs.len() >= 128 || attrs.insert(key, value.trim()).is_some() {
            return Err(INVALID);
        }
        if after.is_empty() {
            return Ok(attrs);
        }
        s = after.strip_prefix(',').ok_or(INVALID)?;
    }
}

fn resolve(base: &Url, line: &str) -> Result<Url, &'static str> {
    if line.len() > MAX_LINK || line.contains("{$") || line.chars().any(char::is_control) {
        return Err(INVALID);
    }
    let url = base.join(line).map_err(|_| INVALID)?;
    if !matches!(url.scheme(), "http" | "https") || !url.username().is_empty() || url.password().is_some() || url.as_str().len() > MAX_LINK {
        return Err(INVALID);
    }
    Ok(url)
}

pub(super) fn parse(text: &str, base: &Url, max_height: u32) -> Result<Plan, &'static str> {
    if text.len() > MAX_MANIFEST || base.as_str().len() > MAX_LINK {
        return Err(LARGE);
    }
    let mut lines = text.trim_start_matches('\u{feff}').lines().map(str::trim).filter(|l| !l.is_empty());
    if lines.next() != Some("#EXTM3U") {
        return Err(INVALID);
    }

    let mut segments = Vec::new();
    let mut seconds = 0.0;
    // Resolving many short relative names against a long base can multiply the size of the list.
    let mut remaining = 4 * MAX_MANIFEST;
    let mut variants = Vec::new();
    let mut groups = HashMap::new();
    let mut pending_variant = None;
    let mut pending_segment = false;
    let mut ended = false;
    for line in lines {
        if !line.starts_with('#') {
            if let Some(attrs) = pending_variant.take() {
                variants.push((attrs, line));
            } else if pending_segment {
                let url = resolve(base, line)?;
                remaining = remaining.checked_sub(url.as_str().len()).ok_or(LARGE)?;
                segments.push(url);
                pending_segment = false;
            } else {
                return Err(INVALID);
            }
            continue;
        }

        let (tag, value) = line.split_once(':').unwrap_or((line, ""));
        match tag {
            "#EXT-X-STREAM-INF" => {
                if pending_variant.is_some() || pending_segment || ended || !segments.is_empty() {
                    return Err(INVALID);
                }
                if variants.len() >= 1024 {
                    return Err(LARGE);
                }
                pending_variant = Some(value);
            }
            "#EXT-X-MEDIA" => {
                let attrs = attributes(value)?;
                if let Some(&kind @ ("AUDIO" | "VIDEO")) = attrs.get("TYPE") {
                    if groups.len() >= 1024 {
                        return Err(LARGE);
                    }
                    let group = *attrs.get("GROUP-ID").ok_or(INVALID)?;
                    *groups.entry((kind, group)).or_insert(false) |= attrs.contains_key("URI");
                }
            }
            "#EXTINF" => {
                if pending_segment || pending_variant.is_some() || !variants.is_empty() || ended {
                    return Err(INVALID);
                }
                if segments.len() >= MAX_SEGMENTS {
                    return Err(LARGE);
                }
                let duration = value.split_once(',').ok_or(INVALID)?.0.trim();
                if !duration.bytes().all(|b| b.is_ascii_digit() || b == b'.')
                    || !duration.parse::<f64>().is_ok_and(|d| d.is_finite() && d > 0.0) {
                    return Err(INVALID);
                }
                seconds += duration.parse::<f64>().unwrap_or(0.0);
                pending_segment = true;
            }
            "#EXT-X-ENDLIST" => {
                if pending_segment || ended || line != tag || segments.is_empty() {
                    return Err(INVALID);
                }
                ended = true;
            }
            "#EXT-X-KEY" => {
                let attrs = attributes(value)?;
                if attrs.len() != 1 || attrs.get("METHOD") != Some(&"NONE") {
                    return Err(ENCRYPTED);
                }
            }
            "#EXT-X-SESSION-KEY" => return Err(ENCRYPTED),
            "#EXT-X-MAP" => return Err("Fragmented MP4 playlists can only be played"),
            "#EXT-X-BYTERANGE" | "#EXT-X-GAP" | "#EXT-X-DISCONTINUITY" | "#EXT-X-I-FRAMES-ONLY"
            | "#EXT-X-PART" | "#EXT-X-SKIP" | "#EXT-X-DEFINE" => return Err(UNSUPPORTED),
            "#EXTM3U" => return Err(INVALID),
            _ => {}
        }
    }
    if pending_segment || pending_variant.is_some() {
        return Err(INVALID);
    }
    if variants.is_empty() {
        return if ended { Ok(Plan::Media { parts: segments, seconds }) } else { Err("A live or unfinished HLS stream cannot be downloaded") };
    }

    // Rendition groups can be declared after their variants. Ignore subtitles and captions.
    let mut fitting = Vec::new();
    let mut separate = false;
    for (info, link) in variants {
        let attrs = attributes(info)?;
        // A referenced group must explicitly describe in-band media, otherwise
        // the saved file could silently lose a track.
        let needs_other_file = |kind| attrs.get(kind).is_some_and(|&group| groups.get(&(kind, group)) != Some(&false));
        if needs_other_file("AUDIO") || needs_other_file("VIDEO") {
            separate = true;
            continue;
        }
        let height = match attrs.get("RESOLUTION") {
            Some(resolution) => {
                let (w, h) = resolution.split_once('x').ok_or(INVALID)?;
                if w.parse::<u32>().unwrap_or(0) == 0 {
                    return Err(INVALID);
                }
                h.parse::<u32>().ok().filter(|&v| v > 0).ok_or(INVALID)?
            }
            None if max_height == 0 || max_height >= 2160 => 0,
            None => continue,
        };
        if max_height != 0 && height > max_height {
            continue;
        }
        let rate = attrs.get("AVERAGE-BANDWIDTH").or_else(|| attrs.get("BANDWIDTH"))
            .and_then(|s| s.parse::<u64>().ok()).filter(|&v| v > 0).ok_or(INVALID)?;
        fitting.push(((height, rate), link));
    }
    if fitting.is_empty() {
        return Err(if separate {
            "HLS streams with separate audio or video can only be played"
        } else {
            "No HLS quality fits the download settings"
        });
    }
    // Stable: of equals, the playlist's own order wins.
    fitting.sort_by(|a, b| b.0.cmp(&a.0));
    let variants = fitting.into_iter().map(|((_, rate), link)| resolve(base, link).map(|url| (url, rate))).collect::<Result<_, _>>()?;
    Ok(Plan::Variants(variants))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn plan(lines: &str, height: u32) -> Result<Plan, &'static str> {
        parse(&format!("#EXTM3U\n{lines}"), &Url::parse("https://a.example/show/index.m3u8?token=1").unwrap(), height)
    }

    #[test]
    fn segments_use_the_response_address() {
        let text = "#EXT-X-KEY:METHOD=NONE\r\n#EXTINF:2.5,first\r\n../one.ts?a=1\r\n#EXTINF:1,\n# comment\n//b.example/two\n#EXT-X-ENDLIST";
        let Plan::Media { parts, seconds } = plan(text, 720).unwrap() else { panic!() };
        assert_eq!(parts[0].as_str(), "https://a.example/one.ts?a=1");
        assert_eq!(parts[1].as_str(), "https://b.example/two");
        assert_eq!(seconds, 3.5);
    }

    #[test]
    fn best_muxed_variant_under_the_cap() {
        let master = r#"#EXT-X-STREAM-INF:BANDWIDTH=3,RESOLUTION=1280x720
one
#EXT-X-STREAM-INF:CODECS="avc1.4d401f,mp4a.40.2",AUDIO="in",RESOLUTION=1280x720,BANDWIDTH=5,AVERAGE-BANDWIDTH=4
two
#EXT-X-STREAM-INF:RESOLUTION=1920x1080,BANDWIDTH=6
three
#EXT-X-STREAM-INF:BANDWIDTH=99,RESOLUTION=3840x2160,AUDIO="out"
four
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="in",NAME="Main"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="out",URI="extra.m3u8"
#EXT-X-MEDIA:TYPE=SUBTITLES,URI="subs.m3u8""#;
        for (height, file) in [(720, "two"), (1080, "three"), (2160, "three")] {
            let Plan::Variants(v) = plan(master, height).unwrap() else { panic!() };
            assert_eq!(v[0].0.path(), format!("/show/{file}"));
        }
        // Best first, each with its average (else peak) rate, for the size limit.
        let Plan::Variants(v) = plan(master, 1080).unwrap() else { panic!() };
        let order: Vec<_> = v.iter().map(|(u, rate)| (u.path().to_owned(), *rate)).collect();
        assert_eq!(order, [("/show/three".into(), 6), ("/show/two".into(), 4), ("/show/one".into(), 3)]);
        assert!(plan(master, 480).is_err());
        let unknown = "#EXT-X-STREAM-INF:BANDWIDTH=123\nfile";
        assert!(plan(unknown, 1080).is_err());
        assert!(plan(unknown, 2160).is_ok());
    }

    #[test]
    fn unsupported_features_never_produce_a_partial_plan() {
        for tag in [
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key\"",
            "#EXT-X-KEY:METHOD=NONE,METHOD=SAMPLE-AES",
            "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-GAP",
            "#EXT-X-BYTERANGE:123@4",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-SKIP:SKIPPED-SEGMENTS=4",
            "#EXT-X-PART:DURATION=0.4",
            "#EXT-X-STREAM-INF:BANDWIDTH=123",
            "#EXT-X-ENDLIST",
        ] {
            assert!(plan(&format!("#EXTINF:1,\na\n{tag}\n#EXTINF:1,\nb\n#EXT-X-ENDLIST"), 0).is_err(), "{tag}");
        }
    }

    #[test]
    fn a_bad_or_incomplete_list_is_rejected() {
        for lines in [
            "#EXTINF:1,\npart.ts",
            "#EXT-X-ENDLIST",
            "#EXTINF:NaN,\na\n#EXT-X-ENDLIST",
            "#EXTINF:0,\na\n#EXT-X-ENDLIST",
            "#EXTINF:1,\nfile:///tmp/a.ts\n#EXT-X-ENDLIST",
            "#EXTINF:1,\na\nb\n#EXT-X-ENDLIST",
            "#EXTINF:1,\n#EXT-X-ENDLIST",
            "#EXT-X-STREAM-INF:BANDWIDTH=1\ndata:,abc",
            "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=missing\nfile",
            "#EXT-X-STREAM-INF:CODECS=\"no,BANDWIDTH=1\nfile",
            "#EXT-X-STREAM-INF:BANDWIDTH=1\nfile\n#EXTINF:1,\na\n#EXT-X-ENDLIST",
        ] {
            assert!(plan(lines, 0).is_err(), "{lines}");
        }
    }

    #[test]
    fn relative_links_cannot_expand_without_limit() {
        let base = Url::parse(&format!("https://a.example/{}/master", "x".repeat(8192))).unwrap();
        let text = format!("#EXTM3U\n{}#EXT-X-ENDLIST", "#EXTINF:1,\na\n".repeat(2100));
        assert_eq!(parse(&text, &base, 0).unwrap_err(), LARGE);
        let lines = "#EXTINF:1,\na\n".repeat(MAX_SEGMENTS + 1);
        assert_eq!(plan(&lines, 0).unwrap_err(), LARGE);
    }
}
