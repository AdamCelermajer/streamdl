//! The channels, films or series of a subscription on disk: there are far too many for the memory of a TV.
//!
//! Each download makes a new file, which takes the place of the old one when it is whole. So what is read is never
//! half new, and nobody waits for a download that runs.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, Mutex};

use rusqlite::{params, Connection, OpenFlags, Row, ToSql};

use super::names::{self, Match, Wanted};
use super::places::{self, Place};
use super::Kind;

/// Files of another layout are not read.
const LAYOUT: i32 = 1;
const COLUMNS: &str = "id,name,icon,cat,rating,ext,tmdb,year";
/// Orders of channels that are remembered: a page is asked for after the other.
const ORDERS: usize = 8;

type Result<T> = rusqlite::Result<T>;

/// A channel, film or series as the provider lists it.
#[derive(Clone, Debug, Default, PartialEq)]
pub(super) struct Item {
    pub id: i64,
    pub name: String,
    pub icon: String,
    pub cat: String,
    pub num: i64,
    pub added: i64,
    pub rating: f64,
    pub ext: String,
    /// 0: the list does not say it.
    pub tmdb: i64,
    pub year: i32,
}

pub(super) struct Cat {
    pub id: String,
    pub name: String,
    pub adult: bool,
    /// Of channels: its country and what is left of its name.
    pub place: Place,
}

pub(super) struct Shelf {
    pub kind: Kind,
    /// When it was downloaded, in ms.
    pub made: i64,
    pub count: u32,
    /// Those that have something in them, in the provider's order.
    pub cats: Vec<Cat>,
    path: PathBuf,
    free: Mutex<Vec<Connection>>,
    orders: Mutex<Vec<(Vec<String>, Arc<[i64]>)>>,
    /// A newer one took its place, or it cannot be read: its file goes with it.
    pub over: AtomicBool,
}

impl Drop for Shelf {
    fn drop(&mut self) {
        self.free.get_mut().unwrap_or_else(|e| e.into_inner()).clear();
        if *self.over.get_mut() {
            let _ = std::fs::remove_file(&self.path);
        }
    }
}

fn file(dir: &Path, key: &str, kind: Kind, made: i64) -> PathBuf {
    dir.join(format!("{key}-{}-{made}.db", kind.name()))
}

fn item(row: &Row) -> Result<Item> {
    let text = |i| row.get::<_, Option<String>>(i).map(Option::unwrap_or_default);
    Ok(Item { id: row.get(0)?, name: text(1)?, icon: text(2)?, cat: text(3)?, rating: row.get(4)?, ext: text(5)?, tmdb: row.get(6)?, year: row.get(7)?, ..Item::default() })
}

/// Channels that are none: what only divides a list, and the places kept for an event while there is none.
fn is_real(name: &str) -> bool {
    let low = name.to_ascii_lowercase();
    !["##", "==", "**", "~~"].iter().any(|sign| name.starts_with(sign)) && !low.contains("no event") && !low.contains("no match")
}

fn json(list: &[String]) -> String {
    serde_json::to_string(list).unwrap_or_default()
}

impl Shelf {
    /// The newest one that is there. The others are removed.
    pub fn newest(dir: &Path, key: &str, kind: Kind) -> Option<Shelf> {
        let start = format!("{key}-{}-", kind.name());
        let mut there: Vec<(i64, PathBuf)> = std::fs::read_dir(dir)
            .ok()?
            .flatten()
            .filter_map(|entry| {
                let name = entry.file_name().into_string().ok()?;
                Some((name.strip_prefix(&start)?.strip_suffix(".db")?.parse().ok()?, entry.path()))
            })
            .collect();
        there.sort_unstable_by_key(|(made, _)| std::cmp::Reverse(*made));
        let mut found = None;
        for (made, path) in there {
            if found.is_none() {
                found = Shelf::open(path.clone(), kind, made).inspect_err(|e| log::warn!("iptv: a list cannot be read: {e}")).ok();
            }
            if found.as_ref().is_none_or(|shelf| shelf.path != path) {
                let _ = std::fs::remove_file(path);
            }
        }
        found
    }

