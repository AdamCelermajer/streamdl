//! A finite HLS presentation, written in playing order: MPEG-TS segments as they are, and
//! fragmented MP4 as one MP4 (`mp4.rs`), also when its sound comes from a playlist of its own.
//! Later segments download ahead into memory (up to `SLOT_BYTES` each), so one slow segment
//! does not stall the others; only its own slot waits for the writer.
use super::*;
use bytes::Bytes;
use sha2::{Digest, Sha256};
use std::collections::VecDeque;
use tokio::sync::{mpsc, Semaphore};

mod mp4;
mod playlist;
#[cfg(test)]
mod tests;

const WINDOW: usize = 4;
/// With a playlist for the sound every other part is small.
const WINDOW_SEPARATE: usize = 8;
/// Memory one segment may hold ahead of the writer: most 1080p segments fit whole.
const SLOT_BYTES: usize = 4 * 1024 * 1024;
const STALL: Duration = Duration::from_secs(20);
const TS_PACKET: u64 = 188;
const MAX_SEGMENT: u64 = 256 * 1024 * 1024;

async fn request(ctx: &Ctx, addr: &Addr, conn: &mut Conn, stop: &mut watch::Receiver<bool>) -> Result<Response, Fail> {
    let response = tokio::time::timeout(STALL, send_to(ctx, addr, None, stop, None))
        .await.map_err(|_| Fail::retry(NO_ANSWER))??;
    if response.status() != StatusCode::OK {
        let f = status_fail(response.status(), response.headers());
        if f.kind == Kind::Busy {
            conn.permit.refused();
        }
        return Err(f);
    }
    conn.permit.accepted();
    Ok(response)
}

async fn chunk(resp: &mut Response, stop: &mut watch::Receiver<bool>) -> Result<Option<Bytes>, Fail> {
    tokio::select! {
        biased;
        _ = stop.wait_for(|v| *v) => Err(Fail::cancelled()),
        r = tokio::time::timeout(STALL, resp.chunk()) =>
            r.map_err(|_| Fail::retry("HLS download stalled"))?.map_err(|e| classify(&e)),
    }
}

async fn fetch_plan(ctx: &Ctx, addr: &Addr, conn: &mut Conn, stop: &mut watch::Receiver<bool>, height: u32,
                    initial: Option<Response>) -> Result<playlist::Plan, Fail> {
    let mut response = match initial {
        Some(r) => r,
        None => request(ctx, addr, conn, stop).await?,
    };
    let mut data = Vec::new();
    while let Some(bytes) = chunk(&mut response, stop).await? {
        if bytes.len() > playlist::MAX_MANIFEST - data.len() {
            return Err(Fail::fatal("HLS playlist too large"));
        }
        data.extend_from_slice(&bytes);
    }
    let text = std::str::from_utf8(&data).map_err(|_| Fail::fatal("Invalid HLS playlist"))?;
    playlist::parse(text, response.url(), height).map_err(Fail::fatal)
}

async fn media(ctx: &Ctx, addr: &Addr, url: &Url, conn: &mut Conn, stop: &mut watch::Receiver<bool>) -> Result<playlist::Media, Fail> {
    let mut addr = addr.clone();
    addr.url = url.clone();
    match fetch_plan(ctx, &addr, conn, stop, 0, None).await? {
        playlist::Plan::Media(media) => Ok(media),
        playlist::Plan::Variants(_) => Err(Fail::fatal("Too many nested HLS playlists")),
    }
}

/// What is fetched, in the order it is written.
struct Show {
    /// Each part with the playlist it is from: 0, or 1 for a sound of its own. Those of an MP4
    /// begin with the beginning of each playlist.
    parts: Vec<(Url, usize)>,
    mp4: bool,
    /// The same for the same video in the same quality, whatever its links are signed with.
    id: String,
}

