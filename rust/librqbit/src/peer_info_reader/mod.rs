use std::{
    net::SocketAddr,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering::Relaxed},
    },
    time::Duration,
};

use bencode::from_bytes;
use buffers::{ByteBuf, ByteBufOwned};
use bytes::Bytes;
use librqbit_core::{
    constants::CHUNK_SIZE,
    hash_id::Id20,
    lengths::{ChunkInfo, last_element_size},
    torrent_metainfo::TorrentMetaV1Info,
};
use parking_lot::{Mutex, RwLock};
use peer_binary_protocol::{
    Handshake, Message,
    extended::{
        ExtendedMessage,
        handshake::ExtendedHandshake,
        ut_metadata::{UtMetadata, UtMetadataData},
    },
};
use sha1w::{ISha1, Sha1};
use tokio::sync::mpsc::UnboundedSender;
use anyhow::Context;
use tracing::trace;

use crate::{
    dht_utils::LISTS_KB,
    peer_connection::{
        PeerConnection, PeerConnectionHandler, PeerConnectionOptions, WriterRequest,
    },
    spawn_utils::BlockingSpawner,
    stream_connect::{ConnectionKind, StreamConnector},
};

// StreamDL: a peer that sends nothing of the metadata for this long is given up. (Only a few are
// asked at a time, and since `QUIET` in peer_connection.rs a silent one kept its place for minutes.)
const NO_PROGRESS: Duration = Duration::from_secs(10);

pub(crate) async fn read_metainfo_from_peer(
    addr: SocketAddr,
    peer_id: Id20,
    info_hash: Id20,
    peer_connection_options: Option<PeerConnectionOptions>,
    spawner: BlockingSpawner,
    connector: Arc<StreamConnector>,
    client_name_and_version: String,
    calls: &tokio::sync::Semaphore,
    turns: &tokio::sync::Semaphore,
) -> anyhow::Result<TorrentAndInfoBytes> {
    let (result_tx, result_rx) = tokio::sync::oneshot::channel::<
        Result<(TorrentMetaV1Info<ByteBufOwned>, ByteBufOwned), bencode::DeserializeError>,
    >();
    let (writer_tx, writer_rx) = tokio::sync::mpsc::unbounded_channel::<WriterRequest>();
    let progress = Arc::new(AtomicUsize::new(0));
    let (ready_tx, ready_rx) = tokio::sync::oneshot::channel();
    let writer = writer_tx.clone();
    let handler = Handler {
        calls,
        ready_tx: Mutex::new(Some(ready_tx)),
        progress: progress.clone(),
        addr,
        info_hash,
        writer_tx,
        result_tx: Mutex::new(Some(result_tx)),
        locked: RwLock::new(None),
        client_name_and_version,
    };
    let connection = PeerConnection::new(
        addr,
        info_hash,
        peer_id,
        handler,
        peer_connection_options,
        spawner,
        connector,
    );

    let result_reader = result_rx;
    let (_, brx) = tokio::sync::broadcast::channel(1);
    let connection_runner = async move { connection.manage_peer_outgoing(writer_rx, brx).await };
    // StreamDL: all of them send all of the list over one line, so each waits for its turn.
    let ask = async move {
        let mut _turn = None;
        if let Ok(pieces) = ready_rx.await {
            _turn = turns.acquire_many((pieces * CHUNK_SIZE / 1024).clamp(1, LISTS_KB)).await.ok();
            for i in 0..pieces {
                let request = Message::Extended(ExtendedMessage::UtMetadata(UtMetadata::Request(i)));
                let _ = writer.send(WriterRequest::Message(request));
            }
        }
        // (The turn ends with the connection.)
        std::future::pending::<()>().await
    };
    let no_progress = async move {
        let mut before = 0;
        loop {
            tokio::time::sleep(NO_PROGRESS).await;
            let now = progress.load(Relaxed);
            if now == before {
                return;
            }
            before = now;
        }
    };

    tokio::select! {
        result = result_reader => Ok(result??),
        _ = no_progress => anyhow::bail!("the peer sends no metadata"),
        () = ask => anyhow::bail!("not possible"),
        whatever = connection_runner => match whatever {
            Ok(_) => anyhow::bail!("connection runner completed first"),
            Err(e) => Err(e.into())
        }
    }
}

