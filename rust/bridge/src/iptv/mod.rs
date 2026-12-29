//! IPTV as an addon that the app itself is the server of: the channels, films and series of a subscription, and its
//! streams among those of the other addons. docs/CONTRACT.md 3.5 describes it.
//!
//!   login.rs     the login, and the addon's address that carries it
//!   provider.rs  asks the server of the subscription
//!   shelf.rs     its lists on disk
//!   names.rs     titles, languages, and whether a name is a film that is looked for
//!   places.rs    countries, and the names of channels
//!   answers.rs   the addon's answers

mod answers;
mod login;
mod names;
mod places;
mod provider;
mod shelf;

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, RwLock};
use std::time::{Duration, Instant, SystemTime};

use serde_json::Value;
use tokio::sync::watch;
use url::Url;

pub(crate) use answers::ID;
pub(crate) use login::{is_ours, request, unconfigured, Login};
use provider::{Account, Details, Fault, Loaded, Provider, Show};
use shelf::Shelf;

use crate::ctx::{runtime, Ctx};
use crate::types::{CoreError, CoreEvent, CoreResult, IptvState};

/// The lists are downloaded again when they are this old; over mobile data, later.
const STALE: Duration = Duration::from_secs(12 * 3600);
const STALE_ON_MOBILE_DATA: Duration = Duration::from_secs(7 * 24 * 3600);
/// After a download that failed: with lists to go on with, and without any.
const RETRY: Duration = Duration::from_secs(30 * 60);
const RETRY_SOON: Duration = Duration::from_secs(20);
/// A page waits this long for the first download. (Less than the app waits for an addon.)
const FIRST_LISTS: Duration = Duration::from_secs(10);
/// The lists of a login that is used no more go after this long.
const UNUSED: Duration = Duration::from_secs(30 * 24 * 3600);
/// Details of titles in memory: a series is asked for its episodes one after the other.
const DETAILS: usize = 8;
const DETAILS_KEPT: Duration = Duration::from_secs(3600);
const NO_GUIDE_KEPT: Duration = Duration::from_secs(20 * 60);
/// While a download runs, the app hears of it at most this often.
const TELL_EVERY: Duration = Duration::from_millis(700);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Kind {
    Live,
    Movie,
    Series,
}

impl Kind {
    const ALL: [Kind; 3] = [Kind::Live, Kind::Movie, Kind::Series];

    /// Of the addon protocol.
    fn name(self) -> &'static str {
        ["tv", "movie", "series"][self as usize]
    }

    fn prefix(self) -> &'static str {
        ["iptv:live:", "iptv:movie:", "iptv:series:"][self as usize]
    }

    fn plural(self) -> &'static str {
        ["channels", "movies", "series"][self as usize]
    }
}

/// Of the addon that is not configured yet.
pub(crate) fn first_manifest() -> Value {
    let mut manifest = answers::manifest(Vec::new());
    manifest["behaviorHints"]["configurationRequired"] = true.into();
    manifest
}

/// Why there is no answer.
#[derive(Debug)]
pub(crate) enum Refusal {
    NotThere,
    /// In words, as they go on after the addon's name.
    Because(String),
}

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(|e| e.into_inner())
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(SystemTime::UNIX_EPOCH).map_or(0, |since| since.as_millis() as i64)
}

impl Shelf {
    /// Reads from it on a thread that may wait for the disk.
    async fn read<T: Send + 'static>(self: &Arc<Self>, work: impl FnOnce(&Shelf) -> rusqlite::Result<T> + Send + 'static) -> Result<T, Refusal> {
        let shelf = self.clone();
        let read = tokio::task::spawn_blocking(move || work(&shelf)).await;
        read.ok().and_then(Result::ok).ok_or_else(|| Refusal::Because("its lists on this device cannot be read".to_owned()))
    }

    fn age(&self) -> Duration {
        Duration::from_millis(now_ms().saturating_sub(self.made).max(0) as u64)
    }
}

/// How the download stands.
#[derive(Clone, Debug, Default, PartialEq)]
struct Load {
    /// What is being downloaded, and how many there are so far.
    running: Option<(Kind, u32)>,
    /// Why the last one failed.
    problem: Option<String>,
}