impl Show {
    fn of(video: playlist::Media, audio: Option<playlist::Media>, quality: (u32, u64)) -> Result<Show, Fail> {
        let mp4 = video.init.is_some();
        if audio.as_ref().is_some_and(|a| !mp4 || a.init.is_none()) {
            return Err(Fail::fatal(SEPARATE));
        }
        // Many servers tell parts and qualities apart only by what comes after the "?", and have
        // their signatures there, too. So the quality and the lengths have to say what it is.
        let mut hash = Sha256::new();
        hash.update(format!("{quality:?}"));
        let mut parts = Vec::new();
        let mut timed = Vec::new();
        for (source, media) in [Some(video), audio].into_iter().flatten().enumerate() {
            parts.extend(media.init.map(|url| (url, source)));
            let mut at = 0.0;
            for (url, seconds) in media.parts {
                hash.update(format!("{source} {} {seconds}\n", url.path()));
                timed.push((at, url, source));
                at += seconds;
            }
        }
        // (Stable: at the same moment the picture comes first.)
        timed.sort_by(|a, b| a.0.total_cmp(&b.0));
        parts.extend(timed.into_iter().map(|(_, url, source)| (url, source)));
        Ok(Show { parts, mp4, id: format!("{:x}", hash.finalize()) })
    }

    /// The size of the file before its first part.
    fn head(&self) -> u64 {
        if self.mp4 { mp4::HEAD } else { 0 }
    }
}

const SEPARATE: &str = "HLS streams with separate audio can only be downloaded as MP4";

/// The best quality under the height cap whose announced rate fits `max_bytes` (all qualities
/// have the same length: one media playlist tells it). The byte cap is also enforced while
/// writing; this only avoids downloading most of a file that cannot fit.
async fn resolve(ctx: &Ctx, addr: &Addr, conn: &mut Conn, stop: &mut watch::Receiver<bool>, limits: crate::live::HlsLimits,
                 initial: Option<Response>) -> Result<Show, Fail> {
    let variants = match fetch_plan(ctx, addr, conn, stop, limits.max_height, initial).await? {
        playlist::Plan::Media(media) => return Show::of(media, None, (0, 0)),
        playlist::Plan::Variants(v) => v,
    };
    let mut first = Some(media(ctx, addr, &variants[0].url, conn, stop).await?);
    let seconds = first.as_ref().map_or(0.0, |m| m.seconds);
    let fits = |v: &playlist::Variant| limits.max_bytes.is_none_or(|max| v.rate as f64 / 8.0 * seconds <= max as f64);
    let mut problem = "No HLS quality fits the download size limit";
    for (i, v) in variants.iter().enumerate().filter(|(_, v)| fits(v)) {
        let video = match first.take_if(|_| i == 0) {
            Some(media) => media,
            None => media(ctx, addr, &v.url, conn, stop).await?,
        };
        // A lower quality can have its sound in it.
        if v.audio.is_some() && video.init.is_none() {
            problem = SEPARATE;
            continue;
        }
        let audio = match &v.audio {
            Some(url) => Some(media(ctx, addr, url, conn, stop).await?),
            None => None,
        };
        return Show::of(video, audio, (v.height, v.rate));
    }
    Err(Fail::fatal(problem))
}

#[derive(Serialize, Deserialize)]
struct Checkpoint {
    link: String,
    plan: String,
    next: usize,
    bytes: u64,
    /// Where each part that is saved ends (MP4).
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    ends: Vec<u64>,
}

impl Checkpoint {
    /// It can be true of a file with `len` bytes that will have `count` parts.
    fn is_possible(&self, mp4: bool, count: usize, len: u64) -> bool {
        self.next <= count && self.bytes <= len && self.next > 0 && if mp4 {
            self.ends.len() == self.next && self.ends.last() == Some(&self.bytes) && self.ends[0] > mp4::HEAD && self.ends.windows(2).all(|w| w[0] < w[1])
        } else {
            self.bytes % TS_PACKET == 0 && self.bytes >= self.next as u64 * 3 * TS_PACKET
        }
    }
}

