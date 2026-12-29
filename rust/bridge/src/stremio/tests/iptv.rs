//! The IPTV addon (`crate::iptv`), against a provider that the test itself serves.

use serde_json::{json, Value};

use super::super::env::{iptv, keep};
use super::addons::Site;
use super::*;
use crate::iptv::{request, Login};

pub(super) fn page(action: &str) -> String {
    let action = if action.is_empty() { String::new() } else { format!("&action={action}") };
    format!("/player_api.php?username=me%40home&password=p%26ss{action}")
}

/// A provider with a few of everything.
fn provider() -> Site {
    let site = Site::new();
    let put = |action: &str, answer: Value| drop(site.put(&page(action), answer.to_string()));
    let cats = |cats: &[(&str, &str)]| cats.iter().map(|(id, name)| json!({"category_id": id, "category_name": name})).collect::<Value>();
    put("", json!({"user_info": {"auth": 1, "status": "Active", "exp_date": "1900000000", "allowed_output_formats": ["m3u8", "ts"]}, "server_info": {}}));
    put("get_live_categories", cats(&[("1", "EU | FRANCE SPORTS"), ("2", "|EU| FRANCE"), ("3", "UK: NEWS"), ("4", "VIP | XXX"), ("5", "EU | SPAIN")]));
    put("get_live_streams", json!([
        {"num": 1, "name": "##### FRANCE #####", "stream_id": 10, "category_id": "2"}, {"num": 2, "name": "FR - TF1 HD", "stream_id": 11, "category_id": "2", "stream_icon": "http://a.example/tf1.png"},
        {"num": 3, "name": "FR: TF1 FHD", "stream_id": 12, "category_id": "2"}, {"num": 4, "name": "FR - Canal 10", "stream_id": 13, "category_id": "1"},
        {"num": 5, "name": "FR - Canal 2 SD", "stream_id": 14, "category_id": "1"}, {"num": 6, "name": "UK - BBC News", "stream_id": 15, "category_id": "3"},
        {"num": 7, "name": "Late", "stream_id": 16, "category_id": "4"}, {"num": 8, "name": "PPV 1 NO EVENT", "stream_id": 17, "category_id": "1"}
    ]));
    put("get_vod_categories", cats(&[("1", "VOD - ACTION [EN]"), ("2", "VOD - ACTION [FR]"), ("3", "VOD - 4K [EN]"), ("9", "ADULTS")]));
    put("get_vod_streams", json!([
        {"name": "EN - Dune: Part Two (2024)", "stream_id": 1, "category_id": "1", "container_extension": "mkv", "added": "5", "rating": "8.4"},
        {"name": "4K-EN - Dune Part 2 (2024)", "stream_id": 2, "category_id": "3", "container_extension": "mkv", "added": "4"},
        {"name": "FR - Dune : Deuxième partie (2024)", "stream_id": 3, "category_id": "2", "added": "3", "tmdb": "693134"},
        {"name": "EN - Dune (2021)", "stream_id": 4, "category_id": "1", "added": "2"}, {"name": "Dune Part Two", "stream_id": 5, "category_id": "1", "added": "1"},
        {"name": "Dune: Part Two (2024)", "stream_id": 6, "category_id": "9", "added": "6"},
        {"name": "EN - Dune Part Two 720p (2024)", "stream_id": 7, "category_id": "1", "added": "0", "tmdb": 5}, {"name": "EN - Dune Part Two", "stream_id": 8, "category_id": "1", "added": "0", "tmdb": 5}
    ]));
    put("get_series_categories", cats(&[("7", "SRS - DRAMA [EN]")]));
    put("get_series", json!([{"name": "EN - Breaking Bad", "series_id": 70, "category_id": "7", "releaseDate": "2008-01-20", "cover": "http://a.example/bb.jpg"}]));
    put("get_vod_info&vod_id=5", json!({"info": {"releasedate": "1984-01-01"}, "movie_data": {}}));
    put("get_vod_info&vod_id=1", json!({"info": {"plot": "Sand.", "genre": "Sci-Fi / Action", "duration_secs": 9960, "backdrop_path": ["http://a.example/b.jpg"], "cast": "A, B"}}));
    put("get_series_info&series_id=70", json!({"info": {"plot": "Chemistry."}, "episodes": {"1": [
        {"id": "701", "episode_num": 1, "season": 1, "title": "Breaking Bad - S01E01 - Pilot", "container_extension": "mp4"},
        {"id": "702", "episode_num": "2", "title": "Breaking Bad - S01E02", "container_extension": "mkv"}]}}));
    site
}

fn typed(site: &Site) -> IptvLogin {
    IptvLogin { server: site.put("/", ""), user: "me@home".to_owned(), password: "p&ss".to_owned(), adult: false }
}