/// The lists of one login. (The adult categories are left out later: they are in it.)
pub(crate) struct Subscription {
    key: String,
    login: Login,
    shelves: [RwLock<Option<Arc<Shelf>>>; 3],
    account: RwLock<Account>,
    load: watch::Sender<Load>,
    busy: AtomicBool,
    tried: Mutex<Option<Instant>>,
    /// There are lists that the installed addon does not name yet.
    pub news: AtomicBool,
    /// The login is not installed any more.
    gone: AtomicBool,
    details: Mutex<Vec<(Kind, i64, Instant, Arc<Details>)>>,
    guides: Mutex<HashMap<i64, (Instant, Arc<[Show]>)>>,
}

impl Subscription {
    fn shelf(&self, kind: Kind) -> Option<Arc<Shelf>> {
        self.shelves[kind as usize].read().unwrap_or_else(|e| e.into_inner()).clone().filter(|shelf| !shelf.over.load(Relaxed))
    }

    fn put(&self, shelf: Shelf) {
        shelf.over.store(self.gone.load(Relaxed), Relaxed);
        let new = Some(Arc::new(shelf));
        let kind = new.as_ref().map_or(0, |shelf| shelf.kind as usize);
        let old = std::mem::replace(&mut *self.shelves[kind].write().unwrap_or_else(|e| e.into_inner()), new);
        // Its file goes when nobody reads from it any more.
        if let Some(old) = old {
            old.over.store(true, Relaxed);
        }
    }

    fn only_hls(&self) -> bool {
        self.account.read().unwrap_or_else(|e| e.into_inner()).only_hls
    }

    /// The oldest of its lists. None: one is missing.
    fn age(&self) -> Option<Duration> {
        Kind::ALL.iter().map(|&kind| self.shelf(kind).map(|shelf| shelf.age())).try_fold(Duration::ZERO, |oldest, age| Some(oldest.max(age?)))
    }
}

pub(crate) struct Iptv {
    ctx: Arc<Ctx>,
    dir: PathBuf,
    open: Mutex<HashMap<String, Arc<Subscription>>>,
    /// Told when there are new lists; true: of a kind there were none of.
    changed: OnceLock<Box<dyn Fn(bool) + Send + Sync>>,
    /// Held while the installed addon takes the new lists.
    pub renewing: tokio::sync::Mutex<()>,
    /// Makes the names of the files: a login cannot be guessed from them.
    secret: ring::hmac::Key,
}

impl Iptv {
    pub fn new(ctx: &Arc<Ctx>) -> Arc<Iptv> {
        use ring::hmac::{Key, HMAC_SHA256};
        let secret = match ctx.storage_key() {
            Some(key) => Key::new(HMAC_SHA256, &key),
            // Nothing secret may be written without it. Then the files are found in this run only.
            None => Key::generate(HMAC_SHA256, &ring::rand::SystemRandom::new()).unwrap_or_else(|_| Key::new(HMAC_SHA256, b"iptv")),
        };
        let iptv = Arc::new(Iptv { ctx: ctx.clone(), dir: ctx.data_dir.join("iptv"), open: Mutex::default(), changed: OnceLock::new(), renewing: Default::default(), secret });
        let dir = iptv.dir.clone();
        runtime().spawn_blocking(move || {
            for file in std::fs::read_dir(dir).into_iter().flatten().flatten() {
                let age = file.metadata().and_then(|about| about.modified()).ok().and_then(|at| at.elapsed().ok()).unwrap_or_default();
                if age > UNUSED {
                    let _ = std::fs::remove_file(file.path());
                }
            }
        });
        iptv
    }

    pub fn on_change(&self, tell: impl Fn(bool) + Send + Sync + 'static) {
        let _ = self.changed.set(Box::new(tell));
    }

    fn key(&self, login: &Login) -> String {
        let of = [&login.server, &login.user, &login.password].map(|text| hex::encode(text)).join(":");
        hex::encode(&ring::hmac::sign(&self.secret, format!("iptv:{of}").as_bytes()).as_ref()[..16])
    }

