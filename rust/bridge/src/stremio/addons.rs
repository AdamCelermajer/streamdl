//! Installing addons as in Stremio: `stremio://` links, looking at an addon before it is
//! installed, replacing one that was configured again, and the public list to browse.
//!
//! Everything in a manifest is written by strangers: texts go through `clean_line` /
//! `clean_text`, addresses are only passed on when they are http(s). An addon's address can hold
//! the user's keys, so errors name its host at most (`shown_host`).

use percent_encoding::percent_decode_str;
use stremio_core::constants::{CINEMETA_URL, OFFICIAL_ADDONS};
use stremio_core::types::addon::DescriptorFlags;

use super::*;

/// No addon address is longer than this (configured ones hold whole settings, but not books).
const ADDRESS_MAX_BYTES: usize = 64 * 1024;
/// The largest manifest that is installed: it is stored, and sent to the account at every change.
const MANIFEST_MAX_BYTES: usize = 2 * 1024 * 1024;
/// An addon that was looked at (`check_addon`) is installed as it was shown, for this long.
const CHECKED_FOR: Duration = Duration::from_secs(30 * 60);
/// The public list is asked for again after this long.
const COLLECTION_FOR: Duration = Duration::from_secs(10 * 60);
const COLLECTION_TIMEOUT: Duration = Duration::from_secs(25);
/// The addons of this device are asked again after this long.
const RENEW_AFTER: Duration = Duration::from_secs(60);
const NAME_MAX: usize = 80;
const DESCRIPTION_MAX: usize = 1000;

/// What this module remembers (memory only).
#[derive(Default)]
pub struct AddonState {
    /// The addons that `check_addon` looked at last.
    checked: Mutex<Vec<(Instant, Descriptor)>>,
    collection: Mutex<Option<(Instant, Vec<Addon>)>>,
    /// When the addons of this device were asked last whether they changed.
    pub(super) renewed: Mutex<Option<Instant>>,
}

// ---- texts and addresses of a manifest -------------------------------------------------------

/// `text` in one line, without what could hide or fake something: control characters, marks that
/// turn the reading direction, invisible characters, heaps of accents. At most `max` characters.
/// Empty when nothing of it can be seen.
pub fn clean_line(text: &str, max: usize) -> String {
    clean(&map::unescape(text), max, false)
}

/// As `clean_line`, for a longer text: its paragraphs stay, its HTML tags go.
pub fn clean_text(text: &str, max: usize) -> String {
    clean(&map::unescape(&without_tags(text)), max, true)
}

fn clean(text: &str, max: usize, paragraphs: bool) -> String {
    let mut out = String::new();
    let mut count = 0;
    // White space is written when something follows it.
    let (mut space, mut breaks) = (false, 0);
    let mut marks = 0;
    for c in text.chars() {
        if matches!(c, '\n' | '\u{B}' | '\u{C}' | '\u{85}' | '\u{2028}' | '\u{2029}') {
            breaks += 1;
            continue;
        }
        if c.is_whitespace() || is_blank_letter(c) {
            space = true;
            continue;
        }
        if is_hidden(c) {
            continue;
        }
        if is_combining(c) {
            marks += 1;
            if marks > 3 || out.is_empty() {
                continue;
            }
        } else {
            marks = 0;
        }
        if count >= max {
            out.push('…');
            break;
        }
        if !out.is_empty() && (space || breaks > 0) {
            match (paragraphs, breaks) {
                (false, _) | (true, 0) => out.push(' '),
                (true, 1) => out.push('\n'),
                (true, _) => out.push_str("\n\n"),
            }
            count += 1;
        }
        (space, breaks) = (false, 0);
        out.push(c);
        count += 1;
    }
    if out.chars().any(|c| !is_joiner(c) && !c.is_whitespace()) {
        out
    } else {
        String::new()
    }
}

/// Letters that show as an empty space.
fn is_blank_letter(c: char) -> bool {
    matches!(c, '\u{115F}' | '\u{1160}' | '\u{2800}' | '\u{3164}' | '\u{FFA0}')
}

/// Joins letters and emoji, or picks how one looks: kept, but nothing to see by itself.
fn is_joiner(c: char) -> bool {
    matches!(c, '\u{200C}' | '\u{200D}' | '\u{FE00}'..='\u{FE0F}')
}

