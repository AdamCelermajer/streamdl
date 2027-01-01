//! Links, manifest texts, and the install sheet's calls (`stremio/addons.rs`), against addons
//! served by the test itself.

use std::collections::HashMap;
use std::io::{Read, Write};

use stremio_core::types::addon::DescriptorFlags;

use super::super::addons::*;
use super::*;

/// A page with this text is refused with 403.
const FORBIDDEN: &str = "forbidden";
/// What comes after this text takes a while.
const SLOW: &str = "slow:";
const SLOW_FOR: Duration = Duration::from_millis(4500);

/// A local web server: what it answers for each path (the text after "GET "), 404 for the rest.
pub(super) struct Site {
    port: u16,
    pages: Arc<Mutex<HashMap<String, String>>>,
}

impl Site {
    pub(super) fn new() -> Site {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let pages: Arc<Mutex<HashMap<String, String>>> = Default::default();
        let served = pages.clone();
        std::thread::spawn(move || {
            for conn in listener.incoming() {
                let Ok(mut conn) = conn else { continue };
                let _ = conn.set_read_timeout(Some(Duration::from_secs(5)));
                let mut buf = Vec::new();
                let mut byte = [0u8; 1];
                // A TLS hello (https asked of this http server) has no line end: closed at once.
                while !buf.ends_with(b"\r\n\r\n") && !(buf.len() == 1 && buf[0] == 0x16) {
                    match conn.read(&mut byte) {
                        Ok(1) => buf.push(byte[0]),
                        _ => break,
                    }
                }
                let text = String::from_utf8_lossy(&buf).into_owned();
                let path = text.split(' ').nth(1).unwrap_or("").to_owned();
                if path == "/stop" {
                    break;
                }
                let mut page = served.lock().unwrap().get(&path).cloned();
                if let Some(late) = page.as_deref().and_then(|p| p.strip_prefix(SLOW)).map(str::to_owned) {
                    std::thread::sleep(SLOW_FOR);
                    page = Some(late);
                }
                let (status, body) = match page {
                    Some(p) if p == FORBIDDEN => ("403 Forbidden", p),
                    Some(p) => ("200 OK", p),
                    None => ("404 Not Found", "not here".to_owned()),
                };
                let head = format!("HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                let _ = conn.write_all(head.as_bytes());
                let _ = conn.write_all(body.as_bytes());
            }
        });
        Site { port, pages }
    }

    pub(super) fn put(&self, path: &str, body: impl Into<String>) -> String {
        self.pages.lock().unwrap().insert(path.to_owned(), body.into());
        format!("http://127.0.0.1:{}{path}", self.port)
    }

    /// Nobody listens there any more.
    fn stop(self) {
        let mut conn = std::net::TcpStream::connect(("127.0.0.1", self.port)).unwrap();
        conn.write_all(b"GET /stop HTTP/1.1\r\n\r\n").unwrap();
        let _ = conn.read(&mut [0u8; 1]);
    }

    pub(super) fn pages_remove(&self, path: &str) {
        self.pages.lock().unwrap().remove(path);
    }
}

fn manifest(id: &str, name: &str, version: &str, hints: &str) -> String {
    format!(
        r#"{{"id":"{id}","name":"{name}","version":"{version}","description":"A test","types":["movie"],
            "resources":["stream"],"catalogs":[],"behaviorHints":{hints}}}"#
    )
}

fn descriptor(id: &str, url: &str, protected: bool) -> Descriptor {
    let manifest = serde_json::from_str(&manifest(id, id, "1.0.0", "{}")).unwrap();
    Descriptor { manifest, transport_url: Url::parse(url).unwrap(), flags: DescriptorFlags { official: false, protected } }
}

fn installed_urls() -> Vec<String> {
    stremio().addons().into_iter().map(|a| a.transport_url).collect()
}

// ---- links ----------------------------------------------------------------------------------

fn title(kind: &str, id: &str, video: Option<&str>) -> AppLink {
    AppLink::Title { kind: kind.to_owned(), meta_id: id.to_owned(), video_id: video.map(str::to_owned) }
}

fn addon(url: &str, host: &str) -> AppLink {
    AppLink::Addon { url: url.to_owned(), host: host.to_owned() }
}

fn unsupported(link: &str) -> bool {
    matches!(parse_link(link), AppLink::Unsupported { reason } if !reason.is_empty())
}

#[test]
fn addon_links_are_recognised() {
    let key = "stremio://torrents.example/apikey=SECRET/manifest.json";
    assert_eq!(parse_link(key), addon(key, "torrents.example"));
    assert!(!format!("{:?}", parse_link(key)).contains("SECRET"));
    assert_eq!(parse_link(" STREMIO://Example.com/manifest.json\n"), addon("STREMIO://Example.com/manifest.json", "example.com"));
    // The whole address behind the scheme.
    let inner = "https://example.com/x/manifest.json";
    assert_eq!(parse_link(&format!("stremio://{inner}")), addon(inner, "example.com"));
    assert_eq!(parse_link(&format!("stremio:///{inner}")), addon(inner, "example.com"));
    // A port is shown, a user name in the address is not taken for the host.
    assert_eq!(parse_link("stremio://192.168.1.5:7000/manifest.json"), addon("stremio://192.168.1.5:7000/manifest.json", "192.168.1.5:7000"));
    assert_eq!(parse_link("stremio://strem.io@evil.example/manifest.json"), addon("stremio://strem.io@evil.example/manifest.json", "evil.example"));
    // Letters that look like others are shown as what they are.
    assert!(matches!(parse_link("stremio://str\u{435}m.io/manifest.json"), AppLink::Addon { host, .. } if host.starts_with("xn--")));
    // A host may have the name of a page.
    assert!(matches!(parse_link("stremio://library/manifest.json"), AppLink::Addon { .. }));
}

