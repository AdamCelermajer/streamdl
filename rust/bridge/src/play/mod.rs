//! The bytes of a film for the player, handed over in its own memory: no local server lies between.
//! `http.rs`: a film on a web server; a torrent is read by `torrents/read.rs` (on a computer).
//! `mpv.rs` gives them to mpv, `android.rs` to Media3.

#[cfg(target_os = "android")]
mod android;
mod http;
#[cfg(not(target_os = "android"))]
mod mpv;
#[cfg(test)]
mod tests;

#[cfg(not(target_os = "android"))]
pub use mpv::*;

/// Where a film is read from. The player reads and jumps in one thread and may cancel from another.
#[cfg(not(target_os = "android"))]
pub(crate) trait Bytes: Send + Sync {
    /// Waits for at least one byte. 0: the end; below 0: cancelled, or it cannot be read.
    fn read(&self, into: &mut [u8]) -> i64;
    fn seek(&self, to: u64) -> bool;
    /// It can be read from anywhere.
    fn jumps(&self) -> bool {
        true
    }
    fn len(&self) -> Option<u64>;
    /// `read` returns now, and always from here on.
    fn cancel(&self);
}
