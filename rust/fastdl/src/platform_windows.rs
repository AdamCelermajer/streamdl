//! Windows-specific helpers: console setup, the user's Downloads folder, and child processes that
//! end with FastDL.

use std::ffi::OsString;
use std::os::windows::ffi::OsStringExt;
use std::path::PathBuf;

use windows_sys::Win32::Foundation::INVALID_HANDLE_VALUE;
use windows_sys::Win32::System::Com::CoTaskMemFree;
use windows_sys::Win32::System::Console::{
    GetConsoleMode, GetConsoleProcessList, GetConsoleScreenBufferInfo, GetStdHandle, SetConsoleMode,
    CONSOLE_SCREEN_BUFFER_INFO, ENABLE_PROCESSED_OUTPUT, ENABLE_VIRTUAL_TERMINAL_PROCESSING,
    STD_OUTPUT_HANDLE,
};
use windows_sys::Win32::UI::Shell::{FOLDERID_Downloads, SHGetKnownFolderPath};

/// Turns on ANSI escape-sequence support for stdout. Returns false when stdout is not a
/// console (redirected to a file or pipe) or the console cannot do it.
pub fn enable_vt() -> bool {
    unsafe {
        let h = GetStdHandle(STD_OUTPUT_HANDLE);
        if h.is_null() || h == INVALID_HANDLE_VALUE {
            return false;
        }
        let mut mode = 0u32;
        if GetConsoleMode(h, &mut mode) == 0 {
            return false;
        }
        if mode & ENABLE_VIRTUAL_TERMINAL_PROCESSING != 0 {
            return true;
        }
        SetConsoleMode(h, mode | ENABLE_PROCESSED_OUTPUT | ENABLE_VIRTUAL_TERMINAL_PROCESSING) != 0
    }
}

/// Visible console window size as (columns, rows); (80, 25) if unknown.
pub fn console_size() -> (usize, usize) {
    unsafe {
        let h = GetStdHandle(STD_OUTPUT_HANDLE);
        let mut info: CONSOLE_SCREEN_BUFFER_INFO = std::mem::zeroed();
        if !h.is_null() && h != INVALID_HANDLE_VALUE && GetConsoleScreenBufferInfo(h, &mut info) != 0 {
            let w = info.srWindow.Right as i32 - info.srWindow.Left as i32 + 1;
            let r = info.srWindow.Bottom as i32 - info.srWindow.Top as i32 + 1;
            if w > 0 && r > 0 {
                return (w as usize, r as usize);
            }
        }
        (80, 25)
    }
}

/// True when this process is the only one attached to its console: the window was opened
/// just for us (double-click or drag-and-drop) and disappears as soon as we exit.
pub fn owns_console() -> bool {
    unsafe {
        let mut pids = [0u32; 4];
        GetConsoleProcessList(pids.as_mut_ptr(), pids.len() as u32) == 1
    }
}

/// The user's Downloads folder (respects a relocated Downloads folder).
pub fn downloads_dir() -> Option<PathBuf> {
    unsafe {
        let mut p: *mut u16 = std::ptr::null_mut();
        let hr = SHGetKnownFolderPath(&FOLDERID_Downloads, 0 as _, std::ptr::null_mut(), &mut p);
        let mut result = None;
        if hr >= 0 && !p.is_null() {
            let mut len = 0usize;
            while *p.add(len) != 0 {
                len += 1;
            }
            let s = OsString::from_wide(std::slice::from_raw_parts(p, len));
            if !s.is_empty() {
                result = Some(PathBuf::from(s));
            }
        }
        if !p.is_null() {
            CoTaskMemFree(p as *const _);
        }
        result.or_else(|| std::env::var_os("USERPROFILE").map(|h| PathBuf::from(h).join("Downloads")))
    }
}