/// StreamDL: the largest list of files. (50,000 files with long names take about 5 MB.) It was
/// 32 MB, from each of 128 strangers at once, and none of it is checked before its end.
const MAX_METADATA: u32 = 8 * 1024 * 1024;
/// StreamDL: larger lists than this are read from a few at a time only.
const LARGE_METADATA: u32 = 1024 * 1024;
static LARGE: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(4);

#[derive(Default)]
struct HandlerLocked {
    /// StreamDL: the place among the large ones.
    _large: Option<tokio::sync::SemaphorePermit<'static>>,
    metadata_size: u32,
    total_pieces: usize,
    buffer: Vec<u8>,
    received_pieces: Vec<bool>,
}

impl HandlerLocked {
    fn new(metadata_size: u32) -> anyhow::Result<Self> {
        if metadata_size > MAX_METADATA {
            anyhow::bail!("metadata size {} is too big", metadata_size);
        }
        let _large = if metadata_size > LARGE_METADATA {
            Some(LARGE.try_acquire().context("too many large lists at once")?)
        } else {
            None
        };
        let buffer = vec![0u8; metadata_size as usize];
        let total_pieces: usize = (metadata_size as u64)
            .div_ceil(CHUNK_SIZE as u64)
            .try_into()?;
        let received_pieces = vec![false; total_pieces];
        Ok(Self {
            _large,
            metadata_size,
            received_pieces,
            buffer,
            total_pieces,
        })
    }
    fn piece_size(&self, index: u32) -> usize {
        if index as usize == self.total_pieces - 1 {
            last_element_size(self.metadata_size as u64, CHUNK_SIZE as u64)
                .try_into()
                .unwrap()
        } else {
            CHUNK_SIZE as usize
        }
    }
    fn record_piece(
        &mut self,
        d: &UtMetadataData<ByteBuf>,
        info_hash: &Id20,
    ) -> anyhow::Result<bool> {
        let piece = d.piece();
        if piece as usize >= self.total_pieces {
            anyhow::bail!("wrong index");
        }
        let offset = (piece * CHUNK_SIZE) as usize;
        let size = self.piece_size(piece);
        if d.len() != size {
            anyhow::bail!(
                "expected length of piece {} to be {}, but got {}",
                piece,
                size,
                d.len()
            );
        }
        if self.received_pieces[piece as usize] {
            anyhow::bail!("already received piece {}", piece);
        }
        d.copy_to_slice(&mut self.buffer[offset..offset + d.len()]);
        self.received_pieces[piece as usize] = true;

        if self.received_pieces.iter().all(|p| *p) {
            // check metadata
            let mut hash = Sha1::new();
            hash.update(&self.buffer);
            if hash.finish() != info_hash.0 {
                anyhow::bail!("info checksum invalid");
            }
            Ok(true)
        } else {
            Ok(false)
        }
    }
}

pub type TorrentAndInfoBytes = (TorrentMetaV1Info<ByteBufOwned>, ByteBufOwned);

struct Handler<'a> {
    /// StreamDL: each call has a place in it.
    calls: &'a tokio::sync::Semaphore,
    /// The list can be asked for: so many pieces.
    ready_tx: Mutex<Option<tokio::sync::oneshot::Sender<u32>>>,
    // How many useful messages have come.
    progress: Arc<AtomicUsize>,
    addr: SocketAddr,
    info_hash: Id20,
    writer_tx: UnboundedSender<WriterRequest>,
    result_tx: Mutex<
        Option<
            tokio::sync::oneshot::Sender<Result<TorrentAndInfoBytes, bencode::DeserializeError>>,
        >,
    >,
    locked: RwLock<Option<HandlerLocked>>,
    client_name_and_version: String,
}

