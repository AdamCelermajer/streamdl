//! A small runtime for stremio-core's `Ctx` model (profile, addons, library): the same effect
//! loop as stremio-core's own `Runtime`, but it also accepts internal messages (the player
//! progress path needs `Internal::UpdateLibraryItem`) and hands core events to a broadcast
//! channel so async callers can wait for the outcome of an action.

use std::collections::HashMap;
use std::sync::{Arc, RwLock, RwLockReadGuard, RwLockWriteGuard};
use std::time::Duration;

use chrono::{DateTime, Utc};
use futures::FutureExt;
use stremio_core::models::ctx::{Ctx as CoreCtx, CtxStatus};
use stremio_core::runtime::msg::{Action, ActionCtx, CtxAuthResponse, Event, Internal, Msg};
use stremio_core::runtime::{Effect, EffectFuture, Effects, Env, Update};
use stremio_core::types::addon::Descriptor;
use stremio_core::types::api::AuthRequest;
use stremio_core::types::library::LibraryBucket;
use stremio_core::types::profile::{Auth, AuthKey};
use tokio::sync::broadcast;

use super::env::AppEnv;
use crate::ctx::Ctx;

/// `Ctx::who` on disk: it is known after a restart while signed out.
const WHO_STORAGE_KEY: &str = "who";

pub struct Core {
    ctx: Arc<Ctx>,
    model: RwLock<CoreCtx>,
    events: broadcast::Sender<Event>,
}

/// When each title of the library was changed last.
pub fn changes(library: &LibraryBucket) -> HashMap<String, DateTime<Utc>> {
    library.items.iter().map(|(id, item)| (id.clone(), item.mtime)).collect()
}

impl Core {
    /// Sets `Ctx::who`. Not on a runtime thread: it reads a file.
    pub fn new(ctx: Arc<Ctx>, model: CoreCtx) -> Arc<Core> {
        let (events, _) = broadcast::channel(256);
        let stored: Option<String> = crate::ctx::runtime().block_on(AppEnv::get_storage(WHO_STORAGE_KEY)).ok().flatten();
        ctx.set_who(&stored.unwrap_or_default());
        let core = Arc::new(Core { ctx, model: RwLock::new(model), events });
        core.keep_who(&core.model());
        core
    }

