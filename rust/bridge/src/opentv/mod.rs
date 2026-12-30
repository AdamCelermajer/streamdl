//! OpenTV Live: free live TV from Israel and around the world, as an add-on whose server is the app itself.
//!
//! It follows the same add-on logic as the IPTV subscription add-on (`crate::iptv`): a manifest, a catalog for each
//! country with its groups, a metadata answer with what is on now and next, and one HLS stream for each channel.
//! The difference is the source: instead of an Xtream login it serves the free, public OpenTV feed (iptv-org streams
//! and public programme guides) that is bundled in `feed.json`. No account, no subscription, no renewal is needed —
//! the feed is part of the app, and `AppEnv::fetch` answers for `https://opentv.streamdl.invalid/…` before any
//! request leaves the device.
//!
//! The add-on is offered in the app's own add-on list (`stremio::builtin::opentv`) and, once installed, syncs to
//! every device through the Stremio account like any other add-on, because its address carries no settings.

use std::collections::HashMap;
use std::sync::OnceLock;

use chrono::{Local, TimeZone};
use percent_encoding::percent_decode_str;
use serde::Deserialize;
use serde_json::{json, Value};
use url::Url;

use crate::iptv::Refusal;

/// The add-on's identity. Its own, so it can stand beside the IPTV subscription add-on.
pub(crate) const ID: &str = "org.opentv.live";
const VERSION: &str = "1.0.0";
/// No such server exists: the app answers every request to this address itself.
const BASE: &str = "https://opentv.streamdl.invalid/";
const PREFIX: &str = "opentv:live:";
const PAGE: usize = 100;
const LIVE_ISRAEL: &str = "opentv-live-israel";
const LIVE_ISRAEL_NEWS: &str = "opentv-live-israel-news";
const LIVE_WORLD_NEWS: &str = "opentv-live-world-news";
const LIBRARY: &str = "opentv-library";
const GROUPS: [&str; 11] = [
    "News", "General", "Sports", "Movies", "Kids", "Entertainment", "Documentary", "Music", "Lifestyle", "Religious", "Jewish Life",
];
/// Shown in the add-on list. Kept in the repository next to this file.
const LOGO: &str = "https://raw.githubusercontent.com/Noamcelermajer/streamdl/iptv-core/rust/bridge/src/opentv/logo.png";

#[derive(Deserialize)]
struct Feed {
    #[allow(dead_code)]
    generated_at: String,
    #[serde(default)]
    default_user_agent: String,
    countries: Vec<Country>,
    channels: Vec<Channel>,
    /// Channel id -> [[start ms, stop ms, title, description], …]. Empty for countries without a public guide.
    #[serde(default)]
    epg: HashMap<String, Vec<(i64, i64, String, String)>>,
}

#[derive(Deserialize)]
struct Country {
    code: String,
    name: String,
    slug: String,
    groups: Vec<String>,
    #[allow(dead_code)]
    count: u32,
}

#[derive(Deserialize)]
struct Channel {
    id: String,
    name: String,
    group: String,
    #[serde(default)]
    logo: String,
    url: String,
    #[serde(default)]
    quality: String,
    country: String,
    country_name: String,
    #[serde(default)]
    related: bool,
    #[serde(default)]
    origin_country: Option<String>,
    #[serde(default)]
    headers: HashMap<String, String>,
}

fn feed() -> &'static Feed {
    static FEED: OnceLock<Feed> = OnceLock::new();
    FEED.get_or_init(|| serde_json::from_str(include_str!("feed.json")).expect("the bundled OpenTV feed is valid JSON"))
}

/// The address the add-on has in Stremio's list of add-ons.
pub(crate) fn manifest_url() -> Url {
    Url::parse(&format!("{BASE}manifest.json")).expect("an address")
}

/// Whether this address belongs to the OpenTV add-on.
pub(crate) fn is_ours(address: &str) -> bool {
    address.starts_with(BASE)
}

/// What is asked of this add-on: ["catalog", "tv", "opentv-live-israel", "genre=News&skip=0"]. None: not this add-on's.
pub(crate) fn request(address: &str) -> Option<Vec<String>> {
    let rest = address.strip_prefix(BASE)?;
    let mut parts: Vec<String> = rest.split('/').map(str::to_owned).collect();
    let last = parts.last_mut()?;
    *last = last.strip_suffix(".json")?.to_owned();
    Some(parts)
}