impl PeerConnectionHandler for Handler<'_> {
    fn should_send_bitfield(&self) -> bool {
        false
    }

    /// Others who were not called yet come first.
    fn may_call_again(&self, likely: bool) -> bool {
        likely || self.calls.available_permits() > 0
    }

    fn serialize_bitfield_message_to_buf(&self, _buf: &mut [u8]) -> anyhow::Result<usize> {
        Ok(0)
    }

    fn on_handshake(&self, handshake: Handshake, _kind: ConnectionKind) -> anyhow::Result<()> {
        if !handshake.supports_extended() {
            anyhow::bail!(
                "this peer does not support extended handshaking, which is a prerequisite to download metadata"
            )
        }
        Ok(())
    }

    async fn on_received_message(&self, msg: Message<'_>) -> anyhow::Result<()> {
        trace!("{}: received message: {:?}", self.addr, msg);

        if let Message::Extended(ExtendedMessage::UtMetadata(UtMetadata::Data(utdata))) = msg {
            let piece_ready = self
                .locked
                .write()
                .as_mut()
                .ok_or_else(|| anyhow::anyhow!("metadata that was not asked for"))?
                .record_piece(&utdata, &self.info_hash)?;
            self.progress.fetch_add(1, Relaxed);
            if piece_ready {
                let buf = Bytes::from(self.locked.write().take().unwrap().buffer);
                let info = from_bytes::<TorrentMetaV1Info<ByteBuf>>(&buf)
                    .map(|i| {
                        use clone_to_owned::CloneToOwned;
                        i.clone_to_owned(Some(&buf))
                    })
                    .map_err(|e| {
                        trace!("error deserializing TorrentMetaV1Info: {e:#}");
                        e.into_kind()
                    })
                    .map(|i| (i, ByteBufOwned(buf)));

                self.result_tx
                    .lock()
                    .take()
                    .ok_or_else(|| anyhow::anyhow!("oneshot is consumed"))?
                    .send(info)
                    .map_err(|_| {
                        anyhow::anyhow!("torrent info deserialized, but consumer closed")
                    })?;
            }
        }
        Ok(())
    }

    fn on_uploaded_bytes(&self, _bytes: u32) {}

    fn read_chunk(&self, _chunk: &ChunkInfo, _buf: &mut [u8]) -> anyhow::Result<()> {
        anyhow::bail!("the peer is not supposed to be requesting chunks")
    }

    fn on_extended_handshake(
        &self,
        extended_handshake: &ExtendedHandshake<ByteBuf>,
    ) -> anyhow::Result<()> {
        let metadata_size = match extended_handshake.metadata_size {
            Some(metadata_size) => metadata_size,
            None => anyhow::bail!("peer does not have metadata_size"),
        };

        if extended_handshake.m.ut_metadata.is_none() {
            anyhow::bail!("peer does not support ut_metadata");
        }

        // StreamDL: a second one would ask for everything again, thousands of messages for one.
        if self.locked.read().is_some() {
            anyhow::bail!("a second extended handshake");
        }
        self.progress.fetch_add(1, Relaxed);

        self.writer_tx
            .send(WriterRequest::Message(Message::Unchoke))?;
        self.writer_tx
            .send(WriterRequest::Message(Message::Interested))?;

        let inner = HandlerLocked::new(metadata_size)?;
        let total_pieces = inner.total_pieces;

        self.locked.write().replace(inner);

        if let Some(ready) = self.ready_tx.lock().take() {
            let _ = ready.send(total_pieces.try_into()?);
        }
        Ok(())
    }

    fn should_transmit_have(&self, _id: librqbit_core::lengths::ValidPieceIndex) -> bool {
        false
    }

    fn client_name_and_version(&self) -> &str {
        &self.client_name_and_version
    }
}
