//! One Pace: the fan edit of One Piece that follows the manga, as an add-on whose server is the app itself.
//!
//! Same add-on logic as the IPTV subscription and OpenTV add-ons (`catalog` → `meta` → `stream`), with a series
//! model: every arc is a series, every part is an episode, and each part offers its sources in one answer.
//!
//! Sources for each part, in order:
//!   1. Direct MP4 streams on Pixeldrain from One Pace's own file lists (no Cloudflare in the way; they work when
//!      onepace.net itself is blocked). Where no Pixeldrain file id is known yet (the newest releases), the One Pace
//!      `/go/...` link is offered instead.
//!   2. One torrent for every cut: the same releases One Pace publishes (magnet / info hash, size, file index).
//!      This is the fallback when Pixeldrain or onepace.net is blocked or rate-limited; StreamDL plays torrents
//!      with its own engine.
//!
//! Everything is bundled in `feed.json`; `AppEnv::fetch` answers for `https://onepace.streamdl.invalid/…`.

use std::collections::HashMap;
use std::sync::OnceLock;

use percent_encoding::percent_decode_str;
use serde::Deserialize;
use serde_json::{json, Value};
use url::Url;

use crate::iptv::Refusal;

pub(crate) const ID: &str = "org.onepace.live";
const VERSION: &str = "1.0.0";
const BASE: &str = "https://onepace.streamdl.invalid/";
const PREFIX: &str = "onepace:";
const PAGE: usize = 100;
const CATALOG: &str = "onepace";
const SPECIALS: &str = "onepace-specials";
const LOGO: &str = "https://raw.githubusercontent.com/Noamcelermajer/streamdl/iptv-core/rust/bridge/src/onepace/logo.png";
const WEBSITE: &str = "https://onepace.net";
const GENRES: [&str; 4] = ["Anime", "Fan Edit", "Action", "Adventure"];

#[derive(Deserialize)]
struct Feed {
    #[allow(dead_code)]
    generated_at: String,
    arcs: Vec<Arc>,
}

#[derive(Deserialize)]
struct Arc {
    slug: String,
    title: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    special: bool,
    #[serde(default)]
    image: String,
    #[serde(default)]
    background: String,
    parts: Vec<Part>,
}

#[derive(Deserialize)]
struct Part {
    slug: String,
    number: String,
    title: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    thumbnail: String,
    streams: Vec<Source>,
}

#[derive(Deserialize)]
struct Source {
    /// "direct" (an MP4 URL) or "torrent" (an info hash).
    kind: String,
    #[serde(default)]
    provider: String,
    #[serde(default)]
    quality: String,
    #[serde(default)]
    label: String,
    #[serde(default)]
    cut: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    filename: String,
    #[serde(default)]
    size_bytes: Option<u64>,
    #[serde(default)]
    info_hash: String,
    #[serde(default)]
    file_idx: Option<u32>,
    #[serde(default)]
    video_size: Option<u64>,
    #[serde(default)]
    trackers: Vec<String>,
}

struct Data {
    feed: Feed,
    /// Video id (the part's slug) → (arc index, part index).
    parts: HashMap<String, (usize, usize)>,
}

fn data() -> &'static Data {
    static DATA: OnceLock<Data> = OnceLock::new();
    DATA.get_or_init(|| {
        let feed: Feed = serde_json::from_str(include_str!("feed.json")).expect("the bundled One Pace feed is valid JSON");
        let mut parts = HashMap::new();
        for (arc_index, arc) in feed.arcs.iter().enumerate() {
            for (part_index, part) in arc.parts.iter().enumerate() {
                parts.insert(part.slug.clone(), (arc_index, part_index));
            }
        }
        Data { feed, parts }
    })
}

/// The address the add-on has in Stremio's list of add-ons.
pub(crate) fn manifest_url() -> Url {
    Url::parse(&format!("{BASE}manifest.json")).expect("an address")
}

/// Whether this address belongs to the One Pace add-on.
pub(crate) fn is_ours(address: &str) -> bool {
    address.starts_with(BASE)
}