fn web(address: &str) -> bool {
    let start = address.get(..8).unwrap_or(address).to_ascii_lowercase();
    start.starts_with("http://") || start.starts_with("https://")
}

fn decoded(value: &str) -> String {
    percent_decode_str(value).decode_utf8_lossy().into_owned()
}

fn all_groups(feed: &Feed) -> Vec<String> {
    let mut groups: Vec<String> = GROUPS.iter().filter(|group| feed.channels.iter().any(|ch| ch.group == **group)).map(|group| (*group).to_owned()).collect();
    for ch in &feed.channels {
        if !groups.contains(&ch.group) {
            groups.push(ch.group.clone());
        }
    }
    groups
}

/// The lists the add-on offers. The first four show on the player's board; the country lists are in Discover, each
/// with a group that must be chosen (as with the IPTV subscription add-on), so the board does not fill with countries.
pub(crate) fn catalogs() -> Vec<Value> {
    let feed = feed();
    let israel_groups = feed.countries.iter().find(|country| country.code == "IL").map(|country| country.groups.clone()).unwrap_or_default();
    let mut israel_options = vec!["All".to_owned()];
    israel_options.extend(israel_groups.iter().cloned());
    let mut lists = vec![
        json!({
            "type": "tv", "id": LIVE_ISRAEL, "name": "Israel · Live TV",
            "extra": [{"name": "skip"}, {"name": "genre", "options": israel_options}, {"name": "search"}]
        }),
        json!({"type": "tv", "id": LIVE_ISRAEL_NEWS, "name": "Israel · News", "extra": [{"name": "skip"}, {"name": "search"}]}),
        json!({"type": "tv", "id": LIVE_WORLD_NEWS, "name": "World news", "extra": [{"name": "skip"}, {"name": "search"}]}),
        json!({
            "type": "tv", "id": LIBRARY, "name": "All channels",
            "extra": [{"name": "skip"}, {"name": "genre", "options": all_groups(feed)}, {"name": "search"}]
        }),
    ];
    for country in &feed.countries {
        if country.code == "IL" {
            continue;
        }
        let mut options = vec!["All".to_owned()];
        options.extend(country.groups.iter().cloned());
        lists.push(json!({
            "type": "tv", "id": format!("opentv-live-{}", country.slug), "name": country.name,
            "extra": [{"name": "genre", "isRequired": true, "options": options}, {"name": "skip"}]
        }));
    }
    lists
}

pub(crate) fn manifest() -> Value {
    json!({
        "id": ID, "version": VERSION, "name": "OpenTV Live",
        "description": "Free live TV from Israel and around the world: all Israeli news and general channels, Jewish and Israel-related channels from abroad, world news, and live TV from more countries. Public, free-to-air and ad-supported streams — no subscription, no account.",
        "logo": LOGO,
        "types": ["tv"], "idPrefixes": ["opentv:"],
        "resources": [
            "catalog",
            {"name": "meta", "types": ["tv"], "idPrefixes": ["opentv:"]},
            {"name": "stream", "types": ["tv"], "idPrefixes": ["opentv:"]}
        ],
        "catalogs": catalogs(),
        "behaviorHints": {"configurable": false}
    })
}

/// "genre=News&skip=0", or wholly percent-encoded ("genre%3DNews%26skip%3D0"). Values may be percent-encoded.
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

fn preview(channel: &Channel, group_genre: bool) -> Value {
    let mut out = json!({
        "id": format!("{PREFIX}{}", channel.id), "type": "tv", "name": channel.name,
        "posterShape": "square", "behaviorHints": {"isLive": true}
    });
    if web(&channel.logo) {
        out["poster"] = json!(channel.logo);
        out["logo"] = json!(channel.logo);
    }
    out["genres"] = json!([if group_genre { channel.group.as_str() } else { channel.country_name.as_str() }]);
    out
}

fn searchable(channel: &Channel) -> String {
    format!(
        "{} {} {} {} {}",
        channel.name,
        channel.group,
        channel.country_name,
        channel.origin_country.as_deref().unwrap_or_default(),
        channel.quality
    )
    .to_lowercase()
}

