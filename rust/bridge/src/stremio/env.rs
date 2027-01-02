//! stremio-core's `Env` for this app: fetch = the bridge's reqwest client (rustls), storage =
//! one file per key under `<data_dir>/stremio/`, executor = the bridge's tokio runtime.
//!
//! The storage files hold the Stremio auth key and the addons' URLs (a configured addon's
//! URL can contain a key), so they are written encrypted with `Ctx::seal` and never in
//! plain text (docs/CONTRACT.md 3.1): see `read_value` / `write_value`.
//!
//! `Env` is a trait of associated functions (no `self`), so its state is process-global: set
//! once by `init`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, Instant};

use chrono::{DateTime, Utc};
use futures::future::{self, BoxFuture, WeakShared};
use futures::{Future, FutureExt};
use http::{Method, Request};
use serde::{Deserialize, Serialize};
use stremio_core::constants::API_URL;
use stremio_core::models::ctx::Ctx as CoreCtx;
use stremio_core::models::streaming_server::StreamingServer;
use stremio_core::runtime::{ConditionalSend, Env, EnvError, EnvFuture, EnvFutureExt, TryEnvFuture};
use stremio_core::types::remote_config::ClientInfo;
use tokio::sync::mpsc::UnboundedSender;

use crate::ctx::{is_sealed, runtime, Ctx};
use crate::iptv::{self, Iptv, Refusal};

/// How the reason of a failed request begins when the server answered with an error status.
pub(super) const STATUS_REASON: &str = "Unexpected HTTP status code ";
/// The reason when no connection came about: no such server (any more), or it is off.
pub(super) const CONNECT_REASON: &str = "cannot connect to the server";

/// One request to the Stremio API or to an addon.
const FETCH_TIMEOUT: Duration = Duration::from_secs(30);
/// Of `page`: somebody waits for more than this one.
const PAGE_TIMEOUT: Duration = Duration::from_secs(10);
/// What addons answer is kept as long as they allow (`Cache-Control: max-age`), at most this long: what is opened
/// again is there at once. The links of streams can end soon.
const STREAMS_KEPT: Duration = Duration::from_secs(3 * 60);
const TITLES_KEPT: Duration = Duration::from_secs(3600);
const KEPT_BYTES: usize = 16 * 1024 * 1024;
/// The largest answer that is read from an addon. Many are asked at once, and none is trusted.
const ADDON_MAX_BYTES: usize = 16 * 1024 * 1024;
/// And from the Stremio API: a whole library comes in one piece (a big one stays far below).
const API_MAX_BYTES: usize = 64 * 1024 * 1024;

/// Answers of addons: address, until when, the answer. The oldest first. (An address can hold a key: in memory only.)
static KEPT: Mutex<Vec<(String, Instant, Arc<[u8]>)>> = Mutex::new(Vec::new());

/// The requests that run, by address: who asks the same meanwhile gets the same answer. One nobody waits for any more ends.
static RUNNING: Mutex<Vec<(String, WeakShared<BoxFuture<'static, Result<Reply, EnvError>>>)>> = Mutex::new(Vec::new());

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(|e| e.into_inner())
}

fn kept() -> MutexGuard<'static, Vec<(String, Instant, Arc<[u8]>)>> {
    let mut kept = lock(&KEPT);
    kept.retain(|(_, until, _)| *until > Instant::now());
    kept
}

/// The addons are asked again for everything.
pub(crate) fn forget_answers() {
    lock(&RUNNING).clear();
    kept().clear();
}

/// How long an answer may be kept at most: `/stream/<type>/<id>.json`, `/meta/<type>/<id>.json`,
/// `/catalog/<type>/<id>.json`, `/catalog/<type>/<id>/<extra>.json`. None: it never is.
fn kept_for(url: &str) -> Option<Duration> {
    let mut parts = url.rsplit('/');
    if parts.next()? == "manifest.json" {
        return None;
    }
    match (parts.nth(1)?, parts.next()) {
        ("stream", _) => Some(STREAMS_KEPT),
        ("meta" | "catalog", _) | (_, Some("catalog")) => Some(TITLES_KEPT),
        _ => None,
    }
}

