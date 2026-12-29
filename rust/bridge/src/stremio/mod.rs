//! Stremio account, addons, catalogs, meta, streams, library, progress, on top
//! of stremio-core (its `Env` implemented here: fetch = `ctx.http`, storage = files under
//! `ctx.data_dir`, executor = `crate::ctx::runtime()`).
//!
//! This file is the module's surface (docs/CONTRACT.md): lib.rs and the downloads module
//! call exactly these functions.
//!
//! How it is built:
//! - Account, addon collection and library live in stremio-core's `Ctx` model, driven by
//!   `core::Core` (login, sync, install/uninstall, library updates: all stremio-core logic,
//!   persisted through `env::AppEnv` and synced with the account by stremio-core).
//! - Catalogs, meta and streams are plain requests to the addons through stremio-core's addon
//!   transport, planned with stremio-core's `AggrRequest` (which addon serves what).

mod addons;
mod browser_login;
mod builtin;
mod calendar;
mod core;
mod env;
mod guard;
mod links;
mod map;
mod marks;
mod metas;
mod profiles;
mod saved_titles;
mod searches;

pub(crate) use addons::{clean_line, is_local, is_local_ip, shown_host};
pub(crate) use builtin::as_sentence;
pub(crate) use env::{forget_answers, net_reason, page};
#[cfg(test)]
mod tests;

use std::collections::HashMap;
use std::marker::PhantomData;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures::stream::{FuturesUnordered, StreamExt};
use stremio_core::constants::{
    CATALOG_RESOURCE_NAME, CONTENT_SETTINGS_STORAGE_KEY, DISMISSED_EVENTS_STORAGE_KEY, LIBRARY_RECENT_STORAGE_KEY,
    LIBRARY_STORAGE_KEY, META_RESOURCE_NAME, NOTIFICATIONS_STORAGE_KEY, PROFILE_STORAGE_KEY, SEARCH_HISTORY_STORAGE_KEY,
    STREAMING_SERVER_URLS_STORAGE_KEY, STREAMS_STORAGE_KEY, STREAM_PRESETS_STORAGE_KEY, STREAM_RESOURCE_NAME,
    SUBTITLES_RESOURCE_NAME,
};
use stremio_core::models::ctx::{Ctx as CoreCtx, CtxError, OtherError};
use stremio_core::runtime::msg::{Action, ActionCtx, Event, Internal, Msg};
use stremio_core::runtime::{Env, EnvError, TryEnvFuture};
use stremio_core::types::addon::{
    AggrRequest, Descriptor, ExtraValue, Manifest, ManifestCatalog, ResourcePath, ResourceResponse,
};
use stremio_core::types::api::{AuthRequest, DatastoreCommand, LibraryItemsResponse};
use stremio_core::types::content_settings::ContentSettingsBucket;
use stremio_core::types::events::DismissedEventsBucket;
use stremio_core::types::library::{LibraryBucket, LibraryItem as CoreLibraryItem};
use stremio_core::types::notifications::NotificationsBucket;
use stremio_core::types::profile::Profile;
use stremio_core::types::resource::{MetaItem, MetaItemBehaviorHints};
use stremio_core::types::search_history::SearchHistoryBucket;
use stremio_core::types::server_urls::ServerUrlsBucket;
use stremio_core::types::stream_presets::StreamPresetsBucket;
use stremio_core::types::streams::StreamsBucket;
use tokio::sync::{oneshot, Semaphore};
use tokio::task::JoinSet;
use url::Url;

pub use self::addons::parse_link;
pub use self::profiles::AccountChange;
use self::core::{wait_for, Core};
use self::env::AppEnv;
use self::metas::Metas;
use self::profiles::{other_profile, tell, tell_profiles, Hook};
use crate::ctx::{runtime, Ctx};
use crate::types::*;

const CATALOG_TIMEOUT: Duration = Duration::from_secs(12);
const META_TIMEOUT: Duration = Duration::from_secs(15);
/// "Try again" waits this long for a new link before it takes the old one.
const FRESH_LINK_TIMEOUT: Duration = Duration::from_secs(10);
const STREAM_TIMEOUT: Duration = Duration::from_secs(30);
/// Short: somebody waits for the subtitle list. This is the time for all subtitle addons
/// together: an addon that does not answer must not cost the answers of the others.
const SUBTITLES_TIMEOUT: Duration = Duration::from_secs(4);
const MANIFEST_TIMEOUT: Duration = Duration::from_secs(20);
const LOGIN_TIMEOUT: Duration = Duration::from_secs(60);
const SYNC_TIMEOUT: Duration = Duration::from_secs(25);
/// The pull of the account's addons before an install or a removal, when they are locked.
const UNLOCK_TIMEOUT: Duration = Duration::from_secs(12);
/// The account taking a new addon list: a little longer than one request may take (`env.rs`).
const PUSH_TIMEOUT: Duration = Duration::from_secs(35);
/// Once an addon gave a title's details (they are shown), the ones before it in addon order get this much
/// longer to give theirs, which take their place.
const META_GRACE: Duration = Duration::from_secs(1);
/// The home rows as they were loaded last (`saved_home`).
const HOME_STORAGE_KEY: &str = "home_rows";
/// A saved row whose addon keeps failing stays on the home screen this long.
const HOME_ROW_KEPT_SECS: i64 = 3 * 24 * 3600;
/// Items of one home/search row (the row's "See all" opens Discover for the rest).
const ROW_ITEMS: usize = 30;
/// Addon requests in flight at once for the home board / search: at one server, and in all.
const ROWS_AT_ONE: usize = 6;
const ROWS_AT_ONCE: usize = 32;
/// A video counts as watched from here (stremio-core's WATCHED_THRESHOLD_COEF).
const WATCHED_AT: f64 = 0.7;
/// Periodic progress reports are saved (and pushed to the account) at most this often.
const PROGRESS_SAVE_EVERY: Duration = Duration::from_secs(30);
/// What another device wrote about the title that begins to play. The film does not wait for it.
const CATCH_UP_TIMEOUT: Duration = Duration::from_secs(if cfg!(test) { 1 } else { 5 });

pub struct Stremio {
    ctx: Arc<Ctx>,
    core: Arc<Core>,
    /// Details already fetched (by meta id): the library functions need a title's video list.
    metas: Arc<Metas>,
    /// Running stream requests: request id -> cancel.
    stream_requests: Mutex<HashMap<i64, oneshot::Sender<()>>>,
    /// Running search requests: request id -> cancel.
    search_requests: Mutex<HashMap<i64, oneshot::Sender<()>>>,
    /// The running `request_home`, if any: dropping its sender ends it.
    home_request: Mutex<Option<oneshot::Sender<()>>>,
    last_progress_save: Mutex<Option<(String, Instant)>>,
    /// One progress report at a time: each reads the library item, changes it and saves it.
    progress: Mutex<()>,
    /// One install or removal of an addon at a time: each waits for the account's answer to
    /// its own change (`pushed_or_put_back`), and that answer does not say whose it is.
    addon_change: tokio::sync::Mutex<()>,
    addon_state: addons::AddonState,
    /// `on_change`.
    hook: Hook,
    pin_needed: Mutex<Option<crate::types::Profile>>,
    /// `Ctx::who` when each video that plays (or played last) was started.
    playing: Mutex<HashMap<String, String>>,
    /// The saved home rows as they were when the app started, for who asks for them first.
    first_home: Mutex<Option<tokio::task::JoinHandle<Option<SavedHome>>>>,
}

// ---- helpers --------------------------------------------------------------------------------

/// A request to an addon. Not `async`: the transport box is not `Send`, the future is.
fn resource_future(base: &Url, path: &ResourcePath) -> TryEnvFuture<ResourceResponse> {
    AppEnv::addon_transport(base).resource(path)
}

fn manifest_future(base: &Url) -> TryEnvFuture<Manifest> {
    AppEnv::addon_transport(base).manifest()
}

/// Why an addon request failed, safe to show (never the URL: it can carry an API key).
fn env_reason(e: &EnvError) -> String {
    match e {
        EnvError::Fetch(reason) => reason.clone(),
        EnvError::Serde(_) => "the addon's answer is not valid".to_owned(),
        EnvError::AddonTransport(_) => "the addon's address is not valid".to_owned(),
        _ => "the request failed".to_owned(),
    }
}

/// The addon knows who asks, or wants to, and says no.
const REFUSED: &str = "the addon refused. It may have to be set up again";

/// What an addon's error status means for the user; another reason stays as it is.
fn in_words(reason: String) -> String {
    match reason.strip_prefix(env::STATUS_REASON).and_then(|code| code.parse::<u16>().ok()) {
        Some(401 | 403) => REFUSED.to_owned(),
        Some(429) => "the addon got too many questions. Try again in a minute".to_owned(),
        Some(code) if code >= 500 => format!("the addon has a problem right now (error {code}). Try again later"),
        Some(code) => format!("the addon answered with error {code}"),
        None => reason,
    }
}

/// The addon's server is off or gone. Not the same as an answer without streams.
const UNREACHABLE: &str = "this addon is offline";

/// More than this in an address is no address any more. (stremio-core panics at 64 KB, after
/// writing what is not a letter as three.)
const REQUEST_MAX_BYTES: usize = 16 * 1024;

async fn resource(base: &Url, path: &ResourcePath, timeout: Duration) -> Result<ResourceResponse, String> {
    let extra: usize = path.extra.iter().map(|e| e.name.len() + e.value.len()).sum();
    if base.as_str().len() + path.r#type.len() + path.id.len() + extra > REQUEST_MAX_BYTES {
        return Err("the addon's address is not valid".to_owned());
    }
    match tokio::time::timeout(timeout, resource_future(base, path)).await {
        Ok(Ok(response)) => Ok(response),
        Ok(Err(e)) => Err(match env_reason(&e) {
            // Next to the addon's name "the server" says little: it reads as the stream's.
            reason if reason == env::CONNECT_REASON => UNREACHABLE.to_owned(),
            reason => in_words(reason),
        }),
        Err(_) => Err("the addon did not answer in time".to_owned()),
    }
}

fn ctx_error(e: &CtxError) -> CoreError {
    match e {
        CtxError::API(api) => CoreError::auth(api.message.clone()),
        CtxError::Env(env) => CoreError::network(format!("Cannot reach Stremio: {}", env_reason(env))),
        CtxError::Other(OtherError::UserNotLoggedIn) => CoreError::auth("You are not logged in"),
        CtxError::Other(OtherError::AddonIsProtected) => CoreError::invalid("This addon cannot be removed"),
        CtxError::Other(OtherError::AddonConfigurationRequired) => {
            CoreError::invalid("This addon must be set up on its own page first")
        }
        CtxError::Other(OtherError::UserAddonsAreLocked) => {
            CoreError::auth(
                "Your account's addons could not be loaded. Tap Sync now in Settings, then try again.",
            )
        }
        CtxError::Other(other) => CoreError::internal(other.message()),
    }
}