/// Marks a file as sparse: parts never written take no disk space, and writing far into the
/// file does not first fill everything before it with zeros (NTFS does that for normal files,
/// which stalls the first write of a connection that starts deep into a big file). With
/// `false`, turns the file back into a normal one (instant once every byte was written).
pub fn set_sparse(file: &std::fs::File, sparse: bool) -> std::io::Result<()> {
    use std::os::windows::io::AsRawHandle;
    use windows_sys::Win32::System::IO::DeviceIoControl;
    use windows_sys::Win32::System::Ioctl::{FILE_SET_SPARSE_BUFFER, FSCTL_SET_SPARSE};
    let input = FILE_SET_SPARSE_BUFFER { SetSparse: sparse };
    let mut returned = 0u32;
    let ok = unsafe {
        DeviceIoControl(
            file.as_raw_handle() as _,
            FSCTL_SET_SPARSE,
            &input as *const FILE_SET_SPARSE_BUFFER as *const _,
            std::mem::size_of::<FILE_SET_SPARSE_BUFFER>() as u32,
            std::ptr::null_mut(),
            0,
            &mut returned,
            std::ptr::null_mut(),
        )
    };
    if ok == 0 {
        Err(std::io::Error::last_os_error())
    } else {
        Ok(())
    }
}

/// Bytes the file at `path` (`md`: its metadata) takes on the disk, without its holes. What was
/// written in the last seconds may not be counted yet.
pub fn allocated(path: &std::path::Path, md: &std::fs::Metadata) -> u64 {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Foundation::{GetLastError, SetLastError};
    use windows_sys::Win32::Storage::FileSystem::{GetCompressedFileSizeW, INVALID_FILE_SIZE};
    let wide: Vec<u16> = path.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
    let mut high = 0u32;
    let low = unsafe {
        SetLastError(0);
        GetCompressedFileSizeW(wide.as_ptr(), &mut high)
    };
    if low == INVALID_FILE_SIZE && unsafe { GetLastError() } != 0 {
        return md.len();
    }
    (high as u64) << 32 | low as u64
}

/// True for a rename that can work a moment later: a scanner or a player has the file open
/// (ERROR_ACCESS_DENIED, ERROR_SHARING_VIOLATION, ERROR_LOCK_VIOLATION).
pub fn is_in_use(e: &std::io::Error) -> bool {
    matches!(e.raw_os_error(), Some(5 | 32 | 33))
}

/// Free space available to this user on the disk holding `dir`.
pub fn free_space(dir: &std::path::Path) -> Option<u64> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let wide: Vec<u16> = dir.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
    let mut avail = 0u64;
    let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), &mut avail, std::ptr::null_mut(), std::ptr::null_mut()) };
    (ok != 0).then_some(avail)
}

/// Size of the volume that holds `dir`, in bytes (the caller's quota, if one is set).
pub fn total_space(dir: &std::path::Path) -> Option<u64> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let wide: Vec<u16> = dir.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
    let mut total = 0u64;
    let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), std::ptr::null_mut(), &mut total, std::ptr::null_mut()) };
    (ok != 0 && total > 0).then_some(total)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sparse_and_free_space() {
        let dir = std::env::temp_dir();
        assert!(free_space(&dir).is_some_and(|f| f > 0));
        let p = dir.join(format!("fastdl-sparse-test-{}.bin", std::process::id()));
        let f = std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(true).open(&p).unwrap();
        set_sparse(&f, true).unwrap();
        f.set_len(65536).unwrap();
        assert!(allocated(&p, &f.metadata().unwrap()) < 65536, "nothing is written yet");
        std::os::windows::fs::FileExt::seek_write(&f, &[7u8; 65536], 0).unwrap();
        // (What is written gets its room when it goes to the disk, a few seconds later by itself.)
        f.sync_all().unwrap();
        assert!(allocated(&p, &f.metadata().unwrap()) >= 65536);
        set_sparse(&f, false).unwrap();
        drop(f);
        std::fs::remove_file(&p).unwrap();
    }
}