fn max_age(headers: &http::HeaderMap) -> Option<Duration> {
    let rules = headers.get(http::header::CACHE_CONTROL)?.to_str().ok()?.to_ascii_lowercase();
    if rules.contains("no-store") || rules.contains("no-cache") {
        return None;
    }
    let secs = rules.split(',').find_map(|rule| rule.trim().strip_prefix("max-age="))?;
    Some(Duration::from_secs(secs.parse().ok()?)).filter(|age| !age.is_zero())
}

pub(super) fn keep(url: String, age: Duration, answer: Arc<[u8]>) {
    let mut kept = kept();
    kept.retain(|(of, ..)| *of != url);
    kept.push((url, Instant::now() + age, answer));
    while kept.iter().map(|(.., answer)| answer.len()).sum::<usize>() > KEPT_BYTES {
        kept.remove(0);
    }
}

/// What a server answered.
#[derive(Clone)]
struct Reply {
    status: http::StatusCode,
    from_api: bool,
    age: Option<Duration>,
    bytes: Arc<[u8]>,
}

async fn ask(request: reqwest::RequestBuilder) -> Result<Reply, EnvError> {
    let resp = request.send().await.map_err(|e| EnvError::Fetch(net_reason(e)))?;
    let (status, from_api, age) = (resp.status(), is_api(resp.url()), max_age(resp.headers()));
    let bytes = read_capped(resp).await?;
    if !from_api {
        super::guard::check(&bytes).map_err(|e| match status.is_success() {
            true => EnvError::Serde(json_fault(e)),
            false => EnvError::Fetch(format!("{STATUS_REASON}{}", status.as_u16())),
        })?;
    }
    Ok(Reply { status, from_api, age, bytes: bytes.into() })
}

/// The answer to this address, of the request that runs already if there is one.
async fn ask_once(url: &str, request: reqwest::RequestBuilder) -> Result<Reply, EnvError> {
    let reply = {
        let mut running = lock(&RUNNING);
        running.retain(|(_, reply)| reply.upgrade().is_some());
        match running.iter().find(|(of, _)| of == url).and_then(|(_, reply)| reply.upgrade()) {
            Some(reply) => reply,
            None => {
                let reply = ask(request).boxed().shared();
                running.extend(reply.downgrade().map(|reply| (url.to_owned(), reply)));
                reply
            }
        }
    };
    reply.await
}

#[cfg(not(test))]
fn is_api(url: &url::Url) -> bool {
    url.host_str() == API_URL.host_str()
}

/// Tests: the server on this computer that stands in for Stremio's. Once it is set, nothing outside
/// this computer is asked.
#[cfg(test)]
pub(super) static PRETEND: OnceLock<url::Url> = OnceLock::new();

#[cfg(test)]
fn is_api(url: &url::Url) -> bool {
    let api = PRETEND.get().unwrap_or(&API_URL);
    (url.host_str(), url.port()) == (api.host_str(), api.port())
}

#[cfg(test)]
fn pretend(url: String) -> String {
    let Some(server) = PRETEND.get() else { return url };
    match url.strip_prefix(API_URL.as_str()) {
        Some(path) => format!("{server}{path}"),
        None if url.starts_with("http://127.0.0.1:") => url,
        None => "http://127.0.0.1:1/".to_owned(),
    }
}

/// What an addon answered, with every subtitle file in it.
fn from_addon<OUT: for<'de> Deserialize<'de>>(bytes: &[u8]) -> Result<OUT, EnvError> {
    match super::guard::with_whole_subtitles(bytes) {
        Some(answer) => serde_json::from_value(answer),
        None => serde_json::from_slice(bytes),
    }
    .map_err(|e| EnvError::Serde(json_fault(e)))
}

/// What is wrong with JSON, without what is in it: serde's own text names values, which can be a
/// key or an address with one, and this text gets into the log.
fn json_fault(e: serde_json::Error) -> String {
    format!("not as expected ({:?}, line {}, column {})", e.classify(), e.line(), e.column())
}

/// The body, read in pieces and given up when it is too large.
async fn read_capped(mut resp: reqwest::Response) -> Result<Vec<u8>, EnvError> {
    let most = if is_api(resp.url()) { API_MAX_BYTES } else { ADDON_MAX_BYTES };
    let too_large = || EnvError::Fetch("the answer is too large".to_owned());
    if resp.content_length().is_some_and(|l| l > most as u64) {
        return Err(too_large());
    }
    let mut bytes = Vec::new();
    while let Some(piece) = resp.chunk().await.map_err(|e| EnvError::Fetch(net_reason(e)))? {
        if bytes.len() + piece.len() > most {
            return Err(too_large());
        }
        bytes.extend_from_slice(&piece);
    }
    Ok(bytes)
}