fn catalog(catalog_id: &str, extra: &HashMap<String, String>) -> Value {
    let feed = feed();
    let search = extra.get("search").map(|value| value.trim().to_lowercase()).unwrap_or_default();
    let skip = extra.get("skip").and_then(|value| value.parse::<usize>().ok()).unwrap_or(0).min(1_000_000);
    let genre = extra.get("genre").map(String::as_str).unwrap_or_default();
    let genre = if genre.eq_ignore_ascii_case("all") { "" } else { genre };

    let (mut pool, group_genre) = if catalog_id == LIVE_ISRAEL {
        (feed.channels.iter().filter(|ch| ch.country == "IL").collect::<Vec<_>>(), true)
    } else if catalog_id == LIVE_ISRAEL_NEWS {
        (feed.channels.iter().filter(|ch| ch.country == "IL" && ch.group == "News").collect::<Vec<_>>(), true)
    } else if catalog_id == LIVE_WORLD_NEWS {
        (feed.channels.iter().filter(|ch| ch.group == "News").collect::<Vec<_>>(), false)
    } else if catalog_id == LIBRARY {
        (feed.channels.iter().collect::<Vec<_>>(), false)
    } else if let Some(slug) = catalog_id.strip_prefix("opentv-live-") {
        let Some(country) = feed.countries.iter().find(|country| country.code != "IL" && country.slug == slug) else {
            return json!({"metas": []});
        };
        (feed.channels.iter().filter(|ch| ch.country == country.code).collect::<Vec<_>>(), true)
    } else {
        return json!({"metas": []});
    };

    if catalog_id != LIVE_ISRAEL_NEWS && catalog_id != LIVE_WORLD_NEWS && !genre.is_empty() {
        pool.retain(|ch| ch.group == genre);
    }
    if !search.is_empty() {
        pool.retain(|ch| searchable(ch).contains(&search));
    }
    let metas: Vec<Value> = pool.into_iter().skip(skip).take(PAGE).map(|ch| preview(ch, group_genre)).collect();
    json!({"metas": metas})
}

fn clock(ms: i64) -> String {
    Local.timestamp_opt(ms / 1000, 0).single().map(|time| time.format("%H:%M").to_string()).unwrap_or_default()
}

/// What runs on the channel, in words — the same shape the IPTV add-on uses for its guide:
/// "Now, until HH:MM: …" and "Next, at HH:MM: …".
fn guide(channel: &Channel, feed: &Feed) -> String {
    let now = chrono::Utc::now().timestamp_millis();
    if let Some(shows) = feed.epg.get(&channel.id) {
        let mut out = String::new();
        if let Some((_, end, title, about)) = shows.iter().find(|(start, end, ..)| *start <= now && now < *end) {
            out = format!("Now, until {}: {title}", clock(*end));
            if !about.is_empty() {
                out = format!("{out}\n{about}");
            }
        }
        if let Some((start, _, title, _)) = shows.iter().find(|(start, ..)| *start > now) {
            let gap = if out.is_empty() { "" } else { "\n\n" };
            out = format!("{out}{gap}Next, at {}: {title}", clock(*start));
        }
        if !out.is_empty() {
            return format!("{out}\n\n{} · {} · free live stream on OpenTV", channel.group, channel.country_name);
        }
    }
    let quality = if channel.quality.is_empty() { "Live" } else { channel.quality.as_str() };
    if channel.related {
        if let Some(origin) = &channel.origin_country {
            if origin != &channel.country_name {
                return format!(
                    "Live: {} · {} · {} · from {origin}.\n{quality} stream, free on OpenTV. No programme guide for this channel yet.",
                    channel.name, channel.group, channel.country_name
                );
            }
        }
    }
    format!(
        "Live from {} · {}.\n{quality} stream, free on OpenTV. No programme guide for this channel yet.",
        channel.country_name, channel.group
    )
}

fn meta(full_id: &str) -> Result<Value, Refusal> {
    let Some(cid) = full_id.strip_prefix(PREFIX) else { return Err(Refusal::NotThere) };
    let feed = feed();
    let Some(channel) = feed.channels.iter().find(|ch| ch.id == cid) else { return Err(Refusal::NotThere) };
    let mut out = preview(channel, true);
    let mut genres = vec![channel.group.clone(), channel.country_name.clone()];
    if channel.related {
        if let Some(origin) = &channel.origin_country {
            if !genres.contains(origin) {
                genres.push(origin.clone());
            }
        }
    }
    out["genres"] = json!(genres);
    out["description"] = json!(guide(channel, feed));
    out["behaviorHints"] = json!({"defaultVideoId": full_id, "isLive": true});
    Ok(json!({"meta": out}))
}

