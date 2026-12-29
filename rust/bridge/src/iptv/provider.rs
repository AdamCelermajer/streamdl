//! Asks the server of a subscription (the "Xtream codes" API): the account, the lists, the details of a title, the guide.
//! Its answers are written by many programs: numbers come as texts, lists as objects, and some of it is broken.
//!
//! An address holds the login: none gets into an error or the log.

use std::path::Path;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use bytes::Bytes;
use serde::de::{Deserialize, Deserializer, IgnoredAny, MapAccess, SeqAccess, Visitor};
use serde_json::Value;

use super::login::Login;
use super::names;
use super::shelf::{Filler, Item, Shelf};
use super::Kind;
use crate::stremio::net_reason;

/// Many servers answer only what calls itself a player they know.
pub(super) const AGENT: &str = "IPTVSmartersPro";
/// A server puts a list of a hundred thousand films together before it sends the first of it.
const LIST_BEGINS: Duration = Duration::from_secs(120);
const LIST_GOES_ON: Duration = Duration::from_secs(60);
const ANSWER: Duration = Duration::from_secs(30);
/// The largest answer that is read whole, and the largest entry of a list.
const MOST: usize = 32 * 1024 * 1024;
const ENTRY_MOST: usize = 1024 * 1024;

/// Why the server gave nothing.
#[derive(Debug, PartialEq)]
pub(super) enum Fault {
    /// It does not know this login.
    Login,
    /// It is something else than an IPTV server.
    Stranger,
    /// In words, as they go on after "...: ".
    Other(String),
}

impl Fault {
    pub fn text(self) -> String {
        match self {
            Fault::Login => "the username or the password is not correct".to_owned(),
            Fault::Stranger => "this is not the address of an IPTV server".to_owned(),
            Fault::Other(reason) => reason,
        }
    }
}

fn other(reason: impl ToString) -> Fault {
    Fault::Other(reason.to_string())
}

pub(super) struct Provider<'a> {
    pub http: &'a reqwest::Client,
    pub login: &'a Login,
}

/// What the server says of the subscription.
#[derive(Clone, Debug, Default, PartialEq, serde::Serialize, serde::Deserialize)]
pub(super) struct Account {
    /// "Active", "Expired", ...
    pub status: String,
    /// In seconds since 1970. 0: it does not end, or that is not said.
    pub ends: i64,
    /// Channels do not come as MPEG-TS, only as HLS.
    pub only_hls: bool,
}

impl Account {
    pub fn runs(&self) -> bool {
        ["", "active", "trial"].contains(&self.status.to_ascii_lowercase().as_str())
    }
}

#[derive(Debug, Default)]
pub(super) struct Details {
    pub plot: String,
    pub cast: String,
    pub director: String,
    pub genre: String,
    pub year: i32,
    pub backdrop: String,
    pub poster: String,
    pub rating: f64,
    pub seconds: i64,
    pub tmdb: i64,
    pub episodes: Vec<Episode>,
}

#[derive(Debug)]
pub(super) struct Episode {
    pub id: i64,
    pub season: i64,
    pub num: i64,
    pub title: String,
    pub plot: String,
    pub image: String,
    pub ext: String,
}

/// In the guide of a channel. The times are in seconds since 1970.
#[derive(Debug, PartialEq)]
pub(super) struct Show {
    pub start: i64,
    pub end: i64,
    pub title: String,
    pub about: String,
}

/// What came of asking for a list.
pub(super) enum Loaded {
    Whole(Shelf),
    /// It broke off.
    Part(Shelf),
}

