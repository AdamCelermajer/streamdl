//! The people who sent something of a torrent, for the next time it is opened: it begins with them. Trackers
//! and the directory (DHT) name hundreds of addresses, and most of those never answer.
//!
//! One small file, a line for each torrent, the last used first: `<info hash> <day> <address> <address> ...`.
//! Encrypted (`Ctx::seal`), as it tells what was watched; without a storage key nothing is kept.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{SystemTime, UNIX_EPOCH};

use super::store::write_whole;
use crate::ctx::Ctx;

const TORRENTS: usize = 200;
const PEOPLE: usize = 50;
/// So many who sent something are enough: those of the last time are forgotten.
const ENOUGH: usize = 10;
/// Addresses at home change.
const DAYS: u64 = 14;

pub(super) struct People {
    ctx: Arc<Ctx>,
    file: Mutex<PathBuf>,
}

fn today() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |t| t.as_secs() / 86400)
}

fn day_of(line: &str) -> u64 {
    line.split(' ').nth(1).and_then(|d| d.parse().ok()).unwrap_or(0)
}

fn people_of(line: &str) -> impl Iterator<Item = SocketAddr> + '_ {
    line.split(' ').skip(2).filter_map(|a| a.parse().ok())
}

impl People {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        let file = Mutex::new(ctx.data_dir.join("torrent-people"));
        People { ctx, file }
    }

    fn file(&self) -> MutexGuard<'_, PathBuf> {
        self.file.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn read(&self, file: &PathBuf) -> String {
        let text = std::fs::read(file).ok().and_then(|sealed| self.ctx.open(&sealed));
        text.and_then(|t| String::from_utf8(t).ok()).unwrap_or_default()
    }

    pub fn of(&self, hash: &str) -> Vec<SocketAddr> {
        let all = self.read(&self.file());
        let line = all.lines().find(|l| l.split(' ').next() == Some(hash));
        line.filter(|l| day_of(l) + DAYS >= today()).map(|l| people_of(l).take(PEOPLE).collect()).unwrap_or_default()
    }

    /// `sent`: who sent how much this time.
    pub fn remember(&self, hash: &str, mut sent: Vec<(SocketAddr, u64)>) {
        sent.retain(|(_, bytes)| *bytes > 0);
        if sent.is_empty() {
            return;
        }
        sent.sort_unstable_by_key(|(_, bytes)| std::cmp::Reverse(*bytes));
        let mut people: Vec<SocketAddr> = sent.into_iter().map(|(who, _)| who).collect();
        let file = self.file();
        let all = self.read(&file);
        let (mine, others): (Vec<&str>, Vec<&str>) = all.lines().partition(|l| l.split(' ').next() == Some(hash));
        if people.len() < ENOUGH {
            let before: Vec<_> = mine.into_iter().flat_map(people_of).filter(|who| !people.contains(who)).collect();
            people.extend(before);
        }
        let mut text = format!("{hash} {}", today());
        people.iter().take(PEOPLE).for_each(|who| text.extend([" ", &who.to_string()]));
        for line in others.into_iter().filter(|l| day_of(l) + DAYS >= today()).take(TORRENTS - 1) {
            text.extend(["\n", line]);
        }
        let Some(sealed) = self.ctx.seal(text.as_bytes()) else { return };
        if let Err(e) = write_whole(&file, &sealed) {
            log::debug!("the people of a torrent were not saved: {}", e.kind());
        }
    }

    pub fn forget(&self) {
        let _ = std::fs::remove_file(&*self.file());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::offline::tests::test_ctx_with;

    #[test]
    fn people_are_remembered() {
        let dir = tempfile::tempdir().unwrap();
        let (ctx, _) = test_ctx_with(dir.path(), true, Some(vec![7; 32]));
        let people = People::new(ctx.clone());
        let file = people.file().clone();
        let write = |text: &str| std::fs::write(&file, ctx.seal(text.as_bytes()).unwrap()).unwrap();
        let who = |n: u16| SocketAddr::from(([1, 2, 3, 4], n));
        let (a, b) = ("a".repeat(40), "b".repeat(40));
        assert!(people.of(&a).is_empty());
        people.remember(&a, vec![(who(1), 5), (who(2), 0), (who(3), 9), ("[2001:db8::1]:6881".parse().unwrap(), 7)]);
        assert_eq!(people.of(&a), [who(3), "[2001:db8::1]:6881".parse().unwrap(), who(1)]);
        // Nobody sent anything this time: those of the last time stay. Only few: they stay behind the new ones.
        people.remember(&a, vec![(who(8), 0)]);
        people.remember(&a, vec![(who(9), 1), (who(1), 1)]);
        assert_eq!(people.of(&a).len(), 4);
        assert_eq!(people.of(&a)[2], who(3));
        people.remember(&b, (1..=300).map(|n| (who(n), u64::from(n))).collect());
        assert_eq!(people.of(&b), (251..=300).rev().map(who).collect::<Vec<_>>());
        // Many send now: the old ones go.
        people.remember(&a, (21..=30).map(|n| (who(n), 1)).collect());
        assert!(people.of(&a).len() == 10 && !people.of(&a).contains(&who(3)));

        // Not for ever, and not more than fits.
        write(&people.read(&file).replace(&format!(" {} ", today()), &format!(" {} ", today() - DAYS - 1)));
        assert!(people.of(&a).is_empty());
        for n in 0..250 {
            people.remember(&format!("{n:040}"), (1..=60).map(|n| (who(n), 1)).collect());
        }
        let text = people.read(&file);
        assert!(text.lines().count() == TORRENTS && !text.contains(&b) && text.len() < 250_000, "{}", text.len());
        assert!(people.of(&format!("{:040}", 10)).is_empty() && !people.of(&format!("{:040}", 249)).is_empty());

        // Nonsense in the file is no trouble.
        for text in [ctx.seal(format!("{a}\n{b} x y 1.2.3.4:5\n\n \u{0}").as_bytes()).unwrap(), a.clone().into_bytes(), vec![]] {
            std::fs::write(&file, text).unwrap();
            assert!(people.of(&a).is_empty() && people.of(&b).is_empty());
        }
        people.remember(&a, vec![(who(1), 1)]);
        assert_eq!(people.of(&a), [who(1)]);
        // Nobody can read in it what was watched, and without a key it is not written.
        let on_disk = std::fs::read(&file).unwrap();
        assert!(crate::ctx::is_sealed(&on_disk) && !on_disk.windows(20).any(|w| w == &a.as_bytes()[..20]));
        let without = People::new(test_ctx_with(dir.path(), true, None).0);
        without.remember(&b, vec![(who(1), 1)]);
        assert!(without.of(&a).is_empty() && without.of(&b).is_empty());
        assert_eq!(people.of(&a), [who(1)]);
        people.forget();
        assert!(people.of(&a).is_empty() && !file.exists());
    }
}
