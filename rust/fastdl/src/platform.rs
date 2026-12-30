//! OS-specific helpers, split by target: `platform_windows.rs` (tests on a PC) and
//! `platform_unix.rs` (Android/Linux: the same functions, mostly trivial).

#[cfg(windows)]
#[path = "platform_windows.rs"]
mod imp;

#[cfg(not(windows))]
#[path = "platform_unix.rs"]
mod imp;

pub use imp::*;

/// Writes a small file that takes the place of another by a rename next. It is on the disk after this: else a
/// power cut can leave zeros in that place.
pub fn write_synced(path: &std::path::Path, bytes: &[u8]) -> std::io::Result<()> {
    let mut file = std::fs::File::create(path)?;
    std::io::Write::write_all(&mut file, bytes)?;
    file.sync_all()
}

/// Renames a file, over the one that is there. On Windows another program can have either of them
/// open for a moment (a virus scanner looks at every new file): it is tried again for a second.
pub fn rename(from: &std::path::Path, to: &std::path::Path) -> std::io::Result<()> {
    rename_if(from, to, || true)
}

/// The same, but never over a file that is there.
pub fn rename_new(from: &std::path::Path, to: &std::path::Path) -> std::io::Result<()> {
    rename_if(from, to, || std::fs::symlink_metadata(to).is_err())
}

fn rename_if(from: &std::path::Path, to: &std::path::Path, free: impl Fn() -> bool) -> std::io::Result<()> {
    let mut tries = 10;
    loop {
        if !free() {
            return Err(std::io::ErrorKind::AlreadyExists.into());
        }
        match std::fs::rename(from, to) {
            Err(e) if is_in_use(&e) && tries > 0 => {
                tries -= 1;
                std::thread::sleep(std::time::Duration::from_millis(100));
            }
            result => return result,
        }
    }
}