fn is_hidden(c: char) -> bool {
    c.is_control()
        || matches!(c,
            '\u{AD}' | '\u{34F}' | '\u{61C}' | '\u{180B}'..='\u{180F}' | '\u{200B}' | '\u{200E}' | '\u{200F}'
            | '\u{202A}'..='\u{202E}' | '\u{2060}'..='\u{206F}' | '\u{FEFF}' | '\u{FFF0}'..='\u{FFFB}'
            | '\u{E0000}'..='\u{E0FFF}')
}

fn is_combining(c: char) -> bool {
    matches!(c, '\u{300}'..='\u{36F}' | '\u{483}'..='\u{489}' | '\u{1AB0}'..='\u{1AFF}' | '\u{1DC0}'..='\u{1DFF}'
        | '\u{20D0}'..='\u{20FF}' | '\u{FE20}'..='\u{FE2F}')
}

/// "a<br>b <a href=x>c</a>" -> "a\nb c". A lone "<" stays.
fn without_tags(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find('<') {
        out.push_str(&rest[..start]);
        let tail = &rest[start + 1..];
        let inside = tail.find(['<', '>']).filter(|&end| tail[end..].starts_with('>')).map(|end| &tail[..end]);
        match inside.filter(|tag| tag.trim_start_matches('/').starts_with(|c: char| c.is_ascii_alphabetic())) {
            Some(tag) => {
                let name = tag.trim_start_matches('/').split(|c: char| !c.is_ascii_alphanumeric()).next().unwrap_or("");
                if matches!(name.to_ascii_lowercase().as_str(), "br" | "p" | "div" | "li") {
                    out.push('\n');
                }
                rest = &tail[tag.len() + 1..];
            }
            None => {
                out.push('<');
                rest = tail;
            }
        }
    }
    out.push_str(rest);
    out
}

/// The part of an address that can be shown: "host", or "host:port" when it names a port.
pub fn shown_host(url: &Url) -> String {
    let host = url.host_str().unwrap_or("");
    match url.port() {
        Some(port) => format!("{host}:{port}"),
        None => host.to_owned(),
    }
}

/// `shown_host` for the app. "http://" stays in front of an address on the internet that is not
/// encrypted: others in the same Wi-Fi can read it and change the answers.
pub fn host_label(url: &Url) -> String {
    let open = url.scheme() == "http" && !is_local(url);
    format!("{}{}", if open { "http://" } else { "" }, shown_host(url))
}

/// The addon's name to show: its host when it has none.
pub fn addon_name(d: &Descriptor) -> String {
    let name = clean_line(&d.manifest.name, NAME_MAX);
    if name.is_empty() {
        shown_host(&d.transport_url)
    } else {
        name
    }
}

pub fn addon_description(manifest: &Manifest) -> Option<String> {
    manifest.description.as_deref().map(|d| clean_text(d, DESCRIPTION_MAX)).filter(|d| !d.is_empty())
}

/// A short list of short words ("movie", "stream", ...), each once.
pub fn clean_words<'a>(words: impl Iterator<Item = &'a str>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for word in words.map(|w| clean_line(w, 40)) {
        if !word.is_empty() && !out.contains(&word) {
            out.push(word);
        }
        if out.len() >= 30 {
            break;
        }
    }
    out
}

/// A picture's address, if it is one the app may load.
pub fn web_url(url: &Url) -> Option<String> {
    (matches!(url.scheme(), "http" | "https") && url.host_str().is_some() && url.as_str().len() <= 8192).then(|| url.to_string())
}

/// The page where the addon is set up, as Stremio opens it: "configure" in place of
/// "manifest.json", so a configured addon's page comes with its settings. None: it has no such page.
pub fn configure_url(d: &Descriptor) -> Option<String> {
    let hints = &d.manifest.behavior_hints;
    if !hints.configurable && !hints.configuration_required {
        return None;
    }
    let mut url = d.transport_url.clone();
    if !matches!(url.scheme(), "http" | "https") || url.host_str().is_none() {
        return None;
    }
    let base = url.path().strip_suffix("/manifest.json")?.to_owned();
    url.set_path(&format!("{base}/configure"));
    Some(url.to_string())
}

// ---- links ----------------------------------------------------------------------------------

/// Pages of the Stremio apps, for links that name one where a host would be.
const PAGES: [&str; 11] =
    ["board", "discover", "library", "search", "detail", "metadetails", "player", "addons", "settings", "calendar", "intro"];

