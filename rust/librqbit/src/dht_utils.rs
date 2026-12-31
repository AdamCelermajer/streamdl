use std::{collections::HashSet, net::SocketAddr, sync::Arc, time::Duration};

use anyhow::Context;
use buffers::ByteBufOwned;
use futures::{Stream, StreamExt, stream::FuturesUnordered};
use librqbit_core::torrent_metainfo::TorrentMetaV1Info;
use tracing::{Instrument, debug, debug_span};

use crate::{
    peer_connection::PeerConnectionOptions, peer_info_reader, spawn_utils::BlockingSpawner,
    stream_connect::StreamConnector,
};
use librqbit_core::hash_id::Id20;

#[derive(Debug)]
#[allow(clippy::large_enum_variant)]
pub enum ReadMetainfoResult<Rx> {
    Found {
        info: TorrentMetaV1Info<ByteBufOwned>,
        info_bytes: ByteBufOwned,
        rx: Rx,
        seen: HashSet<SocketAddr>,
    },
    ChannelClosed {
        #[allow(dead_code)]
        seen: HashSet<SocketAddr>,
    },
}

/// StreamDL: addresses that are asked or wait for it. More are taken when there is room: a tracker
/// can name millions, and each costs memory from the moment it is here.
const MAX_WAITING: usize = 512;

/// StreamDL: so many KB of file lists may be on their way at once, and so many more every 100 ms. When everybody who
/// answered sent the whole list, one of 300 KB from 60 people took 7 s on a line of 20 Mbit/s, and 17 MB came for it.
/// (A small one still comes from all of them: the quickest wins.)
pub(crate) const LISTS_KB: u32 = 1000;
const LISTS_MORE_KB: usize = 300;

pub async fn read_metainfo_from_peer_receiver<A: Stream<Item = SocketAddr> + Unpin>(
    peer_id: Id20,
    info_hash: Id20,
    initial_addrs: Vec<SocketAddr>,
    addrs_stream: A,
    peer_connection_options: Option<PeerConnectionOptions>,
    connector: Arc<StreamConnector>,
    client_name_and_version: String,
) -> ReadMetainfoResult<A> {
    let mut seen = HashSet::<SocketAddr>::new();
    let mut addrs = addrs_stream;

    let semaphore = tokio::sync::Semaphore::new(128);

    let turns = tokio::sync::Semaphore::new(LISTS_KB as usize);
    let mut more = tokio::time::interval(Duration::from_millis(100));

    let read_info_guarded = |addr| {
        let semaphore = &semaphore;
        let turns = &turns;
        let connector = connector.clone();
        let client_name_and_version = client_name_and_version.clone();
        async move {
            let token = semaphore.acquire().await?;
            let ret = peer_info_reader::read_metainfo_from_peer(
                addr,
                peer_id,
                info_hash,
                peer_connection_options,
                // This shouldn't be called anyway as we aren't reading/writing to disk, so it's
                // ok not to use a shared one.
                BlockingSpawner::new(1),
                connector,
                client_name_and_version,
                semaphore,
                turns,
            )
            .instrument(debug_span!("read_metainfo_from_peer", ?addr))
            .await
            .with_context(|| format!("error reading metainfo from {addr}"));
            drop(token);
            ret
        }
    };

    let mut unordered = FuturesUnordered::new();

    for a in initial_addrs {
        seen.insert(a);
        unordered.push(read_info_guarded(a));
    }

    let mut addrs_completed = false;

    loop {
        if addrs_completed && unordered.is_empty() {
            return ReadMetainfoResult::ChannelClosed { seen };
        }

        tokio::select! {
            done = unordered.next(), if !unordered.is_empty() => {
                match done {
                    Some(Ok((info, info_bytes))) => return ReadMetainfoResult::Found { info, info_bytes, seen, rx: addrs },
                    Some(Err(e)) => {
                        debug!("{:#}", e);
                    },
                    None => unreachable!()
                }
            }

            _ = more.tick() => turns.add_permits(LISTS_MORE_KB),

            next_addr = addrs.next(), if !addrs_completed && unordered.len() < MAX_WAITING => {
                match next_addr {
                    Some(addr) => {
                        if seen.insert(addr) {
                            unordered.push(read_info_guarded(addr));
                        }
                        continue;
                    },
                    None => {
                        addrs_completed = true;
                    },
                }
            }
        };
    }
}

#[cfg(test)]
mod tests {
    use dht::{DhtBuilder, Id20};
    use librqbit_core::peer_id::generate_peer_id;

    use super::*;
    use std::{
        str::FromStr,
        sync::{Arc, Once},
    };

    /// A tracker or the DHT can send addresses without end.
    #[tokio::test]
    async fn addresses_wait_until_there_is_room() {
        use std::{
            net::{Ipv6Addr, SocketAddrV6},
            sync::atomic::{AtomicU32, Ordering::Relaxed},
        };
        // Somebody who never says anything. (The flow label makes each address another one.)
        let Ok(silent) = tokio::net::TcpListener::bind("[::1]:0").await else {
            return;
        };
        let port = silent.local_addr().unwrap().port();
        let taken = Arc::new(AtomicU32::new(0));
        let addrs = futures::stream::iter((1..100_000u32).map({
            let taken = taken.clone();
            move |i| {
                taken.fetch_add(1, Relaxed);
                SocketAddrV6::new(Ipv6Addr::LOCALHOST, port, i, 0).into()
            }
        }));
        let asking = read_metainfo_from_peer_receiver(
            generate_peer_id(b"-xx1234-"),
            Id20::new([1; 20]),
            Vec::new(),
            addrs,
            None,
            Arc::new(StreamConnector::new(Default::default())),
            crate::client_name_and_version().to_owned(),
        );
        let _ = tokio::time::timeout(std::time::Duration::from_secs(1), asking).await;
        let taken = taken.load(Relaxed);
        assert!((128..=1000).contains(&taken), "{taken} addresses");
    }

    static LOG_INIT: Once = Once::new();

    fn init_logging() {
        #[allow(unused_must_use)]
        LOG_INIT.call_once(|| {
            // pretty_env_logger::try_init();
        })
    }

    #[tokio::test]
    #[ignore]
    async fn read_metainfo_from_dht() {
        init_logging();

        let info_hash = Id20::from_str("cab507494d02ebb1178b38f2e9d7be299c86b862").unwrap();
        let dht = DhtBuilder::new().await.unwrap();

        let peer_rx = dht.get_peers(info_hash, None);
        let peer_id = generate_peer_id(b"-xx1234-");
        match read_metainfo_from_peer_receiver(
            peer_id,
            info_hash,
            Vec::new(),
            peer_rx,
            None,
            Arc::new(StreamConnector::new(Default::default())),
            crate::client_name_and_version().to_owned(),
        )
        .await
        {
            ReadMetainfoResult::Found { info, .. } => dbg!(info),
            ReadMetainfoResult::ChannelClosed { .. } => todo!("should not have happened"),
        };
    }
}