impl Provider<'_> {
    async fn open(&self, action: &str, begins: Duration) -> Result<reqwest::Response, Fault> {
        let asked = self.http.get(self.login.api(action)).header(reqwest::header::USER_AGENT, AGENT).send();
        let answer = tokio::time::timeout(begins, asked).await.map_err(|_| other("the server did not answer in time"))?.map_err(|e| other(net_reason(e)))?;
        match answer.status().as_u16() {
            200..=299 => Ok(answer),
            401 | 403 => Err(Fault::Login),
            404 | 410 => Err(Fault::Stranger),
            code => Err(other(format!("the server answered with error {code}"))),
        }
    }

    async fn json(&self, action: &str, wait: Duration) -> Result<Value, Fault> {
        let read = async {
            let mut answer = self.open(action, wait).await?;
            let mut all = Vec::new();
            while let Some(piece) = answer.chunk().await.map_err(|e| other(net_reason(e)))? {
                all.extend_from_slice(&piece);
                if all.len() > MOST {
                    return Err(other("the answer of the server is too large"));
                }
            }
            serde_json::from_slice(&all).or_else(|_| serde_json::from_str(&String::from_utf8_lossy(&all))).map_err(|_| Fault::Stranger)
        };
        tokio::time::timeout(wait, read).await.map_err(|_| other("the server did not answer in time"))?
    }

    pub async fn account(&self) -> Result<Account, Fault> {
        let answer = self.json("", ANSWER).await?;
        if !answer.is_object() {
            return Err(Fault::Stranger);
        }
        let info = &answer["user_info"];
        if number(&pick(info, &["auth"])) != 1 {
            return Err(if info.is_object() || answer.get("server_info").is_some() { Fault::Login } else { Fault::Stranger });
        }
        let formats = info["allowed_output_formats"].as_array().filter(|list| !list.is_empty());
        Ok(Account {
            status: pick(info, &["status"]),
            ends: number(&pick(info, &["exp_date"])),
            only_hls: formats.is_some_and(|list| !list.iter().any(|format| format == "ts")),
        })
    }

    /// Ids and names, in the server's order.
    async fn cats(&self, kind: Kind) -> Result<Vec<(String, String)>, Fault> {
        let action = match kind {
            Kind::Live => "get_live_categories",
            Kind::Movie => "get_vod_categories",
            Kind::Series => "get_series_categories",
        };
        let list = self.json(action, LIST_BEGINS).await?;
        let cats = list.as_array().into_iter().flatten().map(|cat| (pick(cat, &["category_id"]), pick(cat, &["category_name"])));
        Ok(cats.filter(|(id, _)| !id.is_empty()).collect())
    }

    /// Downloads one list into a new file. `seen` hears how many there are so far.
    pub async fn load(&self, kind: Kind, dir: &Path, key: &str, made: i64, seen: impl Fn(u32) + Send + 'static) -> Result<Loaded, Fault> {
        let cats = self.cats(kind).await?;
        let action = match kind {
            Kind::Live => "get_live_streams",
            Kind::Movie => "get_vod_streams",
            Kind::Series => "get_series",
        };
        let mut answer = self.open(action, LIST_BEGINS).await?;
        let (send, mut pieces) = tokio::sync::mpsc::channel::<Bytes>(8);
        let (dir, key) = (dir.to_owned(), key.to_owned());
        // Reading and writing the entries is work for a thread of its own.
        let written = tokio::task::spawn_blocking(move || {
            let mut filler = Filler::new(&dir, &key, kind)?;
            let mut entries = Entries::default();
            while let Some(piece) = pieces.blocking_recv() {
                let before = filler.count;
                entries.feed(&piece, |entry| read_item(entry).map_or(Ok(()), |it| filler.add(&it)))?;
                if filler.count / 500 != before / 500 {
                    seen(filler.count);
                }
            }
            let shelf = filler.finish(&dir, &key, &cats, made)?;
            seen(shelf.count);
            Ok::<_, Box<dyn std::error::Error + Send + Sync>>((shelf, entries.whole()))
        });
        let mut broken = false;
        loop {
            match tokio::time::timeout(LIST_GOES_ON, answer.chunk()).await {
                Ok(Ok(Some(piece))) => {
                    if send.send(piece).await.is_err() {
                        break; // (The writer stopped: it says why.)
                    }
                }
                Ok(Ok(None)) => break,
                Ok(Err(_)) | Err(_) => {
                    broken = true;
                    break;
                }
            }
        }
        drop(send);
        let (shelf, whole) = written.await.map_err(other)?.map_err(|e| other(format!("the lists could not be saved ({e})")))?;
        Ok(if whole && !broken { Loaded::Whole(shelf) } else { Loaded::Part(shelf) })
    }

    pub async fn details(&self, kind: Kind, id: i64) -> Result<Details, Fault> {
        let action = if kind == Kind::Series { format!("get_series_info&series_id={id}") } else { format!("get_vod_info&vod_id={id}") };
        let answer = self.json(&action, ANSWER).await?;
        let info = &answer["info"];
        let mut details = Details {
            plot: pick(info, &["plot", "description", "overview"]),
            cast: pick(info, &["cast", "actors"]),
            director: pick(info, &["director"]),
            genre: pick(info, &["genre"]),
            year: names::year(&pick(info, &["releasedate", "releaseDate", "release_date", "year"])),
            backdrop: pick(info, &["backdrop_path", "backdrop"]),
            poster: pick(info, &["movie_image", "cover_big", "cover"]),
            rating: pick(info, &["rating"]).parse().unwrap_or(0.0),
            seconds: seconds(info),
            tmdb: number(&pick(info, &["tmdb_id", "tmdb"])),
            episodes: Vec::new(),
        };
        match &answer["episodes"] {
            Value::Object(seasons) => seasons.iter().for_each(|(season, list)| episodes(list, number(season), &mut details.episodes)),
            Value::Array(seasons) => seasons.iter().enumerate().for_each(|(i, list)| episodes(list, i as i64 + 1, &mut details.episodes)),
            _ => {}
        }
        details.episodes.sort_by_key(|e| (e.season, e.num));
        Ok(details)
    }

    /// What runs on a channel now and next.
    pub async fn guide(&self, id: i64) -> Result<Vec<Show>, Fault> {
        let answer = self.json(&format!("get_short_epg&stream_id={id}&limit=6"), Duration::from_secs(10)).await?;
        let shows = answer["epg_listings"].as_array().into_iter().flatten().map(|show| Show {
            start: number(&pick(show, &["start_timestamp"])),
            end: number(&pick(show, &["stop_timestamp"])),
            title: unpacked(&pick(show, &["title"])),
            about: unpacked(&pick(show, &["description"])),
        });
        let mut shows: Vec<Show> = shows.filter(|show| show.end > show.start && !show.title.is_empty()).collect();
        shows.sort_by_key(|show| show.start);
        Ok(shows)
    }
}