    fn open(path: PathBuf, kind: Kind, made: i64) -> Result<Shelf> {
        let db = connect(&path)?;
        if db.pragma_query_value(None, "user_version", |row| row.get::<_, i32>(0))? != LAYOUT {
            return Err(rusqlite::Error::InvalidQuery);
        }
        let count = db.query_row("SELECT COUNT(*) FROM item", [], |row| row.get(0))?;
        let cats = db
            .prepare("SELECT id, name FROM cat ORDER BY pos")?
            .query_map([], |row| {
                let (id, name): (String, String) = (row.get(0)?, row.get(1)?);
                let place = if kind == Kind::Live { places::of(&name) } else { Place { land: String::new(), group: String::new() } };
                Ok(Cat { id, adult: names::adult(&name), place, name })
            })?
            .collect::<Result<_>>()?;
        Ok(Shelf { kind, made, count, cats, path, free: Mutex::new(vec![db]), orders: Mutex::default(), over: AtomicBool::new(false) })
    }

    fn with<T>(&self, work: impl FnOnce(&Connection) -> Result<T>) -> Result<T> {
        let lock = || self.free.lock().unwrap_or_else(|e| e.into_inner());
        let free = lock().pop();
        let result = free.map_or_else(|| connect(&self.path), Ok).and_then(|db| {
            let result = work(&db)?;
            let mut free = lock();
            if free.len() < 3 {
                free.push(db);
            }
            Ok(result)
        });
        result.inspect_err(|e| {
            // It is downloaded again.
            log::warn!("iptv: a list cannot be read any more: {e}");
            self.over.store(true, Relaxed);
        })
    }

    fn items(&self, sql: &str, params: &[&dyn ToSql]) -> Result<Vec<Item>> {
        self.with(|db| db.prepare_cached(sql)?.query_map(params, item)?.collect())
    }

    pub fn shown(&self, adult: bool) -> impl Iterator<Item = &Cat> {
        self.cats.iter().filter(move |cat| adult || !cat.adult)
    }

    pub fn cat(&self, id: &str) -> Option<&Cat> {
        self.cats.iter().find(|cat| cat.id == id)
    }

    /// The end of a question that leaves out what is not shown. (What is in no category is.)
    fn visible(&self, adult: bool) -> String {
        let hidden: Vec<String> = self.cats.iter().filter(|cat| cat.adult && !adult).map(|cat| format!("'{}'", cat.id.replace('\'', "''"))).collect();
        if hidden.is_empty() { String::new() } else { format!(" AND IFNULL(cat,'') NOT IN ({})", hidden.join(",")) }
    }

    /// One page of a category, or of everything that is shown.
    pub fn page(&self, cat: Option<&str>, adult: bool, skip: u32, most: u32) -> Result<Vec<Item>> {
        // (Many titles can have the same date. The newer of them has the higher id.)
        let (real, order) = if self.kind == Kind::Live { ("key IS NOT NULL", "num, name, id") } else { ("1", "added DESC, id DESC") };
        let which = if cat.is_some() { " AND cat=?1".to_owned() } else { self.visible(adult) };
        let sql = format!("SELECT {COLUMNS} FROM item WHERE {real}{which} ORDER BY {order} LIMIT {most} OFFSET {skip}");
        match cat {
            Some(cat) => self.items(&sql, &[&cat]),
            None => self.items(&sql, &[]),
        }
    }

    pub fn search(&self, text: &str, adult: bool, most: u32) -> Result<Vec<Item>> {
        let text = names::plain(text).trim_ascii().replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_");
        if text.is_empty() {
            return Ok(Vec::new());
        }
        let (real, order) = if self.kind == Kind::Live { (" AND key IS NOT NULL", "num, id") } else { ("", "added DESC, id DESC") };
        let sql = format!(
            "SELECT {COLUMNS} FROM item WHERE id IN (SELECT id FROM item INDEXED BY item_norm WHERE norm LIKE ?1 ESCAPE '\\'){real}{} \
             ORDER BY CASE WHEN norm LIKE ?2 ESCAPE '\\' THEN 0 ELSE 1 END, {order} LIMIT {most}",
            self.visible(adult)
        );
        self.items(&sql, &[&format!("%{}%", text.replace(' ', "%")), &format!("{text}%")])
    }