/// What the addon at this address answers, through the same door as every addon's.
fn ask(addon: &Addon, what: &str) -> Result<Value, String> {
    let address = addon.transport_url.replace("manifest.json", what);
    let request = http::Request::get(address).body(()).unwrap();
    runtime().block_on(AppEnv::fetch::<_, Value>(request)).map_err(|e| env_reason(&e))
}

fn names(answer: &Value) -> Vec<&str> {
    answer["metas"].as_array().unwrap().iter().map(|meta| meta["name"].as_str().unwrap()).collect()
}

fn loaded(addon: &Addon) -> IptvState {
    let state = || stremio().iptv_state(&addon.transport_url).unwrap();
    wait_until("the lists", Duration::from_secs(20), || !state().loading && state().updated_ms.is_some());
    state()
}

#[test]
fn a_login_is_in_the_address_and_nowhere_else() {
    let login = Login::typed(" Provider.example:8080/ ", " me ", "p/w?&é", false).unwrap();
    assert_eq!((login.server.as_str(), login.user.as_str(), login.host().as_str()), ("http://provider.example:8080", "me", "provider.example:8080"));
    let address = login.address();
    assert!(address.as_str().starts_with("https://iptv.streamdl.invalid/") && address.path().ends_with("/manifest.json"));
    assert!(Login::of(&address) == Some(login.clone()));
    let asked = address.as_str().replace("manifest.json", "catalog/tv/iptv-live-france/genre=a%2Fb&skip=100.json");
    assert_eq!(request(&asked).unwrap().1, ["catalog", "tv", "iptv-live-france", "genre=a%2Fb&skip=100"]);
    for other in ["https://iptv.streamdl.invalid/manifest.json", "https://iptv.streamdl.invalid/e30/manifest.json", "https://a.example/x/manifest.json", "http://127.0.0.1:7117/x/manifest.json"] {
        assert!(Login::of(&other.parse().unwrap()).is_none(), "{other}");
    }
    // The link of a playlist has it all.
    let link = Login::typed("https://a.example/tv/get.php?username=u%40x&password=p&type=m3u_plus", "", "", true).unwrap();
    assert_eq!((link.server.as_str(), link.user.as_str(), link.password.as_str(), link.adult), ("https://a.example/tv", "u@x", "p", true));
    for (server, user, password) in [("", "u", "p"), ("a.example", "", "p"), ("a.example", "u", " "), ("ftp://a.example", "u", "p"), ("http://", "u", "p")] {
        assert!(matches!(Login::typed(server, user, password, false), Err(CoreError::InvalidInput { .. })), "{server}");
    }
    let shown = format!("{:?}", IptvLogin { server: "s".to_owned(), user: "secret".to_owned(), password: "secret".to_owned(), adult: false });
    assert!(!shown.contains("secret"));
}