/// ["catalog", "series", "onepace", "search=wano"] or ["stream", "series", "onepace:wano-63"]. None: not this add-on.
pub(crate) fn request(address: &str) -> Option<Vec<String>> {
    let rest = address.strip_prefix(BASE)?;
    let mut parts: Vec<String> = rest.split('/').map(str::to_owned).collect();
    let last = parts.last_mut()?;
    *last = last.strip_suffix(".json")?.to_owned();
    Some(parts)
}

fn decoded(value: &str) -> String {
    percent_decode_str(value).decode_utf8_lossy().into_owned()
}

fn web(address: &str) -> bool {
    let start = address.get(..8).unwrap_or(address).to_ascii_lowercase();
    start.starts_with("http://") || start.starts_with("https://")
}

pub(crate) fn manifest() -> Value {
    json!({
        "id": ID, "version": VERSION, "name": "One Pace",
        "description": "Watch One Pace, the fan edit of One Piece that follows the manga without filler. Every arc and episode, with direct streams and torrent fallback if a source is blocked.",
        "logo": LOGO,
        "types": ["series"], "idPrefixes": [PREFIX],
        "resources": [
            "catalog",
            {"name": "meta", "types": ["series"], "idPrefixes": [PREFIX]},
            {"name": "stream", "types": ["series"], "idPrefixes": [PREFIX]}
        ],
        "catalogs": [
            {"type": "series", "id": CATALOG, "name": "One Pace", "extra": [{"name": "skip"}, {"name": "search"}]},
            {"type": "series", "id": SPECIALS, "name": "One Pace · Specials", "extra": [{"name": "skip"}]}
        ],
        "behaviorHints": {"configurable": false}
    })
}

fn parse_extra(raw: &str) -> HashMap<String, String> {
    let raw = raw.trim_end_matches(".json");
    let decoded_whole;
    let raw = if !raw.contains('=') && raw.to_ascii_lowercase().contains("%3d") {
        decoded_whole = decoded(raw);
        decoded_whole.as_str()
    } else {
        raw
    };
    let mut out = HashMap::new();
    for pair in raw.split('&') {
        let Some((key, value)) = pair.split_once('=') else { continue };
        out.insert(decoded(&key.replace('+', " ")), decoded(&value.replace('+', " ")));
    }
    out
}

fn arc_name(arc: &Arc) -> String {
    if arc.special {
        format!("One Pace Special — {}", arc.title)
    } else {
        format!("One Pace — {}", arc.title)
    }
}

fn preview(arc: &Arc) -> Value {
    let mut out = json!({
        "id": format!("{PREFIX}{}", arc.slug), "type": "series", "name": arc_name(arc),
        "posterShape": "landscape", "genres": GENRES,
        "description": arc.description,
    });
    if web(&arc.image) {
        out["poster"] = json!(arc.image);
    }
    if web(&arc.background) {
        out["background"] = json!(arc.background);
    }
    out
}

fn catalog(catalog_id: &str, extra: &HashMap<String, String>) -> Value {
    let data = data();
    let skip = extra.get("skip").and_then(|value| value.parse::<usize>().ok()).unwrap_or(0).min(1_000_000);
    let search = extra.get("search").map(|value| value.trim().to_lowercase()).unwrap_or_default();
    let specials = match catalog_id {
        CATALOG => false,
        SPECIALS => true,
        _ => return json!({"metas": []}),
    };
    let metas: Vec<Value> = data
        .feed
        .arcs
        .iter()
        .filter(|arc| arc.special == specials)
        .filter(|arc| search.is_empty() || format!("{} {}", arc.title, arc.description).to_lowercase().contains(&search))
        .skip(skip)
        .take(PAGE)
        .map(preview)
        .collect();
    json!({"metas": metas})
}

