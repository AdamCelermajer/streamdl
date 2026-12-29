//! The SQLite side of the offline library: the table `downloads` holds every download, the
//! queue (state queued/paused/failed) and the finished ones (state completed), with the title's
//! metadata, so everything can be shown with no network. There is one row for a video, whoever has
//! it; `download_profiles` says which profiles have it (never nobody), and how far each of them is
//! in the video. The table `last_streams` holds the stream a profile played last for a video
//! (`Offline::remember_stream`), `account_profiles` the profiles an account ever had.
//! "This profile" is `Ctx::who`.
//!
//! The `stream` columns are the stream the user picked (JSON), needed to continue the queue
//! after a restart and for Resume. A stream holds a link that works only for this user, request
//! headers and the addon's URL (which can carry a key), so it is stored encrypted:
//! base64 of `Ctx::seal`. With no storage key it is not stored at all (the column is empty and
//! the stream lives in memory for this run); a value that does not open counts as absent
//! (docs/CONTRACT.md 3.1). Rows are never logged.

use std::path::Path;
use std::sync::Arc;

use base64::Engine;
use rusqlite::{params, Connection, OptionalExtension};

use crate::ctx::Ctx;
use crate::types::{CoreError, CoreResult, MetaSnapshot};

/// Persisted state of a row. (Preparing/Downloading are live states of a `Queued` row.)
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RowState {
    Queued,
    Paused,
    Failed,
    Completed,
}

impl RowState {
    pub fn as_str(self) -> &'static str {
        match self {
            RowState::Queued => "queued",
            RowState::Paused => "paused",
            RowState::Failed => "failed",
            RowState::Completed => "completed",
        }
    }
    fn parse(s: &str) -> RowState {
        match s {
            "paused" => RowState::Paused,
            "failed" => RowState::Failed,
            "completed" => RowState::Completed,
            _ => RowState::Queued,
        }
    }
}

/// One download. No `Debug`: `stream_json` must not end up in a log.
#[derive(Clone, PartialEq)]
pub struct Row {
    pub id: String,
    pub meta: MetaSnapshot,
    /// The picked stream, serialized by the downloads module (decrypted). Empty: there is none
    /// (a finished download, or it could not be stored or opened).
    pub stream_json: String,
    pub state: RowState,
    pub error: Option<String>,
    /// A fresh link was already asked for after a failure.
    pub refetched: bool,
    /// `types::stream_key` of the picked stream; kept when the download is finished. None for
    /// rows of older versions.
    pub stream_key: Option<String>,
    /// Completed rows: the file.
    pub file_path: Option<String>,
    pub size_bytes: i64,
    /// Unfinished rows: how far the download was when it was last saved (`set_bytes`), and the
    /// file's size if it was known. Shown after a restart until the transfer runs again.
    pub downloaded_bytes: i64,
    pub total_bytes: Option<i64>,
    /// Unfinished rows: when its title's turn is; the same for all of a title. (Rows of older
    /// versions have one each: the least of them is the title's.)
    pub turn: i64,
    /// Unfinished rows: the downloads folder it was begun in. None for rows of older versions.
    pub folder: Option<String>,
    /// This profile has it. The place, the watched mark and `added_at` are this profile's too.
    pub mine: bool,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub watched: bool,
    /// Unix seconds: when this profile got it. (It can be there already then.)
    pub added_at: i64,
    /// Unix seconds.
    pub created_at: i64,
    pub completed_at: i64,
}

const SCHEMA_VERSION: i32 = 6;
/// Last streams kept for a profile (the oldest go first).
const LAST_STREAMS_MAX: i64 = 500;

const COLUMNS: &str = "id, meta_id, kind, video_id, name, year, poster_url, background, description, season, episode, \
     episode_title, episode_overview, episode_thumbnail, stream, state, error, refetched, file_path, size_bytes, \
     COALESCE(mine.position_ms, 0), COALESCE(mine.duration_ms, 0), COALESCE(mine.watched, 0), created_at, completed_at, \
     stream_key, downloaded_bytes, total_bytes, folder, mine.who IS NOT NULL, COALESCE(mine.added_at, 0), seq";
/// `?1` is this profile.
const FROM: &str = "FROM downloads LEFT JOIN download_profiles mine ON mine.download = downloads.id AND mine.who = ?1";

fn db_err(e: rusqlite::Error) -> CoreError {
    CoreError::storage(format!("the downloads database failed: {e}"))
}

