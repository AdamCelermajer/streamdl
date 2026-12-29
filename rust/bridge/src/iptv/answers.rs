//! What the addon answers: lists, details and streams in the JSON of Stremio's addon protocol.
//!
//! Films and series of the other addons' lists (by their IMDb id) are looked up in the subscription too, so that what
//! it has of them stands among the other addons' streams.

use std::sync::Arc;
use std::time::Duration;

use futures::future::join_all;
use serde_json::{json, Map, Value};

use super::login::{decoded, Login};
use super::names::{self, Match, Wanted};
use super::places;
use super::provider::{number, Details, AGENT};
use super::shelf::{Item, Shelf};
use super::{Iptv, Kind, Refusal, Subscription};

/// As the addon of the IPTV app: this one takes its place.
pub(crate) const ID: &str = "tv.iptv.player.addon";
const VERSION: &str = "3.0.0";
const PAGE: u32 = 100;
const LIBRARY: &str = "iptv-library";
/// A list of channels for each country: its name in small letters behind this. Its groups are the genres, the first of them is all of it.
const LAND: &str = "iptv-live-";
const ALL: &str = "All";
const EPISODE: &str = "iptv:episode:";
/// Where the players' lists come from: it says which title an IMDb id is.
const TITLES: &str = "https://v3-cinemeta.strem.io/meta/";
/// Of one title: versions in the answer, and how many the provider is asked about, for how long.
const VERSIONS: usize = 12;
const ASKED: usize = 6;
const PATIENCE: Duration = Duration::from_secs(6);

type Answer = Result<Value, Refusal>;

/// The groups of a country, with the ids of their categories.
type Groups<'a> = Vec<(&'a str, Vec<String>)>;

/// The countries by name with their groups; these in the provider's order.
fn lands(live: &Shelf, adult: bool) -> Vec<(&str, Groups<'_>)> {
    let mut lands: Vec<(&str, Groups)> = Vec::new();
    for cat in live.shown(adult) {
        let at = lands.iter().position(|(land, _)| places::by_name(land, &cat.place.land).is_eq()).unwrap_or_else(|| {
            lands.push((&cat.place.land, Vec::new()));
            lands.len() - 1
        });
        // (A group that calls itself as the list of all does is no list of its own.)
        let group = if cat.place.group.eq_ignore_ascii_case(ALL) { "General" } else { &cat.place.group };
        let groups = &mut lands[at].1;
        match groups.iter_mut().find(|(name, _)| *name == group) {
            Some((_, ids)) => ids.push(cat.id.clone()),
            None => groups.push((group, vec![cat.id.clone()])),
        }
    }
    lands.sort_by(|(a, _), (b, _)| places::by_name(a, b));
    lands
}

fn land_id(land: &str) -> String {
    let words: Vec<String> = names::plain(land).split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(str::to_owned).collect();
    format!("{LAND}{}", words.join("-"))
}

/// The name and the id of each category, in the provider's order. Every name is there once.
fn genres(shelf: &Shelf, adult: bool) -> Vec<(String, &str)> {
    let clean: Vec<_> = shelf.shown(adult).map(|cat| (cat, names::clean(shelf.kind, &cat.name))).collect();
    let mut out: Vec<(String, &str)> = Vec::new();
    for (cat, name) in &clean {
        let mut label = (*name).to_owned();
        if clean.iter().filter(|(_, other)| other == name).count() > 1 {
            let code = names::code(shelf.kind, &cat.name);
            label = match (code.as_str(), names::language(&code)) {
                ("", _) => format!("{name} (Untagged)"),
                ("MULTISUB", _) => format!("{name} (Multi-language)"),
                (code, "") => format!("{name} ({code})"),
                (_, language) => format!("{name} ({language})"),
            };
        }
        if out.iter().any(|(other, _)| *other == label) {
            label.clone_from(&cat.name);
        }
        if !label.is_empty() && !out.iter().any(|(other, _)| *other == label) {
            out.push((label, &cat.id));
        }
    }
    out
}

