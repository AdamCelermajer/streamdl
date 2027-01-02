//! The IPTV addon, whose server is the app itself (`crate::iptv`), among the installed ones: signing in to a
//! subscription installs it with the login in its address, so the account brings it to every device; and what is
//! installed is kept up to date with the lists.

use stremio_core::types::addon::DescriptorFlags;

use super::*;
use crate::iptv::{Login, ID};

/// "the server is off" -> "The server is off."
pub(crate) fn as_sentence(reason: String) -> String {
    let end = if reason.ends_with(['.', '!', '?']) { "" } else { "." };
    capitalized(&reason) + end
}

/// The addon that the IPTV app serves on its own device: this one takes its place.
fn is_of_the_iptv_app(addon: &Descriptor) -> bool {
    addon.manifest.id == ID && matches!(addon.transport_url.host(), Some(url::Host::Ipv4(ip)) if ip.is_loopback())
}

/// The addon as it stands in the list of addons, before it is configured.
pub(super) fn iptv_to_configure() -> Option<Addon> {
    let manifest = serde_json::from_value::<Manifest>(crate::iptv::first_manifest()).ok()?;
    Some(map::addon(&Descriptor { manifest, transport_url: crate::iptv::unconfigured(), flags: DescriptorFlags { official: true, protected: false } }))
}

/// The free live-TV addon, ready to install: its server is the app (`crate::opentv`), its channels are bundled, and
/// its address carries no settings, so the Stremio account brings it to every device unchanged.
pub(super) fn opentv() -> Option<Addon> {
    let manifest = serde_json::from_value::<Manifest>(crate::opentv::manifest()).ok()?;
    Some(map::addon(&Descriptor { manifest, transport_url: crate::opentv::manifest_url(), flags: DescriptorFlags { official: true, protected: false } }))
}

/// The One Pace add-on: a free fan edit, bundled and ready to install with no setup.
pub(super) fn onepace() -> Option<Addon> {
    let manifest = serde_json::from_value::<Manifest>(crate::onepace::manifest()).ok()?;
    Some(map::addon(&Descriptor { manifest, transport_url: crate::onepace::manifest_url(), flags: DescriptorFlags { official: true, protected: false } }))
}

impl Stremio {
    /// Signs in to an IPTV subscription and installs its addon: in the place of the one at `replaces` (another login, or
    /// other settings), else of the one that the IPTV app on a device serves, else as a new one. The lists are downloaded
    /// afterwards (`iptv_state`). Emits AddonsChanged and IptvChanged.
    pub async fn configure_iptv(self: &Arc<Self>, typed: IptvLogin, replaces: Option<String>) -> CoreResult<Addon> {
        let login = Login::typed(&typed.server, &typed.user, &typed.password, typed.adult)?;
        self.refuse_change(&self.uid())?;
        let iptv = env::iptv().map_err(|e| CoreError::storage(env_reason(&e)))?;
        iptv.sign_in(&login).await?;
        let address = login.address();
        let old = replaces.or_else(|| {
            let served = self.installed().into_iter().find(is_of_the_iptv_app);
            served.map(|a| a.transport_url.to_string())
        });
        let there = |url: &str| self.installed().iter().any(|a| a.transport_url.as_str() == url);
        let addon = match old.filter(|old| old != address.as_str() && there(old)) {
            Some(old) => self.replace_addon(address.to_string(), old).await?,
            None => self.install_addon(address.to_string()).await?,
        };
        self.forget_iptv_lists();
        self.look_after_iptv();
        Ok(addon)
    }

    /// The login in an addon's address, to change it. None: it is not the IPTV addon.
    pub fn iptv_login(&self, transport_url: &str) -> Option<IptvLogin> {
        let Login { server, user, password, adult } = Login::of(&Url::parse(transport_url).ok()?)?;
        Some(IptvLogin { server, user, password, adult })
    }

    /// Reads files the first time.
    pub fn iptv_state(&self, transport_url: &str) -> Option<IptvState> {
        env::iptv().ok()?.state(&Url::parse(transport_url).ok()?)
    }

