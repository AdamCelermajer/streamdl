//! The download engine: one attempt at one link.
//!
//!  0. Plugin: a link that a plugin knows (see `plugins`: magnet links) is resolved first, before every
//!     attempt: into the download to fetch instead (with its headers, name, size, connection
//!     limit and decryption), into links that replace it in the list (a folder), or an error.
//!  1. Probe: ask for the first 4 MiB (`Range: bytes=0-4194303`). A 206 answer tells the size
//!     and that the server supports byte ranges; a 200 answer means one plain stream.
//!  2. Pick the file name and open `<name>.part` (or find the file already complete).
//!  3. Small files (the probe answer holds all of it), servers without byte ranges and unknown
//!     sizes: one stream. Otherwise several connections download pieces of the file with
//!     bounded range requests, so each connection is reused from one request to the next. A
//!     connection with nothing left takes over the second half of the biggest part nobody has
//!     asked for yet, or at the very end half of a slow request. How many connections a file
//!     uses follows `FileProgress::target_conns` (set by the tuner), within what the server
//!     accepts (see `hosts`). Progress is saved to `<name>.part.meta` every few seconds so an
//!     interrupted download continues where it stopped.
//!  4. Flush to disk, check the size, rename `<name>.part` to `<name>`.

use std::collections::HashSet;
use std::fs::{File, OpenOptions};
use std::io;
#[cfg(unix)]
use std::os::unix::fs::FileExt;
#[cfg(windows)]
use std::os::windows::fs::{FileExt, OpenOptionsExt};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::Relaxed, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use reqwest::header::{self, HeaderMap, HeaderValue};
use reqwest::{Response, StatusCode, Url};
use serde::{Deserialize, Serialize};
use tokio::sync::{watch, Notify};
use tokio::task::JoinSet;

mod hls;

use crate::hosts::{HostPermit, Hosts};
use crate::naming;
use crate::platform;
use crate::plugins::{self, Decrypt, Direct, PageCheck, PluginCtx, PluginError, Resolved, Verify};
use crate::progress::{fmt_bytes, FileProgress, Logger, Phase, Stats};

/// Pieces of a file are never split below this size.
pub const MIN_SPLIT: u64 = 1024 * 1024;
/// Most connections one file uses.
pub const MAX_CONNS_PER_FILE: usize = 32;
/// The first request asks for this much: small files arrive whole, bigger ones tell their size.
const PROBE_CHUNK: u64 = 4 * 1024 * 1024;
/// A new connection's first request, when the speed of the file's connections is not known yet.
const FIRST_CHUNK: u64 = 4 * 1024 * 1024;
const MIN_CHUNK: u64 = 1024 * 1024;
const MAX_CHUNK: u64 = 256 * 1024 * 1024;
/// A plugin's `page_check` gets at most this much of a web page that came instead of the file.
pub(crate) const PAGE_CHECK_BYTES: usize = 64 * 1024;
/// A request asks for about this many seconds of data at the connection's speed, more when the
/// server is slow to answer (100 times its answer delay), so the pauses between requests stay
/// a small part of the time. The requests of a file are not of one size (`STAGGER`): else its
/// connections would all come to their end, and wait for the next answer, at the same moment.
const CHUNK_SECS_MIN: f64 = 20.0;
const CHUNK_SECS_MAX: f64 = 60.0;
const CHUNK_SECS_PER_TTFB: f64 = 100.0;
const STAGGER: [f64; 4] = [1.0, 1.6, 0.7, 1.3];
/// At the very end, a free connection takes over half of a request that would still need more
/// than this many seconds.
const TAIL_STEAL_ETA: f64 = 2.0;
/// ...and never leaves either of the two less than this.
const TAIL_SPLIT: u64 = 128 * 1024;
/// Data is written to disk in blocks of this size.
const BUF_SIZE: usize = 1024 * 1024;
/// A server that is there accepts the connection in a moment.
pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
/// How long a server may take to answer the first request when the file can be had elsewhere.
const ANSWER_SOON: Duration = Duration::from_secs(20);
/// A connection that sends nothing for this long is most likely dead (the phone changed its
/// network, a router forgot it): its request is sent again on a new one. When the whole file is
/// silent, after as long as it has been, up to `QUIET_MAX`: the line may only be interrupted.
const QUIET: Duration = Duration::from_secs(5);
const QUIET_MAX: Duration = Duration::from_secs(20);
/// The same after a change of the network, when nothing has come since.
const QUIET_AFTER_CHANGE: Duration = Duration::from_secs(2);
/// A server has at least this long to answer a request for a part of the file, and `ANSWER_TTFBS`
/// times as long as it usually takes.
const ANSWER_MIN: Duration = Duration::from_secs(10);
const ANSWER_TTFBS: f64 = 10.0;
/// Silence counts as a failure once no connection of the file has received anything for this long.
const QUIET_IS_FAILURE: Duration = Duration::from_secs(180);
/// How long the first answer, or data of a single stream, may take.
const STALL_LONG: Duration = Duration::from_secs(60);
/// The connections of a file are compared this often. One that is far slower than the others
/// (`LAME_SHARE` of the middle one) twice in a row is replaced...
const COMPARE_EVERY: Duration = Duration::from_secs(4);
const LAME_SHARE: f64 = 0.25;
/// ...not more often than this, doubled each time (up to 16 times this).
const REPLACE_EVERY: Duration = Duration::from_secs(20);
/// A connection that was cut after it brought this much is opened again without a pause.
const GOOD_START: u64 = 64 * 1024;
const CHECKPOINT_EVERY: Duration = Duration::from_secs(5);
/// A partial file from this size on is not given up at the first answer without byte ranges.
const LARGE_PARTIAL: u64 = 32 * 1024 * 1024;
/// Consecutive failures one connection tolerates before it gives up (the file as a whole is
/// retried separately by the queue).
const WORKER_RETRIES: u32 = 3;
/// How often a file checks whether it should open more connections.
const SPAWN_CHECK_EVERY: Duration = Duration::from_millis(200);
/// After a connection of a file gave up, wait this long before opening a replacement.
const RESPAWN_AFTER_FAILURE: Duration = Duration::from_secs(10);
/// Asking the original link for a fresh download address at most this often.
const RENEW_MIN_GAP: Duration = Duration::from_secs(10);
/// Redirects followed for one request.
const MAX_REDIRECTS: usize = 10;
/// A plugin that takes longer than this to answer is given up on (the link is retried).
const RESOLVE_TIMEOUT: Duration = Duration::from_secs(120);
pub const USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";
#[cfg(windows)]
const FILE_SHARE_READ: u32 = 0x1;
#[cfg(windows)]
const FILE_SHARE_DELETE: u32 = 0x4;

/// Everything shared by all downloads.
pub struct Ctx {
    pub client: reqwest::Client,
    pub stats: Arc<Stats>,
    pub hosts: Arc<Hosts>,
    pub log: Logger,
    /// Wakes the queue when a download learns how many connections it can use.
    pub wake: Arc<Notify>,
    /// Files (full path, lower case) taken by downloads of this session.
    pub claimed: Mutex<HashSet<String>>,
    /// Like `client`, but never follows redirects: requests that carry a plugin's headers
    /// follow them by hand, so the headers only go to the plugin's server. (None if it could
    /// not be built: such downloads then fail rather than send the headers elsewhere.)
    pub plain: Option<reqwest::Client>,
    pub network: Arc<Network>,
}

/// The way to the internet, as far as the downloads need to know.
#[derive(Default)]
pub struct Network {
    changed_at: Mutex<Option<Instant>>,
    /// Clients made since the last change: those of before keep idle connections that are dead.
    fresh: Mutex<Option<(reqwest::Client, Option<reqwest::Client>)>>,
}

impl Network {
    /// The device uses another network than before.
    pub fn changed(&self) {
        *self.changed_at.lock().unwrap() = Some(Instant::now());
        *self.fresh.lock().unwrap() = build_client().ok().map(|c| (c, build_plain_client().ok()));
    }

    /// Nothing has come since `last`: is that long enough to give the connection up? `limit`: when
    /// the network is the same as then.
    fn is_over(&self, last: Instant, limit: Duration) -> bool {
        let changed = self.changed_at.lock().unwrap().filter(|c| *c > last);
        last.elapsed() >= limit || changed.is_some_and(|c| c.elapsed() >= QUIET_AFTER_CHANGE)
    }
}

impl Ctx {
    fn client(&self) -> reqwest::Client {
        self.network.fresh.lock().unwrap().as_ref().map_or_else(|| self.client.clone(), |(c, _)| c.clone())
    }

    fn plain(&self) -> Option<reqwest::Client> {
        self.network.fresh.lock().unwrap().as_ref().map_or_else(|| self.plain.clone(), |(_, p)| p.clone())
    }

    /// Frees a name taken by a download that was removed before it finished.
    pub fn release_name(&self, dir: &Path, name: &str) {
        self.claimed.lock().unwrap().remove(&claim_key(dir, name));
    }
}

pub fn build_client() -> reqwest::Result<reqwest::Client> {
    client_builder().redirect(reqwest::redirect::Policy::limited(MAX_REDIRECTS)).build()
}

/// Like `build_client`, but redirects are not followed (the caller gets the 3xx answer).
pub fn build_plain_client() -> reqwest::Result<reqwest::Client> {
    client_builder().redirect(reqwest::redirect::Policy::none()).build()
}

fn client_builder() -> reqwest::ClientBuilder {
    let mut headers = HeaderMap::new();
    headers.insert(header::ACCEPT, HeaderValue::from_static("*/*"));
    // Raw bytes only: compression would break byte ranges and sizes.
    headers.insert(header::ACCEPT_ENCODING, HeaderValue::from_static("identity"));
    crate::net::client_builder()
        // One TCP connection per request in flight. (HTTP/2 would squeeze all connections of a
        // file into a single one, which defeats the point of using several.)
        .http1_only()
        .user_agent(USER_AGENT)
        .default_headers(headers)
        .connect_timeout(CONNECT_TIMEOUT)
        .tcp_nodelay(true)
        .tcp_keepalive(Duration::from_secs(30))
        .pool_idle_timeout(Duration::from_secs(60))
}

/// A link in the queue. Survives across attempts.
pub struct Job {
    pub hls: crate::live::HlsLimits,
    pub id: u64,
    pub url: Url,
    pub host: String,
    pub out_dir: PathBuf,
    /// Failed attempts in a row without any progress.
    pub attempts: u32,
    pub not_before: Instant,
    /// File name chosen on the first attempt, kept for later attempts.
    pub name: Option<String>,
    /// The server mishandles byte ranges: use one plain stream.
    pub no_ranges: bool,
    /// The server did not go on with a large partial file: it was asked once more before that is
    /// given up.
    pub asked_again: bool,
    /// Other files of this link in `out_dir` that are not finished yet (the video and audio
    /// parts of a video that are merged at the end): `delete_partial` deletes them too, with
    /// their `.part` and `.part.meta`.
    pub extra_files: Vec<String>,
    /// Extra request headers for a plain link (no plugin), e.g. the ones a stream's source asks
    /// for. They go to the link's own server only, never to where it redirects.
    pub headers: HeaderMap,
}

impl Job {
    pub fn new(id: u64, url: Url, out_dir: PathBuf) -> Job {
        let host = match url.host_str() {
            Some(h) => h.to_ascii_lowercase(),
            None => String::new(),
        };
        Job {
            hls: Default::default(),
            id,
            url,
            host,
            out_dir,
            attempts: 0,
            not_before: Instant::now(),
            name: None,
            no_ranges: false,
            asked_again: false,
            extra_files: Vec::new(),
            headers: HeaderMap::new(),
        }
    }
    pub fn label(&self) -> String {
        match &self.name {
            Some(n) => n.clone(),
            None => self.url.to_string(),
        }
    }
    /// Deletes this link's partial download (`.part` and `.part.meta`), if any.
    pub fn delete_partial(&self) {
        if let Some(name) = &self.name {
            let p = Paths::new(&self.out_dir, name);
            let _ = std::fs::remove_file(&p.part);
            let _ = std::fs::remove_file(&p.meta);
        }
        for name in &self.extra_files {
            let p = Paths::new(&self.out_dir, name);
            let _ = std::fs::remove_file(&p.target);
            let _ = std::fs::remove_file(&p.part);
            let _ = std::fs::remove_file(&p.meta);
        }
    }
}