/// Values that could not be written (there is no storage key): kept for this run, by file.
/// `None` is a value that was removed in this run while its file had to stay (see `write_value`).
type Memory = Mutex<HashMap<PathBuf, Option<Vec<u8>>>>;

struct EnvState {
    ctx: Arc<Ctx>,
    dir: PathBuf,
    memory: Memory,
    /// `exec_sequential`: one queue, one worker, so storage writes keep their order.
    sequential: UnboundedSender<BoxFuture<'static, ()>>,
    /// The addon whose server is the app itself.
    iptv: Arc<Iptv>,
}

static STATE: OnceLock<EnvState> = OnceLock::new();

fn state() -> Result<&'static EnvState, EnvError> {
    STATE.get().ok_or(EnvError::StorageUnavailable)
}

/// Sets the process-global state. The first call wins (one `Bridge` per process). Plain files of
/// an older version are encrypted here, before anything reads them. Reads files: not for a
/// runtime thread.
pub fn init(ctx: &Arc<Ctx>) -> std::io::Result<()> {
    let dir = ctx.data_dir.join("stremio");
    std::fs::create_dir_all(&dir)?;
    STATE.get_or_init(|| {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<BoxFuture<'static, ()>>();
        runtime().spawn(async move {
            while let Some(fut) = rx.recv().await {
                fut.await;
            }
        });
        let memory = Memory::default();
        seal_plain_files(ctx, &memory, &dir);
        EnvState { iptv: Iptv::new(ctx), ctx: ctx.clone(), dir, memory, sequential: tx }
    });
    Ok(())
}

/// Every stored file that is still plain text (written by an older version) is read and written
/// back encrypted; with no storage key it is read into `memory` and the file stays as it is (the
/// next start that has the key encrypts it). Left-over temporary files go (a kill in the middle
/// of a write).
fn seal_plain_files(ctx: &Ctx, memory: &Memory, dir: &Path) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().to_lowercase();
        if name.ends_with(".tmp") {
            let _ = std::fs::remove_file(&path);
        } else if name.ends_with(".json") && !starts_sealed(&path) {
            if let Err(e) = read_value(ctx, memory, &path) {
                log::warn!("stremio storage: a stored file cannot be read: {}", e.kind());
            }
        }
    }
}

/// Whether the file is encrypted already, by its first bytes (the library can be megabytes).
fn starts_sealed(path: &Path) -> bool {
    use std::io::Read;
    let mut start = [0u8; 16];
    std::fs::File::open(path).and_then(|mut f| f.read(&mut start)).is_ok_and(|n| is_sealed(&start[..n]))
}

/// The stored JSON of one key. None: nothing stored, or it does not open with this key (another
/// key after a lost Keystore key, a damaged file): that counts as absent, never as an error.
fn read_value(ctx: &Ctx, memory: &Memory, path: &Path) -> std::io::Result<Option<Vec<u8>>> {
    if let Some(value) = lock(memory).get(path) {
        return Ok(value.clone());
    }
    let bytes = match std::fs::read(path) {
        Ok(bytes) => bytes,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(e),
    };
    if is_sealed(&bytes) {
        return Ok(ctx.open(&bytes));
    }
    // A plain file of an older version: read once, then it is plain no more. If the encrypted
    // copy cannot be written now (a full disk), the plain file STAYS: it is the only copy of the
    // login and the library, and the next read tries again.
    if let Err(e) = write_value(ctx, memory, path, Some(bytes.clone())) {
        log::warn!("stremio storage: a plain file could not be encrypted: {}", e.kind());
    }
    Ok(Some(bytes))
}

