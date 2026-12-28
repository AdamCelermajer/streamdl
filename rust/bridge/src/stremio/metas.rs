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

/// For one more, the one that was not needed for the longest time is forgotten.
const KEPT: usize = 64;

#[derive(Clone)]
pub struct Kept {
    pub meta: Arc<MetaItem>,
    /// The address of the addon that answered.
    pub addon: Url,
    /// Asked for by this id (not: came as the answer to another one).
    asked: bool,
    /// Higher: used later.
    used: u64,
}

#[derive(Default)]
struct Titles {
    by_id: HashMap<String, Kept>,
    uses: u64,
    /// See `Metas::opened`.
    open: Option<String>,
}

impl Titles {
    fn get(&mut self, id: &str) -> Option<&Kept> {
        self.uses += 1;
        let kept = self.by_id.get_mut(id)?;
        kept.used = self.uses;
        Some(kept)
    }

    fn put(&mut self, id: &str, meta: Arc<MetaItem>, addon: Url, asked: bool) {
        if self.by_id.len() >= KEPT && !self.by_id.contains_key(id) {
            // (Under both of its ids.)
            let open = self.open.as_ref().and_then(|id| self.by_id.get(id)).map(|kept| kept.meta.clone());
            let others = self.by_id.iter().filter(|(_, kept)| !open.as_ref().is_some_and(|open| Arc::ptr_eq(open, &kept.meta)));
            if let Some(oldest) = others.min_by_key(|(_, kept)| kept.used).map(|(id, _)| id.clone()) {
                self.by_id.remove(&oldest);
            }
        }
        self.uses += 1;
        self.by_id.insert(id.to_owned(), Kept { meta, addon, asked, used: self.uses });
    }
}

#[derive(Default)]
pub struct Metas(Mutex<Titles>);

impl Metas {
    fn lock(&self) -> MutexGuard<'_, Titles> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The user opened this title: its details stay, however many others are asked for, until another one is opened.
    pub fn opened(&self, id: &str) {
        self.lock().open = Some(id.to_owned());
    }

    /// Keeps what `addon` answered when it was asked for the title `id`.
    pub fn keep(&self, id: &str, meta: MetaItem, addon: Url) -> Arc<MetaItem> {
        let meta = Arc::new(meta);
        let mut titles = self.lock();
        let own_id = &meta.preview.id;
        if own_id != id && !titles.get(own_id).is_some_and(|known| known.asked) {
            titles.put(own_id, meta.clone(), addon.clone(), false);
        }
        titles.put(id, meta.clone(), addon, true);
        meta
    }

    /// The details of an earlier run: they stand in until the addon is asked, and take no answer's place.
    pub fn keep_saved(&self, id: &str, meta: MetaItem, addon: Url) -> Arc<MetaItem> {
        let mut titles = self.lock();
        if let Some(known) = titles.get(id) {
            return known.meta.clone();
        }
        let meta = Arc::new(meta);
        titles.put(id, meta.clone(), addon, false);
        meta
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
        *self.lock() = Titles::default();
    }
}
