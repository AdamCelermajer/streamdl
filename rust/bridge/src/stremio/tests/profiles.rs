//! Profiles, against a server on this computer that stands in for Stremio's and for the addons.
//!
//! stremio-core's `Env` is process-global, and these tests start the app more than once: each start
//! is a process of its own (`alone`). What the server knows goes from one to the next in a file.

use std::collections::BTreeMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::Path;

use serde_json::{json, Value};

use super::*;
use crate::Bridge;

const ALEX: &str = "alex";
const SAM: &str = "sam";
const KIDS: &str = "kids";
const PIN: &str = "1234";

#[derive(Clone, Copy)]
enum Trouble {
    /// Stremio's own error.
    Error(u64),
    /// An error page.
    Status(u16),
    Slow(u64),
    Never,
}

#[derive(Default, serde::Serialize, serde::Deserialize)]
struct State {
    users: BTreeMap<String, Value>,
    pins: BTreeMap<String, String>,
    addons: BTreeMap<String, Vec<Value>>,
    library: BTreeMap<String, BTreeMap<String, Value>>,
    /// Key -> user.
    sessions: BTreeMap<String, String>,
    made: u32,
    /// The addons' answers by path.
    files: BTreeMap<String, Value>,
    /// The records of the other profiles have the list, too.
    all_know: bool,
    #[serde(skip)]
    trouble: BTreeMap<String, Trouble>,
    /// (path, user)
    #[serde(skip)]
    asked: Vec<(String, String)>,
}

struct Server {
    port: u16,
    state: Mutex<State>,
}