    pub fn model(&self) -> RwLockReadGuard<'_, CoreCtx> {
        self.model.read().unwrap_or_else(|e| e.into_inner())
    }

    fn write(&self) -> RwLockWriteGuard<'_, CoreCtx> {
        self.model.write().unwrap_or_else(|e| e.into_inner())
    }

    /// The id of the user (of the profile) that is open. None: signed out.
    pub fn uid(&self) -> Option<String> {
        self.model().profile.uid().map(|uid| uid.0)
    }

    /// Subscribe BEFORE dispatching: events are not replayed.
    pub fn subscribe(&self) -> broadcast::Receiver<Event> {
        self.events.subscribe()
    }

    pub fn action(self: &Arc<Self>, action: ActionCtx) {
        self.dispatch(Msg::Action(Action::Ctx(action)));
    }

    pub fn dispatch(self: &Arc<Self>, msg: Msg) {
        self.run(&mut self.write(), msg);
    }

    /// Only while `uid` is still the user: what began in one profile never lands in another.
    /// False: it did not happen.
    pub fn dispatch_as(self: &Arc<Self>, uid: &Option<String>, msg: Msg) -> bool {
        let mut model = self.write();
        let same = model.profile.uid().map(|uid| uid.0) == *uid;
        if same {
            self.run(&mut model, msg);
        }
        same
    }

    fn run(self: &Arc<Self>, model: &mut CoreCtx, msg: Msg) {
        let effects = Update::<AppEnv>::update(model, &msg);
        self.follow(model, effects);
    }

    /// Everything that follows from a change belongs to it: the model stays locked until all of it
    /// is done or queued, in order.
    fn follow(self: &Arc<Self>, model: &mut CoreCtx, effects: Effects) {
        self.keep_who(model);
        for effect in effects {
            match effect {
                Effect::Msg(msg) => match *msg {
                    // No receiver is fine. Never log events: some carry the auth key.
                    Msg::Event(event) => drop(self.events.send(event)),
                    Msg::Internal(_) => self.run(model, *msg),
                    Msg::Action(_) => {}
                },
                Effect::Future(EffectFuture::Sequential(fut)) => {
                    let this = self.clone();
                    AppEnv::exec_sequential(fut.map(move |msg| this.answered(msg)));
                }
                Effect::Future(EffectFuture::Concurrent(fut)) => {
                    let this = self.clone();
                    AppEnv::exec_concurrent(fut.map(move |msg| this.answered(msg)));
                }
            }
        }
    }

    fn answered(self: &Arc<Self>, msg: Msg) {
        match msg {
            Msg::Event(event) => drop(self.events.send(event)),
            Msg::Internal(_) => self.dispatch(msg),
            Msg::Action(_) => {}
        }
    }

    /// `Ctx::who` is the user that is open; signed out it stays.
    fn keep_who(&self, model: &CoreCtx) {
        let Some(uid) = model.profile.uid().map(|uid| uid.0).filter(|uid| *uid != self.ctx.who()) else { return };
        self.ctx.set_who(&uid);
        let stored = AppEnv::set_storage(WHO_STORAGE_KEY, Some(&uid));
        AppEnv::exec_sequential(stored.map(|r| {
            if let Err(e) = r {
                log::warn!("stremio storage: who is open was not saved: {}", e.message());
            }
        }));
    }

    /// Opens another profile of the account in one step: its user, addons and library take the
    /// place of the ones that are there. Not when the user is not the one of `from` any more, or
    /// when the library was changed since `sent`: false, and nothing has happened.
    pub fn switch(self: &Arc<Self>, from: &AuthKey, sent: &HashMap<String, DateTime<Utc>>, to: CtxAuthResponse, master_key: Option<AuthKey>) -> bool {
        let mut model = self.write();
        if model.profile.auth_key() != Some(from) || changes(&model.library) != *sent {
            return false;
        }
        let request = AuthRequest::LoginWithToken { token: to.auth.key.0.clone() };
        model.status = CtxStatus::Loading(request.clone());
        let effects = Update::<AppEnv>::update(&mut *model, &Msg::Internal(Internal::CtxAuthResult(request, Ok(to))));
        model.profile.master_key = master_key;
        self.follow(&mut model, effects);
        true
    }

    /// The user that is open has a new session (its PIN was entered). False: another one is open.
    pub fn renew(self: &Arc<Self>, from: &AuthKey, auth: Auth) -> bool {
        let mut model = self.write();
        let same = model.profile.auth_key() == Some(from) && model.profile.uid().as_ref() == Some(&auth.user.id);
        if same {
            model.profile.auth = Some(auth);
            self.run(&mut model, Msg::Internal(Internal::ProfileChanged));
        }
        same
    }

    /// Puts the installed addons back to `addons` and saves the profile: for a change of the
    /// list that the account did not take. Only if the list is still `expected` (what that
    /// change left); false if it has changed again meanwhile (a pull from the account, which
    /// is the truth then). Nothing is sent to the account: it still has `addons`.
    /// Also sets a new list as a whole (`replace_addon`, which then sends it to the account).
    pub fn restore_addons(self: &Arc<Self>, expected: &[Descriptor], addons: Vec<Descriptor>) -> bool {
        let mut model = self.write();
        let same = model.profile.addons == expected;
        if same {
            model.profile.addons = addons;
            // Written to the storage, as after every other change of the profile.
            self.run(&mut model, Msg::Internal(Internal::ProfileChanged));
        }
        same
    }

    /// A change of the model that stremio-core has no action for. `changed`: what stremio-core
    /// is told afterwards, so that it is written to the storage as after its own changes; not
    /// sent when `change` returns false.
    pub fn edit(self: &Arc<Self>, change: impl FnOnce(&mut CoreCtx) -> bool, changed: Internal) {
        let mut model = self.write();
        if change(&mut model) {
            self.run(&mut model, Msg::Internal(changed));
        }
    }
}

/// Waits until `pick` returns something for an event, or the time is up (None).
pub async fn wait_for<T>(
    rx: &mut broadcast::Receiver<Event>,
    timeout: Duration,
    mut pick: impl FnMut(&Event) -> Option<T>,
) -> Option<T> {
    let deadline = tokio::time::Instant::now() + timeout;
    loop {
        match tokio::time::timeout_at(deadline, rx.recv()).await {
            Ok(Ok(event)) => {
                if let Some(found) = pick(&event) {
                    return Some(found);
                }
            }
            Ok(Err(broadcast::error::RecvError::Lagged(_))) => continue,
            Ok(Err(broadcast::error::RecvError::Closed)) | Err(_) => return None,
        }
    }
}
