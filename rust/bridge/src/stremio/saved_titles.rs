//! The details of the titles opened last, on disk: a title's page opens with them, and what its
//! addon answers now takes their place. Sealed with the storage key (an addon's address can hold
//! the user's keys); without one nothing is saved. Everything here reads or writes files: not for
//! a runtime thread.

use std::hash::{DefaultHasher, Hash, Hasher};
use std::path::PathBuf;
use std::time::SystemTime;

use serde::{Deserialize, Serialize};
use stremio_core::types::resource::MetaItem;
use url::Url;

use crate::ctx::Ctx;

/// The ones opened longest ago go.
const KEPT: usize = 100;
/// A larger one is not saved.
const MAX_BYTES: usize = 2 << 20;

#[derive(Serialize, Deserialize)]
pub struct SavedTitle {
    uid: Option<String>,
    kind: String,
    id: String,
    /// The address of the addon that answered.
    pub addon: Url,
    pub meta: MetaItem,
}

fn dir(ctx: &Ctx) -> PathBuf {
    ctx.cache_dir.join("titles")
}

fn file(ctx: &Ctx, uid: &Option<String>, kind: &str, id: &str) -> PathBuf {
    let mut hasher = DefaultHasher::new();
    (uid, kind, id).hash(&mut hasher);
    dir(ctx).join(format!("{:016x}", hasher.finish()))
}

pub fn save(ctx: &Ctx, uid: Option<String>, kind: String, id: String, addon: Url, meta: MetaItem) {
    let path = file(ctx, &uid, &kind, &id);
    let Ok(json) = serde_json::to_vec(&SavedTitle { uid, kind, id, addon, meta }) else { return };
    let Some(sealed) = Some(json).filter(|json| json.len() <= MAX_BYTES).and_then(|json| ctx.seal(&json)) else { return };
    // A file that is cut off (a kill in the middle) does not open, and counts as not there.
    if let Err(e) = std::fs::create_dir_all(dir(ctx)).and_then(|_| std::fs::write(&path, sealed)) {
        log::warn!("a title's details were not saved: {}", e.kind());
    }
    let Ok(entries) = std::fs::read_dir(dir(ctx)) else { return };
    let mut files: Vec<(SystemTime, PathBuf)> =
        entries.flatten().filter_map(|f| Some((f.metadata().ok()?.modified().ok()?, f.path()))).collect();
    if files.len() > KEPT {
        files.sort();
        for (_, old) in &files[..files.len() - KEPT] {
            let _ = std::fs::remove_file(old);
        }
    }
}

pub fn read(ctx: &Ctx, uid: Option<String>, kind: &str, id: &str) -> Option<SavedTitle> {
    let json = ctx.open(&std::fs::read(file(ctx, &uid, kind, id)).ok()?)?;
    let saved: SavedTitle = serde_json::from_slice(&json).ok()?;
    (saved.uid == uid && saved.kind == kind && saved.id == id).then_some(saved)
}

/// The account was left.
pub fn forget(ctx: &Ctx) {
    let _ = std::fs::remove_dir_all(dir(ctx));
}