pub enum Outcome {
    Done { name: String, bytes: u64, took: Duration },
    Skipped { name: String },
    Failed { msg: String },
    Retry { msg: String, progressed: bool, busy: bool, retry_after: Option<Duration> },
    Paused,
    /// The link's plugin turned it into these links (a folder): they replace it in the list.
    Links { links: Vec<String> },
    /// The host asks to wait (a plugin's `Busy`: quota, wait time, too many downloads). Tried
    /// again later; not a failure.
    Wait { msg: String, retry_after: Option<Duration> },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Kind {
    /// Temporary problem: try again.
    Retry,
    /// The server refuses more connections/requests right now (429, 503, refused...).
    Busy,
    /// The server answered a byte-range request with something else.
    NoRanges,
    /// Permanent problem with this link (404, web page instead of a file...).
    Fatal,
    /// Local disk problem.
    Disk,
    Cancelled,
    /// The file has more connections than it should: this one left, its place is given up already.
    Over,
    /// Nothing comes over this connection any more, or far less than over the others: a new one.
    Quiet,
    Lame,
    /// The host asks to wait (plugin `Busy`).
    Wait,
}

#[derive(Clone, Debug)]
struct Fail {
    kind: Kind,
    msg: String,
    retry_after: Option<Duration>,
}

impl Fail {
    fn new(kind: Kind, msg: impl Into<String>) -> Fail {
        Fail { kind, msg: msg.into(), retry_after: None }
    }
    fn retry(msg: impl Into<String>) -> Fail {
        Fail::new(Kind::Retry, msg)
    }
    fn fatal(msg: impl Into<String>) -> Fail {
        Fail::new(Kind::Fatal, msg)
    }
    fn disk(msg: impl Into<String>) -> Fail {
        Fail::new(Kind::Disk, msg)
    }
    fn cancelled() -> Fail {
        Fail::new(Kind::Cancelled, "stopped")
    }
    fn after(mut self, d: Option<Duration>) -> Fail {
        self.retry_after = d;
        self
    }
    fn into_outcome(self, progressed: bool) -> Outcome {
        match self.kind {
            Kind::Cancelled => Outcome::Paused,
            Kind::Fatal | Kind::Disk => Outcome::Failed { msg: self.msg },
            Kind::Wait => Outcome::Wait { msg: self.msg, retry_after: self.retry_after },
            Kind::Busy => Outcome::Retry { msg: self.msg, progressed, busy: true, retry_after: self.retry_after },
            Kind::Retry | Kind::NoRanges | Kind::Quiet | Kind::Lame | Kind::Over => {
                Outcome::Retry { msg: self.msg, progressed, busy: false, retry_after: self.retry_after }
            }
        }
    }
}

// ---- one attempt ---------------------------------------------------------------------------

/// One attempt at `job`. `permit` is the server slot for the first connection; `cancel`
/// turning true stops the attempt (progress is saved).
pub async fn attempt(
    job: &mut Job,
    ctx: &Arc<Ctx>,
    fp: &Arc<FileProgress>,
    permit: HostPermit,
    mut cancel: watch::Receiver<bool>,
) -> Outcome {
    if *cancel.borrow() {
        return Outcome::Paused;
    }
    fp.set_phase(Phase::Connecting);
    fp.max_conns.store(0, Relaxed);
    let src = match resolve_source(ctx, &job.url, Some(fp), &mut cancel).await {
        // A plain link: with the headers given for it (`Job::headers`).
        Ok(Resolution::File(mut src)) => {
            if !src.plugin && !job.headers.is_empty() {
                src.addr.headers = job.headers.clone();
            }
            src
        }
        Ok(Resolution::Links(links)) => return Outcome::Links { links },
        Err(f) => return f.into_outcome(false),
    };
    let permit = match group_permit(ctx, &src, permit) {
        Ok(p) => p,
        Err(wait) => return wait,
    };
    run_source(job, ctx, fp, permit, src, cancel).await
}

/// A download with its own connection group (a CDN server shared by many files): its first
/// connection takes a slot of that group instead of the link's host. `Err`: wait for one.
fn group_permit(ctx: &Ctx, src: &Source, permit: HostPermit) -> Result<HostPermit, Outcome> {
    match &src.group {
        None => Ok(permit),
        Some((g, cap)) => ctx.hosts.try_acquire_capped(g, *cap).ok_or_else(|| Outcome::Wait {
            msg: format!("waiting for a free connection to {g} (at most {cap} at once)"),
            retry_after: Some(Duration::from_secs(5)),
        }),
    }
}

/// Downloads `d` for `job` (into its folder, under `job.name` when set) without asking any
/// plugin. `d`'s headers go to its server only, as for any plugin download. When the address
/// expires, the attempt ends with `Retry` (the caller asks its site for a fresh one; a part
/// continues from its `.part.meta` when the file is the same).
pub async fn download_direct(
    job: &mut Job,
    d: Direct,
    ctx: &Arc<Ctx>,
    fp: &Arc<FileProgress>,
    permit: HostPermit,
    cancel: watch::Receiver<bool>,
) -> Outcome {
    if *cancel.borrow() {
        return Outcome::Paused;
    }
    fp.set_phase(Phase::Connecting);
    fp.max_conns.store(0, Relaxed);
    let mut src = Source::from_direct(d);
    src.relink = false;
    let permit = match group_permit(ctx, &src, permit) {
        Ok(p) => p,
        Err(wait) => return wait,
    };
    run_source(job, ctx, fp, permit, src, cancel).await
}

/// The rest of an attempt, once it is known where the data comes from (`permit`: from
/// `group_permit`).
async fn run_source(
    job: &mut Job,
    ctx: &Arc<Ctx>,
    fp: &Arc<FileProgress>,
    permit: HostPermit,
    src: Source,
    mut cancel: watch::Receiver<bool>,
) -> Outcome {
    // Counted as a connection only now: the tuner should not see a slow plugin as a connection
    // that brings no data.
    let mut conn = Conn::new(permit, fp.clone());
    if !src.plugin && crate::live::is_hls_address(&src.addr.url) {
        return hls::run(job, ctx, fp, conn, src.addr, cancel, None).await;
    }
    let probe = match probe(ctx, &src, job.no_ranges, &mut conn, &mut cancel).await {
        Ok(p) => p,
        Err(f) => return f.into_outcome(false),
    };
    if !src.plugin && (crate::live::is_hls_address(probe.resp.url()) || crate::live::is_hls_type(probe.resp.headers())) {
        let initial = (probe.resp.status() == StatusCode::OK || probe.whole).then_some(probe.resp);
        return hls::run(job, ctx, fp, conn, src.addr, cancel, initial).await;
    }
    let size = probe.size.or(src.size);
    let segmented = probe.ranges && !probe.whole && !job.no_ranges && size.is_some_and(|s| s > 0);
    let validators = Validators { etag: probe.etag.clone(), last_modified: probe.last_modified.clone() };

    let slot = {
        let ctx2 = ctx.clone();
        let dir = job.out_dir.clone();
        let base = probe.name.clone();
        let prior = job.name.clone();
        let url = link_id(&job.url);
        let v = validators.clone();
        let from = Origin { source: src.source_name(), checked: src.verify.is_some() };
        let ask_again = !job.asked_again && !job.no_ranges && !probe.whole;
        tokio::task::spawn_blocking(move || {
            prepare_slot(&ctx2, &dir, &base, prior.as_deref(), &url, size, &v, segmented, ask_again, &from)
        })
        .await
        .unwrap_or_else(|e| Err(Fail::disk(format!("internal error: {e}"))))
    };
    let slot = match slot {
        Ok(s) => s,
        Err(f) => {
            job.asked_again |= f.kind == Kind::NoRanges;
            return f.into_outcome(false);
        }
    };
    job.name = Some(slot.name.clone());
    fp.set_name(&slot.name);
    fp.set_size(size);
    let paths = Paths::new(&job.out_dir, &slot.name);

    match slot.state {
        SlotState::AlreadyThere => {
            if let Some(s) = size {
                fp.received.store(s, Relaxed);
            }
            Outcome::Skipped { name: slot.name }
        }
        SlotState::Open { file, resume } if segmented => {
            let size = size.unwrap_or(0);
            run_segmented(job, ctx, fp, conn, probe, &src, file, size, resume, paths, slot.name, validators, cancel)
                .await
        }
        SlotState::Open { file, .. } => {
            run_single(ctx, fp, conn, probe.resp, file, size, paths, slot.name, src.decrypt.as_ref(), src.verify.clone(), cancel)
                .await
        }
    }
}

// ---- plugins -------------------------------------------------------------------------------

/// Where an attempt's data comes from: the link itself, or the download its plugin found.
struct Source {
    addr: Addr,
    /// The plugin's name for the file (wins over the server's).
    name: Option<String>,
    size: Option<u64>,
    max_conns: Option<usize>,
    decrypt: Option<Decrypt>,
    /// Found by a plugin: an expired address is renewed by asking the plugin again.
    plugin: bool,
    /// `Direct::no_pin_redirect`: every request starts at `addr.home` again.
    no_pin: bool,
    /// `Direct::conn_group`: the permits of this download's connections.
    group: Option<(String, usize)>,
    /// `Direct::verify`: checks the finished file.
    verify: Option<Verify>,
    /// `Direct::max_chunk`: largest byte-range request.
    max_chunk: Option<u64>,
    /// `Direct::min_chunk`: smallest byte-range request.
    min_chunk: Option<u64>,
    /// `Direct::page_check`: what a web page that came instead of the file means.
    page_check: Option<PageCheck>,
    /// An expired address is renewed by asking the plugins about the link again (false for
    /// `download_direct`: the caller renews it).
    relink: bool,
}

impl Source {
    fn link(url: &Url) -> Source {
        Source {
            addr: Addr::plain(url.clone()),
            name: None,
            size: None,
            max_conns: None,
            decrypt: None,
            plugin: false,
            no_pin: false,
            group: None,
            verify: None,
            max_chunk: None,
            min_chunk: None,
            page_check: None,
            relink: true,
        }
    }
    fn from_direct(d: Direct) -> Source {
        Source {
            addr: Addr { url: d.url.clone(), home: d.url, headers: d.headers },
            name: d.name.map(|n| naming::sanitize(&n)),
            size: d.size,
            max_conns: d.max_conns,
            decrypt: d.decrypt,
            plugin: true,
            no_pin: d.no_pin_redirect,
            group: d.conn_group.map(|(g, cap)| (g, cap.clamp(1, MAX_CONNS_PER_FILE * 4))),
            verify: d.verify,
            max_chunk: d.max_chunk.filter(|&c| c > 0).map(|c| c.max(MIN_CHUNK)),
            min_chunk: d.min_chunk.filter(|&c| c > MIN_CHUNK).map(|c| c.min(MAX_CHUNK)),
            page_check: d.page_check,
            relink: true,
        }
    }

