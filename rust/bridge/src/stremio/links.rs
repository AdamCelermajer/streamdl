//! What leads out of a title's page: its trailer, YouTube videos, and the streams that came with
//! the title itself. Nothing of YouTube is played or taken apart here (their terms forbid it):
//! a video is the address of its page, for the YouTube app or the browser.

use stremio_core::types::resource::{Link, MetaItem, Stream, StreamSource as CoreStreamSource};

use super::{addons, map};
use crate::types::{AppLink, MetaLink};

/// More than a page shows; an addon can send any number.
const NAMES_MAX: usize = 60;

/// The page of a YouTube video. None: that is not the id of one.
pub fn youtube_url(id: &str) -> Option<String> {
    let id = id.trim();
    let valid = (6..=64).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
    valid.then(|| format!("https://www.youtube.com/watch?v={id}"))
}

/// Where a trailer is watched: the first of `streams` that has an address to open.
pub fn trailer_url(streams: &[Stream]) -> Option<String> {
    streams.iter().find_map(|s| match &s.source {
        CoreStreamSource::YouTube { yt_id } => youtube_url(yt_id),
        CoreStreamSource::Url { url } => addons::web_url(url),
        CoreStreamSource::External { external_url: Some(url), .. } => addons::web_url(url),
        _ => None,
    })
}

/// The streams a title's details have for a video themselves, as stremio-core takes them: no
/// stream addon is asked for these. A YouTube channel's videos are their own stream.
pub fn own_streams(meta: &MetaItem, video_id: &str) -> Vec<Stream> {
    let Some(video) = meta.videos.iter().find(|v| v.id == video_id) else { return Vec::new() };
    if video.streams.is_empty() {
        Stream::youtube(&video.id).into_iter().collect()
    } else {
        video.streams.clone()
    }
}

/// The links of a title's page that have a name to tap. Not the addon links: a title's page does
/// not offer to install something.
pub fn names(links: &[Link]) -> Vec<MetaLink> {
    let mut out: Vec<MetaLink> = Vec::new();
    for link in links {
        let category = link.category.trim().to_ascii_lowercase();
        if matches!(category.as_str(), "imdb" | "share" | "") {
            continue;
        }
        let name = map::unescape(&link.name);
        let url = if link.url.scheme() == "stremio" {
            match addons::parse_link(link.url.as_str()) {
                AppLink::Title { .. } | AppLink::Search { .. } | AppLink::Discover { .. } => Some(link.url.to_string()),
                _ => None,
            }
        } else {
            addons::web_url(&link.url)
        };
        let Some(url) = url else { continue };
        if !name.trim().is_empty() && !out.iter().any(|l| l.category == category && l.name == name) {
            out.push(MetaLink { category, name, url });
        }
        if out.len() == NAMES_MAX {
            break;
        }
    }
    out
}

fn of_category<'a>(links: &'a [Link], category: &'a str) -> impl Iterator<Item = &'a Link> + 'a {
    links.iter().filter(move |l| l.category.eq_ignore_ascii_case(category))
}

/// stremio-core makes such a link of any title with a rating: one whose id is not IMDb's
/// ("kitsu:1") has no page there.
pub fn imdb_url(links: &[Link]) -> Option<String> {
    of_category(links, "imdb").find_map(|l| {
        let id = l.url.path().strip_prefix("/title/")?.trim_end_matches('/');
        let digits = id.strip_prefix("tt")?;
        (l.url.host_str()?.ends_with("imdb.com") && !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit()))
            .then(|| format!("https://www.imdb.com/title/{id}/"))
    })
}

pub fn share_url(links: &[Link]) -> Option<String> {
    of_category(links, "share").find_map(|l| addons::web_url(&l.url)).or_else(|| imdb_url(links))
}

#[cfg(test)]
mod unit {
    use super::super::map;
    use super::*;
    use crate::types::StreamSource;

    fn meta(json: &str) -> MetaItem {
        serde_json::from_str(json).unwrap()
    }

    fn source(json: &str) -> StreamSource {
        let stream: Stream = serde_json::from_str(json).unwrap();
        let origin = map::StreamOrigin {
            external: false,
            addon_url: "https://a.example/manifest.json",
            addon_name: "A",
            kind: "movie",
            meta_id: "tt1",
            video_id: "tt1",
            id_prefix: "a0",
            torrents: false,
        };
        let item = map::stream_item(&stream, 0, &origin);
        assert!(!item.playable && !item.downloadable, "it leaves the app");
        item.source
    }