#[test]
fn a_subscription_is_an_addon() {
    let _home = home_lock();
    let (s, site) = (stremio(), provider());
    // Not the right login, or no server for it.
    let wrong = |login: IptvLogin| runtime().block_on(s.configure_iptv(login, None)).unwrap_err();
    assert!(matches!(wrong(IptvLogin { password: "x".to_owned(), ..typed(&site) }), CoreError::InvalidInput { .. }));
    site.put("/player_api.php?username=me%40home&password=old", json!({"user_info": {"auth": 0}}).to_string());
    assert!(matches!(wrong(IptvLogin { password: "old".to_owned(), ..typed(&site) }), CoreError::Auth { .. }));
    site.put("/player_api.php?username=me%40home&password=ended", json!({"user_info": {"auth": "1", "status": "Expired"}}).to_string());
    assert!(wrong(IptvLogin { password: "ended".to_owned(), ..typed(&site) }).to_string().contains("expired"));
    assert!(!s.addons().iter().any(|a| a.iptv));

    let addon = runtime().block_on(s.configure_iptv(typed(&site), None)).unwrap();
    assert!(addon.iptv && addon.configure_url.is_some());
    assert!(addon.host.starts_with("127.0.0.1:"), "the subscription's own server is shown: {}", addon.host);
    let state = loaded(&addon);
    assert_eq!((state.channels, state.movies, state.series, state.problem.as_deref()), (8, 8, 1, None));
    assert_eq!(state.ends_ms, Some(1_900_000_000_000));

    // The installed addon names the countries and genres once they are known.
    let lists = || s.discover_catalogs().into_iter().filter(|c| c.addon_url == addon.transport_url).map(|c| (c.name, c.genres)).collect::<Vec<_>>();
    wait_until("the lists' names", Duration::from_secs(10), || lists().iter().any(|(name, genres)| name == "IPTV" && genres.len() == 1));
    assert_eq!(lists().into_iter().map(|(name, _)| name).collect::<Vec<_>>(), ["All channels", "France", "United Kingdom", "IPTV", "IPTV"]);
    let genres = |name: &str| lists().into_iter().find(|(of, _)| of == name).unwrap().1;
    assert_eq!(genres("France"), ["All", "Sports", "General"]);
    assert_eq!(genres("United Kingdom"), ["All"]);
    assert_eq!(genres("IPTV"), ["ACTION [EN]", "ACTION [FR]", "4K [EN]"]);

    let get = |what: &str| ask(&addon, what).unwrap();
    // Channels by name, 2 before 10, each once in its best picture; without what is none and what is for adults.
    assert_eq!(names(&get("catalog/tv/iptv-live-france/genre=All.json")), ["Canal 2 SD", "Canal 10", "TF1 FHD"]);
    assert_eq!(names(&get("catalog/tv/iptv-live-france/genre=Sports.json")), ["Canal 2 SD", "Canal 10"]);
    assert_eq!(names(&get("catalog/tv/iptv-live-france/genre=All&skip=2.json")), ["TF1 FHD"]);
    assert_eq!(names(&get("catalog/tv/iptv-library.json")), ["TF1 HD", "TF1 FHD", "Canal 10", "Canal 2 SD", "BBC News"]);
    assert_eq!(names(&get("catalog/tv/iptv-library/search=late.json")), Vec::<&str>::new());
    assert_eq!(names(&get("catalog/tv/iptv-library/search=bbc%20n.json")), ["BBC News"]);
    assert_eq!(names(&get("catalog/movie/iptv-library.json")).len(), 7);
    assert_eq!(names(&get("catalog/movie/iptv-library/genre=ACTION%20%5BFR%5D.json")), ["Dune : Deuxième partie (2024)"]);
    assert_eq!(names(&get("catalog/movie/iptv-library/search=deuxieme.json")), ["Dune : Deuxième partie (2024)"]);
    assert_eq!(names(&get("catalog/movie/iptv-library/skip=100.json")), Vec::<&str>::new());

    let film = get("meta/movie/iptv%3Amovie%3A1.json");
    let film = &film["meta"];
    assert_eq!((&film["name"], &film["description"], &film["runtime"], &film["background"]), (&json!("Dune: Part Two (2024)"), &json!("Sand."), &json!("2 h 46 min"), &json!("http://a.example/b.jpg")));
    assert_eq!((&film["genres"], &film["imdbRating"]), (&json!(["Sci-Fi", "Action"]), &json!("8.4")));
    let series = get("meta/series/iptv%3Aseries%3A70.json");
    assert_eq!(series["meta"]["videos"][1], json!({"id": "iptv:episode:70:702:mkv", "title": "Episode 2", "season": 1, "episode": 2}));

    // The channel that was asked for, its other qualities, and the other format.
    let urls = |answer: Value| answer["streams"].as_array().unwrap().iter().map(|s| s["url"].as_str().unwrap().rsplit("/p%26ss/").next().unwrap().to_owned()).collect::<Vec<_>>();
    assert_eq!(urls(get("stream/tv/iptv%3Alive%3A11.json")), ["11.ts", "12.ts", "11.m3u8"]);
    let episode = get("stream/series/iptv%3Aepisode%3A70%3A702%3Amkv.json");
    assert!(episode["streams"][0]["url"].as_str().unwrap().ends_with("/series/me%40home/p%26ss/702.mkv"));
    assert_eq!(episode["streams"][0]["behaviorHints"]["proxyHeaders"]["request"]["User-Agent"], "IPTVSmartersPro");

    // What other addons know by its IMDb id.
    let known = |kind: &str, id: &str, meta: Value| {
        let page = format!("https://v3-cinemeta.strem.io/meta/{kind}/{id}.json");
        keep(page, Duration::from_secs(60), json!({"meta": meta}).to_string().into_bytes().into());
    };
    known("movie", "tt15239678", json!({"name": "Dune: Part Two", "releaseInfo": "2024", "moviedb_id": 693134}));
    known("movie", "tt1160419", json!({"name": "Dune", "releaseInfo": "2021"}));
    known("movie", "tt0111161", json!({"name": "The Shawshank Redemption", "releaseInfo": "1994"}));
    known("series", "tt0903747", json!({"name": "Breaking Bad", "releaseInfo": "2008\u{2013}2013"}));
    // The best picture first; the one of 1984, the one for adults and another film of that name are not there.
    let dune = get("stream/movie/tt15239678.json");
    assert_eq!(urls(dune.clone()), ["2.mkv", "7.mp4", "1.mkv", "3.mp4"]);
    assert_eq!(dune["streams"][0]["name"], "IPTV\n4K");
    assert_eq!(dune["streams"][3]["description"], "FR - Dune : Deuxième partie (2024)\nFrench  ·  MP4");
    assert_eq!(urls(get("stream/movie/tt1160419.json")), ["4.mp4"]);
    assert!(urls(get("stream/movie/tt0111161.json")).is_empty());
    assert_eq!(urls(get("stream/series/tt0903747%3A1%3A2.json")), ["702.mkv"]);
    assert!(urls(get("stream/series/tt0903747%3A9%3A9.json")).is_empty());
    // What is not there.
    assert!(ask(&addon, "meta/movie/iptv%3Amovie%3A99.json").unwrap_err().ends_with("404"));
    assert!(ask(&addon, "subtitles/movie/tt1.json").unwrap_err().ends_with("404"));

    // Set up again with the adult categories: another address, the same lists.
    let before = addon.transport_url.clone();
    assert!(s.iptv_login(&before) == Some(typed(&site)).map(|login| IptvLogin { server: login.server.trim_end_matches('/').to_owned(), ..login }));
    let addon = runtime().block_on(s.configure_iptv(IptvLogin { adult: true, ..typed(&site) }, Some(before.clone()))).unwrap();
    assert!(addon.transport_url != before && !s.addons().iter().any(|a| a.transport_url == before));
    assert_eq!(names(&ask(&addon, "catalog/tv/iptv-library/search=late.json").unwrap()), ["Late"]);

    // A list that breaks off or is empty does not cost the one that is there; a new one takes its place.
    let again = || {
        let before = s.iptv_state(&addon.transport_url).unwrap().updated_ms;
        s.refresh_iptv(&addon.transport_url);
        let state = loaded(&addon);
        (state.channels, state.movies, state.series, state.problem.is_some(), state.updated_ms > before)
    };
    site.put(&page("get_live_streams"), r#"[{"name":"One","stream_id":1,"category_id":"3"},{"name":"Tw"#);
    site.put(&page("get_vod_streams"), "[]");
    assert_eq!(again(), (8, 8, 1, true, false));
    site.put(&page("get_live_streams"), json!([{"name": "UK - One", "stream_id": 1, "category_id": "3"}]).to_string());
    site.put(&page("get_vod_streams"), json!({"1": {"name": "EN - Alone (2020)", "stream_id": 9, "category_id": "1"}}).to_string());
    assert_eq!(again(), (1, 1, 1, false, true));
    assert_eq!(names(&ask(&addon, "catalog/tv/iptv-library.json").unwrap()), ["One"]);
    let files = || std::fs::read_dir(data_root().join("files").join("iptv")).unwrap().flatten().map(|f| f.file_name().into_string().unwrap()).collect::<Vec<_>>();
    wait_until("the old files to go", Duration::from_secs(5), || files().len() == 4);
    assert!(files().iter().all(|name| !name.contains("home") && !name.contains("127")), "{:?}", files());

    // Its lists go with it.
    runtime().block_on(s.remove_addon(addon.transport_url.clone())).unwrap();
    wait_until("the files to go", Duration::from_secs(5), || files().is_empty());
}

/// Before anything is there: a page says why, and the addon can be installed all the same.
#[test]
fn before_the_first_download() {
    // In the list of addons it is not configured yet.
    let first = super::super::builtin::iptv_to_configure().unwrap();
    assert!(first.iptv && first.configuration_required && first.host == "This app");
    let offer = runtime().block_on(stremio().check_addon(first.transport_url.clone())).unwrap();
    assert!(offer.addon.iptv && offer.addon.configuration_required && offer.state == AddonOfferState::New);
    let site = Site::new();
    let login = Login::typed(&site.put("/", ""), "new", "one", false).unwrap();
    let ask = |parts: &[&str]| {
        let parts: Vec<String> = parts.iter().map(|p| (*p).to_owned()).collect();
        runtime().block_on(iptv().unwrap().answer(&login, &parts))
    };
    let _ = stremio();
    let manifest: Manifest = serde_json::from_value(ask(&["manifest"]).unwrap()).unwrap();
    assert_eq!(manifest.catalogs.iter().map(|c| c.r#type.as_str()).collect::<Vec<_>>(), ["tv", "movie", "series"]);
    let why = ask(&["catalog", "tv", "iptv-library"]).unwrap_err();
    assert!(format!("{why:?}").contains("not the address of an IPTV server"), "{why:?}");
    // What another device knows of it stays, until this one knows better.
    assert!(runtime().block_on(iptv().unwrap().manifest(&login.address(), &json!({}))).is_none());
}