/// Runs `jobs` together and returns what each answered within `limit`, in the order of `jobs`:
/// None for one that had not answered when the time was up. Never takes longer than `limit`,
/// however many of them hang.
async fn answered_within<T>(jobs: impl IntoIterator<Item = impl std::future::Future<Output = T>>, limit: Duration) -> Vec<Option<T>> {
    let mut pending: FuturesUnordered<_> = jobs.into_iter().enumerate().map(|(index, job)| async move { (index, job.await) }).collect();
    let mut answers: Vec<Option<T>> = std::iter::repeat_with(|| None).take(pending.len()).collect();
    let deadline = tokio::time::sleep(limit);
    tokio::pin!(deadline);
    loop {
        tokio::select! {
            next = pending.next() => match next {
                Some((index, answer)) => answers[index] = Some(answer),
                None => break,
            },
            _ = &mut deadline => break,
        }
    }
    answers
}

/// Where the Stremio desktop app serves its own addons, on the computer it runs on.
const DESKTOP_PORT: u16 = 11470;

fn is_desktop_server(url: &Url) -> bool {
    if url.port() != Some(DESKTOP_PORT) {
        return false;
    }
    match url.host() {
        Some(url::Host::Domain(name)) => name.eq_ignore_ascii_case("localhost"),
        Some(url::Host::Ipv4(ip)) => ip.is_loopback() || ip.is_unspecified(),
        Some(url::Host::Ipv6(ip)) => ip.is_loopback() || ip.is_unspecified(),
        None => false,
    }
}

fn capitalized(kind: &str) -> String {
    let mut chars = kind.chars();
    match chars.next() {
        Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
        None => String::new(),
    }
}

/// `DiscoverCatalog.name`: the catalog's own name. A catalog with no name takes its addon's name
/// as on Home ("Public Domain Movies"), never its id ("publicdomainmovies"). `shared`: the addon
/// has more catalogs of this type with no name; the id, made readable, tells them apart.
fn catalog_name(catalog: &ManifestCatalog, addon_name: &str, shared: bool) -> String {
    if let Some(name) = catalog.name.as_deref().map(|n| addons::clean_line(n, 80)).filter(|n| !n.is_empty()) {
        return name;
    }
    let words = catalog.id.replace(['_', '-', '.'], " ");
    let readable = capitalized(words.split_whitespace().collect::<Vec<_>>().join(" ").as_str());
    match addon_name.trim() {
        "" => readable,
        addon if shared && !readable.is_empty() => format!("{addon}: {readable}"),
        addon => addon.to_owned(),
    }
}

/// "movie" -> "Movies". Empty for "other" and for no type: nothing worth adding to a name.
fn kind_plural(kind: &str) -> String {
    match kind.trim().to_ascii_lowercase().as_str() {
        "" | "other" => String::new(),
        "movie" => "Movies".to_owned(),
        "series" => "Series".to_owned(),
        "channel" => "Channels".to_owned(),
        "tv" => "TV".to_owned(),
        "anime" => "Anime".to_owned(),
        "podcast" => "Podcasts".to_owned(),
        "event" => "Events".to_owned(),
        _ => capitalized(kind.trim()),
    }
}

/// `CatalogRow.title` of a home row: the catalog's own name plus the type ("Popular Movies"). A
/// catalog with no name takes the addon's name, never its id ("Public Domain Movies", not
/// "publicdomainmovies - Movie"). The type is left out when the name already says it.
fn home_title(catalog_name: Option<&str>, addon_name: &str, kind: &str) -> String {
    let name = catalog_name.map(|n| addons::clean_line(n, 80)).filter(|n| !n.is_empty()).unwrap_or_else(|| addon_name.trim().to_owned());
    let plural = kind_plural(kind);
    let lower = name.to_lowercase();
    let singular = kind.trim().to_lowercase();
    if plural.is_empty() || lower.contains(&plural.to_lowercase()) || (!singular.is_empty() && lower.contains(&singular)) {
        return name;
    }
    // "Radios" of an addon of type "music", "News channels" of type "tv".
    let says_it: &[&str] = match singular.as_str() {
        "tv" => &["channel", "live"],
        "music" => &["radio", "song", "album", "playlist"],
        _ => &[],
    };
    if says_it.iter().any(|word| lower.contains(word)) {
        return name;
    }
    if name.is_empty() {
        return plural;
    }
    format!("{name} {plural}")
}

/// `CatalogRow.title` of a search row: the type ("Movies"); the catalog's or addon's name when
/// the type says nothing ("other").
fn search_title(catalog_name: Option<&str>, addon_name: &str, kind: &str) -> String {
    let plural = kind_plural(kind);
    if !plural.is_empty() {
        return plural;
    }
    catalog_name.map(|n| addons::clean_line(n, 80)).filter(|n| !n.is_empty()).unwrap_or_else(|| addon_name.trim().to_owned())
}

fn extra(name: &str, value: impl Into<String>) -> ExtraValue {
    ExtraValue { name: name.to_owned(), value: value.into() }
}

/// `https://host/x/manifest.json` from what the user pasted (also `stremio://...`).
fn addon_url(input: &str) -> CoreResult<Url> {
    let text = input.trim();
    if text.is_empty() {
        return Err(CoreError::invalid("Enter the addon's address"));
    }
    if text.len() > REQUEST_MAX_BYTES {
        return Err(CoreError::invalid("This is not an addon address"));
    }
    let text = match text.split_once("://") {
        Some((scheme, rest)) if scheme.eq_ignore_ascii_case("stremio") => format!("https://{rest}"),
        Some(_) => text.to_owned(),
        None => format!("https://{text}"),
    };
    let mut url = Url::parse(&text).map_err(|_| CoreError::invalid("This is not an addon address"))?;
    if !matches!(url.scheme(), "http" | "https") || url.host_str().is_none() {
        return Err(CoreError::invalid("This is not an addon address"));
    }
    let path = url.path().to_owned();
    if !path.ends_with("/manifest.json") && !path.ends_with("/stremio/v1") {
        let base = path.strip_suffix("/configure").unwrap_or(&path).trim_end_matches('/').to_owned();
        url.set_path(&format!("{base}/manifest.json"));
    }
    Ok(url)
}

/// One row of the home board or of the search results.
struct RowJob {
    addon_url: Url,
    addon_name: String,
    catalog_id: String,
    kind: String,
    title: String,
    path: ResourcePath,
    /// Opens in Discover ("See all").
    browsable: bool,
}

impl RowJob {
    /// `CatalogRow.id` of the row this makes.
    fn row_id(&self) -> String {
        format!("{}|{}|{}", self.addon_url, self.kind, self.catalog_id)
    }
}

/// The home rows on disk (sealed, like everything that holds addon URLs: see `env.rs`).
#[derive(Default, serde::Serialize, serde::Deserialize)]
struct SavedHome {
    /// The account they were loaded for.
    uid: Option<String>,
    rows: Vec<SavedRow>,
}

#[derive(serde::Serialize, serde::Deserialize)]
struct SavedRow {
    /// When its addon answered (Unix seconds).
    at: i64,
    row: CatalogRow,
}

/// What is saved after the home rows were loaded: the new rows, and for the catalogs whose addon
/// failed this time (`failed`) the row that was there before, unless it is too old by now.
/// `places`: the row ids of all catalogs, in display order.
fn rows_to_save(places: &[String], mut loaded: HashMap<usize, CatalogRow>, failed: &[usize], before: Vec<SavedRow>, now: i64) -> Vec<SavedRow> {
    let mut before: HashMap<String, SavedRow> = before.into_iter().map(|s| (s.row.id.clone(), s)).collect();
    let mut out = Vec::new();
    for (index, id) in places.iter().enumerate() {
        if let Some(row) = loaded.remove(&index) {
            out.push(SavedRow { at: now, row });
        } else if failed.contains(&index) {
            out.extend(before.remove(id).filter(|s| now - s.at <= HOME_ROW_KEPT_SECS));
        }
    }
    out
}

/// The row a catalog answer makes: `Err` when the addon failed, `None` when it has no items.
fn catalog_row(job: RowJob, result: Result<ResourceResponse, String>) -> Result<Option<CatalogRow>, String> {
    let metas = match result {
        Ok(ResourceResponse::Metas { metas }) => metas,
        Ok(ResourceResponse::MetasDetailed { metas_detailed }) => metas_detailed.into_iter().map(|m| m.preview).collect(),
        Ok(_) => return Ok(None),
        Err(reason) => return Err(reason),
    };
    if metas.is_empty() {
        return Ok(None);
    }
    Ok(Some(CatalogRow {
        id: job.row_id(),
        title: job.title,
        addon_name: job.addon_name,
        kind: job.kind.clone(),
        items: metas.iter().take(ROW_ITEMS).map(map::meta_preview).collect(),
        discover: job.browsable.then(|| DiscoverQuery {
            addon_url: job.addon_url.to_string(),
            catalog_id: job.catalog_id,
            kind: job.kind,
            genre: None,
            skip: 0,
        }),
    }))
}

/// How a run of `rows_as_they_come` ended.
#[derive(Debug, Clone, PartialEq, Eq)]
struct RowsOutcome {
    asked: usize,
    /// Rows handed to `on_row`.
    rows: usize,
    /// The indexes of the jobs whose addon failed, in the order they failed.
    failed: Vec<usize>,
    cancelled: bool,
}

impl RowsOutcome {
    /// Nothing to show because every catalog that was asked failed.
    fn all_failed(&self) -> bool {
        !self.cancelled && self.rows == 0 && self.asked > 0 && self.failed.len() == self.asked
    }
}

/// Which catalog of its addon each one is: asked in this order, every addon has its first ones
/// asked before the others of one with many catalogs.
fn turns<'a>(addons: impl Iterator<Item = &'a str>) -> Vec<usize> {
    let mut asked: HashMap<&str, usize> = HashMap::new();
    addons
        .map(|addon| {
            let n = asked.entry(addon).or_default();
            *n += 1;
            *n
        })
        .collect()
}

