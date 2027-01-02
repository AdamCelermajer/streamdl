//! One Pace: the built-in series add-on for the One Pace fan edit (`crate::onepace`).

use serde_json::Value;
use stremio_core::types::resource::{Stream as CoreStream, StreamSource};

use super::*;

fn ask(what: &str) -> Result<Value, String> {
    let address = format!("https://onepace.streamdl.invalid/{what}");
    let request = http::Request::get(address).body(()).unwrap();
    runtime().block_on(AppEnv::fetch::<_, Value>(request)).map_err(|e| env_reason(&e))
}

fn metas(answer: &Value) -> Vec<&Value> {
    answer["metas"].as_array().unwrap().iter().collect()
}

fn names(answer: &Value) -> Vec<&str> {
    metas(answer).iter().map(|meta| meta["name"].as_str().unwrap()).collect()
}

fn streams(answer: &Value) -> Vec<&Value> {
    answer["streams"].as_array().unwrap().iter().collect()
}

#[test]
fn the_addon_is_offered_and_installs_without_setup() {
    let builtin = super::super::builtin::onepace().unwrap();
    assert_eq!(builtin.name, "One Pace");
    assert!(builtin.official && !builtin.configuration_required && !builtin.iptv);
    assert_eq!(builtin.host, "This app");
    assert_eq!(builtin.types, ["series"]);
    assert_eq!(builtin.transport_url, "https://onepace.streamdl.invalid/manifest.json");
    assert!(builtin.configure_url.is_none());

    let offer = runtime().block_on(stremio().check_addon(builtin.transport_url.clone())).unwrap();
    assert_eq!(offer.addon.name, "One Pace");
    assert_eq!(offer.addon.host, "This app");
    assert!(!offer.addon.configuration_required && !offer.addon.iptv);

    // Installing and removing it works like any other add-on.
    let _home = home_lock();
    let s = stremio();
    let url = builtin.transport_url.clone();
    if s.addons().iter().any(|a| a.transport_url == url) {
        runtime().block_on(s.remove_addon(url.clone())).unwrap();
    }
    let addon = runtime().block_on(s.install_addon(url.clone())).unwrap();
    assert_eq!((addon.name.as_str(), addon.host.as_str(), addon.iptv), ("One Pace", "This app", false));
    assert!(s.addons().iter().any(|a| a.transport_url == url));
    assert_eq!(names(&ask("catalog/series/onepace.json").unwrap()).len(), 37);
    runtime().block_on(s.remove_addon(addon.transport_url.clone())).unwrap();
    assert!(!s.addons().iter().any(|a| a.transport_url == url));
}

#[test]
fn the_manifest_offers_arcs_and_specials_as_series() {
    let manifest = crate::onepace::manifest();
    assert_eq!(manifest["id"], "org.onepace.live");
    assert_eq!(manifest["name"], "One Pace");
    assert_eq!(manifest["types"], serde_json::json!(["series"]));
    assert_eq!(manifest["idPrefixes"], serde_json::json!(["onepace:"]));
    assert_eq!(manifest["behaviorHints"]["configurable"], false);
    let lists = manifest["catalogs"].as_array().unwrap();
    assert_eq!(lists.iter().map(|catalog| catalog["id"].as_str().unwrap()).collect::<Vec<_>>(), ["onepace", "onepace-specials"]);
    assert!(lists.iter().all(|catalog| catalog["type"] == "series"));

    // All arcs, in story order, with their own artwork.
    let all = ask("catalog/series/onepace.json").unwrap();
    assert_eq!(metas(&all).len(), 37);
    let first = metas(&all)[0];
    assert_eq!(first["id"], "onepace:romance-dawn");
    assert_eq!(first["name"], "One Pace — Romance Dawn");
    assert_eq!((first["type"].as_str(), first["posterShape"].as_str()), (Some("series"), Some("landscape")));
    assert!(first["poster"].as_str().is_some_and(|url| url.starts_with("https://onepace.net/")));
    assert!(first["background"].as_str().is_some_and(|url| url.starts_with("https://onepace.net/")));
    assert!(!first["description"].as_str().unwrap().is_empty());
    let all_names = names(&all);
    assert!(all_names.contains(&"One Pace — Wano"));
    assert!(all_names.contains(&"One Pace — Elbaph"));
    assert!(!all_names.iter().any(|name| name.contains("Special")));

    let skipped = ask("catalog/series/onepace/skip=30.json").unwrap();
    let page2 = names(&skipped);
    assert_eq!(page2.len(), 7);
    assert_eq!(names(&ask("catalog/series/onepace/search=wano.json").unwrap()), ["One Pace — Wano"]);
    assert!(names(&ask("catalog/series/onepace/search=fishman.json").unwrap()).contains(&"One Pace — Fishman Island"));
    assert!(names(&ask("catalog/series/onepace/search=nothing-like-this.json").unwrap()).is_empty());

    // Specials live in their own row.
    let specials_answer = ask("catalog/series/onepace-specials.json").unwrap();
    let specials = names(&specials_answer);
    assert_eq!(specials, ["One Pace Special — One Piece Fan Letter", "One Pace Special — Warship Island 01 (April Fools 2025)"]);
    assert!(names(&ask("catalog/movie/onepace.json").unwrap()).is_empty());
    assert!(names(&ask("catalog/series/unknown.json").unwrap()).is_empty());
}

