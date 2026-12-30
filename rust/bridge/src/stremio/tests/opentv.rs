//! OpenTV Live: the free live-TV add-on whose server is the app itself (`crate::opentv`).

use serde_json::Value;

use super::*;

fn ask(what: &str) -> Result<Value, String> {
    let address = format!("https://opentv.streamdl.invalid/{what}");
    let request = http::Request::get(address).body(()).unwrap();
    runtime().block_on(AppEnv::fetch::<_, Value>(request)).map_err(|e| env_reason(&e))
}

fn names(answer: &Value) -> Vec<String> {
    answer["metas"].as_array().unwrap().iter().map(|meta| meta["name"].as_str().unwrap().to_owned()).collect()
}

fn ids(answer: &Value) -> Vec<String> {
    answer["metas"].as_array().unwrap().iter().map(|meta| meta["id"].as_str().unwrap().to_owned()).collect()
}

fn has(list: &[String], wanted: &str) -> bool {
    list.iter().any(|item| item == wanted)
}

#[test]
fn the_free_addon_is_in_the_apps_own_list_and_installs_without_setup() {
    let builtin = super::super::builtin::opentv().unwrap();
    assert_eq!(builtin.name, "OpenTV Live");
    assert!(builtin.official && !builtin.configuration_required && !builtin.iptv);
    assert_eq!(builtin.host, "This app");
    assert_eq!(builtin.types, ["tv"]);
    assert_eq!(builtin.transport_url, "https://opentv.streamdl.invalid/manifest.json");
    assert!(builtin.configure_url.is_none());

    // What the add-on list shows for it, through the same check as any add-on's address.
    let offer = runtime().block_on(stremio().check_addon(builtin.transport_url.clone())).unwrap();
    assert_eq!(offer.addon.name, "OpenTV Live");
    assert_eq!(offer.addon.host, "This app");
    assert!(!offer.addon.configuration_required && !offer.addon.iptv);

    // Installing and removing it changes the app's add-on list like any other add-on.
    let _home = home_lock();
    let s = stremio();
    let url = builtin.transport_url.clone();
    if s.addons().iter().any(|a| a.transport_url == url) {
        runtime().block_on(s.remove_addon(url.clone())).unwrap();
    }
    let addon = runtime().block_on(s.install_addon(url.clone())).unwrap();
    assert_eq!((addon.name.as_str(), addon.host.as_str(), addon.iptv), ("OpenTV Live", "This app", false));
    assert!(s.addons().iter().any(|a| a.transport_url == url));
    assert_eq!(names(&ask("catalog/tv/opentv-live-israel-news.json").unwrap()).len(), 9);
    runtime().block_on(s.remove_addon(addon.transport_url.clone())).unwrap();
    assert!(!s.addons().iter().any(|a| a.transport_url == url));
}

#[test]
fn the_manifest_lists_israel_news_world_news_and_other_countries() {
    let manifest = crate::opentv::manifest();
    assert_eq!(manifest["id"], "org.opentv.live");
    assert_eq!(manifest["name"], "OpenTV Live");
    assert_eq!(manifest["types"], serde_json::json!(["tv"]));
    assert_eq!(manifest["idPrefixes"], serde_json::json!(["opentv:"]));
    assert_eq!(manifest["behaviorHints"]["configurable"], false);

    let lists = manifest["catalogs"].as_array().unwrap();
    let list = |id: &str| lists.iter().find(|catalog| catalog["id"] == id).unwrap_or_else(|| panic!("{id} is missing"));
    // The four rows that show on the board come first.
    let first: Vec<&str> = lists.iter().take(4).map(|catalog| catalog["id"].as_str().unwrap()).collect();
    assert_eq!(first, ["opentv-live-israel", "opentv-live-israel-news", "opentv-live-world-news", "opentv-library"]);
    assert!(lists.iter().all(|catalog| catalog["type"] == "tv"));
    assert_eq!(list("opentv-live-israel")["name"], "Israel · Live TV");
    assert_eq!(list("opentv-live-israel-news")["name"], "Israel · News");
    assert_eq!(list("opentv-live-world-news")["name"], "World news");

    let israel_genres = list("opentv-live-israel")["extra"][1]["options"].as_array().unwrap();
    assert_eq!(israel_genres[0], "All");
    for group in ["News", "General", "Sports", "Movies", "Kids", "Jewish Life"] {
        assert!(israel_genres.iter().any(|genre| genre == group), "{group} is missing from Israel's groups");
    }
    assert!(list("opentv-live-israel-news")["extra"].as_array().unwrap().iter().all(|extra| extra["name"] != "genre"));

    // One list per other country, each with a required group, as with the IPTV subscription add-on.
    let country = lists
        .iter()
        .filter(|catalog| !["opentv-library", "opentv-live-israel", "opentv-live-israel-news", "opentv-live-world-news"].contains(&catalog["id"].as_str().unwrap()))
        .collect::<Vec<_>>();
    assert_eq!(country.len(), 15);
    let us = list("opentv-live-united-states");
    assert_eq!(us["name"], "United States");
    let extra = us["extra"].as_array().unwrap();
    assert_eq!((extra[0]["name"].as_str(), extra[0]["isRequired"].as_bool()), (Some("genre"), Some(true)));
    let options: Vec<&str> = extra[0]["options"].as_array().unwrap().iter().map(|value| value.as_str().unwrap()).collect();
    assert_eq!(options[0], "All");
    assert!(options.contains(&"News") && options.contains(&"General"));
    assert!(lists.iter().any(|catalog| catalog["id"] == "opentv-live-united-kingdom" && catalog["name"] == "United Kingdom"));
    assert!(lists.iter().any(|catalog| catalog["id"] == "opentv-live-india"));
}