/// Asks every job (at most `ROWS_AT_ONE` at one server and `ROWS_AT_ONCE` in all, each with
/// `CATALOG_TIMEOUT`) and hands each row with items to `on_row` as soon as its addon answers, with the job's index (its
/// place in `jobs`: the order to show the rows in, whatever order they arrive in). A slow addon
/// holds back no other. Stops, with no further `on_row`, when `cancel` completes.
async fn rows_as_they_come(
    jobs: Vec<RowJob>,
    mut cancel: impl std::future::Future + Unpin,
    mut on_row: impl FnMut(usize, CatalogRow),
) -> RowsOutcome {
    let mut outcome = RowsOutcome { asked: jobs.len(), rows: 0, failed: Vec::new(), cancelled: false };
    let mut order: Vec<(usize, RowJob)> = jobs.into_iter().enumerate().collect();
    let turns = turns(order.iter().map(|(_, job)| job.addon_url.as_str()));
    order.sort_by_key(|(index, _)| turns[*index]);
    let all = Arc::new(Semaphore::new(ROWS_AT_ONCE));
    let mut servers: HashMap<String, Arc<Semaphore>> = HashMap::new();
    // (Each a task of its own: large answers are read side by side. They end with the set.)
    let mut pending = JoinSet::new();
    for (index, job) in order {
        let server = servers.entry(job.addon_url.authority().to_owned()).or_insert_with(|| Arc::new(Semaphore::new(ROWS_AT_ONE))).clone();
        let all = all.clone();
        pending.spawn(async move {
            // First the server's: who waits for one that does not answer takes no place from the others.
            let _places = (server.acquire().await, all.acquire().await);
            let result = resource(&job.addon_url, &job.path, CATALOG_TIMEOUT).await;
            (index, catalog_row(job, result))
        });
    }
    let mut seen = std::collections::HashSet::new();
    loop {
        tokio::select! {
            biased;
            _ = &mut cancel => {
                outcome.cancelled = true;
                break;
            }
            next = pending.join_next() => {
                let Some(next) = next else { break };
                let Ok((index, row)) = next else { continue };
                match row {
                    Ok(Some(row)) => {
                        if seen.insert(row.id.clone()) {
                            outcome.rows += 1;
                            on_row(index, row);
                        }
                    }
                    Ok(None) => {}
                    Err(_) => outcome.failed.push(index),
                }
            }
        }
    }
    outcome
}

/// Runs all `asks` at once and gives the first success in their order, not in time: when one
/// succeeds, the ones before it that still run get `grace` to do so too; `early` has it meanwhile.
/// `Err`: none succeeded; the last failure in order that has a reason, if any (`Err(None)`: "I have nothing").
async fn first_in_order<T, F>(asks: Vec<F>, grace: Duration, early: impl FnOnce(&T)) -> Result<T, Option<String>>
where
    F: std::future::Future<Output = Result<T, Option<String>>>,
{
    let mut answers: Vec<Option<Result<T, Option<String>>>> = asks.iter().map(|_| None).collect();
    let mut pending: FuturesUnordered<_> = asks.into_iter().enumerate().map(|(i, ask)| async move { (i, ask.await) }).collect();
    let mut deadline: Option<tokio::time::Instant> = None;
    let mut early = Some(early);
    loop {
        // The first success with nothing still running before it.
        let settled = answers.iter().position(|a| !matches!(a, Some(Err(_))));
        if let Some(i) = settled.filter(|i| answers[*i].is_some()) {
            return answers[i].take().expect("just checked");
        }
        if let Some(Ok(first)) = answers.iter().flatten().find(|a| a.is_ok()) {
            if let Some(early) = early.take() {
                early(first);
                deadline = Some(tokio::time::Instant::now() + grace);
            }
        }
        let next = match deadline {
            Some(at) => tokio::time::timeout_at(at, pending.next()).await.unwrap_or(None),
            None => pending.next().await,
        };
        // All answered, or the grace is over: the best there is.
        let Some((i, answer)) = next else { break };
        answers[i] = Some(answer);
    }
    let mut reason = None;
    for answer in answers.into_iter().flatten() {
        match answer {
            Ok(value) => return Ok(value),
            Err(why) => reason = why.or(reason),
        }
    }
    Err(reason)
}

/// Details of a title. Every addon that may have them is asked at once; the first one in addon
/// order that has them wins, without waiting long for one that does not answer (`early`: another one's meanwhile).
/// With the address of the addon that answered.
async fn fetch_meta(addons: &[Descriptor], kind: &str, id: &str, early: impl FnOnce(&(MetaItem, Url))) -> CoreResult<(MetaItem, Url)> {
    let path = ResourcePath::without_extra(META_RESOURCE_NAME, kind, id);
    let asks = AggrRequest::AllOfResource(path)
        .plan(addons)
        .into_iter()
        .map(|(_, request)| async move {
            match resource(&request.base, &request.path, META_TIMEOUT).await {
                Ok(ResourceResponse::Meta { meta }) => Ok((meta, request.base)),
                Ok(_) => Err(None),
                Err(reason) => Err(Some(reason)),
            }
        })
        .collect();
    first_in_order(asks, META_GRACE, early).await.map_err(|reason| match reason {
        Some(reason) => CoreError::network(format!("Cannot load the details: {reason}")),
        None => CoreError::not_found(format!("No details for {id}")),
    })
}

async fn saved_home_file() -> Option<SavedHome> {
    AppEnv::get_storage::<SavedHome>(HOME_STORAGE_KEY).await.unwrap_or_else(|e| {
        log::warn!("stremio storage: cannot read {HOME_STORAGE_KEY}: {}", e.message());
        None
    })
}

async fn load_model() -> CoreCtx {
    if let Err(e) = AppEnv::migrate_storage_schema().await {
        log::warn!("stremio storage migration failed: {}", e.message());
    }
    // A missing or unreadable file means "start fresh" for that bucket: never fail start-up.
    async fn get<T: for<'de> serde::Deserialize<'de> + Send + 'static>(key: &str) -> Option<T> {
        match AppEnv::get_storage::<T>(key).await {
            Ok(value) => value,
            Err(e) => {
                log::warn!("stremio storage: cannot read {key}: {}", e.message());
                None
            }
        }
    }
    // All at once, each on a thread of its own: the big ones (library, streams) take the longest.
    let (profile, recent, other, streams, content_settings, stream_presets, server_urls, notifications, search_history, dismissed_events) = tokio::join!(
        tokio::spawn(get::<Profile>(PROFILE_STORAGE_KEY)),
        tokio::spawn(get::<LibraryBucket>(LIBRARY_RECENT_STORAGE_KEY)),
        tokio::spawn(get::<LibraryBucket>(LIBRARY_STORAGE_KEY)),
        tokio::spawn(get::<StreamsBucket>(STREAMS_STORAGE_KEY)),
        tokio::spawn(get::<ContentSettingsBucket>(CONTENT_SETTINGS_STORAGE_KEY)),
        tokio::spawn(get::<StreamPresetsBucket>(STREAM_PRESETS_STORAGE_KEY)),
        tokio::spawn(get::<ServerUrlsBucket>(STREAMING_SERVER_URLS_STORAGE_KEY)),
        tokio::spawn(get::<NotificationsBucket>(NOTIFICATIONS_STORAGE_KEY)),
        tokio::spawn(get::<SearchHistoryBucket>(SEARCH_HISTORY_STORAGE_KEY)),
        tokio::spawn(get::<DismissedEventsBucket>(DISMISSED_EVENTS_STORAGE_KEY)),
    );
    let profile = profile.ok().flatten().unwrap_or_default();
    let uid = profile.uid();
    let mut library = LibraryBucket::new(uid.clone(), vec![]);
    for bucket in [recent, other].into_iter().filter_map(|b| b.ok().flatten()) {
        library.merge_bucket(bucket);
    }
    let streams = streams.ok().flatten().unwrap_or_else(|| StreamsBucket::new(uid.clone()));
    let content_settings =
        content_settings.ok().flatten().filter(|bucket| bucket.uid == uid).unwrap_or_else(|| ContentSettingsBucket::new(uid.clone()));
    let stream_presets = stream_presets.ok().flatten().unwrap_or_else(|| StreamPresetsBucket::new(uid.clone()));
    let server_urls = server_urls.ok().flatten().unwrap_or_else(|| ServerUrlsBucket::new::<AppEnv>(uid.clone()));
    let notifications = notifications.ok().flatten().unwrap_or_else(|| NotificationsBucket::new::<AppEnv>(uid.clone(), vec![]));
    let search_history = search_history.ok().flatten().unwrap_or_else(|| SearchHistoryBucket::new(uid.clone()));
    let dismissed_events = dismissed_events.ok().flatten().unwrap_or_else(|| DismissedEventsBucket::new(uid.clone()));
    CoreCtx::new(
        profile,
        library,
        streams,
        content_settings,
        stream_presets,
        server_urls,
        notifications,
        search_history,
        dismissed_events,
    )
}

/// Picks the stream of `fresh` that is the same source as `old` (see `refetch_stream`): of the
/// same kind, too. A torrent of the same name is no fresh link of a file on a server.
fn matching_stream(old: &StreamItem, fresh: Vec<StreamItem>) -> Option<StreamItem> {
    let kind = std::mem::discriminant(&old.source);
    let usable: Vec<StreamItem> = fresh
        .into_iter()
        .filter(|s| matches!(s.source, StreamSource::Url { .. } | StreamSource::Torrent { .. }) && std::mem::discriminant(&s.source) == kind)
        .collect();
    let same_text = |s: &StreamItem| s.name == old.name && s.description == old.description;
    if old.binge_group.is_some() || old.filename.is_some() {
        let same: Vec<&StreamItem> =
            usable.iter().filter(|s| s.binge_group == old.binge_group && s.filename == old.filename).collect();
        if let Some(found) = same.iter().find(|s| same_text(s)).or(same.first()) {
            return Some((*found).clone());
        }
    }
    if let StreamSource::Torrent { info_hash: old_hash, file_idx: old_idx, .. } = &old.source {
        let same_hash = |s: &&StreamItem| matches!(&s.source, StreamSource::Torrent { info_hash, .. } if info_hash == old_hash);
        let exact = usable
            .iter()
            .filter(same_hash)
            .find(|s| matches!(&s.source, StreamSource::Torrent { file_idx, .. } if file_idx == old_idx));
        if let Some(found) = exact.or_else(|| usable.iter().find(same_hash)) {
            return Some(found.clone());
        }
    }
    // (Streams with no text at all are not the same one for that.)
    let named = old.name.is_some() || old.description.is_some();
    usable.into_iter().find(|s| named && same_text(s))
}