/// The channel's own HLS address, with the headers its broadcaster expects. The player fetches it directly.
fn stream(full_id: &str) -> Value {
    let Some(cid) = full_id.strip_prefix(PREFIX) else { return json!({"streams": []}) };
    let feed = feed();
    let Some(channel) = feed.channels.iter().find(|ch| ch.id == cid) else { return json!({"streams": []}) };

    let default_agent = if feed.default_user_agent.is_empty() { "Mozilla/5.0".to_owned() } else { feed.default_user_agent.clone() };
    let mut request_headers = serde_json::Map::new();
    request_headers.insert("User-Agent".to_owned(), json!(channel.headers.get("User-Agent").cloned().unwrap_or(default_agent)));
    if let Some(referer) = channel.headers.get("Referer") {
        request_headers.insert("Referer".to_owned(), json!(referer));
    }

    let quality = if channel.quality.is_empty() { "Live" } else { channel.quality.as_str() };
    let mut where_ = channel.country_name.clone();
    if channel.related {
        if let Some(origin) = &channel.origin_country {
            if origin != "Israel" && origin != &channel.country_name {
                where_ = format!("{where_} · from {origin}");
            }
        }
    }
    let description = format!("{quality}  ·  HLS\n{}  ·  {where_}", channel.group);
    json!({"streams": [{
        "name": "OpenTV",
        "description": description,
        "url": channel.url,
        "behaviorHints": {"notWebReady": true, "proxyHeaders": {"request": request_headers}}
    }]})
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
            if kind != "tv" {
                return Ok(json!({"metas": []}));
            }
            let raw = parts.get(3).map(String::as_str).unwrap_or_default();
            Ok(catalog(&part(2), &parse_extra(raw)))
        }
        "meta" => {
            if kind != "tv" {
                return Err(Refusal::NotThere);
            }
            meta(&part(2))
        }
        "stream" => {
            if kind != "tv" {
                return Ok(json!({"streams": []}));
            }
            Ok(stream(&part(2)))
        }
        _ => Err(Refusal::NotThere),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bundled_feed_is_sound() {
        let feed = feed();
        assert!(feed.channels.len() > 500, "{} channels", feed.channels.len());
        assert!(feed.channels.iter().any(|ch| ch.id == "Kan11.il" && ch.country == "IL"));
        assert!(feed.channels.iter().any(|ch| ch.id == "ILTV.il" && ch.related));
        assert!(feed.channels.iter().all(|ch| web(&ch.url)));
        let israel = feed.countries.iter().find(|c| c.code == "IL").unwrap();
        assert!(israel.groups.contains(&"News".to_owned()) && israel.groups.contains(&"Jewish Life".to_owned()));
        assert!(feed.countries.iter().any(|c| c.code == "US"));
        assert!(feed.epg.get("Kan11.il").is_some_and(|shows| !shows.is_empty()));
    }

    #[test]
    fn requests_split_like_the_iptv_addons() {
        let asked = format!("{BASE}catalog/tv/opentv-live-israel/genre=a%2Fb&skip=100.json");
        assert_eq!(request(&asked).unwrap(), ["catalog", "tv", "opentv-live-israel", "genre=a%2Fb&skip=100"]);
        assert_eq!(parse_extra("genre=a%2Fb&skip=100").get("genre").map(String::as_str), Some("a/b"));
        assert_eq!(parse_extra("genre%3DNews%26skip%3D0").get("skip").map(String::as_str), Some("0"));
        assert_eq!(request(&format!("{BASE}manifest.json")).unwrap(), ["manifest"]);
        for other in ["https://opentv.streamdl.invalid/x", "https://iptv.streamdl.invalid/e30/manifest.json", "https://a.example/x/manifest.json"] {
            assert!(request(&other).is_none(), "{other}");
        }
        assert!(is_ours(&format!("{BASE}manifest.json")) && !is_ours("https://a.example/manifest.json"));
        assert_eq!(manifest_url().as_str(), format!("{BASE}manifest.json"));
    }
}