/// Stores the JSON of one key encrypted (whole file or nothing: a kill in the middle must not
/// leave half a profile); None removes it.
///
/// With no storage key the disk is not touched at all: the value (or its removal) lives in
/// `memory` until the process ends. "No key" can be "no key for the moment" (the Keystore did
/// not answer at this start), and the file that is there may hold the login and the library,
/// encrypted with the key that the next start has again. So it is never deleted and never
/// written over here; what this run changed is lost at its end and the stored state comes back.
/// That also goes for a plain file of an older version: it was on disk before this run, and the
/// next start that has the key encrypts it.
fn write_value(ctx: &Ctx, memory: &Memory, path: &Path, json: Option<Vec<u8>>) -> std::io::Result<()> {
    if ctx.storage_key().is_none() {
        lock(memory).insert(path.to_owned(), json);
        return Ok(());
    }
    let Some(json) = json else {
        lock(memory).remove(path);
        return match std::fs::remove_file(path) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e),
            _ => Ok(()),
        };
    };
    // The key is there, so this is None only if the cipher fails: nothing is written then, and
    // the file that was there before stays as it was.
    let Some(sealed) = ctx.seal(&json) else {
        lock(memory).insert(path.to_owned(), Some(json));
        return Ok(());
    };
    let tmp = path.with_extension("json.tmp");
    // A write that fails (a full disk) leaves no temporary file behind, and the file that was
    // there before stays as it was.
    if let Err(e) = std::fs::write(&tmp, &sealed).and_then(|()| fastdl::platform::rename(&tmp, path)) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    lock(memory).remove(path);
    Ok(())
}

/// The app knows there is no network: an answer now, not after the connect timeout.
fn offline() -> EnvError {
    EnvError::Fetch("there is no network connection".to_owned())
}

/// A short reason with no URL in it: addon URLs can carry API keys in their path.
pub fn net_reason(e: reqwest::Error) -> String {
    let e = e.without_url();
    if e.is_timeout() {
        "the request timed out".to_owned()
    } else if e.is_connect() {
        CONNECT_REASON.to_owned()
    } else if e.is_body() || e.is_decode() {
        "the answer could not be read".to_owned()
    } else {
        "the request failed".to_owned()
    }
}

fn key_file(dir: &std::path::Path, key: &str) -> PathBuf {
    let safe: String = key.chars().map(|c| if c.is_ascii_alphanumeric() || c == '_' || c == '-' { c } else { '_' }).collect();
    dir.join(format!("{safe}.json"))
}

pub(super) fn iptv() -> Result<Arc<Iptv>, EnvError> {
    state().map(|state| state.iptv.clone())
}

/// The answer of this address, for the app's own addon: what other addons say of a title. In words why there is none.
pub(crate) async fn page(url: String) -> Result<Arc<[u8]>, String> {
    let known = kept().iter().find(|(of, ..)| *of == url).map(|(.., answer)| answer.clone());
    if let Some(answer) = known {
        return Ok(answer);
    }
    let reason = |e: EnvError| super::env_reason(&e);
    #[cfg(test)]
    let request = state().map_err(reason)?.ctx.http.get(pretend(url.clone())).timeout(PAGE_TIMEOUT);
    #[cfg(not(test))]
    let request = state().map_err(reason)?.ctx.http.get(url.as_str()).timeout(PAGE_TIMEOUT);
    let Reply { status, age, bytes, .. } = ask_once(&url, request).await.map_err(reason)?;
    if !status.is_success() {
        return Err(format!("the title is not known ({})", status.as_u16()));
    }
    keep(url, age.unwrap_or(TITLES_KEPT).min(TITLES_KEPT), bytes.clone());
    Ok(bytes)
}

/// What the OpenTV add-on (free live TV, bundled in the app) answers, as a server would.
async fn ask_opentv(parts: Vec<String>) -> Result<Vec<u8>, EnvError> {
    let answer = crate::opentv::answer(&parts).await.map_err(|refusal| match refusal {
        Refusal::NotThere => EnvError::Fetch(format!("{STATUS_REASON}404")),
        Refusal::Because(reason) => EnvError::Fetch(reason),
    })?;
    let bytes = serde_json::to_vec(&answer).map_err(|e| EnvError::Serde(json_fault(e)))?;
    super::guard::check(&bytes).map_err(|e| EnvError::Serde(json_fault(e)))?;
    Ok(bytes)
}