#[test]
fn page_links_are_recognised() {
    assert_eq!(parse_link("stremio:///detail/movie/tt1254207"), title("movie", "tt1254207", None));
    assert_eq!(parse_link("stremio:///detail/movie/tt0066921/tt0066921"), title("movie", "tt0066921", Some("tt0066921")));
    assert_eq!(
        parse_link("stremio:///detail/series/tt0108778/tt0108778%3A1%3A1?autoPlay=true"),
        title("series", "tt0108778", Some("tt0108778:1:1"))
    );
    assert_eq!(parse_link("stremio:///detail/series/tt0108778:1:1"), title("series", "tt0108778", Some("tt0108778:1:1")));
    assert_eq!(parse_link("stremio:///detail/channel/yt_id:UCrDkAvw"), title("channel", "yt_id:UCrDkAvw", None));
    assert_eq!(parse_link("stremio://detail/movie/tt1254207/"), title("movie", "tt1254207", None));
    let player = "stremio:///player/eAEB/https%3A%2F%2Fa.example%2Fmanifest.json/https%3A%2F%2Fb.example%2Fmanifest.json/series/tt1/tt1%3A2%3A3";
    assert_eq!(parse_link(player), title("series", "tt1", Some("tt1:2:3")));

    let search = |query: &str| AppLink::Search { query: query.to_owned() };
    assert_eq!(parse_link("stremio:///search?search=the%20wire"), search("the wire"));
    assert_eq!(parse_link("stremio:///search?query=caf%C3%A9+noir"), search("café noir"));
    assert_eq!(parse_link("stremio:///search"), search(""));

    let discover = AppLink::Discover {
        addon_url: Some("https://v3-cinemeta.strem.io/manifest.json".to_owned()),
        kind: Some("movie".to_owned()),
        catalog_id: Some("top".to_owned()),
        genre: Some("Sci-Fi & Fantasy".to_owned()),
    };
    assert_eq!(
        parse_link("stremio:///discover/https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json/movie/top?genre=Sci-Fi%20%26%20Fantasy"),
        discover
    );
    assert_eq!(parse_link("stremio:///discover"), AppLink::Discover { addon_url: None, kind: None, catalog_id: None, genre: None });
    assert_eq!(parse_link("stremio:///board"), AppLink::Home);
    assert_eq!(parse_link("stremio://"), AppLink::Home);
    assert_eq!(parse_link("stremio:///library"), AppLink::Library);
    assert_eq!(parse_link("stremio:///addons/movie/all"), AppLink::Addons);
    assert_eq!(parse_link("stremio:///settings"), AppLink::Settings);
}

#[test]
fn other_links_are_refused_with_a_reason() {
    assert!(unsupported(""));
    assert!(unsupported("https://example.com/manifest.json"));
    assert!(unsupported("javascript:alert(1)"));
    assert!(unsupported("stremio:///calendar/2026/12"));
    assert!(unsupported("stremio:///player/eAEB"));
    assert!(unsupported("stremio:///player?externalPlayerSuccess=1"));
    assert!(unsupported("stremio:///detail/movie"));
    assert!(unsupported("stremio:///detail//tt1"));
    assert!(unsupported("stremio:///detail/movie/%FF%FE"));
    assert!(unsupported("stremio:///detail/movie/tt1%0A%00"));
    assert!(unsupported(&format!("stremio:///detail/movie/{}", "a".repeat(5000))));
    assert!(unsupported(&format!("stremio://example.com/{}/manifest.json", "a".repeat(70_000))));
    assert!(unsupported("stremio://exa mple/manifest.json"));
    assert!(unsupported("stremio://[::1/manifest.json"));
    // The reason never repeats the link.
    for link in ["stremio:///nothing/SECRET", "stremio://[SECRET/manifest.json"] {
        assert!(matches!(parse_link(link), AppLink::Unsupported { reason } if !reason.contains("SECRET")));
    }
}

// ---- texts ----------------------------------------------------------------------------------

