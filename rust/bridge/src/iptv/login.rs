//! The login of a subscription, and the address of the addon that carries it.
//!
//! As with every addon that is configured, the settings are in its address: the Stremio account keeps that,
//! so whoever signs in to the account on another device has the subscription there too. No server has that
//! name: the app answers by itself (`stremio/env.rs`). ".invalid" is promised to be nobody's, so that an app
//! that does not know this addon can send the login nowhere.

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use percent_encoding::{percent_decode_str, utf8_percent_encode, AsciiSet, NON_ALPHANUMERIC};
use serde::{Deserialize, Serialize};
use url::Url;

use crate::types::{CoreError, CoreResult};

const BASE: &str = "https://iptv.streamdl.invalid/";
const MOST: usize = 512;
/// What may stand in an address as it is.
const SAFE: &AsciiSet = &NON_ALPHANUMERIC.remove(b'-').remove(b'_').remove(b'.').remove(b'~');

// No derive(Debug): it holds a password.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Login {
    /// "http://provider.example:8080"
    #[serde(rename = "s")]
    pub server: String,
    #[serde(rename = "u")]
    pub user: String,
    #[serde(rename = "p")]
    pub password: String,
    /// The categories for adults are shown too.
    #[serde(rename = "a", default, skip_serializing_if = "std::ops::Not::not")]
    pub adult: bool,
}

impl Login {
    /// From what was typed. The whole link of a playlist will do as the server: the rest is in it.
    pub fn typed(server: &str, user: &str, password: &str, adult: bool) -> CoreResult<Login> {
        let typed = server.trim();
        let link = if typed.contains("://") { typed.to_owned() } else { format!("http://{typed}") };
        let url = Url::parse(&link).ok().filter(|url| !typed.is_empty() && matches!(url.scheme(), "http" | "https") && url.host_str().is_some());
        let Some(url) = url else { return Err(CoreError::invalid("Enter the address of the server, as your provider gave it to you.")) };
        let in_link = |name: &str| url.query_pairs().find(|(of, _)| of == name).map(|(_, value)| value.trim().to_owned()).unwrap_or_default();
        let or_in_link = |typed: &str, name| if typed.trim().is_empty() { in_link(name) } else { typed.trim().to_owned() };
        let (user, password) = (or_in_link(user, "username"), or_in_link(password, "password"));
        if user.is_empty() || password.is_empty() {
            return Err(CoreError::invalid("Enter the username and the password of your subscription."));
        }
        let path = url.path();
        let path = ["/player_api.php", "/get.php", "/xmltv.php"].iter().find_map(|page| path.strip_suffix(page)).unwrap_or(path).trim_end_matches('/');
        let server = format!("{}{path}", url.origin().ascii_serialization());
        if server.len().max(user.len()).max(password.len()) > MOST {
            return Err(CoreError::invalid("This is too long for a login."));
        }
        Ok(Login { server, user, password, adult })
    }

    /// The addon's address.
    pub fn address(&self) -> Url {
        let settings = URL_SAFE_NO_PAD.encode(serde_json::to_vec(self).unwrap_or_default());
        Url::parse(&format!("{BASE}{settings}/manifest.json")).expect("letters of base64 in an address")
    }

    /// None: it is not the address of this addon, or it is not configured.
    pub fn of(address: &Url) -> Option<Login> {
        request(address.as_str()).map(|(login, _)| login)
    }

    /// The only part that may be shown.
    pub fn host(&self) -> String {
        Url::parse(&self.server).map(|url| crate::stremio::shown_host(&url)).unwrap_or_default()
    }

    pub(super) fn api(&self, action: &str) -> String {
        let action = if action.is_empty() { String::new() } else { format!("&action={action}") };
        format!("{}/player_api.php?username={}&password={}{action}", self.server, encoded(&self.user), encoded(&self.password))
    }

    /// `folder`: "live", "movie" or "series".
    pub(super) fn file(&self, folder: &str, id: i64, ending: &str) -> String {
        format!("{}/{folder}/{}/{}/{id}.{ending}", self.server, encoded(&self.user), encoded(&self.password))
    }
}

fn encoded(text: &str) -> String {
    utf8_percent_encode(text, SAFE).to_string()
}

/// What is asked of this addon: whose, and what: ["catalog", "tv", "iptv-library", "skip=100"], as it was written.
/// None: the address is another addon's.
pub(crate) fn request(address: &str) -> Option<(Login, Vec<String>)> {
    let mut parts = address.strip_prefix(BASE)?.split('/');
    let login = serde_json::from_slice(&URL_SAFE_NO_PAD.decode(parts.next()?).ok()?).ok()?;
    let mut parts: Vec<String> = parts.map(str::to_owned).collect();
    let last = parts.last_mut()?;
    *last = last.strip_suffix(".json")?.to_owned();
    Some((login, parts))
}

/// Where the addon is before it is configured: in the list of addons.
pub(crate) fn unconfigured() -> Url {
    Url::parse(BASE).and_then(|base| base.join("manifest.json")).expect("an address")
}

pub(crate) fn is_ours(address: &str) -> bool {
    address.starts_with(BASE)
}

pub(super) fn decoded(part: &str) -> String {
    percent_decode_str(part).decode_utf8_lossy().into_owned()
}