/// What the One Pace add-on (the fan edit, bundled in the app) answers, as a server would.
async fn ask_onepace(parts: Vec<String>) -> Result<Vec<u8>, EnvError> {
    let answer = crate::onepace::answer(&parts).await.map_err(|refusal| match refusal {
        Refusal::NotThere => EnvError::Fetch(format!("{STATUS_REASON}404")),
        Refusal::Because(reason) => EnvError::Fetch(reason),
    })?;
    let bytes = serde_json::to_vec(&answer).map_err(|e| EnvError::Serde(json_fault(e)))?;
    super::guard::check(&bytes).map_err(|e| EnvError::Serde(json_fault(e)))?;
    Ok(bytes)
}

/// What the app's own addon answers, as a server would.
async fn ask_iptv(login: iptv::Login, parts: Vec<String>) -> Result<Vec<u8>, EnvError> {
    let answer = iptv()?.answer(&login, &parts).await.map_err(|refusal| match refusal {
        Refusal::NotThere => EnvError::Fetch(format!("{STATUS_REASON}404")),
        Refusal::Because(reason) => EnvError::Fetch(reason),
    })?;
    let bytes = serde_json::to_vec(&answer).map_err(|e| EnvError::Serde(json_fault(e)))?;
    super::guard::check(&bytes).map_err(|e| EnvError::Serde(json_fault(e)))?;
    Ok(bytes)
}

pub enum AppEnv {}

impl Env for AppEnv {
    fn fetch<IN: Serialize + ConditionalSend + 'static, OUT: for<'de> Deserialize<'de> + ConditionalSend + 'static>(
        request: Request<IN>,
    ) -> TryEnvFuture<OUT> {
        let (parts, body) = request.into_parts();
        let url = parts.uri.to_string();
        if crate::opentv::is_ours(&url) {
            return async move {
                match crate::opentv::request(&url) {
                    Some(asked) => from_addon(&ask_opentv(asked).await?),
                    None => Err(EnvError::Fetch(format!("{STATUS_REASON}404"))),
                }
            }
            .boxed_env();
        }
        if crate::onepace::is_ours(&url) {
            return async move {
                match crate::onepace::request(&url) {
                    Some(asked) => from_addon(&ask_onepace(asked).await?),
                    None => Err(EnvError::Fetch(format!("{STATUS_REASON}404"))),
                }
            }
            .boxed_env();
        }
        if iptv::is_ours(&url) {
            let online = state().is_ok_and(|state| state.ctx.is_online());
            return async move {
                match iptv::request(&url) {
                    Some(_) if !online => Err(offline()),
                    Some((login, asked)) => from_addon(&ask_iptv(login, asked).await?),
                    None if url == iptv::unconfigured().as_str() => from_addon(iptv::first_manifest().to_string().as_bytes()),
                    None => Err(EnvError::Fetch(format!("{STATUS_REASON}404"))),
                }
            }
            .boxed_env();
        }
        #[cfg(test)]
        let url = pretend(url);
        let body = if parts.method == Method::GET {
            None
        } else {
            match serde_json::to_string(&body) {
                Ok(body) if body != "null" => Some(body),
                _ => None,
            }
        };
        async move {
            let st = state()?;
            if !st.ctx.is_online() {
                return Err(offline());
            }
            let keeps = kept_for(&url).filter(|_| parts.method == Method::GET);
            if keeps.is_some() {
                let known = kept().iter().find(|(of, ..)| *of == url).map(|(.., answer)| answer.clone());
                if let Some(answer) = known {
                    return from_addon(&answer);
                }
            }
            let mut req = st.ctx.http.request(parts.method, url.as_str()).headers(parts.headers).timeout(FETCH_TIMEOUT);
            if let Some(body) = body {
                req = req.header(http::header::CONTENT_TYPE, "application/json").body(body);
            }
            let Reply { status, from_api, age, bytes } = if keeps.is_some() { ask_once(&url, req).await? } else { ask(req).await? };
            if !status.is_success() {
                // The API answers some errors with a JSON body and an error status.
                return serde_json::from_slice::<OUT>(&bytes)
                    .map_err(|_| EnvError::Fetch(format!("{STATUS_REASON}{}", status.as_u16())));
            }
            if from_api {
                return serde_json::from_slice(&bytes).map_err(|e| EnvError::Serde(json_fault(e)));
            }
            let answer = from_addon(&bytes)?;
            if let (Some(most), Some(age)) = (keeps, age) {
                keep(url, age.min(most), bytes);
            }
            Ok(answer)
        }
        .boxed_env()
    }

