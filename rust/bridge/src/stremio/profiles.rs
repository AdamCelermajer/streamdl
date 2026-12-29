//! The account's profiles: the list, opening another one, the PIN.
//!
//! In Stremio a profile is a user of its own below the main one: with its own session, addons and
//! library. stremio-core has a `SwitchProfile`, which empties the addons and the library before the
//! new ones are there and drops what was changed without a network. Here everything is sent and
//! fetched first, and the other profile takes the place in one step (`Core::switch`): whatever
//! fails, the app stays in the profile it was in.

use std::collections::HashMap;
use std::sync::MutexGuard;

use chrono::{DateTime, Utc};
use serde::de::DeserializeOwned;
use sha2::{Digest, Sha256};
use stremio_core::constants::{LIBRARY_COLLECTION_NAME, PROFILE_PIN_STORAGE_KEY};
use stremio_core::runtime::msg::CtxAuthResponse;
use stremio_core::types::api::{
    fetch_api, APIError, APIRequest, APIResult, AuthenticateProfileResponse, CollectionResponse, DatastoreCommand, DatastoreRequest,
    FetchRequestParams, LibraryItemModified, LibraryItemsResponse, SuccessResponse,
};
use stremio_core::types::content_settings::ContentSettingsGroup;
use stremio_core::types::profile::{Auth, AuthKey, ProfileData, User as CoreUser, UserId};

use super::core::changes;
use super::*;
use crate::types::{Profile, ProfileDraft};

/// One small question to Stremio.
const ASK_TIMEOUT: Duration = Duration::from_secs(if cfg!(test) { 2 } else { 15 });
/// A profile's addons, or its whole library.
const LOAD_TIMEOUT: Duration = Duration::from_secs(if cfg!(test) { 2 } else { 30 });
/// Stremio's error codes.
const NO_SESSION: u64 = 1;
const WRONG_PIN: u64 = 54;
const NAME_MAX: usize = 40;
const PIN_LENGTH: usize = 4;
/// Stremio's own pictures for profiles.
const PICTURES: std::ops::Range<i32> = 0..12;

/// What the rest of the bridge has to know about the account (`Stremio::on_change`).
pub enum AccountChange {
    LoggedOut,
    /// `Ctx::who` is another one now.
    Person { before: String },
    /// The account's profiles, as Stremio has just said.
    Profiles { ids: Vec<String>, main: String },
}

/// The profile that is open.
struct Open {
    id: String,
    key: AuthKey,
    /// The session of the main profile: profiles are opened with it.
    main_key: AuthKey,
    user: CoreUser,
}

/// The hash of the PIN that Stremio took last, as stremio-core stores it: for a start without a network.
#[derive(serde::Serialize, serde::Deserialize)]
struct SavedPin {
    uid: String,
    hash: String,
}

fn pin_hash(uid: &str, pin: &str) -> String {
    hex::encode(Sha256::digest(format!("{uid}:{pin}")))
}

pub(super) async fn ask<B, Q, R>(question: Q, limit: Duration) -> Result<R, CtxError>
where
    B: serde::Serialize + Send + 'static,
    Q: FetchRequestParams<B> + Clone + serde::Serialize,
    R: DeserializeOwned + Send + 'static,
{
    match tokio::time::timeout(limit, fetch_api::<AppEnv, B, Q, R>(&question)).await {
        Ok(Ok(APIResult::Ok(answer))) => Ok(answer),
        Ok(Ok(APIResult::Err(e))) => Err(e.into()),
        Ok(Err(e)) => Err(e.into()),
        Err(_) => Err(EnvError::Fetch("it did not answer in time".to_owned()).into()),
    }
}

pub(super) fn library_request(key: &AuthKey, command: DatastoreCommand) -> DatastoreRequest {
    DatastoreRequest { auth_key: key.clone(), collection: LIBRARY_COLLECTION_NAME.to_owned(), command }
}

fn known_profiles(user: &CoreUser) -> Option<&HashMap<String, ProfileData>> {
    user.premium_prefs.as_ref()?.user_profiles.as_ref().filter(|profiles| !profiles.is_empty())
}

fn main_id(user: &CoreUser) -> String {
    user.parent_id.as_ref().unwrap_or(&user.id).0.clone()
}