#[test]
fn texts_of_a_manifest_are_cleaned() {
    assert_eq!(clean_line("  Examplio \n RD\t+ ", 80), "Examplio RD +");
    assert_eq!(clean_line("Q&amp;A", 80), "Q&A");
    // Turns the reading direction, or cannot be seen.
    assert_eq!(clean_line("Cinem\u{202E}eta\u{200B}\u{FEFF}\u{0}\u{1B}", 80), "Cinemeta");
    assert_eq!(clean_line("a\u{301}\u{301}\u{301}\u{301}\u{301}\u{301}b", 80), "a\u{301}\u{301}\u{301}b");
    assert_eq!(clean_line("\u{3164}\u{200D}\u{2800} \u{FE0F}", 80), "");
    // Emoji made of several stay whole.
    assert_eq!(clean_line("👨\u{200D}👩\u{200D}👧 TV", 80), "👨\u{200D}👩\u{200D}👧 TV");
    assert_eq!(clean_line(&"x".repeat(5000), 80), format!("{}…", "x".repeat(80)));

    assert_eq!(clean_text("One.\r\n\r\n\r\n\r\nTwo\nThree   four", 1000), "One.\n\nTwo\nThree four");
    assert_eq!(clean_text("See <a href='https://x.example'>here</a>.<br/>2 < 3 &lt;b&gt;", 1000), "See here.\n2 < 3 <b>");
    assert_eq!(clean_text("<<b>>", 10), "<>");
}

#[test]
fn a_hostile_manifest_gives_a_plain_addon() {
    let many: Vec<String> = (0..500).map(|i| format!("\"type{i}\"")).collect();
    let json = format!(
        r#"{{"id":"x","name":" \u202e ","version":"1.0.0","description":"\u200b","logo":"javascript:alert(1)","types":[{}],
            "resources":["stream","stream",""],"behaviorHints":{{"configurable":true,"adult":true}}}}"#,
        many.join(",")
    );
    let d = Descriptor {
        manifest: serde_json::from_str(&json).unwrap(),
        transport_url: Url::parse("https://a.example/KEY/manifest.json?x=1").unwrap(),
        flags: Default::default(),
    };
    let addon = map::addon(&d);
    assert_eq!((addon.name.as_str(), addon.host.as_str()), ("a.example", "a.example"));
    assert_eq!((addon.description, addon.logo), (None, None));
    assert_eq!(addon.types.len(), 30);
    assert_eq!(addon.resources, ["stream"]);
    assert_eq!(addon.configure_url.as_deref(), Some("https://a.example/KEY/configure?x=1"));
    assert!(addon.adult);

    // The old kind of addon has no configure page.
    let old = Descriptor { transport_url: Url::parse("https://a.example/stremio/v1").unwrap(), ..d.clone() };
    assert_eq!(map::addon(&old).configure_url, None);
    let file = Descriptor {
        manifest: serde_json::from_str(&json.replace("javascript:alert(1)", "file:///etc/hosts")).unwrap(),
        ..d
    };
    assert_eq!(map::addon(&file).logo, None);
}

// ---- lists ----------------------------------------------------------------------------------

#[test]
fn an_addon_is_replaced_in_its_place() {
    let list = [descriptor("a", "https://a.example/manifest.json", true), descriptor("b", "https://b.example/1/manifest.json", false), descriptor("c", "https://c.example/manifest.json", false)];
    let old = list[1].transport_url.clone();
    let urls = |l: Vec<Descriptor>| l.into_iter().map(|d| d.transport_url.to_string()).collect::<Vec<_>>();
    let new = descriptor("b", "https://b.example/2/manifest.json", false);
    assert_eq!(
        urls(replaced(&list, &old, new)),
        ["https://a.example/manifest.json", "https://b.example/2/manifest.json", "https://c.example/manifest.json"]
    );
    // The new address is installed already: once in the list.
    let there = descriptor("c", "https://c.example/manifest.json", false);
    assert_eq!(urls(replaced(&list, &old, there)), ["https://a.example/manifest.json", "https://c.example/manifest.json"]);
}

#[test]
fn addons_are_put_in_another_order_and_stay_in_it() {
    let list: Vec<Descriptor> = ["a", "b", "c", "d"].iter().map(|n| descriptor(n, &format!("https://{n}.example/manifest.json"), *n == "a")).collect();
    let order = |names: &str| -> String {
        let urls: Vec<String> = names.chars().map(|n| format!("https://{n}.example/manifest.json")).collect();
        arranged(&list, &urls).iter().map(|d| d.manifest.id.as_str()).collect()
    };
    assert_eq!(order("dcba"), "dcba");
    // Only some are named: they change places with each other. Unknown and repeated ones count for nothing.
    assert_eq!(order("da"), "dbca");
    assert_eq!(order("xcbc"), "acbd");
    assert_eq!(order(""), "abcd");

    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let before = installed_urls();
    let urls: Vec<String> = ["one", "two", "three"].iter().map(|n| site.put(&format!("/{n}/manifest.json"), manifest(&format!("test.{n}"), n, "1.0.0", "{}"))).collect();
    for url in &urls {
        runtime().block_on(s.install_addon(url.clone())).expect("install");
    }
    // The last one to the very front, before those that cannot be removed.
    let mut wanted = vec![urls[2].clone()];
    wanted.extend(before.iter().cloned());
    wanted.extend([urls[1].clone(), urls[0].clone()]);
    runtime().block_on(s.arrange_addons(wanted.clone())).expect("arrange");
    assert_eq!(installed_urls(), wanted);
    // It is stored.
    let file = data_root().join("files").join("stremio").join("profile.json");
    let places = || -> Option<Vec<usize>> { let text = stored_text(&file)?; [&urls[2], &urls[1], &urls[0]].iter().map(|u| text.find(u.as_str())).collect() };
    wait_until("the stored order", Duration::from_secs(5), || places().is_some_and(|p| p.is_sorted()));
    for url in urls {
        runtime().block_on(s.remove_addon(url)).expect("remove");
    }
    assert_eq!(installed_urls(), before);
}

