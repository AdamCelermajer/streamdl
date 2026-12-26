//! Android/Linux versions of the helpers in `platform_windows.rs`.

use std::path::PathBuf;

/// ANSI escape sequences: terminals here understand them.
pub fn enable_vt() -> bool {
    true
}

/// Console size as (columns, rows): unknown here.
pub fn console_size() -> (usize, usize) {
    (80, 25)
}

pub fn owns_console() -> bool {
    false
}

/// No user Downloads folder here: the caller always passes the output folder.
pub fn downloads_dir() -> Option<PathBuf> {
    None
}

/// Files are sparse by default on ext4/f2fs: nothing to do.
pub fn set_sparse(_file: &std::fs::File, _sparse: bool) -> std::io::Result<()> {
    Ok(())
}

/// Bytes the file at `path` (`md`: its metadata) takes on the disk, without its holes.
pub fn allocated(_path: &std::path::Path, md: &std::fs::Metadata) -> u64 {
    use std::os::unix::fs::MetadataExt;
    md.blocks() * 512
}

/// True for a rename that can work a moment later (never here: see Windows).
pub fn is_in_use(_e: &std::io::Error) -> bool {
    false
}

/// Free space available to this user on the disk holding `dir`.
pub fn free_space(dir: &std::path::Path) -> Option<u64> {
    use std::os::unix::ffi::OsStrExt;
    let path = std::ffi::CString::new(dir.as_os_str().as_bytes()).ok()?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(path.as_ptr(), &mut st) } != 0 {
        return None;
    }
    Some(st.f_bavail as u64 * st.f_frsize as u64)
}

/// Size of the volume that holds `dir`, in bytes (`f_blocks * f_frsize`).
pub fn total_space(dir: &std::path::Path) -> Option<u64> {
    use std::os::unix::ffi::OsStrExt;
    let path = std::ffi::CString::new(dir.as_os_str().as_bytes()).ok()?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(path.as_ptr(), &mut st) } != 0 {
        return None;
    }
    Some(st.f_blocks as u64 * st.f_frsize as u64).filter(|total| *total > 0)
}