/// The ids of all profiles, when this user's record has them all. The record of the main one does;
/// that of another one may not.
fn all_ids(user: &CoreUser) -> Option<Vec<String>> {
    let main = main_id(user);
    let mut ids: Vec<String> = known_profiles(user).into_iter().flat_map(|p| p.keys().cloned()).collect();
    if user.parent_id.is_some() && !(ids.contains(&main) && ids.contains(&user.id.0)) {
        return None;
    }
    if !ids.contains(&main) {
        ids.push(main);
    }
    Some(ids)
}

/// `user` with the profiles that `other` (of the same account) knows, if it has none itself.
fn with_profiles_of(mut user: CoreUser, other: &CoreUser) -> CoreUser {
    if all_ids(&user).is_none() {
        if let Some(profiles) = known_profiles(other) {
            user.premium_prefs.get_or_insert_with(Default::default).user_profiles = Some(profiles.clone());
        }
    }
    user
}

/// The main one first, the others always in the same order. Empty: signed out, or the account has none.
fn profiles_of(model: &CoreCtx) -> Vec<Profile> {
    let Some(user) = model.profile.auth.as_ref().map(|auth| &auth.user) else { return Vec::new() };
    let (main, known) = (main_id(user), known_profiles(user));
    let mut ids: Vec<String> = known.into_iter().flat_map(|p| p.keys().cloned()).collect();
    if ids.is_empty() && user.parent_id.is_none() {
        return Vec::new();
    }
    if known.is_none() {
        ids.push(user.id.0.clone());
    }
    if !ids.contains(&main) {
        ids.push(main.clone());
    }
    ids.sort_by_key(|id| (*id != main, id.clone()));
    let picture = |url: &str| Url::parse(url).ok().and_then(|url| addons::web_url(&url));
    ids.into_iter()
        .map(|id| {
            let data = known.and_then(|p| p.get(&id)).cloned().unwrap_or_default();
            let (is_main, open) = (id == main, id == user.id.0);
            let name = data.name.map(|name| addons::clean_line(&name, NAME_MAX)).filter(|name| !name.is_empty());
            Profile {
                id,
                name: name.unwrap_or_else(|| if is_main { "Main profile" } else { "Profile" }.to_owned()),
                picture: data.gravatar.as_deref().and_then(picture),
                avatar: data.avatar,
                main: is_main,
                needs_pin: data.has_pin.unwrap_or(false),
                manages_addons: data.can_manage_addons.unwrap_or(true),
                locked: data.locked.unwrap_or(false),
                open,
            }
        })
        .collect()
}

/// By stremio-core's own rule. Signed out everything is allowed.
pub(super) fn manages_addons(model: &CoreCtx) -> bool {
    let Some(user) = model.profile.auth.as_ref().map(|auth| &auth.user) else { return true };
    known_profiles(user).and_then(|p| p.get(&user.id.0)).and_then(|p| p.can_manage_addons).unwrap_or(true)
}

/// Home leaves this catalog out: it was hidden in the account's settings.
pub(super) fn hidden_on_home(model: &CoreCtx, addon: &Descriptor, catalog: &ManifestCatalog) -> bool {
    model.content_settings.catalog_hidden(&ContentSettingsGroup::Board, addon, catalog)
}

/// The open profile, when it has a PIN: at a start it is asked for.
pub(super) fn open_with_pin(model: &CoreCtx) -> Option<Profile> {
    profiles_of(model).into_iter().find(|p| p.open && p.needs_pin)
}

fn offline() -> CoreError {
    CoreError::network("You are offline: profiles can only be changed online")
}

fn wrong_pin() -> CoreError {
    CoreError::WrongPin { reason: "Wrong PIN".to_owned() }
}

/// The user signed out, or another profile was opened, while something was under way for this one.
pub(super) fn other_profile() -> CoreError {
    CoreError::not_found("Another profile is open now")
}