    /// The lists of this login, as they are on this device. Reads files the first time.
    pub fn subscription(&self, login: &Login) -> Arc<Subscription> {
        let key = self.key(login);
        let mut open = lock(&self.open);
        open.entry(key.clone())
            .or_insert_with(|| {
                let account = std::fs::read(self.dir.join(format!("{key}.json"))).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok());
                Arc::new(Subscription {
                    login: login.clone(),
                    shelves: Kind::ALL.map(|kind| RwLock::new(Shelf::newest(&self.dir, &key, kind).map(Arc::new))),
                    account: RwLock::new(account.unwrap_or_default()),
                    load: watch::Sender::default(),
                    busy: AtomicBool::new(false),
                    tried: Mutex::default(),
                    news: AtomicBool::new(false),
                    gone: AtomicBool::new(false),
                    details: Mutex::default(),
                    guides: Mutex::default(),
                    key,
                })
            })
            .clone()
    }

    async fn opened(self: &Arc<Self>, login: &Login) -> Arc<Subscription> {
        let (iptv, of) = (self.clone(), login.clone());
        match tokio::task::spawn_blocking(move || iptv.subscription(&of)).await {
            Ok(sub) => sub,
            Err(_) => self.subscription(login),
        }
    }

    /// Asks the server whether it knows this login.
    pub async fn sign_in(self: &Arc<Self>, login: &Login) -> CoreResult<()> {
        let account = Provider { http: &self.ctx.http, login }.account().await.map_err(|fault| match fault {
            Fault::Login => CoreError::auth("The username or the password is not correct."),
            Fault::Stranger => CoreError::invalid("There is no IPTV server at this address."),
            Fault::Other(reason) => CoreError::network(format!("Cannot sign in: {reason}.")),
        })?;
        if !account.runs() {
            return Err(CoreError::auth(format!("The server says that this subscription is {}.", crate::stremio::clean_line(&account.status, 30).to_lowercase())));
        }
        let sub = self.opened(login).await;
        self.keep(&sub, account);
        Ok(())
    }

    fn keep(&self, sub: &Subscription, account: Account) {
        let _ = std::fs::create_dir_all(&self.dir);
        if let Err(e) = std::fs::write(self.dir.join(format!("{}.json", sub.key)), serde_json::to_vec(&account).unwrap_or_default()) {
            log::warn!("iptv: what the server says of the subscription cannot be saved: {e}");
        }
        *sub.account.write().unwrap_or_else(|e| e.into_inner()) = account;
    }

    /// Answers a request to the addon. `parts`: see `request`.
    pub async fn answer(self: &Arc<Self>, login: &Login, parts: &[String]) -> Result<Value, Refusal> {
        let sub = self.opened(login).await;
        if parts.first().is_some_and(|what| what != "manifest") {
            self.refresh(&sub, false);
        }
        answers::answer(self, &sub, login, parts).await
    }

    /// The manifest as it is now, for the addon that is installed as `before`: what is not on this device yet stays as it
    /// is there (another device may have it). None: nothing is here.
    pub async fn manifest(self: &Arc<Self>, address: &Url, before: &Value) -> Option<Value> {
        let login = Login::of(address)?;
        let sub = self.opened(&login).await;
        if Kind::ALL.iter().all(|&kind| sub.shelf(kind).is_none()) {
            return None;
        }
        let mut lists = Vec::new();
        for kind in Kind::ALL {
            match sub.shelf(kind) {
                Some(shelf) => lists.extend(answers::catalogs(kind, Some(&shelf), login.adult)),
                None => lists.extend(before["catalogs"].as_array().into_iter().flatten().filter(|list| list["type"] == kind.name()).cloned()),
            }
        }
        Some(answers::manifest(lists))
    }

    /// The lists of one kind. While they are downloaded for the first time it waits for them, for a while.
    async fn shelf(self: &Arc<Self>, sub: &Arc<Subscription>, kind: Kind) -> Result<Arc<Shelf>, Refusal> {
        if let Some(shelf) = sub.shelf(kind) {
            return Ok(shelf);
        }
        self.refresh(sub, false);
        let mut load = sub.load.subscribe();
        let there = async {
            loop {
                if let Some(shelf) = sub.shelf(kind) {
                    return Ok(shelf);
                }
                let now = load.borrow_and_update().clone();
                if now.running.is_none() && !sub.busy.load(Relaxed) {
                    return Err(Refusal::Because(now.problem.unwrap_or_else(|| "the server sent nothing".to_owned())));
                }
                if load.changed().await.is_err() {
                    return Err(Refusal::NotThere);
                }
            }
        };
        let late = || Err(Refusal::Because(format!("your {} are still being downloaded. Try again in a minute", kind.plural())));
        tokio::time::timeout(FIRST_LISTS, there).await.unwrap_or_else(|_| late())
    }

    /// Downloads the lists where they are missing or old. `now`: in any case. Returns at once.
    pub fn refresh(self: &Arc<Self>, sub: &Arc<Subscription>, now: bool) {
        let (age, tried) = (sub.age(), lock(&sub.tried).map(|at| at.elapsed()));
        let most = if self.ctx.is_metered() { STALE_ON_MOBILE_DATA } else { STALE };
        let needed = age.is_none_or(|age| age > most) && tried.is_none_or(|ago| ago > if age.is_none() { RETRY_SOON } else { RETRY });
        if !(needed || now) || !self.ctx.is_online() || sub.busy.swap(true, Relaxed) {
            return;
        }
        *lock(&sub.tried) = Some(Instant::now());
        let (iptv, sub) = (self.clone(), sub.clone());
        runtime().spawn(async move {
            // The film goes first.
            if age.is_some() && !now {
                iptv.ctx.film_over().await;
            }
            let problem = iptv.download(&sub, age.is_none()).await;
            if let Some(reason) = &problem {
                log::warn!("iptv: the lists could not be downloaded: {reason}");
            }
            sub.busy.store(false, Relaxed);
            sub.load.send_replace(Load { running: None, problem });
            iptv.ctx.emit(CoreEvent::IptvChanged);
        });
    }

    /// All three lists, one after the other. `first`: there was none before, or not all. Returns what went wrong.
    async fn download(self: &Arc<Self>, sub: &Arc<Subscription>, first: bool) -> Option<String> {
        let provider = Provider { http: &self.ctx.http, login: &sub.login };
        match provider.account().await {
            Ok(account) => {
                let runs = account.runs();
                let status = crate::stremio::clean_line(&account.status, 30).to_lowercase();
                self.keep(sub, account);
                if !runs {
                    return Some(format!("the server says that the subscription is {status}"));
                }
            }
            Err(fault @ Fault::Login) => return Some(fault.text()),
            // (Some answer only the lists.)
            Err(_) => {}
        }
        let (mut problem, mut some) = (None, false);
        for kind in Kind::ALL {
            sub.load.send_replace(Load { running: Some((kind, 0)), problem: None });
            self.ctx.emit(CoreEvent::IptvChanged);
            let (ctx, tell) = (self.ctx.clone(), sub.clone());
            let told = Mutex::new(Instant::now());
            let seen = move |count| {
                let mut told = lock(&told);
                if told.elapsed() > TELL_EVERY {
                    *told = Instant::now();
                    tell.load.send_replace(Load { running: Some((kind, count)), problem: None });
                    ctx.emit(CoreEvent::IptvChanged);
                }
            };
            let before = sub.shelf(kind).map_or(0, |shelf| shelf.count);
            match provider.load(kind, &self.dir, &sub.key, now_ms(), seen).await {
                // An answer without anything is not worth the list that is there.
                Ok(Loaded::Whole(shelf)) if shelf.count > 0 || before == 0 => {
                    some |= shelf.count > 0;
                    log::info!("iptv: {} {}", shelf.count, kind.plural());
                    sub.put(shelf);
                    sub.news.store(true, Relaxed);
                    // The first ones can be watched while the others come.
                    if first {
                        self.tell(true);
                    }
                }
                Ok(Loaded::Part(shelf)) if shelf.count > before => {
                    problem = Some(format!("the list of the {} broke off", kind.plural()));
                    some = true;
                    sub.put(shelf);
                    sub.news.store(true, Relaxed);
                }
                Ok(Loaded::Whole(shelf) | Loaded::Part(shelf)) => {
                    shelf.over.store(true, Relaxed);
                    some |= before > 0;
                    problem = Some(format!("the server sent no {}", kind.plural()));
                }
                Err(fault) => {
                    some |= before > 0;
                    problem = Some(fault.text());
                }
            }
        }
        lock(&sub.details).clear();
        lock(&sub.guides).clear();
        self.tell(false);
        if some { problem } else { Some(problem.unwrap_or_else(|| "the server sent no channels, movies or series".to_owned())) }
    }

    fn tell(&self, first: bool) {
        crate::stremio::forget_answers();
        if let Some(changed) = self.changed.get() {
            changed(first);
        }
    }

    /// Whether there are lists that the installed addon does not name yet. Asked once for each change.
    pub async fn take_news(self: &Arc<Self>, login: &Login) -> bool {
        self.opened(login).await.news.swap(false, Relaxed)
    }

    fn known_details(&self, sub: &Subscription, kind: Kind, id: i64) -> Option<Arc<Details>> {
        lock(&sub.details).iter().find(|(k, i, at, _)| (*k, *i) == (kind, id) && at.elapsed() < DETAILS_KEPT).map(|(.., details)| details.clone())
    }

    async fn details(&self, sub: &Arc<Subscription>, kind: Kind, id: i64) -> Result<Arc<Details>, String> {
        if let Some(details) = self.known_details(sub, kind, id) {
            return Ok(details);
        }
        let details = Arc::new(Provider { http: &self.ctx.http, login: &sub.login }.details(kind, id).await.map_err(Fault::text)?);
        let mut kept = lock(&sub.details);
        kept.retain(|(k, i, ..)| (*k, *i) != (kind, id));
        if kept.len() >= DETAILS {
            kept.remove(0);
        }
        kept.push((kind, id, Instant::now(), details.clone()));
        Ok(details)
    }

    /// What runs on a channel. Empty: nobody knows it.
    async fn guide(&self, sub: &Arc<Subscription>, id: i64) -> Arc<[Show]> {
        let known = lock(&sub.guides).get(&id).cloned().filter(|(at, shows)| match shows.last() {
            Some(last) => last.end > now_ms() / 1000,
            None => at.elapsed() < NO_GUIDE_KEPT,
        });
        if let Some((_, shows)) = known {
            return shows;
        }
        let Ok(shows) = Provider { http: &self.ctx.http, login: &sub.login }.guide(id).await else { return Arc::new([]) };
        let shows: Arc<[Show]> = shows.into();
        let mut guides = lock(&sub.guides);
        if guides.len() > 200 {
            guides.clear();
        }
        guides.insert(id, (Instant::now(), shows.clone()));
        shows
    }

    /// How it stands with the subscription of the addon at this address. None: it is another addon.
    pub fn state(&self, address: &Url) -> Option<IptvState> {
        let login = Login::of(address)?;
        let sub = self.subscription(&login);
        let (load, account) = (sub.load.borrow().clone(), sub.account.read().unwrap_or_else(|e| e.into_inner()).clone());
        let count = |kind: Kind| match load.running {
            Some((now, count)) if now == kind && sub.shelf(kind).is_none() => count,
            _ => sub.shelf(kind).map_or(0, |shelf| shelf.count),
        };
        Some(IptvState {
            host: login.host(),
            user: login.user,
            channels: count(Kind::Live),
            movies: count(Kind::Movie),
            series: count(Kind::Series),
            loading: sub.busy.load(Relaxed),
            updated_ms: Kind::ALL.iter().filter_map(|&kind| sub.shelf(kind)).map(|shelf| shelf.made).min(),
            ends_ms: Some(account.ends * 1000).filter(|&ends| ends > 0),
            problem: load.problem.map(crate::stremio::as_sentence),
        })
    }

    /// Removes the lists of every login but these.
    pub fn forget_others(&self, installed: &[Url]) {
        let keep: Vec<String> = installed.iter().filter_map(Login::of).map(|login| self.key(&login)).collect();
        lock(&self.open).retain(|key, sub| {
            let stays = keep.contains(key);
            if !stays {
                sub.gone.store(true, Relaxed);
                Kind::ALL.iter().filter_map(|&kind| sub.shelf(kind)).for_each(|shelf| shelf.over.store(true, Relaxed));
            }
            stays
        });
        for file in std::fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            if !keep.iter().any(|key| file.file_name().to_string_lossy().starts_with(key.as_str())) {
                let _ = std::fs::remove_file(file.path());
            }
        }
    }
}