// ---- lists ----------------------------------------------------------------------------------

/// Finds the entries of a list in the pieces it comes in, whether it is `[{...}, {...}]` or `{"1": {...}, "2": {...}}`.
/// Each is read by itself: a broken one costs no other.
#[derive(Default)]
struct Entries {
    entry: Vec<u8>,
    depth: usize,
    begun: bool,
    in_text: bool,
    escaped: bool,
}

impl Entries {
    fn feed<E>(&mut self, piece: &[u8], mut each: impl FnMut(&[u8]) -> Result<(), E>) -> Result<(), E> {
        // Where the part of the piece begins that belongs to an entry.
        let mut from = 0;
        for (i, &c) in piece.iter().enumerate() {
            if self.in_text {
                if self.escaped {
                    self.escaped = false;
                } else if c == b'\\' {
                    self.escaped = true;
                } else if c == b'"' {
                    self.in_text = false;
                }
                continue;
            }
            match c {
                b'"' => self.in_text = true,
                b'[' | b'{' => {
                    if self.depth == 1 && c == b'{' {
                        self.entry.clear();
                        from = i;
                    }
                    self.begun = true;
                    self.depth += 1;
                }
                b']' | b'}' => {
                    self.depth = self.depth.saturating_sub(1);
                    if self.depth == 1 && c == b'}' {
                        self.entry.extend_from_slice(&piece[from..=i]);
                        each(&self.entry)?;
                        self.entry.clear();
                        from = i + 1;
                    }
                }
                _ => {}
            }
        }
        if self.depth > 1 && self.entry.len() < ENTRY_MOST {
            self.entry.extend_from_slice(&piece[from..]);
        }
        Ok(())
    }

    /// The list was there to its end.
    fn whole(&self) -> bool {
        self.begun && self.depth == 0
    }
}

/// None: it is not one that can be shown.
fn read_item(entry: &[u8]) -> Option<Item> {
    let Entry(it) = serde_json::from_slice(entry).or_else(|_| serde_json::from_str(&String::from_utf8_lossy(entry))).ok()?;
    (it.id > 0 && !it.name.is_empty()).then_some(it)
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "snake_case")]
enum Field {
    #[serde(alias = "series_id")]
    StreamId,
    Name,
    #[serde(alias = "cover")]
    StreamIcon,
    #[serde(alias = "category_ids")]
    CategoryId,
    Num,
    #[serde(alias = "last_modified")]
    Added,
    Rating,
    ContainerExtension,
    #[serde(alias = "tmdb_id")]
    Tmdb,
    #[serde(alias = "releaseDate", alias = "releasedate", alias = "release_date")]
    Year,
    #[serde(other)]
    Other,
}

struct Entry(Item);

