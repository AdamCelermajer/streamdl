//! The bytes of a film for mpv on a computer, handed over in its own memory: mpv calls these
//! functions (its `stream_cb.h`) from the thread that takes the film apart. No local server and no
//! JVM lie between. `http.rs`: a film on a web server; a torrent is read by `torrents/read.rs`.

mod http;
#[cfg(test)]
mod tests;

use std::collections::BTreeMap;
use std::ffi::{c_char, c_int, c_void, CStr};
use std::sync::atomic::{AtomicUsize, Ordering::Relaxed};
use std::sync::{Arc, Mutex, MutexGuard};

/// Where a film is read from. mpv reads and jumps in one thread and may cancel from another.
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

/// mpv's `mpv_stream_cb_info`.
#[repr(C)]
pub struct Info {
    cookie: *mut c_void,
    read: extern "C" fn(*mut c_void, *mut u8, u64) -> i64,
    seek: Option<extern "C" fn(*mut c_void, i64) -> i64>,
    size: extern "C" fn(*mut c_void) -> i64,
    close: extern "C" fn(*mut c_void),
    cancel: extern "C" fn(*mut c_void),
}

const UNSUPPORTED: i64 = -18;
const LOADING_FAILED: c_int = -13;
/// Addresses that are known at once. (One is used at a time; the next episode has its own.)
const MAX_KNOWN: usize = 8;

#[derive(Clone)]
enum Film {
    Http(Arc<http::Film>),
    Torrent(String),
}

static KNOWN: Mutex<BTreeMap<u64, Film>> = Mutex::new(BTreeMap::new());

fn known() -> MutexGuard<'static, BTreeMap<u64, Film>> {
    KNOWN.lock().unwrap_or_else(|e| e.into_inner())
}

unsafe fn text<'a>(p: *const c_char) -> &'a str {
    if p.is_null() { "" } else { CStr::from_ptr(p).to_str().unwrap_or("") }
}

/// `url` will be opened by mpv as `streamdl://<the number returned>`; a web server is asked for it
/// now. `headers`: lines of "Name: value"; those that can be a secret go to the link's own server
/// only. 0: mpv has to open it by itself.
///
/// # Safety
/// Both are C strings.
#[no_mangle]
pub unsafe extern "C" fn streamdl_film(url: *const c_char, headers: *const c_char) -> u64 {
    let url = text(url);
    let film = if crate::torrents::is_ours(url) {
        Film::Torrent(url.to_owned())
    } else {
        match http::Film::new(url, text(headers)) {
            Some(film) => Film::Http(film),
            None => return 0,
        }
    };
    let mut known = known();
    let id = known.last_key_value().map_or(1, |(id, _)| id + 1);
    known.insert(id, film);
    while known.len() > MAX_KNOWN {
        known.pop_first();
    }
    id
}

/// Whether mpv has to read the film with this number by itself: it turned out to be a playlist, or its server is an unusual one.
#[no_mangle]
pub extern "C" fn streamdl_is_playlist(id: u64) -> bool {
    matches!(known().get(&id), Some(Film::Http(film)) if film.is_playlist())
}

/// Nobody waits for this film any more. (Before mpv has opened it, mpv could only wait, too.)
#[no_mangle]
pub extern "C" fn streamdl_stop(id: u64) {
    if let Some(Film::Http(film)) = known().get(&id) {
        film.cancel();
    }
}

/// mpv's `mpv_stream_cb_open_ro_fn`.
///
/// # Safety
/// Called by mpv, with its own arguments.
#[no_mangle]
pub unsafe extern "C" fn streamdl_open(_: *mut c_void, uri: *const c_char, info: *mut Info) -> c_int {
    let id = text(uri).rsplit('/').next().and_then(|id| id.parse::<u64>().ok());
    let known = id.and_then(|id| known().get(&id).cloned());
    let film: Option<Arc<dyn Bytes>> = match known {
        Some(Film::Http(film)) => film.is_film().then_some(film),
        Some(Film::Torrent(url)) => crate::torrents::read(&url),
        None => None,
    };
    let Some(film) = film.filter(|_| !info.is_null()) else { return LOADING_FAILED };
    let seek = film.jumps().then_some(seek as extern "C" fn(*mut c_void, i64) -> i64);
    info.write(Info { cookie: opened(film), read, seek, size, close, cancel });
    0
}

/// What mpv has open. It gets a number for each, not a pointer: it may still cancel for a moment what it has closed.
static OPEN: Mutex<BTreeMap<usize, Arc<dyn Bytes>>> = Mutex::new(BTreeMap::new());

fn open() -> MutexGuard<'static, BTreeMap<usize, Arc<dyn Bytes>>> {
    OPEN.lock().unwrap_or_else(|e| e.into_inner())
}

fn opened(film: Arc<dyn Bytes>) -> *mut c_void {
    static LAST: AtomicUsize = AtomicUsize::new(0);
    let number = LAST.fetch_add(1, Relaxed) + 1;
    open().insert(number, film);
    number as *mut c_void
}

fn film(cookie: *mut c_void) -> Option<Arc<dyn Bytes>> {
    open().get(&(cookie as usize)).cloned()
}

extern "C" fn read(cookie: *mut c_void, into: *mut u8, max: u64) -> i64 {
    let max = usize::try_from(max).unwrap_or(0).min(1 << 30);
    // SAFETY: mpv's buffer of this size.
    film(cookie).map_or(-1, |film| film.read(unsafe { std::slice::from_raw_parts_mut(into, max) }))
}

extern "C" fn seek(cookie: *mut c_void, to: i64) -> i64 {
    let can = u64::try_from(to).is_ok_and(|at| film(cookie).is_some_and(|film| film.seek(at)));
    if can { to } else { UNSUPPORTED }
}

extern "C" fn size(cookie: *mut c_void) -> i64 {
    film(cookie).and_then(|film| film.len()).and_then(|n| i64::try_from(n).ok()).unwrap_or(UNSUPPORTED)
}

extern "C" fn close(cookie: *mut c_void) {
    cancel(cookie);
    let film = open().remove(&(cookie as usize));
    drop(film);
}

extern "C" fn cancel(cookie: *mut c_void) {
    if let Some(film) = film(cookie) {
        film.cancel();
    }
}
