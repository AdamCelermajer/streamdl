# fastdl, the downloader

What `rust/fastdl` offers the bridge's `downloads/` module, tested against mock servers (see
"Verified" and "Not verified" at the end). The seam of `docs/CONTRACT.md` section 5.3 is
unchanged; this file adds the details.

## 1. What it is

`engine`, `manager`, `tuner`, `hosts`, `progress`, `naming`, `net`, `platform`,
`plugins` (what turns a link into a download) and `torrent` (what names a torrent).

Every link is a plain download of that address (redirects followed); a `magnet:` link is refused
(the bridge has its own torrent engine, CONTRACT 5.4).
No child processes, no archive extraction, nothing is downloaded besides the file itself.

## 2. The download list: `fastdl::manager::Manager`

```rust
let client = fastdl::engine::build_client()?;                 // rustls + ring; Windows: SChannel
let (log_tx, log_rx) = tokio::sync::mpsc::unbounded_channel::<String>();
let m = Manager::new(Settings { mode: Mode::Fixed { parallel: 2, connections: 4 }, retries: 5 }, client, log_tx);
runtime.spawn(m.clone().run(false));                           // runs until m.shutdown()
```

| Call | Meaning |
|---|---|
| `add(&[link], out_dir) -> Vec<ItemId>` | http(s). Empty if that link is already in the list for that folder. An invalid link is added as a `Failed` item. |
| `add_with_headers(link, out_dir, &[(name, value)]) -> Option<ItemId>` | One plain http(s) link with extra request headers (a stream's `headers`). They go to the link's own server only, not to servers it redirects to. `None`: already in the list, or a header is not valid. |
| `replace_link(id, new_link) -> bool` | A fresh address for the SAME file (see section 3). Keeps id, folder, file name, headers and the partial file. `false` if the item is running, finished, unknown, or the link is invalid or taken. |
| `replace_link_with(id, new_link, &[(name, value)], paused) -> bool` | `replace_link` for a fresh link that has its own headers, in one step under the list's lock. The headers take the place of the old ones (empty: none). `paused = true`: the item ends `Paused` whatever it was and is never started in between (`resume` starts it); `false`: as `replace_link` (failed/waiting -> queued, paused stays paused). Also `false` if a header is not valid. |
| `pause(&[id])`, `resume(&[id])` | `resume` also retries `Failed` items. |
| `remove(&[id], delete_partial)` | Finished files are never deleted. With `delete_partial` (= the user cancelled), `<name>.part` and `.part.meta` go too. |
| `pause_all()`, `resume_all()`, `retry_failed()` | |
| `snapshot() -> Vec<ItemView>`, `view(id) -> Option<ItemView>` | Cheap (one lock, no IO): fine to poll twice a second. |
| `shutdown()` | Stops everything; progress is saved; `run` returns. |

`ItemId` (`u64`) is only valid inside one `Manager` (one process run): keep your own download
id in SQLite and map it to the `ItemId` you got from `add`.

### `ItemView`

| Field | |
|---|---|
| `id`, `link`, `out_dir` | `link` is what was added (or the replacement). |
| `status` | `Queued`, `Running`, `Waiting` (tried again at `retry_at`: a server is busy, a retry), `Paused`, `Done`, `Skipped` (the file was there already), `Failed`. |
| `message` | Why it waits or failed; for `Done`, a size/time line. Never holds a link's token. A retry after an error still ends with "(retry 2/5)". |
| `note` | While `Running`: what it does before bytes move. |
| `file_name` | The file's name inside `out_dir`, once known (from the server's first answer). Partial file: `<file_name>.part` + `<file_name>.part.meta`. |
| `speed_bps`, `eta_secs` | Smoothed speed; 0 / `None` when not running. |
| `bytes() -> (received, Option<size>)` | |
| `file_path() -> Option<PathBuf>` | The finished file (`Done`/`Skipped`), else `None`. |
| `progress` | `Arc<FileProgress>`: `resolving()` (no bytes yet), `phase()`, `received`, `size()`. |

Mapping to `DownloadState`: `Queued` -> Queued; `Running` with `progress.resolving()` or
`Waiting` -> Preparing (show `message`/`note`); `Running` -> Downloading; `Paused`; `Failed`;
`Done`/`Skipped` -> Completed (move `file_path()` into the library layout).

## 3. Expired links

- **Direct `Url` items whose address redirects** (an addon URL that redirects to a CDN): the
  engine goes back to the original address by itself when the redirect target expires.
- **Direct `Url` items whose own address expired** (answers 401/403/404/410): the item ends
  `Failed` with the partial file kept (`HTTP 403 ...` in `message`). Get the fresh URL
  (`Stremio::refetch_stream`) and call `m.replace_link(id, &fresh_url)`: same item, same
  partial file, queued again. After an app restart the equivalent is `add(&[fresh_url], same
  staging dir)`. Both continue the `.part` when the fresh address serves the same file name
  and size, and the same ETag (else Last-Modified) when both answers have one; if not, the
  file starts again from zero in the same folder. This was verified on a mock server that
  sends neither header. On a real CDN it restarts from zero if the ETag or Last-Modified of
  the same file differs between two links (not observed either way). `remove(id, false)` then
  `add` of the fresh URL also works, but `replace_link` keeps the `ItemId`.
  The expiry itself was modelled as HTTP 403; what a real addon or CDN link answers once it
  has expired was not observed. Any 4xx at the start of an attempt ends the item `Failed`
  (5xx, 408, 429 are retried), so the rule above holds for 401/403/404/410 alike.

## 4. Secrets

- `ItemView::link` and the lines of the log channel (`log_rx`) contain the links as added;
  stream URLs can carry tokens or keys. Never forward log lines or `link` to logcat or to the
  UI. Use `fastdl::net::redact(text)` on anything shown that might hold a
  `token=` value.
- `.part.meta` stores a SHA-256 of the link, not the link.
- Resolved CDN links never appear in messages, notes or log lines.

## 5. Files on disk

fastdl names the file: the server's
`Content-Disposition` name, else the last part of the URL path (sanitised; `name (1).ext` if
taken by another file). While downloading: `<name>.part` (sparse, full size) and
`<name>.part.meta`. One staging folder per download (`<downloads_dir>/.staging/<id>/`) keeps
names from colliding and makes the rename into the library layout atomic.

## Verified

`cargo test -p fastdl`, all against local mock servers:

- An idle `Manager` (empty, or only failed/paused/finished items) does not wake on a timer.
- A plain link that expires: `Failed` with the partial kept; `replace_link` continues it.
- The same across a "restart" (a new `Manager`, the fresh URL added for the same folder).
- Headers of `add_with_headers` go with every request; speed/ETA/file name in `ItemView`.

## Not verified

- ETag/Last-Modified behaviour of real CDN links, and the real answer of an expired link (see
  section 3).
