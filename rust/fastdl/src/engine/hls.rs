//! A finite HLS presentation with muxed MPEG-TS segments, written in playlist order.
//! Later segments download ahead into memory (up to `SLOT_BYTES` each), so one slow segment
//! does not stall the others; only its own slot waits for the writer.
use super::*;
use bytes::Bytes;
use sha2::{Digest, Sha256};
use std::collections::VecDeque;
use tokio::sync::{mpsc, Semaphore};

mod playlist;
#[cfg(test)]
mod tests;

const WINDOW: usize = 4;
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

async fn media(ctx: &Ctx, addr: &Addr, conn: &mut Conn, stop: &mut watch::Receiver<bool>, height: u32) -> Result<(Vec<Url>, f64), Fail> {
    match fetch_plan(ctx, addr, conn, stop, height, None).await? {
        playlist::Plan::Media { parts, seconds } => Ok((parts, seconds)),
        playlist::Plan::Variants(_) => Err(Fail::fatal("Too many nested HLS playlists")),
    }
}

/// The parts of the best quality under the height cap whose announced rate fits `max_bytes`
/// (all qualities have the same length: one media playlist tells it). The byte cap is also
/// enforced while writing; this only avoids downloading most of a file that cannot fit.
async fn resolve(ctx: &Ctx, mut addr: Addr, conn: &mut Conn, stop: &mut watch::Receiver<bool>, limits: crate::live::HlsLimits,
                 initial: Option<Response>) -> Result<Vec<Url>, Fail> {
    let height = limits.max_height;
    let variants = match fetch_plan(ctx, &addr, conn, stop, height, initial).await? {
        playlist::Plan::Media { parts, .. } => return Ok(parts),
        playlist::Plan::Variants(v) => v,
    };
    addr.url = variants[0].0.clone();
    let (parts, seconds) = media(ctx, &addr, conn, stop, height).await?;
    let Some(max) = limits.max_bytes else { return Ok(parts) };
    match variants.iter().position(|(_, rate)| *rate as f64 / 8.0 * seconds <= max as f64) {
        Some(0) => Ok(parts),
        Some(i) => {
            addr.url = variants[i].0.clone();
            Ok(media(ctx, &addr, conn, stop, height).await?.0)
        }
        None => Err(Fail::fatal("No HLS quality fits the download size limit")),
    }
}

#[derive(Serialize, Deserialize)]
struct Checkpoint {
    link: String,
    plan: String,
    next: usize,
    bytes: u64,
}

fn open(ctx: &Ctx, dir: &Path, prior: Option<&str>, mut mark: Checkpoint, count: usize) -> Result<(String, File, Checkpoint), Fail> {
    let mut claimed = ctx.claimed.lock().unwrap();
    for i in 0..10_000 {
        let name = prior.map(str::to_owned).unwrap_or_else(|| naming::with_index("video.ts", i));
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
            if old.plan == mark.plan && old.next <= count && old.bytes <= len && old.bytes % TS_PACKET == 0
                && old.bytes >= old.next as u64 * 3 * TS_PACKET && (old.next > 0 || old.bytes == 0) {
                mark.next = old.next;
                mark.bytes = old.bytes;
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

async fn segment(ctx: &Ctx, addr: Addr, mut conn: Conn, mut stop: watch::Receiver<bool>, tx: &mpsc::UnboundedSender<Message>,
                 room: &Semaphore) -> Result<Conn, Fail> {
    let mut resp = request(ctx, &addr, &mut conn, &mut stop).await?;
    let _active = Streaming::new(&conn.fp, None);
    let mut total = 0u64;
    let size = resp.content_length();
    while let Some(data) = chunk(&mut resp, &mut stop).await? {
        let len = data.len() as u64;
        ctx.stats.net_bytes.fetch_add(len, Relaxed);
        if total + len > MAX_SEGMENT {
            return Err(Fail::fatal("HLS segment too large"));
        }
        let skip = (TS_PACKET - total % TS_PACKET) % TS_PACKET;
        if data.iter().skip(skip as usize).step_by(TS_PACKET as usize).any(|&byte| byte != 0x47) {
            return Err(Fail::fatal("Only MPEG-TS segments can be downloaded from HLS"));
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
    if total < 3 * TS_PACKET || total % TS_PACKET != 0 || size.is_some_and(|n| n != total) {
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
async fn transfer(ctx: &Arc<Ctx>, fp: &Arc<FileProgress>, addr: Addr, conn: Conn, parts: Vec<Url>,
                  file: &Arc<File>, paths: &Paths, mark: &mut Checkpoint, max: Option<u64>, stop: &mut watch::Receiver<bool>) -> Result<(), Fail> {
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
        let target = fp.target_conns.load(Relaxed).clamp(1, WINDOW);
        while pending.len() < target && next < parts.len() {
            let host = parts[next].host_str().unwrap_or("");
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
            part.url = parts[next].clone();
            let ctx = ctx.clone();
            let cancel = stop.clone();
            workers.spawn(async move {
                let result = segment(&ctx, part, conn, cancel, &tx, &room).await;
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
    let parts = match resolve(ctx, addr.clone(), &mut conn, &mut stop, job.hls, initial).await {
        Ok(parts) => parts,
        Err(e) => return e.into_outcome(false),
    };
    // The presentation, not its tokens: a refreshed link may sign every part anew.
    let mut hash = Sha256::new();
    for part in &parts {
        hash.update(part.path().as_bytes());
        hash.update([0]);
    }
    let mark = Checkpoint { link: link_id(&job.url), plan: format!("{:x}", hash.finalize()), next: 0, bytes: 0 };
    let dir = job.out_dir.clone();
    let prior = job.name.clone().filter(|name| name.ends_with(".ts"));
    let ctx2 = ctx.clone();
    let count = parts.len();
    let opened = tokio::task::spawn_blocking(move || open(&ctx2, &dir, prior.as_deref(), mark, count)).await;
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
    fp.max_conns.store(WINDOW.min(count), Relaxed);
    fp.set_phase(Phase::Downloading);
    ctx.wake.notify_one();
    let result = transfer(ctx, fp, addr, conn, parts, &file, &paths, &mut mark, job.hls.max_bytes, &mut stop).await;
    if let Err(e) = result {
        fp.received.store(mark.bytes, Relaxed);
        if mark.bytes > before {
            if let Err(f) = save(&file, &paths, &mark).await {
                return f.into_outcome(false);
            }
        }
        return e.into_outcome(mark.bytes > before);
    }
    fp.set_size(Some(mark.bytes));
    fp.set_phase(Phase::Finishing);
    match Arc::try_unwrap(file) {
        Ok(file) => finish(ctx, file, mark.bytes, paths, name, None, started).await,
        Err(_) => Fail::disk("HLS output still open").into_outcome(false),
    }
}
