//! StreamDL: what a torrent says about its sizes is checked before anything is made from it.
//!
//! A torrent is written by strangers, and the phone gets it from strangers. librqbit-core takes its
//! sizes as they are: a torrent of 200 bytes that names four billion pieces made the app reserve
//! gigabytes and end, and a piece length of 0 ended the task that opens it.

use anyhow::{Context, bail};
use librqbit_core::torrent_metainfo::TorrentMetaV1Info;

/// (The largest pieces in use are 16 to 64 MB.)
const MAX_PIECE_LENGTH: u32 = 256 * 1024 * 1024;
/// 8 TB: the list of its blocks takes 64 MB.
const MAX_LENGTH: u64 = 1 << 43;
/// Every file costs memory, and time with every block that arrives.
const MAX_FILES: usize = 50_000;

/// Fails if the sizes in `info` do not fit together, or are more than a phone can handle.
pub(crate) fn check<B: AsRef<[u8]>>(info: &TorrentMetaV1Info<B>) -> anyhow::Result<()> {
    if info.piece_length == 0 || info.piece_length > MAX_PIECE_LENGTH {
        bail!("bad torrent: pieces of {} bytes", info.piece_length);
    }
    let files = info.files.as_deref().unwrap_or(&[]);
    if files.len() > MAX_FILES {
        bail!("bad torrent: {} files", files.len());
    }
    let length = files
        .iter()
        .map(|f| f.length)
        .chain(info.length)
        .try_fold(0u64, |sum, len| sum.checked_add(len))
        .filter(|sum| *sum <= MAX_LENGTH)
        .context("bad torrent: it is too large")?;
    // A checksum of 20 bytes for every piece. (One too many is harmless: some programs, this
    // library too, add one when the last piece is a whole one.)
    let pieces = length.div_ceil(info.piece_length as u64);
    let checksums = info.pieces.as_ref().len() as u64;
    if checksums < pieces * 20 {
        bail!("bad torrent: {pieces} pieces, but {checksums} bytes of checksums");
    }
    Ok(())
}