/// What a `stremio://` link leads to. No network, nothing is changed. An addon link is
/// `stremio://host/.../manifest.json`; a page has no host: `stremio:///detail/movie/tt1254207`.
pub fn parse_link(link: &str) -> AppLink {
    let not_a_link = || AppLink::Unsupported { reason: "This link is not a Stremio link.".to_owned() };
    let link = link.trim();
    if link.len() > ADDRESS_MAX_BYTES || link.chars().any(char::is_control) {
        return not_a_link();
    }
    let rest = match link.split_once("://") {
        Some((scheme, rest)) if scheme.eq_ignore_ascii_case("stremio") => rest,
        _ => return not_a_link(),
    };
    // "stremio://https://host/manifest.json": some pages put the whole address behind it.
    let inner = rest.trim_start_matches('/');
    let lower = inner.get(..8).unwrap_or(inner).to_ascii_lowercase();
    if lower.starts_with("https://") || lower.starts_with("http://") {
        return addon_link(inner);
    }
    if let Some(page) = rest.strip_prefix('/') {
        return page_link(page);
    }
    let path = rest.split(['?', '#']).next().unwrap_or("");
    let first = path.split('/').next().unwrap_or("").to_ascii_lowercase();
    if first.is_empty() || (PAGES.contains(&first.as_str()) && !path.ends_with("/manifest.json")) {
        return page_link(rest);
    }
    addon_link(link)
}

fn addon_link(address: &str) -> AppLink {
    match addon_url(address) {
        Ok(url) => AppLink::Addon { url: address.to_owned(), host: host_label(&url) },
        Err(_) => AppLink::Unsupported { reason: "This link does not lead to an addon.".to_owned() },
    }
}

/// `page`: a link's text after "stremio:///".
fn page_link(page: &str) -> AppLink {
    let page = page.split('#').next().unwrap_or("");
    let (path, query) = page.split_once('?').unwrap_or((page, ""));
    // Split first, decoded after: an addon's address in the path has slashes of its own.
    let parts: Option<Vec<String>> = path.trim_matches('/').split('/').map(decoded).collect();
    let Some(parts) = parts else {
        return AppLink::Unsupported { reason: "This link is damaged.".to_owned() };
    };
    let part = |i: usize| parts.get(i).map(String::as_str).filter(|p| !p.is_empty());
    let value = |names: &[&str]| {
        url::form_urlencoded::parse(query.as_bytes())
            .find(|(name, _)| names.contains(&name.as_ref()))
            .map(|(_, value)| clean_line(&value, 200))
            .filter(|v| !v.is_empty())
    };
    let title = |kind: Option<&str>, id: Option<&str>, video: Option<&str>| match (kind, id) {
        (Some(kind), Some(id)) if [kind, id, video.unwrap_or("")].iter().all(|t| t.len() <= 500) => {
            // "tt0108778:1:1" is an episode of tt0108778.
            let episode = id.split(':').count() == 3 && id.starts_with("tt") && video.is_none();
            let (id, video) = if episode { (id.split(':').next().unwrap_or(id), Some(id)) } else { (id, video) };
            AppLink::Title { kind: kind.to_owned(), meta_id: id.to_owned(), video_id: video.map(str::to_owned) }
        }
        _ => AppLink::Unsupported { reason: "This link does not say which title to open.".to_owned() },
    };
    match part(0).unwrap_or("").to_ascii_lowercase().as_str() {
        "" | "board" | "intro" => AppLink::Home,
        "discover" => AppLink::Discover {
            addon_url: part(1).map(str::to_owned),
            kind: part(2).map(str::to_owned),
            catalog_id: part(3).map(str::to_owned),
            genre: value(&["genre"]),
        },
        "library" => AppLink::Library,
        // Stremio's documents say "search", stremio-core writes "query".
        "search" => AppLink::Search { query: value(&["search", "query"]).unwrap_or_default() },
        "detail" | "metadetails" => title(part(1), part(2), part(3)),
        // stream, its addon, the title's addon, type, title, video: the title is what can be opened.
        "player" if parts.len() >= 6 => title(part(4), part(5), part(6)),
        "player" => AppLink::Unsupported { reason: "StreamDL cannot open this link.".to_owned() },
        "addons" => AppLink::Addons,
        "settings" => AppLink::Settings,
        _ => AppLink::Unsupported { reason: "StreamDL has no page for this link.".to_owned() },
    }
}

