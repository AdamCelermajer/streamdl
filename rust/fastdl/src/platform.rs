//! OS-specific helpers, split by target: `platform_windows.rs` (tests on a PC) and
//! `platform_unix.rs` (Android/Linux: the same functions, mostly trivial).

#[cfg(windows)]
#[path = "platform_windows.rs"]
mod imp;

#[cfg(not(windows))]
#[path = "platform_unix.rs"]
mod imp;

pub use imp::*;