fn open(ctx: &Ctx, dir: &Path, prior: Option<&str>, mut mark: Checkpoint, mp4: bool, count: usize) -> Result<(String, File, Checkpoint), Fail> {
    let mut claimed = ctx.claimed.lock().unwrap();
    for i in 0..10_000 {
        let name = prior.map(str::to_owned).unwrap_or_else(|| naming::with_index(if mp4 { "video.mp4" } else { "video.ts" }, i));
        let paths = Paths::new(dir, &name);
        let key = claim_key(dir, &name);
        if prior.is_none() && (claimed.contains(&key) || paths.target.exists()) {
            continue;
        }
        let saved = std::fs::read(&paths.meta).ok().and_then(|data| serde_json::from_slice::<Checkpoint>(&data).ok());
        // A fresh link (new tokens) for the same presentation continues its partial file.
        if prior.is_none() && paths.part.exists() && saved.as_ref().is_some_and(|old| old.link != mark.link && old.plan != mark.plan) {
            continue;
        }
        let file = open_part(&paths.part).map_err(|e| disk_error(&e))?;
        let len = file.metadata().map_err(|e| disk_error(&e))?.len();
        if let Some(old) = saved {
            if old.plan == mark.plan && old.is_possible(mp4, count, len) {
                mark = Checkpoint { link: mark.link, ..old };
            }
        }
        // Invalidate any earlier plan before writing the first byte of a different presentation.
        if mark.next == 0 && paths.meta.exists() {
            std::fs::remove_file(&paths.meta).map_err(|e| disk_error(&e))?;
        }
        file.set_len(mark.bytes).map_err(|e| disk_error(&e))?;
        claimed.insert(key);
        return Ok((name, file, mark));
    }
    Err(Fail::fatal("Could not find a free file name"))
}

async fn save(file: &Arc<File>, paths: &Paths, mark: &Checkpoint) -> Result<(), Fail> {
    let path = paths.meta.clone();
    let file = file.clone();
    let data = serde_json::to_vec(mark).map_err(|e| Fail::disk(e.to_string()))?;
    tokio::task::spawn_blocking(move || {
        file.sync_data()?;
        write_metadata(&path, &data)
    }).await.map_err(|e| Fail::disk(e.to_string()))?.map_err(|e| disk_error(&e))
}

enum Message {
    Data(Bytes),
    End(Result<Conn, Fail>),
}

async fn segment(ctx: &Ctx, addr: Addr, mut conn: Conn, mp4: bool, mut stop: watch::Receiver<bool>, tx: &mpsc::UnboundedSender<Message>,
                 room: &Semaphore) -> Result<Conn, Fail> {
    let mut resp = request(ctx, &addr, &mut conn, &mut stop).await?;
    let _active = Streaming::new(&conn.fp, None);
    let mut total = 0u64;
    let size = resp.content_length();
    let mut boxes = mp4::Boxes::default();
    while let Some(data) = chunk(&mut resp, &mut stop).await? {
        let len = data.len() as u64;
        ctx.stats.net_bytes.fetch_add(len, Relaxed);
        if total + len > MAX_SEGMENT {
            return Err(Fail::fatal("HLS segment too large"));
        }
        let skip = (TS_PACKET - total % TS_PACKET) % TS_PACKET;
        if mp4 && !boxes.take(&data) {
            return Err(Fail::fatal("The server sent something else than a part of the video"));
        }
        if !mp4 && data.iter().skip(skip as usize).step_by(TS_PACKET as usize).any(|&byte| byte != 0x47) {
            return Err(Fail::fatal("Only MPEG-TS and MP4 segments can be downloaded from HLS"));
        }
        total += len;
        let want = data.len().min(SLOT_BYTES) as u32;
        tokio::select! {
            biased;
            _ = stop.wait_for(|v| *v) => return Err(Fail::cancelled()),
            p = room.acquire_many(want) => p.map_err(|_| Fail::cancelled())?.forget(),
        }
        tx.send(Message::Data(data)).map_err(|_| Fail::cancelled())?;
    }
    let whole = if mp4 { boxes.complete() } else { total >= 3 * TS_PACKET && total % TS_PACKET == 0 };
    if !whole || size.is_some_and(|n| n != total) {
        return Err(Fail::retry("Incomplete HLS segment"));
    }
    drop(_active);
    Ok(conn)
}

