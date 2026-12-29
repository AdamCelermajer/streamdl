//! A short diary of the downloads, on this device only: when they stopped, why, and when they went
//! on. Somebody whose downloads stand still can copy it from Settings. Never in it: titles, file
//! names, addresses, names of addons; a download is the first four signs of its random id.

use std::io::Write;
use std::path::PathBuf;
use std::sync::Mutex;

/// It is cut to its newer half at this size.
const MOST: u64 = 64 * 1024;

pub struct Diary {
    file: Mutex<PathBuf>,
}

impl Diary {
    pub fn new(data_dir: &std::path::Path) -> Diary {
        Diary { file: Mutex::new(data_dir.join("downloads.log")) }
    }

    pub fn write(&self, text: &str) {
        let file = self.file.lock().unwrap_or_else(|e| e.into_inner());
        if std::fs::metadata(&*file).is_ok_and(|m| m.len() > MOST) {
            let all = std::fs::read_to_string(&*file).unwrap_or_default();
            let half = all.ceil_char_boundary(all.len() / 2);
            let newer = all[half..].split_once('\n').map_or("", |(_, rest)| rest);
            let _ = std::fs::write(&*file, newer);
        }
        let line = format!("{} {}\n", chrono::Utc::now().format("%m-%d %H:%M:%SZ"), text.replace('\n', " "));
        let _ = std::fs::OpenOptions::new().create(true).append(true).open(&*file).and_then(|mut f| f.write_all(line.as_bytes()));
    }

    pub fn read(&self) -> String {
        std::fs::read_to_string(&*self.file.lock().unwrap_or_else(|e| e.into_inner())).unwrap_or_default()
    }
}

/// What a message says, without anything in it that could name a server or an addon.
pub fn plain(message: &str) -> String {
    const KNOWN: [&str; 12] = [
        "Waiting for a network connection",
        "Waiting for Wi-Fi",
        "Waiting for the network",
        "Goes on after the film",
        "Stopped by the system for now",
        "Trying another stream",
        "The server does not answer",
        "Your network may be blocking this server",
        "connection stalled",
        "connection error",
        "could not connect",
        "the download ended early",
    ];
    if let Some(known) = KNOWN.iter().find(|k| message.starts_with(**k)) {
        return known.to_string();
    }
    let code: String = message.strip_prefix("HTTP ").unwrap_or("").chars().take_while(char::is_ascii_digit).collect();
    if code.is_empty() { "another reason".into() } else { format!("HTTP {code}") }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn it_names_nobody() {
        assert_eq!(plain("HTTP 503 Service Unavailable (retry 1/5)"), "HTTP 503");
        assert_eq!(plain("could not connect: cdn.example.org refused"), "could not connect");
        assert_eq!(plain("Asking Some Addon for a fresh link"), "another reason");
    }

    #[test]
    fn it_stays_small() {
        let tmp = tempfile::tempdir().unwrap();
        let diary = Diary::new(tmp.path());
        for n in 0..4000 {
            diary.write(&format!("line {n} \u{e9} of the diary"));
        }
        let text = diary.read();
        assert!(text.len() as u64 <= MOST + 200 && text.ends_with("line 3999 \u{e9} of the diary\n"));
        assert!(text.lines().all(|l| l.contains("Z line ")), "a line was cut");
    }
}
