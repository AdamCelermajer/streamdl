//! stremio-core types -> the bridge's records (`crate::types`).

use std::collections::HashMap;

use chrono::{DateTime, SecondsFormat, Utc};
use stremio_core::types::addon::Descriptor;
use stremio_core::types::library::LibraryItem as CoreLibraryItem;
use stremio_core::types::profile::Auth;
use stremio_core::types::resource::{
    Link, MetaItem, MetaItemPreview, PosterShape as CorePosterShape, Stream, StreamSource as CoreStreamSource,
    Subtitles, Video as CoreVideo,
};
use url::Url;

use super::{addons, links};
use crate::types::*;

pub fn iso(t: &DateTime<Utc>) -> String {
    t.to_rfc3339_opts(SecondsFormat::Secs, true)
}

/// Addons send some texts HTML-escaped (Cinemeta's cast: "Judith O&apos;Dea"). Decodes the
/// entities that occur in names and descriptions, and numeric ones; anything else stays as it
/// is. One pass: "&amp;apos;" becomes "&apos;", not "'".
pub fn unescape(text: &str) -> String {
    if !text.contains('&') {
        return text.to_owned();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find('&') {
        out.push_str(&rest[..start]);
        let tail = &rest[start + 1..];
        // An entity is short: a name of at most 8 bytes, then ";".
        let decoded = tail.bytes().take(9).position(|b| b == b';').and_then(|end| Some((entity(&tail[..end])?, end)));
        match decoded {
            Some((c, end)) => {
                out.push(c);
                rest = &tail[end + 1..];
            }
            None => {
                out.push('&');
                rest = tail;
            }
        }
    }
    out.push_str(rest);
    out
}

fn entity(name: &str) -> Option<char> {
    if let Some(number) = name.strip_prefix('#') {
        let code = match number.strip_prefix(['x', 'X']) {
            Some(hex) => u32::from_str_radix(hex, 16).ok()?,
            None => number.parse::<u32>().ok()?,
        };
        return char::from_u32(code).filter(|c| !c.is_control());
    }
    Some(match name {
        "amp" => '&',
        "lt" => '<',
        "gt" => '>',
        "quot" => '"',
        "apos" => '\'',
        "nbsp" => ' ',
        "lsquo" => '\u{2018}',
        "rsquo" => '\u{2019}',
        "ldquo" => '\u{201C}',
        "rdquo" => '\u{201D}',
        "ndash" => '\u{2013}',
        "mdash" => '\u{2014}',
        "hellip" => '\u{2026}',
        _ => return None,
    })
}

fn unescaped(text: &Option<String>) -> Option<String> {
    text.as_deref().map(unescape)
}

pub fn user(auth: &Auth) -> User {
    User { id: auth.user.id.to_string(), email: auth.user.email.clone(), avatar: auth.user.avatar.clone().filter(|a| !a.is_empty()) }
}

pub fn addon(d: &Descriptor) -> Addon {
    let mut resources: Vec<String> = d.manifest.resources.iter().map(|r| r.name().to_owned()).collect();
    if !d.manifest.catalogs.is_empty() && !resources.iter().any(|r| r == "catalog") {
        resources.insert(0, "catalog".to_owned());
    }
    Addon {
        id: d.manifest.id.clone(),
        name: addons::addon_name(d),
        version: addons::clean_line(&d.manifest.version.to_string(), 30),
        description: addons::addon_description(&d.manifest),
        logo: d.manifest.logo.as_ref().and_then(addons::web_url),
        transport_url: d.transport_url.to_string(),
        types: addons::clean_words(d.manifest.types.iter().map(String::as_str)),
        resources: addons::clean_words(resources.iter().map(String::as_str)),
        official: d.flags.official,
        protected: d.flags.protected,
        host: addons::host_label(&d.transport_url),
        configure_url: addons::configure_url(d),
        configuration_required: d.manifest.behavior_hints.configuration_required,
        adult: d.manifest.behavior_hints.adult,
    }
}

pub fn poster_shape(shape: &CorePosterShape) -> PosterShape {
    match shape {
        CorePosterShape::Square => PosterShape::Square,
        CorePosterShape::Landscape => PosterShape::Landscape,
        CorePosterShape::Poster => PosterShape::Poster,
    }
}

fn links_of(links: &[Link], category: &str) -> Vec<String> {
    let mut seen = std::collections::HashSet::new();
    let names = links.iter().filter(|l| l.category.eq_ignore_ascii_case(category)).map(|l| unescape(&l.name));
    names.filter(|name| seen.insert(name.clone())).collect()
}

fn imdb_rating(links: &[Link]) -> Option<String> {
    links.iter().find(|l| l.category.eq_ignore_ascii_case("imdb")).map(|l| l.name.clone()).filter(|r| !r.is_empty())
}

pub fn meta_preview(m: &MetaItemPreview) -> MetaPreview {
    MetaPreview {
        id: m.id.clone(),
        kind: m.r#type.clone(),
        name: unescape(&m.name),
        poster: m.poster.as_ref().map(|u| u.to_string()),
        poster_shape: poster_shape(&m.poster_shape),
        background: m.background.as_ref().map(|u| u.to_string()),
        logo: m.logo.as_ref().map(|u| u.to_string()),
        description: unescaped(&m.description),
        release_info: m.release_info.clone(),
        year: m
            .release_info
            .as_deref()
            .and_then(first_year)
            .or_else(|| m.released.as_ref().and_then(|r| first_year(&r.format("%Y").to_string()))),
        imdb_rating: imdb_rating(&m.links),
        genres: links_of(&m.links, "Genres"),
    }
}

/// "2011-2019" -> 2011.
fn first_year(text: &str) -> Option<i32> {
    let digits: String = text.chars().skip_while(|c| !c.is_ascii_digit()).take_while(|c| c.is_ascii_digit()).collect();
    if digits.len() == 4 {
        digits.parse().ok().filter(|y| (1870..2200).contains(y))
    } else {
        None
    }
}

/// The videos in display order: season then episode, specials (season 0) last.
pub fn sorted_videos(meta: &MetaItem) -> Vec<&CoreVideo> {
    let mut videos: Vec<&CoreVideo> = meta.videos.iter().collect();
    videos.sort_by_key(|v| match &v.series_info {
        Some(info) => (if info.season == 0 { 1u8 } else { 0u8 }, info.season, info.episode, v.released),
        None => (2u8, 0, 0, v.released),
    });
    videos
}

/// What `request_streams` gets for a title without an episode list.
pub fn default_video_id(meta: &MetaItem) -> Option<String> {
    match &meta.preview.behavior_hints.default_video_id {
        Some(id) => Some(id.clone()),
        None if meta.videos.is_empty() => Some(meta.preview.id.clone()),
        None => None,
    }
}

pub fn meta_detail(meta: &MetaItem, item: Option<&CoreLibraryItem>) -> MetaDetail {
    let p = &meta.preview;
    let watched = item.map(|i| i.state.watched_bitfield(&meta.videos));
    let videos = sorted_videos(meta)
        .into_iter()
        .map(|v| {
            let progress = match item {
                Some(i) if i.state.video_id.as_deref() == Some(v.id.as_str()) && i.state.duration > 0 => {
                    (i.state.time_offset as f64 / i.state.duration as f64).clamp(0.0, 1.0) as f32
                }
                _ => 0.0,
            };
            Video {
                id: v.id.clone(),
                title: unescape(&v.title),
                season: v.series_info.as_ref().map(|s| s.season as i32),
                episode: v.series_info.as_ref().map(|s| s.episode as i32),
                released: v.released.as_ref().map(iso),
                overview: unescaped(&v.overview),
                thumbnail: v.thumbnail.clone(),
                watched: watched.as_ref().map(|w| w.get_video(&v.id)).unwrap_or(false),
                progress,
            }
        })
        .collect::<Vec<_>>();
    let (resume_video_id, resume_position_ms) = match item {
        Some(i) if i.state.time_offset > 0 => (i.state.video_id.clone(), i.state.time_offset as i64),
        _ => (None, 0),
    };
    let mut directors = links_of(&p.links, "Directors");
    if directors.is_empty() {
        directors = links_of(&p.links, "Director");
    }
    MetaDetail {
        id: p.id.clone(),
        kind: p.r#type.clone(),
        name: unescape(&p.name),
        poster: p.poster.as_ref().map(|u| u.to_string()),
        background: p.background.as_ref().map(|u| u.to_string()),
        logo: p.logo.as_ref().map(|u| u.to_string()),
        description: unescaped(&p.description),
        release_info: p.release_info.clone(),
        year: p
            .release_info
            .as_deref()
            .and_then(first_year)
            .or_else(|| p.released.as_ref().and_then(|r| first_year(&r.format("%Y").to_string()))),
        runtime: p.runtime.clone(),
        imdb_rating: imdb_rating(&p.links),
        genres: links_of(&p.links, "Genres"),
        cast: links_of(&p.links, "Cast"),
        directors,
        videos,
        default_video_id: default_video_id(meta),
        in_library: item.map(|i| !i.removed && !i.temp).unwrap_or(false),
        // Also of a hidden item (removed or temp): a movie that was only marked or played.
        watched: item.map(|i| i.state.times_watched > 0 || i.state.flagged_watched > 0).unwrap_or(false),
        resume_video_id,
        resume_position_ms,
        trailer_url: links::trailer_url(&p.trailer_streams),
        links: links::names(&p.links),
        imdb_url: links::imdb_url(&p.links),
        share_url: links::share_url(&p.links),
    }
}

/// "tt0944947:1:3" -> (1, 3). Only for ids shaped `<id>:<season>:<episode>` (IMDb, or a
/// prefixed id like "tmdb:1399:1:3"); "kitsu:123:4" has no season.
fn season_episode(video_id: &str) -> (Option<i32>, Option<i32>) {
    let mut parts = video_id.rsplitn(3, ':');
    let episode = parts.next().and_then(|p| p.parse::<i32>().ok());
    let season = parts.next().and_then(|p| p.parse::<i32>().ok());
    match (season, episode, parts.next()) {
        (Some(s), Some(e), Some(id)) if id.starts_with("tt") || id.contains(':') => (Some(s), Some(e)),
        _ => (None, None),
    }
}

pub fn library_item(i: &CoreLibraryItem) -> LibraryItem {
    let (season, episode) = i.state.video_id.as_deref().map(season_episode).unwrap_or((None, None));
    let progress = if i.state.duration > 0 {
        (i.state.time_offset as f64 / i.state.duration as f64).clamp(0.0, 1.0) as f32
    } else {
        0.0
    };
    LibraryItem {
        id: i.id.clone(),
        kind: i.r#type.clone(),
        name: unescape(&i.name),
        poster: i.poster.as_ref().map(|u| u.to_string()),
        poster_shape: poster_shape(&i.poster_shape),
        video_id: i.state.video_id.clone(),
        season,
        episode,
        position_ms: i.state.time_offset as i64,
        duration_ms: i.state.duration as i64,
        progress,
        last_watched: i.state.last_watched.as_ref().map(iso),
        // Known to the whole model only: `calendar::library_item`.
        new_episodes: 0,
        times_watched: i.state.times_watched as i32,
    }
}

/// Where a stream came from and which request it answers.
pub struct StreamOrigin<'a> {
    pub addon_url: &'a str,
    pub addon_name: &'a str,
    pub kind: &'a str,
    pub meta_id: &'a str,
    pub video_id: &'a str,
    /// Makes `StreamItem.id` unique within the request.
    pub id_prefix: &'a str,
    /// `Ctx::torrents_usable`.
    pub torrents: bool,
    pub external: bool,
}

