//! A small runtime for stremio-core's `Ctx` model (profile, addons, library): the same effect
//! loop as stremio-core's own `Runtime`, but it also accepts internal messages (the player
//! progress path needs `Internal::UpdateLibraryItem`) and hands core events to a broadcast
//! channel so async callers can wait for the outcome of an action.

use std::sync::{Arc, RwLock, RwLockReadGuard};
use std::time::Duration;

use futures::FutureExt;
use stremio_core::models::ctx::Ctx as CoreCtx;
use stremio_core::runtime::msg::{Action, ActionCtx, Event, Internal, Msg};
use stremio_core::runtime::{Effect, EffectFuture, Env, Update};
use stremio_core::types::addon::Descriptor;
use tokio::sync::broadcast;

use super::env::AppEnv;

pub struct Core {
    model: RwLock<CoreCtx>,
    events: broadcast::Sender<Event>,
}

impl Core {
    pub fn new(model: CoreCtx) -> Arc<Core> {
        let (events, _) = broadcast::channel(256);
        Arc::new(Core { model: RwLock::new(model), events })
    }

    pub fn model(&self) -> RwLockReadGuard<'_, CoreCtx> {
        self.model.read().unwrap_or_else(|e| e.into_inner())
    }

    /// Subscribe BEFORE dispatching: events are not replayed.
    pub fn subscribe(&self) -> broadcast::Receiver<Event> {
        self.events.subscribe()
    }

    pub fn action(self: &Arc<Self>, action: ActionCtx) {
        self.dispatch(Msg::Action(Action::Ctx(action)));
    }

    pub fn dispatch(self: &Arc<Self>, msg: Msg) {
        let effects = {
            let mut model = self.model.write().unwrap_or_else(|e| e.into_inner());
            Update::<AppEnv>::update(&mut *model, &msg)
        };
        // The lock is released: effects may dispatch again.
        for effect in effects {
            match effect {
                Effect::Msg(msg) => self.output(*msg),
                Effect::Future(EffectFuture::Sequential(fut)) => {
                    let this = self.clone();
                    AppEnv::exec_sequential(fut.map(move |msg| this.output(msg)));
                }
                Effect::Future(EffectFuture::Concurrent(fut)) => {
                    let this = self.clone();
                    AppEnv::exec_concurrent(fut.map(move |msg| this.output(msg)));
                }
            }
        }
    }

    /// Puts the installed addons back to `addons` and saves the profile: for a change of the
    /// list that the account did not take. Only if the list is still `expected` (what that
    /// change left); false if it has changed again meanwhile (a pull from the account, which
    /// is the truth then). Nothing is sent to the account: it still has `addons`.
    /// Also sets a new list as a whole (`replace_addon`, which then sends it to the account).
    pub fn restore_addons(self: &Arc<Self>, expected: &[Descriptor], addons: Vec<Descriptor>) -> bool {
        {
            let mut model = self.model.write().unwrap_or_else(|e| e.into_inner());
            if model.profile.addons != expected {
                return false;
            }
            model.profile.addons = addons;
        }
        // Written to the storage, as after every other change of the profile.
        self.dispatch(Msg::Internal(Internal::ProfileChanged));
        true
    }

    /// A change of the model that stremio-core has no action for. `changed`: what stremio-core
    /// is told afterwards, so that it is written to the storage as after its own changes; not
    /// sent when `change` returns false.
    pub fn edit(self: &Arc<Self>, change: impl FnOnce(&mut CoreCtx) -> bool, changed: Internal) {
        let done = change(&mut self.model.write().unwrap_or_else(|e| e.into_inner()));
        if done {
            self.dispatch(Msg::Internal(changed));
        }
    }

    fn output(self: &Arc<Self>, msg: Msg) {
        match msg {
            Msg::Event(event) => {
                // No receiver is fine. Never log events: some carry the auth key.
                let _ = self.events.send(event);
            }
            Msg::Internal(_) => self.dispatch(msg),
            Msg::Action(_) => {}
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