#[test]
fn catalogs_cover_israeli_and_related_live_channels() {
    // The Israel row: every Israeli channel, plus channels related to Israel from abroad.
    let all = ask("catalog/tv/opentv-live-israel.json").unwrap();
    let israel = names(&all);
    assert_eq!(israel.len(), 80);
    for name in ["Kan 11", "Keshet 12", "Channel 13", "Now 14", "i24NEWS English", "i24NEWS Hebrew", "ILTV", "JBS", "Jewish Life Television"] {
        assert!(has(&israel, name), "{name} is missing from Israel · Live TV");
    }
    assert!(ids(&all).iter().all(|id| id.starts_with("opentv:live:")));
    let first = &all["metas"][0];
    assert_eq!((first["type"].as_str(), first["posterShape"].as_str(), first["behaviorHints"]["isLive"].as_bool()), (Some("tv"), Some("square"), Some(true)));
    assert!(first["poster"].as_str().is_some_and(|poster| poster.starts_with("https://")));

    // Groups of the Israel row.
    let news = names(&ask("catalog/tv/opentv-live-israel/genre=News&skip=0.json").unwrap());
    for name in ["i24NEWS English", "i24NEWS Arabic", "i24NEWS French", "i24NEWS Hebrew", "Channel 9", "Makan 33", "Knesset Channel", "ILTV"] {
        assert!(has(&news, name), "{name} is missing from Israel · News");
    }
    assert_eq!(news.len(), 9);
    let sports = names(&ask("catalog/tv/opentv-live-israel/genre=Sports.json").unwrap());
    assert!(has(&sports, "5Sport") && has(&sports, "5Gold"));
    let movies = names(&ask("catalog/tv/opentv-live-israel/genre=Movies.json").unwrap());
    assert!(has(&movies, "FreeTV Movies Action"));
    // A required genre in a country's own list is optional here: "All" and no genre mean the same.
    assert_eq!(names(&ask("catalog/tv/opentv-live-israel/genre=All.json").unwrap()), israel);

    // The dedicated news rows.
    let israel_news = names(&ask("catalog/tv/opentv-live-israel-news.json").unwrap());
    assert_eq!(israel_news.len(), 9);
    assert!(has(&israel_news, "i24NEWS English") && has(&israel_news, "ILTV") && !has(&israel_news, "Kan 11"));
    let world_news = names(&ask("catalog/tv/opentv-live-world-news.json").unwrap());
    assert_eq!(world_news.len(), 100, "a full first page");
    assert!(names(&ask("catalog/tv/opentv-live-world-news/skip=100.json").unwrap()).len() >= 50, "the rest of the world's news");
    assert!(has(&world_news, "i24NEWS English") && has(&world_news, "ABC News Live 1"));

    // The library: everything, searchable, and filterable by group.
    let library = ask("catalog/tv/opentv-library.json").unwrap();
    assert_eq!(names(&library).len(), 100);
    assert_eq!(names(&ask("catalog/tv/opentv-library/search=kan%2011.json").unwrap()), ["Kan 11"]);
    assert_eq!(names(&ask("catalog/tv/opentv-library/search=iltv.json").unwrap()), ["ILTV"]);
    let more = names(&ask("catalog/tv/opentv-library/skip=100.json").unwrap());
    assert_eq!(more.len(), 100);
    assert_ne!(names(&ask("catalog/tv/opentv-library/search=kan%2011.json").unwrap())[0], more[0]);
    let library_movies = names(&ask("catalog/tv/opentv-library/genre=Movies.json").unwrap());
    assert!(has(&library_movies, "FreeTV Movies Action") && !has(&library_movies, "Kan 11"));

    // Other countries: the country's own channels, by group; and they are in "All channels" too.
    let us = ask("catalog/tv/opentv-live-united-states/genre=All.json").unwrap();
    let us_names = names(&us);
    assert!((50..=80).contains(&us_names.len()), "{} US channels", us_names.len());
    assert!(has(&us_names, "ABC News Live 1") && has(&us_names, "30A We Love Cars"));
    let us_general = names(&ask("catalog/tv/opentv-live-united-states/genre=General.json").unwrap());
    assert!(has(&us_general, "30A We Love Cars") && !has(&us_general, "ABC News Live 1"));
    let uk = names(&ask("catalog/tv/opentv-live-united-kingdom/genre=All&skip=0.json").unwrap());
    assert!(uk.iter().any(|name| name.to_lowercase().contains("bbc")));
    assert!(names(&ask("catalog/tv/opentv-live-nowhere/genre=All.json").unwrap()).is_empty());
    assert!(names(&ask("catalog/movie/opentv-live-israel.json").unwrap()).is_empty());
    assert!(ask("catalog/tv/opentv-live-united-states/unknown=x.json").is_ok());
}