pub fn stream_item(s: &Stream, index: usize, o: &StreamOrigin) -> StreamItem {
    let source = match &s.source {
        CoreStreamSource::Url { url } if matches!(url.scheme(), "http" | "https") => StreamSource::Url { url: url.to_string() },
        CoreStreamSource::Url { url } => StreamSource::Unsupported { reason: format!("{} links cannot be opened", url.scheme()) },
        CoreStreamSource::Torrent { info_hash, file_idx, announce, .. } => StreamSource::Torrent {
            info_hash: hex::encode(info_hash),
            file_idx: file_idx.map(|i| i as i32),
            trackers: announce
                .iter()
                .filter_map(|a| a.strip_prefix("tracker:").map(str::to_owned).or_else(|| (!a.starts_with("dht:")).then(|| a.clone())))
                .collect(),
        },
        // Web pages only: an addon must not make the app launch tel:, sms:, market: or another
        // app's own scheme.
        CoreStreamSource::External { external_url: Some(url), .. } if matches!(url.scheme(), "http" | "https") => {
            StreamSource::External { url: url.to_string() }
        }
        // A page of Stremio ("stremio:///detail/..."): the app has it too. Installs nothing by itself.
        CoreStreamSource::External { external_url: Some(url), .. }
            if url.scheme() == "stremio" && !matches!(addons::parse_link(url.as_str()), AppLink::Unsupported { .. }) =>
        {
            StreamSource::External { url: url.to_string() }
        }
        CoreStreamSource::External { external_url: Some(url), .. } => {
            StreamSource::Unsupported { reason: format!("{} links cannot be opened", url.scheme()) }
        }
        CoreStreamSource::PlayerFrame { player_frame_url } if matches!(player_frame_url.scheme(), "http" | "https") => {
            StreamSource::External { url: player_frame_url.to_string() }
        }
        CoreStreamSource::YouTube { yt_id } => match links::youtube_url(yt_id) {
            Some(url) => StreamSource::External { url },
            None => StreamSource::Unsupported { reason: "This YouTube video cannot be opened".to_owned() },
        },
        _ => StreamSource::Unsupported { reason: "This kind of stream is not supported".to_owned() },
    };
    let usable = match &source {
        StreamSource::Url { .. } => true,
        StreamSource::Torrent { .. } => o.torrents,
        _ => false,
    };
    let play_only = matches!(&s.source, CoreStreamSource::Url { url } if !crate::types::downloadable_address(url, o.kind, o.external));
    let hints = &s.behavior_hints;
    StreamItem {
        id: format!("{}-{}", o.id_prefix, index),
        name: s.name.clone(),
        description: s.description.clone(),
        source,
        filename: hints.filename.clone().filter(|f| !f.is_empty()),
        size_bytes: hints.video_size.map(|v| v as i64),
        headers: hints.proxy_headers.as_ref().map(|h| h.request.clone()).unwrap_or_else(HashMap::new),
        binge_group: hints.binge_group.clone(),
        addon_url: o.addon_url.to_owned(),
        addon_name: o.addon_name.to_owned(),
        kind: o.kind.to_owned(),
        meta_id: o.meta_id.to_owned(),
        video_id: o.video_id.to_owned(),
        playable: usable,
        downloadable: usable && !play_only,
        subtitles: if usable { subtitle_tracks(&s.subtitles, "s", o.addon_name) } else { Vec::new() },
    }
}