#[test]
fn an_offer_names_the_copies_that_can_be_replaced() {
    let list = [descriptor("x", "https://p.example/manifest.json", true), descriptor("x", "https://a.example/1/manifest.json", false), descriptor("y", "https://a.example/2/manifest.json", false)];
    let new = offer(&descriptor("x", "https://a.example/3/manifest.json", false), &list);
    assert_eq!(new.state, AddonOfferState::New);
    assert_eq!(new.copies.iter().map(|a| a.transport_url.as_str()).collect::<Vec<_>>(), ["https://a.example/1/manifest.json"]);
    let same = offer(&list[1], &list);
    assert_eq!((same.state, same.copies.len()), (AddonOfferState::Installed, 0));
    let mut changed = list[1].clone();
    changed.manifest.version = semver::Version::new(2, 0, 0);
    assert_eq!(offer(&changed, &list).state, AddonOfferState::Changed);
}

#[test]
fn the_public_list_leaves_out_what_a_phone_cannot_use() {
    let official = vec![
        descriptor("com.linvo.cinemeta", CINEMETA, false),
        descriptor("local", "http://127.0.0.1:11470/local-addon/manifest.json", true),
    ];
    let mut spoof = descriptor("z", "https://z.example/manifest.json", true);
    spoof.flags.official = true;
    let community = vec![spoof, descriptor("twice", CINEMETA, false), descriptor("ftp", "ftp://z.example/manifest.json", false)];
    let list = browse_list(official, community);
    let seen: Vec<(&str, bool, bool)> = list.iter().map(|a| (a.id.as_str(), a.official, a.protected)).collect();
    assert_eq!(seen, [("com.linvo.cinemeta", true, true), ("z", false, false)]);
}

const CINEMETA: &str = "https://v3-cinemeta.strem.io/manifest.json";

// ---- check, install, replace ----------------------------------------------------------------