type Answer = Result<Value, (u64, &'static str)>;

impl State {
    fn session(&mut self, id: &str) -> Value {
        self.made += 1;
        let key = format!("key-{id}-{}", self.made);
        self.sessions.insert(key.clone(), id.to_owned());
        json!({"authKey": key, "user": self.record(id)})
    }

    fn record(&self, id: &str) -> Value {
        let mut user = self.users[id].clone();
        if self.all_know && !user["parent_id"].is_null() {
            user["premiumPrefs"]["userProfiles"] = self.users[ALEX]["premiumPrefs"]["userProfiles"].clone();
        }
        user
    }

    /// What is not in the question stays as it is. An empty PIN takes it away.
    fn change(&mut self, id: &str, body: &Value) -> Answer {
        let profile = &mut self.users.get_mut(ALEX).unwrap()["premiumPrefs"]["userProfiles"][id];
        for name in ["name", "avatar", "canManageAddons"] {
            if !body[name].is_null() {
                profile[name] = body[name].clone();
            }
        }
        if body["gravatarHash"] == json!("") {
            profile.as_object_mut().unwrap().remove("gravatar");
        }
        if let Some(pin) = body["pin"].as_str() {
            profile["hasPin"] = json!(!pin.is_empty());
            self.pins.remove(id);
            if !pin.is_empty() {
                self.pins.insert(id.to_owned(), pin.to_owned());
            }
        }
        Ok(json!({"success": true}))
    }

    fn api(&mut self, path: &str, body: &Value) -> Answer {
        let text = |name: &str| body[name].as_str().unwrap_or_default().to_owned();
        if path == "login" {
            return match text("password").as_str() {
                "right" => Ok(self.session(ALEX)),
                _ => Err((3, "Wrong passphrase")),
            };
        }
        let key = text("authKey");
        let user = self.sessions.get(&key).cloned().ok_or((1, "Session does not exist"))?;
        self.asked.push((path.to_owned(), user.clone()));
        match path {
            "getUser" => Ok(self.record(&user)),
            "logout" => {
                self.sessions.remove(&key);
                Ok(json!({"success": true}))
            }
            "premiumPrefs/authenticateProfile" => {
                let id = text("profileId");
                if !self.users.contains_key(&id) {
                    return Err((50, "No such profile"));
                }
                if self.users[ALEX]["premiumPrefs"]["userProfiles"][&id]["locked"] == json!(true) {
                    return Err((55, "Profile is locked"));
                }
                match self.pins.get(&id) {
                    Some(pin) if *pin != text("pin") => Err((54, "Incorrect PIN.")),
                    _ => Ok(self.session(&id)),
                }
            }
            "premiumPrefs/createProfile" => {
                if self.users.len() >= 4 {
                    return Err((60, "No more profiles"));
                }
                let id = format!("new{}", self.users.len());
                self.users.insert(id.clone(), person(&id, Some(ALEX)));
                self.addons.insert(id.clone(), if body["cloneAddons"] == json!(true) { self.addons[&user].clone() } else { vec![] });
                self.library.insert(id.clone(), BTreeMap::new());
                self.change(&id, body)
            }
            "premiumPrefs/updateProfile" => self.change(&text("profileId"), body),
            "premiumPrefs/deleteProfile" => {
                let id = text("profileId");
                self.users.remove(&id);
                self.users.get_mut(ALEX).unwrap()["premiumPrefs"]["userProfiles"].as_object_mut().unwrap().remove(&id);
                self.sessions.retain(|_, of| *of != id);
                Ok(json!({"success": true}))
            }
            "addonCollectionGet" => Ok(json!({"addons": self.addons[&user], "lastModified": "2026-01-01T00:00:00Z"})),
            "addonCollectionSet" => {
                self.addons.insert(user, serde_json::from_value(body["addons"].clone()).unwrap());
                Ok(json!({"success": true}))
            }
            "datastoreMeta" => {
                let at = |item: &Value| serde_json::from_value::<CoreLibraryItem>(item.clone()).unwrap().mtime.timestamp_millis();
                Ok(self.library[&user].iter().map(|(id, item)| json!([id, at(item)])).collect())
            }
            "datastoreGet" => {
                let ids: Vec<String> = serde_json::from_value(body["ids"].clone()).unwrap();
                let all = body["all"] == json!(true);
                Ok(self.library[&user].iter().filter(|(id, _)| all || ids.contains(id)).map(|(_, item)| item.clone()).collect())
            }
            "datastorePut" => {
                for item in body["changes"].as_array().unwrap() {
                    self.library.get_mut(&user).unwrap().insert(item["_id"].as_str().unwrap().to_owned(), item.clone());
                }
                Ok(json!({"success": true}))
            }
            other => panic!("nobody should ask for {other}"),
        }
    }
}

fn person(id: &str, parent: Option<&str>) -> Value {
    json!({
        "_id": id, "email": format!("{id}@example.org"), "lastModified": "2026-01-01T00:00:00Z", "dateRegistered": "2025-01-01T00:00:00Z",
        "premium_expire": null, "premiumPrefs": {}, "parent_id": parent,
        "gdpr_consent": {"tos": true, "privacy": true, "marketing": false, "from": null},
    })
}

/// A film that was watched for a minute.
fn film(id: &str) -> Value {
    let at = chrono::DateTime::from_timestamp(1_790_000_000, 0).unwrap();
    let item = CoreLibraryItem {
        id: id.to_owned(),
        name: format!("The film {id}"),
        r#type: "movie".to_owned(),
        poster: None,
        poster_shape: Default::default(),
        removed: false,
        temp: false,
        ctime: Some(at),
        mtime: at,
        state: stremio_core::types::library::LibraryItemState { time_offset: 60_000, duration: 3_000_000, video_id: Some(id.to_owned()), last_watched: Some(at), ..Default::default() },
        behavior_hints: Default::default(),
    };
    serde_json::to_value(item).unwrap()
}

impl Server {
    /// An account with three profiles, each with an addon and a film of its own.
    fn fill(&self) {
        let mut s = self.state.lock().unwrap();
        for id in [ALEX, SAM, KIDS] {
            s.users.insert(id.to_owned(), person(id, (id != ALEX).then_some(ALEX)));
            s.library.insert(id.to_owned(), [(format!("tt-{id}"), film(&format!("tt-{id}")))].into());
            let manifest = json!({
                "id": format!("test.{id}"), "name": format!("Addon of {id}"), "version": "1.0.0", "types": ["movie"], "resources": ["catalog", "meta", "stream"],
                "catalogs": [{"type": "movie", "id": "one", "name": "One"}, {"type": "movie", "id": "two", "name": "Two"}],
            });
            s.addons.insert(id.to_owned(), vec![json!({"manifest": manifest, "transportUrl": self.addon(id), "flags": {}})]);
            for catalog in ["one", "two"] {
                let metas = json!({"metas": [{"id": format!("tt-{id}-{catalog}"), "type": "movie", "name": format!("{catalog} of {id}")}]});
                s.files.insert(format!("/{id}/catalog/movie/{catalog}.json"), metas);
            }
            let title = format!("tt-{id}");
            s.files.insert(format!("/{id}/meta/movie/{title}.json"), json!({"meta": {"id": title, "type": "movie", "name": title}}));
            let link = json!({"streams": [{"name": "1080p", "url": format!("https://files.example/{id}?t=new"), "behaviorHints": {"filename": "a.mkv"}}]});
            s.files.insert(format!("/{id}/stream/movie/{title}.json"), link);
        }
        s.users.get_mut(ALEX).unwrap()["premiumPrefs"]["userProfiles"] = json!({
            ALEX: {"name": "Alex", "gravatar": "https://pictures.example/alex"},
            SAM: {"name": "Sam", "hasPin": true, "avatar": 4},
            KIDS: {"name": "Kids", "canManageAddons": false},
        });
        s.pins.insert(SAM.to_owned(), PIN.to_owned());
    }

    fn addon(&self, id: &str) -> String {
        format!("http://127.0.0.1:{}/{id}/manifest.json", self.port)
    }

    fn trouble(&self, path: &str, trouble: impl Into<Option<Trouble>>) {
        let mut s = self.state.lock().unwrap();
        match trouble.into() {
            Some(trouble) => s.trouble.insert(path.to_owned(), trouble),
            None => s.trouble.remove(path),
        };
    }

    /// Changes what the server says of one profile.
    fn profile(&self, id: &str, change: impl FnOnce(&mut Value)) {
        change(&mut self.state.lock().unwrap().users.get_mut(ALEX).unwrap()["premiumPrefs"]["userProfiles"][id]);
    }

    fn delete(&self, id: &str) {
        let mut s = self.state.lock().unwrap();
        s.users.get_mut(ALEX).unwrap()["premiumPrefs"]["userProfiles"].as_object_mut().unwrap().remove(id);
        s.users.remove(id);
        s.sessions.retain(|_, user| user != id);
    }

    /// The questions since this was asked last, as "path user".
    fn asked(&self) -> Vec<String> {
        std::mem::take(&mut self.state.lock().unwrap().asked).into_iter().map(|(path, user)| format!("{path} {user}")).collect()
    }

    /// Where `user` is in a film, as the account knows it.
    fn place(&self, user: &str, film: &str) -> Option<i64> {
        self.state.lock().unwrap().library[user].get(film).map(|item| item["state"]["timeOffset"].as_i64().unwrap())
    }

    fn sessions(&self) -> Vec<String> {
        self.state.lock().unwrap().sessions.values().cloned().collect()
    }

    fn answer(&self, mut connection: TcpStream) -> Option<()> {
        let mut reader = BufReader::new(connection.try_clone().ok()?);
        let mut line = String::new();
        reader.read_line(&mut line).ok()?;
        let path = line.split(' ').nth(1)?.to_owned();
        let mut length = 0;
        loop {
            let mut header = String::new();
            reader.read_line(&mut header).ok()?;
            if header.trim().is_empty() {
                break;
            }
            if let Some(n) = header.to_ascii_lowercase().strip_prefix("content-length:") {
                length = n.trim().parse().ok()?;
            }
        }
        let mut body = vec![0; length];
        reader.read_exact(&mut body).ok()?;
        let body: Value = serde_json::from_slice(&body).unwrap_or_default();
        let api = path.strip_prefix("/api/");
        let trouble = self.state.lock().unwrap().trouble.get(api.unwrap_or(&path)).copied();
        let mut status = 200;
        let answer = match trouble {
            Some(Trouble::Error(code)) => json!({"error": {"message": "It does not want to", "code": code}}),
            Some(Trouble::Status(code)) => {
                status = code;
                Value::Null
            }
            Some(Trouble::Never) => {
                std::thread::sleep(Duration::from_secs(20));
                return None;
            }
            _ => {
                if let Some(Trouble::Slow(ms)) = trouble {
                    std::thread::sleep(Duration::from_millis(ms));
                }
                let mut s = self.state.lock().unwrap();
                match api {
                    Some(api) => match s.api(api, &body) {
                        Ok(result) => json!({"result": result}),
                        Err((code, message)) => json!({"error": {"message": message, "code": code}}),
                    },
                    None => s.files.get(&path).cloned().unwrap_or_else(|| {
                        status = 404;
                        Value::Null
                    }),
                }
            }
        };
        let text = answer.to_string();
        write!(connection, "HTTP/1.1 {status} X\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len()).ok()
    }
}

/// Runs each of `starts` in a process of its own, one after the other, with the same files and the
/// same server.
fn alone(test: &str, starts: &[fn(&App)]) {
    if let Ok(run) = std::env::var("PROFILES_RUN") {
        let run: (usize, u16, PathBuf) = serde_json::from_str(&run).unwrap();
        return one_start(run.0, run.1, &run.2, starts[run.0]);
    }
    let folder = tempfile::tempdir().unwrap();
    let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    for n in 0..starts.len() {
        let run = serde_json::to_string(&(n, port, folder.path())).unwrap();
        let out = std::process::Command::new(std::env::current_exe().unwrap())
            .args([&format!("stremio::tests::profiles::{test}"), "--exact", "--nocapture"])
            .env("PROFILES_RUN", run)
            .output()
            .unwrap();
        let text = String::from_utf8_lossy(&out.stdout) + String::from_utf8_lossy(&out.stderr);
        assert!(out.status.success() && text.contains("1 passed"), "start {n} of {test}:\n{text}");
    }
}

struct App {
    server: Arc<Server>,
    folder: PathBuf,
    bridge: OnceLock<Arc<Bridge>>,
}

impl std::ops::Deref for App {
    type Target = Bridge;
    fn deref(&self) -> &Bridge {
        self.bridge.get().expect("not started")
    }
}

fn one_start(n: usize, port: u16, folder: &Path, steps: fn(&App)) {
    let known = folder.join("server.json");
    let state = std::fs::read(&known).map(|json| serde_json::from_slice(&json).unwrap()).unwrap_or_default();
    let server = Arc::new(Server { port, state: Mutex::new(state) });
    if n == 0 {
        server.fill();
    }
    let listener = TcpListener::bind(("127.0.0.1", port)).unwrap();
    let there = server.clone();
    std::thread::spawn(move || {
        for connection in listener.incoming().flatten() {
            let server = there.clone();
            std::thread::spawn(move || server.answer(connection));
        }
    });
    super::super::env::PRETEND.set(format!("http://127.0.0.1:{port}/").parse().unwrap()).unwrap();
    let app = App { server: server.clone(), folder: folder.to_owned(), bridge: OnceLock::new() };
    steps(&app);
    app.written();
    std::fs::write(known, serde_json::to_vec(&*server.state.lock().unwrap()).unwrap()).unwrap();
}

impl App {
    fn start(&self, online: bool) {
        let dir = |name: &str| self.folder.join(name).to_string_lossy().into_owned();
        let config = BridgeConfig {
            data_dir: dir("files"),
            cache_dir: dir("cache"),
            downloads_dir: dir("Downloads"),
            app_version: "0.0.0-test".to_owned(),
            device_name: "test".to_owned(),
            online,
            storage_key: Some(vec![5u8; 32]),
            external_transfers: false,
            torrents: None,
            metered: false,
            library_dir: None,
            library_roots: Vec::new(),
        };
        assert!(self.bridge.set(Bridge::new(config, Box::new(Listener)).unwrap()).is_ok());
    }

    /// Started, and signed in with the main profile.
    fn sign_in(&self) {
        self.start(true);
        run(self.login("alex@example.org".to_owned(), "right".to_owned())).expect("sign in");
        self.server.asked();
        events();
    }

    /// Everything stored so far is on the disk.
    fn written(&self) {
        let (tx, rx) = std::sync::mpsc::channel();
        AppEnv::exec_sequential(async move { tx.send(()).unwrap() });
        rx.recv_timeout(Duration::from_secs(5)).unwrap();
    }

    fn switch(&self, id: &str, pin: Option<&str>) -> CoreResult<()> {
        run(self.switch_profile(id.to_owned(), pin.map(str::to_owned)))
    }

    /// Everything that is shown is of this profile.
    #[track_caller]
    fn is(&self, id: &str) {
        assert_eq!(self.user().unwrap().id, id);
        assert_eq!(self.ctx.who(), id);
        assert_eq!(self.library().iter().map(|i| i.id.clone()).collect::<Vec<_>>(), [format!("tt-{id}")]);
        assert_eq!(self.addons().iter().map(|a| a.transport_url.clone()).collect::<Vec<_>>(), [self.server.addon(id)]);
        let open: Vec<_> = self.profiles().into_iter().filter(|p| p.open).map(|p| p.id).collect();
        assert_eq!(open, [id]);
        let main_key = self.stremio.core.model().profile.master_key.is_some();
        assert_eq!(main_key, id != ALEX);
    }
}

fn run<T>(work: impl std::future::Future<Output = T>) -> T {
    runtime().block_on(work)
}

/// What the app was told since this was asked last.
fn events() -> Vec<CoreEvent> {
    std::mem::take(&mut *EVENTS.lock().unwrap())
}

fn watch(app: &App, film: &str, minutes: i64, event: PlaybackEvent) {
    let report = ProgressReport { kind: "movie".to_owned(), season: None, episode: None, ..report(film, film, minutes * 60_000, event) };
    run(app.report_progress(report)).unwrap();
}

#[test]
fn a_switch_brings_everything_and_takes_everything_along() {
    alone("a_switch_brings_everything_and_takes_everything_along", &[
        |app| {
            app.sign_in();
            app.is(ALEX);
            let list = app.profiles();
            let short: Vec<_> = list.iter().map(|p| (p.id.as_str(), p.name.as_str(), p.main, p.needs_pin, p.manages_addons, p.locked)).collect();
            assert_eq!(short, [(ALEX, "Alex", true, false, true, false), (KIDS, "Kids", false, false, false, false), (SAM, "Sam", false, true, true, false)]);
            assert_eq!((list[0].picture.as_deref(), list[2].avatar), (Some("https://pictures.example/alex"), Some(4)));

            app.remember_search("something".to_owned());
            app.switch(KIDS, None).unwrap();
            app.is(KIDS);
            assert!(app.recent_searches().is_empty());
            // (Those of signing in can still come before them.)
            let of_kids = |e: &CoreEvent| matches!(e, CoreEvent::AccountChanged { user: Some(user) } if user.id == KIDS);
            wait_until("the events", Duration::from_secs(5), || {
                EVENTS.lock().unwrap().iter().skip_while(|e| !of_kids(e)).any(|e| matches!(e, CoreEvent::LibraryChanged))
            });
            let told: Vec<_> = events().into_iter().skip_while(|e| !of_kids(e)).collect();
            assert!(told.iter().any(|e| matches!(e, CoreEvent::ProfilesChanged)) && told.iter().any(|e| matches!(e, CoreEvent::AddonsChanged)));

            // The PIN: none, a wrong one, the right one.
            for pin in [None, Some(""), Some("4321")] {
                assert!(matches!(app.switch(SAM, pin), Err(CoreError::WrongPin { .. })));
                app.is(KIDS);
            }
            app.switch(SAM, Some(PIN)).unwrap();
            app.is(SAM);
            assert_eq!(app.pin_needed(), None);
            app.switch(ALEX, None).unwrap();
            app.is(ALEX);
            app.switch(KIDS, None).unwrap();
            // Nothing of one is in another's account.
            for id in [ALEX, SAM, KIDS] {
                assert_eq!(app.server.state.lock().unwrap().library[id].len(), 1);
            }
        },
        |app| {
            app.start(false);
            app.is(KIDS);
            assert_eq!(app.pin_needed(), None);
            app.set_online(true);
            run(app.sync()).unwrap();
            app.switch(ALEX, None).unwrap();
            app.is(ALEX);
        },
        |app| {
            app.start(false);
            app.is(ALEX);
        },
    ]);
}

#[test]
fn what_waits_is_sent_first_or_there_is_no_switch() {
    alone("what_waits_is_sent_first_or_there_is_no_switch", &[
        |app| {
            app.sign_in();
            app.set_online(false);
            watch(app, "tt-alex", 20, PlaybackEvent::Started);
            watch(app, "tt-alex", 25, PlaybackEvent::Stopped);
            watch(app, "tt-new", 5, PlaybackEvent::Stopped);
            assert!(matches!(app.switch(KIDS, None), Err(CoreError::Network { .. })));
            assert_eq!(app.server.asked(), [] as [&str; 0]);
        },
        // Also what waits since an earlier start.
        |app| {
            app.start(false);
            // (Nothing gets through as soon as the network is back.)
            app.server.trouble("datastoreMeta", Trouble::Error(9));
            app.set_online(true);
            for path in ["datastoreMeta", "datastorePut"] {
                for trouble in [Trouble::Error(9), Trouble::Status(500), Trouble::Never] {
                    app.server.trouble(path, trouble);
                    let error = app.switch(KIDS, None).unwrap_err();
                    assert!(error.to_string().contains("could not be sent"), "{error}");
                    app.is(ALEX);
                    assert_eq!(app.resume_position("tt-alex".to_owned(), "tt-alex".to_owned()), 25 * 60_000);
                }
                assert!(!app.server.asked().iter().any(|q| q.contains("authenticateProfile")));
                app.server.trouble(path, None);
            }
            assert_eq!(app.server.place(ALEX, "tt-alex"), Some(60_000));
            app.switch(KIDS, None).unwrap();
            app.is(KIDS);
            assert_eq!((app.server.place(ALEX, "tt-alex"), app.server.place(ALEX, "tt-new")), (Some(25 * 60_000), Some(5 * 60_000)));
            assert_eq!((app.server.place(KIDS, "tt-alex"), app.server.place(KIDS, "tt-new")), (None, None));
            app.switch(ALEX, None).unwrap();
            assert_eq!(app.resume_position("tt-alex".to_owned(), "tt-alex".to_owned()), 25 * 60_000);
        },
    ]);
}

/// Watched while the other profile is being loaded, by a device that cannot send it at once.
#[test]
fn a_change_during_the_switch_is_sent_too() {
    alone("a_change_during_the_switch_is_sent_too", &[|app| {
        app.sign_in();
        app.server.trouble("datastoreGet", Trouble::Slow(1_000));
        std::thread::scope(|s| {
            let switch = s.spawn(|| app.switch(KIDS, None));
            wait_until("the profile", Duration::from_secs(5), || app.server.asked().iter().any(|q| q == "addonCollectionGet kids"));
            app.server.trouble("datastorePut", Trouble::Status(500));
            watch(app, "tt-alex", 30, PlaybackEvent::Stopped);
            std::thread::sleep(Duration::from_millis(300));
            app.server.trouble("datastorePut", None);
            switch.join().unwrap().unwrap();
        });
        app.is(KIDS);
        assert_eq!((app.server.place(ALEX, "tt-alex"), app.server.place(KIDS, "tt-alex")), (Some(30 * 60_000), None));
    }]);
}

#[test]
fn whatever_fails_the_app_stays_where_it_is() {
    alone("whatever_fails_the_app_stays_where_it_is", &[|app| {
        app.sign_in();
        app.switch(KIDS, None).unwrap();
        for path in ["premiumPrefs/authenticateProfile", "addonCollectionGet", "datastoreGet"] {
            for trouble in [Trouble::Error(9), Trouble::Status(502), Trouble::Never] {
                app.server.trouble(path, trouble);
                let error = app.switch(ALEX, None).unwrap_err();
                match trouble {
                    Trouble::Error(_) => assert!(matches!(error, CoreError::Auth { .. }), "{path}: {error:?}"),
                    _ => assert!(matches!(error, CoreError::Network { .. }), "{path}: {error:?}"),
                }
                app.is(KIDS);
            }
            // Slow is no failure.
            app.server.trouble(path, Trouble::Slow(800));
            app.switch(ALEX, None).unwrap();
            app.is(ALEX);
            app.server.trouble(path, None);
            app.switch(KIDS, None).unwrap();
        }
        // Given up by the user.
        app.server.trouble("datastoreGet", Trouble::Slow(1_000));
        assert!(run(async { tokio::time::timeout(Duration::from_millis(400), app.switch_profile(ALEX.to_owned(), None)).await }).is_err());
        std::thread::sleep(Duration::from_millis(1_200));
        app.is(KIDS);
        // Two at once: one after the other.
        app.server.trouble("datastoreGet", None);
        let (a, b) = run(async { futures::join!(app.switch_profile(ALEX.to_owned(), None), app.switch_profile(SAM.to_owned(), Some(PIN.to_owned()))) });
        assert!(a.is_ok() && b.is_ok(), "{a:?} {b:?}");
        app.is(&app.ctx.who());
    }]);
}

#[test]
fn a_start_in_a_profile_with_a_pin_waits_for_it() {
    alone("a_start_in_a_profile_with_a_pin_waits_for_it", &[
        |app| {
            app.sign_in();
            app.switch(SAM, Some(PIN)).unwrap();
        },
        |app| {
            app.start(true);
            assert_eq!(app.pin_needed().unwrap().id, SAM);
            run(app.sync()).unwrap();
            app.set_online(true);
            std::thread::sleep(Duration::from_millis(500));
            let asked = app.server.asked();
            assert!(asked.iter().all(|q| q.starts_with("getUser")), "{asked:?}");
            events();
            for pin in [None, Some("4321")] {
                assert!(matches!(app.switch(SAM, pin), Err(CoreError::WrongPin { .. })));
                assert!(app.pin_needed().is_some());
            }
            app.switch(SAM, Some(PIN)).unwrap();
            assert_eq!(app.pin_needed(), None);
            assert!(events().iter().any(|e| matches!(e, CoreEvent::ProfilesChanged)));
            wait_until("the pull", Duration::from_secs(5), || app.server.asked().iter().any(|q| q == "addonCollectionGet sam"));
            app.is(SAM);
        },
        // Without a network: the PIN that was right on this device.
        |app| {
            app.start(false);
            assert_eq!(app.pin_needed().unwrap().id, SAM);
            assert!(matches!(app.switch(ALEX, None), Err(CoreError::Network { .. })));
            assert!(matches!(app.switch(SAM, Some("4321")), Err(CoreError::WrongPin { .. })));
            app.switch(SAM, Some(PIN)).unwrap();
            assert_eq!(app.pin_needed(), None);
            app.is(SAM);
        },
        // Stremio cannot be reached although there is a network; and one that this device does not know.
        |app| {
            app.start(true);
            app.server.trouble("premiumPrefs/authenticateProfile", Trouble::Never);
            assert!(matches!(app.switch(SAM, Some("4321")), Err(CoreError::WrongPin { .. })));
            std::fs::remove_file(app.folder.join("files/stremio/profile_pin.json")).unwrap();
            assert!(matches!(app.switch(SAM, Some(PIN)), Err(CoreError::Network { .. })));
            assert!(app.pin_needed().is_some());
            // Another profile can be opened.
            app.server.trouble("premiumPrefs/authenticateProfile", None);
            app.switch(ALEX, None).unwrap();
            assert_eq!(app.pin_needed(), None);
            app.is(ALEX);
            app.switch(SAM, Some(PIN)).unwrap();
        },
        // The PIN was taken away on Stremio's page.
        |app| {
            app.start(true);
            assert!(app.pin_needed().is_some());
            app.server.state.lock().unwrap().pins.clear();
            app.server.profile(SAM, |p| p["hasPin"] = json!(false));
            run(app.sync()).unwrap();
            wait_until("no PIN", Duration::from_secs(5), || app.pin_needed().is_none());
            wait_until("the pull", Duration::from_secs(5), || app.server.asked().iter().any(|q| q == "addonCollectionGet sam"));
        },
    ]);
}

#[test]
fn a_profile_that_was_deleted_does_not_open_without_its_pin() {
    alone("a_profile_that_was_deleted_does_not_open_without_its_pin", &[
        |app| {
            app.sign_in();
            app.switch(SAM, Some(PIN)).unwrap();
        },
        |app| {
            app.start(true);
            app.server.delete(SAM);
            assert_eq!(run(app.refresh_profiles()).unwrap().len(), 2);
            assert_eq!(app.pin_needed().unwrap().id, SAM);
            assert!(matches!(app.switch(SAM, Some(PIN)), Err(CoreError::NotFound { .. })));
            assert!(app.pin_needed().is_some());
            app.switch(ALEX, None).unwrap();
            app.is(ALEX);
            assert_eq!(app.pin_needed(), None);
        },
    ]);
}

#[test]
fn what_began_in_one_profile_does_not_land_in_another() {
    alone("what_began_in_one_profile_does_not_land_in_another", &[|app| {
        app.sign_in();
        run(app.saved_home());
        // Home is loading, a film plays, and a mark waits for the title's details.
        app.server.trouble("/alex/catalog/movie/two.json", Trouble::Slow(1_500));
        app.server.trouble("/alex/meta/movie/tt-alex.json", Trouble::Slow(1_500));
        app.request_home(1);
        wait_until("a row", Duration::from_secs(5), || home_events(1).len() == 1);
        watch(app, "tt-alex", 10, PlaybackEvent::Started);
        std::thread::scope(|s| {
            let mark = s.spawn(|| run(app.mark_watched("tt-alex".to_owned(), "tt-alex".to_owned(), true)));
            let page = s.spawn(|| run(app.meta("movie".to_owned(), "tt-alex".to_owned())));
            let ahead = s.spawn(|| run(app.look_ahead("movie".to_owned(), "tt-alex".to_owned())));
            std::thread::sleep(Duration::from_millis(200));
            app.switch(KIDS, None).unwrap();
            assert!(mark.join().unwrap().is_err() && page.join().unwrap().is_err() && ahead.join().unwrap().is_err());
        });
        assert!(app.stremio.metas.any("tt-alex").is_none());
        app.is(KIDS);
        wait_until("the end of Home", Duration::from_secs(5), || matches!(home_events(1).last(), Some(CoreEvent::HomeFinished { .. })));
        assert_eq!(home_events(1).len(), 2);
        assert!(run(app.saved_home()).is_empty());

        // The player of the film goes on for a moment.
        for event in [PlaybackEvent::Progress, PlaybackEvent::Paused, PlaybackEvent::Stopped, PlaybackEvent::Ended] {
            watch(app, "tt-alex", 40, event);
        }
        app.is(KIDS);
        assert_eq!((app.server.place(KIDS, "tt-alex"), app.server.place(ALEX, "tt-alex")), (None, Some(10 * 60_000)));
        // Started again here it is this one's.
        // (One after the other: this server keeps what comes last.)
        for (minutes, event) in [(3, PlaybackEvent::Started), (4, PlaybackEvent::Stopped)] {
            watch(app, "tt-alex", minutes, event);
            wait_until("the place", Duration::from_secs(5), || app.server.place(KIDS, "tt-alex") == Some(minutes * 60_000));
        }
        assert_eq!(app.server.place(ALEX, "tt-alex"), Some(10 * 60_000));

        app.request_home(2);
        wait_until("Home", Duration::from_secs(5), || matches!(home_events(2).last(), Some(CoreEvent::HomeFinished { .. })));
        let names: Vec<_> = home_events(2).into_iter().filter_map(|e| if let CoreEvent::HomeRowLoaded { row, .. } = e { Some(row.addon_name) } else { None }).collect();
        assert_eq!(names, ["Addon of kids", "Addon of kids"]);
        assert_eq!(run(app.saved_home()).len(), 2);
        app.switch(ALEX, None).unwrap();
        assert!(run(app.saved_home()).is_empty());
    }]);
}

#[test]
fn the_rows_of_the_last_time_are_read_as_the_app_starts() {
    fn names(app: &App) -> Vec<String> {
        run(app.saved_home()).into_iter().map(|row| row.row.addon_name).collect()
    }
    fn load(app: &App, id: i64) {
        app.request_home(id);
        wait_until("Home", Duration::from_secs(5), || matches!(home_events(id).last(), Some(CoreEvent::HomeFinished { .. })));
    }
    alone("the_rows_of_the_last_time_are_read_as_the_app_starts", &[
        |app| {
            app.sign_in();
            load(app, 1);
        },
        |app| {
            app.start(false);
            assert_eq!(names(app), ["Addon of alex", "Addon of alex"]);
            // Read once more, from the file.
            assert_eq!(names(app).len(), 2);
        },
        |app| {
            app.start(true);
            // Loaded before anybody asked for the saved ones: these are the ones that are given.
            app.server.state.lock().unwrap().files.get_mut("/alex/catalog/movie/one.json").unwrap()["metas"][0]["name"] = json!("newer");
            load(app, 1);
            assert_eq!(run(app.saved_home())[0].row.items[0].name, "newer");
        },
        |app| {
            app.start(true);
            // Nobody asked for them, and now somebody else is there.
            app.switch(KIDS, None).unwrap();
            assert!(names(app).is_empty());
        },
    ]);
}

#[test]
fn signing_out_ends_both_sessions() {
    alone("signing_out_ends_both_sessions", &[
        |app| {
            app.sign_in();
            app.switch(KIDS, None).unwrap();
            assert_eq!(app.server.sessions(), [ALEX, KIDS]);
            run(app.logout()).unwrap();
            wait_until("the sessions", Duration::from_secs(5), || app.server.sessions().is_empty());
            assert_eq!((app.user(), app.profiles(), app.pin_needed()), (None, Vec::new(), None));
            assert_eq!(app.ctx.who(), KIDS);
        },
        // A start while signed out: whose downloads these are is still known, and nobody is asked.
        |app| {
            app.start(true);
            run(app.sync()).unwrap();
            assert_eq!((app.user(), app.profiles().len(), app.ctx.who().as_str()), (None, 0, KIDS));
            assert!(run(app.refresh_profiles()).unwrap().is_empty());
            assert!(matches!(app.switch(ALEX, None), Err(CoreError::Auth { .. })));
            assert_eq!(app.server.asked(), [] as [&str; 0]);
            // In the middle of a switch.
            app.sign_in_again();
            app.is(ALEX);
            app.server.trouble("datastoreGet", Trouble::Slow(1_000));
            std::thread::scope(|s| {
                let switch = s.spawn(|| app.switch(KIDS, None));
                wait_until("the profile", Duration::from_secs(5), || app.server.asked().iter().any(|q| q == "addonCollectionGet kids"));
                run(app.logout()).unwrap();
                assert!(switch.join().unwrap().is_err());
            });
            assert_eq!((app.user(), app.ctx.who().as_str()), (None, ALEX));
        },
    ]);
}

impl App {
    fn sign_in_again(&self) {
        run(self.login("alex@example.org".to_owned(), "right".to_owned())).expect("sign in");
        self.server.asked();
    }
}

#[test]
fn an_account_without_profiles_is_as_before() {
    alone("an_account_without_profiles_is_as_before", &[
        |app| {
            app.server.state.lock().unwrap().users.insert(ALEX.to_owned(), person(ALEX, None));
            app.start(true);
            assert_eq!(app.ctx.who(), "");
            app.sign_in_again();
            assert_eq!((app.profiles(), app.pin_needed(), app.ctx.who().as_str()), (Vec::new(), None, ALEX));
            assert!(app.addons()[0].transport_url.contains("alex") && !app.addons()[0].protected);
        },
        // As the version before left it: it did not note who is open.
        |app| {
            std::fs::remove_file(app.folder.join("files/stremio/who.json")).unwrap();
            app.start(true);
            assert_eq!(app.ctx.who(), ALEX);
            run(app.sync()).unwrap();
            wait_until("the list", Duration::from_secs(5), || app.server.state.lock().unwrap().asked.iter().any(|(path, _)| path == "getUser"));
            assert!(app.profiles().is_empty());
            assert!(matches!(app.switch(KIDS, None), Err(CoreError::NotFound { .. })));
            // A stream of an addon that is not installed is as gone as before.
            assert!(matches!(run(app.stremio.refetch_stream(&stream_of(app, KIDS))), Err(CoreError::NotFound { .. })));
            // Profiles were made on Stremio's page.
            app.server.fill();
            assert_eq!(run(app.refresh_profiles()).unwrap().len(), 3);
        },
    ]);
}

#[test]
fn a_profile_that_was_deleted_or_is_not_in_the_plan() {
    alone("a_profile_that_was_deleted_or_is_not_in_the_plan", &[|app| {
        app.sign_in();
        // The app does not know it yet.
        app.server.profile(SAM, |p| p["locked"] = json!(true));
        assert!(matches!(app.switch(SAM, Some(PIN)), Err(CoreError::Locked { .. })));
        assert!(app.profiles().iter().any(|p| p.id == SAM && p.locked));
        app.server.profile(SAM, |p| p["locked"] = json!(false));
        app.switch(SAM, Some(PIN)).unwrap();
        app.server.delete(KIDS);
        assert!(matches!(app.switch(KIDS, None), Err(CoreError::NotFound { .. })));
        app.is(SAM);
        // The open one itself: what waits in it has nowhere to go, and it can be left.
        app.set_online(false);
        watch(app, "tt-sam", 20, PlaybackEvent::Stopped);
        app.set_online(true);
        app.server.delete(SAM);
        assert_eq!(run(app.refresh_profiles()).unwrap().iter().map(|p| p.id.as_str()).collect::<Vec<_>>(), [ALEX]);
        app.switch(ALEX, None).unwrap();
        app.is(ALEX);
    }]);
}

#[test]
fn a_profile_that_may_not_change_its_addons() {
    alone("a_profile_that_may_not_change_its_addons", &[|app| {
        // (Also when the profile's own record has the list.)
        app.server.state.lock().unwrap().all_know = true;
        app.sign_in();
        assert!(!app.addons()[0].protected);
        app.switch(KIDS, None).unwrap();
        app.server.asked();
        let (own, other) = (app.server.addon(KIDS), app.server.addon(SAM));
        assert!(app.addons().iter().all(|a| a.protected && a.configure_url.is_none()));
        assert!(matches!(run(app.install_addon(other.clone())), Err(CoreError::Unsupported { .. })));
        assert!(matches!(run(app.replace_addon(other.clone(), own.clone())), Err(CoreError::Unsupported { .. })));
        assert!(matches!(run(app.remove_addon(own.clone())), Err(CoreError::Unsupported { .. })));
        assert!(matches!(run(app.arrange_addons(vec![own])), Err(CoreError::Unsupported { .. })));
        assert_eq!(app.server.asked(), [] as [&str; 0]);
        app.is(KIDS);
        // It is allowed now.
        app.server.profile(KIDS, |p| p["canManageAddons"] = json!(true));
        assert!(run(app.refresh_profiles()).unwrap().iter().all(|p| p.manages_addons));
        run(app.remove_addon(app.server.addon(KIDS))).unwrap();
        assert!(app.server.state.lock().unwrap().addons[KIDS].is_empty());
    }]);
}

#[test]
fn hidden_catalogs_are_not_on_home() {
    alone("hidden_catalogs_are_not_on_home", &[|app| {
        let hide = |weights: Value| {
            let mut s = app.server.state.lock().unwrap();
            let user = s.users.get_mut(KIDS).unwrap();
            user["features"] = json!({"profiles": 3, "catalogWeights": true, "streamPresets": false, "downloads": false});
            user["premiumPrefs"]["catalogWeights"] = json!({"board": weights, "search": [], "streams": []});
        };
        hide(json!([-1, 2]));
        app.sign_in();
        let rows = || app.stremio.home_jobs().into_iter().map(|job| job.catalog_id).collect::<Vec<_>>();
        assert_eq!(rows(), ["one", "two"]);
        app.switch(KIDS, None).unwrap();
        assert_eq!(rows(), ["two"]);
        assert_eq!(app.discover_catalogs().len(), 2);
        hide(json!([1, -2]));
        wait_until("the events", Duration::from_secs(5), || events().iter().any(|e| matches!(e, CoreEvent::LibraryChanged)));
        run(app.refresh_profiles()).unwrap();
        assert_eq!(rows(), ["one"]);
        assert!(events().iter().any(|e| matches!(e, CoreEvent::AddonsChanged)));
    }]);
}

fn stream_of(app: &App, id: &str) -> StreamItem {
    let title = format!("tt-{id}");
    let (url, name) = (app.server.addon(id), format!("Addon of {id}"));
    let origin = map::StreamOrigin { addon_url: &url, addon_name: &name, kind: "movie", meta_id: &title, video_id: &title, id_prefix: "a0", torrents: true };
    let stream = json!({"name": "1080p", "url": format!("https://files.example/{id}?t=old"), "behaviorHints": {"filename": "a.mkv"}});
    map::stream_item(&serde_json::from_value(stream).unwrap(), 0, &origin)
}

#[test]
fn a_download_of_another_profile_gets_a_fresh_link() {
    alone("a_download_of_another_profile_gets_a_fresh_link", &[|app| {
        app.sign_in();
        for open in [ALEX, KIDS] {
            app.switch(open, None).unwrap();
            for id in [ALEX, SAM, KIDS] {
                let fresh = run(app.stremio.refetch_stream(&stream_of(app, id))).unwrap();
                assert!(matches!(&fresh.source, StreamSource::Url { url } if url.ends_with(&format!("{id}?t=new"))), "{fresh:?}");
            }
        }
    }]);
}

/// The addons of the profile did not come at a later pull: it keeps those it has, and gets them when
/// the network is back.
#[test]
fn addons_that_do_not_come_are_asked_for_again() {
    alone("addons_that_do_not_come_are_asked_for_again", &[|app| {
        app.sign_in();
        app.server.state.lock().unwrap().addons.insert(KIDS.to_owned(), Vec::new());
        app.switch(KIDS, None).unwrap();
        assert!(app.addons().is_empty());
        app.server.trouble("addonCollectionGet", Trouble::Status(500));
        assert!(run(app.sync()).is_err());
        let addon = app.server.state.lock().unwrap().addons[SAM].clone();
        app.server.state.lock().unwrap().addons.insert(KIDS.to_owned(), addon);
        app.server.trouble("addonCollectionGet", None);
        app.set_online(true);
        wait_until("the addons", Duration::from_secs(5), || app.addons().len() == 1);
    }]);
}

fn draft(name: &str, pin: Option<&str>) -> ProfileDraft {
    ProfileDraft { name: name.to_owned(), avatar: None, pin: pin.map(str::to_owned), manages_addons: true, copy_addons: true }
}

#[test]
fn a_profile_is_made_changed_and_deleted() {
    alone("a_profile_is_made_changed_and_deleted", &[
        |app| {
            app.sign_in();
            for bad in [draft("  ", None), draft("Mia", Some("12")), draft("Mia", Some("12a4"))] {
                assert!(matches!(run(app.save_profile(None, bad)), Err(CoreError::InvalidInput { .. })));
            }
            assert_eq!(app.server.asked(), [] as [&str; 0]);

            run(app.save_profile(None, ProfileDraft { avatar: Some(7), manages_addons: false, ..draft(" Mia ", Some("2468")) })).unwrap();
            let mia = app.profiles().into_iter().find(|p| p.name == "Mia").expect("in the list at once");
            assert_eq!((mia.avatar, mia.needs_pin, mia.manages_addons, mia.main, mia.open), (Some(7), true, false, false, false));
            assert!(events().iter().any(|e| matches!(e, CoreEvent::ProfilesChanged)));
            // Stremio's own reason, when it does not want to.
            assert!(run(app.save_profile(None, draft("One more", None))).unwrap_err().to_string().contains("No more profiles"));

            // With another name; the PIN stays, and goes when that is asked for.
            run(app.save_profile(Some(mia.id.clone()), draft("Mila", None))).unwrap();
            let now = || app.profiles().into_iter().find(|p| p.id == mia.id).unwrap();
            assert_eq!((now().name.as_str(), now().avatar, now().needs_pin, now().manages_addons), ("Mila", Some(7), true, true));
            run(app.save_profile(Some(mia.id.clone()), draft("Mila", Some("")))).unwrap();
            assert!(!now().needs_pin);

            // Another profile cannot do any of it.
            app.switch(&mia.id, None).unwrap();
            assert_eq!(app.addons()[0].transport_url, app.server.addon(ALEX));
            assert!(matches!(run(app.save_profile(None, draft("X", None))), Err(CoreError::Unsupported { .. })));
            assert!(matches!(run(app.delete_profile(KIDS.to_owned())), Err(CoreError::Unsupported { .. })));
            app.switch(ALEX, None).unwrap();

            assert!(matches!(run(app.delete_profile(ALEX.to_owned())), Err(CoreError::InvalidInput { .. })));
            run(app.delete_profile(mia.id.clone())).unwrap();
            assert!(app.profiles().iter().all(|p| p.id != mia.id));

            // The main one: a picture instead of the one it has, and a PIN.
            run(app.save_profile(Some(ALEX.to_owned()), ProfileDraft { avatar: Some(2), ..draft("Alex", Some(PIN)) })).unwrap();
            let alex = &app.profiles()[0];
            assert_eq!((alex.picture.as_deref(), alex.avatar, alex.needs_pin, alex.manages_addons), (None, Some(2), true, true));
            assert_eq!(app.pin_needed(), None);
        },
        // The new PIN is asked for at the next start, and is known without a network.
        |app| {
            app.start(false);
            assert_eq!(app.pin_needed().unwrap().id, ALEX);
            assert!(matches!(app.switch(ALEX, Some("0000")), Err(CoreError::WrongPin { .. })));
            app.switch(ALEX, Some(PIN)).unwrap();
            app.is(ALEX);
        },
    ]);
}

#[test]
fn the_first_profile_of_an_account_that_had_none() {
    alone("the_first_profile_of_an_account_that_had_none", &[|app| {
        let mut alex = person(ALEX, None);
        alex["features"] = json!({"profiles": 3, "catalogWeights": false, "streamPresets": false, "downloads": false});
        app.server.state.lock().unwrap().users = BTreeMap::from([(ALEX.to_owned(), alex)]);
        app.start(true);
        assert_eq!(app.profile_limit(), 0);
        app.sign_in_again();
        assert_eq!((app.profiles().len(), app.profile_limit()), (0, 3));
        run(app.save_profile(None, draft("Mia", None))).unwrap();
        let names: Vec<_> = app.profiles().into_iter().map(|p| p.name).collect();
        assert_eq!(names, ["Main profile", "Mia"]);
    }]);
}

#[test]
fn what_was_watched_without_a_network_is_sent_when_it_is_back() {
    alone("what_was_watched_without_a_network_is_sent_when_it_is_back", &[|app| {
        app.sign_in();
        app.set_online(false);
        watch(app, "tt-alex", 20, PlaybackEvent::Started);
        watch(app, "tt-alex", 40, PlaybackEvent::Stopped);
        assert_eq!(app.server.place(ALEX, "tt-alex"), Some(60_000));
        app.set_online(true);
        wait_until("the place", Duration::from_secs(5), || app.server.place(ALEX, "tt-alex") == Some(40 * 60_000));
        // Said again while it is there: nothing is asked.
        app.server.asked();
        app.set_online(true);
        std::thread::sleep(Duration::from_millis(200));
        assert_eq!(app.server.asked(), [] as [&str; 0]);
    }]);
}

#[test]
fn what_another_device_wrote_is_not_lost_when_a_film_starts() {
    alone("what_another_device_wrote_is_not_lost_when_a_film_starts", &[|app| {
        app.sign_in();
        let elsewhere = |times: u32| {
            let mut state = app.server.state.lock().unwrap();
            let item = state.library.get_mut(ALEX).unwrap().get_mut("tt-alex").unwrap();
            item["_mtime"] = json!(AppEnv::now());
            item["state"]["timesWatched"] = json!(times);
        };
        let times = || app.server.state.lock().unwrap().library[ALEX]["tt-alex"]["state"]["timesWatched"].clone();
        elsewhere(7);
        // (Times are compared to the second there.)
        std::thread::sleep(Duration::from_millis(1_100));
        watch(app, "tt-alex", 3, PlaybackEvent::Started);
        wait_until("the place", Duration::from_secs(5), || app.server.place(ALEX, "tt-alex") == Some(3 * 60_000));
        assert_eq!(times(), json!(7));

        // No answer: the place is kept all the same.
        app.server.trouble("datastoreGet", Trouble::Never);
        watch(app, "tt-alex", 9, PlaybackEvent::Started);
        assert_eq!(app.resume_position("tt-alex".to_owned(), "tt-alex".to_owned()), 9 * 60_000);
    }]);
}

/// The IPTV login is given once: every other device has it from the account.
#[test]
fn iptv_is_configured_once_for_all_devices() {
    fn login(app: &App) -> IptvLogin {
        IptvLogin { server: format!("http://127.0.0.1:{}", app.server.port), user: "me@home".to_owned(), password: "p&ss".to_owned(), adult: false }
    }
    fn addon(app: &App) -> Option<Addon> {
        app.addons().into_iter().find(|a| a.iptv)
    }
    fn channels(app: &App) -> u32 {
        run(app.iptv_state(addon(app).unwrap().transport_url)).unwrap().unwrap().channels
    }
    fn lists(app: &App) -> Vec<String> {
        app.discover_catalogs().into_iter().filter(|c| c.addon_name == "IPTV").map(|c| c.name).collect()
    }
    fn has(app: &App, action: &str, answer: Value) {
        app.server.state.lock().unwrap().files.insert(iptv::page(action), answer);
    }
    alone("iptv_is_configured_once_for_all_devices", &[
        // The computer: the only one where the login is typed.
        |app| {
            has(app, "", json!({"user_info": {"auth": 1, "status": "Active"}}));
            has(app, "get_live_categories", json!([{"category_id": "1", "category_name": "EU | FRANCE"}]));
            has(app, "get_live_streams", json!([{"num": 1, "name": "FR - TF1", "stream_id": 11, "category_id": "1"}]));
            for action in ["get_vod_categories", "get_vod_streams", "get_series_categories", "get_series"] {
                has(app, action, json!([]));
            }
            app.sign_in();
            run(app.configure_iptv(login(app), None)).unwrap();
            let named = |s: &State| s.addons[ALEX].iter().any(|a| a["manifest"]["id"] == "tv.iptv.player.addon" && a["manifest"]["catalogs"].as_array().is_some_and(|c| c.len() == 2));
            wait_until("the account", Duration::from_secs(10), || named(&app.server.state.lock().unwrap()));
            assert_eq!(lists(app), ["All channels", "France"]);
        },
        // The television, new, with nothing but the account.
        |app| {
            let tv = App { server: app.server.clone(), folder: app.folder.join("tv"), bridge: OnceLock::new() };
            tv.sign_in();
            assert_eq!(lists(&tv), ["All channels", "France"], "at once, before anything is downloaded");
            assert!(tv.iptv_login(addon(&tv).unwrap().transport_url) == Some(login(&tv)));
            tv.request_home(1);
            wait_until("the channels", Duration::from_secs(10), || channels(&tv) == 1);
            let url = addon(&tv).unwrap().transport_url;
            wait_until("the other lists", Duration::from_secs(10), || !run(tv.iptv_state(url.clone())).unwrap().unwrap().loading);

            // Meanwhile another addon was installed on the phone, and the provider has another country. What the
            // television then sends must not take the phone's addon away: without the account's list it sends nothing.
            let phones = tv.server.state.lock().unwrap().addons[SAM][0].clone();
            tv.server.state.lock().unwrap().addons.get_mut(ALEX).unwrap().push(phones.clone());
            has(&tv, "get_live_categories", json!([{"category_id": "1", "category_name": "EU | FRANCE"}, {"category_id": "2", "category_name": "EU | GERMANY"}]));
            has(&tv, "get_live_streams", json!([{"num": 1, "name": "FR - TF1", "stream_id": 11, "category_id": "1"}, {"num": 2, "name": "DE - ARD", "stream_id": 12, "category_id": "2"}]));
            tv.server.trouble("addonCollectionGet", Trouble::Status(500));
            tv.server.asked();
            run(tv.refresh_iptv(url.clone())).unwrap();
            wait_until("its channel", Duration::from_secs(10), || channels(&tv) == 2);
            std::thread::sleep(Duration::from_secs(1));
            let asked = tv.server.asked();
            assert!(!asked.iter().any(|q| q.starts_with("addonCollectionSet")), "{asked:?}");
            tv.server.trouble("addonCollectionGet", None);
            tv.request_home(2);
            wait_until("the other country", Duration::from_secs(10), || lists(&tv).len() == 3);
            let account = tv.server.state.lock().unwrap().addons[ALEX].clone();
            let there: Vec<&Value> = account.iter().map(|a| &a["transportUrl"]).collect();
            assert!(there.contains(&&phones["transportUrl"]), "the phone's addon is still there: {there:?}");
            assert!(account.iter().any(|a| a["manifest"]["catalogs"].as_array().is_some_and(|c| c.len() == 3)));
            assert!(tv.addons().iter().any(|a| phones["transportUrl"] == json!(a.transport_url)));
            tv.written();
        },
        // The computer again: signed out there, nothing of it is left.
        |app| {
            app.start(true);
            assert_eq!(channels(app), 1, "from the disk");
            let files = || std::fs::read_dir(app.folder.join("files").join("iptv")).unwrap().count();
            assert!(files() > 0);
            run(app.logout()).unwrap();
            assert!(addon(app).is_none());
            wait_until("the lists to go", Duration::from_secs(5), || files() == 0);
        },
    ]);
}