    fn fetch_text(request: Request<()>) -> TryEnvFuture<String> {
        let (parts, _) = request.into_parts();
        let url = parts.uri.to_string();
        #[cfg(test)]
        let url = pretend(url);
        async move {
            let st = state()?;
            if !st.ctx.is_online() {
                return Err(offline());
            }
            let resp = st
                .ctx
                .http
                .request(parts.method, url.as_str())
                .headers(parts.headers)
                .timeout(FETCH_TIMEOUT)
                .send()
                .await
                .map_err(|e| EnvError::Fetch(net_reason(e)))?;
            let status = resp.status();
            if !status.is_success() {
                return Err(EnvError::Fetch(format!("{STATUS_REASON}{}", status.as_u16())));
            }
            Ok(String::from_utf8_lossy(&read_capped(resp).await?).into_owned())
        }
        .boxed_env()
    }

    fn get_storage<T: for<'de> Deserialize<'de> + ConditionalSend + 'static>(key: &str) -> TryEnvFuture<Option<T>> {
        let key = key.to_owned();
        async move {
            let st = state()?;
            let path = key_file(&st.dir, &key);
            let bytes = tokio::task::spawn_blocking(move || read_value(&st.ctx, &st.memory, &path))
                .await
                .map_err(|e| EnvError::StorageReadError(e.to_string()))?
                .map_err(|e| EnvError::StorageReadError(e.kind().to_string()))?;
            match bytes {
                // `null` (or an empty file) reads as "nothing stored".
                Some(bytes) => serde_json::from_slice::<Option<T>>(&bytes).map_err(|e| EnvError::StorageReadError(json_fault(e))),
                None => Ok(None),
            }
        }
        .boxed_env()
    }

    fn set_storage<T: Serialize>(key: &str, value: Option<&T>) -> TryEnvFuture<()> {
        // `T` is not 'static: serialize now, write later.
        let key = key.to_owned();
        let json = match value {
            Some(value) => match serde_json::to_vec(value) {
                Ok(json) => Some(json),
                Err(e) => return future::err(EnvError::Serde(json_fault(e))).boxed_env(),
            },
            None => None,
        };
        async move {
            let st = state()?;
            let path = key_file(&st.dir, &key);
            tokio::task::spawn_blocking(move || write_value(&st.ctx, &st.memory, &path, json))
                .await
                .map_err(|e| EnvError::StorageWriteError(e.to_string()))?
                .map_err(|e| EnvError::StorageWriteError(e.kind().to_string()))
        }
        .boxed_env()
    }

    fn exec_concurrent<F: Future<Output = ()> + ConditionalSend + 'static>(future: F) {
        runtime().spawn(future);
    }

    fn exec_sequential<F: Future<Output = ()> + ConditionalSend + 'static>(future: F) {
        match STATE.get() {
            Some(st) => {
                if let Err(e) = st.sequential.send(future.boxed()) {
                    runtime().spawn(e.0);
                }
            }
            None => {
                runtime().spawn(future);
            }
        }
    }

    fn now() -> DateTime<Utc> {
        Utc::now()
    }

    fn flush_analytics() -> EnvFuture<'static, ()> {
        future::ready(()).boxed_env()
    }

    fn client_info() -> ClientInfo {
        ClientInfo {
            platform: "android".to_owned(),
            os: Some("android".to_owned()),
            app_version: STATE.get().map(|st| st.ctx.config.app_version.clone()),
            shell_version: None,
            installation_id: None,
            notification_templates: Vec::new(),
        }
    }

    fn analytics_context(_ctx: &CoreCtx, _streaming_server: &StreamingServer, _path: &str) -> serde_json::Value {
        serde_json::Value::Null
    }

    #[cfg(debug_assertions)]
    fn log(message: String) {
        // stremio-core's debug lines can hold request data: keep them at trace.
        log::trace!("{message}");
    }
}

#[cfg(test)]
mod unit {
    use super::*;
    use crate::offline::tests::test_ctx_with;

    const PROFILE: &[u8] = br#"{"auth":{"key":"not-a-real-auth-key"},"addons":[]}"#;