    /// One page of the channels of these categories, by name; of one that is there in several qualities the best.
    pub fn by_name(&self, cats: &[String], skip: usize, most: usize) -> Result<Vec<Item>> {
        let lock = || self.orders.lock().unwrap_or_else(|e| e.into_inner());
        let known = lock().iter().find(|(of, _)| of == cats).map(|(_, ids)| ids.clone());
        let ids = match known {
            Some(ids) => ids,
            None => {
                let ids: Arc<[i64]> = self.with(|db| {
                    let mut sorted = db.prepare_cached("SELECT id, key FROM item WHERE cat IN (SELECT value FROM json_each(?1)) AND key IS NOT NULL ORDER BY key, picture, id")?;
                    let mut rows = sorted.query([json(cats)])?;
                    let (mut ids, mut last) = (Vec::new(), None);
                    while let Some(row) = rows.next()? {
                        let key: String = row.get(1)?;
                        if last.as_ref() != Some(&key) {
                            ids.push(row.get(0)?);
                            last = Some(key);
                        }
                    }
                    Ok(ids.into())
                })?;
                let mut orders = lock();
                if orders.len() >= ORDERS {
                    orders.remove(0);
                }
                orders.push((cats.to_vec(), ids.clone()));
                ids
            }
        };
        let page: Vec<String> = ids.iter().skip(skip).take(most).map(i64::to_string).collect();
        let mut found: HashMap<i64, Item> = self.items(&format!("SELECT {COLUMNS} FROM item WHERE id IN ({})", page.join(",")), &[])?.into_iter().map(|it| (it.id, it)).collect();
        Ok(ids.iter().skip(skip).take(most).filter_map(|id| found.remove(id)).collect())
    }

    /// The same channel in all its qualities, the best first; only those of these categories.
    pub fn qualities(&self, of: &Item, cats: &[String]) -> Result<Vec<Item>> {
        let sql = format!("SELECT {COLUMNS} FROM item WHERE key=?1 AND cat IN (SELECT value FROM json_each(?2)) ORDER BY picture, id");
        self.items(&sql, &[&places::channel(&of.name), &json(cats)])
    }

    pub fn item(&self, id: i64) -> Result<Option<Item>> {
        Ok(self.items(&format!("SELECT {COLUMNS} FROM item WHERE id=?1"), &[&id])?.pop())
    }

    /// What there is of a film or series, the newest first, and how sure that is.
    pub fn matching(&self, wanted: &Wanted, adult: bool) -> Result<Vec<(Item, Match)>> {
        let sql = format!(
            "SELECT {COLUMNS} FROM item WHERE id IN (SELECT id FROM item INDEXED BY item_norm WHERE norm LIKE ?1 UNION SELECT id FROM item WHERE tmdb=?2 AND tmdb>0){} \
             ORDER BY added DESC, id DESC",
            self.visible(adult)
        );
        let found = self.items(&sql, &[&names::like(&wanted.title), &wanted.tmdb])?;
        let sure = |it: &Item| match (wanted.tmdb, it.tmdb) {
            (1.., of) if of == wanted.tmdb => Match::Yes,
            // Another film of that title. (Where the very year is said too, it is the number that is wrong.)
            (1.., 1..) => Some(names::matches(&it.name, it.year, wanted)).filter(|sure| *sure == Match::Yes).unwrap_or(Match::No),
            _ => names::matches(&it.name, it.year, wanted),
        };
        Ok(found.into_iter().map(|it| { let sure = sure(&it); (it, sure) }).filter(|(_, sure)| *sure != Match::No).collect())
    }
}