fn meta(full_id: &str) -> Result<Value, Refusal> {
    let slug = full_id.strip_prefix(PREFIX).ok_or(Refusal::NotThere)?;
    let data = data();
    let Some(arc) = data.feed.arcs.iter().find(|arc| arc.slug == slug) else { return Err(Refusal::NotThere) };
    let mut out = preview(arc);
    let mut videos = Vec::with_capacity(arc.parts.len());
    for (index, part) in arc.parts.iter().enumerate() {
        let mut video = json!({
            "id": format!("{PREFIX}{}", part.slug),
            "title": format!("{} — {}", part.number, part.title),
            "season": 1,
            "episode": index + 1,
            "overview": part.description,
        });
        if web(&part.thumbnail) {
            video["thumbnail"] = json!(part.thumbnail);
        }
        videos.push(video);
    }
    out["videos"] = json!(videos);
    out["website"] = json!(WEBSITE);
    Ok(json!({"meta": out}))
}

fn cut_suffix(cut: &str) -> &'static str {
    match cut {
        "extended" => "  ·  Extended Cut",
        "alternate_g8" => "  ·  G-8 Alternate Cut",
        _ => "",
    }
}

fn cut_label(cut: &str) -> &'static str {
    match cut {
        "extended" => "extended cut",
        "alternate_g8" => "G-8 alternate cut",
        _ => "standard cut",
    }
}

fn direct_stream(source: &Source, part: &Part, arc: &Arc, pixel: bool) -> Value {
    let quality = if source.quality.is_empty() { "MP4" } else { source.quality.as_str() };
    let provider = if pixel { "Direct · Pixeldrain" } else { "Direct · One Pace link" };
    let description = format!("{}{}  ·  {provider}\n{}", source.label, cut_suffix(&source.cut), part.title);
    let mut hints = serde_json::Map::new();
    hints.insert("bingeGroup".to_owned(), json!(format!("onepace-{}-direct", arc.slug)));
    if !pixel {
        // onepace.net's /go link may need a browser check before it redirects to the file.
        hints.insert("notWebReady".to_owned(), json!(true));
    }
    if !source.filename.is_empty() {
        hints.insert("filename".to_owned(), json!(source.filename));
    }
    if let Some(size) = source.size_bytes.filter(|size| *size > 0) {
        hints.insert("videoSize".to_owned(), json!(size));
    }
    json!({
        "name": format!("One Pace\n{quality}"),
        "description": description,
        "url": source.url,
        "behaviorHints": hints,
    })
}

fn torrent_stream(source: &Source, part: &Part, arc: &Arc) -> Option<Value> {
    if source.info_hash.len() != 40 || !source.info_hash.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let quality = if source.quality.is_empty() { "Torrent" } else { source.quality.as_str() };
    let description = format!("{}  ·  Torrent / P2P fallback\n{}", cut_label(&source.cut), source.filename);
    let mut out = json!({
        "name": format!("Torrent\n{quality}"),
        "description": description,
        "infoHash": source.info_hash.to_lowercase(),
    });
    if let Some(index) = source.file_idx {
        if let Ok(index) = u16::try_from(index) {
            out["fileIdx"] = json!(index);
        }
    }
    if !source.trackers.is_empty() {
        out["sources"] = json!(source.trackers);
    }
    let mut hints = serde_json::Map::new();
    hints.insert("bingeGroup".to_owned(), json!(format!("onepace-{}-torrent", arc.slug)));
    let filename = if source.filename.is_empty() { format!("{}.mkv", part.slug) } else { source.filename.clone() };
    hints.insert("filename".to_owned(), json!(filename));
    if let Some(size) = source.video_size.filter(|size| *size > 0) {
        hints.insert("videoSize".to_owned(), json!(size));
    }
    out["behaviorHints"] = json!(hints);
    Some(out)
}

fn streams(full_id: &str) -> Value {
    let Some(slug) = full_id.strip_prefix(PREFIX) else { return json!({"streams": []}) };
    let data = data();
    let Some(&(arc_index, part_index)) = data.parts.get(slug) else { return json!({"streams": []}) };
    let arc = &data.feed.arcs[arc_index];
    let part = &arc.parts[part_index];
    let mut out: Vec<Value> = Vec::new();
    for source in &part.streams {
        if source.kind == "direct" && web(&source.url) {
            out.push(direct_stream(source, part, arc, source.provider == "pixeldrain"));
        } else if source.kind == "torrent" {
            if let Some(stream) = torrent_stream(source, part, arc) {
                out.push(stream);
            }
        }
    }
    json!({"streams": out})
}