/// One part of a link's path. None: not text, or nothing that an id can be.
fn decoded(part: &str) -> Option<String> {
    let text = percent_decode_str(part).decode_utf8().ok()?;
    (text.len() <= ADDRESS_MAX_BYTES && !text.chars().any(char::is_control)).then(|| text.into_owned())
}

/// In the home network or on this device: such addons often have no https.
pub(crate) fn is_local(url: &Url) -> bool {
    match url.host() {
        Some(url::Host::Domain(name)) => {
            let name = name.trim_end_matches('.').to_ascii_lowercase();
            // (In a udp:// address an IP address is a name to the url library.)
            name.parse().is_ok_and(|ip: std::net::Ipv4Addr| is_local_ip(ip.into()))
                || !name.contains('.') || name.ends_with(".local") || name.ends_with(".lan") || name.ends_with(".localhost")
        }
        Some(url::Host::Ipv4(ip)) => is_local_ip(ip.into()),
        Some(url::Host::Ipv6(ip)) => is_local_ip(ip.into()),
        None => false,
    }
}

/// An address of this device or the home network, not of the internet.
pub(crate) fn is_local_ip(ip: std::net::IpAddr) -> bool {
    match ip.to_canonical() {
        std::net::IpAddr::V4(ip) => ip.is_loopback() || ip.is_private() || ip.is_link_local() || ip.is_unspecified(),
        std::net::IpAddr::V6(ip) => ip.is_loopback() || ip.is_unspecified() || (ip.segments()[0] & 0xfe00) == 0xfc00 || (ip.segments()[0] & 0xffc0) == 0xfe80,
    }
}

/// Served by an app on this very device; not by the desktop app of Stremio.
pub(super) fn is_of_the_device(url: &Url) -> bool {
    let this = match url.host() {
        Some(url::Host::Domain(name)) => name.eq_ignore_ascii_case("localhost"),
        Some(url::Host::Ipv4(ip)) => ip.is_loopback(),
        Some(url::Host::Ipv6(ip)) => ip.is_loopback(),
        None => false,
    };
    this && !is_desktop_server(url)
}

// ---- requests -------------------------------------------------------------------------------

/// Asks the address for its manifest and checks that it is one that can be installed.
async fn fetch_descriptor(url: &Url) -> CoreResult<Descriptor> {
    let host = shown_host(url);
    let no_addon = || CoreError::invalid(format!("There is no Stremio addon at this address ({host})."));
    let manifest = match tokio::time::timeout(MANIFEST_TIMEOUT, manifest_future(url)).await {
        Ok(Ok(manifest)) => manifest,
        Ok(Err(EnvError::Serde(_))) => return Err(no_addon()),
        Ok(Err(e)) => {
            return Err(match env_reason(&e) {
                r if r.ends_with(" 404") || r.ends_with(" 410") => no_addon(),
                // Not `in_words`: what is not installed has no Configure in Settings.
                r if r.ends_with(" 401") || r.ends_with(" 403") => CoreError::network(format!("Cannot load the addon from {host}: the server refused. Check the address")),
                r => CoreError::network(format!("Cannot load the addon from {host}: {}", in_words(r))),
            })
        }
        Err(_) => return Err(CoreError::network(format!("Cannot load the addon: {host} did not answer in time"))),
    };
    if manifest.id.trim().is_empty() {
        return Err(CoreError::invalid(format!("The addon at {host} is not valid: it has no id.")));
    }
    let descriptor = Descriptor { manifest, transport_url: url.clone(), flags: official_flags(url) };
    if serde_json::to_vec(&descriptor).map_or(true, |bytes| bytes.len() > MANIFEST_MAX_BYTES) {
        return Err(CoreError::invalid(format!("The addon at {host} is too large.")));
    }
    Ok(descriptor)
}

/// "Official" and "protected" go by Stremio's own list, never by what an addon says of itself.
fn official_flags(url: &Url) -> DescriptorFlags {
    OFFICIAL_ADDONS.iter().find(|a| a.transport_url == *url).map(|a| a.flags.clone()).unwrap_or_default()
}

