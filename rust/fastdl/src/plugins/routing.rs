//! Which plugin gets a link: none, every link is a plain download of that address.

use std::time::Duration;

use reqwest::Url;

use super::{PluginCtx, PluginError, Resolved};

/// Resolves `url`; `None` for a direct link (downloaded as it is).
pub async fn resolve(_ctx: &PluginCtx, _url: &Url) -> Option<Result<Resolved, PluginError>> {
    None
}

/// The name of the host plugin that handles `url`: there are none.
pub fn find(_url: &Url) -> Option<&'static str> {
    None
}

/// No link needs more than the engine's usual time to resolve here.
pub fn resolve_timeout(_url: &Url) -> Option<Duration> {
    None
}