impl Stremio {
    /// Loads the persisted state (profile, addons, library) from `ctx.data_dir`. No network:
    /// must work offline. Called once per process, from a non-runtime thread
    /// (`runtime().block_on` is allowed here).
    pub fn new(ctx: Arc<Ctx>) -> CoreResult<Arc<Stremio>> {
        env::init(&ctx)
            .map_err(|e| CoreError::storage(format!("Cannot open the app's data folder: {e}")))?;
        // Home asks for them as soon as it can: read beside the rest.
        let first_home = Mutex::new(Some(runtime().spawn(saved_home_file())));
        let model = runtime().block_on(load_model());
        let pin_needed = Mutex::new(profiles::open_with_pin(&model));
        let core = Core::new(ctx.clone(), model);
        let stremio = Arc::new(Stremio {
            ctx,
            core,
            metas: Arc::default(),
            stream_requests: Mutex::new(HashMap::new()),
            search_requests: Mutex::new(HashMap::new()),
            home_request: Mutex::new(None),
            last_progress_save: Mutex::new(None),
            progress: Mutex::new(()),
            addon_change: tokio::sync::Mutex::new(()),
            addon_state: Default::default(),
            hook: Hook::default(),
            pin_needed,
            playing: Mutex::default(),
            first_home,
        });
        stremio.forward_core_events();
        if let Ok(iptv) = env::iptv() {
            let this = Arc::downgrade(&stremio);
            iptv.on_change(move |first| this.upgrade().into_iter().for_each(|this| this.renew_iptv(first)));
        }
        Ok(stremio)
    }

    /// stremio-core events -> the app's events (also for changes nobody asked for: a session
    /// dropped by the server, addons changed on another device).
    fn forward_core_events(self: &Arc<Self>) {
        let mut rx = self.core.subscribe();
        let ctx = self.ctx.clone();
        let core = self.core.clone();
        let hook = self.hook.clone();
        let mut who = ctx.who();
        runtime().spawn(async move {
            loop {
                let event = match rx.recv().await {
                    Ok(event) => event,
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                };
                // Before the app hears of it.
                if ctx.who() != who {
                    let before = std::mem::replace(&mut who, ctx.who());
                    tell(&hook, AccountChange::Person { before });
                }
                match event {
                    Event::UserAuthenticated { .. } | Event::UserLoggedOut { .. } => {
                        if matches!(event, Event::UserLoggedOut { .. }) {
                            // What belongs to the account is gone by the time the screens ask again.
                            tell(&hook, AccountChange::LoggedOut);
                            if let Err(e) = AppEnv::set_storage::<SavedHome>(HOME_STORAGE_KEY, None).await {
                                log::warn!("stremio storage: the saved home rows were not removed: {}", e.message());
                            }
                            calendar::forget().await;
                            let ctx = ctx.clone();
                            let _ = tokio::task::spawn_blocking(move || saved_titles::forget(&ctx)).await;
                        }
                        let auth = core.model().profile.auth.clone();
                        if let Some(auth) = &auth {
                            tell_profiles(&hook, &auth.user);
                        }
                        ctx.emit(CoreEvent::AccountChanged { user: auth.as_ref().map(map::user) });
                        ctx.emit(CoreEvent::ProfilesChanged);
                        ctx.emit(CoreEvent::AddonsChanged);
                        ctx.emit(CoreEvent::LibraryChanged);
                    }
                    Event::AddonsPulledFromAPI { transport_urls } if !transport_urls.is_empty() => {
                        ctx.emit(CoreEvent::AddonsChanged)
                    }
                    Event::AddonInstalled { .. } | Event::AddonUninstalled { .. } | Event::AddonUpgraded { .. } => {
                        ctx.emit(CoreEvent::AddonsChanged)
                    }
                    Event::LibraryItemsPulledFromAPI { ids } if !ids.is_empty() => ctx.emit(CoreEvent::LibraryChanged),
                    // Other new episodes than before (`LibraryItem.new_episodes`).
                    Event::NotificationsPushedToStorage { .. } => ctx.emit(CoreEvent::LibraryChanged),
                    _ => {}
                }
            }
        });
    }

    /// Connectivity changed (already stored in `ctx`). Back online while the account's addons
    /// are "locked" (the last pull failed, e.g. the app started with no network, and
    /// stremio-core refuses to install or remove until a pull succeeds): they are pulled again,
    /// so the user does not have to find "Sync now" first. `back`: the network has just come back.
    /// What was watched without it is sent then, and what was watched elsewhere is fetched.
    pub fn online_changed(&self, back: bool) {
        if !self.ctx.is_online() || self.user().is_none() || self.pin_needed().is_some() {
            return;
        }
        let (core, addons) = (self.core.clone(), self.addons_locked());
        runtime().spawn(async move {
            if addons {
                core.action(ActionCtx::PullAddonsFromAPI);
            }
            if back {
                core.action(ActionCtx::SyncLibraryWithAPI);
            }
        });
    }

    /// The account keeps one record for each title, and the last one that is sent stays. Before this
    /// device writes in it, it takes over what another one has written since: the marks of the
    /// episodes watched there would be gone otherwise. Without an answer the own record is used.
    async fn catch_up_title(&self, uid: &Option<String>, id: &str) {
        let Some(key) = self.core.model().profile.auth_key().cloned().filter(|_| self.ctx.is_online()) else { return };
        let request = profiles::library_request(&key, DatastoreCommand::Get { ids: vec![id.to_owned()], all: false });
        let Ok(LibraryItemsResponse(items)) = profiles::ask::<_, _, LibraryItemsResponse>(request.clone(), CATCH_UP_TIMEOUT).await else { return };
        let mtime = self.library_item(id).map(|item| item.mtime);
        if items.iter().any(|item| item.id == id && mtime.is_none_or(|mtime| item.mtime > mtime)) {
            self.core.dispatch_as(uid, Msg::Internal(Internal::LibraryPullResult(request, Ok(items))));
        }
    }

    /// Logged in, and the last pull of the account's addons failed (or brought none at all, not even
    /// those that every account has).
    fn addons_locked(&self) -> bool {
        let model = self.core.model();
        model.profile.auth.is_some() && (model.profile.addons_locked || model.profile.addons.is_empty())
    }