/// More than this comes with no video. (The longest real answer seen has 464, sorted by nothing: a language can be all at the end.)
const MAX_SUBTITLES: usize = 3000;

/// The subtitle files of an addon's answer. `id_prefix` makes the ids unique in the list they go to.
pub fn subtitle_tracks(files: &[Subtitles], id_prefix: &str, addon_name: &str) -> Vec<SubtitleTrack> {
    files
        .iter()
        .take(MAX_SUBTITLES)
        .enumerate()
        .filter_map(|(i, s)| {
            Some(SubtitleTrack {
                id: format!("{id_prefix}-{i}"),
                lang: s.lang.clone(),
                label: s.label.clone().filter(|l| !l.trim().is_empty()),
                url: subtitle_link(&s.url)?,
                addon_name: addon_name.to_owned(),
            })
        })
        .collect()
}

/// The player opens the link itself: only web links, never a file or another scheme. Some addons
/// send the file through the server of the Stremio desktop app
/// ("http://127.0.0.1:11470/subtitles.vtt?from=<link>"), which is not there: then the link in it.
fn subtitle_link(url: &Url) -> Option<String> {
    let web = |u: &Url| matches!(u.scheme(), "http" | "https");
    if matches!(url.host_str(), Some("127.0.0.1" | "localhost")) && url.port() == Some(11470) {
        let (_, from) = url.query_pairs().find(|(name, _)| name == "from")?;
        return Url::parse(&from).ok().filter(web).map(String::from);
    }
    web(url).then(|| url.to_string())
}