    fn holds(bytes: &[u8], needle: &[u8]) -> bool {
        bytes.windows(needle.len()).any(|w| w == needle)
    }

    #[test]
    fn storage_is_sealed_and_plain_files_are_migrated() {
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _events) = test_ctx_with(tmp.path(), true, Some(vec![7u8; 32]));
        let dir = tmp.path().join("stremio");
        std::fs::create_dir_all(&dir).unwrap();
        let memory = Memory::default();
        let path = key_file(&dir, "profile");

        // Written encrypted, read back as it was.
        assert_eq!(read_value(&ctx, &memory, &path).unwrap(), None);
        write_value(&ctx, &memory, &path, Some(PROFILE.to_vec())).unwrap();
        let on_disk = std::fs::read(&path).unwrap();
        assert!(is_sealed(&on_disk) && !holds(&on_disk, b"not-a-real-auth-key"));
        assert_eq!(read_value(&ctx, &memory, &path).unwrap().as_deref(), Some(PROFILE));
        assert!(!path.with_extension("json.tmp").exists());

        // A plain file of an older version: read, and encrypted at the same time.
        let old = key_file(&dir, "library_recent");
        std::fs::write(&old, PROFILE).unwrap();
        std::fs::write(dir.join("left.json.tmp"), b"half").unwrap();
        seal_plain_files(&ctx, &memory, &dir);
        assert!(is_sealed(&std::fs::read(&old).unwrap()));
        assert!(!dir.join("left.json.tmp").exists());
        assert_eq!(read_value(&ctx, &memory, &old).unwrap().as_deref(), Some(PROFILE));

        // Another key (the Keystore key was lost) or a damaged file: nothing stored, no error.
        let (other, _events) = test_ctx_with(tmp.path(), true, Some(vec![9u8; 32]));
        assert_eq!(read_value(&other, &Memory::default(), &path).unwrap(), None);
        std::fs::write(&old, b"SDL1 damaged").unwrap();
        assert_eq!(read_value(&ctx, &memory, &old).unwrap(), None);