impl<'de> Deserialize<'de> for Entry {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Entry, D::Error> {
        struct Read;
        impl<'de> Visitor<'de> for Read {
            type Value = Entry;
            fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
                f.write_str("an entry")
            }
            fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<Entry, M::Error> {
                let mut it = Item::default();
                while let Some(field) = map.next_key::<Field>()? {
                    if let Field::Other = field {
                        map.next_value::<IgnoredAny>()?;
                        continue;
                    }
                    let Loose(text) = map.next_value()?;
                    if text.is_empty() {
                        continue;
                    }
                    match field {
                        Field::StreamId => it.id = number(&text),
                        Field::Name => it.name = text,
                        Field::StreamIcon => it.icon = text,
                        Field::CategoryId if it.cat.is_empty() => it.cat = text,
                        Field::Num => it.num = number(&text),
                        Field::Added => it.added = it.added.max(number(&text)),
                        Field::Rating => it.rating = text.parse().unwrap_or(0.0),
                        Field::ContainerExtension => it.ext = text,
                        Field::Tmdb => it.tmdb = number(&text),
                        Field::Year => it.year = Some(names::year(&text)).filter(|&year| year > 0).unwrap_or(it.year),
                        Field::CategoryId | Field::Other => {}
                    }
                }
                Ok(Entry(it))
            }
        }
        d.deserialize_map(Read)
    }
}

/// A value as text, whatever it was: of a list the first one, "" for nothing.
struct Loose(String);

impl<'de> Deserialize<'de> for Loose {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Loose, D::Error> {
        struct Read;
        impl<'de> Visitor<'de> for Read {
            type Value = Loose;
            fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
                f.write_str("a value")
            }
            fn visit_str<E>(self, v: &str) -> Result<Loose, E> {
                Ok(Loose(v.trim().to_owned()))
            }
            fn visit_i64<E>(self, v: i64) -> Result<Loose, E> {
                Ok(Loose(v.to_string()))
            }
            fn visit_u64<E>(self, v: u64) -> Result<Loose, E> {
                Ok(Loose(v.to_string()))
            }
            fn visit_f64<E>(self, v: f64) -> Result<Loose, E> {
                Ok(Loose(v.to_string()))
            }
            fn visit_bool<E>(self, v: bool) -> Result<Loose, E> {
                Ok(Loose(u8::from(v).to_string()))
            }
            fn visit_unit<E>(self) -> Result<Loose, E> {
                Ok(Loose(String::new()))
            }
            fn visit_seq<S: SeqAccess<'de>>(self, mut seq: S) -> Result<Loose, S::Error> {
                let mut first = String::new();
                while let Some(Loose(text)) = seq.next_element()? {
                    if first.is_empty() {
                        first = text;
                    }
                }
                Ok(Loose(first))
            }
            fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<Loose, M::Error> {
                while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
                Ok(Loose(String::new()))
            }
        }
        d.deserialize_any(Read)
    }
}

// ---- values ---------------------------------------------------------------------------------

/// The first of these that says something; of a list its first entry.
fn pick(of: &Value, names: &[&str]) -> String {
    let text = |value: &Value| match value {
        Value::String(text) => text.trim().to_owned(),
        Value::Number(number) => number.to_string(),
        Value::Bool(yes) => u8::from(*yes).to_string(),
        _ => String::new(),
    };
    let values = names.iter().filter_map(|name| of.get(name)).map(|value| match value {
        Value::Array(list) => list.first().map(text).unwrap_or_default(),
        value => text(value),
    });
    values.into_iter().find(|text| !text.is_empty() && text != "null").unwrap_or_default()
}

pub(super) fn number(text: &str) -> i64 {
    text.parse().unwrap_or_else(|_| text.parse::<f64>().map_or(0, |number| number as i64))
}

fn seconds(info: &Value) -> i64 {
    let exact = number(&pick(info, &["duration_secs"]));
    if exact > 0 {
        return exact;
    }
    let clock: Vec<i64> = pick(info, &["duration"]).split(':').map(number).collect();
    match clock[..] {
        [hours, minutes, seconds] => hours * 3600 + minutes * 60 + seconds,
        _ => number(&pick(info, &["episode_run_time", "runtime"])) * 60,
    }
}

fn episodes(list: &Value, season: i64, out: &mut Vec<Episode>) {
    for (i, one) in list.as_array().into_iter().flatten().enumerate() {
        let or = |value: i64, other: i64| if value > 0 { value } else { other };
        let id = number(&pick(one, &["id"]));
        if id <= 0 {
            continue;
        }
        let (info, num) = (&one["info"], or(number(&pick(one, &["episode_num"])), i as i64 + 1));
        out.push(Episode {
            id,
            season: or(number(&pick(one, &["season"])), season),
            num,
            title: episode_title(&pick(one, &["title"]), num),
            plot: pick(info, &["plot", "overview"]),
            image: pick(info, &["movie_image", "cover_big"]),
            ext: pick(one, &["container_extension"]),
        });
    }
}