pub fn now_secs() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

pub struct Db {
    conn: Connection,
    /// For `seal` / `open`.
    ctx: Arc<Ctx>,
}

impl Db {
    pub fn open(path: &Path, ctx: Arc<Ctx>) -> CoreResult<Db> {
        let conn = Connection::open(path)
            .map_err(|e| CoreError::storage(format!("cannot open the downloads database: {e}")))?;
        let _ = conn.busy_timeout(std::time::Duration::from_secs(5));
        // WAL: a crash (the app is killed while downloading) cannot corrupt the list.
        let _ = conn.pragma_update(None, "journal_mode", "WAL");
        let _ = conn.pragma_update(None, "synchronous", "NORMAL");
        // A replaced or cleared stream is overwritten in the file, not only unlinked.
        let _ = conn.pragma_update(None, "secure_delete", "ON");
        let _ = conn.pragma_update(None, "foreign_keys", "ON");
        let version: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).map_err(db_err)?;
        let has = |table: &str, column: &str| -> CoreResult<bool> {
            conn.query_row("SELECT COUNT(*) FROM pragma_table_info(?1) WHERE name = ?2", [table, column], |r| r.get::<_, i64>(0))
                .map(|n| n > 0)
                .map_err(db_err)
        };
        if version < 1 {
            conn.execute_batch(
                "CREATE TABLE IF NOT EXISTS downloads (
                    id TEXT PRIMARY KEY,
                    seq INTEGER NOT NULL,
                    meta_id TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    video_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    year INTEGER,
                    poster_url TEXT,
                    background TEXT,
                    description TEXT,
                    season INTEGER,
                    episode INTEGER,
                    episode_title TEXT,
                    episode_overview TEXT,
                    episode_thumbnail TEXT,
                    stream TEXT NOT NULL,
                    state TEXT NOT NULL,
                    error TEXT,
                    refetched INTEGER NOT NULL DEFAULT 0,
                    file_path TEXT,
                    size_bytes INTEGER NOT NULL DEFAULT 0,
                    position_ms INTEGER NOT NULL DEFAULT 0,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    watched INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    completed_at INTEGER NOT NULL DEFAULT 0,
                    UNIQUE(meta_id, video_id)
                );
                CREATE INDEX IF NOT EXISTS downloads_meta ON downloads(meta_id);",
            )
            .map_err(db_err)?;
        }
        if version < 2 {
            // Version 2: the stream's key (a hash) in its own column, so a finished download
            // still tells which stream it was; and the last played streams.
            if !has("downloads", "stream_key")? {
                conn.execute_batch("ALTER TABLE downloads ADD COLUMN stream_key TEXT;").map_err(db_err)?;
            }
            conn.execute_batch(
                "CREATE TABLE IF NOT EXISTS last_streams (
                    meta_id TEXT NOT NULL,
                    video_id TEXT NOT NULL,
                    stream TEXT NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (meta_id, video_id)
                );",
            )
            .map_err(db_err)?;
        }
        if version < 3 {
            // Version 3: how far an unfinished download is, so that a paused one still shows
            // its numbers after a restart (its transfer does not run then).
            if !has("downloads", "downloaded_bytes")? {
                conn.execute_batch("ALTER TABLE downloads ADD COLUMN downloaded_bytes INTEGER NOT NULL DEFAULT 0;").map_err(db_err)?;
            }
            if !has("downloads", "total_bytes")? {
                conn.execute_batch("ALTER TABLE downloads ADD COLUMN total_bytes INTEGER;").map_err(db_err)?;
            }
        }
        if version < 4 {
            // Version 4: the group (`StreamItem::binge_group`) of a finished download's stream.
            if !has("downloads", "stream_group")? {
                conn.execute_batch("ALTER TABLE downloads ADD COLUMN stream_group TEXT;").map_err(db_err)?;
            }
        }
        if version < 5 {
            // Version 5: the folder an unfinished download was begun in (`Row::folder`).
            if !has("downloads", "folder")? {
                conn.execute_batch("ALTER TABLE downloads ADD COLUMN folder TEXT;").map_err(db_err)?;
            }
        }
        if version < 6 {
            // Version 6: who has a download, and whose last stream it is. (`position_ms`, `duration_ms`
            // and `watched` in `downloads` are still written, for going back to the version before.)
            let tx = conn.unchecked_transaction().map_err(db_err)?;
            tx.execute_batch(
                "CREATE TABLE IF NOT EXISTS download_profiles (
                    download TEXT NOT NULL REFERENCES downloads(id) ON DELETE CASCADE,
                    who TEXT NOT NULL,
                    position_ms INTEGER NOT NULL DEFAULT 0,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    watched INTEGER NOT NULL DEFAULT 0,
                    added_at INTEGER NOT NULL,
                    PRIMARY KEY (download, who)
                ) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS account_profiles (
                    account TEXT NOT NULL,
                    who TEXT NOT NULL,
                    PRIMARY KEY (account, who)
                ) WITHOUT ROWID;",
            )
            .map_err(db_err)?;
            if !has("last_streams", "who")? {
                tx.execute_batch(
                    "ALTER TABLE last_streams RENAME TO last_streams_5;
                    CREATE TABLE last_streams (
                        who TEXT NOT NULL DEFAULT '',
                        meta_id TEXT NOT NULL,
                        video_id TEXT NOT NULL,
                        stream TEXT NOT NULL,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (who, meta_id, video_id)
                    );
                    INSERT INTO last_streams (meta_id, video_id, stream, updated_at)
                        SELECT meta_id, video_id, stream, updated_at FROM last_streams_5 ORDER BY rowid;
                    DROP TABLE last_streams_5;",
                )
                .map_err(db_err)?;
            }
            tx.commit().map_err(db_err)?;
        }
        if version < SCHEMA_VERSION {
            conn.pragma_update(None, "user_version", SCHEMA_VERSION).map_err(db_err)?;
        }
        // A finished download needs its stream no more, and the stream can hold a link that
        // works only for this user: finished rows of older versions are cleared here.
        let cleared = conn.execute("UPDATE downloads SET stream = '' WHERE state = 'completed' AND stream != ''", []).unwrap_or(0);
        let db = Db { conn, ctx };
        // What a version without profiles downloaded (also one that was used again after this one).
        db.conn
            .execute(
                "INSERT INTO download_profiles SELECT id, '', position_ms, duration_ms, watched,
                    CASE state WHEN 'completed' THEN completed_at ELSE created_at END
                 FROM downloads WHERE id NOT IN (SELECT download FROM download_profiles)",
                [],
            )
            .map_err(db_err)?;
        db.take_unowned()?;
        db.seal_plain_streams();
        if cleared > 0 {
            db.scrub();
        }
        Ok(db)
    }

    /// A stream as it is stored: encrypted, base64. Empty when there is no storage key.
    fn stored_stream(&self, json: &str) -> String {
        match self.ctx.seal(json.as_bytes()) {
            Some(sealed) => base64::engine::general_purpose::STANDARD.encode(sealed),
            None => String::new(),
        }
    }

    /// The reverse of `stored_stream`. Empty when the value is empty or does not open. A value
    /// of an older version is the plain JSON itself.
    fn opened_stream(&self, stored: &str) -> String {
        if stored.starts_with('{') {
            return stored.to_owned();
        }
        base64::engine::general_purpose::STANDARD
            .decode(stored)
            .ok()
            .and_then(|sealed| self.ctx.open(&sealed))
            .and_then(|json| String::from_utf8(json).ok())
            .unwrap_or_default()
    }

    /// Streams that an older version stored as plain JSON are encrypted in place. With no
    /// storage key they stay until `queue` has read them once (`forget_plain_streams`).
    fn seal_plain_streams(&self) {
        if self.ctx.storage_key().is_none() {
            return;
        }
        let plain: Vec<(String, String)> = {
            let Ok(mut stmt) = self.conn.prepare("SELECT id, stream FROM downloads WHERE stream LIKE '{%'") else { return };
            let Ok(rows) = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?))) else { return };
            rows.flatten().collect()
        };
        let migrated = !plain.is_empty();
        for (id, json) in plain {
            let _ = self.conn.execute("UPDATE downloads SET stream = ?2 WHERE id = ?1", params![id, self.stored_stream(&json)]);
        }
        if migrated {
            self.scrub();
        }
    }

    /// With no storage key: the plain streams of an older version were read into memory by the
    /// caller (`queue`) and are removed from the file now. They do not survive this run.
    pub fn forget_plain_streams(&self) {
        let removed = self.conn.execute("UPDATE downloads SET stream = '' WHERE stream LIKE '{%'", []).unwrap_or(0);
        if removed > 0 {
            self.scrub();
        }
    }

    /// Plain text was just replaced: the change goes from the write-ahead log into the database
    /// file now (where `secure_delete` overwrites the old bytes) and the log is emptied.
    /// Otherwise the old page would stay readable in the file until some later checkpoint, and
    /// on Android the process is killed, not closed.
    fn scrub(&self) {
        let _ = self.conn.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(()));
    }

    fn row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Row> {
        Ok(Row {
            id: r.get(0)?,
            meta: MetaSnapshot {
                meta_id: r.get(1)?,
                kind: r.get(2)?,
                video_id: r.get(3)?,
                name: r.get(4)?,
                year: r.get(5)?,
                poster: r.get(6)?,
                background: r.get(7)?,
                description: r.get(8)?,
                season: r.get(9)?,
                episode: r.get(10)?,
                episode_title: r.get(11)?,
                episode_overview: r.get(12)?,
                episode_thumbnail: r.get(13)?,
            },
            stream_json: r.get(14)?,
            state: RowState::parse(&r.get::<_, String>(15)?),
            error: r.get(16)?,
            refetched: r.get::<_, i64>(17)? != 0,
            file_path: r.get(18)?,
            size_bytes: r.get(19)?,
            position_ms: r.get(20)?,
            duration_ms: r.get(21)?,
            watched: r.get::<_, i64>(22)? != 0,
            created_at: r.get(23)?,
            completed_at: r.get(24)?,
            stream_key: r.get::<_, Option<String>>(25)?.filter(|k| !k.is_empty()),
            downloaded_bytes: r.get(26)?,
            total_bytes: r.get(27)?,
            folder: r.get(28)?,
            mine: r.get(29)?,
            added_at: r.get(30)?,
            turn: r.get(31)?,
        })
    }

    /// The row with its stream decrypted.
    fn opened(&self, mut row: Row) -> Row {
        row.stream_json = self.opened_stream(&row.stream_json);
        row
    }

    /// `args`: from `?2` on.
    fn select(&self, where_order: &str, args: &[&dyn rusqlite::ToSql]) -> CoreResult<Vec<Row>> {
        let sql = format!("SELECT {COLUMNS} {FROM} {where_order}");
        let mut stmt = self.conn.prepare(&sql).map_err(db_err)?;
        let who = self.ctx.who();
        let args = [&[&who as &dyn rusqlite::ToSql], args].concat();
        let rows = stmt.query_map(&args[..], Self::row).map_err(db_err)?;
        Ok(rows.collect::<Result<Vec<_>, _>>().map_err(db_err)?.into_iter().map(|row| self.opened(row)).collect())
    }

    /// Adds a queued download: at the end of the queue, or to its title if that is there already
    /// (`Row::turn`). `stream_key`: `types::stream_key` of the
    /// stream. This profile has it.
    pub fn insert_queued(&self, id: &str, meta: &MetaSnapshot, stream_json: &str, stream_key: &str) -> CoreResult<()> {
        let tx = self.conn.unchecked_transaction().map_err(db_err)?;
        self.conn
            .execute(
                "INSERT INTO downloads (id, seq, meta_id, kind, video_id, name, year, poster_url, background, description,
                    season, episode, episode_title, episode_overview, episode_thumbnail, stream, state, created_at, stream_key)
                 VALUES (?1, COALESCE((SELECT MIN(seq) FROM downloads WHERE meta_id = ?2 AND state != 'completed'),
                    (SELECT COALESCE(MAX(seq), 0) + 1 FROM downloads)), ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9,
                    ?10, ?11, ?12, ?13, ?14, ?15, 'queued', ?16, ?17)",
                params![
                    id,
                    meta.meta_id,
                    meta.kind,
                    meta.video_id,
                    meta.name,
                    meta.year,
                    meta.poster,
                    meta.background,
                    meta.description,
                    meta.season,
                    meta.episode,
                    meta.episode_title,
                    meta.episode_overview,
                    meta.episode_thumbnail,
                    self.stored_stream(stream_json),
                    now_secs(),
                    stream_key,
                ],
            )
            .map_err(db_err)?;
        self.share(id, &self.ctx.who())?;
        tx.commit().map_err(db_err)
    }

    /// The state of an unfinished download. (One that was recorded meanwhile stays a video of the library.)
    pub fn set_state(&self, id: &str, state: RowState, error: Option<&str>) -> CoreResult<()> {
        self.conn
            .execute("UPDATE downloads SET state = ?2, error = ?3 WHERE id = ?1 AND state != 'completed'", params![id, state.as_str(), error])
            .map_err(db_err)?;
        Ok(())
    }

    pub fn set_stream(&self, id: &str, stream_json: &str, stream_key: &str, refetched: bool) -> CoreResult<()> {
        self.conn
            .execute(
                "UPDATE downloads SET stream = ?2, refetched = ?3, stream_key = ?4 WHERE id = ?1",
                params![id, self.stored_stream(stream_json), refetched as i64, stream_key],
            )
            .map_err(db_err)?;
        Ok(())
    }

    /// Saves how far an unfinished download is (`Row::downloaded_bytes`, `Row::total_bytes`).
    pub fn set_bytes(&self, id: &str, downloaded: i64, total: Option<i64>) -> CoreResult<()> {
        self.conn
            .execute(
                "UPDATE downloads SET downloaded_bytes = ?2, total_bytes = ?3 WHERE id = ?1 AND state != 'completed'",
                params![id, downloaded, total],
            )
            .map_err(db_err)?;
        Ok(())
    }

    /// `Row::folder`.
    pub fn set_folder(&self, id: &str, folder: &str) -> CoreResult<()> {
        self.conn.execute("UPDATE downloads SET folder = ?2 WHERE id = ?1", params![id, folder]).map_err(db_err)?;
        Ok(())
    }

    /// Gives a row its key when it has none: a download an older version queued.
    pub fn set_stream_key(&self, id: &str, stream_key: &str) -> CoreResult<()> {
        self.conn
            .execute(
                "UPDATE downloads SET stream_key = ?2 WHERE id = ?1 AND (stream_key IS NULL OR stream_key = '')",
                params![id, stream_key],
            )
            .map_err(db_err)?;
        Ok(())
    }

    /// `group`: `StreamItem::binge_group` of the stream; an addon's own text, so it is stored
    /// like a stream. False: there is no such row (the download was cancelled meanwhile).
    pub fn mark_completed(&self, id: &str, file_path: &str, size_bytes: i64, group: Option<&str>) -> CoreResult<bool> {
        let n = self
            .conn
            .execute(
                "UPDATE downloads SET state = 'completed', error = NULL, file_path = ?2, size_bytes = ?3, completed_at = ?4,
                    stream = '', stream_group = ?5
                 WHERE id = ?1",
                params![id, file_path, size_bytes, now_secs(), group.map(|g| self.stored_stream(g))],
            )
            .map_err(db_err)?;
        Ok(n > 0)
    }

    /// The group of this profile's newest finished download of the title (`mark_completed`).
    pub fn last_group(&self, meta_id: &str) -> Option<String> {
        let stored: String = self
            .conn
            .query_row(
                "SELECT stream_group FROM downloads JOIN download_profiles ON download = id AND who = ?2
                 WHERE meta_id = ?1 AND state = 'completed' AND stream_group != '' ORDER BY completed_at DESC, seq DESC LIMIT 1",
                params![meta_id, self.ctx.who()],
                |r| r.get(0),
            )
            .optional()
            .ok()??;
        Some(self.opened_stream(&stored)).filter(|g| !g.is_empty())
    }

    /// Points a finished download at its file, which is at another place now.
    pub fn set_file(&self, id: &str, file_path: &str, size_bytes: i64) -> CoreResult<()> {
        self.conn
            .execute("UPDATE downloads SET file_path = ?2, size_bytes = ?3 WHERE id = ?1", params![id, file_path, size_bytes])
            .map_err(db_err)?;
        Ok(())
    }

    /// A finished download that was found in the library folder.
    pub fn insert_completed(&self, id: &str, meta: &MetaSnapshot, file_path: &str, size_bytes: i64, completed_at: i64) -> CoreResult<()> {
        self.insert_queued(id, meta, "", "")?;
        self.mark_completed(id, file_path, size_bytes, None)?;
        self.conn.execute("UPDATE downloads SET stream = '', completed_at = ?2 WHERE id = ?1", params![id, completed_at]).map_err(db_err)?;
        self.conn.execute("UPDATE download_profiles SET added_at = ?2 WHERE download = ?1", params![id, completed_at]).map_err(db_err)?;
        Ok(())
    }

    /// Points a finished download at its file again (the downloads folder moved).
    pub fn set_file_path(&self, id: &str, file_path: &str) -> CoreResult<()> {
        self.conn.execute("UPDATE downloads SET file_path = ?2 WHERE id = ?1", params![id, file_path]).map_err(db_err)?;
        Ok(())
    }

    /// It goes for everybody.
    pub fn delete(&self, id: &str) -> CoreResult<()> {
        self.conn.execute("DELETE FROM downloads WHERE id = ?1", params![id]).map_err(db_err)?;
        Ok(())
    }

    pub fn get(&self, id: &str) -> CoreResult<Option<Row>> {
        Ok(self.select("WHERE id = ?2", &[&id])?.pop())
    }

    pub fn find(&self, meta_id: &str, video_id: &str) -> CoreResult<Option<Row>> {
        Ok(self.select("WHERE meta_id = ?2 AND video_id = ?3", &[&meta_id, &video_id])?.pop())
    }

    /// Everything not finished, in queue order.
    pub fn queue(&self) -> CoreResult<Vec<Row>> {
        self.select("WHERE state != 'completed' ORDER BY seq", &[])
    }

    pub fn completed(&self) -> CoreResult<Vec<Row>> {
        self.select("WHERE state = 'completed' ORDER BY name COLLATE NOCASE, season, episode, seq", &[])
    }

    /// Every row of a title (queued and finished).
    pub fn for_meta(&self, meta_id: &str) -> CoreResult<Vec<Row>> {
        self.select("WHERE meta_id = ?2 ORDER BY seq", &[&meta_id])
    }

    // ---- who has it -------------------------------------------------------------------------

    /// Everybody who has the download.
    pub fn profiles_of(&self, id: &str) -> CoreResult<Vec<String>> {
        let mut stmt = self.conn.prepare_cached("SELECT who FROM download_profiles WHERE download = ?1").map_err(db_err)?;
        let who = stmt.query_map([id], |r| r.get(0)).map_err(db_err)?;
        who.collect::<Result<_, _>>().map_err(db_err)
    }

    /// `who` has the download too from now on (from the start of the video).
    pub fn share(&self, id: &str, who: &str) -> CoreResult<()> {
        self.conn
            .execute("INSERT OR IGNORE INTO download_profiles (download, who, added_at) VALUES (?1, ?2, ?3)", params![id, who, now_secs()])
            .map_err(db_err)?;
        Ok(())
    }

    /// `who` does not want the download any more: how many others have it. None: `who` never had it.
    /// With no others nothing is changed: the caller removes the download itself (`delete`).
    pub fn leave(&self, id: &str, who: &str) -> CoreResult<Option<usize>> {
        let all = self.profiles_of(id)?;
        if !all.iter().any(|w| w == who) {
            return Ok(None);
        }
        if all.len() > 1 {
            self.conn.execute("DELETE FROM download_profiles WHERE download = ?1 AND who = ?2", [id, who]).map_err(db_err)?;
        }
        Ok(Some(all.len() - 1))
    }

    /// What `from` has is `to`'s. Where `to` has it too, the place of `to` counts.
    fn hand_over(&self, from: &str, to: &str) -> CoreResult<usize> {
        let moved = self.conn.execute("UPDATE OR IGNORE download_profiles SET who = ?2 WHERE who = ?1", [from, to]).map_err(db_err)?;
        let doubled = self.conn.execute("DELETE FROM download_profiles WHERE who = ?1", [from]).map_err(db_err)?;
        Ok(moved + doubled)
    }

    /// What is from before anybody signed in (`Ctx::who` was "") is this profile's.
    pub fn take_unowned(&self) -> CoreResult<()> {
        let who = self.ctx.who();
        if who.is_empty() {
            return Ok(());
        }
        let tx = self.conn.unchecked_transaction().map_err(db_err)?;
        self.hand_over("", &who)?;
        self.conn.execute("UPDATE OR REPLACE last_streams SET who = ?1 WHERE who = ''", [&who]).map_err(db_err)?;
        tx.commit().map_err(db_err)
    }

    /// The account of `main` has these profiles now: the downloads of those it had before go to `main`.
    /// True: there were some.
    pub fn profiles_known(&self, ids: &[String], main: &str) -> CoreResult<bool> {
        let tx = self.conn.unchecked_transaction().map_err(db_err)?;
        let before: Vec<String> = {
            let mut stmt = self.conn.prepare("SELECT who FROM account_profiles WHERE account = ?1").map_err(db_err)?;
            let who = stmt.query_map([main], |r| r.get(0)).map_err(db_err)?;
            who.collect::<Result<_, _>>().map_err(db_err)?
        };
        let mut moved = 0;
        // (They stay noted: a download can still be added while the profile is open here.)
        for gone in before.iter().filter(|w| *w != main && !ids.contains(w)) {
            moved += self.hand_over(gone, main)?;
            self.conn.execute("DELETE FROM last_streams WHERE who = ?1", [gone]).map_err(db_err)?;
        }
        for id in ids {
            self.conn.execute("INSERT OR IGNORE INTO account_profiles (account, who) VALUES (?1, ?2)", [main, id]).map_err(db_err)?;
        }
        tx.commit().map_err(db_err)?;
        Ok(moved > 0)
    }

    /// Saves this profile's place in a finished download. False if it has no such download.
    pub fn set_progress(&self, meta_id: &str, video_id: &str, position_ms: i64, duration_ms: i64, watched: Option<bool>) -> CoreResult<bool> {
        let set = "SET position_ms = ?3, duration_ms = CASE WHEN ?4 > 0 THEN ?4 ELSE duration_ms END, watched = COALESCE(?5, watched)";
        let video = "meta_id = ?1 AND video_id = ?2 AND state = 'completed'";
        let watched = watched.map(|w| w as i64);
        let tx = self.conn.unchecked_transaction().map_err(db_err)?;
        let n = self
            .conn
            .execute(
                &format!("UPDATE download_profiles {set} WHERE who = ?6 AND download = (SELECT id FROM downloads WHERE {video})"),
                params![meta_id, video_id, position_ms, duration_ms, watched, self.ctx.who()],
            )
            .map_err(db_err)?;
        if n > 0 {
            // (For the version before.)
            self.conn
                .execute(&format!("UPDATE downloads {set} WHERE {video}"), params![meta_id, video_id, position_ms, duration_ms, watched])
                .map_err(db_err)?;
        }
        tx.commit().map_err(db_err)?;
        Ok(n > 0)
    }

    // ---- last played streams ----------------------------------------------------------------

    /// Remembers `stream_json` as this profile's last stream of the video. False: it was not stored (there
    /// is no storage key); an older stored one is removed then, so it cannot come back.
    pub fn set_last_stream(&self, meta_id: &str, video_id: &str, stream_json: &str) -> CoreResult<bool> {
        let (stored, who) = (self.stored_stream(stream_json), self.ctx.who());
        if stored.is_empty() {
            self.conn
                .execute("DELETE FROM last_streams WHERE who = ?1 AND meta_id = ?2 AND video_id = ?3", params![who, meta_id, video_id])
                .map_err(db_err)?;
            return Ok(false);
        }
        self.conn
            .execute(
                "INSERT OR REPLACE INTO last_streams (who, meta_id, video_id, stream, updated_at) VALUES (?1, ?2, ?3, ?4, ?5)",
                params![who, meta_id, video_id, stored, now_secs()],
            )
            .map_err(db_err)?;
        let _ = self.conn.execute(
            "DELETE FROM last_streams WHERE who = ?1 AND rowid NOT IN
                (SELECT rowid FROM last_streams WHERE who = ?1 ORDER BY updated_at DESC, rowid DESC LIMIT ?2)",
            params![who, LAST_STREAMS_MAX],
        );
        Ok(true)
    }

    /// The JSON given to `set_last_stream`. None: none remembered, or it does not open.
    pub fn last_stream(&self, meta_id: &str, video_id: &str) -> Option<String> {
        let stored: String = self
            .conn
            .query_row(
                "SELECT stream FROM last_streams WHERE who = ?1 AND meta_id = ?2 AND video_id = ?3",
                params![self.ctx.who(), meta_id, video_id],
                |r| r.get(0),
            )
            .optional()
            .ok()??;
        // Never plain here: this table is newer than the encryption.
        Some(self.opened_stream(&stored)).filter(|json| !json.is_empty() && !stored.starts_with('{'))
    }

    /// Those of every profile.
    pub fn clear_last_streams(&self) {
        let _ = self.conn.execute("DELETE FROM last_streams", []);
    }
}