async fn collection_list(id: &str) -> CoreResult<Vec<Descriptor>> {
    let path = ResourcePath::without_extra("addon_catalog", "all", id);
    match resource(&CINEMETA_URL, &path, COLLECTION_TIMEOUT).await {
        Ok(ResourceResponse::Addons { addons }) if !addons.is_empty() => Ok(addons),
        Ok(_) => Err(CoreError::network("Stremio's list of addons is empty right now.")),
        Err(reason) => Err(CoreError::network(format!("Cannot load the list of addons: {reason}"))),
    }
}

/// The list to browse: the official addons, then the others, in the order Stremio gives them.
/// Without those that only live on a computer ("Local Files") and without doubles.
pub(super) fn browse_list(official: Vec<Descriptor>, community: Vec<Descriptor>) -> Vec<Addon> {
    let mut out: Vec<Addon> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for (mut d, is_official) in official.into_iter().map(|d| (d, true)).chain(community.into_iter().map(|d| (d, false))) {
        let web = matches!(d.transport_url.scheme(), "http" | "https") && !is_local(&d.transport_url);
        if !web || d.manifest.id.trim().is_empty() || !seen.insert(d.transport_url.clone()) {
            continue;
        }
        d.flags = DescriptorFlags { official: is_official, protected: official_flags(&d.transport_url).protected };
        out.push(map::addon(&d));
    }
    out
}

impl Stremio {
    /// Looks at the addon at `url` (as `install_addon` takes it) without installing it.
    pub async fn check_addon(&self, url: String) -> CoreResult<AddonOffer> {
        let typed = url.trim().to_owned();
        let url = addon_url(&typed)?;
        let mut found = fetch_descriptor(&url).await;
        // "stremio://192.168.1.5:7000/..." does not say http or https. An address in the home
        // network is tried both ways; one on the internet only with https.
        let says_https = typed.get(..8).is_some_and(|s| s.eq_ignore_ascii_case("https://"));
        if matches!(found, Err(CoreError::Network { .. })) && !says_https && url.scheme() == "https" && is_local(&url) && self.ctx.is_online() {
            if let Ok(plain) = Url::parse(&url.as_str().replacen("https://", "http://", 1)) {
                if let Ok(descriptor) = fetch_descriptor(&plain).await {
                    found = Ok(descriptor);
                }
            }
        }
        let descriptor = self.with_kept_flags(found?);
        self.remember(&descriptor);
        Ok(offer(&descriptor, &self.installed()))
    }

    /// Replaces the installed addon `old_transport_url` by the one at `url`, in the same place of
    /// the list: an addon that was configured again has another address. Everything else is as for
    /// `install_addon`. Emits AddonsChanged.
    pub async fn replace_addon(&self, url: String, old_transport_url: String) -> CoreResult<Addon> {
        let url = addon_url(&url)?;
        let old_url = Url::parse(old_transport_url.trim()).map_err(|_| CoreError::not_found("The addon to replace is not installed any more"))?;
        if url == old_url {
            return self.install_addon(url.into()).await;
        }
        let uid = self.uid();
        self.refuse_change(&uid)?;
        let descriptor = self.descriptor_to_install(&url).await?;
        if descriptor.manifest.behavior_hints.configuration_required {
            return Err(ctx_error(&CtxError::Other(OtherError::AddonConfigurationRequired)));
        }
        // From here to the account's answer: nothing else changes the addon list.
        let _one_at_a_time = self.addon_change.lock().await;
        // First: a pull that unlocks the addons can also change the list looked at below.
        self.unlock_addons().await;
        let before = self.installed();
        let old = before
            .iter()
            .find(|a| a.transport_url == old_url)
            .cloned()
            .ok_or_else(|| CoreError::not_found("The addon to replace is not installed any more"))?;
        if old.flags.protected {
            return Err(CoreError::invalid(format!("{} cannot be replaced", addon_name(&old))));
        }
        self.refuse_change(&uid)?;
        self.refuse_locked_change(&old).await?;
        let logged_in = self.user().is_some();
        let mut rx = self.core.subscribe();
        let after = replaced(&before, &old_url, descriptor.clone());
        if !self.core.restore_addons(&before, after) {
            return Err(CoreError::internal("Your addons have just changed. Try again."));
        }
        self.ctx.emit(CoreEvent::AddonsChanged);
        if logged_in {
            self.core.action(ActionCtx::PushAddonsToAPI);
            self.pushed_or_put_back(&mut rx, before).await?;
        }
        Ok(map::addon(&descriptor))
    }