#[test]
fn an_arc_has_its_episodes_and_details() {
    let romance = ask("meta/series/onepace%3Aromance-dawn.json").unwrap();
    let meta = &romance["meta"];
    assert_eq!((meta["id"].as_str(), meta["type"].as_str(), meta["name"].as_str()), (Some("onepace:romance-dawn"), Some("series"), Some("One Pace — Romance Dawn")));
    assert_eq!(meta["website"], "https://onepace.net");
    assert!(meta["genres"].as_array().unwrap().iter().any(|genre| genre == "Anime"));
    let videos = meta["videos"].as_array().unwrap();
    assert_eq!(videos.len(), 4);
    assert_eq!(videos[0]["id"], "onepace:romance-dawn-01");
    assert_eq!((videos[0]["season"].as_u64(), videos[0]["episode"].as_u64()), (Some(1), Some(1)));
    assert!(videos[0]["title"].as_str().unwrap().starts_with("1 — "));
    assert!(!videos[0]["overview"].as_str().unwrap().is_empty());
    assert!(videos[0]["thumbnail"].as_str().is_some_and(|url| url.starts_with("https://onepace.net/")));
    assert_eq!(videos[3]["id"], "onepace:romance-dawn-04");
    assert_eq!(videos[3]["episode"], 4);

    // Every part is an episode; fractional parts keep their number in the title and in the video id.
    let loguetown = ask("meta/series/onepace%3Aloguetown.json").unwrap();
    let logue = loguetown["meta"]["videos"].as_array().unwrap();
    assert!(logue.iter().any(|video| video["id"] == "onepace:loguetown-01.5" && video["title"].as_str().unwrap().starts_with("1.5 — ")));
    let wano = ask("meta/series/onepace%3Awano.json").unwrap();
    let wano_videos = wano["meta"]["videos"].as_array().unwrap();
    assert_eq!(wano_videos.len(), 63);
    assert_eq!(wano_videos[62]["id"], "onepace:wano-63");
    assert!(wano_videos[62]["title"].as_str().unwrap().starts_with("63 — "));

    let special = ask("meta/series/onepace%3Aone-piece-fan-letter.json").unwrap();
    assert_eq!(special["meta"]["name"], "One Pace Special — One Piece Fan Letter");
    assert_eq!(special["meta"]["videos"].as_array().unwrap().len(), 1);

    assert!(ask("meta/series/onepace%3Anot-an-arc.json").unwrap_err().ends_with("404"));
    assert!(ask("meta/movie/onepace%3Aromance-dawn.json").unwrap_err().ends_with("404"));
}