#[cfg(test)]
mod unit {
    use super::*;

    #[test]
    fn parses_years_and_episode_ids() {
        assert_eq!(first_year("2011-2019"), Some(2011));
        assert_eq!(first_year("2021-"), Some(2021));
        assert_eq!(first_year("soon"), None);
        assert_eq!(season_episode("tt0944947:1:3"), (Some(1), Some(3)));
        assert_eq!(season_episode("tt0111161"), (None, None));
        assert_eq!(season_episode("kitsu:123:4"), (None, None));
    }

    #[test]
    fn hls_downloads_need_a_video_and_an_in_process_downloader() {
        let item = |kind: &str, external, url| {
            let origin = StreamOrigin { external, addon_url: "", addon_name: "", kind, meta_id: "c", video_id: "c", id_prefix: "0", torrents: false };
            let stream = serde_json::from_value(serde_json::json!({"url": url})).unwrap();
            let item = stream_item(&stream, 0, &origin);
            assert!(item.playable);
            assert_eq!(item.downloadable, item.downloadable_url(external));
            item.downloadable
        };
        let hls = "https://a.example/master.M3U8?token=x";
        for kind in ["movie", "series", "Anime"] {
            assert!(item(kind, false, hls));
            assert!(!item(kind, true, hls));
            assert!(!item(kind, false, "https://a.example/master.mpd"));
        }
        assert!(!item("channel", false, hls));
    }

