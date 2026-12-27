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
    env::forget_streams();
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
