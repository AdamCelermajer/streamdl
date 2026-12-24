//! Turns a link into something the engine can download.
//!
//! Before each attempt at a link, the engine calls `resolve` (`routing.rs`). Every link is a
//! plain download of that address. The answer is one direct download (`Resolved::File`), links that
//! replace the original one in the queue (`Resolved::Links`), or mirrors of one file
//! (`Resolved::Mirrors`).
//!
//! `resolve` runs again before every attempt, so links that expire get renewed. It must not keep
//! state between calls (caches are fine).

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use reqwest::header::HeaderMap;
use reqwest::{Client, StatusCode, Url};

// What a link is for.
mod routing;

pub use routing::*;

/// Decrypts downloaded data in place, before it is written to disk. Arguments: the position of
/// `data[0]` in the file, and the data. Called from several connections at once, for pieces of
/// the file in any order and of any length.
pub type Decrypt = Arc<dyn Fn(u64, &mut [u8]) + Send + Sync>;

/// Checks a finished download (the whole file, decrypted, at the given path) before it counts
/// as done; runs on a blocking thread. `Err` says what is wrong, e.g. "the file failed its
/// integrity check": the file is then kept as `<name>.corrupt` and the download fails (no
/// automatic new download; the user's Retry starts it again from the beginning).
pub type Verify = Arc<dyn Fn(&Path) -> Result<(), String> + Send + Sync>;

/// Says what a web page means that the host sent instead of the file's data (at the first
/// request or in the middle of the download). It gets the first 64 KB (at most) of the page.
/// `Some(error)` is followed like a resolve error: `Busy` waits with the plugin's message,
/// `Gone` fails, `Retry` tries again. `None` (a page it does not know): the engine's usual
/// handling (try again, asking the plugin for a fresh address).
pub type PageCheck = Arc<dyn Fn(&str) -> Option<PluginError> + Send + Sync>;

/// A direct download.
pub struct Direct {
    /// What to fetch. Several connections are used if the server answers byte-range requests.
    pub url: Url,
    /// Extra headers for every request of this download (Cookie, Referer, Authorization...).
    pub headers: HeaderMap,
    /// The host's name for the file, if known. Otherwise the server's answer decides.
    pub name: Option<String>,
    /// File size in bytes, if known.
    pub size: Option<u64>,
    /// The most connections the host allows for one file (free downloads often get 1), if known.
    pub max_conns: Option<usize>,
    /// For hosts that store files encrypted.
    pub decrypt: Option<Decrypt>,
    /// Every request (probe, byte ranges, single stream, renewal) goes to `url` and follows its
    /// redirect again: the redirect's target is never reused (Dropbox's temporary addresses
    /// refuse reuse).
    pub no_pin_redirect: bool,
    /// Connections of this download count in this group (name, most connections at once)
    /// instead of under the link's host: e.g. a CDN server shared by many files.
    pub conn_group: Option<(String, usize)>,
    /// Checks the finished file (see `Verify`), e.g. a checksum.
    pub verify: Option<Verify>,
    /// Largest byte-range request, for servers that slow down bigger ones (for example 10 MiB).
    pub max_chunk: Option<u64>,
    /// Smallest byte-range request (except where a piece of the file ends), for hosts that
    /// count requests (Dropbox shares: 16 MiB). At most 256 MiB.
    pub min_chunk: Option<u64>,
    /// What the host's web pages mean, when one comes instead of the file (see `PageCheck`).
    pub page_check: Option<PageCheck>,
}

impl Direct {
    pub fn new(url: Url) -> Direct {
        Direct {
            url,
            headers: HeaderMap::new(),
            name: None,
            size: None,
            max_conns: None,
            decrypt: None,
            no_pin_redirect: false,
            conn_group: None,
            verify: None,
            max_chunk: None,
            min_chunk: None,
            page_check: None,
        }
    }
}

pub enum Resolved {
    File(Direct),
    /// A folder: these links go into the queue in place of the original link. Each must work
    /// on its own later (it is resolved again by its plugin when its turn comes); a plugin may
    /// add a `#fragment` to point at one file of a folder.
    Links(Vec<String>),
    /// The same file on several hosts (link sites such as MultiUp): the first one whose plugin
    /// gives a file is used.
    Mirrors(Vec<String>),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PluginError {
    /// The file is not there (deleted, wrong link, taken down, private). Not retried.
    Gone(String),
    /// The host asks for something fastdl does not do (login, premium account, password, ...).
    /// Not retried.
    Unsupported(String),
    /// The host blocks download managers here: a captcha, a Cloudflare/Turnstile check or an
    /// anti-bot token, which fastdl does not solve or get around. Not retried (like
    /// `Unsupported`); shown as "needs captcha".
    Blocked(String),
    /// The host is busy or a limit was reached (download quota, too many downloads, wait time).
    /// Retried after `retry_after` (or a default delay); does not count as a failure.
    Busy { msg: String, retry_after: Option<Duration> },
    /// Anything else (network error, unexpected answer). Retried; counts as a failure.
    Retry(String),
}

impl std::fmt::Display for PluginError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            PluginError::Gone(m) | PluginError::Unsupported(m) | PluginError::Blocked(m) | PluginError::Retry(m) => f.write_str(m),
            PluginError::Busy { msg, .. } => f.write_str(msg),
        }
    }
}