    /// Downloads the lists now. Returns at once.
    pub fn refresh_iptv(&self, transport_url: &str) {
        let (Ok(iptv), Some(login)) = (env::iptv(), Url::parse(transport_url).ok().as_ref().and_then(Login::of)) else { return };
        iptv.refresh(&iptv.subscription(&login), true);
    }

    /// Downloads the lists of the installed IPTV addons where they are missing or old, and brings the addons up to date
    /// with what is there. Returns at once.
    pub(super) fn look_after_iptv(self: &Arc<Self>) {
        let ours: Vec<Login> = self.installed().iter().filter_map(|a| Login::of(&a.transport_url)).collect();
        let Ok(iptv) = env::iptv() else { return };
        if ours.is_empty() {
            return;
        }
        let this = self.clone();
        runtime().spawn_blocking(move || {
            ours.iter().for_each(|login| iptv.refresh(&iptv.subscription(login), false));
            this.renew_iptv(false);
        });
    }

    /// The addon at `url` as it should be installed now, with what is there. None: as it is.
    async fn renewed_iptv(&self, url: &Url) -> Option<Descriptor> {
        let old = self.installed().into_iter().find(|a| a.transport_url == *url)?;
        let before = serde_json::to_value(&old.manifest).ok()?;
        let manifest = serde_json::from_value::<Manifest>(env::iptv().ok()?.manifest(url, &before).await?).ok()?;
        // (A newer app on another device knows better.)
        let better = manifest != old.manifest && manifest.version >= old.manifest.version;
        better.then_some(Descriptor { manifest, ..old })
    }

    /// Before the app changes the addons without being asked to: the account keeps one list of them, and the last one that
    /// is sent stays. So what was installed or removed on another device since is taken over first. False: it did not
    /// come, and nothing may be sent.
    async fn catch_up_addons(&self) -> bool {
        if self.refuse_change(&self.uid()).is_err() {
            return false;
        }
        if self.user().is_none() {
            return true;
        }
        let _one_at_a_time = self.addon_change.lock().await;
        let mut rx = self.core.subscribe();
        self.core.action(ActionCtx::PullAddonsFromAPI);
        // Sent after every pull: they are locked where it failed.
        let locked = |event: &Event| if let Event::UserAddonsLocked { addons_locked } = event { Some(*addons_locked) } else { None };
        wait_for(&mut rx, UNLOCK_TIMEOUT, locked).await == Some(false)
    }

    /// There are other lists than the installed addon names: it is installed again, for the account too.
    /// `first`: what could not be shown until now can be.
    pub(super) fn renew_iptv(self: &Arc<Self>, first: bool) {
        let this = self.clone();
        runtime().spawn(async move {
            let Ok(iptv) = env::iptv() else { return };
            // (Each changes what the next one starts from.)
            let _one_at_a_time = iptv.renewing.lock().await;
            let mut told = false;
            for url in this.installed().into_iter().map(|a| a.transport_url) {
                let Some(login) = Login::of(&url) else { continue };
                if !iptv.take_news(&login).await || this.renewed_iptv(&url).await.is_none() {
                    continue;
                }
                let later = || iptv.subscription(&login).news.store(true, std::sync::atomic::Ordering::Relaxed);
                if !this.catch_up_addons().await {
                    later();
                    continue;
                }
                // (Another device may have done it, or removed it.)
                let Some(new) = this.renewed_iptv(&url).await else { continue };
                this.remember(&new);
                match this.install_addon(url.to_string()).await {
                    Ok(_) => told = true,
                    Err(e) => {
                        log::info!("stremio: IPTV has other lists, they could not be taken: {e}");
                        if matches!(e, CoreError::Network { .. }) {
                            later();
                        }
                    }
                }
            }
            if first && !told {
                this.ctx.emit(CoreEvent::AddonsChanged);
            }
        });
    }

    /// The lists of logins that are not installed any more go from this device.
    pub(super) fn forget_iptv_lists(&self) {
        let Ok(iptv) = env::iptv() else { return };
        let installed: Vec<Url> = self.installed().into_iter().map(|a| a.transport_url).collect();
        runtime().spawn_blocking(move || iptv.forget_others(&installed));
    }
}
