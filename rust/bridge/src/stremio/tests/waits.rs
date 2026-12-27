//! What is there already is not waited for: against addons served by the test itself, that take their time.

use std::io::{Read, Write};
use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};

use super::*;

/// An addon that answers every request after `takes`, and allows to keep the answer as `keep` says.
struct Addon {
    base: Url,
    asked: Arc<AtomicUsize>,
    /// The most requests it had at once.
    most: Arc<AtomicUsize>,
}

fn addon(name: &'static str, takes: u64, keep: &'static str) -> Addon {
    stremio(); // the Env (fetch) is set up with it
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    // This machine under a name that is not taken for the Stremio desktop app's own addon.
    let base = Url::parse(&format!("http://localhost.:{}/manifest.json", listener.local_addr().unwrap().port())).unwrap();
    let [asked, most, now]: [Arc<AtomicUsize>; 3] = Default::default();
    let addon = Addon { base, asked: asked.clone(), most: most.clone() };
    std::thread::spawn(move || {
        for mut conn in listener.incoming().flatten() {
            let (asked, most, now) = (asked.clone(), most.clone(), now.clone());
            std::thread::spawn(move || {
                let mut head = [0u8; 4096];
                let n = conn.read(&mut head).unwrap_or(0);
                let head = String::from_utf8_lossy(&head[..n]).into_owned();
                let title = format!(r#"{{"id":"zz_1","type":"movie","name":"{name}"}}"#);
                let body = if head.contains("/manifest.json") {
                    format!(
                        r#"{{"id":"{name}","name":"{name}","version":"1.0.0","types":["movie"],"catalogs":[{{"type":"movie","id":"all","extra":[{{"name":"genre","options":["a","b"]}}]}}],
                            "resources":["catalog",{{"name":"meta","types":["movie"],"idPrefixes":["zz_"]}}]}}"#
                    )
                } else {
                    asked.fetch_add(1, SeqCst);
                    most.fetch_max(now.fetch_add(1, SeqCst) + 1, SeqCst);
                    std::thread::sleep(Duration::from_millis(takes));
                    now.fetch_sub(1, SeqCst);
                    if head.contains("/meta/") { format!(r#"{{"meta":{title}}}"#) } else { format!(r#"{{"metas":[{title}]}}"#) }
                };
                let _ = write!(conn, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nCache-Control: {keep}\r\nConnection: close\r\n\r\n{body}", body.len());
            });
        }
    });
    addon
}

/// Installs `addons` in this order for as long as `then` runs.
fn with_installed(addons: &[&Addon], then: impl FnOnce(&Arc<Stremio>)) {
    let _home = home_lock();
    let s = stremio();
    for addon in addons {
        runtime().block_on(s.install_addon(addon.base.to_string())).expect("install");
    }
    env::forget_answers();
    then(s);
    for addon in addons {
        runtime().block_on(s.remove_addon(addon.base.to_string())).expect("remove");
    }
}

fn early(id: &str) -> Vec<String> {
    let events = EVENTS.lock().unwrap();
    events.iter().filter_map(|e| matches!(e, CoreEvent::MetaEarly { id: of, .. } if of == id).then(|| match e {
        CoreEvent::MetaEarly { meta, .. } => meta.name.clone(),
        _ => unreachable!(),
    })).collect()
}

#[test]
fn the_quicker_addons_details_are_there_before_the_better_ones() {
    let (better, quick) = (addon("better", 700, "no-store"), addon("quick", 0, "no-store"));
    let meta = |s: &Arc<Stremio>, id: &str| {
        let (s, id) = (s.clone(), id.to_owned());
        runtime().spawn(async move { s.meta("movie".to_owned(), id).await.unwrap().name })
    };
    with_installed(&[&better, &quick], |s| {
        let start = Instant::now();
        let details = meta(s, "zz_early");
        wait_until("the quick details", Duration::from_secs(5), || !early("zz_early").is_empty());
        let there = start.elapsed();
        assert_eq!((runtime().block_on(details).unwrap().as_str(), early("zz_early")), ("better", vec!["quick".to_owned()]));
        println!("details: {there:?}, the better ones: {:?}", start.elapsed());
        assert!(there < Duration::from_millis(400) && start.elapsed() >= Duration::from_millis(690));
    });
    // The first addon is the quicker one: nothing comes twice.
    with_installed(&[&quick, &better], |s| {
        assert_eq!((runtime().block_on(meta(s, "zz_first")).unwrap().as_str(), early("zz_first").len()), ("quick", 0));
    });
}

#[test]
fn catalogs_and_details_are_kept_as_long_as_their_addon_allows() {
    let (kept, new) = (addon("kept", 200, "public, max-age=600"), addon("new", 0, "max-age=600, no-store"));
    with_installed(&[&kept, &new], |s| {
        let took = |addon: &Addon, genre: Option<&str>| {
            let query = DiscoverQuery { addon_url: addon.base.to_string(), catalog_id: "all".to_owned(), kind: "movie".to_owned(), genre: genre.map(str::to_owned), skip: 0 };
            let start = Instant::now();
            assert_eq!(runtime().block_on(s.discover(query)).unwrap().items.len(), 1);
            (addon.asked.swap(0, SeqCst), start.elapsed())
        };
        let times = [took(&kept, None), took(&kept, Some("a")), took(&kept, None), took(&kept, Some("a"))];
        println!("there, another genre, and both again: {times:?}");
        assert_eq!(times.map(|(asked, _)| asked), [1, 1, 0, 0]);
        assert!(times[2].1 < Duration::from_millis(100));
        assert_eq!([took(&new, None).0, took(&new, None).0], [1, 1]);
        env::forget_answers();
        assert_eq!(took(&kept, None).0, 1);
    });
}

#[test]
fn who_asks_for_what_is_on_its_way_gets_that() {
    let _home = home_lock(); // (Other tests forget the answers.)
    let slow = addon("slow", 300, "no-store");
    let ask = |after: u64| {
        let (base, path) = (slow.base.clone(), ResourcePath::without_extra(META_RESOURCE_NAME, "movie", "zz_1"));
        async move {
            tokio::time::sleep(Duration::from_millis(after)).await;
            resource(&base, &path, META_TIMEOUT).await
        }
    };
    let start = Instant::now();
    let (first, second) = runtime().block_on(async { tokio::join!(ask(0), ask(200)) });
    println!("asked 200 ms later, there after {:?}", start.elapsed());
    assert!(first.is_ok() && first == second);
    assert_eq!(slow.asked.swap(0, SeqCst), 1);
    // The one that asked first goes away: the other gets its answer. Then it is asked anew.
    let (_, left) = runtime().block_on(async { tokio::join!(tokio::time::timeout(Duration::from_millis(100), ask(0)), ask(50)) });
    assert!(left.is_ok());
    assert!(runtime().block_on(ask(0)).is_ok());
    assert_eq!(slow.asked.load(SeqCst), 2);
}

#[test]
fn many_catalogs_do_not_wait_for_those_of_other_addons() {
    let addons: Vec<Addon> = (0..5).map(|_| addon("rows", 150, "no-store")).collect();
    let jobs = addons.iter().flat_map(|a| (0..10).map(|i| local_job(a.base.clone(), &format!("c{i}")))).collect();
    let start = Instant::now();
    let outcome = runtime().block_on(rows_as_they_come(jobs, std::future::pending::<()>(), |_, _| {}));
    println!("50 catalogs of 5 addons, 150 ms each: {:?}", start.elapsed());
    assert_eq!((outcome.rows, outcome.failed.len()), (50, 0));
    assert!(start.elapsed() < Duration::from_millis(1400)); // (About 450 ms, but a busy computer takes its time.)
    assert!(addons.iter().all(|a| a.most.load(SeqCst) <= ROWS_AT_ONE));
}