    /// Puts the installed addons at `transport_urls` in this order; the others keep their places.
    /// Logged in: only if the account takes it, as for `install_addon`. Emits AddonsChanged.
    pub async fn arrange_addons(&self, transport_urls: Vec<String>) -> CoreResult<()> {
        let uid = self.uid();
        self.refuse_change(&uid)?;
        // From here to the account's answer: nothing else changes the addon list.
        let _one_at_a_time = self.addon_change.lock().await;
        // First: a pull that unlocks the addons can also change the list looked at below.
        self.unlock_addons().await;
        let before = self.installed();
        let after = arranged(&before, &transport_urls);
        let Some(any) = before.iter().find(|a| !a.flags.protected).filter(|_| after != before) else { return Ok(()) };
        self.refuse_change(&uid)?;
        self.refuse_locked_change(any).await?;
        let logged_in = self.user().is_some();
        let mut rx = self.core.subscribe();
        if !self.core.restore_addons(&before, after) {
            return Err(CoreError::internal("Your addons have just changed. Try again."));
        }
        self.ctx.emit(CoreEvent::AddonsChanged);
        if logged_in {
            self.core.action(ActionCtx::PushAddonsToAPI);
            self.pushed_or_put_back(&mut rx, before).await?;
        }
        Ok(())
    }

    /// Stremio's public addons to install from (official ones first): the list its own apps show,
    /// which its Cinemeta addon serves. Kept in memory for a while; `refresh` asks again.
    pub async fn addon_collection(&self, refresh: bool) -> CoreResult<Vec<Addon>> {
        let kept = self.addon_state.collection.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if let Some((at, addons)) = kept.filter(|_| !refresh) {
            if at.elapsed() < COLLECTION_FOR {
                return Ok(addons);
            }
        }
        let (official, community) = futures::join!(collection_list("official"), collection_list("community"));
        let addons = browse_list(official?, community?);
        *self.addon_state.collection.lock().unwrap_or_else(|e| e.into_inner()) = Some((Instant::now(), addons.clone()));
        Ok(addons)
    }

    /// The manifest at `url`: the one `check_addon` showed the user a moment ago, else a fresh one.
    pub(super) async fn descriptor_to_install(&self, url: &Url) -> CoreResult<Descriptor> {
        let checked = {
            let checked = self.addon_state.checked.lock().unwrap_or_else(|e| e.into_inner());
            checked.iter().find(|(at, d)| d.transport_url == *url && at.elapsed() < CHECKED_FOR).map(|(_, d)| d.clone())
        };
        let descriptor = match checked {
            Some(descriptor) => descriptor,
            None => fetch_descriptor(url).await?,
        };
        Ok(self.with_kept_flags(descriptor))
    }

    fn remember(&self, descriptor: &Descriptor) {
        let mut checked = self.addon_state.checked.lock().unwrap_or_else(|e| e.into_inner());
        checked.retain(|(at, d)| d.transport_url != descriptor.transport_url && at.elapsed() < CHECKED_FOR);
        if checked.len() >= 8 {
            checked.remove(0);
        }
        checked.push((Instant::now(), descriptor.clone()));
    }

    /// An addon that is installed keeps its "official" and "protected" marks when it is installed
    /// again from the same address.
    fn with_kept_flags(&self, mut descriptor: Descriptor) -> Descriptor {
        if let Some(installed) = self.core.model().profile.addons.iter().find(|a| a.transport_url == descriptor.transport_url) {
            descriptor.flags = installed.flags.clone();
        }
        descriptor
    }

    /// An addon that an app on this device serves (127.0.0.1) has the lists of what its user has in
    /// that app: they change, and what is installed is as they were. So it is asked, and installed
    /// again where it changed. Returns at once; AddonsChanged comes where there is something new.
    pub(super) fn renew_addons_of_the_device(self: &Arc<Self>) {
        let here: Vec<Descriptor> = self.installed().into_iter().filter(|a| is_of_the_device(&a.transport_url) && !a.flags.protected).collect();
        if here.is_empty() {
            return;
        }
        {
            let mut renewed = self.addon_state.renewed.lock().unwrap_or_else(|e| e.into_inner());
            if renewed.is_some_and(|at| at.elapsed() < RENEW_AFTER) {
                return;
            }
            *renewed = Some(Instant::now());
        }
        let this = self.clone();
        runtime().spawn(async move {
            for old in here {
                // (Its app may be off.)
                let Ok(new) = fetch_descriptor(&old.transport_url).await else { continue };
                // Not for one that was removed or installed again meanwhile.
                if new.manifest.id != old.manifest.id || new.manifest == old.manifest || !this.installed().contains(&old) {
                    continue;
                }
                this.remember(&new);
                match this.install_addon(new.transport_url.to_string()).await {
                    Ok(_) => log::info!("stremio: an addon of this device has other lists now"),
                    Err(e) => log::info!("stremio: an addon of this device has other lists, they could not be taken: {e}"),
                }
            }
        });
    }

