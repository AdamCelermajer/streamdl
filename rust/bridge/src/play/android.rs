//! What Media3's thread that takes the film apart calls: `FilmBytes` in FilmDataSource.kt. By hand, not
//! with UniFFI: a film of 100 Mbit/s is hundreds of calls a second, and here each byte is copied once,
//! into the player's own array.

use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use jni_sys::{jboolean, jbyteArray, jdouble, jint, jlong, jobject, jstring, JNIEnv};

use super::http::{Answer, Film, Problem, Read, Room};

/// What is open. Kotlin has a number for each, not a pointer: it may still ask for what it has closed.
static OPEN: Mutex<BTreeMap<i64, Arc<Film>>> = Mutex::new(BTreeMap::new());

fn open() -> MutexGuard<'static, BTreeMap<i64, Arc<Film>>> {
    OPEN.lock().unwrap_or_else(|e| e.into_inner())
}

fn film(number: jlong) -> Option<Arc<Film>> {
    open().get(&number).cloned()
}

fn room(ahead: jlong, behind: jlong) -> Room {
    let bytes = |n: jlong| u64::try_from(n).unwrap_or(0);
    Room { ahead: bytes(ahead).max(Room::SMALL.ahead), behind: bytes(behind).max(Room::SMALL.behind), ..Room::SMALL }
}

// The numbers of `FilmBytes`.
const WAITS: jint = 0;
const FILM: jint = 1;
const END: jint = -1;
const OVER: jint = -2;
const NOT_FOR_THIS: jint = -3;
const LOST: jint = -4;
const SILENT: jint = -5;
/// And above it the status of the server's answer.
const REFUSED: jint = -1000;

fn number_of(problem: Problem) -> jint {
    match problem {
        Problem::Refused(status) => REFUSED - jint::from(status),
        Problem::Silent => SILENT,
        Problem::Lost | Problem::Strange => LOST,
    }
}

fn soon(ms: jint) -> Instant {
    Instant::now() + Duration::from_millis(u64::try_from(ms).unwrap_or(0))
}

/// What was freed goes to the system at once: of so many large blocks the process would keep some for itself.
fn give_back() {
    extern "C" {
        fn mallopt(what: std::ffi::c_int, value: std::ffi::c_int) -> std::ffi::c_int;
    }
    const PURGE: std::ffi::c_int = -101;
    // SAFETY: any thread may call it; what an older Android does not know it leaves.
    unsafe { mallopt(PURGE, 0) };
}

/// UTF-8 from Java's array.
unsafe fn text(env: *mut JNIEnv, bytes: jbyteArray) -> String {
    let len = ((**env).v1_1.GetArrayLength)(env, bytes);
    let mut text = vec![0u8; usize::try_from(len).unwrap_or(0)];
    ((**env).v1_1.GetByteArrayRegion)(env, bytes, 0, len, text.as_mut_ptr().cast());
    String::from_utf8_lossy(&text).into_owned()
}

/// Asks for the film at `url`. 0: not a link for this. `headers`: lines of "Name: value".
///
/// # Safety
/// These functions are called by the Java machine, with its own arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_dev_streamdl_app_player_FilmBytes_open(env: *mut JNIEnv, _: jobject, url: jbyteArray, headers: jbyteArray, ahead: jlong, behind: jlong) -> jlong {
    let Some(film) = Film::new(&text(env, url), &text(env, headers), room(ahead, behind)) else { return 0 };
    let mut open = open();
    static LAST: Mutex<i64> = Mutex::new(0);
    let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
    *last += 1;
    open.insert(*last, film);
    *last
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_answer(_: *mut JNIEnv, _: jobject, number: jlong, ms: jint) -> jint {
    let Some(film) = film(number) else { return OVER };
    match film.answer(soon(ms)) {
        (Answer::Waiting, _) => WAITS,
        // (All or nothing: Media3's own way with such a server is as good.)
        (Answer::Film, _) if film.sends_parts() => FILM,
        (Answer::Film | Answer::NotForThis, _) => NOT_FOR_THIS,
        (Answer::Failed, _) if self::film(number).is_none() => OVER,
        (Answer::Failed, problem) => number_of(problem),
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_length(_: *mut JNIEnv, _: jobject, number: jlong) -> jlong {
    film(number).and_then(|film| film.len()).and_then(|n| n.try_into().ok()).unwrap_or(-1)
}

/// The address the link has led to, a line break, and the type its server names.
///
/// # Safety
/// As above.
#[no_mangle]
pub unsafe extern "system" fn Java_dev_streamdl_app_player_FilmBytes_about(env: *mut JNIEnv, _: jobject, number: jlong) -> jstring {
    let (url, kind) = film(number).map(|film| film.about()).unwrap_or_default();
    // (Both are ASCII.)
    let about = std::ffi::CString::new(format!("{url}\n{kind}")).unwrap_or_default();
    ((**env).v1_1.NewStringUTF)(env, about.as_ptr())
}

/// The bytes from `at` on, into `into`. How many, or one of the numbers above; [WAITS] after `ms` without any.
///
/// # Safety
/// As above.
#[no_mangle]
pub unsafe extern "system" fn Java_dev_streamdl_app_player_FilmBytes_read(env: *mut JNIEnv, _: jobject, number: jlong, at: jlong, into: jbyteArray, offset: jint, max: jint, ms: jint) -> jint {
    let (Some(film), Ok(at), Ok(most)) = (film(number), u64::try_from(at), usize::try_from(max)) else { return OVER };
    let mut put = |n: usize, part: &[u8]| {
        // (Java checks the place itself; `n` and the part lie within `max`.)
        ((**env).v1_1.SetByteArrayRegion)(env, into, offset + n as jint, part.len() as jint, part.as_ptr().cast());
    };
    match film.read_at(Some(at), most, Some(soon(ms)), &mut put) {
        Read::Bytes(n) => n as jint,
        Read::End => END,
        Read::Waits => WAITS,
        Read::Failed(problem) => number_of(problem),
        Read::Over => OVER,
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_lasts(_: *mut JNIEnv, _: jobject, number: jlong, secs: jdouble) {
    if let Some(film) = film(number) {
        film.lasts(secs);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_holds(_: *mut JNIEnv, _: jobject, number: jlong, secs: jdouble) -> jboolean {
    film(number).is_none_or(|film| film.holds(secs))
}

/// How many times faster than the film plays its bytes came in; 0: not known (yet).
#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_pace(_: *mut JNIEnv, _: jobject, number: jlong) -> jdouble {
    film(number).map_or(0., |film| film.pace())
}

/// How it went so far, in one line for the log.
///
/// # Safety
/// As above.
#[no_mangle]
pub unsafe extern "system" fn Java_dev_streamdl_app_player_FilmBytes_tale(env: *mut JNIEnv, _: jobject, number: jlong) -> jstring {
    // (It is ASCII.)
    let tale = std::ffi::CString::new(film(number).map(|film| film.tale()).unwrap_or_default()).unwrap_or_default();
    ((**env).v1_1.NewStringUTF)(env, tale.as_ptr())
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_room(_: *mut JNIEnv, _: jobject, number: jlong, ahead: jlong, behind: jlong) {
    if let Some(film) = film(number) {
        film.set_room(room(ahead, behind));
        give_back();
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_streamdl_app_player_FilmBytes_close(_: *mut JNIEnv, _: jobject, number: jlong) {
    let film = open().remove(&number);
    if let Some(film) = film {
        film.cancel();
        give_back();
    }
}
