//! The details of titles that were fetched, for the functions that need a title's list of videos.
//!
//! An addon can answer with another title than the one it was asked for. Some honest addons do (their
//! own id for a title that has a well-known one), so the answer is found under both ids. But it does
//! not count as the details of that other title: its list of episodes would decide which episodes of
//! a series in the library are watched. `asked` finds only what was asked for.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};

use stremio_core::types::resource::MetaItem;
use url::Url;

/// More are forgotten, all at once.
const KEPT: usize = 64;

#[derive(Clone)]
pub struct Kept {
    pub meta: Arc<MetaItem>,
    /// The address of the addon that answered.
    pub addon: Url,
    /// Asked for by this id (not: came as the answer to another one).
    asked: bool,
}

#[derive(Default)]
pub struct Metas(Mutex<HashMap<String, Kept>>);

impl Metas {
    fn lock(&self) -> MutexGuard<'_, HashMap<String, Kept>> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Keeps what `addon` answered when it was asked for the title `id`.
    pub fn keep(&self, id: &str, meta: MetaItem, addon: Url) -> Arc<MetaItem> {
        let meta = Arc::new(meta);
        let mut kept = self.lock();
        if kept.len() >= KEPT {
            kept.clear();
        }
        let own_id = &meta.preview.id;
        if own_id != id && !kept.get(own_id).is_some_and(|known| known.asked) {
            kept.insert(own_id.clone(), Kept { meta: meta.clone(), addon: addon.clone(), asked: false });
        }
        kept.insert(id.to_owned(), Kept { meta: meta.clone(), addon, asked: true });
        meta
    }

    /// The details of an earlier run: they stand in until the addon is asked, and take no answer's place.
    pub fn keep_saved(&self, id: &str, meta: MetaItem, addon: Url) -> Arc<MetaItem> {
        self.lock().entry(id.to_owned()).or_insert_with(|| Kept { meta: Arc::new(meta), addon, asked: false }).meta.clone()
    }

    /// The answer for this title, when it was asked for.
    pub fn asked(&self, id: &str) -> Option<Arc<MetaItem>> {
        self.lock().get(id).filter(|kept| kept.asked).map(|kept| kept.meta.clone())
    }

    /// What there is about this title, also when another one was asked for.
    pub fn any(&self, id: &str) -> Option<Kept> {
        self.lock().get(id).cloned()
    }

    pub fn clear(&self) {
        self.lock().clear();
    }
}