/// The lists of one kind. Without a shelf (nothing was downloaded yet): only that there are some.
pub(super) fn catalogs(kind: Kind, shelf: Option<&Shelf>, adult: bool) -> Vec<Value> {
    let list = |genres: Vec<String>| {
        let mut extra = vec![json!({"name": "skip"})];
        if !genres.is_empty() {
            extra.push(json!({"name": "genre", "options": genres}));
        }
        extra.push(json!({"name": "search"}));
        json!({"type": kind.name(), "id": LIBRARY, "name": if kind == Kind::Live { "All channels" } else { "IPTV" }, "extra": extra})
    };
    let Some(shelf) = shelf else { return vec![list(Vec::new())] };
    if shelf.shown(adult).next().is_none() {
        return Vec::new();
    }
    if kind != Kind::Live {
        return vec![list(genres(shelf, adult).into_iter().map(|(name, _)| name).collect())];
    }
    let mut out = vec![list(Vec::new())];
    out.extend(lands(shelf, adult).into_iter().map(|(land, groups)| {
        let groups = if groups.len() > 1 { groups.iter().map(|(name, _)| *name).collect() } else { Vec::new() };
        let options: Vec<&str> = std::iter::once(ALL).chain(groups).collect();
        // The genre is a must: so the start page of a player does not get a row for every country.
        json!({"type": kind.name(), "id": land_id(land), "name": land, "extra": [{"name": "genre", "isRequired": true, "options": options}, {"name": "skip"}]})
    }));
    out
}

pub(super) fn manifest(catalogs: Vec<Value>) -> Value {
    let types: Vec<&str> = Kind::ALL.iter().map(|kind| kind.name()).collect();
    json!({
        "id": ID, "version": VERSION, "name": "IPTV",
        "description": "The channels, movies and series of your IPTV subscription. What it has of a movie or an episode is also in the list of streams of that title.",
        "types": types, "idPrefixes": ["iptv:"],
        "resources": ["catalog", {"name": "meta", "types": types, "idPrefixes": ["iptv:"]}, {"name": "stream", "types": types, "idPrefixes": ["iptv:", "tt"]}],
        "catalogs": catalogs, "behaviorHints": {"configurable": true},
    })
}

/// One request. `parts`: what stands behind the login in the address.
pub(super) async fn answer(iptv: &Arc<Iptv>, sub: &Arc<Subscription>, login: &Login, parts: &[String]) -> Answer {
    let ask = Ask { iptv, sub, login };
    let part = |i: usize| parts.get(i).map(|part| decoded(part)).unwrap_or_default();
    if part(0) == "manifest" {
        let lists = Kind::ALL.iter().flat_map(|&kind| catalogs(kind, sub.shelf(kind).as_deref(), login.adult));
        return Ok(manifest(lists.collect()));
    }
    let kind = Kind::ALL.into_iter().find(|kind| kind.name() == part(1)).ok_or(Refusal::NotThere)?;
    match part(0).as_str() {
        "catalog" => {
            let raw = parts.get(3).map(String::as_str).unwrap_or_default();
            let extra = |name: &str| raw.split('&').filter_map(|pair| pair.split_once('=')).find(|(of, _)| decoded(of) == name).map(|(_, value)| decoded(value));
            ask.catalog(kind, part(2), extra("genre"), extra("search"), extra("skip").map_or(0, |skip| number(&skip).clamp(0, 10_000_000) as u32)).await
        }
        "meta" => ask.meta(kind, &part(2)).await,
        "stream" => ask.streams(kind, &part(2)).await,
        _ => Err(Refusal::NotThere),
    }
}

struct Ask<'a> {
    iptv: &'a Arc<Iptv>,
    sub: &'a Arc<Subscription>,
    login: &'a Login,
}

fn web(address: &str) -> bool {
    let start = address.get(..8).unwrap_or(address).to_ascii_lowercase();
    start.starts_with("http://") || start.starts_with("https://")
}

fn put(of: &mut Value, name: &str, text: &str) {
    if !text.is_empty() {
        of[name] = json!(text);
    }
}

fn rating(of: &mut Value, rating: f64) {
    if rating > 0.0 && rating <= 10.0 {
        of["imdbRating"] = json!(format!("{rating:.1}"));
    }
}