impl From<reqwest::Error> for PluginError {
    fn from(e: reqwest::Error) -> PluginError {
        PluginError::Retry(format!("network error: {e}"))
    }
}

impl PluginError {
    /// The usual meaning of an HTTP error status from a host.
    pub fn from_status(status: StatusCode, what: &str) -> PluginError {
        let msg = format!("{what}: HTTP {}", status.as_u16());
        match status.as_u16() {
            404 | 410 => PluginError::Gone(msg),
            429 | 503 | 509 => PluginError::Busy { msg, retry_after: None },
            _ => PluginError::Retry(msg),
        }
    }
}

/// What plugins get.
pub struct PluginCtx {
    pub client: Client,
    /// Like `client` (same settings and User-Agent), but never follows redirects: for plugins
    /// that read a `Location` or the cookies set on a redirect. Shared, built once.
    pub plain: Client,
}


tokio::task_local! {
    static PROGRESS: Arc<crate::progress::FileProgress>;
}

/// Runs `f` (a `resolve` call) so that plugins can show what they are doing in `fp`'s note
/// (`note`). Plugins that work for a while before a download starts use it.
pub async fn with_progress<F: std::future::Future>(fp: Arc<crate::progress::FileProgress>, f: F) -> F::Output {
    PROGRESS.scope(fp, f).await
}

/// Sets the note of the file being resolved (see `with_progress`); does nothing outside it.
pub fn note(msg: &str) {
    let _ = PROGRESS.try_with(|fp| fp.set_note(msg));
}

/// True if the host of `url` is one of `domains` or a subdomain of one.
pub fn host_is(url: &Url, domains: &[&str]) -> bool {
    let Some(h) = url.host_str() else { return false };
    let h = h.trim_end_matches('.').to_ascii_lowercase();
    domains.iter().any(|d| h == *d || (h.len() > d.len() && h.ends_with(d) && h.as_bytes()[h.len() - d.len() - 1] == b'.'))
}

/// Helpers for plugin tests. Live tests (they use the internet) are marked `#[ignore]` and run
/// with `cargo test --release --lib -- --ignored <name>`.
#[cfg(test)]
pub(crate) mod testutil {
    use super::*;
    use reqwest::header;
    use sha2::{Digest, Sha256};

    /// A context like the app's, without accounts.
    pub fn ctx() -> PluginCtx {
        PluginCtx {
            client: crate::engine::build_client().unwrap(),
            plain: crate::engine::build_plain_client().unwrap(),
        }
    }

    /// Fetches bytes `from..=to` of a resolved file (all of it with `None`) the way the engine
    /// does (the plugin's headers, then decryption). A byte-range request must get a 206.
    pub async fn fetch(ctx: &PluginCtx, d: &Direct, range: Option<(u64, u64)>) -> Result<Vec<u8>, String> {
        let mut req = ctx.client.get(d.url.clone()).headers(d.headers.clone());
        if let Some((a, b)) = range {
            req = req.header(header::RANGE, format!("bytes={a}-{b}"));
        }
        let resp = req.send().await.map_err(|e| e.to_string())?;
        let status = resp.status();
        if range.is_some() && status != StatusCode::PARTIAL_CONTENT {
            return Err(format!("byte-range request answered HTTP {}", status.as_u16()));
        }
        if !status.is_success() {
            return Err(format!("HTTP {}", status.as_u16()));
        }
        let mut data = resp.bytes().await.map_err(|e| e.to_string())?.to_vec();
        if let Some(dec) = &d.decrypt {
            dec(range.map_or(0, |r| r.0), &mut data);
        }
        Ok(data)
    }

    /// Checks that a byte range from the middle of the file, starting at an odd position (so
    /// decryption is exercised at any offset), equals the same bytes of the full download.
    pub async fn check_range(ctx: &PluginCtx, d: &Direct, full: &[u8]) -> Result<(), String> {
        let len = full.len() as u64;
        if len < 3 {
            return Ok(());
        }
        let from = (len / 3) | 1;
        let to = (from + 1_000_003).min(len - 1);
        let part = fetch(ctx, d, Some((from, to))).await?;
        if part[..] != full[from as usize..=to as usize] {
            return Err(format!("bytes {from}-{to} differ from the same bytes of the full download"));
        }
        Ok(())
    }

    pub fn sha256_hex(data: &[u8]) -> String {
        Sha256::digest(data).iter().map(|b| format!("{b:02x}")).collect()
    }
}