fn check_limit(bytes: u64, max: Option<u64>) -> Result<(), Fail> {
    if max.is_some_and(|n| bytes > n) {
        return Err(Fail::fatal("HLS video exceeds the download size limit"));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn transfer(ctx: &Arc<Ctx>, fp: &Arc<FileProgress>, addr: Addr, conn: Conn, show: &Show,
                  file: &Arc<File>, paths: &Paths, mark: &mut Checkpoint, max: Option<u64>, stop: &mut watch::Receiver<bool>) -> Result<(), Fail> {
    let parts = &show.parts;
    let window = fp.max_conns.load(Relaxed).max(1);
    let mut next = mark.next;
    let mut spare = Some(conn);
    let mut pending = VecDeque::new();
    let mut workers = JoinSet::new();
    let mut buf = Vec::with_capacity(BUF_SIZE);
    let mut written = mark.bytes;
    let mut checked = written;
    let mut last = Instant::now();
    check_limit(written, max)?;
    if platform::free_space(&paths.dir).is_some_and(|free| free < KEEP_FREE) {
        return Err(Fail::disk("not enough free disk space"));
    }
    while mark.next < parts.len() {
        while workers.try_join_next().is_some() {}
        let target = fp.target_conns.load(Relaxed).clamp(1, window);
        while pending.len() < target && next < parts.len() {
            let host = parts[next].0.host_str().unwrap_or("");
            let conn = match spare.take().filter(|c| c.permit.host() == host) {
                Some(c) => c,
                None => match ctx.hosts.try_acquire_for(host, fp.id) {
                    Some(p) => Conn::new(p, fp.clone()),
                    None => break,
                },
            };
            let (tx, rx) = mpsc::unbounded_channel();
            let room = Arc::new(Semaphore::new(SLOT_BYTES));
            pending.push_back((rx, room.clone()));
            let mut part = addr.clone();
            part.url = parts[next].0.clone();
            let mp4 = show.mp4;
            let ctx = ctx.clone();
            let cancel = stop.clone();
            workers.spawn(async move {
                let result = segment(&ctx, part, conn, mp4, cancel, &tx, &room).await;
                let _ = tx.send(Message::End(result));
            });
            next += 1;
        }
        drop(spare.take());
        let Some((mut front, room)) = pending.pop_front() else {
            return Err(Fail::new(Kind::Wait, "Waiting for a connection to the HLS server").after(Some(Duration::from_secs(1))));
        };
        loop {
            let msg = tokio::select! {
                biased;
                _ = stop.wait_for(|v| *v) => return Err(Fail::cancelled()),
                m = front.recv() => m.ok_or_else(|| Fail::retry("HLS transfer interrupted"))?,
            };
            match msg {
                Message::End(result) => {
                    spare = Some(result?);
                    break;
                }
                Message::Data(mut data) => {
                    check_limit(written + buf.len() as u64 + data.len() as u64, max)?;
                    fp.received.fetch_add(data.len() as u64, Relaxed);
                    let freed = data.len().min(SLOT_BYTES);
                    while !data.is_empty() {
                        let take = data.len().min(BUF_SIZE - buf.len());
                        buf.extend_from_slice(&data.split_to(take));
                        if buf.len() == BUF_SIZE {
                            write_buf(file, &mut buf, &mut written, None).await?;
                            if written - checked >= CHECK_SPACE_EVERY {
                                if platform::free_space(&paths.dir).is_some_and(|free| free < KEEP_FREE) {
                                    return Err(Fail::disk("not enough free disk space"));
                                }
                                checked = written;
                            }
                        }
                    }
                    room.add_permits(freed);
                }
            }
        }
        write_buf(file, &mut buf, &mut written, None).await?;
        mark.bytes = written;
        mark.next += 1;
        if show.mp4 {
            mark.ends.push(written);
        }
        if mark.next < parts.len() && last.elapsed() >= Duration::from_secs(10) {
            save(file, paths, mark).await?;
            last = Instant::now();
        }
    }
    Ok(())
}

pub(super) async fn run(job: &mut Job, ctx: &Arc<Ctx>, fp: &Arc<FileProgress>, mut conn: Conn, addr: Addr,
                        mut stop: watch::Receiver<bool>, initial: Option<Response>) -> Outcome {
    let started = Instant::now();
    let show = match resolve(ctx, &addr, &mut conn, &mut stop, job.hls, initial).await {
        Ok(show) => show,
        Err(e) => return e.into_outcome(false),
    };
    let mp4 = show.mp4;
    let mark = Checkpoint { link: link_id(&job.url), plan: show.id.clone(), next: 0, bytes: show.head(), ends: Vec::new() };
    let dir = job.out_dir.clone();
    let prior = job.name.clone().filter(|name| name.ends_with(if mp4 { ".mp4" } else { ".ts" }));
    let ctx2 = ctx.clone();
    let count = show.parts.len();
    let opened = tokio::task::spawn_blocking(move || open(&ctx2, &dir, prior.as_deref(), mark, mp4, count)).await;
    let (name, file, mut mark) = match opened {
        Ok(Ok(slot)) => slot,
        Ok(Err(e)) => return e.into_outcome(false),
        Err(e) => return Fail::disk(e.to_string()).into_outcome(false),
    };
    job.name = Some(name.clone());
    let paths = Paths::new(&job.out_dir, &name);
    let file = Arc::new(file);
    let before = mark.bytes;
    fp.set_name(&name);
    fp.set_size(None);
    fp.received.store(before, Relaxed);
    let window = if show.parts.iter().any(|p| p.1 > 0) { WINDOW_SEPARATE } else { WINDOW };
    fp.max_conns.store(window.min(count), Relaxed);
    fp.set_phase(Phase::Downloading);
    ctx.wake.notify_one();
    let result = transfer(ctx, fp, addr, conn, &show, &file, &paths, &mut mark, job.hls.max_bytes, &mut stop).await;
    if let Err(e) = result {
        fp.received.store(mark.bytes, Relaxed);
        if mark.bytes > before {
            if let Err(f) = save(&file, &paths, &mark).await {
                return f.into_outcome(false);
            }
        }
        return e.into_outcome(mark.bytes > before);
    }
    fp.set_phase(Phase::Finishing);
    let mut bytes = mark.bytes;
    if mp4 {
        match add_index(&file, mark, show).await {
            Ok(n) => bytes = n,
            // (It would be the same with the same parts again.)
            Err(f) => {
                if f.kind == Kind::Fatal {
                    let _ = std::fs::remove_file(&paths.meta);
                }
                return f.into_outcome(false);
            }
        }
    }
    fp.set_size(Some(bytes));
    match Arc::try_unwrap(file) {
        Ok(file) => finish(ctx, file, bytes, paths, name, None, started).await,
        Err(_) => Fail::disk("HLS output still open").into_outcome(false),
    }
}

/// The parts in `file` become an MP4. Returns its size.
async fn add_index(file: &Arc<File>, mark: Checkpoint, show: Show) -> Result<u64, Fail> {
    let file = file.clone();
    tokio::task::spawn_blocking(move || {
        let sources: Vec<usize> = show.parts.iter().map(|p| p.1).collect();
        let (head, moov) = mp4::index(&file, &mark.ends, &sources)?;
        write_all_at(&file, &moov, mark.bytes)?;
        write_all_at(&file, &head, 0)?;
        Ok(mark.bytes + moov.len() as u64)
    }).await.map_err(|e| Fail::disk(format!("internal error: {e}")))?.map_err(|e| match e {
        mp4::Problem::Disk(e) => disk_error(&e),
        mp4::Problem::Video(why) => Fail::fatal(why),
    })
}

#[cfg(test)]
#[test]
fn qualities_with_the_same_paths_are_told_apart() {
    let media = |rate: u32, token: &str| playlist::Media {
        init: Some(Url::parse("https://a.example/part.mp4").unwrap()),
        parts: vec![(Url::parse(&format!("https://a.example/part.mp4?rate={rate}&token={token}")).unwrap(), 2.0)],
        seconds: 2.0,
    };
    let id = |rate: u32, token: &str| Show::of(media(rate, token), None, (1080, rate as u64)).ok().unwrap().id;
    assert_eq!(id(5, "a"), id(5, "b"));
    assert_ne!(id(5, "a"), id(3, "a"));
}