fn preview(kind: Kind, it: &Item) -> Value {
    let live = kind == Kind::Live;
    let mut out = json!({
        "id": format!("{}{}", kind.prefix(), it.id), "type": kind.name(),
        "name": if live { places::title(&it.name) } else { names::title(&it.name).to_owned() },
        "posterShape": if live { "square" } else { "poster" },
    });
    if web(&it.icon) {
        out["poster"] = json!(it.icon);
    }
    if !live {
        rating(&mut out, it.rating);
    }
    out
}

/// The ending of a file's name, as the provider says it.
fn ending(ext: &str) -> &str {
    if (1..=8).contains(&ext.len()) && ext.bytes().all(|c| c.is_ascii_alphanumeric()) { ext } else { "mp4" }
}

/// Only "description": to stremio-core "title" is the same field, and both together an error.
fn stream(name: &str, description: &str, url: String, binge: Option<String>) -> Value {
    let mut hints = json!({"notWebReady": true, "proxyHeaders": {"request": {"User-Agent": AGENT}}});
    if let Some(binge) = binge {
        hints["bingeGroup"] = json!(binge);
    }
    json!({"name": name, "description": description, "url": url, "behaviorHints": hints})
}

/// The lines of the picture as the name or the category says it, or 0.
fn height(label: &str) -> i32 {
    let words = label.split(|c: char| !c.is_ascii_alphanumeric() && c != '_').map(str::to_ascii_lowercase);
    let lines = words.map(|word| match word.as_str() {
        "4k" | "uhd" | "2160" | "2160p" => 2160,
        "fhd" | "1080" | "1080p" => 1080,
        "720" | "720p" => 720,
        _ => 0,
    });
    lines.max().unwrap_or(0)
}

fn clock(seconds: i64) -> String {
    use chrono::TimeZone;
    chrono::Local.timestamp_opt(seconds, 0).single().map(|time| time.format("%H:%M").to_string()).unwrap_or_default()
}

fn duration(seconds: i64) -> String {
    let minutes = ((seconds + 30) / 60).max(1);
    match (minutes / 60, minutes % 60) {
        (0, minutes) => format!("{minutes} min"),
        (hours, 0) => format!("{hours} h"),
        (hours, minutes) => format!("{hours} h {minutes} min"),
    }
}