impl Stremio {
    /// `hook` runs before the app hears of the change, on a runtime thread; it must be short and must
    /// not call back into this module. One hook (the last one set).
    pub fn on_change(&self, hook: impl Fn(AccountChange) + Send + Sync + 'static) {
        *self.hook.lock().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new(hook));
    }

    fn open_profile(&self) -> CoreResult<Open> {
        let model = self.core.model();
        let auth = model.profile.auth.as_ref().ok_or_else(|| CoreError::auth("You are not logged in"))?;
        Ok(Open {
            id: auth.user.id.0.clone(),
            key: auth.key.clone(),
            main_key: model.profile.master_key.clone().unwrap_or_else(|| auth.key.clone()),
            user: auth.user.clone(),
        })
    }

    pub fn profiles(&self) -> Vec<Profile> {
        profiles_of(&self.core.model())
    }

    /// The app started in a profile with a PIN, and it was not entered yet.
    pub fn pin_needed(&self) -> Option<Profile> {
        self.lock().clone()
    }

    pub(super) fn lock(&self) -> MutexGuard<'_, Option<Profile>> {
        self.pin_needed.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The PIN is not needed (any more). What was not pulled at the start is pulled now.
    fn unlock(&self) {
        if self.lock().take().is_some() {
            self.ctx.emit(CoreEvent::ProfilesChanged);
            if self.ctx.is_online() {
                self.core.action(ActionCtx::PullAddonsFromAPI);
                self.core.action(ActionCtx::SyncLibraryWithAPI);
            }
        }
    }

    /// Asks Stremio for the list again.
    pub async fn refresh_profiles(&self) -> CoreResult<Vec<Profile>> {
        self.pull_profiles().await.map_err(|e| ctx_error(&e))?;
        Ok(self.profiles())
    }

    pub(super) async fn pull_profiles(&self) -> Result<(), CtxError> {
        let Ok(open) = self.open_profile() else { return Ok(()) };
        let get = |key: &AuthKey| ask::<_, _, CoreUser>(APIRequest::GetUser { auth_key: key.clone() }, ASK_TIMEOUT);
        let own = match get(&open.key).await {
            Ok(user) if user.id == open.user.id => Some(user),
            // The session of a profile that was deleted has ended: the main one knows.
            Ok(_) | Err(CtxError::API(_)) if open.key != open.main_key => None,
            Ok(_) => return Ok(()),
            Err(e) => return Err(e),
        };
        let user = match own {
            Some(user) if all_ids(&user).is_some() => user,
            own => {
                let main = get(&open.main_key).await?;
                let mut user = own.unwrap_or_else(|| open.user.clone());
                let profiles = known_profiles(&main).cloned();
                user.premium_prefs.get_or_insert_with(Default::default).user_profiles = profiles;
                if user.parent_id.as_ref() == Some(&main.id) {
                    self.tell_profiles(&main);
                }
                user
            }
        };
        self.tell_profiles(&user);
        let rows_now = || self.home_jobs().iter().map(RowJob::row_id).collect::<Vec<_>>();
        let (list, rows) = (self.profiles(), rows_now());
        let request = APIRequest::GetUser { auth_key: open.key };
        let answer = Internal::UserAPIResult { request, result: Ok(user), overwritten: false };
        if !self.core.dispatch_as(&Some(open.id), Msg::Internal(answer)) {
            return Ok(());
        }
        if self.profiles() != list {
            self.ctx.emit(CoreEvent::ProfilesChanged);
        }
        if rows_now() != rows {
            self.ctx.emit(CoreEvent::AddonsChanged);
        }
        // (Not when the profile itself is gone.)
        if self.profiles().iter().any(|p| p.open && !p.needs_pin) {
            self.unlock();
        }
        Ok(())
    }

    fn tell_profiles(&self, user: &CoreUser) {
        tell_profiles(&self.hook, user);
    }

    /// Opens the profile `id`. Everything that can fail comes before the change: until then, and
    /// when anything fails, the app stays in the profile it is in. For the one that is open: its PIN
    /// at a start.
    pub async fn switch_profile(&self, id: String, pin: Option<String>) -> CoreResult<()> {
        let pin = pin.unwrap_or_default();
        // The addons are not changed meanwhile, and one switch comes after the other.
        let _one_at_a_time = self.addon_change.lock().await;
        let open = self.open_profile()?;
        if id == open.id {
            return if self.pin_needed().is_some() { self.enter_pin(open, pin).await } else { Ok(()) };
        }
        if !self.ctx.is_online() {
            return Err(offline());
        }
        self.may_open(&id, &pin).await?;
        // What was changed without a network is only here, and goes with this profile.
        let mut sent = match self.send_waiting(&open).await {
            Ok(sent) => sent,
            Err(e) if self.is_deleted(&open, &e).await => changes(&self.core.model().library),
            Err(e) => return Err(not_sent(&e)),
        };
        let auth = self.authenticate_profile(&open, &id, &pin).await?;
        let addons = ask::<_, _, CollectionResponse>(APIRequest::AddonCollectionGet { auth_key: auth.key.clone(), update: true }, LOAD_TIMEOUT);
        let library = ask::<_, _, LibraryItemsResponse>(library_request(&auth.key, DatastoreCommand::Get { ids: vec![], all: true }), LOAD_TIMEOUT);
        let (addons, library) = futures::try_join!(addons, library).map_err(|e| not_loaded(&e))?;
        let is_main = auth.user.parent_id.is_none();
        let has_pin = known_profiles(&auth.user).and_then(|p| p.get(&id)).and_then(|p| p.has_pin).unwrap_or(false);
        let answer = || CtxAuthResponse { auth: auth.clone(), addons_result: Ok(addons.addons.clone()), library_items_result: Ok(library.0.clone()) };
        let main_key = (!is_main).then(|| open.main_key.clone());
        while !self.core.switch(&open.key, &sent, answer(), main_key.clone()) {
            // Signed out, or something was watched to its end meanwhile: that is sent, too.
            if self.open_profile().map(|now| now.key).ok().as_ref() != Some(&open.key) {
                return Err(other_profile());
            }
            sent = self.send_waiting(&open).await.map_err(|e| not_sent(&e))?;
        }
        self.lock().take();
        self.forget_what_was_shown();
        self.keep_pin(&id, has_pin.then_some(pin)).await;
        Ok(())
    }

    /// There is such a profile, and it can be opened with what was entered. What the app knows can be
    /// old, so nothing is refused before Stremio was asked again.
    async fn may_open(&self, id: &str, pin: &str) -> CoreResult<()> {
        let refused = || match self.profiles().iter().find(|p| p.id == id) {
            None => Some(CoreError::not_found("This profile is not there any more")),
            Some(p) if p.locked => Some(CoreError::Locked { reason: "This profile is not in your Stremio plan".to_owned() }),
            Some(p) if p.needs_pin && pin.is_empty() => Some(CoreError::WrongPin { reason: "This profile needs its PIN".to_owned() }),
            Some(_) => None,
        };
        if refused().is_some() {
            self.refresh_profiles().await?;
        }
        refused().map_or(Ok(()), Err)
    }

    async fn authenticate_profile(&self, open: &Open, id: &str, pin: &str) -> CoreResult<Auth> {
        let request = APIRequest::AuthenticateProfile { auth_key: open.main_key.clone(), profile_id: UserId(id.to_owned()), pin: pin.to_owned() };
        match ask::<_, _, AuthenticateProfileResponse>(request, ASK_TIMEOUT).await {
            Ok(answer) if answer.user.id.0 == id => Ok(Auth { key: answer.auth_key, user: with_profiles_of(answer.user, &open.user) }),
            Ok(_) => Err(CoreError::internal("Stremio opened another profile")),
            Err(CtxError::API(APIError { code: WRONG_PIN, .. })) => Err(wrong_pin()),
            Err(CtxError::API(e)) => {
                // Why? The profile may have been deleted or locked just now.
                self.refresh_profiles().await?;
                self.may_open(id, pin).await?;
                Err(CoreError::auth(format!("Stremio did not open this profile: {}", addons::clean_line(&e.message, 200))))
            }
            Err(e) => Err(ctx_error(&e)),
        }
    }

    /// Sends every change of the library that the account does not have, and waits until it has them.
    /// Which changes these are is decided as in stremio-core's sync.
    async fn send_waiting(&self, open: &Open) -> Result<HashMap<String, DateTime<Utc>>, CtxError> {
        let (sent, mut waiting) = {
            let model = self.core.model();
            let items: Vec<CoreLibraryItem> = model.library.items.values().filter(|i| i.should_sync::<AppEnv>()).cloned().collect();
            (changes(&model.library), items)
        };
        let there: Vec<LibraryItemModified> = ask(library_request(&open.key, DatastoreCommand::Meta {}), ASK_TIMEOUT).await?;
        let there: HashMap<String, i64> = there.into_iter().map(|LibraryItemModified(id, at)| (id, at.timestamp_millis())).collect();
        waiting.retain(|i| there.get(&i.id).is_none_or(|at| *at < i.mtime.timestamp_millis()));
        if !waiting.is_empty() {
            ask::<_, _, SuccessResponse>(library_request(&open.key, DatastoreCommand::Put { changes: waiting }), LOAD_TIMEOUT).await?;
        }
        Ok(sent)
    }

    /// The open profile was deleted: nothing can be sent for it any more, and that must not keep the
    /// user in it.
    async fn is_deleted(&self, open: &Open, error: &CtxError) -> bool {
        matches!(error, CtxError::API(APIError { code: NO_SESSION, .. }))
            && self.pull_profiles().await.is_ok()
            && !self.profiles().iter().any(|p| p.id == open.id)
    }

    /// The PIN of the profile that is open, at a start. Without a network: compared with the one that
    /// Stremio took last on this device.
    async fn enter_pin(&self, open: Open, pin: String) -> CoreResult<()> {
        if pin.is_empty() {
            return Err(wrong_pin());
        }
        let answer = match self.ctx.is_online() {
            true => self.authenticate_profile(&open, &open.id, &pin).await,
            false => Err(CoreError::network("You are offline: this PIN can only be checked online")),
        };
        match answer {
            Ok(auth) => {
                if !self.core.renew(&open.key, auth) {
                    return Err(other_profile());
                }
                self.keep_pin(&open.id, Some(pin)).await;
            }
            Err(e @ CoreError::Network { .. }) => {
                let saved = AppEnv::get_storage::<SavedPin>(PROFILE_PIN_STORAGE_KEY).await.ok().flatten();
                match saved.filter(|saved| saved.uid == open.id) {
                    Some(saved) if saved.hash == pin_hash(&open.id, &pin) => {}
                    Some(_) => return Err(wrong_pin()),
                    None => return Err(e),
                }
            }
            Err(e) => return Err(e),
        }
        self.unlock();
        Ok(())
    }

    pub fn profile_limit(&self) -> u32 {
        let model = self.core.model();
        let Some(user) = model.profile.auth.as_ref().map(|auth| &auth.user) else { return 0 };
        // By stremio-core's own rule, for a record of before there was this field.
        user.features.as_ref().map_or(if user.has_premium::<AppEnv>() { 6 } else { 1 }, |features| features.profiles)
    }

    /// Only the main one makes, changes and deletes profiles.
    fn as_main(&self) -> CoreResult<Open> {
        self.open_profile().and_then(|open| match open.user.parent_id {
            None if self.pin_needed().is_none() => Ok(open),
            _ => Err(CoreError::unsupported("Open the main profile to change profiles")),
        })
    }

    pub async fn save_profile(&self, id: Option<String>, draft: ProfileDraft) -> CoreResult<()> {
        let open = self.as_main()?;
        let name = addons::clean_line(&draft.name, NAME_MAX);
        if name.is_empty() {
            return Err(CoreError::invalid("A profile needs a name"));
        }
        if draft.pin.as_ref().is_some_and(|pin| !pin.is_empty() && (pin.len() != PIN_LENGTH || !pin.bytes().all(|b| b.is_ascii_digit()))) {
            return Err(CoreError::invalid("A PIN has four digits"));
        }
        let avatar = draft.avatar.filter(|n| PICTURES.contains(n));
        let auth_key = open.key.clone();
        let Some(id) = id else {
            let pin = draft.pin.filter(|pin| !pin.is_empty());
            return self.change_profiles(APIRequest::CreateProfile {
                auth_key,
                name: Some(name),
                clone_addons: draft.copy_addons,
                pin,
                can_manage_addons: Some(draft.manages_addons),
                avatar,
                gravatar_hash: None,
            })
            .await;
        };
        // (An account that never had more than one is not in the list.)
        let known = self.profiles().into_iter().find(|p| p.id == id);
        if known.is_none() && id != open.id {
            return Err(CoreError::not_found("This profile is not there any more"));
        }
        let has_picture = known.as_ref().is_some_and(|p| p.picture.is_some());
        self.change_profiles(APIRequest::UpdateProfile {
            auth_key,
            profile_id: UserId(id.clone()),
            name: Some(name),
            pin: draft.pin.clone(),
            can_manage_addons: (id != open.id).then_some(draft.manages_addons),
            avatar,
            // It would be shown instead of the one that was chosen.
            gravatar_hash: (avatar.is_some() && has_picture).then(String::new),
        })
        .await?;
        if let Some(pin) = draft.pin.filter(|_| id == open.id) {
            self.keep_pin(&id, Some(pin).filter(|pin| !pin.is_empty())).await;
        }
        Ok(())
    }

    pub async fn delete_profile(&self, id: String) -> CoreResult<()> {
        let open = self.as_main()?;
        if id == open.id {
            return Err(CoreError::invalid("The main profile cannot be deleted"));
        }
        self.change_profiles(APIRequest::DeleteProfile { auth_key: open.key, profile_id: UserId(id) }).await
    }

    async fn change_profiles(&self, request: APIRequest) -> CoreResult<()> {
        ask::<_, _, SuccessResponse>(request, LOAD_TIMEOUT).await.map_err(|e| ctx_error(&e))?;
        // It is done. Without an answer now the list is asked for again when it is shown.
        if let Err(e) = self.refresh_profiles().await {
            log::warn!("the changed list of profiles did not come: {e}");
        }
        Ok(())
    }

    async fn keep_pin(&self, uid: &str, pin: Option<String>) {
        let saved = pin.map(|pin| SavedPin { uid: uid.to_owned(), hash: pin_hash(uid, &pin) });
        if let Err(e) = AppEnv::set_storage(PROFILE_PIN_STORAGE_KEY, saved.as_ref()).await {
            log::warn!("stremio storage: the PIN's hash was not saved: {}", e.message());
        }
    }

    /// What is in memory, or on its way, belongs to the profile that was left.
    fn forget_what_was_shown(&self) {
        self.metas.clear();
        env::forget_answers();
        self.home_request.lock().unwrap_or_else(|e| e.into_inner()).take();
        self.search_requests.lock().unwrap_or_else(|e| e.into_inner()).clear();
        self.stream_requests.lock().unwrap_or_else(|e| e.into_inner()).clear();
        self.last_progress_save.lock().unwrap_or_else(|e| e.into_inner()).take();
    }

    /// Signed out: the session of the main profile ends too (stremio-core ends that of the open one).
    pub(super) fn end_session(&self, key: AuthKey) {
        runtime().spawn(async move {
            if let Err(e) = ask::<_, _, SuccessResponse>(APIRequest::Logout { auth_key: key }, ASK_TIMEOUT).await {
                log::warn!("the main profile's session was not ended: {}", ctx_error(&e));
            }
        });
    }

    /// Whether this report is of a video that began in another profile. A player goes on for a moment
    /// after a switch. (Signing out, or in for the first time, is no other profile: `Ctx::who`.)
    pub fn is_of_another_profile(&self, report: &ProgressReport) -> bool {
        let who = self.ctx.who();
        let mut playing = self.playing.lock().unwrap_or_else(|e| e.into_inner());
        if report.event != PlaybackEvent::Started {
            return playing.get(&report.video_id).is_some_and(|began| *began != who && !began.is_empty());
        }
        if playing.len() >= 64 {
            playing.clear();
        }
        playing.insert(report.video_id.clone(), who);
        false
    }
}

pub(super) type Hook = Arc<Mutex<Option<Arc<dyn Fn(AccountChange) + Send + Sync>>>>;

pub(super) fn tell(hook: &Hook, change: AccountChange) {
    let hook = hook.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(hook) = hook {
        hook(change);
    }
}

/// For the hook, when this record has the whole list.
pub(super) fn tell_profiles(hook: &Hook, user: &CoreUser) {
    if let Some(ids) = all_ids(user) {
        tell(hook, AccountChange::Profiles { ids, main: main_id(user) });
    }
}

fn not_sent(e: &CtxError) -> CoreError {
    let text = "What you changed here could not be sent to Stremio, so the profile stays open";
    match ctx_error(e) {
        CoreError::Auth { reason } => CoreError::auth(format!("{text}: {reason}")),
        other => CoreError::network(format!("{text}: {other}")),
    }
}

fn not_loaded(e: &CtxError) -> CoreError {
    let text = "This profile could not be loaded";
    match ctx_error(e) {
        CoreError::Auth { reason } => CoreError::auth(format!("{text}: {reason}")),
        other => CoreError::network(format!("{text}: {other}")),
    }
}