    #[test]
    fn a_trailer_is_its_youtube_page() {
        // As Cinemeta gives it, and as older addons do.
        let new = meta(r#"{"id":"tt1","type":"movie","name":"A","trailerStreams":[{"title":"A","ytId":"-K9ujx8vO_A"}]}"#);
        assert_eq!(trailer_url(&new.preview.trailer_streams).as_deref(), Some("https://www.youtube.com/watch?v=-K9ujx8vO_A"));
        let old = meta(r#"{"id":"tt1","type":"movie","name":"A","trailers":[{"source":"abcdefghijk","type":"Clip"},{"source":"-K9ujx8vO_A","type":"Trailer"}]}"#);
        assert_eq!(trailer_url(&old.preview.trailer_streams).as_deref(), Some("https://www.youtube.com/watch?v=-K9ujx8vO_A"));
        // The first that can be opened.
        let odd = meta(r#"{"id":"tt1","type":"movie","name":"A","trailerStreams":[{"ytId":"x&list=y"},{"url":"https://a.example/t.mp4"}]}"#);
        assert_eq!(trailer_url(&odd.preview.trailer_streams).as_deref(), Some("https://a.example/t.mp4"));
        assert_eq!(trailer_url(&meta(r#"{"id":"tt1","type":"movie","name":"A"}"#).preview.trailer_streams), None);
    }

    #[test]
    fn streams_that_open_elsewhere() {
        let web = |url: &str| StreamSource::External { url: url.to_owned() };
        assert_eq!(source(r#"{"ytId":"-K9ujx8vO_A"}"#), web("https://www.youtube.com/watch?v=-K9ujx8vO_A"));
        assert!(matches!(source(r#"{"ytId":"../../x"}"#), StreamSource::Unsupported { .. }));
        assert_eq!(source(r#"{"externalUrl":"https://shop.example/x"}"#), web("https://shop.example/x"));
        // A page of Stremio is one of this app; nobody else's app is started.
        assert_eq!(source(r#"{"externalUrl":"stremio:///detail/movie/tt1254207"}"#), web("stremio:///detail/movie/tt1254207"));
        for other in ["stremio:///nothing/x", "tel:123", "market://details?id=x", "intent://x#Intent;end"] {
            assert!(matches!(source(&format!(r#"{{"externalUrl":"{other}"}}"#)), StreamSource::Unsupported { .. }), "{other}");
        }
    }

    #[test]
    fn names_that_lead_somewhere() {
        // As Cinemeta gives them, and what must not get through.
        let page = meta(
            r#"{"id":"tt0903747","type":"series","name":"B","links":[
                {"name":"9.5","category":"imdb","url":"https://imdb.com/title/tt0903747"},
                {"name":"B","category":"share","url":"https://www.strem.io/s/series/b-0903747"},
                {"name":"Crime","category":"Genres","url":"stremio:///discover/https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json/series/top?genre=Crime"},
                {"name":"Judith O&apos;Dea","category":"Cast","url":"stremio:///search?search=Judith%20O'Dea"},
                {"name":"Judith O&apos;Dea","category":"Cast","url":"stremio:///search?search=Judith%20O'Dea"},
                {"name":"Other","category":"similar","url":"stremio:///detail/series/tt1"},
                {"name":"Site","category":"Cast","url":"https://a.example/x"},
                {"name":"Get this","category":"Cast","url":"stremio://a.example/manifest.json"},
                {"name":"Call","category":"Cast","url":"tel:123"},
                {"name":" ","category":"Cast","url":"https://a.example/x"}]}"#,
        );
        let links = names(&page.preview.links);
        let short: Vec<_> = links.iter().map(|l| (l.category.as_str(), l.name.as_str())).collect();
        assert_eq!(short, [("genres", "Crime"), ("cast", "Judith O'Dea"), ("similar", "Other"), ("cast", "Site")]);
        let detail = map::meta_detail(&page, None);
        // The names are found again by what the page shows.
        assert_eq!((detail.genres[0].as_str(), detail.cast[0].as_str()), ("Crime", "Judith O'Dea"));
        assert_eq!(detail.imdb_url.as_deref(), Some("https://www.imdb.com/title/tt0903747/"));
        assert_eq!(detail.share_url.as_deref(), Some("https://www.strem.io/s/series/b-0903747"));
    }

    #[test]
    fn older_addons_have_a_rating_and_genres_only() {
        let page = |id: &str| map::meta_detail(&meta(&format!(r#"{{"id":"{id}","type":"movie","name":"A","imdbRating":"7.1","genres":["Drama"]}}"#)), None);
        let movie = page("tt0063350");
        assert_eq!(movie.imdb_url.as_deref(), Some("https://www.imdb.com/title/tt0063350/"));
        assert_eq!(movie.share_url, movie.imdb_url);
        assert!(matches!(addons::parse_link(&movie.links[0].url), AppLink::Discover { genre: Some(g), .. } if g == "Drama"));
        let anime = page("kitsu:1");
        assert_eq!((anime.imdb_url, anime.share_url), (None, None));
    }

    #[test]
    fn a_title_can_have_its_streams_with_it() {
        let channel = meta(
            r#"{"id":"yt_id:UC1","type":"channel","name":"C","videos":[
                {"id":"yt_id:UC1:-K9ujx8vO_A","title":"One","released":"2020-01-01T00:00:00Z"},
                {"id":"own","title":"Two","released":"2020-01-01T00:00:00Z","streams":[{"url":"https://a.example/2.mp4"}]},
                {"id":"none","title":"Three","released":"2020-01-01T00:00:00Z"}]}"#,
        );
        let kinds: Vec<_> = ["yt_id:UC1:-K9ujx8vO_A", "own", "none", "unknown"].iter().map(|id| own_streams(&channel, id)).collect();
        assert!(matches!(&kinds[0][0].source, CoreStreamSource::YouTube { yt_id } if yt_id == "-K9ujx8vO_A"));
        assert!(matches!(&kinds[1][0].source, CoreStreamSource::Url { .. }));
        assert!(kinds[2].is_empty() && kinds[3].is_empty());
    }
}