impl Ask<'_> {
    async fn catalog(&self, kind: Kind, id: String, genre: Option<String>, search: Option<String>, skip: u32) -> Answer {
        let (shelf, adult) = (self.iptv.shelf(self.sub, kind).await?, self.login.adult);
        let land = kind == Kind::Live && id != LIBRARY;
        let metas = shelf
            .read(move |shelf| {
                let items = if land {
                    let lands = lands(shelf, adult);
                    let groups = lands.iter().find(|(land, _)| land_id(land) == id).map(|(_, groups)| groups.as_slice()).unwrap_or_default();
                    let genre = genre.filter(|genre| genre != ALL);
                    let cats: Vec<String> = groups.iter().filter(|(name, _)| genre.as_ref().is_none_or(|genre| genre == name)).flat_map(|(_, ids)| ids.clone()).collect();
                    shelf.by_name(&cats, skip as usize, PAGE as usize)?
                } else if id != LIBRARY {
                    Vec::new()
                } else if let Some(search) = search {
                    if skip > 0 { Vec::new() } else { shelf.search(&search, adult, PAGE)? }
                } else if let Some(genre) = genre {
                    match genres(shelf, adult).iter().find(|(name, _)| *name == genre) {
                        Some((_, cat)) => shelf.page(Some(cat), adult, skip, PAGE)?,
                        None => Vec::new(),
                    }
                } else {
                    shelf.page(None, adult, skip, PAGE)?
                };
                let shown = items.iter().map(|it| {
                    let mut out = preview(kind, it);
                    // Under a channel: its group in the list of a country, else its country.
                    if let Some(cat) = shelf.cat(&it.cat).filter(|_| kind == Kind::Live) {
                        out["genres"] = json!([if land { &cat.place.group } else { &cat.place.land }]);
                    }
                    out
                });
                Ok(shown.collect::<Vec<_>>())
            })
            .await?;
        Ok(json!({"metas": metas}))
    }

    async fn item(&self, kind: Kind, id: &str) -> Result<Item, Refusal> {
        let id = id.strip_prefix(kind.prefix()).map(number).filter(|&id| id > 0).ok_or(Refusal::NotThere)?;
        self.iptv.shelf(self.sub, kind).await?.read(move |shelf| shelf.item(id)).await?.ok_or(Refusal::NotThere)
    }

    async fn meta(&self, kind: Kind, id: &str) -> Answer {
        let it = self.item(kind, id).await?;
        let mut out = preview(kind, &it);
        if kind != Kind::Series {
            out["behaviorHints"] = json!({"defaultVideoId": id});
        }
        if kind == Kind::Live {
            if web(&it.icon) {
                out["logo"] = json!(it.icon);
            }
            put(&mut out, "description", &self.guide(it.id).await);
            return Ok(json!({"meta": out}));
        }
        // (Without the details it can still be played; the episodes of a series are nowhere else.)
        let details = match self.iptv.details(self.sub, kind, it.id).await {
            Err(e) if kind == Kind::Series => return Err(Refusal::Because(e)),
            details => details.unwrap_or_default(),
        };
        let words = |text: &str| text.split([',', '/']).map(str::trim).filter(|w| !w.is_empty()).take(12).map(str::to_owned).collect::<Vec<_>>();
        for (name, address) in [("poster", &details.poster), ("background", &details.backdrop)] {
            if web(address) {
                out[name] = json!(address);
            }
        }
        for (name, text) in [("genres", &details.genre), ("cast", &details.cast), ("director", &details.director)] {
            let words = words(text);
            if !words.is_empty() {
                out[name] = json!(words);
            }
        }
        put(&mut out, "description", &details.plot);
        if details.year > 0 {
            out["releaseInfo"] = json!(details.year.to_string());
        }
        rating(&mut out, details.rating);
        if kind == Kind::Movie {
            if details.seconds > 0 {
                out["runtime"] = json!(duration(details.seconds));
            }
        } else {
            out["videos"] = details
                .episodes
                .iter()
                .map(|e| {
                    let mut video = json!({"id": format!("{EPISODE}{}:{}:{}", it.id, e.id, ending(&e.ext)), "title": e.title, "season": e.season, "episode": e.num});
                    put(&mut video, "overview", &e.plot);
                    if web(&e.image) {
                        video["thumbnail"] = json!(e.image);
                    }
                    video
                })
                .collect();
        }
        Ok(json!({"meta": out}))
    }

    /// What runs on the channel, in words.
    async fn guide(&self, id: i64) -> String {
        let (shows, now) = (self.iptv.guide(self.sub, id).await, chrono::Utc::now().timestamp());
        let mut out = String::new();
        if let Some(show) = shows.iter().find(|show| show.start <= now && now < show.end) {
            out = format!("Now, until {}: {}", clock(show.end), show.title);
            if !show.about.is_empty() {
                out = format!("{out}\n{}", show.about);
            }
        }
        if let Some(show) = shows.iter().find(|show| show.start > now) {
            let gap = if out.is_empty() { "" } else { "\n\n" };
            out = format!("{out}{gap}Next, at {}: {}", clock(show.start), show.title);
        }
        out
    }

    async fn streams(&self, kind: Kind, id: &str) -> Answer {
        if id.starts_with("tt") {
            let parts: Vec<&str> = id.split(':').collect();
            return match (kind, &parts[..]) {
                (Kind::Movie, [film]) => self.known(kind, film, None).await,
                (Kind::Series, [series, season, episode]) => self.known(kind, series, Some((number(season), number(episode)))).await,
                _ => Ok(json!({"streams": []})),
            };
        }
        if let Some(episode) = id.strip_prefix(EPISODE) {
            let streams = match episode.split(':').collect::<Vec<_>>()[..] {
                [series, id, ext] if number(id) > 0 && ending(ext) == ext => {
                    vec![stream("IPTV", &ext.to_ascii_uppercase(), self.login.file("series", number(id), ext), Some(format!("iptv-{series}")))]
                }
                _ => Vec::new(),
            };
            return Ok(json!({"streams": streams}));
        }
        let it = self.item(kind, id).await?;
        let streams = match kind {
            Kind::Live => self.channel(it).await?,
            Kind::Movie => vec![stream("IPTV", &ending(&it.ext).to_ascii_uppercase(), self.login.file("movie", it.id, ending(&it.ext)), None)],
            Kind::Series => Vec::new(),
        };
        Ok(json!({"streams": streams}))
    }

    /// The channel that was asked for, then the same one in its other qualities, then in the other format.
    async fn channel(&self, it: Item) -> Result<Vec<Value>, Refusal> {
        let (adult, of) = (self.login.adult, it.clone());
        let others = self
            .iptv
            .shelf(self.sub, Kind::Live)
            .await?
            .read(move |shelf| {
                let Some(land) = shelf.cat(&of.cat).map(|cat| cat.place.land.as_str()) else { return Ok(Vec::new()) };
                let cats: Vec<String> = shelf.shown(adult).filter(|cat| cat.place.land == land).map(|cat| cat.id.clone()).collect();
                shelf.qualities(&of, &cats)
            })
            .await?;
        let (first, other) = if self.sub.only_hls() { ("m3u8", "ts") } else { ("ts", "m3u8") };
        let one = |it: &Item, format: &str| {
            let (picture, format_name) = (places::picture_words(&it.name), if format == "ts" { "MPEG-TS" } else { "HLS" });
            let says = if picture.is_empty() { format_name.to_owned() } else { format!("{picture}  \u{b7}  {format_name}") };
            stream("IPTV", &says, self.login.file("live", it.id, format), None)
        };
        let mut out = vec![one(&it, first)];
        out.extend(others.iter().filter(|other| other.id != it.id).take(VERSIONS - 1).map(|other| one(other, first)));
        out.push(one(&it, other));
        Ok(out)
    }

    /// What the subscription has of a film ("tt15239678") or an episode that other addons know by the IMDb id.
    async fn known(&self, kind: Kind, imdb: &str, episode: Option<(i64, i64)>) -> Answer {
        let none = || Ok(json!({"streams": []}));
        if !imdb.strip_prefix("tt").is_some_and(|id| (5..=10).contains(&id.len()) && id.bytes().all(|c| c.is_ascii_digit())) {
            return none();
        }
        let shelf = self.iptv.shelf(self.sub, kind).await?;
        let Some(wanted) = title_of(kind, imdb).await? else { return none() };
        let (adult, of) = (self.login.adult, wanted.clone());
        let found = shelf.read(move |shelf| shelf.matching(&of, adult)).await?;
        // An episode's number is only in the details. Of a film they are asked for where the list does not say the year.
        let mut asked: Vec<&(Item, Match)> = found.iter().filter(|(_, sure)| episode.is_some() || *sure != Match::Yes).collect();
        asked.sort_by_key(|(_, sure)| std::cmp::Reverse(*sure));
        // (Those that are known already cost nothing.)
        let mut details: std::collections::HashMap<i64, Arc<Details>> = asked.iter().filter_map(|(it, _)| Some((it.id, self.iptv.known_details(self.sub, kind, it.id)?))).collect();
        let ask = asked.into_iter().filter(|(it, _)| !details.contains_key(&it.id)).take(ASKED).map(|(it, _)| async {
            let details = tokio::time::timeout(PATIENCE, self.iptv.details(self.sub, kind, it.id)).await;
            details.ok().and_then(Result::ok).map(|details| (it.id, details))
        });
        let new = join_all(ask).await;
        details.extend(new.into_iter().flatten());
        let sure = |(it, sure): (Item, Match)| {
            let sure = match details.get(&it.id).filter(|_| sure != Match::Yes) {
                None => sure,
                Some(d) if d.tmdb > 0 && wanted.tmdb > 0 => if d.tmdb == wanted.tmdb { Match::Yes } else { Match::No },
                Some(d) => names::matches(&it.name, if it.year > 0 { it.year } else { d.year }, &wanted),
            };
            (it, sure)
        };
        let found: Vec<(Item, Match)> = found.into_iter().map(sure).collect();
        // The same title of the year before is another film, if there is one of the very year.
        let best = found.iter().map(|(_, sure)| *sure).max().unwrap_or(Match::No);
        let cat = |it: &Item| shelf.cat(&it.cat).map_or("", |cat| cat.name.as_str());
        let mut chosen: Vec<(i32, Item)> = found.into_iter().filter(|(_, sure)| *sure != Match::No && *sure == best).map(|(it, _)| (height(&format!("{} {}", it.name, cat(&it))), it)).collect();
        chosen.sort_by_key(|(height, _)| std::cmp::Reverse(*height));
        let streams = chosen.iter().filter_map(|(height, it)| {
            let (label, ext, url, binge) = match episode {
                None => (String::new(), ending(&it.ext), self.login.file("movie", it.id, ending(&it.ext)), None),
                Some((season, num)) => {
                    let e = details.get(&it.id)?.episodes.iter().find(|e| (e.season, e.num) == (season, num))?;
                    (format!("S{season} E{num}"), ending(&e.ext), self.login.file("series", e.id, ending(&e.ext)), Some(format!("iptv-{}", it.id)))
                }
            };
            let code = names::code(kind, cat(it));
            let language = names::language(if code.is_empty() { names::tag(&it.name) } else { &code });
            let ext = ext.to_ascii_uppercase();
            // The name as the provider wrote it, so that it can be seen which one it is, then what is known of the file.
            let about: Vec<&str> = [label.as_str(), language, ext.as_str()].into_iter().filter(|part| !part.is_empty()).collect();
            let name = match height {
                0 => "IPTV".to_owned(),
                2160 => "IPTV\n4K".to_owned(),
                lines => format!("IPTV\n{lines}p"),
            };
            Some(stream(&name, &format!("{}\n{}", it.name, about.join("  \u{b7}  ")), url, binge))
        });
        Ok(json!({"streams": streams.take(VERSIONS).collect::<Vec<_>>()}))
    }
}