        // Removed.
        write_value(&ctx, &memory, &path, None).unwrap();
        assert!(!path.exists());
        assert_eq!(read_value(&ctx, &memory, &path).unwrap(), None);
    }

    /// The plain file of an older version is the only copy until its encrypted one is on disk.
    #[test]
    fn a_failed_write_keeps_the_plain_file() {
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _events) = test_ctx_with(tmp.path(), true, Some(vec![7u8; 32]));
        let dir = tmp.path().join("stremio");
        std::fs::create_dir_all(&dir).unwrap();
        let memory = Memory::default();
        let path = key_file(&dir, "profile");
        std::fs::write(&path, PROFILE).unwrap();

        // The write cannot succeed: a folder is in the way of the temporary file.
        let blocker = path.with_extension("json.tmp");
        std::fs::create_dir_all(blocker.join("in the way")).unwrap();
        assert_eq!(read_value(&ctx, &memory, &path).unwrap().as_deref(), Some(PROFILE));
        assert_eq!(std::fs::read(&path).unwrap(), PROFILE);
        assert!(write_value(&ctx, &memory, &path, Some(b"{}".to_vec())).is_err());
        assert_eq!(std::fs::read(&path).unwrap(), PROFILE);

        // The rename fails (the target is a folder): the temporary file is removed.
        let taken = key_file(&dir, "library");
        std::fs::create_dir_all(taken.join("in the way")).unwrap();
        assert!(write_value(&ctx, &memory, &taken, Some(PROFILE.to_vec())).is_err());
        assert!(!taken.with_extension("json.tmp").exists());

        // The write works again: the file is encrypted at the next read.
        std::fs::remove_dir_all(&blocker).unwrap();
        assert_eq!(read_value(&ctx, &memory, &path).unwrap().as_deref(), Some(PROFILE));
        assert!(is_sealed(&std::fs::read(&path).unwrap()));
        assert!(!blocker.exists());
    }

    #[test]
    fn without_a_storage_key_nothing_is_written() {
        let tmp = tempfile::tempdir().unwrap();
        let (ctx, _events) = test_ctx_with(tmp.path(), true, None);
        let dir = tmp.path().join("stremio");
        std::fs::create_dir_all(&dir).unwrap();
        let memory = Memory::default();
        let path = key_file(&dir, "profile");

        // A new value lives in memory only, and so does its removal.
        write_value(&ctx, &memory, &path, Some(b"{}".to_vec())).unwrap();
        assert!(!path.exists());
        assert_eq!(read_value(&ctx, &memory, &path).unwrap().as_deref(), Some(&b"{}"[..]));
        write_value(&ctx, &memory, &path, None).unwrap();
        assert!(!path.exists());
        assert_eq!(read_value(&ctx, &memory, &path).unwrap(), None);

        // A plain file of an older version is read, and stays: it is the only copy of the login.
        let old = key_file(&dir, "library");
        std::fs::write(&old, PROFILE).unwrap();
        std::fs::write(dir.join("left.json.tmp"), b"half").unwrap();
        seal_plain_files(&ctx, &memory, &dir);
        assert!(!dir.join("left.json.tmp").exists());
        assert_eq!(std::fs::read(&old).unwrap(), PROFILE);
        assert_eq!(read_value(&ctx, &memory, &old).unwrap().as_deref(), Some(PROFILE));
        write_value(&ctx, &memory, &old, Some(b"{}".to_vec())).unwrap();
        assert_eq!(read_value(&ctx, &memory, &old).unwrap().as_deref(), Some(&b"{}"[..]));
        assert_eq!(std::fs::read(&old).unwrap(), PROFILE);

        // The next start has the key: the file is encrypted then.
        let (keyed, _events) = test_ctx_with(tmp.path(), true, Some(vec![7u8; 32]));
        let memory = Memory::default();
        seal_plain_files(&keyed, &memory, &dir);
        assert!(is_sealed(&std::fs::read(&old).unwrap()));
        assert_eq!(read_value(&keyed, &memory, &old).unwrap().as_deref(), Some(PROFILE));
    }

    /// The Keystore did not answer at one start, so that run has no key. What the run before it
    /// stored must still be there, unchanged, for the run after it.
    #[test]
    fn a_run_without_the_key_keeps_the_encrypted_files() {
        let tmp = tempfile::tempdir().unwrap();
        let (keyed, _events) = test_ctx_with(tmp.path(), true, Some(vec![7u8; 32]));
        let dir = tmp.path().join("stremio");
        std::fs::create_dir_all(&dir).unwrap();
        let profile = key_file(&dir, "profile");
        let library = key_file(&dir, "library");
        write_value(&keyed, &Memory::default(), &profile, Some(PROFILE.to_vec())).unwrap();
        write_value(&keyed, &Memory::default(), &library, Some(b"[1]".to_vec())).unwrap();
        let (profile_on_disk, library_on_disk) = (std::fs::read(&profile).unwrap(), std::fs::read(&library).unwrap());

        // The run with no key: the files do not open (it looks signed out) ...
        let (keyless, _events) = test_ctx_with(tmp.path(), true, None);
        let memory = Memory::default();
        seal_plain_files(&keyless, &memory, &dir);
        assert_eq!(read_value(&keyless, &memory, &profile).unwrap(), None);
        // ... the core writes its empty profile, the user signs in again, something is removed:
        write_value(&keyless, &memory, &profile, Some(b"{}".to_vec())).unwrap();
        write_value(&keyless, &memory, &profile, Some(br#"{"auth":"another"}"#.to_vec())).unwrap();
        write_value(&keyless, &memory, &library, None).unwrap();
        // that run sees its own values,
        assert_eq!(read_value(&keyless, &memory, &profile).unwrap().as_deref(), Some(&br#"{"auth":"another"}"#[..]));
        assert_eq!(read_value(&keyless, &memory, &library).unwrap(), None);
        // and the disk is byte for byte what it was, with nothing new next to it.
        assert_eq!(std::fs::read(&profile).unwrap(), profile_on_disk);
        assert_eq!(std::fs::read(&library).unwrap(), library_on_disk);
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 2);

        // The next run has the key again: the login and the library are back.
        let memory = Memory::default();
        seal_plain_files(&keyed, &memory, &dir);
        assert_eq!(read_value(&keyed, &memory, &profile).unwrap().as_deref(), Some(PROFILE));
        assert_eq!(read_value(&keyed, &memory, &library).unwrap().as_deref(), Some(&b"[1]"[..]));
    }
}
