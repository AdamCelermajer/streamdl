//! fastdl core: the download engine, the automatic tuning, the download list, and plain links. No user interface and no child processes.

pub mod engine;
pub mod hosts;
#[cfg(test)]
mod lab;
pub mod live;
pub mod manager;
pub mod naming;
mod order;
pub mod net;
pub mod platform;
pub mod plugins;
pub mod progress;
pub mod torrent;
pub mod tuner;