#[test]
fn a_channel_has_details_with_its_guide_and_one_direct_hls_stream() {
    let kan = ask("meta/tv/opentv%3Alive%3AKan11.il.json").unwrap();
    let kan = &kan["meta"];
    assert_eq!(
        (kan["id"].as_str(), kan["type"].as_str(), kan["name"].as_str(), kan["posterShape"].as_str()),
        (Some("opentv:live:Kan11.il"), Some("tv"), Some("Kan 11"), Some("square"))
    );
    assert_eq!(kan["behaviorHints"], serde_json::json!({"defaultVideoId": "opentv:live:Kan11.il", "isLive": true}));
    let genres: Vec<&str> = kan["genres"].as_array().unwrap().iter().map(|value| value.as_str().unwrap()).collect();
    assert!(genres.contains(&"General") && genres.contains(&"Israel"));
    assert!(kan["poster"].as_str().is_some_and(|url| url.starts_with("https://")) && kan["logo"].as_str().is_some());
    // Either the live guide (within the bundled EPG window) or the fallback description; never empty.
    assert!(kan["description"].as_str().is_some_and(|text| text.contains("Israel") || text.contains("Now, until") || text.contains("Next, at")));

    // A related channel from abroad: marked with where it comes from, and no guide yet.
    let jbs = ask("meta/tv/opentv%3Alive%3AJBS.us.json").unwrap();
    let jbs = &jbs["meta"];
    assert_eq!(jbs["name"], "JBS");
    let jbs_genres: Vec<&str> = jbs["genres"].as_array().unwrap().iter().map(|value| value.as_str().unwrap()).collect();
    assert!(jbs_genres.contains(&"Jewish Life") && jbs_genres.contains(&"United States"));
    assert!(jbs["description"].as_str().unwrap().contains("No programme guide for this channel yet."));
    assert!(jbs["description"].as_str().unwrap().contains("from United States"));

    // The stream: the broadcaster's own HLS address, fetched directly by the player with the headers it expects.
    let stream = ask("stream/tv/opentv%3Alive%3AKan11.il.json").unwrap();
    let streams = stream["streams"].as_array().unwrap();
    assert_eq!(streams.len(), 1);
    let kan_stream = &streams[0];
    assert_eq!(kan_stream["name"], "OpenTV");
    assert_eq!(kan_stream["url"], "https://kancdn.medonecdn.net/livehls/oil/kancdn-live/live/kan11/live.livx/playlist.m3u8");
    assert_eq!(kan_stream["behaviorHints"]["notWebReady"], true);
    assert!(kan_stream["behaviorHints"]["proxyHeaders"]["request"]["User-Agent"].as_str().is_some_and(|agent| agent.starts_with("Mozilla/5.0")));
    let description = kan_stream["description"].as_str().unwrap();
    assert!(description.contains("HLS") && description.contains("General") && description.contains("Israel"), "{description}");

    let iltv_meta = ask("meta/tv/opentv%3Alive%3AILTV.il.json").unwrap();
    assert_eq!(iltv_meta["meta"]["name"], "ILTV");
    let iltv = &ask("stream/tv/opentv%3Alive%3AILTV.il.json").unwrap()["streams"][0];
    assert_eq!(iltv["url"], "https://live.creacast.com/iltv/smil:iltv.smil/playlist.m3u8");
    assert!(iltv["description"].as_str().unwrap().contains("News"));

    // What is not there.
    assert!(ask("meta/tv/opentv%3Alive%3ANotAChannel.il.json").unwrap_err().ends_with("404"));
    assert!(ask("meta/movie/opentv%3Alive%3AKan11.il.json").unwrap_err().ends_with("404"));
    assert!(ask("stream/tv/opentv%3Alive%3ANotAChannel.il.json").unwrap()["streams"].as_array().unwrap().is_empty());
    assert!(ask("subtitles/tv/opentv%3Alive%3AKan11.il.json").unwrap_err().ends_with("404"));
    assert!(ask("stream/tv/tt0944947.json").unwrap()["streams"].as_array().unwrap().is_empty());
}