/// The title and the year of an IMDb id. None: nobody knows it.
async fn title_of(kind: Kind, imdb: &str) -> Result<Option<Wanted>, Refusal> {
    let page = crate::stremio::page(format!("{TITLES}{}/{imdb}.json", kind.name())).await.map_err(Refusal::Because)?;
    let answer: Map<String, Value> = serde_json::from_slice(&page).unwrap_or_default();
    let Some(meta) = answer.get("meta").filter(|meta| meta["name"].as_str().is_some_and(|name| !name.is_empty())) else { return Ok(None) };
    let year = |name: &str| names::year(meta[name].as_str().unwrap_or_default());
    let tmdb = match &meta["moviedb_id"] {
        Value::String(id) => number(id),
        id => id.as_i64().unwrap_or(0),
    };
    Ok(Some(Wanted { title: meta["name"].as_str().unwrap_or_default().to_owned(), year: if year("releaseInfo") > 0 { year("releaseInfo") } else { year("released") }, tmdb }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_a_name_says_of_the_picture() {
        for (label, lines) in [("4K-EN - Dune", 2160), ("Dune FHD", 1080), ("x 2160 y", 2160), ("Dune 720p 1080p", 1080), ("Dune", 0), ("UHDX", 0), ("HD", 0)] {
            assert_eq!(height(label), lines, "{label}");
        }
        assert_eq!((duration(20), duration(3600), duration(5430)), ("1 min".to_owned(), "1 h".to_owned(), "1 h 31 min".to_owned()));
        assert_eq!((ending("mkv"), ending(""), ending("m/k"), ending("abcdefghi")), ("mkv", "mp4", "mp4", "mp4"));
        assert_eq!((land_id("France"), land_id("Bosnia & Herzegovina"), land_id("Côte d'Ivoire")), ("iptv-live-france".to_owned(), "iptv-live-bosnia-herzegovina".to_owned(), "iptv-live-cote-d-ivoire".to_owned()));
    }
}