#[test]
fn an_addon_is_checked_installed_configured_and_replaced() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let before = installed_urls();
    let plain = site.put("/manifest.json", manifest("test.replace", "Test", "1.0.0", r#"{"configurable":true}"#));
    let last = site.put("/last/manifest.json", manifest("test.last", "Last", "1.0.0", "{}"));

    // Looking at it installs nothing. No scheme said: https is tried, then http (home network).
    let offer = runtime().block_on(s.check_addon(plain.replace("http://", "stremio://"))).expect("check");
    assert_eq!((offer.addon.transport_url.as_str(), offer.state), (plain.as_str(), AddonOfferState::New));
    assert_eq!(offer.addon.configure_url, Some(plain.replace("manifest.json", "configure")));
    assert_eq!(installed_urls(), before);

    // What was shown is installed, also when the server says something else by now.
    site.put("/manifest.json", manifest("test.replace", "Changed", "1.0.1", r#"{"configurable":true}"#));
    let installed = runtime().block_on(s.install_addon(plain.clone())).expect("install");
    assert_eq!(installed.name, "Test");
    runtime().block_on(s.install_addon(last.clone())).expect("install the last one");
    assert_eq!(runtime().block_on(s.check_addon(plain.clone())).unwrap().state, AddonOfferState::Changed);
    assert_eq!(runtime().block_on(s.install_addon(plain.clone())).unwrap().name, "Changed");
    assert_eq!(runtime().block_on(s.check_addon(plain.clone())).unwrap().state, AddonOfferState::Installed);

    // Configured: another address, in the same place.
    let set_up = site.put("/key=SECRET/manifest.json", manifest("test.replace", "Test RD", "1.0.1", r#"{"configurable":true}"#));
    let offer = runtime().block_on(s.check_addon(set_up.clone())).expect("check the configured one");
    assert_eq!(offer.state, AddonOfferState::New);
    assert_eq!(offer.copies.iter().map(|a| a.transport_url.as_str()).collect::<Vec<_>>(), [plain.as_str()]);
    let replaced = runtime().block_on(s.replace_addon(set_up.clone(), plain.clone())).expect("replace");
    assert_eq!(replaced.transport_url, set_up);
    let mut expected = before.clone();
    expected.extend([set_up.clone(), last.clone()]);
    assert_eq!(installed_urls(), expected);
    // It is stored.
    let file = data_root().join("files").join("stremio").join("profile.json");
    wait_until("the profile file", Duration::from_secs(5), || stored_text(&file).is_some_and(|t| t.contains("key=SECRET") && t.contains("/last/")));

    // The old one is gone now; a second copy next to it is allowed.
    assert!(matches!(runtime().block_on(s.replace_addon(plain.clone(), plain.replace("/manifest", "/x/manifest"))), Err(CoreError::NotFound { .. })));
    runtime().block_on(s.install_addon(plain.clone())).expect("a second copy");
    assert_eq!(installed_urls().len(), expected.len() + 1);

    // A stream of the address that was replaced is asked at the new one.
    let stream = |addon_url: &str, addon_name: &str| StreamItem {
        id: "s".to_owned(),
        name: None,
        description: None,
        source: StreamSource::Url { url: "https://cdn.example/x".to_owned() },
        filename: None,
        size_bytes: None,
        headers: HashMap::new(),
        binge_group: None,
        addon_url: addon_url.to_owned(),
        addon_name: addon_name.to_owned(),
        kind: "movie".to_owned(),
        meta_id: "tt1".to_owned(),
        video_id: "tt1".to_owned(),
        playable: true,
        downloadable: true,
        subtitles: Vec::new(),
    };
    let gone = plain.replace("/manifest", "/key=OLD/manifest");
    assert_eq!(s.addon_of_stream(&stream(&plain, "Test RD")).map(String::from), Some(plain.clone()));
    assert_eq!(s.addon_of_stream(&stream(&gone, "Test RD")).map(String::from), Some(set_up.clone()));
    assert_eq!(s.addon_of_stream(&stream(&gone, "Other")), None);

    for url in [&plain, &set_up, &last] {
        runtime().block_on(s.remove_addon(url.clone())).expect("remove");
    }
    assert_eq!(installed_urls(), before);
}

#[test]
fn what_cannot_be_installed_is_refused_and_names_only_the_host() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let before = installed_urls();
    let must = site.put("/must/manifest.json", manifest("test.must", "Must", "1.0.0", r#"{"configurable":true,"configurationRequired":true}"#));
    let offer = runtime().block_on(s.check_addon(must.clone())).expect("check");
    assert!(offer.addon.configuration_required);
    assert!(matches!(runtime().block_on(s.install_addon(must.clone())), Err(CoreError::InvalidInput { .. })));
    assert!(matches!(runtime().block_on(s.replace_addon(must, before[1].clone())), Err(CoreError::InvalidInput { .. })));

    // A protected addon is never replaced.
    let fine = site.put("/fine/manifest.json", manifest("com.linvo.cinemeta", "Fine", "1.0.0", "{}"));
    let protected = s.addons().into_iter().find(|a| a.protected).expect("a protected addon");
    assert!(runtime().block_on(s.check_addon(fine.clone())).unwrap().copies.is_empty());
    assert!(matches!(runtime().block_on(s.replace_addon(fine, protected.transport_url.clone())), Err(CoreError::InvalidInput { .. })));
    assert_eq!(installed_urls(), before);

    let host = format!("127.0.0.1:{}", site.port);
    let refused = |url: String| match runtime().block_on(s.check_addon(url)) {
        Err(CoreError::InvalidInput { reason }) => ("invalid", reason),
        Err(CoreError::Network { reason }) => ("network", reason),
        other => panic!("{other:?}"),
    };
    let page = site.put("/SECRET1/manifest.json", "<html>hello</html>");
    let no_id = site.put("/SECRET2/manifest.json", manifest(" ", "x", "1.0.0", "{}"));
    let huge = site.put("/SECRET3/manifest.json", manifest("big", &"x".repeat(3 * 1024 * 1024), "1.0.0", "{}"));
    let missing = format!("http://{host}/SECRET4/manifest.json");
    for url in [page, no_id, huge, missing] {
        let (kind, reason) = refused(url);
        assert_eq!(kind, "invalid", "{reason}");
        assert!(reason.contains(&host) && !reason.contains("SECRET"), "{reason}");
    }
    let nobody = local_addon(None).to_string().replace("/manifest", "/SECRET5/manifest");
    let (kind, reason) = refused(nobody);
    assert!(kind == "network" && reason.contains("127.0.0.1") && !reason.contains("SECRET"), "{kind}: {reason}");
}

#[test]
#[ignore = "network: Stremio's public list"]
fn the_public_list_has_addons() {
    let s = stremio();
    let list = runtime().block_on(s.addon_collection(false)).expect("the list");
    let official = list.iter().filter(|a| a.official).count();
    assert!(official >= 4 && list.len() > official + 50, "{official} of {}", list.len());
    assert!(list[0].official && list.iter().any(|a| a.protected));
    assert!(list.iter().all(|a| !a.name.is_empty() && !a.host.is_empty() && !a.host.starts_with("127.")));
    assert!(list.iter().any(|a| a.configuration_required && a.configure_url.is_some()));
    eprintln!("{} addons, {official} official, {} without a picture", list.len(), list.iter().filter(|a| a.logo.is_none()).count());
    // Kept: the second answer comes at once.
    let start = Instant::now();
    assert_eq!(runtime().block_on(s.addon_collection(false)).unwrap(), list);
    assert!(start.elapsed() < Duration::from_millis(50));
}

/// "Try again": the link that the addon gives now, else the old one.
#[test]
fn a_dead_link_is_asked_for_again() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let url = site.put("/fresh/manifest.json", manifest("test.fresh", "Fresh", "1.0.0", "{}"));
    runtime().block_on(s.install_addon(url.clone())).expect("install");
    let answer = |link: &str| {
        format!(
            r#"{{"streams":[{{"name":"720p","url":"https://files.example/other","behaviorHints":{{"filename":"b.mkv"}}}},
                {{"name":"1080p","{link}","behaviorHints":{{"filename":"a.mkv"}}}}]}}"#
        )
        .replace("\"url=", "\"url\":\"")
        .replace("\"infoHash=", "\"infoHash\":\"")
    };
    let path = "/fresh/stream/movie/tt1.json";
    // (The app asks no addon at an address of the device for a list: the row is made here.)
    let origin = map::StreamOrigin { external: false, addon_url: &url, addon_name: "Fresh", kind: "movie", meta_id: "tt1", video_id: "tt1", id_prefix: "a0", torrents: true };
    let sent = r#"{"name":"1080p","url":"https://files.example/a?t=1","behaviorHints":{"filename":"a.mkv"}}"#;
    let old = map::stream_item(&serde_json::from_str(sent).unwrap(), 1, &origin);
    let link = |x: &StreamItem| if let StreamSource::Url { url } = &x.source { url.clone() } else { format!("{:?}", x.source) };
    assert_eq!(link(&old), "https://files.example/a?t=1");
    let fresh = |x: &StreamItem| runtime().block_on(s.fresh_stream(x.clone()));

    site.put(path, answer("url=https://files.example/a?t=2"));
    let new = fresh(&old);
    assert_eq!(link(&new), "https://files.example/a?t=2");
    assert_eq!((new.id.as_str(), new.name.as_deref()), (old.id.as_str(), Some("1080p")));
    // Its subtitles come along, also without an id.
    let files = r#"","subtitles":[{"url":"https://files.example/a.srt","lang":"eng"}],"x":""#;
    site.put(path, answer(&format!("url=https://files.example/a?t=3{files}")));
    let new = fresh(&old);
    assert_eq!(link(&new), "https://files.example/a?t=3");
    assert_eq!(new.subtitles.iter().map(|t| (t.lang.as_str(), t.url.as_str(), t.addon_name.as_str())).collect::<Vec<_>>(), [("eng", "https://files.example/a.srt", "Fresh")]);
    // A torrent now, nothing any more, no such addon: the old link.
    site.put(path, answer("infoHash=0123456789abcdef0123456789abcdef01234567"));
    assert_eq!(fresh(&old), old);
    site.put(path, r#"{"streams":[]}"#);
    assert_eq!(fresh(&old), old);
    site.pages_remove(path);
    assert_eq!(fresh(&old), old);
    runtime().block_on(s.remove_addon(url)).expect("remove");
    assert_eq!(fresh(&old), old);
}

/// Subtitles: an addon that needs long is waited for, is told what plays, and one that knows only the plain page is asked for it.
#[test]
fn every_addon_gives_its_subtitles() {
    let _home = home_lock();
    let s = stremio();
    let site = Site::new();
    let install = |id: &str, resources: &str| {
        let manifest = manifest(id, id, "1.0.0", "{}").replace(r#"["stream"]"#, resources);
        let url = site.put(&format!("/{id}/manifest.json"), manifest);
        runtime().block_on(s.install_addon(url.clone())).expect("install");
        url
    };
    let slow = install("test.subs.slow", r#"[{"name":"subtitles","types":["movie"],"idPrefixes":["tt"]}]"#);
    let plain = install("test.subs.plain", r#"["subtitles"]"#);
    let streams_only = install("test.no.subs", r#"["stream"]"#);
    let asked = s.subtitle_addons("movie", "tt1");
    let mine: Vec<_> = asked.iter().filter(|url| [&slow, &plain, &streams_only].contains(url)).collect();
    assert_eq!(mine, [&slow, &plain]);
    assert!(!s.subtitle_addons("series", "tt1:1:1").contains(&slow));

    let origin = map::StreamOrigin { external: false, addon_url: "", addon_name: "", kind: "movie", meta_id: "tt1", video_id: "tt1", id_prefix: "0", torrents: true };
    let film = r#"{"url":"https://files.example/a","behaviorHints":{"filename":"A Film-GROUP.mkv","videoSize":7}}"#;
    let film = map::stream_item(&serde_json::from_str(film).unwrap(), 0, &origin);
    let of = |url: &str, stream: Option<&StreamItem>| {
        let found = runtime().block_on(s.subtitles_of(url, "movie", "tt1", stream));
        found.into_iter().map(|t| format!("{} {} {}", t.addon_name, t.lang, t.url)).collect::<Vec<_>>()
    };
    let answer = |files: &str| format!(r#"{{"subtitles":[{files}],"cacheMaxAge":60}}"#);
    // (One entry nobody can read does not spoil the list.)
    let files = r#"{"id":"1","lang":"ron","url":"https://s.example/1.srt","label":7,"subGroup":"x","fonts":null},{"id":"2","lang":"ron"},{"id":3,"lang":"ro-RO","url":"https://s.example/3.srt"}"#;
    site.put("/test.subs.slow/subtitles/movie/tt1/filename=A%20Film-GROUP.mkv&videoSize=7.json", format!("{SLOW}{}", answer(files)));
    let start = Instant::now();
    assert_eq!(of(&slow, Some(&film)), ["test.subs.slow ron https://s.example/1.srt", "test.subs.slow ro-RO https://s.example/3.srt"]);
    assert!(start.elapsed() > SLOW_FOR);
    site.put("/test.subs.plain/subtitles/movie/tt1.json", answer(r#"{"id":"1","lang":"ron","url":"https://s.example/p.srt"}"#));
    assert_eq!(of(&plain, Some(&film)), ["test.subs.plain ron https://s.example/p.srt"]);
    assert_eq!(of(&plain, None), ["test.subs.plain ron https://s.example/p.srt"]);
    assert!(of(&streams_only, None).is_empty());
    for url in [slow, plain, streams_only] {
        runtime().block_on(s.remove_addon(url)).expect("remove");
    }
}

#[test]
fn closed_in_the_last_seconds_is_the_end() {
    let event = |position_ms: i64, duration_ms: i64, event: PlaybackEvent| {
        ProgressReport {
            kind: "series".to_owned(), meta_id: "tt1".to_owned(), video_id: "tt1:1:1".to_owned(), name: String::new(), poster: None,
            season: Some(1), episode: Some(1), position_ms, duration_ms, event,
        }
        .settled()
        .event
    };
    const HOUR: i64 = 3_600_000;
    assert_eq!(event(HOUR - 5_000, HOUR, PlaybackEvent::Stopped), PlaybackEvent::Ended);
    assert_eq!(event(HOUR - 60_000, HOUR, PlaybackEvent::Stopped), PlaybackEvent::Stopped);
    // Paused there, or still playing: not over.
    assert_eq!(event(HOUR - 5_000, HOUR, PlaybackEvent::Paused), PlaybackEvent::Paused);
    assert_eq!(event(HOUR - 5_000, HOUR, PlaybackEvent::Progress), PlaybackEvent::Progress);
    // A clip of 20 s, one that never started, one without a known length.
    assert_eq!(event(17_000, 20_000, PlaybackEvent::Stopped), PlaybackEvent::Stopped);
    assert_eq!(event(18_500, 20_000, PlaybackEvent::Stopped), PlaybackEvent::Ended);
    assert_eq!(event(0, 1_500, PlaybackEvent::Stopped), PlaybackEvent::Stopped);
    assert_eq!(event(HOUR, 0, PlaybackEvent::Stopped), PlaybackEvent::Stopped);
}

// ---- addons that mean harm ---------------------------------------------------------------------

/// Answers every request with `answer` and keeps what was asked.
fn answers(answer: String) -> (u16, Arc<Mutex<Vec<String>>>) {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let asked: Arc<Mutex<Vec<String>>> = Default::default();
    let kept = asked.clone();
    std::thread::spawn(move || {
        for conn in listener.incoming() {
            let Ok(mut conn) = conn else { continue };
            let mut buf = [0u8; 16 * 1024];
            let n = conn.read(&mut buf).unwrap_or(0);
            kept.lock().unwrap().push(String::from_utf8_lossy(&buf[..n]).to_lowercase());
            let _ = conn.write_all(answer.as_bytes());
        }
    });
    (port, asked)
}

/// The address of an addon can have a key in it: the server it redirects to does not get it.
#[test]
fn a_redirect_does_not_tell_where_it_came_from() {
    let (to, asked) = answers("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".to_owned());
    let (from, _) = answers(format!("HTTP/1.1 302 Found\r\nLocation: http://localhost:{to}/f.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
    let url = format!("http://127.0.0.1:{from}/key=SECRET/stream.json");
    let http = stremio().ctx.http.clone();
    runtime().block_on(async {
        http.get(&url).send().await.unwrap();
        fastdl::engine::build_client().unwrap().get(&url).send().await.unwrap();
    });
    let asked = asked.lock().unwrap();
    assert_eq!(asked.len(), 2);
    assert!(asked.iter().all(|a| !a.contains("secret") && !a.contains("referer")), "{asked:?}");
}

/// An answer that would take all memory is refused, and the app lives.
#[test]
fn an_answer_that_would_grow_is_refused() {
    stremio();
    let site = Site::new();
    let base = Url::parse(&site.put("/manifest.json", "{}")).unwrap();
    let genres = vec![r#""""#; 300_000].join(",");
    site.put("/catalog/movie/a.json", format!(r#"{{"metas":[{{"id":"a","type":"{}","name":"x","genres":[{genres}]}}]}}"#, "t".repeat(100_000)));
    site.put("/catalog/movie/b.json", r#"{"metas":[{"id":"a","type":"movie","name":"x","genres":["Drama","Drama"]}]}"#);
    let ask = |id: &str| runtime().block_on(resource(&base, &ResourcePath::without_extra("catalog", "movie", id), Duration::from_secs(20)));
    assert!(ask("a").is_err());
    let Ok(ResourceResponse::Metas { metas }) = ask("b") else { panic!("a normal answer passes") };
    assert_eq!(map::meta_preview(&metas[0]).genres, ["Drama"]);
    // stremio-core panics when the address gets too long.
    assert!(ask(&"x".repeat(70_000)).is_err());
}

#[test]
fn an_address_that_is_not_encrypted_is_shown_as_such() {
    let label = |u: &str| host_label(&Url::parse(u).unwrap());
    assert_eq!(label("https://a.example.org/manifest.json"), "a.example.org");
    assert_eq!(label("http://a.example.org:8080/manifest.json"), "http://a.example.org:8080");
    assert_eq!(label("http://192.168.1.5:7000/manifest.json"), "192.168.1.5:7000");
}

// ---- streams --------------------------------------------------------------------------------

/// An addon that is offline, one that refuses, and one that has nothing are three things; only
/// the one that refuses is helped by setting it up again.
#[test]
fn an_addon_that_is_offline_refuses_or_has_nothing() {
    let _home = home_lock();
    let s = stremio();
    let (site, off) = (Site::new(), Site::new());
    // A kind of its own: no other addon is asked.
    let of = |id: &str| manifest(id, id, "1.0.0", r#"{"configurable":true}"#).replace("movie", "sheettest");
    // This machine under a name that is not taken for the Stremio desktop app's own addon.
    let named = |url: String| url.replace("127.0.0.1", "localhost.");
    let gone = named(off.put("/manifest.json", of("Gone")));
    let refuses = named(site.put("/refuses/manifest.json", of("Refuses")));
    let empty = named(site.put("/empty/manifest.json", of("Empty")));
    site.put("/refuses/stream/sheettest/x1.json", FORBIDDEN);
    site.put("/empty/stream/sheettest/x1.json", r#"{"streams":[]}"#);
    for url in [&gone, &refuses, &empty] {
        runtime().block_on(s.install_addon(url.clone())).expect("install");
    }
    off.stop();

    let id = 4207;
    s.request_streams(id, "sheettest".to_owned(), "x1".to_owned(), "x1".to_owned());
    wait_until("StreamsFinished", Duration::from_secs(20), || stream_events(id).iter().any(|e| matches!(e, CoreEvent::StreamsFinished { .. })));
    let mut got: Vec<(String, Option<String>, bool)> = stream_events(id)
        .into_iter()
        .filter_map(|e| if let CoreEvent::StreamsLoaded { group, .. } = e { Some((group.addon_name, group.error, group.refused)) } else { None })
        .collect();
    got.sort();
    for url in [gone, refuses, empty] {
        runtime().block_on(s.remove_addon(url)).expect("remove");
    }
    assert_eq!(got, [
        ("Empty".to_owned(), None, false),
        ("Gone".to_owned(), Some("this addon is offline".to_owned()), false),
        ("Refuses".to_owned(), Some("the addon refused. It may have to be set up again".to_owned()), true),
    ]);
}

/// Of three addons the one that failed is asked again, and only that one.
#[test]
fn some_addons_can_be_asked_alone() {
    let _home = home_lock();
    let s = stremio();
    // A kind of its own: no other addon is asked. Each counts its requests for streams.
    let addon = |id: &str| {
        let about = manifest(id, id, "1.0.0", "{}").replace("movie", "alonetest");
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://localhost.:{}/manifest.json", listener.local_addr().unwrap().port());
        let asked = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let count = asked.clone();
        std::thread::spawn(move || {
            for mut conn in listener.incoming().flatten() {
                let mut head = [0u8; 4096];
                let n = conn.read(&mut head).unwrap_or(0);
                let body = if String::from_utf8_lossy(&head[..n]).contains("/stream/") {
                    count.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    r#"{"streams":[{"url":"https://a.example/film.mkv"}]}"#
                } else {
                    &about
                };
                let _ = write!(conn, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
            }
        });
        (url, asked)
    };
    let addons = [addon("Examplio"), addon("Other"), addon("Third")];
    for (url, _) in &addons {
        runtime().block_on(s.install_addon(url.clone())).expect("install");
    }
    let done = |id: i64| wait_until("StreamsFinished", Duration::from_secs(20), || stream_events(id).iter().any(|e| matches!(e, CoreEvent::StreamsFinished { .. })));
    let ids = |id: i64| -> Vec<(String, String)> {
        let of = |e| if let CoreEvent::StreamsLoaded { group, .. } = e { Some((group.addon_url, group.streams[0].id.clone())) } else { None };
        let mut ids: Vec<_> = stream_events(id).into_iter().filter_map(of).collect();
        ids.sort();
        ids
    };
    let title = || ("alonetest".to_owned(), "x2".to_owned(), "x2".to_owned());
    let (kind, meta, video) = title();
    s.request_streams(4208, kind, meta, video);
    done(4208);
    let (kind, meta, video) = title();
    s.request_streams_of(4209, kind, meta, video, vec![addons[1].0.clone()]);
    done(4209);
    let counts: Vec<usize> = addons.iter().map(|(_, asked)| asked.load(std::sync::atomic::Ordering::SeqCst)).collect();
    for (url, _) in &addons {
        runtime().block_on(s.remove_addon(url.clone())).expect("remove");
    }
    assert_eq!(counts, [1, 2, 1]);
    let CoreEvent::StreamsStarted { addon_names, addon_urls, .. } = &stream_events(4209)[0] else { panic!("no start") };
    assert_eq!((addon_names.as_slice(), addon_urls.as_slice()), (["Other".to_owned()].as_slice(), [addons[1].0.clone()].as_slice()));
    // The same stream has the same id, so none of another addon has it.
    let (all, again) = (ids(4208), ids(4209));
    assert_eq!((all.len(), again.len()), (3, 1));
    assert!(all.contains(&again[0]));
    assert_eq!(all.iter().map(|(_, id)| id).collect::<std::collections::HashSet<_>>().len(), 3);
}