/// Servers usually send "Show - S01E02 - Real Title": only the real title.
fn episode_title(title: &str, num: i64) -> String {
    let title = title.rsplit_once(" - ").map(|(_, title)| title).filter(|title| !title.is_empty()).unwrap_or(title);
    let low = title.to_ascii_lowercase();
    let figures = |text: &str| !text.is_empty() && text.bytes().all(|c| c.is_ascii_digit());
    let only_number = low.strip_prefix('s').and_then(|rest| rest.split_once('e')).is_some_and(|(s, e)| figures(s.trim_ascii_end()) && figures(e))
        || low.strip_prefix("episode ").is_some_and(figures);
    if title.is_empty() || figures(title) || only_number { format!("Episode {num}") } else { title.to_owned() }
}

/// The guide's texts come in base64.
fn unpacked(text: &str) -> String {
    let bytes = STANDARD.decode(text.replace(['\n', '\r'], "")).ok();
    bytes.map_or_else(|| text.to_owned(), |bytes| String::from_utf8_lossy(&bytes).trim().to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entries(pieces: &[&[u8]]) -> (Vec<Item>, bool) {
        let (mut entries, mut out) = (Entries::default(), Vec::new());
        for piece in pieces {
            entries.feed(piece, |entry| Ok::<_, ()>(out.extend(read_item(entry)))).unwrap();
        }
        (out, entries.whole())
    }

    #[test]
    fn a_list_is_read_in_any_pieces_and_a_broken_entry_costs_no_other() {
        let list = br#"[{"num":1,"name":"EN - A \"}{\" (2024)","stream_id":"7","category_ids":[3,4],"rating":"7.5","added":"5","extra":{"a":[{"b":1}]}},
            {"name":"lone \ud83d half","stream_id":8},{"name":"no id"},{"name":"C\u00e9","series_id":9.0,"category_id":"2","tmdb":null,"tmdb_id":693134,"releaseDate":"2008-01-20","cover":["x","y"]}]"#;
        let (whole, ended) = entries(&[list]);
        assert!(ended);
        assert_eq!(whole.iter().map(|it| it.id).collect::<Vec<_>>(), [7, 9]);
        assert_eq!((whole[0].name.as_str(), whole[0].cat.as_str(), whole[0].rating, whole[0].added), ("EN - A \"}{\" (2024)", "3", 7.5, 5));
        assert_eq!((whole[1].name.as_str(), whole[1].tmdb, whole[1].year, whole[1].icon.as_str()), ("Cé", 693134, 2008, "x"));
        for size in [1, 2, 3, 7, 64] {
            assert_eq!(entries(&list.chunks(size).collect::<Vec<_>>()), (whole.clone(), true), "in pieces of {size}");
        }
        // As an object, and one that breaks off.
        assert_eq!(entries(&[br#"{"1":{"name":"A","stream_id":1},"2":{"name":"B","stream_id":2}}"#]).0.len(), 2);
        assert_eq!(entries(&[br#"[{"name":"A","stream_id":1},{"name":"B","#]).0.len(), 1);
        assert!(!entries(&[br#"[{"name":"A","stream_id":1},{"name":"B","#]).1);
        assert!(!entries(&[b""]).1);
        assert!(entries(&[b"[]"]).1);
        // Not UTF-8.
        assert_eq!(entries(&[b"[{\"name\":\"A\xff\",\"stream_id\":1}]"]).0[0].name, "A\u{fffd}");
    }

    #[test]
    fn values_come_in_many_ways() {
        let info = serde_json::json!({"a": null, "b": "null", "c": [], "d": ["", "x"], "e": [" y "], "f": 8.5, "duration": "01:02:03"});
        assert_eq!(pick(&info, &["a", "b", "c", "d", "e", "f"]), "y");
        assert_eq!(pick(&info, &["f"]), "8.5");
        assert_eq!(seconds(&info), 3723);
        assert_eq!(seconds(&serde_json::json!({"runtime": "90"})), 5400);
        assert_eq!((number("12"), number("12.9"), number("x"), number("")), (12, 12, 0, 0));
        for (title, shown) in [("Show - S01E02 - Real", "Real"), ("Show - S01E02", "Episode 2"), ("s1 e2", "Episode 2"), ("Episode 12", "Episode 2"), ("7", "Episode 2"), ("", "Episode 2"), ("Say 7", "Say 7")] {
            assert_eq!(episode_title(title, 2), shown, "{title}");
        }
        assert_eq!(unpacked("SGVsbG8="), "Hello");
        assert_eq!(unpacked("Not base64!"), "Not base64!");
    }
}
