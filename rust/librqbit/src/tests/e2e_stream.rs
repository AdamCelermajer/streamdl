use std::{net::Ipv4Addr, time::Duration};

use anyhow::Context;
use tempfile::TempDir;
use tokio::{io::AsyncReadExt, time::timeout};
use tracing::info;

use crate::{
    AddTorrent, CreateTorrentOptions, Session, create_torrent,
    spawn_utils::BlockingSpawner,
    tests::test_util::{TestPeerMetadata, setup_test_logging},
};

use super::test_util::create_default_random_dir_with_torrents;

async fn e2e_stream() -> anyhow::Result<()> {
    setup_test_logging();
    let files = create_default_random_dir_with_torrents(1, 8192, Some("test_e2e_stream"));
    let torrent = create_torrent(
        files.path(),
        CreateTorrentOptions {
            name: None,
            piece_length: Some(1024),
            ..Default::default()
        },
        &BlockingSpawner::new(1),
    )
    .await?;

    let orig_content = std::fs::read(files.path().join("0.data")).unwrap();
    let server_session = Session::new_with_opts(
        files.path().into(),
        crate::SessionOptions {
            dht: None,
            peer_id: Some(TestPeerMetadata::good().as_peer_id()),
            listen: Some(crate::listen::ListenerOptions {
                listen_addr: (Ipv4Addr::LOCALHOST, 16001).into(),
                ..Default::default()
            }),
            ..Default::default()
        },
    )
    .await
    .context("error creating server session")?;

    info!("created server session");

    timeout(
        Duration::from_secs(5),
        server_session
            .add_torrent(
                AddTorrent::from_bytes(torrent.as_bytes()?),
                Some(crate::AddTorrentOptions {
                    paused: false,
                    output_folder: Some(files.path().to_str().unwrap().to_owned()),
                    overwrite: true,
                    ..Default::default()
                }),
            )
            .await?
            .into_handle()
            .unwrap()
            .wait_until_completed(),
    )
    .await?
    .context("error adding torrent")?;

    info!("server torrent was completed");

    let peer = server_session
        .listen_addr()
        .context("expected listen_addr to be set")?;

    let client_dir = TempDir::with_prefix("test_e2e_stream_client")?;

    let client_session = Session::new_with_opts(
        client_dir.path().into(),
        crate::SessionOptions {
            dht: None,
            peer_id: Some(TestPeerMetadata::good().as_peer_id()),
            ..Default::default()
        },
    )
    .await?;

    info!("created client session");

    let client_handle = client_session
        .add_torrent(
            AddTorrent::from_bytes(torrent.as_bytes()?),
            Some(crate::AddTorrentOptions {
                paused: false,
                initial_peers: Some(vec![peer]),
                ..Default::default()
            }),
        )
        .await?
        .into_handle()
        .unwrap();

    client_handle.wait_until_initialized().await?;

    info!("client torrent initialized, starting stream");

    let mut stream = client_handle.stream(0).await?;
    let mut buf = Vec::<u8>::with_capacity(8192);
    stream.read_to_end(&mut buf).await?;

    if buf != orig_content {
        panic!("contents differ")
    }

    Ok(())
}

#[tokio::test(flavor = "multi_thread")]
async fn test_e2e_stream() -> anyhow::Result<()> {
    timeout(Duration::from_secs(10), e2e_stream()).await?
}

/// StreamDL: people who do not answer do not keep others from being called.
#[tokio::test(flavor = "multi_thread")]
async fn silent_addresses_take_no_place() -> anyhow::Result<()> {
    setup_test_logging();
    let files = create_default_random_dir_with_torrents(1, 8192, Some("test_silent_addresses"));
    let options = CreateTorrentOptions { piece_length: Some(1024), ..Default::default() };
    let torrent = create_torrent(files.path(), options, &BlockingSpawner::new(1)).await?;
    let listen = crate::ListenerOptions { listen_addr: (Ipv4Addr::LOCALHOST, 0).into(), ..Default::default() };
    let options = crate::SessionOptions { dht: None, listen: Some(listen), ..Default::default() };
    let sender = Session::new_with_opts(files.path().into(), options).await?;
    let options = crate::AddTorrentOptions {
        output_folder: Some(files.path().to_str().unwrap().to_owned()),
        overwrite: true,
        ..Default::default()
    };
    let there = sender.add_torrent(AddTorrent::from_bytes(torrent.as_bytes()?), Some(options)).await?.into_handle().unwrap();
    timeout(Duration::from_secs(5), there.wait_until_completed()).await??;

    // They take the connection and never say a word: each one is waited for 10 s.
    let mut silent = Vec::new();
    for _ in 0..8 {
        silent.push(tokio::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?);
    }
    let mut peers = silent.iter().map(|l| l.local_addr()).collect::<Result<Vec<_>, _>>()?;
    peers.push((Ipv4Addr::LOCALHOST, sender.listen_addr().unwrap().port()).into());
    let dir = TempDir::with_prefix("test_silent_addresses")?;
    let session = Session::new_with_opts(dir.path().into(), crate::SessionOptions { dht: None, ..Default::default() }).await?;
    let options = crate::AddTorrentOptions { initial_peers: Some(peers), peer_limit: Some(4), ..Default::default() };
    let handle = session.add_torrent(AddTorrent::from_bytes(torrent.as_bytes()?), Some(options)).await?.into_handle().unwrap();
    timeout(Duration::from_secs(5), handle.wait_until_completed()).await.context("the one that has it was not reached")??;
    Ok(())
}