    /// stremio-core refuses every change while the account's addons could not be loaded, or for a
    /// profile that may not change them. It is asked with a change that changes nothing.
    async fn refuse_locked_change(&self, installed: &Descriptor) -> CoreResult<()> {
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::UpgradeAddon(installed.clone()));
        let locked = wait_for(&mut rx, Duration::from_secs(5), |event| match event {
            Event::Error { error, source } if matches!(**source, Event::AddonUpgraded { .. }) => Some(match error {
                CtxError::Other(OtherError::UserAddonsAreLocked) => Some(ctx_error(error)),
                _ => None,
            }),
            Event::AddonUpgraded { .. } => Some(None),
            _ => None,
        })
        .await;
        match locked {
            Some(None) => Ok(()),
            Some(Some(e)) => Err(e),
            None => Err(CoreError::internal("Your addons could not be changed")),
        }
    }

    /// The installed addon that `old` came from: the one at its address, else (it was configured
    /// again since, so its address is another) one with the same name on the same host.
    pub(super) fn addon_of_stream(&self, old: &StreamItem) -> Option<Url> {
        let addons = self.installed();
        if let Some(same) = addons.iter().find(|a| a.transport_url.as_str() == old.addon_url) {
            return Some(same.transport_url.clone());
        }
        let host = shown_host(&Url::parse(&old.addon_url).ok()?);
        addons.iter().find(|a| shown_host(&a.transport_url) == host && addon_name(a) == old.addon_name).map(|a| a.transport_url.clone())
    }
}

/// `addons` with those at `urls` in that order, in the places these have now.
pub(super) fn arranged(addons: &[Descriptor], urls: &[String]) -> Vec<Descriptor> {
    let mut named: Vec<&Descriptor> = Vec::new();
    for url in urls {
        if let Some(addon) = addons.iter().find(|a| a.transport_url.as_str() == url) {
            if !named.iter().any(|n| n.transport_url == addon.transport_url) {
                named.push(addon);
            }
        }
    }
    let is_named: Vec<bool> = addons.iter().map(|a| named.iter().any(|n| n.transport_url == a.transport_url)).collect();
    // An address that is there twice has one name for two places: the second one stays.
    let mut next = named.into_iter();
    addons.iter().zip(is_named).map(|(a, named)| if named { next.next().unwrap_or(a) } else { a }.clone()).collect()
}

/// `addons` with `new` in the place of `old_url`. When the address of `new` is there already, that
/// entry is updated and the old one goes: an address is in the list once.
pub(super) fn replaced(addons: &[Descriptor], old_url: &Url, new: Descriptor) -> Vec<Descriptor> {
    let there = addons.iter().any(|a| a.transport_url == new.transport_url);
    let place = if there { new.transport_url.clone() } else { old_url.clone() };
    addons
        .iter()
        .filter(|a| !there || a.transport_url != *old_url)
        .map(|a| if a.transport_url == place { new.clone() } else { a.clone() })
        .collect()
}

pub(super) fn offer(descriptor: &Descriptor, installed: &[Descriptor]) -> AddonOffer {
    let same = installed.iter().find(|a| a.transport_url == descriptor.transport_url);
    AddonOffer {
        addon: map::addon(descriptor),
        state: match same {
            None => AddonOfferState::New,
            Some(same) if same.manifest == descriptor.manifest => AddonOfferState::Installed,
            Some(_) => AddonOfferState::Changed,
        },
        copies: installed
            .iter()
            .filter(|a| a.manifest.id == descriptor.manifest.id && a.transport_url != descriptor.transport_url && !a.flags.protected)
            .map(map::addon)
            .collect(),
    }
}