#[test]
fn every_episode_has_direct_streams_and_a_torrent_fallback() {
    let answer = ask("stream/series/onepace%3Aromance-dawn-01.json").unwrap();
    let list = streams(&answer);
    assert!(list.len() >= 3, "{list:#?}");

    // A direct Pixeldrain MP4 (English subtitles, 1080p, Japanese audio).
    let direct = list
        .iter()
        .find(|stream| {
            stream["name"] == "One Pace\n1080p"
                && stream["url"].as_str().is_some_and(|url| url.starts_with("https://pixeldrain.net/api/file/"))
                && stream["description"].as_str().is_some_and(|text| text.contains("EN Sub"))
        })
        .expect("a 1080p Pixeldrain stream with English subtitles");
    assert_eq!(direct["name"], "One Pace\n1080p");
    let description = direct["description"].as_str().unwrap();
    assert!(description.contains("EN Sub") && description.contains("Direct · Pixeldrain") && !description.is_empty(), "{description}");
    assert_eq!(direct["behaviorHints"]["bingeGroup"], "onepace-romance-dawn-direct");
    assert!(direct["behaviorHints"]["filename"].as_str().unwrap().contains("En Sub"));
    assert!(direct["behaviorHints"]["videoSize"].as_u64().unwrap() > 100_000_000);
    let core: CoreStream = serde_json::from_value((*direct).clone()).unwrap();
    assert!(matches!(core.source, StreamSource::Url { .. }), "a direct stream must parse as a URL source");
    assert_eq!((core.behavior_hints.not_web_ready, core.behavior_hints.binge_group.clone()), (false, Some("onepace-romance-dawn-direct".to_owned())));

    // A torrent fallback: info hash, public trackers, file name and size.
    let torrent = list.iter().find(|stream| stream.get("infoHash").is_some()).expect("a torrent fallback");
    assert!(torrent["name"].as_str().unwrap().starts_with("Torrent\n"));
    assert_eq!(torrent["infoHash"].as_str().unwrap().len(), 40);
    assert!(torrent["sources"].as_array().unwrap().len() >= 5);
    assert!(torrent["description"].as_str().unwrap().contains("Torrent / P2P fallback"));
    assert_eq!(torrent["behaviorHints"]["bingeGroup"], "onepace-romance-dawn-torrent");
    assert!(torrent["behaviorHints"]["filename"].as_str().unwrap().contains("Romance Dawn 01"));
    let core: CoreStream = serde_json::from_value((*torrent).clone()).unwrap();
    match &core.source {
        StreamSource::Torrent { info_hash, announce, .. } => {
            assert_eq!(hex::encode(info_hash), torrent["infoHash"].as_str().unwrap());
            assert!(announce.len() >= 5);
        }
        other => panic!("a torrent stream must parse as a torrent source: {other:?}"),
    }
    // A part inside an arc's batch torrent carries its file index, so the player opens the right file.
    let batch = ask("stream/series/onepace%3Aorange-town-02.json").unwrap();
    let batch_list = streams(&batch);
    let batch_torrent = batch_list.iter().find(|stream| stream.get("infoHash").is_some()).unwrap();
    assert_eq!(batch_torrent["fileIdx"], 1);
    assert!(batch_torrent["behaviorHints"]["filename"].as_str().unwrap().contains("Orange Town 02"));

    // The newest arc part: no Pixeldrain id yet, so One Pace's own link is the direct offer, with the torrent beside it.
    let newest = ask("stream/series/onepace%3Awano-63.json").unwrap();
    let list = streams(&newest);
    assert!(list.iter().any(|stream| stream["url"].as_str().is_some_and(|url| url.starts_with("https://onepace.net/go/wano-63?"))));
    let link = list.iter().find(|stream| stream["url"].as_str().is_some_and(|url| url.starts_with("https://onepace.net/go/"))).unwrap();
    assert!(link["description"].as_str().unwrap().contains("One Pace link"));
    assert_eq!(link["behaviorHints"]["notWebReady"], true);
    let torrent = list.iter().find(|stream| stream.get("infoHash").is_some()).unwrap();
    assert_eq!(torrent["infoHash"], "632e2a5b62653bc2a7c962defaef8be8755a6d14");
    assert_eq!(torrent["behaviorHints"]["videoSize"], 1_689_376_167u64);
    assert!(torrent["description"].as_str().unwrap().contains("standard cut"));

    // Extended cuts have their own direct streams and torrents.
    let egghead = ask("stream/series/onepace%3Aegghead-23.json").unwrap();
    let list = streams(&egghead);
    assert!(list.iter().any(|stream| stream["description"].as_str().unwrap().contains("Extended Cut") && stream["url"].as_str().is_some()));
    assert!(list.iter().any(|stream| stream.get("infoHash").is_some() && stream["description"].as_str().unwrap().contains("extended cut")));

    // The fractional Loguetown part and a special exist too.
    assert!(!streams(&ask("stream/series/onepace%3Aloguetown-01.5.json").unwrap()).is_empty());
    let special_answer = ask("stream/series/onepace%3Aone-piece-fan-letter-01.json").unwrap();
    let special = streams(&special_answer);
    assert!(special.iter().any(|stream| stream["url"].as_str().is_some_and(|url| url.starts_with("https://pixeldrain.net/api/file/"))));
    assert!(special.iter().any(|stream| stream.get("infoHash").is_some()));

    // What is not there.
    assert!(streams(&ask("stream/series/onepace%3Anot-an-episode.json").unwrap()).is_empty());
    assert!(streams(&ask("stream/movie/onepace%3Aromance-dawn-01.json").unwrap()).is_empty());
    assert!(ask("subtitles/series/onepace%3Aromance-dawn-01.json").unwrap_err().ends_with("404"));
}
