//! iOS: there is no torrent engine (`mod.rs` on Android), so torrents do not work there.
//! This has the names the rest of the bridge uses, and does nothing.

use std::collections::HashSet;
use std::sync::Arc;

use fastdl::manager::ItemId;
use fastdl::torrent::TorrentRequest;

use crate::ctx::Ctx;
use crate::types::*;

pub(crate) const FIRST_ID: ItemId = 1 << 40;

#[derive(Clone, Default)]
pub(crate) struct Rules;

pub(crate) struct Torrents;

impl Torrents {
    pub fn new(_: Arc<Ctx>, _: Rules) -> Arc<Torrents> {
        Arc::new(Torrents)
    }
    pub fn set_queue(self: &Arc<Self>, _: impl Fn() -> Option<HashSet<String>> + Send + Sync + 'static) {}
    pub async fn watch(self: &Arc<Self>, _: &TorrentRequest) -> CoreResult<PlayableStream> {
        Err(CoreError::unsupported("Torrents do not work on this device"))
    }
    pub fn release(&self, _: &str, _: bool) {}
    pub fn turn_off(self: &Arc<Self>) {}
    pub async fn stop(self: &Arc<Self>) {}
    pub fn status(&self, _: &TorrentRequest) -> Option<TorrentStatus> {
        None
    }
    pub async fn discard(self: &Arc<Self>, _: &str) {}
}

pub(crate) fn hash_of(info_hash: &str) -> Option<String> {
    Some(info_hash.trim().to_ascii_lowercase())
}