    #[test]
    fn a_playlist_is_played_but_not_downloaded() {
        let origin = StreamOrigin { external: false, addon_url: "", addon_name: "", kind: "tv", meta_id: "c", video_id: "c", id_prefix: "0", torrents: false };
        let item = |json: &str| stream_item(&serde_json::from_str::<Stream>(json).unwrap(), 0, &origin);
        let channel = item(r#"{"url":"https://a.example/live/master.m3u8?t=1","behaviorHints":{"notWebReady":true,"proxyHeaders":{"request":{"Referer":"https://a.example/"}}}}"#);
        assert!(channel.playable && !channel.downloadable);
        assert_eq!(channel.headers.get("Referer").map(String::as_str), Some("https://a.example/"));
        let episode = item(r#"{"url":"https://a.example/episode.mp3"}"#);
        assert!(episode.playable && episode.downloadable);
    }

    #[test]
    fn a_stream_brings_its_subtitles() {
        let origin = StreamOrigin { external: false, addon_url: "", addon_name: "Films", kind: "movie", meta_id: "c", video_id: "c", id_prefix: "0", torrents: false };
        let item = |json: &str| stream_item(&serde_json::from_str::<Stream>(json).unwrap(), 0, &origin);
        let files = r#"[{"id":"x","lang":"eng","label":" ","url":"https://a.example/1.srt"},{"id":"x","lang":"English","label":"SDH","url":"http://a.example/2.vtt"},
            {"id":"f","lang":"eng","url":"file:///etc/passwd"},{"id":"n","lang":"eng","url":"no link"},
            {"id":"l","lang":"pol","url":"http://127.0.0.1:11470/subtitles.vtt?from=https%3A%2F%2Fa.example%2F3.srt%3Ft%3D1"},
            {"id":"l","lang":"pol","url":"http://127.0.0.1:11470/subtitles.vtt?from=file%3A%2F%2F%2Fetc%2Fpasswd"}]"#;
        let film = item(&format!(r#"{{"url":"https://a.example/film.mkv","subtitles":{files}}}"#));
        let got: Vec<_> = film.subtitles.iter().map(|t| (t.lang.as_str(), t.label.as_deref(), t.url.as_str())).collect();
        assert_eq!(got, [
            ("eng", None, "https://a.example/1.srt"),
            ("English", Some("SDH"), "http://a.example/2.vtt"),
            ("pol", None, "https://a.example/3.srt?t=1"),
        ]);
        assert!(film.subtitles.iter().all(|t| t.addon_name == "Films"));
        let ids: std::collections::HashSet<_> = film.subtitles.iter().map(|t| &t.id).collect();
        assert_eq!(ids.len(), 3);
        // Nothing here plays it.
        assert!(item(&format!(r#"{{"externalUrl":"https://a.example/","subtitles":{files}}}"#)).subtitles.is_empty());
        assert!(item(r#"{"url":"https://a.example/film.mkv","subtitles":null}"#).subtitles.is_empty());
    }

    #[test]
    fn a_long_list_keeps_its_last_languages() {
        // The longest real answer for one film had 464 files, a language at its end.
        let files: Vec<_> = (0..500).map(|i| format!(r#"{{"id":"{i}","lang":"{}","url":"https://a.example/{i}.srt"}}"#, if i < 480 { "eng" } else { "ron" })).collect();
        let files: Vec<Subtitles> = serde_json::from_str(&format!("[{}]", files.join(","))).unwrap();
        let tracks = subtitle_tracks(&files, "a0", "Subs");
        assert_eq!((tracks.len(), tracks.iter().filter(|t| t.lang == "ron").count()), (500, 20));
    }

    #[test]
    fn html_entities_are_decoded_once() {
        assert_eq!(unescape("Judith O&apos;Dea"), "Judith O'Dea");
        assert_eq!(unescape("Tom &amp; Jerry &#39;90 &#x2014; &quot;x&quot;"), "Tom & Jerry '90 \u{2014} \"x\"");
        assert_eq!(unescape("&amp;apos; AT&T; R&D &unknown; 5 & 6 &"), "&apos; AT&T; R&D &unknown; 5 & 6 &");
        assert_eq!(unescape("Am\u{e9}lie &#233;t\u{e9} &#0; &#xZZ;"), "Am\u{e9}lie \u{e9}t\u{e9} &#0; &#xZZ;");
    }
}