    /// Where the bytes come from, for `.part.meta`: always the link's own host.
    fn source_name(&self) -> String {
        "host".to_string()
    }
}

/// Where a download's bytes come from now (`Source::source_name`), and whether the finished file
/// is checked (`Direct::verify`): bytes from another source are kept only with a check.
struct Origin {
    source: String,
    checked: bool,
}

/// Where requests go, and the plugin's headers with the server they belong to.
#[derive(Clone)]
struct Addr {
    /// The address to ask (the one reached through redirects, once known).
    url: Url,
    /// The plugin's address: its headers are sent to this server only.
    home: Url,
    headers: HeaderMap,
}

impl Addr {
    fn plain(url: Url) -> Addr {
        Addr { home: url.clone(), url, headers: HeaderMap::new() }
    }
}

fn same_server(a: &Url, b: &Url) -> bool {
    a.scheme() == b.scheme() && a.host_str() == b.host_str() && a.port_or_known_default() == b.port_or_known_default()
}

enum Resolution {
    File(Source),
    Links(Vec<String>),
}

/// Asks the plugins about `link` (gives up when `stop` turns true). A link no plugin knows is
/// downloaded as it is. With `fp`, plugins can show what they are doing in its note
/// (`plugins::note`) while they work; the note is cleared afterwards.
async fn resolve_source(
    ctx: &Ctx,
    link: &Url,
    fp: Option<&Arc<FileProgress>>,
    stop: &mut watch::Receiver<bool>,
) -> Result<Resolution, Fail> {
    // Plugins get the shared no-redirect client too; without it (could not be built) a link
    // that needs a plugin is retried rather than resolved with a client that follows redirects.
    let Some(plain) = ctx.plain() else { return Err(Fail::retry("cannot create an HTTP client")) };
    let pctx = PluginCtx {
        client: ctx.client(),
        plain,
    };
    let limit = plugins::resolve_timeout(link).unwrap_or(RESOLVE_TIMEOUT);
    let work = async {
        match fp {
            Some(fp) => plugins::with_progress(fp.clone(), plugin_resolve(&pctx, link)).await,
            None => plugin_resolve(&pctx, link).await,
        }
    };
    if let Some(fp) = fp {
        fp.set_resolving(true);
    }
    let answer = tokio::select! {
        biased;
        _ = stop.wait_for(|v| *v) => None,
        r = tokio::time::timeout(limit, work) => Some(r),
    };
    if let Some(fp) = fp {
        fp.set_note("");
        fp.set_resolving(false);
    }
    let answer = match answer {
        None => return Err(Fail::cancelled()),
        Some(Ok(r)) => r,
        Some(Err(_)) => return Err(Fail::retry("the host did not answer in time")),
    };
    match answer {
        None => Ok(Resolution::File(Source::link(link))),
        Some(Ok(Resolved::File(d))) => {
            let what = match (&d.name, d.size) {
                (Some(n), Some(s)) => format!("{n} ({})", fmt_bytes(s)),
                (Some(n), None) => n.clone(),
                _ => format!("download from {}", d.url.host_str().unwrap_or("?")),
            };
            let _ = ctx.log.send(format!("[plugin] {link}  -> {what}"));
            Ok(Resolution::File(Source::from_direct(d)))
        }
        Some(Ok(Resolved::Links(v))) => Ok(Resolution::Links(v)),
        // `plugins::resolve` picks a mirror itself.
        Some(Ok(Resolved::Mirrors(_))) => Err(Fail::retry("the plugin found no usable mirror")),
        Some(Err(e)) => Err(plugin_fail(e)),
    }
}

async fn plugin_resolve(pctx: &PluginCtx, link: &Url) -> Option<Result<Resolved, PluginError>> {
    #[cfg(test)]
    if let Some(r) = testkit::resolve(link) {
        return Some(r);
    }
    plugins::resolve(pctx, link).await
}

/// What a plugin's error means for the link.
fn plugin_fail(e: PluginError) -> Fail {
    match e {
        PluginError::Gone(m) | PluginError::Unsupported(m) | PluginError::Blocked(m) => Fail::fatal(m),
        PluginError::Busy { msg, retry_after } => Fail::new(Kind::Wait, msg).after(retry_after),
        PluginError::Retry(m) => Fail::retry(m),
    }
}

// ---- probing -------------------------------------------------------------------------------

struct Probe {
    resp: Response,
    /// When the request was sent.
    sent: Instant,
    /// Last byte of the file in the answer, for a byte-range answer.
    last: Option<u64>,
    size: Option<u64>,
    ranges: bool,
    /// The answer holds the whole file.
    whole: bool,
    etag: Option<String>,
    last_modified: Option<String>,
    name: String,
}

#[derive(Clone, Debug, Default)]
struct Validators {
    etag: Option<String>,
    last_modified: Option<String>,
}

async fn probe(
    ctx: &Ctx,
    src: &Source,
    no_ranges: bool,
    conn: &mut Conn,
    cancel: &mut watch::Receiver<bool>,
) -> Result<Probe, Fail> {
    let url = &src.addr.url;
    let mut use_range = !no_ranges;
    // A host that wants big requests (`min_chunk`) gets a first request of that size too.
    let first = src.min_chunk.map_or(PROBE_CHUNK, |m| m.max(PROBE_CHUNK));
    loop {
        let range = use_range.then(|| format!("bytes=0-{}", first - 1));
        let sent = Instant::now();
        let resp = tokio::select! {
            r = send_to(ctx, &src.addr, range, cancel, None) => r?,
            _ = no_answer(&conn.fp, Duration::MAX) => return Err(Fail::retry(NO_ANSWER)),
        };
        let status = resp.status();
        let (size, ranges, last) = match status.as_u16() {
            206 if use_range => match parse_content_range(resp.headers()) {
                Some((0, last, Some(total))) => (Some(total), true, Some(last)),
                // Unknown total size: ask for the plain file instead.
                Some((0, _, None)) => {
                    use_range = false;
                    continue;
                }
                _ => return Err(Fail::retry("the server sent an invalid byte range")),
            },
            200 => (resp.content_length(), false, None),
            // 416 for the start of the file usually means an empty file. Ask without a range.
            416 if use_range => {
                use_range = false;
                continue;
            }
            _ => {
                let headers = resp.headers().clone();
                // A web page instead of the file (a quota page...): the plugin says what it means.
                if let Some(f) = check_page(src.page_check.as_ref(), resp, cancel).await? {
                    return Err(f);
                }
                let f = match status.as_u16() {
                    // A CDN asks to slow down: wait, without failing.
                    429 if src.group.is_some() => cdn_wait(&headers),
                    // A plugin's fresh address refused as invalid ("Invalid Presigned Token"):
                    // the next attempt asks the plugin for a new one.
                    400 if src.plugin => Fail::retry(status_text(status)),
                    509 if src.plugin => quota_wait(&headers),
                    _ => status_fail(status, &headers),
                };
                if f.kind == Kind::Busy {
                    conn.permit.refused();
                }
                return Err(f);
            }
        };
        conn.permit.accepted();
        let h = resp.headers();
        let cd_name = h
            .get(header::CONTENT_DISPOSITION)
            .and_then(|v| naming::from_content_disposition(v.as_bytes()));
        let has_cd_name = cd_name.is_some();
        let name = match &src.name {
            Some(n) => n.clone(),
            None => naming::sanitize(&naming::choose(cd_name, resp.url(), url)),
        };
        let is_html = header_text(h, header::CONTENT_TYPE)
            .is_some_and(|t| t.trim().to_ascii_lowercase().starts_with("text/html"));
        if is_html && !has_cd_name && !naming::is_html_name(&name) {
            if src.plugin {
                // The plugin knows its host's pages (quota, deleted file...).
                if let Some(f) = check_page(src.page_check.as_ref(), resp, cancel).await? {
                    return Err(f);
                }
                // Often an expired or limited download: the plugin is asked again next time.
                return Err(Fail::retry("the host sent a web page instead of the file"));
            }
            return Err(Fail::fatal(
                "the link opens a web page, not a file (it probably needs a browser: a login, captcha \
                 or a file host's download page). Use the direct download link instead.",
            ));
        }
        if let Some(why) = crate::live::not_a_file(h, size) {
            if src.plugin || !crate::live::is_hls_type(h) {
                return Err(Fail::fatal(why));
            }
        }
        if let (Some(want), Some(got)) = (src.size, size) {
            if want != got {
                return Err(Fail::retry(format!(
                    "the host said the file has {want} bytes, but its server sends {got} bytes"
                )));
            }
        }
        let etag = header_text(h, header::ETAG);
        let last_modified = header_text(h, header::LAST_MODIFIED);
        let whole = match (last, size) {
            (Some(l), Some(s)) => l + 1 >= s,
            _ => false,
        };
        return Ok(Probe { resp, sent, last, size, ranges, whole, etag, last_modified, name });
    }
}

/// If `resp` is a web page and the plugin has a `page_check`, what the page means (`None`: not
/// a web page, no check, or a page the check does not know; the caller decides). `Err` only
/// when `stop` turns true. Reads at most PAGE_CHECK_BYTES of the page, for at most STALL_LONG.
async fn check_page(
    check: Option<&PageCheck>,
    resp: Response,
    stop: &mut watch::Receiver<bool>,
) -> Result<Option<Fail>, Fail> {
    let Some(check) = check else { return Ok(None) };
    let is_html = header_text(resp.headers(), header::CONTENT_TYPE)
        .is_some_and(|t| t.trim().to_ascii_lowercase().starts_with("text/html"));
    if !is_html {
        return Ok(None);
    }
    let mut resp = resp;
    let mut page: Vec<u8> = Vec::new();
    let read = async {
        while page.len() < PAGE_CHECK_BYTES {
            match resp.chunk().await {
                Ok(Some(c)) => page.extend_from_slice(&c),
                _ => break,
            }
        }
    };
    tokio::select! {
        biased;
        _ = stop.wait_for(|v| *v) => return Err(Fail::cancelled()),
        _ = tokio::time::timeout(STALL_LONG, read) => {}
    }
    page.truncate(PAGE_CHECK_BYTES);
    Ok(check(&String::from_utf8_lossy(&page)).map(plugin_fail))
}

/// Sends a request. Gives up when `stop` turns true, or when the server takes too long to
/// answer: STALL_LONG, or for a further part of `file` its `answer_limit`.
async fn send(
    ctx: &Ctx,
    req: reqwest::RequestBuilder,
    stop: &mut watch::Receiver<bool>,
    file: Option<&FileCtx>,
) -> Result<Response, Fail> {
    let fut = req.send();
    tokio::pin!(fut);
    let sent = Instant::now();
    let limit = file.map_or(STALL_LONG, FileCtx::answer_limit);
    loop {
        tokio::select! {
            biased;
            _ = stop.wait_for(|v| *v) => return Err(Fail::cancelled()),
            r = &mut fut => return r.map_err(|e| classify(&e)),
            _ = tokio::time::sleep(Duration::from_millis(500)) => {
                if ctx.network.is_over(sent, limit) {
                    return Err(match file {
                        Some(_) => Fail::new(Kind::Quiet, NO_ANSWER),
                        None => Fail::retry(NO_ANSWER),
                    });
                }
            }
        }
    }
}

/// GET `addr.url` (with `range`), via `send`. The plugin's headers go only to `addr.home`'s
/// server: redirects are then followed here, and the headers are left out for other servers.
async fn send_to(
    ctx: &Ctx,
    addr: &Addr,
    range: Option<String>,
    stop: &mut watch::Receiver<bool>,
    file: Option<&FileCtx>,
) -> Result<Response, Fail> {
    if addr.headers.is_empty() {
        let mut req = ctx.client().get(addr.url.clone());
        if let Some(r) = &range {
            req = req.header(header::RANGE, r.as_str());
        }
        return send(ctx, req, stop, file).await;
    }
    let Some(plain) = ctx.plain() else {
        return Err(Fail::fatal("internal error: no HTTP client for downloads with a plugin's headers"));
    };
    let mut url = addr.url.clone();
    for _ in 0..=MAX_REDIRECTS {
        let mut req = plain.get(url.clone());
        if same_server(&url, &addr.home) {
            req = req.headers(addr.headers.clone());
        }
        if let Some(r) = &range {
            req = req.header(header::RANGE, r.as_str());
        }
        let resp = send(ctx, req, stop, file).await?;
        if resp.status().is_redirection() {
            let next = resp.headers().get(header::LOCATION).and_then(|v| v.to_str().ok()).and_then(|l| url.join(l.trim()).ok());
            if let Some(next) = next {
                url = next;
                continue;
            }
        }
        return Ok(resp);
    }
    Err(Fail::fatal("too many redirects"))
}

/// Somebody else answers for the server: a filter in the network (a router's, a provider's) that
/// blocks it. Trying again helps only when the link leads to another server the next time.
pub const BLOCKED: &str = "Your network may be blocking this server";

/// No connection, or no word from the server, in the time it has.
pub const NO_ANSWER: &str = "The server does not answer";

/// Returns when a server has had enough time to answer: `usual`, or `ANSWER_SOON` when the file
/// can be had elsewhere (`FileProgress::early`).
pub async fn no_answer(fp: &FileProgress, usual: Duration) {
    let asked = Instant::now();
    while asked.elapsed() < if fp.early() { ANSWER_SOON.min(usual) } else { usual } {
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
}

/// The certificate is another server's, or a home-made one. (One that is out of date can be the
/// server's own, or the clock of the phone is wrong.)
fn is_blocked(cause: &str) -> bool {
    const OUT_OF_DATE: [&str; 4] = ["certificate expired", "Expired", "certificate not valid yet", "NotValidYet"];
    cause.contains("invalid peer certificate") && !OUT_OF_DATE.iter().any(|text| cause.contains(text))
}

fn classify(e: &reqwest::Error) -> Fail {
    let cause = root_cause(e);
    if is_blocked(&cause) {
        return Fail::retry(BLOCKED).after(Some(Duration::from_secs(2)));
    }
    if e.is_redirect() {
        return Fail::fatal("too many redirects");
    }
    if e.is_builder() {
        return Fail::fatal(format!("invalid link ({cause})"));
    }
    if e.is_timeout() {
        return Fail::retry(NO_ANSWER);
    }
    if e.is_connect() {
        let msg = format!("could not connect: {cause}");
        return if has_io_kind(e, io::ErrorKind::ConnectionRefused) {
            Fail::new(Kind::Busy, msg)
        } else {
            Fail::retry(msg)
        };
    }
    Fail::retry(format!("connection error: {cause}"))
}

fn root_cause(e: &(dyn std::error::Error + 'static)) -> String {
    let mut cur = e;
    while let Some(next) = cur.source() {
        cur = next;
    }
    cur.to_string()
}

fn has_io_kind(e: &(dyn std::error::Error + 'static), kind: io::ErrorKind) -> bool {
    let mut cur = Some(e);
    while let Some(c) = cur {
        if c.downcast_ref::<io::Error>().is_some_and(|io| io.kind() == kind) {
            return true;
        }
        cur = c.source();
    }
    false
}

fn status_text(s: StatusCode) -> String {
    format!("HTTP {} {}", s.as_u16(), s.canonical_reason().unwrap_or("")).trim_end().to_string()
}

/// HTTP 429 from a CDN (a download with a connection group): wait as long as it says
/// (else 5 minutes); not a failure.
/// HTTP 509 from a plugin's download: the host's transfer quota is used up. The whole file
/// waits (the plugin tells how long at the next attempt).
fn quota_wait(h: &HeaderMap) -> Fail {
    Fail::new(Kind::Wait, "the host's transfer quota is used up (HTTP 509)").after(Some(retry_after(h).unwrap_or(Duration::from_secs(60))))
}

fn cdn_wait(h: &HeaderMap) -> Fail {
    Fail::new(Kind::Wait, "the download server asks to slow down (HTTP 429)").after(Some(retry_after(h).unwrap_or(Duration::from_secs(300))))
}

/// How to treat an error status on the first request for a link.
fn status_fail(status: StatusCode, h: &HeaderMap) -> Fail {
    let msg = status_text(status);
    match status.as_u16() {
        429 | 503 | 509 => Fail::new(Kind::Busy, msg).after(retry_after(h)),
        408 | 425 | 500..=599 => Fail::retry(msg).after(retry_after(h)),
        _ => Fail::fatal(msg),
    }
}

fn header_text(h: &HeaderMap, name: header::HeaderName) -> Option<String> {
    h.get(name).and_then(|v| v.to_str().ok()).map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

/// Parses `Content-Range: bytes first-last/total` (total may be `*`).
fn parse_content_range(h: &HeaderMap) -> Option<(u64, u64, Option<u64>)> {
    let v = h.get(header::CONTENT_RANGE)?.to_str().ok()?.trim();
    let (unit, rest) = v.split_once(' ')?;
    if !unit.eq_ignore_ascii_case("bytes") {
        return None;
    }
    let (range, total) = rest.trim().split_once('/')?;
    let total = match total.trim() {
        "*" => None,
        t => Some(t.parse().ok()?),
    };
    let (first, last) = range.trim().split_once('-')?;
    let (first, last): (u64, u64) = (first.trim().parse().ok()?, last.trim().parse().ok()?);
    if last < first || total.is_some_and(|t| last >= t) {
        return None;
    }
    Some((first, last, total))
}

/// Retry-After in seconds (HTTP dates are ignored), capped at 10 minutes.
fn retry_after(h: &HeaderMap) -> Option<Duration> {
    let secs: u64 = header_text(h, header::RETRY_AFTER)?.parse().ok()?;
    Some(Duration::from_secs(secs.min(600)))
}

// ---- choosing the file name and opening the partial file ----------------------------------

struct Paths {
    dir: PathBuf,
    target: PathBuf,
    part: PathBuf,
    meta: PathBuf,
}

impl Paths {
    fn new(dir: &Path, name: &str) -> Paths {
        Paths {
            dir: dir.to_path_buf(),
            target: dir.join(naming::finished(name)),
            part: dir.join(format!("{name}.part")),
            meta: dir.join(format!("{name}.part.meta")),
        }
    }
}

fn claim_key(dir: &Path, name: &str) -> String {
    dir.join(name).to_string_lossy().to_lowercase()
}

/// What `.part.meta` stores to tell which link a partial download belongs to: a digest, not
/// the link itself (links can carry tokens or API keys, and the file sits in the downloads
/// folder).
fn link_id(url: &Url) -> String {
    use sha2::{Digest, Sha256};
    let hex: String = Sha256::digest(url.as_str().as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
    format!("sha256:{hex}")
}

/// Resume information stored next to a partial download.
#[derive(Serialize, Deserialize, Clone, Debug)]
struct Meta {
    v: u32,
    /// `link_id` of the link (files written by older versions: the link itself).
    url: String,
    size: u64,
    etag: Option<String>,
    last_modified: Option<String>,
    /// Byte ranges (inclusive) still to download.
    remaining: Vec<[u64; 2]>,
    /// Where the bytes came from (`Source::source_name`); `None` in files written before it
    /// was recorded (taken as the same source).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    source: Option<String>,
}

impl Meta {
    /// Bytes that are there.
    fn done(&self) -> u64 {
        self.remaining.iter().fold(self.size, |n, r| n.saturating_sub(r[1].saturating_sub(r[0]).saturating_add(1)))
    }
}

enum SlotState {
    /// The finished file already exists with the right size.
    AlreadyThere,
    /// `.part` file opened. `resume` holds the ranges still missing when continuing.
    Open { file: File, resume: Option<Vec<[u64; 2]>> },
}

struct FileSlot {
    name: String,
    state: SlotState,
}

#[allow(clippy::too_many_arguments)]
fn prepare_slot(
    ctx: &Ctx,
    dir: &Path,
    base: &str,
    prior: Option<&str>,
    url: &str,
    size: Option<u64>,
    v: &Validators,
    segmented: bool,
    ask_again: bool,
    from: &Origin,
) -> Result<FileSlot, Fail> {
    let (name, file, meta) = match prior {
        // Later attempts keep the name chosen the first time.
        Some(name) => {
            let p = Paths::new(dir, name);
            let file = open_part(&p.part).map_err(|e| {
                if is_sharing_violation(&e) {
                    Fail::retry(format!("{} is in use by another program", p.part.display()))
                } else {
                    Fail::disk(format!("cannot open {}: {e}", p.part.display()))
                }
            })?;
            ctx.claimed.lock().unwrap().insert(claim_key(dir, name));
            (name.to_string(), file, read_meta(&p.meta))
        }
        None => {
            let mut claimed = ctx.claimed.lock().unwrap();
            let mut chosen = None;
            for i in 0..10_000usize {
                let name = naming::with_index(base, i);
                let key = claim_key(dir, &name);
                if claimed.contains(&key) {
                    continue; // another link in this session uses this name
                }
                let p = Paths::new(dir, &name);
                match std::fs::metadata(&p.target) {
                    Ok(md) => {
                        if md.is_file() && size.is_none_or(|s| md.len() == s) {
                            claimed.insert(key);
                            if !p.part.exists() {
                                // Left behind by a crash right after the final rename.
                                let _ = std::fs::remove_file(&p.meta);
                            }
                            return Ok(FileSlot { name, state: SlotState::AlreadyThere });
                        }
                        continue; // a different file has this name
                    }
                    Err(e) if e.kind() == io::ErrorKind::NotFound => {}
                    Err(_) => continue,
                }
                let meta = read_meta(&p.meta);
                if p.part.exists() {
                    if let Some(m) = &meta {
                        if !meta_matches(m, size, v) && m.url != url {
                            continue; // partial download of a different file
                        }
                    }
                }
                match open_part(&p.part) {
                    Ok(file) => {
                        claimed.insert(key);
                        chosen = Some((name, file, meta));
                        break;
                    }
                    Err(e) if is_sharing_violation(&e) => continue, // used by another program
                    Err(e) => return Err(Fail::disk(format!("cannot create {}: {e}", p.part.display()))),
                }
            }
            chosen.ok_or_else(|| Fail::fatal("could not find a free file name"))?
        }
    };

    let p = Paths::new(dir, &name);
    let resume = match (&meta, size) {
        (Some(m), Some(s)) if segmented && resumable(m, size, v, from) => {
            let len = file.metadata().map(|md| md.len()).unwrap_or(0);
            (len == s).then(|| m.remaining.clone())
        }
        _ => None,
    };
    if resume.is_none() {
        // (What is there stays when this ends here, and the name is free for the next attempt.)
        let not_now = || {
            if prior.is_none() {
                ctx.release_name(dir, &name);
            }
        };
        // The answer has no ranges this once: one more try, before a large partial file is lost.
        if let (Some(m), true, false) = (&meta, ask_again, segmented) {
            if m.done() >= LARGE_PARTIAL && resumable(m, size.or(Some(m.size)), v, from) {
                not_now();
                return Err(Fail::new(Kind::NoRanges, "the server ignored the byte range"));
            }
        }
        if let Some(s) = size {
            if let Some(free) = platform::free_space(dir) {
                let taken = file.metadata().map(|md| platform::allocated(&p.part, &md)).unwrap_or(0);
                if free.saturating_add(taken) < s {
                    not_now();
                    return Err(Fail::disk(format!(
                        "not enough free disk space for {name}: it needs {}, the disk has {} free",
                        fmt_bytes(s),
                        fmt_bytes(free)
                    )));
                }
            }
        }
        // Start from scratch.
        let _ = std::fs::remove_file(&p.meta);
        file.set_len(0).map_err(|e| Fail::disk(format!("cannot write {}: {e}", p.part.display())))?;
        if let (true, Some(s)) = (segmented, size) {
            // Sparse: a connection writing deep into the file doesn't wait for the disk to fill
            // everything before it with zeros. (Not every file system has this; fine.)
            let _ = platform::set_sparse(&file, true);
            file.set_len(s)
                .map_err(|e| Fail::disk(format!("cannot reserve {} on disk for {name}: {e}", fmt_bytes(s))))?;
        }
    }
    Ok(FileSlot { name, state: SlotState::Open { file, resume } })
}

#[cfg(windows)]
fn open_part(path: &Path) -> io::Result<File> {
    // Other programs may read the file meanwhile, but not write it. (Delete: a cancelled
    // download's folder goes while its last connection is still ending.)
    OpenOptions::new().read(true).write(true).create(true).truncate(false).share_mode(FILE_SHARE_READ | FILE_SHARE_DELETE).open(path)
}

#[cfg(not(windows))]
fn open_part(path: &Path) -> io::Result<File> {
    OpenOptions::new().read(true).write(true).create(true).truncate(false).open(path)
}

fn is_sharing_violation(e: &io::Error) -> bool {
    matches!(e.raw_os_error(), Some(32) | Some(33))
}

fn read_meta(path: &Path) -> Option<Meta> {
    let bytes = std::fs::read(path).ok()?;
    serde_json::from_slice(&bytes).ok()
}

fn write_meta(path: &Path, meta: &Meta) -> io::Result<()> {
    write_metadata(path, &serde_json::to_vec(meta).map_err(io::Error::other)?)
}

fn write_metadata(path: &Path, data: &[u8]) -> io::Result<()> {
    let mut tmp = path.as_os_str().to_owned();
    tmp.push(".tmp");
    let tmp = PathBuf::from(tmp);
    platform::write_synced(&tmp, data)?;
    rename_with_retry(&tmp, path)
}

/// Is the saved progress for the same file we are about to download?
/// Can the partial download described by `m` be continued from `from` (the same size, and the
/// same file)? From the same source: the server's validators decide. From another source (one
/// that an older partial file names): only when the finished file gets an integrity
/// check, which catches mixed-up bytes; the validators of two servers mean nothing.
fn resumable(m: &Meta, size: Option<u64>, v: &Validators, from: &Origin) -> bool {
    if m.source.as_deref().is_none_or(|s| s == from.source) {
        meta_matches(m, size, v)
    } else {
        from.checked && meta_matches(m, size, &Validators::default())
    }
}

fn meta_matches(m: &Meta, size: Option<u64>, v: &Validators) -> bool {
    let Some(size) = size else { return false };
    if m.v != 1 || m.size != size {
        return false;
    }
    let mut next_free = 0u64;
    for r in &m.remaining {
        if r[0] > r[1] || r[1] >= size || r[0] < next_free {
            return false; // corrupt list
        }
        next_free = r[1] + 1;
    }
    if let (Some(a), Some(b)) = (&m.etag, &v.etag) {
        return a == b;
    }
    if let (Some(a), Some(b)) = (&m.last_modified, &v.last_modified) {
        return a == b;
    }
    true
}

fn rename_with_retry(from: &Path, to: &Path) -> io::Result<()> {
    // Antivirus scanners and indexers briefly lock new files; wait for them.
    let mut last = None;
    for _ in 0..40 {
        match std::fs::rename(from, to) {
            Ok(()) => return Ok(()),
            Err(e) => {
                last = Some(e);
                std::thread::sleep(Duration::from_millis(250));
            }
        }
    }
    Err(last.unwrap())
}

fn write_all_at(file: &File, mut data: &[u8], mut offset: u64) -> io::Result<()> {
    while !data.is_empty() {
        #[cfg(windows)]
        let written = file.seek_write(data, offset);
        #[cfg(not(windows))]
        let written = file.write_at(data, offset);
        match written {
            Ok(0) => return Err(io::Error::new(io::ErrorKind::WriteZero, "the disk accepted no data")),
            Ok(n) => {
                data = &data[n..];
                offset += n as u64;
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

fn disk_error(e: &io::Error) -> Fail {
    match e.raw_os_error() {
        Some(39) | Some(112) => Fail::disk("the disk is full"),
        _ => Fail::disk(format!("cannot write to disk: {e}")),
    }
}

/// Writes `buf` at `*offset` on a blocking thread, then advances the offset and empties `buf`
/// (keeping its memory for reuse). With `decrypt`, the data is decrypted first: every byte
/// received goes through here exactly once, so nothing is decrypted twice.
async fn write_buf(file: &Arc<File>, buf: &mut Vec<u8>, offset: &mut u64, decrypt: Option<&Decrypt>) -> Result<(), Fail> {
    if buf.is_empty() {
        return Ok(());
    }
    let mut data = std::mem::take(buf);
    let f = file.clone();
    let at = *offset;
    let decrypt = decrypt.cloned();
    let (mut data, res) = tokio::task::spawn_blocking(move || {
        if let Some(d) = &decrypt {
            d(at, &mut data);
        }
        let r = write_all_at(&f, &data, at);
        (data, r)
    })
    .await
    .map_err(|e| Fail::disk(format!("internal error: {e}")))?;
    res.map_err(|e| disk_error(&e))?;
    *offset += data.len() as u64;
    data.clear();
    *buf = data;
    Ok(())
}

// ---- finishing -----------------------------------------------------------------------------

/// Flushes the file to disk, checks its size (and runs the plugin's `verify`, if any) and renames
/// it from `.part` to its real name. A file that fails `verify` is kept as `<name>.corrupt` and
/// the download fails for good: a new download of a big file is the user's choice (Retry).
async fn finish(
    ctx: &Arc<Ctx>,
    file: File,
    expected: u64,
    paths: Paths,
    name: String,
    verify: Option<Verify>,
    started: Instant,
) -> Outcome {
    let ctx2 = ctx.clone();
    let res = tokio::task::spawn_blocking(move || -> Result<String, Fail> {
        file.sync_all().map_err(|e| disk_error(&e))?;
        // Back to a normal file (every byte is written, so this costs nothing).
        let _ = platform::set_sparse(&file, false);
        let len = file.metadata().map_err(|e| disk_error(&e))?.len();
        drop(file);
        if len != expected {
            let _ = std::fs::remove_file(&paths.meta);
            return Err(Fail::retry(format!("size check failed: expected {expected} bytes, got {len}")));
        }
        if let Some(verify) = &verify {
            if let Err(why) = verify(&paths.part) {
                let kept = format!("{name}.corrupt");
                let _ = std::fs::remove_file(&paths.meta);
                rename_with_retry(&paths.part, &paths.dir.join(&kept))
                    .map_err(|e| Fail::disk(format!("{why}; it could not be renamed to {kept}: {e}")))?;
                return Err(Fail::fatal(format!("{why} (kept as {kept}); Retry downloads it again")));
            }
        }
        let final_name = move_into_place(&ctx2, &paths, &name)?;
        let _ = std::fs::remove_file(&paths.meta);
        Ok(final_name)
    })
    .await
    .unwrap_or_else(|e| Err(Fail::disk(format!("internal error: {e}"))));
    match res {
        Ok(final_name) => Outcome::Done { name: final_name, bytes: expected, took: started.elapsed() },
        Err(f) => f.into_outcome(false),
    }
}

fn move_into_place(ctx: &Ctx, paths: &Paths, name: &str) -> Result<String, Fail> {
    let dir = paths.dir.as_path();
    let mut final_name = naming::finished(name);
    if paths.target.exists() {
        // Something else appeared under this name meanwhile: never overwrite it.
        let mut claimed = ctx.claimed.lock().unwrap();
        let free = (1..10_000usize).map(|i| naming::with_index(&final_name, i)).find(|n| {
            let p = Paths::new(dir, n);
            !claimed.contains(&claim_key(dir, n)) && !p.target.exists() && !p.part.exists()
        });
        final_name = free.ok_or_else(|| Fail::disk("could not find a free file name"))?;
        claimed.insert(claim_key(dir, &final_name));
    }
    let target = dir.join(&final_name);
    rename_with_retry(&paths.part, &target)
        .map_err(|e| Fail::disk(format!("could not rename {} to {}: {e}", paths.part.display(), target.display())))?;
    Ok(final_name)
}

// ---- connections ---------------------------------------------------------------------------

/// One connection of a file: holds the server's permit and counts in `FileProgress::workers`.
struct Conn {
    permit: HostPermit,
    fp: Arc<FileProgress>,
    counted: bool,
}

impl Conn {
    fn new(permit: HostPermit, fp: Arc<FileProgress>) -> Conn {
        fp.workers.fetch_add(1, SeqCst);
        Conn { permit, fp, counted: true }
    }
    /// Leaves when the file has more connections than wanted. True if this one goes.
    fn retire_if_over(&mut self, target: usize) -> bool {
        let gone = self.fp.workers.try_update(SeqCst, SeqCst, |w| (w > target).then(|| w - 1)).is_ok();
        if gone {
            self.counted = false;
        }
        gone
    }
}

impl Drop for Conn {
    fn drop(&mut self) {
        if self.counted {
            self.fp.workers.fetch_sub(1, SeqCst);
        }
    }
}

/// Counts a connection as receiving data while it lives.
struct Streaming<'a> {
    fp: &'a FileProgress,
    file: Option<&'a AtomicUsize>,
}

impl<'a> Streaming<'a> {
    fn new(fp: &'a FileProgress, file: Option<&'a AtomicUsize>) -> Self {
        fp.conns.fetch_add(1, SeqCst);
        if let Some(f) = file {
            f.fetch_add(1, SeqCst);
        }
        Streaming { fp, file }
    }
}

impl Drop for Streaming<'_> {
    fn drop(&mut self) {
        self.fp.conns.fetch_sub(1, SeqCst);
        if let Some(f) = self.file {
            f.fetch_sub(1, SeqCst);
        }
    }
}

// ---- single stream (no byte ranges, small file, or unknown size) ---------------------------

/// A download of unknown size looks at the free space after every so many bytes, and stops at the rest.
const CHECK_SPACE_EVERY: u64 = 32 * 1024 * 1024;
const KEEP_FREE: u64 = 300 * 1024 * 1024;

#[allow(clippy::too_many_arguments)]
async fn run_single(
    ctx: &Arc<Ctx>,
    fp: &Arc<FileProgress>,
    conn: Conn,
    mut resp: Response,
    file: File,
    size: Option<u64>,
    paths: Paths,
    name: String,
    decrypt: Option<&Decrypt>,
    verify: Option<Verify>,
    mut cancel: watch::Receiver<bool>,
) -> Outcome {
    let started = Instant::now();
    fp.received.store(0, Relaxed);
    fp.max_conns.store(1, Relaxed);
    fp.set_phase(Phase::Downloading);
    ctx.wake.notify_one();
    let file = Arc::new(file);
    let mut buf: Vec<u8> = Vec::with_capacity(BUF_SIZE);
    let mut written = 0u64;
    let mut received = 0u64;
    let mut checked = 0u64;
    let streaming = Streaming::new(fp, None);
    let result: Result<(), Fail> = loop {
        let next = tokio::select! {
            biased;
            _ = cancel.wait_for(|v| *v) => break Err(Fail::cancelled()),
            r = tokio::time::timeout(STALL_LONG, resp.chunk()) => r,
        };
        let bytes = match next {
            Err(_) => break Err(Fail::retry("connection stalled (no data for 60 s)")),
            Ok(Err(e)) => break Err(classify(&e)),
            Ok(Ok(None)) => break Ok(()),
            Ok(Ok(Some(b))) => b,
        };
        ctx.stats.net_bytes.fetch_add(bytes.len() as u64, Relaxed);
        received += bytes.len() as u64;
        if size.is_some_and(|s| received > s) {
            break Err(Fail::retry("the server sent more data than it announced"));
        }
        fp.received.fetch_add(bytes.len() as u64, Relaxed);
        buf.extend_from_slice(&bytes);
        if buf.len() >= BUF_SIZE {
            if let Err(f) = write_buf(&file, &mut buf, &mut written, decrypt).await {
                break Err(f);
            }
            // The server did not say how much it is: it may never end.
            if size.is_none() && written >= checked + CHECK_SPACE_EVERY {
                checked = written;
                let free = paths.part.parent().and_then(platform::free_space);
                if free.is_some_and(|free| free < KEEP_FREE) {
                    break Err(Fail::disk("not enough free disk space".to_string()));
                }
            }
        }
    };
    drop(streaming);
    drop(resp);
    drop(conn);
    let result = match result {
        Ok(()) => match write_buf(&file, &mut buf, &mut written, decrypt).await {
            Ok(()) => match size {
                Some(s) if written != s => Err(Fail::retry(format!(
                    "the download ended early ({} of {})",
                    fmt_bytes(written),
                    fmt_bytes(s)
                ))),
                _ => Ok(()),
            },
            Err(f) => Err(f),
        },
        Err(f) => Err(f),
    };
    match result {
        Ok(()) => {
            fp.set_phase(Phase::Finishing);
            match Arc::try_unwrap(file) {
                Ok(file) => finish(ctx, file, written, paths, name, verify, started).await,
                Err(_) => Outcome::Failed { msg: "internal error: file still in use".into() },
            }
        }
        Err(f) => {
            // A single stream can't be continued later: drop the partial file.
            drop(file);
            let _ = std::fs::remove_file(&paths.part);
            f.into_outcome(false)
        }
    }
}

// ---- several connections -------------------------------------------------------------------

/// A piece of the file. Bytes `[start, done)` are on disk, `[done, pos)` are received but still
/// buffered by the connection working on it, `[pos, end]` are still to fetch.
struct Seg {
    pos: u64,
    done: u64,
    end: u64,
    busy: bool,
    /// Last byte asked for by the owner's request in flight, if any.
    req_end: Option<u64>,
    /// Where and when that request started (for its speed).
    req_from: u64,
    req_at: Instant,
    /// Where it was when the connections were last compared, how often it was far slower than the
    /// others since, and that its connection is to be replaced.
    seen_pos: u64,
    lame: u32,
    replace: bool,
}

impl Seg {
    fn new(pos: u64, end: u64) -> Seg {
        Seg { pos, done: pos, end, busy: false, req_end: None, req_from: pos, req_at: Instant::now(), seen_pos: pos, lame: 0, replace: false }
    }
}

#[derive(Default)]
struct Speed {
    /// Speed of one connection (bytes/s), averaged over recent requests.
    rate: f64,
    /// Time from sending a request to its answer (s), averaged.
    ttfb: f64,
}

struct FileCtx {
    /// The link as given (asked again when the download address expires).
    url: Url,
    /// Where range requests go (the link, or its plugin's download, after redirects).
    addr: Mutex<Addr>,
    /// The download comes from a plugin: renewing the address means asking the plugin again.
    plugin: bool,
    /// Never keep a redirect's target: every request starts at the plugin's address.
    no_pin: bool,
    /// Connection group (instead of `host`) and its most connections.
    group: Option<(String, usize)>,
    /// Ask the plugins again when the address expires (see `Source::relink`).
    relink: bool,
    /// Largest request (`Direct::max_chunk`).
    max_chunk: Option<u64>,
    /// Smallest request (`Direct::min_chunk`), except at the end of a piece.
    min_chunk: Option<u64>,
    /// `Direct::page_check`.
    page_check: Option<PageCheck>,
    decrypt: Option<Decrypt>,
    host: String,
    size: u64,
    file: Arc<File>,
    segs: Mutex<Vec<Seg>>,
    /// Tells every connection of this file to stop (user stop or disk error).
    abort: watch::Sender<bool>,
    /// Connections receiving data.
    streaming: AtomicUsize,
    /// Bytes written during this attempt.
    written: AtomicU64,
    fatal: Mutex<Option<Fail>>,
    last_err: Mutex<Option<Fail>>,
    /// When a connection last gave up.
    last_failure: Mutex<Option<Instant>>,
    ranges_broken: AtomicBool,
    started: Instant,
    /// When any connection last received data (ms after `started`).
    last_data_ms: AtomicU64,
    speed: Mutex<Speed>,
    renewed_at: tokio::sync::Mutex<Option<Instant>>,
    fp: Arc<FileProgress>,
    stats: Arc<Stats>,
    network: Arc<Network>,
    /// Connections over the target leave in the middle of a request.
    gives_way: bool,
    /// Requests planned so far (for `STAGGER`).
    planned: AtomicUsize,
}

/// How a connection starts: with the probe's answer, or with a piece to request.
enum Start {
    Probe { idx: usize, resp: Response, sent: Instant, last: u64 },
    Piece(usize),
}

#[allow(clippy::too_many_arguments)]
async fn run_segmented(
    job: &mut Job,
    ctx: &Arc<Ctx>,
    fp: &Arc<FileProgress>,
    conn: Conn,
    probe: Probe,
    src: &Source,
    file: File,
    size: u64,
    resume: Option<Vec<[u64; 2]>>,
    paths: Paths,
    name: String,
    v: Validators,
    cancel: watch::Receiver<bool>,
) -> Outcome {
    let started = Instant::now();
    // Later requests go straight to where the probe was redirected, unless the plugin says the
    // redirect must be followed every time.
    let final_url = if src.no_pin { src.addr.url.clone() } else { probe.resp.url().clone() };
    let mut segs: Vec<Seg> = match &resume {
        Some(rem) => rem.iter().map(|r| Seg::new(r[0], r[1])).collect(),
        None => vec![Seg::new(0, size - 1)],
    };
    let have = size - segs.iter().map(|s| s.end - s.pos + 1).sum::<u64>();
    let start = if resume.is_none() {
        // A fresh download keeps the probe's answer: it is the start of the file. Its request is
        // not marked as in flight, so the connections opened next can take over part of it
        // right away (the probe connection then stops early): otherwise its 4 MiB would be the
        // slowest part of a file that many connections share.
        let last = probe.last.unwrap_or(size - 1).min(size - 1);
        segs[0].busy = true;
        Start::Probe { idx: 0, resp: probe.resp, sent: probe.sent, last }
    } else {
        drop(probe.resp);
        let _ = ctx.log.send(format!("[resume] {name}  continuing at {} of {}", fmt_bytes(have), fmt_bytes(size)));
        let first = segs.iter().position(|s| s.pos <= s.end).unwrap_or(0);
        segs[first].busy = true;
        Start::Piece(first)
    };
    fp.received.store(have, Relaxed);
    fp.max_conns.store(src.max_conns.map_or(MAX_CONNS_PER_FILE, |n| n.clamp(1, MAX_CONNS_PER_FILE)), Relaxed);
    fp.set_phase(Phase::Downloading);
    ctx.wake.notify_one();

    let (abort, _) = watch::channel(false);
    let fc = Arc::new(FileCtx {
        url: job.url.clone(),
        addr: Mutex::new(Addr { url: final_url, ..src.addr.clone() }),
        plugin: src.plugin,
        no_pin: src.no_pin,
        group: src.group.clone(),
        relink: src.relink,
        max_chunk: src.max_chunk,
        min_chunk: src.min_chunk,
        page_check: src.page_check.clone(),
        decrypt: src.decrypt.clone(),
        host: job.host.clone(),
        size,
        file: Arc::new(file),
        segs: Mutex::new(segs),
        abort,
        streaming: AtomicUsize::new(0),
        written: AtomicU64::new(0),
        fatal: Mutex::new(None),
        last_err: Mutex::new(None),
        last_failure: Mutex::new(None),
        ranges_broken: AtomicBool::new(false),
        started,
        last_data_ms: AtomicU64::new(0),
        speed: Mutex::new(Speed::default()),
        renewed_at: tokio::sync::Mutex::new(None),
        fp: fp.clone(),
        stats: ctx.stats.clone(),
        network: ctx.network.clone(),
        gives_way: ctx.hosts.in_order(),
        planned: AtomicUsize::new(0),
    });
    let meta_base = Meta {
        v: 1,
        url: link_id(&job.url),
        size,
        etag: v.etag,
        last_modified: v.last_modified,
        remaining: Vec::new(),
        source: Some(src.source_name()),
    };

    // Stop this file's connections when the user stops it.
    let forward_cancel = {
        let fc = fc.clone();
        let mut cancel = cancel.clone();
        tokio::spawn(async move {
            if cancel.wait_for(|v| *v).await.is_ok() {
                fc.abort.send_replace(true);
            }
        })
    };
    let (stop_cp, mut stop_cp_rx) = watch::channel(false);
    let checkpointer = {
        let fc = fc.clone();
        let meta_path = paths.meta.clone();
        let base = meta_base.clone();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = tokio::time::sleep(CHECKPOINT_EVERY) => {}
                    _ = stop_cp_rx.wait_for(|v| *v) => break,
                }
                let _ = checkpoint(&fc, &meta_path, &base).await;
            }
        })
    };
    let mut workers = JoinSet::new();
    workers.spawn(worker(fc.clone(), ctx.clone(), conn, start));
    let mut tick = tokio::time::interval(SPAWN_CHECK_EVERY);
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    let (mut compared, mut replaced, mut replace_after) = (Instant::now(), None::<Instant>, REPLACE_EVERY);
    loop {
        tokio::select! {
            r = workers.join_next() => match r {
                None => break, // every connection has finished or given up
                Some(Err(e)) => fc.set_fatal(Fail::disk(format!("internal error: {e}"))),
                Some(Ok(())) => {}
            },
            _ = tick.tick() => {
                fc.spawn_more(ctx, &mut workers);
                if compared.elapsed() >= COMPARE_EVERY {
                    compared = Instant::now();
                    if fc.compare(replaced.is_none_or(|t| t.elapsed() >= replace_after)) {
                        if replaced.is_some() {
                            replace_after = (replace_after * 2).min(REPLACE_EVERY * 16);
                        }
                        replaced = Some(compared);
                    }
                }
            }
        }
    }
    let _ = stop_cp.send(true);
    let _ = checkpointer.await;
    forward_cancel.abort();
    let _ = forward_cancel.await;

    if fc.remaining().is_empty() {
        fp.set_phase(Phase::Finishing);
        let file = Arc::try_unwrap(fc).ok().and_then(|fc| Arc::try_unwrap(fc.file).ok());
        return match file {
            Some(file) => finish(ctx, file, size, paths, name, src.verify.clone(), started).await,
            None => Outcome::Failed { msg: "internal error: file still in use".into() },
        };
    }
    // Save progress so the next attempt continues from here.
    let _ = checkpoint(&fc, &paths.meta, &meta_base).await;
    if let Some(f) = fc.fatal.lock().unwrap().take() {
        return match f.kind {
            Kind::Wait | Kind::Retry => f.into_outcome(true),
            _ => Outcome::Failed { msg: f.msg },
        };
    }
    if *cancel.borrow() {
        return Outcome::Paused;
    }
    if fc.ranges_broken.load(SeqCst) {
        if !job.asked_again && size - fc.remaining().iter().map(|r| r[1] - r[0] + 1).sum::<u64>() >= LARGE_PARTIAL {
            job.asked_again = true;
            return Fail::new(Kind::NoRanges, "the server ignored the byte range").into_outcome(true);
        }
        job.no_ranges = true;
        return Outcome::Retry {
            msg: "the server does not handle split downloads properly; restarting with one connection".into(),
            progressed: true,
            busy: false,
            retry_after: Some(Duration::ZERO),
        };
    }
    let err = fc.last_err.lock().unwrap().take().unwrap_or_else(|| Fail::retry("the download was interrupted"));
    Outcome::Retry {
        msg: err.msg,
        progressed: fc.written.load(Relaxed) > 0,
        busy: err.kind == Kind::Busy,
        retry_after: err.retry_after,
    }
}

/// Writes the resume information: flushes the data first so the saved state never claims
/// bytes that aren't on disk.
async fn checkpoint(fc: &Arc<FileCtx>, meta_path: &Path, base: &Meta) -> io::Result<()> {
    let mut meta = base.clone();
    meta.remaining = fc.remaining();
    let file = fc.file.clone();
    let path = meta_path.to_path_buf();
    tokio::task::spawn_blocking(move || {
        file.sync_data()?;
        write_meta(&path, &meta)
    })
    .await
    .unwrap_or_else(|e| Err(io::Error::other(e)))
}

/// One connection: downloads its piece request by request, then takes more work, until there
/// is none left, the file needs fewer connections, or it fails too often.
async fn worker(fc: Arc<FileCtx>, ctx: Arc<Ctx>, mut conn: Conn, start: Start) {
    let mut abort = fc.abort.subscribe();
    let mut buf: Vec<u8> = Vec::with_capacity(BUF_SIZE);
    let mut errors = 0u32;
    let mut failed = false;
    let (mut idx, mut probe) = match start {
        Start::Probe { idx, resp, sent, last } => (Some(idx), Some((resp, sent, last))),
        Start::Piece(idx) => (Some(idx), None),
    };
    loop {
        if *abort.borrow() {
            break;
        }
        let mut progressed = 0;
        let (i, result) = if let Some((mut resp, sent, last)) = probe.take() {
            let i = idx.unwrap_or(0);
            let r = fc.stream(i, &mut resp, 0, last, sent, &mut buf, &mut abort).await;
            fc.segs.lock().unwrap()[i].req_end = None;
            (i, r)
        } else {
            // Between requests: leave when the file has more connections than wanted.
            if conn.retire_if_over(fc.target()) {
                break;
            }
            let i = match idx.filter(|&i| fc.owns_work(i)) {
                Some(i) => i,
                None => {
                    if let Some(i) = idx.take() {
                        fc.release(i);
                    }
                    match fc.claim() {
                        Some(i) => {
                            idx = Some(i);
                            i
                        }
                        None => break, // nothing left to do
                    }
                }
            };
            let done_before = fc.done_of(i);
            let r = fc.fetch(&ctx, i, &mut conn, &mut buf, &mut abort).await;
            let r = match r {
                Ok(()) => {
                    errors = 0;
                    continue;
                }
                r => r,
            };
            progressed = fc.done_of(i).saturating_sub(done_before);
            if progressed > 0 {
                errors = 0;
            }
            (i, r)
        };
        let f = match result {
            Ok(()) => {
                errors = 0;
                continue;
            }
            Err(f) => f,
        };
        // Let other connections take this piece while this one waits.
        fc.release(i);
        idx = None;
        let wait = match f.kind {
            Kind::Cancelled => break,
            Kind::Over => {
                conn.counted = false;
                break;
            }
            // A new connection at once: the work is there, and this one was dropped.
            Kind::Lame => {
                fc.stats.replaced.fetch_add(1, Relaxed);
                Some(Duration::ZERO)
            }
            Kind::Quiet => {
                fc.stats.replaced.fetch_add(1, Relaxed);
                fc.note_error(f);
                let silent = fc.silent_for() >= QUIET_IS_FAILURE;
                errors += u32::from(silent);
                (!silent).then_some(Duration::ZERO)
            }
            // The server asks to wait (CDN 429): the whole file waits.
            Kind::Wait => {
                fc.set_fatal(f);
                break;
            }
            Kind::Disk => {
                fc.set_fatal(f);
                break;
            }
            Kind::NoRanges => {
                fc.ranges_broken.store(true, SeqCst);
                fc.note_error(f);
                failed = true;
                break;
            }
            Kind::Busy => {
                let limit = conn.permit.refused();
                let after = f.retry_after;
                fc.note_error(f);
                // (With a list in order the server's limit is known now, and no more are opened.)
                if limit && ctx.hosts.in_order() {
                    break;
                }
                // The server limits connections: leave the work to the ones it accepts.
                if limit || fc.streaming.load(SeqCst) > 0 {
                    failed = true;
                    break;
                }
                errors += 1;
                after
            }
            Kind::Retry | Kind::Fatal => {
                errors += 1;
                let after = f.retry_after;
                fc.note_error(f);
                after.or((progressed >= GOOD_START).then_some(Duration::ZERO))
            }
        };
        if errors > WORKER_RETRIES {
            failed = true;
            break;
        }
        let wait = wait.unwrap_or_else(|| Duration::from_secs(1 << (errors.max(1) - 1).min(3)));
        let stop = tokio::select! {
            _ = tokio::time::sleep(wait) => false,
            _ = abort.wait_for(|v| *v) => true,
        };
        if stop {
            break;
        }
    }
    if let Some(i) = idx {
        fc.release(i);
    }
    if failed {
        *fc.last_failure.lock().unwrap() = Some(Instant::now());
    }
}

/// The part of a piece nobody has asked for yet starts here.
fn unrequested_from(s: &Seg) -> u64 {
    s.req_end.map_or(s.pos, |r| r.saturating_add(1).max(s.pos))
}

impl FileCtx {
    fn set_fatal(&self, f: Fail) {
        let mut fatal = self.fatal.lock().unwrap();
        if fatal.is_none() {
            *fatal = Some(f);
        }
        self.abort.send_replace(true);
    }

    fn note_error(&self, f: Fail) {
        *self.last_err.lock().unwrap() = Some(f);
    }

    /// Connections this file should use now.
    fn target(&self) -> usize {
        let max = self.fp.max_conns.load(Relaxed).max(1);
        self.fp.target_conns.load(Relaxed).clamp(1, max)
    }

    fn done_of(&self, idx: usize) -> u64 {
        self.segs.lock().unwrap()[idx].done
    }

    fn owns_work(&self, idx: usize) -> bool {
        let segs = self.segs.lock().unwrap();
        let s = &segs[idx];
        s.busy && s.pos <= s.end
    }

    /// Picks work for a connection that has none: a piece nobody works on, else the second
    /// half of the biggest part nobody has asked for yet, else (at the very end) half of a
    /// request that would still take long. With `take`, the work is assigned (a split creates
    /// a new piece); otherwise this only checks whether there is any.
    fn find_work(&self, segs: &mut Vec<Seg>, take: bool) -> Option<usize> {
        let free = segs
            .iter()
            .enumerate()
            .filter(|(_, s)| !s.busy && s.pos <= s.end)
            .min_by_key(|(_, s)| s.pos)
            .map(|(i, _)| i);
        if let Some(i) = free {
            if take {
                segs[i].busy = true;
                segs[i].req_end = None;
            }
            return Some(i);
        }
        if self.ranges_broken.load(SeqCst) {
            return None;
        }
        // Halve a piece's remaining work, but only give away what its owner has not asked for
        // yet: the piece where that gives the newcomer the most.
        let tail = segs
            .iter()
            .enumerate()
            .filter(|(_, s)| s.busy && s.pos <= s.end && s.end - s.pos + 1 >= 2 * MIN_SPLIT)
            .filter_map(|(i, s)| {
                let from = unrequested_from(s);
                let mut mid = from.max(s.pos + (s.end - s.pos + 1) / 2);
                if mid - from < MIN_SPLIT {
                    // The owner would keep a sliver past its request: give it away too.
                    mid = from;
                }
                (mid <= s.end).then(|| (i, mid, s.end - mid + 1))
            })
            .max_by_key(|&(_, _, gives)| gives);
        if let Some((i, mid, gives)) = tail {
            if gives >= MIN_SPLIT {
                return Some(if take { split(segs, i, mid) } else { i });
            }
        }
        let now = Instant::now();
        let slow = segs
            .iter()
            .enumerate()
            .filter_map(|(i, s)| {
                let req_end = s.req_end?;
                if !s.busy || s.pos > s.end {
                    return None;
                }
                let last = req_end.min(s.end);
                if s.pos > last {
                    return None;
                }
                let left = last - s.pos + 1;
                let elapsed = now.saturating_duration_since(s.req_at).as_secs_f64();
                if left < 2 * TAIL_SPLIT || elapsed < 1.0 {
                    return None;
                }
                let rate = (s.pos - s.req_from) as f64 / elapsed;
                let eta = if rate > 0.0 { left as f64 / rate } else { f64::INFINITY };
                (eta > TAIL_STEAL_ETA).then_some((i, left, eta, rate))
            })
            .max_by(|a, b| a.2.total_cmp(&b.2));
        let (i, left, _, rate) = slow?;
        // Its connection keeps what it can do while the other one does the rest.
        let usual = self.speed.lock().unwrap().rate.max(rate).max(1.0);
        let keeps = ((left as f64 * rate / (rate + usual)) as u64).max(TAIL_SPLIT);
        Some(if take { split(segs, i, segs[i].pos + keeps) } else { i })
    }

    /// Looks for a connection that is far slower than the others. True: one is replaced (only with
    /// `may`).
    fn compare(&self, may: bool) -> bool {
        let mut segs = self.segs.lock().unwrap();
        // (Those whose request ran the whole time.)
        let ran = |s: &Seg| s.busy && s.req_end.is_some() && s.req_at.elapsed() >= COMPARE_EVERY && s.pos <= s.end;
        let mut came: Vec<u64> = segs.iter().filter(|s| ran(s)).map(|s| s.pos - s.seen_pos.min(s.pos)).collect();
        came.sort_unstable();
        let middle = if came.len() >= 2 { came[came.len() / 2] } else { 0 };
        let mut worst = None;
        for (i, s) in segs.iter_mut().enumerate() {
            let got = s.pos - s.seen_pos.min(s.pos);
            s.lame = if middle >= MIN_SPLIT / 4 && ran(s) && (got as f64) < middle as f64 * LAME_SHARE { s.lame + 1 } else { 0 };
            s.seen_pos = s.pos;
            if s.lame >= 2 && worst.is_none_or(|(_, least)| got < least) {
                worst = Some((i, got));
            }
        }
        let Some((i, _)) = worst.filter(|_| may) else { return false };
        segs[i].lame = 0;
        segs[i].replace = true;
        true
    }

    /// How long no connection of this file has received anything.
    fn silent_for(&self) -> Duration {
        self.started.elapsed().saturating_sub(Duration::from_millis(self.last_data_ms.load(Relaxed)))
    }

    /// How long a connection may send nothing (`QUIET`).
    fn quiet_limit(&self) -> Duration {
        self.silent_for().clamp(QUIET, QUIET_MAX)
    }

    /// How long the server may take to answer.
    fn answer_limit(&self) -> Duration {
        let usual = Duration::from_secs_f64(self.speed.lock().unwrap().ttfb * ANSWER_TTFBS);
        usual.max(ANSWER_MIN).max(self.silent_for().min(QUIET_MAX)).min(STALL_LONG)
    }

    fn claim(&self) -> Option<usize> {
        if *self.abort.borrow() {
            return None;
        }
        let mut segs = self.segs.lock().unwrap();
        self.find_work(&mut segs, true)
    }

    /// Opens more connections while the file has fewer than wanted, work to give them, and the
    /// server has room.
    fn spawn_more(self: &Arc<Self>, ctx: &Arc<Ctx>, workers: &mut JoinSet<()>) {
        if *self.abort.borrow() || self.ranges_broken.load(SeqCst) {
            return;
        }
        if self.last_failure.lock().unwrap().is_some_and(|t| t.elapsed() < RESPAWN_AFTER_FAILURE) {
            return;
        }
        let target = self.target();
        while self.fp.workers.load(SeqCst) < target {
            let permit = match &self.group {
                Some((g, cap)) => ctx.hosts.try_acquire_capped(g, *cap),
                None => ctx.hosts.try_acquire_for(&self.host, self.fp.id),
            };
            let Some(permit) = permit else { break };
            let Some(idx) = self.claim() else { break };
            let conn = Conn::new(permit, self.fp.clone());
            workers.spawn(worker(self.clone(), ctx.clone(), conn, Start::Piece(idx)));
        }
    }

    /// Gives a piece back. Anything received but not written is fetched again later.
    fn release(&self, idx: usize) {
        let mut segs = self.segs.lock().unwrap();
        let s = &mut segs[idx];
        s.pos = s.done;
        s.busy = false;
        s.req_end = None;
        s.replace = false;
        s.lame = 0;
        s.seen_pos = s.pos;
    }

    /// Byte ranges not yet on disk.
    fn remaining(&self) -> Vec<[u64; 2]> {
        let segs = self.segs.lock().unwrap();
        let mut v: Vec<[u64; 2]> = segs.iter().filter(|s| s.done <= s.end).map(|s| [s.done, s.end]).collect();
        v.sort_by_key(|r| r[0]);
        v
    }

    fn chunk_size(&self) -> u64 {
        let sp = self.speed.lock().unwrap();
        let nth = self.planned.fetch_add(1, Relaxed);
        let stagger = STAGGER[nth % STAGGER.len()];
        let chunk = if sp.rate <= 0.0 {
            (FIRST_CHUNK as f64 * stagger) as u64
        } else {
            let secs = (sp.ttfb * CHUNK_SECS_PER_TTFB).clamp(CHUNK_SECS_MIN, CHUNK_SECS_MAX);
            ((sp.rate * secs * stagger) as u64).clamp(MIN_CHUNK, MAX_CHUNK)
        };
        let chunk = chunk.max(self.min_chunk.unwrap_or(0));
        self.max_chunk.map_or(chunk, |m| chunk.min(m))
    }

    fn note_speed(&self, ttfb: Duration, bytes: u64, took: Duration) {
        let secs = took.as_secs_f64().max(0.05);
        if bytes < 256 * 1024 {
            return;
        }
        let rate = bytes as f64 / secs;
        let t = ttfb.as_secs_f64();
        let mut sp = self.speed.lock().unwrap();
        sp.rate = if sp.rate == 0.0 { rate } else { sp.rate * 0.7 + rate * 0.3 };
        sp.ttfb = if sp.ttfb == 0.0 { t } else { sp.ttfb * 0.7 + t * 0.3 };
    }

    fn touch(&self) {
        self.last_data_ms.store(self.started.elapsed().as_millis() as u64, Relaxed);
    }

    /// Decides the next request of piece `idx`: from its next byte, about CHUNK_SECS of data,
    /// but at most an equal share (per connection) of the work still to do, so that near the
    /// end of the file all connections finish together.
    fn plan_request(&self, idx: usize) -> Option<(u64, u64)> {
        // Shared among the connections the file is about to have, not only those open so far
        // (while they are being opened, a request sized for the few already there would take
        // whole pieces that the next ones need to split). The work still to do includes what
        // the others have asked for and not received yet: each connection should end up with
        // about the same amount left. (Counting only the unrequested work made the last
        // connections opened ask for half of their piece, then for the other half.)
        let workers = self.fp.workers.load(Relaxed).max(self.target()).max(1) as u64;
        let mut segs = self.segs.lock().unwrap();
        let left: u64 = segs.iter().filter(|s| s.pos <= s.end).map(|s| s.end - s.pos + 1).sum();
        // Hosts that limit requests (`min_chunk`) get big ones, even near the end of the file.
        let floor = self.min_chunk.unwrap_or(MIN_CHUNK);
        let mut chunk = self.chunk_size().min(left.div_ceil(workers)).max(floor);
        if let Some(m) = self.max_chunk {
            chunk = chunk.min(m);
        }
        let s = &mut segs[idx];
        if s.pos > s.end {
            return None;
        }
        let mut last = s.pos.saturating_add(chunk - 1).min(s.end);
        // Don't leave a sliver for another request (unless that would go over `max_chunk`).
        if s.end - last < floor && self.max_chunk.is_none_or(|m| s.end - s.pos < m) {
            last = s.end;
        }
        s.req_end = Some(last);
        s.req_from = s.pos;
        s.req_at = Instant::now();
        s.seen_pos = s.pos;
        s.lame = 0;
        s.replace = false;
        Some((s.pos, last))
    }

    /// Requests the next part of piece `idx` and receives it.
    async fn fetch(
        &self,
        ctx: &Ctx,
        idx: usize,
        conn: &mut Conn,
        buf: &mut Vec<u8>,
        abort: &mut watch::Receiver<bool>,
    ) -> Result<(), Fail> {
        let Some((from, to)) = self.plan_request(idx) else { return Ok(()) };
        let sent = Instant::now();
        let mut renewed = false;
        let result = loop {
            let addr = self.addr.lock().unwrap().clone();
            let url = addr.url.clone();
            match self.request_range(ctx, &addr, from, to, abort).await {
                Ok(mut resp) => {
                    conn.permit.accepted();
                    break self.stream(idx, &mut resp, from, to, sent, buf, abort).await;
                }
                Err(Req::Gone(f)) => {
                    if !renewed {
                        match self.renew_url(ctx, &url, abort).await {
                            Ok(true) => {
                                renewed = true;
                                continue;
                            }
                            Ok(false) => {}
                            Err(e) => break Err(e),
                        }
                    }
                    // The address still works for the other connections: it's a connection limit.
                    break Err(if self.streaming.load(SeqCst) > 0 { Fail::new(Kind::Busy, f.msg) } else { f });
                }
                Err(Req::Fail(f)) => break Err(f),
            }
        };
        self.segs.lock().unwrap()[idx].req_end = None;
        result
    }

    /// Receives the answer to the request for `[from, to]` (sent at `sent`) into piece `idx`.
    #[allow(clippy::too_many_arguments)]
    async fn stream(
        &self,
        idx: usize,
        resp: &mut Response,
        from: u64,
        to: u64,
        sent: Instant,
        buf: &mut Vec<u8>,
        abort: &mut watch::Receiver<bool>,
    ) -> Result<(), Fail> {
        let ttfb = sent.elapsed();
        let _streaming = Streaming::new(&self.fp, Some(&self.streaming));
        let t = Instant::now();
        let got = self.receive(idx, resp, buf, from, to, abort).await?;
        self.note_speed(ttfb, got, t.elapsed());
        if got == 0 {
            return Err(Fail::retry("the server closed the connection without sending data"));
        }
        Ok(())
    }

    async fn request_range(
        &self,
        ctx: &Ctx,
        addr: &Addr,
        from: u64,
        to: u64,
        abort: &mut watch::Receiver<bool>,
    ) -> Result<Response, Req> {
        let resp = send_to(ctx, addr, Some(format!("bytes={from}-{to}")), abort, Some(self)).await.map_err(Req::Fail)?;
        let status = resp.status();
        if status == StatusCode::PARTIAL_CONTENT {
            return match parse_content_range(resp.headers()) {
                Some((first, _, total)) if first == from && total.is_none_or(|t| t == self.size) => Ok(resp),
                Some((_, _, Some(t))) if t != self.size => Err(Req::Fail(Fail::retry("the file on the server changed size"))),
                _ => Err(Req::Fail(Fail::new(Kind::NoRanges, "the server sent the wrong part of the file"))),
            };
        }
        let headers = resp.headers().clone();
        // A web page instead of the data (a quota page...): the plugin says what it means.
        if let Some(f) = check_page(self.page_check.as_ref(), resp, abort).await.map_err(Req::Fail)? {
            if matches!(f.kind, Kind::Fatal | Kind::Wait) {
                // Gone, or the host asks to wait: that ends the whole download.
                self.set_fatal(f);
                return Err(Req::Fail(Fail::cancelled()));
            }
            return Err(Req::Fail(f));
        }
        let msg = status_text(status);
        match status.as_u16() {
            200 => Err(Req::Fail(Fail::new(Kind::NoRanges, "the server ignored the byte range"))),
            401 | 403 | 404 | 410 => Err(Req::Gone(Fail::retry(msg))),
            // A plugin's address refused as invalid ("Invalid Presigned Token"): ask the plugin again.
            400 if self.plugin => Err(Req::Gone(Fail::retry(msg))),
            429 if self.group.is_some() => Err(Req::Fail(cdn_wait(&headers))),
            // The host's transfer quota: the whole file waits .
            509 if self.plugin => {
                self.set_fatal(quota_wait(&headers));
                Err(Req::Fail(Fail::cancelled()))
            }
            429 | 503 | 509 => Err(Req::Fail(Fail::new(Kind::Busy, msg).after(retry_after(&headers)))),
            // Other refusals while the server serves our other connections: a connection limit.
            400..=499 if status != StatusCode::RANGE_NOT_SATISFIABLE && self.streaming.load(SeqCst) > 0 => {
                Err(Req::Fail(Fail::new(Kind::Busy, msg)))
            }
            _ => Err(Req::Fail(Fail::retry(msg).after(retry_after(&headers)))),
        }
    }

    /// A request was refused as if its address had expired (common for the temporary download
    /// addresses that file hosts and CDNs redirect to): ask the original link again, or for a
    /// plugin's download, the plugin. True when there is a new address to use.
    async fn renew_url(&self, ctx: &Ctx, used: &Url, abort: &mut watch::Receiver<bool>) -> Result<bool, Fail> {
        let home = self.addr.lock().unwrap().clone();
        let ask_plugin = self.plugin && self.relink;
        if !ask_plugin && *used == home.home {
            return Ok(false); // the address was not redirected: nothing to renew here
        }
        let mut last = self.renewed_at.lock().await;
        if self.addr.lock().unwrap().url != *used {
            return Ok(true); // another connection just did it
        }
        if last.is_some_and(|t| t.elapsed() < RENEW_MIN_GAP) {
            return Ok(false);
        }
        *last = Some(Instant::now());
        let fresh = if ask_plugin {
            match resolve_source(ctx, &self.url, None, abort).await {
                Ok(Resolution::File(src)) => {
                    if src.size.is_some_and(|s| s != self.size) {
                        return Err(Fail::retry("the file on the server changed size"));
                    }
                    src.addr
                }
                Ok(Resolution::Links(_)) => return Err(Fail::retry("the link no longer leads to one file")),
                // The file is gone, or the host asks to wait: that ends the whole download.
                Err(f) if matches!(f.kind, Kind::Fatal | Kind::Wait) => {
                    self.set_fatal(f);
                    return Err(Fail::cancelled());
                }
                Err(f) => return Err(f),
            }
        } else {
            // Start again at the address we were given (with its headers), not where it led.
            Addr { url: home.home.clone(), ..home }
        };
        let resp = send_to(ctx, &fresh, Some("bytes=0-0".into()), abort, Some(self)).await?;
        let same_file = resp.status() == StatusCode::PARTIAL_CONTENT
            && parse_content_range(resp.headers()).is_some_and(|(_, _, t)| t == Some(self.size));
        let new = resp.url().clone();
        drop(resp);
        if same_file && (self.plugin || new != *used) {
            let url = if self.no_pin { fresh.url.clone() } else { new };
            *self.addr.lock().unwrap() = Addr { url, ..fresh };
            return Ok(true);
        }
        Ok(false)
    }

    /// Streams one answer into piece `idx`, starting at file offset `start`; the request asked
    /// for bytes up to `req_last`. Returns how many bytes of it were used.
    async fn receive(
        &self,
        idx: usize,
        r: &mut Response,
        buf: &mut Vec<u8>,
        start: u64,
        req_last: u64,
        abort: &mut watch::Receiver<bool>,
    ) -> Result<u64, Fail> {
        let mut offset = start; // file offset of buf[0]
        let mut used = 0u64;
        let mut last = Instant::now();
        let limit = self.quiet_limit();
        let result: Result<(), Fail> = loop {
            let next = tokio::select! {
                biased;
                _ = abort.wait_for(|v| *v) => break Err(Fail::cancelled()),
                c = tokio::time::timeout(Duration::from_secs(1), r.chunk()) => c,
            };
            let bytes = match next {
                Err(_) => {
                    if self.network.is_over(last, limit) {
                        break Err(Fail::new(Kind::Quiet, format!("connection stalled (no data for {} s)", last.elapsed().as_secs())));
                    }
                    continue;
                }
                Ok(Err(e)) => break Err(classify(&e)),
                Ok(Ok(None)) => break Ok(()),
                Ok(Ok(Some(b))) => b,
            };
            last = Instant::now();
            self.stats.net_bytes.fetch_add(bytes.len() as u64, Relaxed);
            self.touch();
            let (take, finished, replace) = {
                let mut segs = self.segs.lock().unwrap();
                let s = &mut segs[idx];
                let room = if s.pos <= s.end { s.end - s.pos + 1 } else { 0 };
                let take = room.min(bytes.len() as u64);
                s.pos += take;
                (take as usize, s.pos > s.end, s.replace)
            };
            if take > 0 {
                buf.extend_from_slice(&bytes[..take]);
                used += take as u64;
                self.fp.received.fetch_add(take as u64, Relaxed);
            }
            if finished {
                if take == bytes.len() && start + used == req_last + 1 {
                    // The whole request arrived: read its end so the connection is reused.
                    // (When another connection took over the rest of this piece, the answer
                    // still has data we don't need: the connection is dropped instead.)
                    let _ = tokio::time::timeout(Duration::from_millis(500), r.chunk()).await;
                }
                break Ok(());
            }
            // Another download gets its place, at once: requests are long.
            if self.gives_way && self.fp.workers.try_update(SeqCst, SeqCst, |w| (w > self.target()).then(|| w - 1)).is_ok() {
                break Err(Fail::new(Kind::Over, ""));
            }
            if replace {
                break Err(Fail::new(Kind::Lame, "the connection was far slower than the others"));
            }
            if buf.len() >= BUF_SIZE {
                if let Err(f) = self.flush(idx, buf, &mut offset).await {
                    break Err(f);
                }
            }
        };
        // Keep what arrived even when the connection failed.
        self.flush(idx, buf, &mut offset).await?;
        result.map(|()| used)
    }

    async fn flush(&self, idx: usize, buf: &mut Vec<u8>, offset: &mut u64) -> Result<(), Fail> {
        let n = buf.len() as u64;
        if n == 0 {
            return Ok(());
        }
        write_buf(&self.file, buf, offset, self.decrypt.as_ref()).await?;
        self.segs.lock().unwrap()[idx].done += n;
        self.written.fetch_add(n, Relaxed);
        Ok(())
    }
}

/// Splits piece `i` at `mid`: the original keeps `[.., mid)`, a new busy piece gets the rest.
fn split(segs: &mut Vec<Seg>, i: usize, mid: u64) -> usize {
    let end = segs[i].end;
    segs[i].end = mid - 1;
    let mut s = Seg::new(mid, end);
    s.busy = true;
    segs.push(s);
    segs.len() - 1
}

/// Why a range request failed.
enum Req {
    /// 401/403/404/410: maybe the download address expired.
    Gone(Fail),
    Fail(Fail),
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hm(k: header::HeaderName, v: &str) -> HeaderMap {
        let mut h = HeaderMap::new();
        h.insert(k, HeaderValue::from_str(v).unwrap());
        h
    }

    #[test]
    fn content_range() {
        let cr = |v: &str| parse_content_range(&hm(header::CONTENT_RANGE, v));
        assert_eq!(cr("bytes 0-99/100"), Some((0, 99, Some(100))));
        assert_eq!(cr("bytes 10-19/*"), Some((10, 19, None)));
        assert_eq!(cr("BYTES 5-5/6"), Some((5, 5, Some(6))));
        assert_eq!(cr("bytes */100"), None);
        assert_eq!(cr("bytes 9-3/100"), None);
        assert_eq!(cr("bytes 0-100/100"), None);
        assert_eq!(cr("items 0-1/2"), None);
    }

    /// Another server's certificate, or one nobody known has signed: a filter in between. (The
    /// texts are rustls's: `reqwest::Error` gives nothing else to tell them by.)
    #[test]
    #[cfg(not(windows))]
    fn a_blocking_filter_is_told_from_other_failures() {
        use rustls::{CertificateError, Error};
        assert!(is_blocked("invalid peer certificate: certificate not valid for name \"a.example\"; certificate is only valid for DnsName(\"*.filter.example\")"));
        assert!(is_blocked(&Error::InvalidCertificate(CertificateError::NotValidForName).to_string()));
        assert!(is_blocked(&Error::InvalidCertificate(CertificateError::UnknownIssuer).to_string()));
        // What a router makes for itself.
        assert!(is_blocked("invalid peer certificate: Other(OtherError(CaUsedAsEndEntity))"));
        assert!(!is_blocked(&Error::InvalidCertificate(CertificateError::Expired).to_string()));
        assert!(!is_blocked("invalid peer certificate: certificate expired: verification time 1 (UNIX), but certificate is not valid after 0 (1 seconds ago)"));
        assert!(!is_blocked("connection reset by peer"));
    }

    #[test]
    fn retry_after_header() {
        assert_eq!(retry_after(&hm(header::RETRY_AFTER, "7")), Some(Duration::from_secs(7)));
        assert_eq!(retry_after(&hm(header::RETRY_AFTER, "99999")), Some(Duration::from_secs(600)));
        assert_eq!(retry_after(&hm(header::RETRY_AFTER, "Wed, 21 Oct 2015 07:28:00 GMT")), None);
    }

    #[test]
    fn meta_validation() {
        let m = |rem: Vec<[u64; 2]>, etag: Option<&str>| Meta {
            v: 1,
            url: "u".into(),
            size: 100,
            etag: etag.map(String::from),
            last_modified: None,
            remaining: rem,
            source: None,
        };
        let v = |etag: Option<&str>| Validators { etag: etag.map(String::from), last_modified: None };
        assert!(meta_matches(&m(vec![[0, 9], [50, 99]], None), Some(100), &v(None)));
        assert!(meta_matches(&m(vec![], Some("\"a\"")), Some(100), &v(Some("\"a\""))));
        assert!(!meta_matches(&m(vec![], Some("\"a\"")), Some(100), &v(Some("\"b\""))));
        assert!(!meta_matches(&m(vec![], None), Some(99), &v(None)));
        assert!(!meta_matches(&m(vec![[0, 100]], None), Some(100), &v(None)));
        assert!(!meta_matches(&m(vec![[10, 20], [15, 30]], None), Some(100), &v(None)));
        assert!(!meta_matches(&m(vec![], None), None, &v(None)));
    }

    fn test_ctx(size: u64, segs: Vec<Seg>) -> FileCtx {
        let (abort, _) = watch::channel(false);
        let file = std::fs::OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(true)
            .open(std::env::temp_dir().join(format!("fastdl-seg-test-{}-{size}", std::process::id())))
            .unwrap();
        let url: Url = "http://example.com/f".parse().unwrap();
        FileCtx {
            url: url.clone(),
            addr: Mutex::new(Addr::plain(url)),
            plugin: false,
            no_pin: false,
            group: None,
            relink: true,
            max_chunk: None,
            min_chunk: None,
            page_check: None,
            decrypt: None,
            host: "example.com".into(),
            size,
            file: Arc::new(file),
            segs: Mutex::new(segs),
            abort,
            streaming: AtomicUsize::new(0),
            written: AtomicU64::new(0),
            fatal: Mutex::new(None),
            last_err: Mutex::new(None),
            last_failure: Mutex::new(None),
            ranges_broken: AtomicBool::new(false),
            started: Instant::now(),
            last_data_ms: AtomicU64::new(0),
            speed: Mutex::new(Speed::default()),
            renewed_at: tokio::sync::Mutex::new(None),
            fp: Arc::new(FileProgress::new(1, "f".into())),
            stats: Arc::new(Stats::default()),
            network: Arc::default(),
            gives_way: false,
            planned: AtomicUsize::new(0),
        }
    }

    const M: u64 = MIN_SPLIT;

    #[test]
    fn splits_only_the_part_nobody_asked_for() {
        // One piece of 64 MiB with a 4 MiB request in flight.
        let mut s = Seg::new(0, 64 * M - 1);
        s.busy = true;
        s.req_end = Some(4 * M - 1);
        let fc = test_ctx(64 * M, vec![s]);
        let i = fc.claim().unwrap();
        let segs = fc.segs.lock().unwrap();
        assert_eq!(i, 1);
        // The remaining 64 MiB are halved; the request in flight stays with its owner.
        assert_eq!(segs[0].end, 32 * M - 1);
        assert_eq!((segs[1].pos, segs[1].end), (32 * M, 64 * M - 1));
        assert!(segs[1].busy);
        drop(segs);
        // A piece whose unrequested rest is less than half: the newcomer gets all of that rest.
        let mut s = Seg::new(0, 10 * M - 1);
        s.busy = true;
        s.req_end = Some(8 * M - 1);
        let fc = test_ctx(10 * M, vec![s]);
        let i = fc.claim().unwrap();
        let segs = fc.segs.lock().unwrap();
        assert_eq!((segs[0].end, segs[i].pos, segs[i].end), (8 * M - 1, 8 * M, 10 * M - 1));
    }

    #[test]
    fn free_pieces_come_first_and_small_rests_are_not_split() {
        let mut a = Seg::new(0, 3 * M);
        a.busy = true;
        a.req_end = Some(3 * M); // all of it requested
        let b = Seg::new(10 * M, 11 * M); // nobody works on it
        let fc = test_ctx(20 * M, vec![a, b]);
        assert_eq!(fc.claim(), Some(1));
        // Now everything is requested (b's owner has 1 MiB, too small to halve) and the request
        // just started: no work.
        fc.segs.lock().unwrap()[1].req_end = Some(11 * M);
        assert_eq!(fc.claim(), None);
    }

    #[test]
    fn takes_over_half_of_a_slow_request() {
        let mut a = Seg::new(0, 40 * M - 1);
        a.busy = true;
        a.req_end = Some(40 * M - 1);
        a.req_from = 0;
        a.pos = M; // 1 MiB in 4 s: 39 MiB left would take ~156 s
        a.done = M;
        a.req_at = Instant::now() - Duration::from_secs(4);
        let fc = test_ctx(40 * M, vec![a]);
        let i = fc.claim().unwrap();
        let segs = fc.segs.lock().unwrap();
        let mid = M + 39 * M / 2;
        assert_eq!(segs[0].end, mid - 1);
        assert_eq!((segs[i].pos, segs[i].end), (mid, 40 * M - 1));
    }

    #[test]
    fn max_chunk_caps_every_request() {
        // A fast server that slows down requests over 10 MiB (YouTube): even the last request
        // stays under the cap instead of taking the sliver after it.
        let mut s = Seg::new(0, 20 * M + M / 2);
        s.busy = true;
        let mut fc = test_ctx(32 * M, vec![s]);
        fc.max_chunk = Some(10 * M);
        fc.fp.workers.store(1, Relaxed);
        fc.note_speed(Duration::from_millis(10), 30 * M, Duration::from_secs(1));
        assert_eq!(fc.chunk_size(), 10 * M);
        assert_eq!(fc.plan_request(0), Some((0, 10 * M - 1)));
        fc.segs.lock().unwrap()[0].pos = 10 * M;
        assert_eq!(fc.plan_request(0), Some((10 * M, 20 * M - 1)));
        fc.segs.lock().unwrap()[0].pos = 20 * M;
        assert_eq!(fc.plan_request(0), Some((20 * M, 20 * M + M / 2)));
    }

    #[test]
    fn min_chunk_sets_the_smallest_request() {
        // A host that counts requests (Dropbox shares: 16 MiB): requests stay at least that big,
        // even with a slow connection and near the end of the file (no sliver after them).
        let mut s = Seg::new(0, 40 * M - 1);
        s.busy = true;
        let mut fc = test_ctx(40 * M, vec![s]);
        fc.min_chunk = Some(16 * M);
        fc.fp.workers.store(8, Relaxed);
        fc.note_speed(Duration::from_millis(10), M, Duration::from_secs(1));
        assert_eq!(fc.plan_request(0), Some((0, 16 * M - 1)));
        fc.segs.lock().unwrap()[0].pos = 16 * M;
        // 24 MiB left: 16 MiB would leave 8 MiB (less than 16): the request takes it all.
        assert_eq!(fc.plan_request(0), Some((16 * M, 40 * M - 1)));
    }

    #[test]
    fn fast_requests_still_record_a_speed() {
        // A 4 MiB request that took 10 ms (a connection faster than ~84 MB/s) counts as 50 ms:
        // 80 MiB/s, so requests grow past FIRST_CHUNK.
        let fc = test_ctx(1024 * M, vec![Seg::new(0, 1024 * M - 1)]);
        assert_eq!(fc.chunk_size(), FIRST_CHUNK);
        fc.note_speed(Duration::from_millis(10), 4 * M, Duration::from_millis(10));
        assert_eq!(fc.chunk_size(), MAX_CHUNK);
        // Samples under 256 KiB are still ignored.
        let fc = test_ctx(1024 * M, vec![Seg::new(0, 1024 * M - 1)]);
        fc.note_speed(Duration::from_millis(10), 200 * 1024, Duration::from_millis(10));
        assert_eq!(fc.chunk_size(), FIRST_CHUNK);
    }

    #[test]
    fn requests_have_a_size_and_never_leave_a_sliver() {
        let mut s = Seg::new(0, 4 * M + M / 2);
        s.busy = true;
        let fc = test_ctx(8 * M, vec![s]);
        fc.fp.workers.store(1, Relaxed);
        // Unknown speed: first request is FIRST_CHUNK, but the rest would be < MIN_CHUNK.
        assert_eq!(fc.plan_request(0), Some((0, 4 * M + M / 2)));
        fc.note_speed(Duration::from_millis(10), 2 * M, Duration::from_secs(1));
        assert_eq!(fc.chunk_size(), 64 * M); // 2 MiB/s for 20 s, and the second of them is longer
        // Near the end, a request is at most an equal share of what is left.
        let mut s = Seg::new(0, 40 * M - 1);
        s.busy = true;
        let fc = test_ctx(40 * M, vec![s]);
        fc.note_speed(Duration::from_millis(10), 30 * M, Duration::from_secs(1));
        fc.fp.workers.store(8, Relaxed);
        assert_eq!(fc.plan_request(0), Some((0, 5 * M - 1)));
    }
}

/// A hoster plugin and a local server for tests. The plugin handles only
/// `http://127.0.0.1:48765/plugin/<id>/<what>` (each test uses its own `<id>`); the server
/// listens on port 48765 (127.0.0.1 and ::1), so these tests can't run while the e2e tests do.
#[cfg(test)]
pub(crate) mod testkit {
    use super::*;
    use std::collections::HashMap;
    use std::io::{BufRead, BufReader, Write};
    use std::net::{TcpListener, TcpStream};
    use std::sync::OnceLock;

    pub const PORT: u16 = 48765;
    pub const BASE: &str = "http://127.0.0.1:48765";

    /// Byte `i` of every test file.
    pub fn plain(i: u64) -> u8 {
        (i.wrapping_mul(31) ^ (i >> 9) ^ (i >> 17)) as u8
    }

    /// The test "encryption": XOR with a key stream that depends on the position in the file.
    pub fn key(i: u64) -> u8 {
        ((i.wrapping_mul(2_654_435_761) >> 13) ^ (i >> 20)) as u8
    }

    pub fn content(size: u64) -> Vec<u8> {
        (0..size).map(plain).collect()
    }

    /// A request the server received.
    #[derive(Clone, Debug)]
    pub struct Req {
        pub host: String,
        pub range: Option<String>,
        pub status: u16,
        pub x_test: bool,
        pub cookie: bool,
    }

    #[derive(Default)]
    struct State {
        reqs: HashMap<String, Vec<Req>>,
        resolves: HashMap<String, u32>,
        /// The download token that works now (`tok`), and the data answers given with token 1.
        token: HashMap<String, u32>,
        served: HashMap<String, u32>,
        /// One-use addresses handed out by `ticketed` links: id -> tickets issued / used.
        tickets: HashMap<String, u32>,
        used_tickets: std::collections::HashSet<(String, String)>,
        active: HashMap<String, usize>,
        max_active: HashMap<String, usize>,
        /// `verify` checks run, per id.
        verifies: HashMap<String, u32>,
        /// Answers given so far, per id (for `page`).
        answers: HashMap<String, u32>,
    }

    /// Longest page a `page_check` got (it should get at most 64 KB).
    pub static PAGE_SEEN: AtomicUsize = AtomicUsize::new(0);

    fn state() -> std::sync::MutexGuard<'static, State> {
        static S: OnceLock<Mutex<State>> = OnceLock::new();
        S.get_or_init(Default::default).lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn requests(id: &str) -> Vec<Req> {
        state().reqs.get(id).cloned().unwrap_or_default()
    }
    pub fn resolves(id: &str) -> u32 {
        state().resolves.get(id).copied().unwrap_or(0)
    }
    pub fn max_active(id: &str) -> usize {
        state().max_active.get(id).copied().unwrap_or(0)
    }
    pub fn verifies(id: &str) -> u32 {
        state().verifies.get(id).copied().unwrap_or(0)
    }

    /// Starts the server (once per test run).
    pub fn start() {
        static STARTED: OnceLock<()> = OnceLock::new();
        STARTED.get_or_init(|| {
            let v4 = TcpListener::bind(("127.0.0.1", PORT))
                .unwrap_or_else(|e| panic!("test server: port {PORT} is busy ({e}); are the e2e tests running?"));
            let mut listeners = vec![v4];
            if let Ok(v6) = TcpListener::bind(("::1", PORT)) {
                listeners.push(v6); // for "localhost", a second server name
            }
            for l in listeners {
                std::thread::spawn(move || {
                    for s in l.incoming().flatten() {
                        std::thread::spawn(move || {
                            let _ = handle(s);
                        });
                    }
                });
            }
        });
    }

    fn handle(s: TcpStream) -> io::Result<()> {
        s.set_read_timeout(Some(Duration::from_secs(30)))?;
        let mut r = BufReader::new(s.try_clone()?);
        let mut line = String::new();
        r.read_line(&mut line)?;
        let target = line.split_whitespace().nth(1).unwrap_or("/").to_string();
        let mut headers: HashMap<String, String> = HashMap::new();
        loop {
            let mut h = String::new();
            if r.read_line(&mut h)? == 0 || h.trim().is_empty() {
                break;
            }
            if let Some((k, v)) = h.split_once(':') {
                headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
            }
        }
        let url = Url::parse(&format!("http://x{target}")).unwrap();
        let q: HashMap<String, String> = url.query_pairs().into_owned().collect();
        let parts: Vec<&str> = url.path().trim_start_matches('/').split('/').collect();
        let (id, size) = match parts[..] {
            ["d", id, size] => (id.to_string(), size.parse::<u64>().unwrap_or(0)),
            _ => return respond(s, 404, &[], &[]),
        };
        let host = headers.get("host").cloned().unwrap_or_default();
        let range = headers.get("range").cloned();
        let note = |status: u16| {
            state().reqs.entry(id.clone()).or_default().push(Req {
                host: host.clone(),
                range: range.clone(),
                status,
                x_test: headers.contains_key("x-test"),
                cookie: headers.contains_key("cookie"),
            });
        };
        // `ticketed`: every request is redirected to a one-use address on localhost (like
        // Dropbox's temporary addresses, which refuse reuse); a reused one gets 403.
        if q.contains_key("ticketed") {
            note(302);
            let t = {
                let mut st = state();
                let c = st.tickets.entry(id.clone()).or_default();
                *c += 1;
                *c
            };
            let rest: Vec<String> = q.iter().filter(|(k, _)| *k != "ticketed").map(|(k, v)| format!("{k}={v}")).collect();
            let loc = format!("http://localhost:{PORT}/d/{id}/{size}?ticket={t}&{}", rest.join("&"));
            return respond(s, 302, &[("Location", loc)], &[]);
        }
        if let Some(t) = q.get("ticket") {
            if !state().used_tickets.insert((id.clone(), t.clone())) {
                note(403);
                return respond(s, 403, &[], b"this temporary address was used already");
            }
        }
        if let Some(to) = q.get("redir") {
            note(302);
            let rest: Vec<String> = q.iter().filter(|(k, _)| *k != "redir").map(|(k, v)| format!("{k}={v}")).collect();
            let loc = format!("http://{to}:{PORT}/d/{id}/{size}?{}", rest.join("&"));
            return respond(s, 302, &[("Location", loc)], &[]);
        }
        if let Some(tok) = q.get("tok").and_then(|t| t.parse::<u32>().ok()) {
            let mut st = state();
            let valid = *st.token.entry(id.clone()).or_insert(1);
            if tok != valid {
                drop(st);
                // `exp400`: like some CDNs ("Invalid Presigned Token").
                let code = if q.contains_key("exp400") { 400 } else { 403 };
                note(code);
                return respond(s, code, &[], b"expired");
            }
            if tok == 1 {
                let served = st.served.entry(id.clone()).or_insert(0);
                *served += 1;
                if q.get("expire").and_then(|k| k.parse::<u32>().ok()).is_some_and(|k| *served >= k) {
                    st.token.insert(id.clone(), 2); // this answer is the last one with token 1
                }
            }
        }
        // `page=quota|gone|other`: after `pageafter` answers with data (default 0), every
        // request gets a web page (100 KB) instead: a quota page, a "deleted" page, or another one.
        if let Some(kind) = q.get("page") {
            let after: u32 = q.get("pageafter").and_then(|v| v.parse().ok()).unwrap_or(0);
            let n = {
                let mut st = state();
                let c = st.answers.entry(id.clone()).or_default();
                *c += 1;
                *c
            };
            if n > after {
                note(200);
                let mut body = match kind.as_str() {
                    "quota" => "<html><title>Test host</title><p>QUOTA-PAGE</p>",
                    "gone" => "<html><title>Test host</title><p>GONE-PAGE</p>",
                    _ => "<html><title>Test host</title><p>some other page</p>",
                }
                .as_bytes()
                .to_vec();
                body.resize(body.len() + 100 * 1024, b' ');
                return respond(s, 200, &[("Content-Type", "text/html; charset=utf-8".to_string())], &body);
            }
        }
        // `r429`: every request gets 429 (a CDN asking to slow down).
        if q.contains_key("r429") {
            note(429);
            return respond(s, 429, &[("Retry-After", "7".to_string())], b"Too Many Requests");
        }
        // `full=<n>`: only answer number n comes without ranges.
        let full = q.get("full").and_then(|n| n.parse::<u32>().ok()).is_some_and(|n| {
            let mut st = state();
            let c = st.answers.entry(id.clone()).or_default();
            *c += 1;
            *c == n
        });
        let norange = full || q.contains_key("norange");
        let (from, to, status) = match range.as_deref().and_then(|r| r.strip_prefix("bytes=")) {
            Some(r) if !norange => {
                let (a, b) = r.split_once('-').unwrap();
                let a: u64 = a.parse().unwrap();
                let b: u64 = if b.is_empty() { size - 1 } else { b.parse::<u64>().unwrap().min(size - 1) };
                (a, b, 206)
            }
            _ => (0, size.saturating_sub(1), 200),
        };
        note(status);
        let mut hs = vec![("Content-Type", "application/octet-stream".to_string())];
        if !norange {
            hs.push(("Accept-Ranges", "bytes".into()));
        }
        if status == 206 {
            hs.push(("Content-Range", format!("bytes {from}-{to}/{size}")));
        }
        let len = if size == 0 { 0 } else { to - from + 1 };
        hs.push(("Content-Length", len.to_string()));
        let mut s = s;
        write_head(&mut s, status, &hs)?;
        // Connections in flight, per id and (`gname`) per group of ids.
        let counters: Vec<String> = std::iter::once(id.clone()).chain(q.get("gname").map(|g| format!("group:{g}"))).collect();
        {
            let mut st = state();
            for c in &counters {
                let a = st.active.entry(c.clone()).or_insert(0);
                *a += 1;
                let now = *a;
                let m = st.max_active.entry(c.clone()).or_insert(0);
                *m = (*m).max(now);
            }
        }
        let enc = q.contains_key("enc");
        let throttle: u64 = q.get("throttle").and_then(|t| t.parse().ok()).unwrap_or(0);
        let started = Instant::now();
        let mut pos = from;
        let mut result = Ok(());
        while len > 0 && pos <= to {
            let n = (64 * 1024).min(to - pos + 1);
            let chunk: Vec<u8> = (pos..pos + n).map(|i| if enc { plain(i) ^ key(i) } else { plain(i) }).collect();
            if let Err(e) = s.write_all(&chunk) {
                result = Err(e);
                break;
            }
            pos += n;
            if throttle > 0 {
                let due = Duration::from_secs_f64((pos - from) as f64 / throttle as f64);
                if let Some(wait) = due.checked_sub(started.elapsed()) {
                    std::thread::sleep(wait);
                }
            }
        }
        {
            let mut st = state();
            for c in &counters {
                *st.active.get_mut(c).unwrap() -= 1;
            }
        }
        result
    }

    fn write_head(s: &mut TcpStream, status: u16, headers: &[(&str, String)]) -> io::Result<()> {
        let mut head = format!("HTTP/1.1 {status} X\r\nConnection: close\r\n");
        for (k, v) in headers {
            head.push_str(&format!("{k}: {v}\r\n"));
        }
        head.push_str("\r\n");
        s.write_all(head.as_bytes())
    }

    fn respond(mut s: TcpStream, status: u16, headers: &[(&str, String)], body: &[u8]) -> io::Result<()> {
        let mut hs = headers.to_vec();
        hs.push(("Content-Length", body.len().to_string()));
        write_head(&mut s, status, &hs)?;
        s.write_all(body)
    }

    /// The test plugin. `<what>`:
    /// - `file/<size>`: a download of the server's `/d/<id>/<size>` with headers `X-Test` and
    ///   `Cookie`. Query: `enc` (encrypted, with `decrypt`), `norange`, `throttle`, `redir=<host>`
    ///   and `expire=<n>` are passed to the server; `tok` adds a token (the number of this
    ///   resolve); `name`, `size` and `conns` set the plugin's answer.
    ///   `nopin` sets `no_pin_redirect`, `ticketed` makes the server hand out one-use addresses,
    ///   `group=<n>` puts the connections in group `gname` (default "g-<id>") with at most n;
    ///   `exp400` makes an expired token answer 400, `r429` makes every request answer 429.
    ///   `verify=<n>` sets `verify`: its first n checks (per id) fail, later ones compare the
    ///   file with the test content. `page=<kind>&pageafter=<n>` makes the server send web pages
    ///   after n answers, and sets a `page_check` that knows the "quota" (Busy, 1 h) and "gone"
    ///   pages.
    /// - `folder?links=<a b c>`: those links.
    /// - `deep?n=<k>`: a folder holding one folder `deep?n=<k+1>` (endless nesting).
    /// - `gone`, `unsupported`, `busy`, `retry`: that error.
    pub fn resolve(link: &Url) -> Option<Result<Resolved, PluginError>> {
        if link.host_str() != Some("127.0.0.1") || link.port() != Some(PORT) {
            return None;
        }
        let rest = link.path().strip_prefix("/plugin/")?;
        let (id, what) = rest.split_once('/')?;
        let n = {
            let mut st = state();
            let c = st.resolves.entry(id.to_string()).or_default();
            *c += 1;
            *c
        };
        let q: HashMap<String, String> = link.query_pairs().into_owned().collect();
        let parts: Vec<&str> = what.split('/').collect();
        Some(match parts[..] {
            ["file", size] => {
                let size: u64 = size.parse().ok()?;
                let mut query: Vec<String> =
                    ["enc", "norange", "throttle", "redir", "expire", "ticketed", "exp400", "r429", "gname", "page", "pageafter"]
                    .iter()
                    .filter_map(|k| q.get(*k).map(|v| format!("{k}={v}")))
                    .collect();
                if q.contains_key("tok") {
                    query.push(format!("tok={n}"));
                }
                let mut d = Direct::new(Url::parse(&format!("{BASE}/d/{id}/{size}?{}", query.join("&"))).unwrap());
                d.headers.insert("x-test", HeaderValue::from_static("secret"));
                d.headers.insert(header::COOKIE, HeaderValue::from_static("session=abc"));
                d.name = q.get("name").cloned();
                d.size = Some(q.get("size").and_then(|s| s.parse().ok()).unwrap_or(size));
                d.max_conns = q.get("conns").and_then(|c| c.parse().ok());
                d.no_pin_redirect = q.contains_key("nopin");
                let gname = q.get("gname").cloned().unwrap_or_else(|| format!("g-{id}"));
                d.conn_group = q.get("group").and_then(|g| g.parse().ok()).map(|cap| (gname, cap));
                if q.contains_key("enc") {
                    d.decrypt = Some(Arc::new(|at: u64, data: &mut [u8]| {
                        for (k, b) in data.iter_mut().enumerate() {
                            *b ^= key(at + k as u64);
                        }
                    }));
                }
                if q.contains_key("page") {
                    d.page_check = Some(Arc::new(|page: &str| {
                        PAGE_SEEN.fetch_max(page.len(), SeqCst);
                        if page.contains("QUOTA-PAGE") {
                            Some(PluginError::Busy {
                                msg: "Test host: this file's quota is used up; waiting".into(),
                                retry_after: Some(Duration::from_secs(3600)),
                            })
                        } else if page.contains("GONE-PAGE") {
                            Some(PluginError::Gone("Test host: the file was deleted".into()))
                        } else {
                            None
                        }
                    }));
                }
                if let Some(fails) = q.get("verify").and_then(|v| v.parse::<u32>().ok()) {
                    let (id, want) = (id.to_string(), d.size.unwrap_or(size));
                    d.verify = Some(Arc::new(move |p: &Path| {
                        let n = {
                            let mut st = state();
                            let c = st.verifies.entry(id.clone()).or_default();
                            *c += 1;
                            *c
                        };
                        let ok = n > fails && std::fs::read(p).is_ok_and(|b| b == content(want));
                        if ok { Ok(()) } else { Err("the file failed the test check".into()) }
                    }));
                }
                Ok(Resolved::File(d))
            }
            ["folder"] => Ok(Resolved::Links(
                q.get("links").map(|l| l.split_whitespace().map(String::from).collect()).unwrap_or_default(),
            )),
            ["deep"] => {
                let k: u32 = q.get("n").and_then(|n| n.parse().ok()).unwrap_or(0);
                Ok(Resolved::Links(vec![format!("{BASE}/plugin/{id}/deep?n={}", k + 1)]))
            }
            ["gone"] => Err(PluginError::Gone("the file was deleted".into())),
            ["unsupported"] => Err(PluginError::Unsupported("the host wants a captcha".into())),
            ["busy"] => Err(PluginError::Busy {
                msg: "download limit reached".into(),
                retry_after: Some(Duration::from_secs(120)),
            }),
            ["retry"] => Err(PluginError::Retry("unexpected answer from the host".into())),
            _ => return None,
        })
    }

    /// The test plugin's file is what the plugin helpers (`plugins::testutil`) expect: the
    /// plugin's headers and decryption give the right bytes, whole and from the middle.
    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn test_plugin_works_with_the_plugin_test_helpers() {
        start();
        let size = 3 * 1024 * 1024 + 3;
        let link = Url::parse(&format!("{BASE}/plugin/tk1/file/{size}?enc=1")).unwrap();
        let Some(Ok(Resolved::File(d))) = resolve(&link) else { panic!("not a file") };
        let ctx = plugins::testutil::ctx();
        let full = plugins::testutil::fetch(&ctx, &d, None).await.unwrap();
        let want = content(size);
        assert_eq!(plugins::testutil::sha256_hex(&full), plugins::testutil::sha256_hex(&want));
        plugins::testutil::check_range(&ctx, &d, &full).await.unwrap();
        assert!(requests("tk1").iter().all(|r| r.x_test && r.cookie));
    }
}