    /// Before the addons are changed: if they are locked and there is a network, pulls them
    /// once more and waits for the answer (a success unlocks them). Still locked afterwards:
    /// the change is refused by stremio-core with `UserAddonsAreLocked` (see `ctx_error`).
    async fn unlock_addons(&self) {
        if !self.addons_locked() || !self.ctx.is_online() {
            return;
        }
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::PullAddonsFromAPI);
        // Sent after every pull, with the new state.
        let _ = wait_for(&mut rx, UNLOCK_TIMEOUT, |event| matches!(event, Event::UserAddonsLocked { .. }).then_some(())).await;
    }

    fn installed(&self) -> Vec<Descriptor> {
        self.core.model().profile.addons.clone()
    }

    /// The addons to send requests to: the installed ones, minus those served by the Stremio
    /// desktop app on its own machine ("Local Files", http://127.0.0.1:11470). There is no such
    /// server on a phone, so asking would only add a failed section to every streams list.
    /// Other addons on 127.0.0.1 are asked: an app on this device can serve one.
    fn askable(&self) -> Vec<Descriptor> {
        self.core.model().profile.addons.iter().filter(|a| !is_desktop_server(&a.transport_url)).cloned().collect()
    }

    fn library_item(&self, meta_id: &str) -> Option<CoreLibraryItem> {
        self.core.model().library.items.get(meta_id).cloned()
    }

    async fn meta_item(&self, kind: &str, id: &str) -> CoreResult<Arc<MetaItem>> {
        if let Some(meta) = self.metas.asked(id) {
            return Ok(meta);
        }
        let uid = self.uid();
        match fetch_meta(&self.askable(), kind, id, |_| {}).await {
            _ if self.uid() != uid => Err(other_profile()),
            Ok((meta, addon)) => Ok(self.metas.keep(id, meta, addon)),
            Err(e) => self.metas.any(id).map(|kept| kept.meta).ok_or(e),
        }
    }

    /// `uid`: whose library it is (`uid()` when the change began).
    fn save_library_item(&self, uid: &Option<String>, item: CoreLibraryItem) -> CoreResult<()> {
        let saved = self.core.dispatch_as(uid, Msg::Internal(Internal::UpdateLibraryItem(item)));
        saved.then_some(()).ok_or_else(other_profile)
    }

    // ---- account ----

    /// Logs in, then pulls addons and library. Emits AccountChanged, AddonsChanged, LibraryChanged.
    pub async fn login(&self, email: String, password: String) -> CoreResult<User> {
        let email = email.trim().to_owned();
        if email.is_empty() || password.is_empty() {
            return Err(CoreError::invalid("Enter your email and password"));
        }
        self.authenticate(AuthRequest::Login { email, password, facebook: false }).await
    }

    async fn authenticate(&self, request: AuthRequest) -> CoreResult<User> {
        let mut rx = self.core.subscribe();
        // stremio-core's authenticate also fetches the account's addons and library.
        self.core.action(ActionCtx::Authenticate(request));
        let outcome = wait_for(&mut rx, LOGIN_TIMEOUT, |event| match event {
            Event::UserAuthenticated { .. } => Some(Ok(())),
            Event::Error { error, source } if matches!(**source, Event::UserAuthenticated { .. }) => Some(Err(ctx_error(error))),
            _ => None,
        })
        .await;
        match outcome {
            Some(Ok(())) => {
                self.lock().take();
                self.user().ok_or_else(|| CoreError::internal("Login did not complete"))
            }
            Some(Err(e)) => Err(e),
            None => Err(CoreError::network("Stremio did not answer in time")),
        }
    }

    /// Emits AccountChanged (user None), AddonsChanged, LibraryChanged.
    pub async fn logout(&self) -> CoreResult<()> {
        if self.user().is_none() {
            return Ok(());
        }
        // Resets profile, addons (back to the defaults) and library at once; the session is
        // deleted on the server in the background. The events come from `forward_core_events`.
        let main_key = self.core.model().profile.master_key.clone();
        self.core.action(ActionCtx::Logout);
        if let Some(key) = main_key {
            self.end_session(key);
        }
        self.lock().take();
        self.metas.clear();
        env::forget_answers();
        self.forget_iptv_lists();
        Ok(())
    }

    /// The logged-in user, from memory (no network).
    pub fn user(&self) -> Option<User> {
        self.core.model().profile.auth.as_ref().map(map::user)
    }

    /// Pulls addons and library from the account (no-op when logged out, or while the PIN is
    /// needed). Emits the change events. The list of profiles is asked for next to it.
    pub async fn sync(self: &Arc<Self>) -> CoreResult<()> {
        if self.user().is_none() {
            return Ok(());
        }
        let this = self.clone();
        runtime().spawn(async move { this.pull_profiles().await });
        if self.pin_needed().is_some() {
            return Ok(());
        }
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::PullAddonsFromAPI);
        self.core.action(ActionCtx::SyncLibraryWithAPI);
        let (mut addons_done, mut library_done, mut pulling) = (false, false, false);
        let mut error: Option<CoreError> = None;
        let finished = wait_for(&mut rx, SYNC_TIMEOUT, |event| {
            match event {
                Event::AddonsPulledFromAPI { .. } => addons_done = true,
                Event::LibrarySyncWithAPIPlanned { plan, .. } => {
                    pulling = !plan.0.is_empty();
                    library_done = !pulling;
                }
                Event::LibraryItemsPulledFromAPI { .. } => library_done = true,
                // Another profile was opened, which came with everything.
                Event::UserAuthenticated { .. } => (addons_done, library_done) = (true, true),
                Event::UserLoggedOut { .. } => {
                    error = Some(CoreError::auth("Your session has ended. Log in again."));
                    addons_done = true;
                    library_done = true;
                }
                Event::Error { error: e, source } => match **source {
                    Event::AddonsPulledFromAPI { .. } => {
                        error.get_or_insert(ctx_error(e));
                        addons_done = true;
                    }
                    Event::LibrarySyncWithAPIPlanned { .. } | Event::LibraryItemsPulledFromAPI { .. } => {
                        error.get_or_insert(ctx_error(e));
                        library_done = true;
                    }
                    _ => {}
                },
                _ => {}
            }
            (addons_done && library_done).then_some(())
        })
        .await;
        match (finished, error) {
            (_, Some(e)) => Err(e),
            (Some(()), None) => Ok(()),
            (None, None) => Err(CoreError::network("Stremio did not answer in time")),
        }
    }

    // ---- addons ----

    /// Installed addons, in order (no network).
    pub fn addons(&self) -> Vec<Addon> {
        let model = self.core.model();
        let addons = model.profile.addons.iter().map(map::addon);
        if profiles::manages_addons(&model) {
            return addons.collect();
        }
        addons.map(|a| Addon { protected: true, configure_url: None, ..a }).collect()
    }

    /// Why the addons of `uid` (`uid()` when the change began) are not changed now. Not without a
    /// network: a change made now would stay in the app: the account would keep its list and the
    /// next sync would put that list back.
    fn refuse_change(&self, uid: &Option<String>) -> CoreResult<()> {
        if self.uid() != *uid {
            return Err(other_profile());
        }
        if !profiles::manages_addons(&self.core.model()) {
            return Err(CoreError::unsupported("This profile may not change its addons"));
        }
        if uid.is_some() && !self.ctx.is_online() {
            return Err(CoreError::network(
                "You are offline: addons can only be changed online",
            ));
        }
        Ok(())
    }

    /// After a change of the addon list of a logged-in user (`before` -> the list as it is
    /// now): waits until the account has taken the new list. If it has not (no connection,
    /// the server refused, no answer in time), the list is put back to `before`, so the app
    /// never shows a list that the account does not have, and the reason is the error.
    /// `rx` was subscribed before the change, so the answer cannot have been missed.
    async fn pushed_or_put_back(&self, rx: &mut tokio::sync::broadcast::Receiver<Event>, before: Vec<Descriptor>) -> CoreResult<()> {
        let after = self.installed();
        let pushed = wait_for(rx, PUSH_TIMEOUT, |event| match event {
            Event::AddonsPushedToAPI { .. } => Some(Ok(())),
            Event::Error { error, source } if matches!(**source, Event::AddonsPushedToAPI { .. }) => Some(Err(ctx_error(error))),
            _ => None,
        })
        .await;
        let error = match pushed {
            Some(Ok(())) => return Ok(()),
            Some(Err(e)) => e,
            None => CoreError::network("Stremio did not answer in time"),
        };
        if self.core.restore_addons(&after, before) {
            self.ctx.emit(CoreEvent::AddonsChanged);
        }
        Err(match error {
            CoreError::Network { reason } => CoreError::network(format!("Your Stremio account could not be updated ({reason})")),
            other => other,
        })
    }

    /// `url`: a manifest URL (`https://.../manifest.json`) or a `stremio://` link. Fetches the
    /// manifest (not again after `check_addon`: what was shown is installed), installs, pushes to
    /// the account. Emits AddonsChanged.
    ///
    /// Logged in: the addon is installed only if the account takes it. With no network it is
    /// refused at once; if the account cannot be updated, the list is put back and the reason
    /// is the error.
    pub async fn install_addon(&self, url: String) -> CoreResult<Addon> {
        let (url, uid) = (addon_url(&url)?, self.uid());
        self.refuse_change(&uid)?;
        let descriptor = self.descriptor_to_install(&url).await?;
        // From here to the account's answer: nothing else changes the addon list.
        let _one_at_a_time = self.addon_change.lock().await;
        // First: a pull that unlocks the addons can also bring this one in.
        self.unlock_addons().await;
        if let Some(existing) = self.installed().iter().find(|a| **a == descriptor) {
            return Ok(map::addon(existing));
        }
        self.refuse_change(&uid)?;
        let logged_in = self.user().is_some();
        let before = self.installed();
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::InstallAddon(descriptor.clone()));
        // The outcome is decided inside the dispatch: the event is already in the channel.
        let outcome = wait_for(&mut rx, Duration::from_secs(5), |event| match event {
            Event::AddonInstalled { transport_url, .. } if *transport_url == descriptor.transport_url => Some(Ok(())),
            Event::Error { error, source } if matches!(**source, Event::AddonInstalled { .. }) => Some(Err(ctx_error(error))),
            _ => None,
        })
        .await;
        match outcome {
            Some(Ok(())) => {
                if logged_in {
                    self.pushed_or_put_back(&mut rx, before).await?;
                }
                // (Set up again under the same address, it has other answers.)
                env::forget_answers();
                Ok(map::addon(&descriptor))
            }
            Some(Err(e)) => Err(e),
            None => Err(CoreError::internal("The addon could not be installed")),
        }
    }

    /// Emits AddonsChanged. Logged in: as for `install_addon`, the addon is removed only if
    /// the account takes the change.
    pub async fn remove_addon(&self, transport_url: String) -> CoreResult<()> {
        let uid = self.uid();
        self.refuse_change(&uid)?;
        // From here to the account's answer: nothing else changes the addon list.
        let _one_at_a_time = self.addon_change.lock().await;
        // First: a pull that unlocks the addons can also change the list looked at below.
        self.unlock_addons().await;
        let wanted = transport_url.trim();
        let parsed = Url::parse(wanted).ok();
        let before = self.installed();
        let descriptor = before
            .iter()
            .find(|a| a.transport_url.as_str() == wanted || parsed.as_ref() == Some(&a.transport_url))
            .cloned()
            .ok_or_else(|| CoreError::not_found("This addon is not installed"))?;
        if descriptor.flags.protected {
            return Err(CoreError::invalid(format!("{} cannot be removed", addons::addon_name(&descriptor))));
        }
        self.refuse_change(&uid)?;
        let logged_in = self.user().is_some();
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::UninstallAddon(descriptor.clone()));
        let outcome = wait_for(&mut rx, Duration::from_secs(5), |event| match event {
            Event::AddonUninstalled { transport_url, .. } if *transport_url == descriptor.transport_url => Some(Ok(())),
            Event::Error { error, source } if matches!(**source, Event::AddonUninstalled { .. }) => Some(Err(ctx_error(error))),
            _ => None,
        })
        .await;
        let removed = match outcome {
            Some(Ok(())) if logged_in => self.pushed_or_put_back(&mut rx, before).await,
            Some(result) => result,
            None => Err(CoreError::internal("The addon could not be removed")),
        };
        if removed.is_ok() {
            self.forget_iptv_lists();
        }
        removed
    }

    // ---- catalogs ----

    /// The catalogs of the home board, in the order of their rows: the first page of every
    /// catalog of the installed addons that needs no extra, in addon order.
    fn home_jobs(&self) -> Vec<RowJob> {
        let addons = self.askable();
        // stremio-core picks the catalogs that can be asked with no extra (the board).
        let no_extra = Vec::new();
        let plan = AggrRequest::AllCatalogs { extra: &no_extra, r#type: &None }.plan(&addons);
        let model = self.core.model();
        plan.into_iter()
            .filter_map(|(addon, request)| {
                let catalog = addon.manifest.find_catalog(&request.path.id, &request.path.r#type)?;
                if profiles::hidden_on_home(&model, addon, catalog) {
                    return None;
                }
                Some(RowJob {
                    addon_url: request.base,
                    addon_name: addons::addon_name(addon),
                    catalog_id: catalog.id.clone(),
                    kind: catalog.r#type.clone(),
                    title: home_title(catalog.name.as_deref(), &addons::addon_name(addon), &catalog.r#type),
                    path: request.path,
                    browsable: true,
                })
            })
            .collect()
    }

    fn uid(&self) -> Option<String> {
        self.core.uid()
    }

    /// Loads the home board. Returns at once; results come as events carrying the caller's
    /// `request_id`: one HomeRowLoaded per catalog with items, as soon as its addon answers (one
    /// slow addon holds back no other), then HomeFinished (always). A newer request ends an
    /// older one. What was loaded is saved for `saved_home`.
    pub fn request_home(self: &Arc<Self>, request_id: i64) {
        let (cancel_tx, cancel_rx) = oneshot::channel::<()>();
        // The request before this one ends: its sender is dropped.
        *self.home_request.lock().unwrap_or_else(|e| e.into_inner()) = Some(cancel_tx);
        let this = self.clone();
        // The home screen is what the app starts with and what a pull refreshes.
        self.look_for_new_episodes();
        self.look_after_iptv();
        // One task emits every event of the request, so their order is fixed.
        runtime().spawn(async move {
            let uid = this.uid();
            let jobs = this.home_jobs();
            let places: Vec<String> = jobs.iter().map(RowJob::row_id).collect();
            let mut loaded = HashMap::new();
            let outcome = rows_as_they_come(jobs, cancel_rx, |index, row| {
                loaded.insert(index, row.clone());
                if this.uid() == uid {
                    this.ctx.emit(CoreEvent::HomeRowLoaded { request_id, index: index as i32, row });
                }
            })
            .await;
            let error = outcome.all_failed().then(|| "Cannot load the catalogs. Check your connection.".to_owned());
            // Not for another account or profile (that sends its own request).
            if !outcome.cancelled && error.is_none() && this.uid() == uid {
                let before = saved_home_file().await.filter(|s| s.uid == uid).map(|s| s.rows).unwrap_or_default();
                let rows = rows_to_save(&places, loaded, &outcome.failed, before, crate::offline::db::now_secs());
                // (Those that were read at the start are old now.)
                this.first_home.lock().unwrap_or_else(|e| e.into_inner()).take();
                if let Err(e) = AppEnv::set_storage(HOME_STORAGE_KEY, Some(&SavedHome { uid, rows })).await {
                    log::warn!("stremio storage: the home rows were not saved: {}", e.message());
                }
            }
            let failed = outcome.failed.iter().map(|i| *i as i32).collect();
            this.ctx.emit(CoreEvent::HomeFinished { request_id, failed, error });
        });
    }

    /// The rows `request_home` loaded last, for this account: those whose catalog is still
    /// installed, with the place each has now. No network.
    pub async fn saved_home(&self) -> Vec<HomeRow> {
        let first = self.first_home.lock().unwrap_or_else(|e| e.into_inner()).take();
        let saved = match first {
            Some(read) => read.await.ok().flatten(),
            None => saved_home_file().await,
        };
        let Some(saved) = saved.filter(|s| s.uid == self.uid()) else { return Vec::new() };
        let places: HashMap<String, usize> = self.home_jobs().iter().enumerate().map(|(i, job)| (job.row_id(), i)).collect();
        let mut rows: Vec<HomeRow> =
            saved.rows.into_iter().filter_map(|s| places.get(&s.row.id).map(|i| HomeRow { index: *i as i32, row: s.row })).collect();
        rows.sort_by_key(|r| r.index);
        rows
    }

    /// Catalogs for the Discover filters, from the installed manifests (no network).
    pub fn discover_catalogs(&self) -> Vec<DiscoverCatalog> {
        let mut out = Vec::new();
        for addon in self.core.model().profile.addons.iter() {
            for catalog in &addon.manifest.catalogs {
                // Browsable = needs nothing, or only a genre.
                if catalog.extra.iter().any(|prop| prop.is_required && prop.name != "genre") {
                    continue;
                }
                let genre = catalog.extra.iter().find(|prop| prop.name == "genre");
                let genres = genre.as_ref().map(|prop| prop.options.clone()).unwrap_or_default();
                let genre_required = genre.as_ref().map(|prop| prop.is_required).unwrap_or(false);
                if genre_required && genres.is_empty() {
                    continue;
                }
                let nameless = |c: &&ManifestCatalog| c.r#type == catalog.r#type && c.name.as_deref().is_none_or(|n| n.trim().is_empty());
                let shared = addon.manifest.catalogs.iter().filter(nameless).count() > 1;
                out.push(DiscoverCatalog {
                    addon_url: addon.transport_url.to_string(),
                    addon_name: addons::addon_name(addon),
                    catalog_id: catalog.id.clone(),
                    kind: catalog.r#type.clone(),
                    name: catalog_name(catalog, &addons::addon_name(addon), shared),
                    genres,
                    genre_required,
                });
            }
        }
        out
    }

    pub async fn discover(&self, query: DiscoverQuery) -> CoreResult<CatalogPage> {
        let skip = query.skip.max(0);
        let (base, path, pages) = {
            let model = self.core.model();
            let addon = model
                .profile
                .addons
                .iter()
                .find(|a| a.transport_url.as_str() == query.addon_url)
                .ok_or_else(|| CoreError::not_found("This catalog's addon is not installed any more"))?;
            let catalog = addon
                .manifest
                .find_catalog(&query.catalog_id, &query.kind)
                .ok_or_else(|| CoreError::not_found("The addon no longer has this catalog"))?;
            let genre_prop = catalog.extra.iter().find(|prop| prop.name == "genre");
            let pages = catalog.extra.iter().any(|prop| prop.name == "skip");
            let mut extras = Vec::new();
            if let Some(prop) = genre_prop {
                let genre = query
                    .genre
                    .clone()
                    .filter(|g| !g.trim().is_empty())
                    .or_else(|| prop.is_required.then(|| prop.options.first().cloned()).flatten());
                if let Some(genre) = genre {
                    extras.push(extra("genre", genre));
                }
            }
            if skip > 0 {
                if !pages {
                    return Ok(CatalogPage { items: Vec::new(), has_more: false, next_skip: skip });
                }
                extras.push(extra("skip", skip.to_string()));
            }
            let path = ResourcePath::with_extra(CATALOG_RESOURCE_NAME, &catalog.r#type, &catalog.id, &extras);
            if !catalog.is_extra_supported(&path.extra) {
                return Err(CoreError::invalid("This catalog needs a filter that is not set"));
            }
            (addon.transport_url.clone(), path, pages)
        };
        let metas = match resource(&base, &path, CATALOG_TIMEOUT).await {
            Ok(ResourceResponse::Metas { metas }) => metas,
            Ok(ResourceResponse::MetasDetailed { metas_detailed }) => metas_detailed.into_iter().map(|m| m.preview).collect(),
            Ok(_) => Vec::new(),
            Err(reason) => return Err(CoreError::network(format!("Cannot load the catalog: {reason}"))),
        };
        let items: Vec<MetaPreview> = metas.iter().map(map::meta_preview).collect();
        Ok(CatalogPage { has_more: pages && !items.is_empty(), next_skip: skip + items.len() as i32, items })
    }

    /// One job per addon catalog that supports search, in addon order (the order of the rows).
    fn search_jobs(&self, query: &str) -> Vec<RowJob> {
        let query = query.trim();
        if query.is_empty() {
            return Vec::new();
        }
        let addons = self.askable();
        let search = vec![extra("search", query)];
        let plan = AggrRequest::AllCatalogs { extra: &search, r#type: &None }.plan(&addons);
        plan.into_iter()
            .map(|(addon, request)| {
                let name = addon.manifest.find_catalog(&request.path.id, &request.path.r#type).and_then(|c| c.name.clone());
                RowJob {
                    addon_url: request.base,
                    addon_name: addons::addon_name(addon),
                    catalog_id: request.path.id.clone(),
                    kind: request.path.r#type.clone(),
                    title: search_title(name.as_deref(), &addons::addon_name(addon), &request.path.r#type),
                    path: request.path,
                    browsable: false,
                }
            })
            .collect()
    }

    /// Searches every addon catalog that supports search. Returns at once; results come as
    /// events carrying the caller's `request_id`: one SearchRowLoaded per catalog with results,
    /// as soon as its addon answers (`index` = the row's place in addon order), then
    /// SearchFinished (always, also after `cancel_search`; its `error` is set only when every
    /// addon failed). An empty query finishes at once with no rows.
    pub fn request_search(self: &Arc<Self>, request_id: i64, query: String) {
        let (cancel_tx, cancel_rx) = oneshot::channel::<()>();
        // Same id asked again: the old request ends (its sender is dropped).
        self.search_requests.lock().unwrap_or_else(|e| e.into_inner()).insert(request_id, cancel_tx);
        let this = self.clone();
        // One task emits every event of the request, so their order is fixed.
        runtime().spawn(async move {
            let uid = this.uid();
            let jobs = this.search_jobs(&query);
            let outcome = rows_as_they_come(jobs, cancel_rx, |index, row| {
                if this.uid() == uid {
                    this.ctx.emit(CoreEvent::SearchRowLoaded { request_id, index: index as i32, row });
                }
            })
            .await;
            {
                // Remove our own entry only (a newer request may have reused the id).
                let mut requests = this.search_requests.lock().unwrap_or_else(|e| e.into_inner());
                if requests.get(&request_id).is_some_and(|tx| tx.is_closed()) {
                    requests.remove(&request_id);
                }
            }
            let error = outcome.all_failed().then(|| "Cannot search. Check your connection.".to_owned());
            this.ctx.emit(CoreEvent::SearchFinished { request_id, error });
        });
    }

    /// Stops a search: no more SearchRowLoaded for it. Unknown or finished ids are ignored.
    pub fn cancel_search(&self, request_id: i64) {
        let cancel = self.search_requests.lock().unwrap_or_else(|e| e.into_inner()).remove(&request_id);
        if let Some(cancel) = cancel {
            let _ = cancel.send(());
        }
    }

    // ---- meta ----

    /// Details from the first addon that has them, merged with library state
    /// (`in_library`, watched flags, resume position). While that one is waited for, another's
    /// come as MetaEarly.
    pub async fn meta(&self, kind: String, id: String) -> CoreResult<MetaDetail> {
        // Always ask again (new episodes); the cache is the fallback when the addon is down.
        let uid = self.uid();
        self.metas.opened(&id);
        let early = |(meta, addon): &(MetaItem, Url)| {
            if self.uid() == uid {
                // (For the streams that came with them.)
                self.metas.keep_saved(&id, meta.clone(), addon.clone());
                let meta = map::meta_detail(meta, self.library_item(&meta.preview.id).as_ref());
                self.ctx.emit(CoreEvent::MetaEarly { kind: kind.clone(), id: id.clone(), meta });
            }
        };
        let meta = match fetch_meta(&self.askable(), &kind, &id, early).await {
            _ if self.uid() != uid => return Err(other_profile()),
            Ok((meta, addon)) => {
                let (ctx, asked, saved, from) = (self.ctx.clone(), id.clone(), meta.clone(), addon.clone());
                runtime().spawn_blocking(move || saved_titles::save(&ctx, uid, kind, asked, from, saved));
                self.metas.keep(&id, meta, addon)
            }
            Err(e) => self.metas.any(&id).ok_or(e)?.meta,
        };
        let item = self.library_item(&meta.preview.id);
        Ok(map::meta_detail(&meta, item.as_ref()))
    }

    /// The details of a title that may be opened next: `meta` then has less to wait for, or nothing. It does not count as
    /// opened: nothing is saved of it, and no MetaEarly comes.
    pub async fn look_ahead(&self, kind: String, id: String) -> CoreResult<MetaDetail> {
        let uid = self.uid();
        let answer = fetch_meta(&self.askable(), &kind, &id, |_| {}).await;
        if self.uid() != uid {
            return Err(other_profile());
        }
        let (meta, addon) = answer?;
        let meta = self.metas.keep(&id, meta, addon);
        Ok(map::meta_detail(&meta, self.library_item(&meta.preview.id).as_ref()))
    }

    /// The details as they were when the title was opened last, with the library's state of now.
    /// None: not known any more, or their addon is gone.
    pub async fn saved_meta(&self, kind: String, id: String) -> Option<MetaDetail> {
        let (ctx, uid, asked) = (self.ctx.clone(), self.uid(), id.clone());
        let saved = runtime().spawn_blocking(move || saved_titles::read(&ctx, uid, &kind, &asked)).await.ok()??;
        if !self.installed().iter().any(|a| a.transport_url == saved.addon) {
            return None;
        }
        let meta = self.metas.keep_saved(&id, saved.meta, saved.addon);
        let item = self.library_item(&meta.preview.id);
        Some(map::meta_detail(&meta, item.as_ref()))
    }

    // ---- streams ----

    /// Asks every addon that serves streams for this video. Returns at once; results come as
    /// events carrying the caller's `request_id`: StreamsStarted, then one StreamsLoaded per
    /// addon, then StreamsFinished (always, also after `cancel_streams`).
    pub fn request_streams(self: &Arc<Self>, request_id: i64, kind: String, meta_id: String, video_id: String) {
        self.ask_for_streams(request_id, kind, meta_id, video_id, None)
    }

    /// The same, of the addons at these addresses alone (`StreamGroup.addon_url`).
    pub fn request_streams_of(self: &Arc<Self>, request_id: i64, kind: String, meta_id: String, video_id: String, addon_urls: Vec<String>) {
        self.ask_for_streams(request_id, kind, meta_id, video_id, Some(addon_urls))
    }

    fn ask_for_streams(self: &Arc<Self>, request_id: i64, kind: String, meta_id: String, video_id: String, only: Option<Vec<String>>) {
        let (cancel_tx, mut cancel_rx) = oneshot::channel::<()>();
        // Same id asked again: the old request ends (its sender is dropped).
        self.stream_requests.lock().unwrap_or_else(|e| e.into_inner()).insert(request_id, cancel_tx);
        let this = self.clone();
        // One task emits every event of the request, so their order is fixed.
        runtime().spawn(async move {
            let uid = this.uid();
            let addons = this.askable();
            let torrents = this.ctx.torrents_usable();
            let path = ResourcePath::without_extra(STREAM_RESOURCE_NAME, &kind, &video_id);
            // With its place among all the addons, which the ids of its streams begin with: they differ from those of the
            // others also when only some are asked.
            let plan: Vec<_> = AggrRequest::AllOfResource(path)
                .plan(&addons)
                .into_iter()
                .enumerate()
                .filter(|(_, (_, request))| only.as_ref().is_none_or(|only| only.iter().any(|url| *url == request.base.as_str())))
                .collect();
            let mut addon_names: Vec<String> = plan.iter().map(|(_, (addon, _))| addons::addon_name(addon)).collect();
            // (What came with the title's details has not failed.)
            let own = if only.is_none() { this.own_streams(&addons, &kind, &meta_id, &video_id) } else { None };
            let mut addon_urls: Vec<String> = plan.iter().map(|(_, (_, request))| request.base.to_string()).collect();
            addon_names.splice(0..0, own.iter().map(|group| group.addon_name.clone()));
            addon_urls.splice(0..0, own.iter().map(|group| group.addon_url.clone()));
            this.ctx.emit(CoreEvent::StreamsStarted { request_id, addon_names, addon_urls });
            if let Some(group) = own {
                this.ctx.emit(CoreEvent::StreamsLoaded { request_id, group });
            }

            let mut pending = plan
                .into_iter()
                .map(|(index, (addon, request))| {
                    let name = addons::addon_name(addon);
                    async move {
                        let result = resource(&request.base, &request.path, STREAM_TIMEOUT).await;
                        (index, name, request.base, result)
                    }
                })
                .collect::<FuturesUnordered<_>>();
            loop {
                tokio::select! {
                    biased;
                    _ = &mut cancel_rx => break,
                    next = pending.next() => {
                        let Some((index, addon_name, base, result)) = next else { break };
                        if this.uid() != uid {
                            break;
                        }
                        let addon_url = base.to_string();
                        let (streams, error) = match result {
                            Ok(ResourceResponse::Streams { streams }) => {
                                let prefix = format!("a{index}");
                                let origin = map::StreamOrigin {
                                    addon_url: &addon_url,
                                    addon_name: &addon_name,
                                    kind: &kind,
                                    meta_id: &meta_id,
                                    video_id: &video_id,
                                    id_prefix: &prefix,
                                    torrents,
                                };
                                (streams.iter().enumerate().map(|(i, s)| map::stream_item(s, i, &origin)).collect(), None)
                            }
                            Ok(_) => (Vec::new(), None),
                            Err(reason) => (Vec::new(), Some(reason)),
                        };
                        let keys = streams.iter().map(stream_key).collect();
                        let refused = error.as_deref() == Some(REFUSED);
                        let group = StreamGroup { addon_name, addon_url, streams, error, refused, keys };
                        this.ctx.emit(CoreEvent::StreamsLoaded { request_id, group });
                    }
                }
            }
            drop(pending);
            drop(cancel_rx);
            {
                // Remove our own entry only (a newer request may have reused the id).
                let mut requests = this.stream_requests.lock().unwrap_or_else(|e| e.into_inner());
                if requests.get(&request_id).is_some_and(|tx| tx.is_closed()) {
                    requests.remove(&request_id);
                }
            }
            this.ctx.emit(CoreEvent::StreamsFinished { request_id });
        });
    }

    /// The streams that came with the title's details, which the title's page has just loaded.
    fn own_streams(&self, addons: &[Descriptor], kind: &str, meta_id: &str, video_id: &str) -> Option<StreamGroup> {
        let kept = self.metas.any(meta_id)?;
        let streams = links::own_streams(&kept.meta, video_id);
        let addon = addons.iter().find(|addon| addon.transport_url == kept.addon)?;
        let (addon_url, addon_name) = (addon.transport_url.to_string(), addons::addon_name(addon));
        let origin =
            map::StreamOrigin { addon_url: &addon_url, addon_name: &addon_name, kind, meta_id, video_id, id_prefix: "own", torrents: self.ctx.torrents_usable() };
        let streams: Vec<StreamItem> = streams.iter().enumerate().map(|(i, s)| map::stream_item(s, i, &origin)).collect();
        let keys = streams.iter().map(stream_key).collect();
        (!streams.is_empty()).then_some(StreamGroup { addon_name, addon_url, streams, error: None, refused: false, keys })
    }

    pub fn forget_answers(&self) {
        env::forget_answers()
    }

    /// Stops a request: no more StreamsLoaded for it. Unknown or finished ids are ignored.
    pub fn cancel_streams(&self, request_id: i64) {
        let cancel = self.stream_requests.lock().unwrap_or_else(|e| e.into_inner()).remove(&request_id);
        if let Some(cancel) = cancel {
            let _ = cancel.send(());
        }
    }

    /// SEAM for the downloads module: a stream's link has expired. Asks `old.addon_url` again
    /// for (`old.kind`, `old.video_id`) and returns the stream that matches `old` (same
    /// `binge_group` and `filename` if set, else same info hash, else same name+description).
    /// `NotFound` if the addon no longer offers it. An addon that was configured again since is
    /// asked at its new address (`addon_of_stream`). In an account with several profiles the stream
    /// can be from another one, whose addons are not here: `old.addon_url` itself is asked first.
    pub async fn refetch_stream(&self, old: &StreamItem) -> CoreResult<StreamItem> {
        let saved = (self.profiles().len() > 1).then(|| Url::parse(&old.addon_url).ok()).flatten();
        let mut bases: Vec<Url> = saved.into_iter().chain(self.addon_of_stream(old)).collect();
        bases.dedup();
        let mut answer = Err(CoreError::not_found(format!("{} is not installed any more", old.addon_name)));
        for base in bases {
            answer = self.stream_again(&base, old).await;
            if answer.is_ok() {
                break;
            }
        }
        answer
    }

    async fn stream_again(&self, base: &Url, old: &StreamItem) -> CoreResult<StreamItem> {
        let gone = || CoreError::not_found(format!("{} no longer offers this stream", old.addon_name));
        let path = ResourcePath::without_extra(STREAM_RESOURCE_NAME, &old.kind, &old.video_id);
        env::forget_answers();
        let streams = match resource(base, &path, STREAM_TIMEOUT).await {
            Ok(ResourceResponse::Streams { streams }) => streams,
            Ok(_) => return Err(gone()),
            Err(reason) => return Err(CoreError::network(format!("Cannot ask {} again: {reason}", old.addon_name))),
        };
        let origin = map::StreamOrigin {
            addon_url: &old.addon_url,
            addon_name: &old.addon_name,
            kind: &old.kind,
            meta_id: &old.meta_id,
            video_id: &old.video_id,
            id_prefix: "r",
            torrents: self.ctx.torrents_usable(),
        };
        let fresh = streams.iter().enumerate().map(|(i, s)| map::stream_item(s, i, &origin)).collect();
        let mut found = matching_stream(old, fresh).ok_or_else(gone)?;
        found.id = old.id.clone();
        Ok(found)
    }

    /// See `Bridge::fresh_stream`.
    pub async fn fresh_stream(&self, stream: StreamItem) -> StreamItem {
        if !matches!(stream.source, StreamSource::Url { .. }) || !self.ctx.is_online() {
            return stream;
        }
        match tokio::time::timeout(FRESH_LINK_TIMEOUT, self.refetch_stream(&stream)).await {
            // Not a torrent in the place of a link: the user picked a link.
            Ok(Ok(fresh)) if matches!(fresh.source, StreamSource::Url { .. }) => fresh,
            _ => stream,
        }
    }

    // ---- subtitles ----

    /// The subtitle files that the installed subtitle addons (e.g. OpenSubtitles) offer for this
    /// video, in addon order. An addon that fails or does not answer in time is left out:
    /// subtitles are an extra and the video plays without them, so this never fails.
    pub async fn subtitles(&self, kind: String, video_id: String) -> Vec<SubtitleTrack> {
        let addons = self.askable();
        let path = ResourcePath::without_extra(SUBTITLES_RESOURCE_NAME, &kind, &video_id);
        let plan = AggrRequest::AllOfResource(path).plan(&addons);
        let names: Vec<String> = plan.iter().map(|(addon, _)| addons::addon_name(addon)).collect();
        // One time limit for all of them: what has answered by then is the list.
        let requests = plan.into_iter().map(|(_, request)| async move { resource_future(&request.base, &request.path).await });
        let answers = answered_within(requests, SUBTITLES_TIMEOUT).await;
        let mut out = Vec::new();
        for (index, (addon_name, answer)) in names.into_iter().zip(answers).enumerate() {
            let Some(Ok(ResourceResponse::Subtitles { subtitles })) = answer else { continue };
            out.extend(map::subtitle_tracks(&subtitles, &format!("a{index}"), &addon_name));
        }
        out
    }

    // ---- library ----

    /// The user's library, most recently watched/added first (no network).
    pub fn library(&self) -> Vec<LibraryItem> {
        let model = self.core.model();
        let mut items: Vec<&CoreLibraryItem> = model.library.items.values().filter(|i| !i.removed && !i.temp).collect();
        items.sort_by(|a, b| {
            let key = |i: &CoreLibraryItem| i.state.last_watched.or(i.ctime).unwrap_or(i.mtime);
            key(b).cmp(&key(a)).then_with(|| a.id.cmp(&b.id))
        });
        items.into_iter().map(|i| calendar::library_item(&model, i)).collect()
    }

    /// What the library says of one title, as `library` and `continue_watching` would.
    pub fn title_state(&self, meta_id: &str) -> TitleState {
        let model = self.core.model();
        let Some(item) = model.library.items.get(meta_id) else { return TitleState { in_library: false, item: None } };
        let in_library = !item.removed && !item.temp;
        let known = in_library || item.is_in_continue_watching() || calendar::new_episodes(&model, item) > 0;
        TitleState { in_library, item: known.then(|| calendar::library_item(&model, item)) }
    }

    /// Titles in progress, and as in Stremio those with new episodes, most recent first (no
    /// network).
    pub fn continue_watching(&self) -> Vec<LibraryItem> {
        let model = self.core.model();
        let mut items: Vec<&CoreLibraryItem> =
            model.library.items.values().filter(|i| i.is_in_continue_watching() || calendar::new_episodes(&model, i) > 0).collect();
        items.sort_by(|a, b| {
            let key = |i: &CoreLibraryItem| calendar::newest_episode_at(&model, i).or(i.state.last_watched).unwrap_or(i.mtime);
            key(b).cmp(&key(a)).then_with(|| a.id.cmp(&b.id))
        });
        items.into_iter().take(50).map(|i| calendar::library_item(&model, i)).collect()
    }

    /// Emits LibraryChanged.
    pub async fn add_to_library(&self, kind: String, meta_id: String) -> CoreResult<()> {
        let uid = self.uid();
        let meta = self.meta_item(&kind, &meta_id).await?;
        if !self.core.dispatch_as(&uid, Msg::Action(Action::Ctx(ActionCtx::AddToLibrary(meta.preview.clone())))) {
            return Err(other_profile());
        }
        self.ctx.emit(CoreEvent::LibraryChanged);
        Ok(())
    }

    /// Emits LibraryChanged.
    pub async fn remove_from_library(&self, meta_id: String) -> CoreResult<()> {
        if self.library_item(&meta_id).is_some() {
            self.core.action(ActionCtx::RemoveFromLibrary(meta_id));
            self.ctx.emit(CoreEvent::LibraryChanged);
        }
        Ok(())
    }

    /// Takes a title out of "continue watching", as Stremio's "Dismiss" does: its position goes
    /// back to the start (stremio-core's `RewindLibraryItem`, synced to the account like any
    /// library change) and its new-episode notification is dismissed. Watched marks and the
    /// library itself stay. Unknown ids are ignored. Emits LibraryChanged.
    pub async fn dismiss_continue_watching(&self, meta_id: String) -> CoreResult<()> {
        if self.library_item(&meta_id).is_some() {
            self.core.action(ActionCtx::RewindLibraryItem(meta_id.clone()));
            self.core.action(ActionCtx::DismissNotificationItem(meta_id));
            self.ctx.emit(CoreEvent::LibraryChanged);
        }
        Ok(())
    }

    /// Saves the position locally (works offline) and syncs it to the account when possible.
    /// Emits LibraryChanged (not on every `Progress` report: on Started/Paused/Stopped/Ended).
    pub async fn report_progress(&self, report: ProgressReport) -> CoreResult<()> {
        if report.meta_id.is_empty() || report.video_id.is_empty() {
            return Err(CoreError::invalid("A progress report needs the title and the video"));
        }
        let uid = self.uid();
        if report.event == PlaybackEvent::Started {
            self.catch_up_title(&uid, &report.meta_id).await;
        }
        // Two reports of one video (PAUSED, then STOPPED) must not both start from the same item.
        let _one_at_a_time = self.progress.lock().unwrap_or_else(|e| e.into_inner());
        if report.event == PlaybackEvent::Progress {
            // The player reports every ~10 s; saving and pushing that often is not needed
            // (pause/stop/end are always saved).
            let mut last = self.last_progress_save.lock().unwrap_or_else(|e| e.into_inner());
            match &*last {
                Some((video, at)) if *video == report.video_id && at.elapsed() < PROGRESS_SAVE_EVERY => return Ok(()),
                _ => *last = Some((report.video_id.clone(), Instant::now())),
            }
        }
        let now = AppEnv::now();
        let meta = self.metas.any(&report.meta_id).map(|kept| kept.meta);
        if self.metas.asked(&report.meta_id).is_none() && report.event == PlaybackEvent::Started && self.ctx.is_online() {
            // Started from "continue watching" or a download: get the video list in the
            // background so that "watched" and "next episode" work for the later reports.
            let (metas, addons, core) = (self.metas.clone(), self.askable(), self.core.clone());
            let (kind, id, uid) = (report.kind.clone(), report.meta_id.clone(), uid.clone());
            runtime().spawn(async move {
                match fetch_meta(&addons, &kind, &id, |_| {}).await {
                    Ok((meta, addon)) if core.uid() == uid => drop(metas.keep(&id, meta, addon)),
                    _ => {}
                }
            });
        }
        // A title played without being in the library gets a temporary item (stremio-core's
        // convention: `temp` + `removed`): it shows in continue watching, not in the library.
        let mut item = self.library_item(&report.meta_id).unwrap_or_else(|| match &meta {
            Some(meta) => CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>)),
            None => CoreLibraryItem {
                id: report.meta_id.clone(),
                name: report.name.clone(),
                r#type: report.kind.clone(),
                poster: report.poster.as_deref().and_then(|p| Url::parse(p).ok()),
                poster_shape: Default::default(),
                removed: true,
                temp: true,
                ctime: Some(now),
                mtime: now,
                state: Default::default(),
                behavior_hints: MetaItemBehaviorHints::default(),
            },
        });
        if item.removed && !item.temp {
            // Removed from the library earlier, watched again: back as a temporary item.
            item.temp = true;
        }
        let position = report.position_ms.max(0) as u64;
        let duration = report.duration_ms.max(0) as u64;
        let state = &mut item.state;
        if state.video_id.as_deref() != Some(report.video_id.as_str()) {
            state.overall_time_watched = state.overall_time_watched.saturating_add(state.time_watched);
            state.time_watched = 0;
            state.flagged_watched = 0;
            state.video_id = Some(report.video_id.clone());
        } else if position > state.time_offset && position - state.time_offset <= 60_000 {
            // Played forward (not a seek): count it as watched time.
            state.time_watched = state.time_watched.saturating_add(position - state.time_offset);
        }
        state.time_offset = position;
        if duration > 0 {
            state.duration = duration;
        }
        state.last_watched = Some(now);

        let ended = report.event == PlaybackEvent::Ended;
        let far_enough = item.state.duration > 0 && position as f64 >= item.state.duration as f64 * WATCHED_AT;
        if ended || far_enough {
            if item.state.flagged_watched == 0 {
                item.state.flagged_watched = 1;
                item.state.times_watched = item.state.times_watched.saturating_add(1);
            }
            // (Not only with the flag: the list of videos can come later than the end of the video.)
            if let Some((meta, video)) = meta.as_ref().and_then(|m| m.videos.iter().find(|v| v.id == report.video_id).map(|v| (m, v))) {
                let watched = item.state.watched_bitfield(&meta.videos);
                if !watched.get_video(&video.id) {
                    item.mark_video_as_watched::<AppEnv>(&watched, video, true);
                    item.state.last_watched = Some(now);
                }
            }
        }
        if ended {
            // Continue watching moves on to the next episode, or the title leaves the row.
            let next = meta.as_ref().and_then(|m| m.next_video(&report.video_id, &now)).map(|v| v.id.clone());
            match next {
                Some(next) => item.advance_to_video(&next),
                None => item.state.time_offset = 0,
            }
        }
        self.save_library_item(&uid, item)?;
        if report.event == PlaybackEvent::Started {
            // As stremio-core's player does.
            self.core.action(ActionCtx::DismissNotificationItem(report.meta_id.clone()));
        }
        if report.event != PlaybackEvent::Progress {
            self.ctx.emit(CoreEvent::LibraryChanged);
        }
        Ok(())
    }

    /// Where to resume this video, 0 if unknown (no network).
    pub fn resume_position(&self, meta_id: &str, video_id: &str) -> i64 {
        let model = self.core.model();
        match model.library.items.get(meta_id) {
            Some(item) if item.state.video_id.as_deref() == Some(video_id) => {
                let (offset, duration) = (item.state.time_offset, item.state.duration);
                // 1 ms is stremio-core's "next episode, not started" marker.
                if offset <= 1 || (duration > 0 && offset as f64 >= duration as f64 * 0.97) {
                    0
                } else {
                    offset as i64
                }
            }
            _ => 0,
        }
    }

    /// Emits LibraryChanged.
    pub async fn mark_watched(&self, meta_id: String, video_id: String, watched: bool) -> CoreResult<()> {
        let uid = self.uid();
        let existing = self.library_item(&meta_id);
        let meta = match &existing {
            Some(item) => self.meta_item(&item.r#type, &meta_id).await.ok(),
            None => self.metas.any(&meta_id).map(|kept| kept.meta),
        };
        let mut item = match (existing, &meta) {
            (Some(item), _) => item,
            (None, Some(meta)) => CoreLibraryItem::from((&meta.preview, PhantomData::<AppEnv>)),
            (None, None) => return Err(CoreError::not_found("Open the title's page first")),
        };
        let video = meta.as_ref().and_then(|m| m.videos.iter().find(|v| v.id == video_id).map(|v| (m, v)));
        match video {
            Some((meta, video)) if meta.videos.len() > 1 || video_id != meta_id => {
                let bitfield = item.state.watched_bitfield(&meta.videos);
                item.mark_video_as_watched::<AppEnv>(&bitfield, video, watched);
                if watched {
                    item.state.times_watched = item.state.times_watched.max(1);
                } else if meta.videos.len() == 1 || map::default_video_id(meta).as_deref() == Some(video_id.as_str()) {
                    // The title's only video (a movie whose video has an id of its own), or
                    // the one it plays by default (a movie that lists extras next to it):
                    // the title is not watched either (`MetaDetail.watched`).
                    item.state.times_watched = 0;
                    item.state.flagged_watched = 0;
                }
                if item.state.video_id.as_deref() == Some(video_id.as_str()) {
                    // The episode in progress was settled by hand: nothing to resume in it.
                    item.state.time_offset = 0;
                }
            }
            _ if video_id == meta_id || meta.as_ref().is_some_and(|m| m.videos.is_empty()) => {
                item.mark_as_watched::<AppEnv>(watched);
                item.state.flagged_watched = if watched { 1 } else { 0 };
            }
            _ => return Err(CoreError::not_found("This episode is not in the title's list")),
        }
        self.save_library_item(&uid, item)?;
        self.ctx.emit(CoreEvent::LibraryChanged);
        Ok(())
    }
}