fn connect(path: &Path) -> Result<Connection> {
    let db = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX)?;
    // (Android has no folder for the files that SQLite sorts with.)
    db.execute_batch("PRAGMA temp_store=MEMORY; PRAGMA cache_size=-1024;")?;
    Ok(db)
}

/// Makes a new shelf. One that is not `finish`ed leaves nothing.
pub(super) struct Filler {
    kind: Kind,
    db: Option<Connection>,
    path: PathBuf,
    counts: HashMap<String, u32>,
    pub count: u32,
}

impl Filler {
    pub fn new(dir: &Path, key: &str, kind: Kind) -> Result<Filler> {
        let _ = std::fs::create_dir_all(dir);
        let path = dir.join(format!("{key}-{}.new", kind.name()));
        let _ = std::fs::remove_file(&path);
        let db = Connection::open(&path)?;
        db.execute_batch(
            "PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-4096; BEGIN;
             CREATE TABLE cat(id TEXT PRIMARY KEY, name TEXT NOT NULL, pos INTEGER) WITHOUT ROWID;
             CREATE TABLE item(id INTEGER PRIMARY KEY, name TEXT, norm TEXT, icon TEXT, cat TEXT, num INTEGER, added INTEGER, rating REAL, ext TEXT, tmdb INTEGER, year INTEGER,
               key TEXT, picture INTEGER);",
        )?;
        Ok(Filler { kind, db: Some(db), path, counts: HashMap::new(), count: 0 })
    }

    pub fn add(&mut self, it: &Item) -> Result<()> {
        let Some(db) = &self.db else { return Ok(()) };
        let some = |text: &'_ str| if text.is_empty() { None } else { Some(text.to_owned()) };
        let channel = self.kind == Kind::Live && is_real(&it.name);
        let new = db.prepare_cached("INSERT OR IGNORE INTO item VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13)")?.execute(params![
            it.id, it.name, names::plain(&it.name), some(&it.icon), some(&it.cat), it.num, it.added, it.rating, some(&it.ext), it.tmdb, it.year,
            channel.then(|| places::channel(&it.name)), channel.then(|| places::picture(&it.name) as i64)
        ])?;
        if new > 0 {
            self.count += 1;
            *self.counts.entry(it.cat.clone()).or_default() += 1;
        }
        Ok(())
    }

    /// `cats`: ids and names in the provider's order. `made`: now, in ms.
    pub fn finish(mut self, dir: &Path, key: &str, cats: &[(String, String)], made: i64) -> std::result::Result<Shelf, Box<dyn std::error::Error + Send + Sync>> {
        let db = self.db.take().ok_or("made already")?;
        for (pos, (id, name)) in cats.iter().filter(|(id, _)| self.counts.contains_key(id)).enumerate() {
            db.prepare_cached("INSERT OR IGNORE INTO cat VALUES(?1,?2,?3)")?.execute(params![id, name, pos as i64])?;
        }
        db.execute_batch(if self.kind == Kind::Live {
            "CREATE INDEX item_cat ON item(cat); CREATE INDEX item_num ON item(num, name); CREATE INDEX item_key ON item(key) WHERE key IS NOT NULL;"
        } else {
            "CREATE INDEX item_cat ON item(cat, added); CREATE INDEX item_added ON item(added);"
        })?;
        db.execute_batch(&format!("CREATE INDEX item_norm ON item(norm); CREATE INDEX item_tmdb ON item(tmdb) WHERE tmdb>0; PRAGMA user_version={LAYOUT}; COMMIT;"))?;
        db.close().map_err(|(_, e)| e)?;
        // On the disk before it takes the old one's place.
        std::fs::OpenOptions::new().write(true).open(&self.path)?.sync_all()?;
        let path = file(dir, key, self.kind, made);
        std::fs::rename(&self.path, &path)?;
        Ok(Shelf::open(path, self.kind, made)?)
    }
}

impl Drop for Filler {
    fn drop(&mut self) {
        drop(self.db.take());
        let _ = std::fs::remove_file(&self.path);
    }
}