/// One request to the add-on. `parts`: what stands behind the base in the address, as `request` split it.
pub(crate) async fn answer(parts: &[String]) -> Result<Value, Refusal> {
    let part = |at: usize| parts.get(at).map(|text| decoded(text)).unwrap_or_default();
    if part(0) == "manifest" {
        return Ok(manifest());
    }
    let kind = part(1);
    match part(0).as_str() {
        "catalog" => {
            if kind != "series" {
                return Ok(json!({"metas": []}));
            }
            let raw = parts.get(3).map(String::as_str).unwrap_or_default();
            Ok(catalog(&part(2), &parse_extra(raw)))
        }
        "meta" => {
            if kind != "series" {
                return Err(Refusal::NotThere);
            }
            meta(&part(2))
        }
        "stream" => {
            if kind != "series" {
                return Ok(json!({"streams": []}));
            }
            Ok(streams(&part(2)))
        }
        _ => Err(Refusal::NotThere),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bundled_archive_is_sound() {
        let data = data();
        let arcs = &data.feed.arcs;
        assert_eq!(arcs.len(), 39);
        assert_eq!(arcs.iter().filter(|arc| arc.special).count(), 2);
        assert_eq!(arcs.iter().map(|arc| arc.parts.len()).sum::<usize>(), 480);
        assert_eq!(data.parts.len(), 480);

        let wano = arcs.iter().find(|arc| arc.slug == "wano").unwrap();
        assert_eq!(wano.parts.len(), 63);
        let last = wano.parts.last().unwrap();
        assert_eq!(last.slug, "wano-63");
        assert!(last.streams.iter().any(|s| s.kind == "direct" && s.provider == "onepace"));
        assert!(last.streams.iter().any(|s| s.kind == "torrent" && s.info_hash.len() == 40 && s.video_size.is_some()));

        // Every part has something to play and a torrent fallback.
        for arc in arcs {
            for part in &arc.parts {
                assert!(part.streams.iter().any(|s| s.kind == "torrent"), "{} has no torrent", part.slug);
                assert!(part.streams.iter().any(|s| s.kind == "direct"), "{} has no direct stream", part.slug);
            }
        }
        // The first part: direct Pixeldrain files plus the English dub link and torrents.
        let first = &arcs[0].parts[0];
        assert!(first.streams.iter().any(|s| s.provider == "pixeldrain" && s.quality == "1080p" && s.label.contains("Sub")));
        assert!(first.streams.iter().any(|s| s.kind == "torrent" && s.video_size.is_some()));
        assert!(arcs.iter().find(|arc| arc.slug == "loguetown").unwrap().parts.iter().any(|p| p.number == "1.5"));
    }

    #[test]
    fn requests_and_extra_split_like_the_other_addons() {
        let asked = format!("{BASE}catalog/series/onepace/search=wano%20country&skip=0.json");
        assert_eq!(request(&asked).unwrap(), ["catalog", "series", "onepace", "search=wano%20country&skip=0"]);
        assert_eq!(parse_extra("search=wano%20country&skip=0").get("search").map(String::as_str), Some("wano country"));
        assert_eq!(parse_extra("skip%3D100").get("skip").map(String::as_str), Some("100"));
        assert_eq!(request(&format!("{BASE}manifest.json")).unwrap(), ["manifest"]);
        for other in ["https://onepace.streamdl.invalid/x", "https://opentv.streamdl.invalid/manifest.json", "https://a.example/x/manifest.json"] {
            assert!(request(&other).is_none(), "{other}");
        }
        assert!(is_ours(&format!("{BASE}stream/series/onepace:wano-63.json")) && !is_ours("https://onepace.net/en/watch"));
    }
}
