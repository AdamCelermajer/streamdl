//! StreamDL: torrents and peers that mean harm.

use std::{net::SocketAddr, num::NonZeroU32, sync::Arc, time::Duration};

use bytes::Bytes;
use librqbit_core::hash_id::Id20;
use peer_binary_protocol::{MY_EXTENDED_UT_METADATA, MY_EXTENDED_UT_PEX};
use sha1w::{ISha1, Sha1};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
};

use crate::{AddTorrent, AddTorrentOptions, Session, SessionOptions};

fn bstr(b: &[u8]) -> Vec<u8> {
    [format!("{}:", b.len()).as_bytes(), b].concat()
}

/// The `info` of a torrent. `files`: names and lengths; one without a name: a torrent of one file.
fn info(files: &[(&str, u64)], piece_length: u64, checksums: &[u8]) -> Vec<u8> {
    let mut out = b"d".to_vec();
    match files {
        [("", len)] => out.extend(format!("6:lengthi{len}e").bytes()),
        _ => {
            out.extend(b"5:filesl");
            for (name, len) in files {
                out.extend(format!("d6:lengthi{len}e4:pathl").bytes());
                out.extend(bstr(name.as_bytes()));
                out.extend(b"ee");
            }
            out.push(b'e');
        }
    }
    out.extend(b"4:name4:Pack");
    out.extend(format!("12:piece lengthi{piece_length}e6:pieces").bytes());
    out.extend(bstr(checksums));
    out.push(b'e');
    out
}

async fn session(dir: &std::path::Path) -> Arc<Session> {
    let options = SessionOptions {
        dht: None,
        listen: None,
        disable_local_service_discovery: true,
        ..Default::default()
    };
    Session::new_with_opts(dir.to_owned(), options)
        .await
        .unwrap()
}

/// Sizes that do not fit together, or that would take the phone's whole memory.
#[tokio::test]
async fn a_torrent_with_impossible_sizes_is_refused() {
    let dir = tempfile::tempdir().unwrap();
    let session = session(dir.path()).await;
    let open = |info: Vec<u8>| {
        let torrent = [b"d4:info".as_slice(), &info, b"e"].concat();
        let options = AddTorrentOptions {
            list_only: true,
            ..Default::default()
        };
        let session = session.clone();
        // (In a task: a panic is an answer too.)
        tokio::spawn(async move {
            session
                .add_torrent(
                    AddTorrent::TorrentFileBytes(Bytes::from(torrent)),
                    Some(options),
                )
                .await
                .map(|_| ())
                .map_err(|e| format!("{e:#}"))
        })
    };
    let sum = [7u8; 20];
    assert_eq!(
        open(info(&[("", 1000)], 16384, &sum)).await.unwrap(),
        Ok(())
    );
    assert_eq!(
        open(info(
            &[("a", 16384), ("empty", 0), ("b", 1)],
            16384,
            &[sum, sum].concat()
        ))
        .await
        .unwrap(),
        Ok(())
    );
    assert_eq!(
        open(info(&[("", 16384)], 16384, &[sum, sum].concat()))
            .await
            .unwrap(),
        Ok(())
    );

    let bad = [
        ("four billion pieces", info(&[("", 4_000_000_000)], 1, &sum)),
        ("a piece length of 0", info(&[("", 1000)], 0, &sum)),
        (
            "one checksum too few",
            info(&[("", 16385)], 16384, &sum),
        ),
        (
            "lengths that add up to 8",
            info(&[("a", u64::MAX), ("b", 9)], 16384, &sum),
        ),
        (
            "more pieces than can be counted",
            info(&[("", (1 << 32) * 16384 + 1)], 16384, &sum),
        ),
        (
            "very large pieces",
            info(&[("", 1000)], u32::MAX as u64, &sum),
        ),
        ("no checksums", info(&[("", 1000)], 16384, &[])),
    ];
    for (what, info) in bad {
        match open(info).await {
            Ok(Err(e)) => assert!(e.contains("bad torrent"), "{what}: {e}"),
            Ok(Ok(())) => panic!("{what}: accepted"),
            Err(e) => panic!("{what}: {e}"),
        }
    }
}

/// What a peer of the tests says first: that it knows the extensions, and nothing else.
fn hello(info_hash: [u8; 20]) -> Vec<u8> {
    let mut out = b"\x13BitTorrent protocol".to_vec();
    out.extend([0, 0, 0, 0, 0, 0x10, 0, 0]);
    out.extend(info_hash);
    out.extend(b"-XX0001-abcdefghijkl");
    out
}

/// A message of an extension: `id` is the receiver's number for it (0: the extended handshake).
fn extended(id: u8, body: &[u8]) -> Vec<u8> {
    let mut out = (body.len() as u32 + 2).to_be_bytes().to_vec();
    out.extend([20, id]);
    out.extend(body);
    out
}

fn sha1(data: &[u8]) -> [u8; 20] {
    let mut hash = Sha1::new();
    hash.update(data);
    hash.finish()
}

/// The body of the message that sends `info` (it fits in one).
fn metadata_part(info: &[u8]) -> Vec<u8> {
    let head = format!("d8:msg_typei1e5:piecei0e10:total_sizei{}ee", info.len());
    [head.as_bytes(), info].concat()
}

/// A peer that sends `then` after the first words, and keeps the connection. Returns its address.
async fn peer(info_hash: [u8; 20], then: Vec<u8>) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut conn, _)) = listener.accept().await {
            let all = [hello(info_hash), then.clone()].concat();
            tokio::spawn(async move {
                let _ = conn.write_all(&all).await;
                let mut rest = [0u8; 4096];
                while matches!(conn.read(&mut rest).await, Ok(n) if n > 0) {}
            });
        }
    });
    addr
}

/// Somebody sends a part of the torrent's file list before anybody could ask for it: the others
/// are still asked.
#[tokio::test]
async fn a_peer_cannot_stop_a_torrent_from_opening() {
    let info = info(&[("", 1000)], 16384, &[7u8; 20]);
    let hash = sha1(&info);
    let part = metadata_part(&info);
    let bad = peer(hash, extended(MY_EXTENDED_UT_METADATA, &part)).await;
    let about = format!("d1:md11:ut_metadatai3ee13:metadata_sizei{}ee", info.len());
    // (The good one takes its time.)
    let good = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let good_addr = good.local_addr().unwrap();
    tokio::spawn(async move {
        let (mut conn, _) = good.accept().await.unwrap();
        tokio::time::sleep(Duration::from_millis(500)).await;
        conn.write_all(&hello(hash)).await.unwrap();
        conn.write_all(&extended(0, about.as_bytes())).await.unwrap();
        tokio::time::sleep(Duration::from_millis(200)).await;
        conn.write_all(&extended(MY_EXTENDED_UT_METADATA, &part))
            .await
            .unwrap();
        let mut rest = [0u8; 4096];
        while matches!(conn.read(&mut rest).await, Ok(n) if n > 0) {}
    });

    let dir = tempfile::tempdir().unwrap();
    let session = session(dir.path()).await;
    let options = AddTorrentOptions {
        list_only: true,
        initial_peers: Some(vec![bad, good_addr]),
        disable_trackers: true,
        ..Default::default()
    };
    let magnet = format!("magnet:?xt=urn:btih:{}", Id20::new(hash).as_string());
    let add = tokio::spawn(async move {
        session
            .add_torrent(AddTorrent::from_url(magnet), Some(options))
            .await
            .map(|_| ())
    });
    tokio::time::timeout(Duration::from_secs(10), add)
        .await
        .expect("an answer")
        .expect("no panic")
        .expect("the torrent of the good one");
}

/// More peers that say hello and nothing more than are asked at a time: they lose their places.
#[tokio::test]
async fn silent_peers_do_not_keep_a_torrent_from_opening() {
    let info = info(&[("", 1000)], 16384, &[7u8; 20]);
    let hash = sha1(&info);
    let about = format!("d1:md11:ut_metadatai3ee13:metadata_sizei{}ee", info.len());
    let good = peer(
        hash,
        [
            extended(0, about.as_bytes()),
            extended(MY_EXTENDED_UT_METADATA, &metadata_part(&info)),
        ]
        .concat(),
    )
    .await;
    let mut peers = Vec::new();
    for _ in 0..130 {
        peers.push(peer(hash, vec![]).await);
    }
    peers.push(good);

    let dir = tempfile::tempdir().unwrap();
    let session = session(dir.path()).await;
    let options = AddTorrentOptions {
        list_only: true,
        initial_peers: Some(peers),
        disable_trackers: true,
        ..Default::default()
    };
    let magnet = format!("magnet:?xt=urn:btih:{}", Id20::new(hash).as_string());
    tokio::time::timeout(
        Duration::from_secs(30),
        session.add_torrent(AddTorrent::from_url(magnet), Some(options)),
    )
    .await
    .expect("an answer")
    .expect("the torrent of the good one");
}

/// A torrent that is complete in `dir`, with one peer: what it sends is `then`. Returns the peer's
/// end of the connection.
async fn seeding_to(dir: &std::path::Path, then: Vec<u8>, limit: Option<u32>) -> (Arc<Session>, Arc<crate::ManagedTorrent>, TcpStream) {
    let data = vec![5u8; 16384];
    std::fs::write(dir.join("Pack"), &data).unwrap();
    let info = info(&[("", 16384)], 16384, &sha1(&data));
    let hash = sha1(&info);
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let options = AddTorrentOptions {
        overwrite: true,
        output_folder: Some(dir.to_str().unwrap().to_owned()),
        initial_peers: Some(vec![listener.local_addr().unwrap()]),
        disable_trackers: true,
        ..Default::default()
    };
    let session = session(dir).await;
    session.ratelimits.set_upload_bps(limit.and_then(NonZeroU32::new));
    let torrent = [b"d4:info".as_slice(), &info, b"e"].concat();
    let handle = session
        .add_torrent(AddTorrent::from_bytes(torrent), Some(options))
        .await
        .unwrap()
        .into_handle()
        .unwrap();
    let (mut conn, _) = listener.accept().await.unwrap();
    conn.write_all(&[hello(hash), then].concat()).await.unwrap();
    (session, handle, conn)
}

/// Reads until nothing comes for a second; returns how many messages were `wanted`.
async fn count(conn: &mut TcpStream, wanted: impl Fn(&[u8]) -> bool) -> usize {
    let mut found = 0;
    let mut hello = [0u8; 68];
    conn.read_exact(&mut hello).await.unwrap();
    loop {
        let message = async {
            let mut len = [0u8; 4];
            conn.read_exact(&mut len).await.ok()?;
            let mut body = vec![0u8; u32::from_be_bytes(len) as usize];
            conn.read_exact(&mut body).await.ok()?;
            Some(body)
        };
        match tokio::time::timeout(Duration::from_secs(1), message).await {
            Ok(Some(m)) => found += wanted(&m) as usize,
            _ => return found,
        }
    }
}

/// One peer names a hundred thousand others: that costs memory, and the time to try them.
#[tokio::test]
async fn one_peer_cannot_fill_the_list_of_people() {
    let mut then = extended(0, b"d1:md6:ut_pexi1eee");
    for message in 0..100u32 {
        let mut body = b"d5:added6000:".to_vec();
        for i in 0..1000 {
            // (Port 0: nobody is really called.)
            body.extend((0x0100_0000 + message * 1000 + i).to_be_bytes());
            body.extend([0, 0]);
        }
        body.push(b'e');
        then.extend(extended(MY_EXTENDED_UT_PEX, &body));
    }
    let dir = tempfile::tempdir().unwrap();
    let (_session, handle, mut conn) = seeding_to(dir.path(), then, None).await;
    count(&mut conn, |_| false).await;
    let seen = handle.stats().live.unwrap().snapshot.peer_stats.seen;
    assert!((100..=1001).contains(&seen), "{seen} people");
}

/// Says hello again and again: only once somebody is told about others regularly.
#[tokio::test]
async fn hello_a_thousand_times_starts_one_task() {
    let then = extended(0, b"d1:md6:ut_pexi1eee").repeat(1000);
    let dir = tempfile::tempdir().unwrap();
    let (_session, _handle, mut conn) = seeding_to(dir.path(), then, None).await;
    count(&mut conn, |_| false).await;
    let tasks = tokio::runtime::Handle::current().metrics().num_alive_tasks();
    assert!(tasks < 100, "{tasks} tasks");
}

/// The list of files is sent to a peer twice at most: it does not count for the upload limit.
#[tokio::test]
async fn the_file_list_is_not_sent_without_end() {
    let mut then = extended(0, b"d1:md11:ut_metadatai9eee");
    then.extend(extended(MY_EXTENDED_UT_METADATA, b"d8:msg_typei0e5:piecei0ee").repeat(1000));
    let dir = tempfile::tempdir().unwrap();
    let (_session, _handle, mut conn) = seeding_to(dir.path(), then, None).await;
    let sent = count(&mut conn, |m| m.starts_with(&[20, 9])).await;
    assert_eq!(sent, 2);
}

/// Requests that wait for the upload limit are kept in memory: not any number of them.
#[tokio::test]
async fn requests_do_not_pile_up() {
    let request = [&[0, 0, 0, 13, 6][..], &[0; 8], &16384u32.to_be_bytes()].concat();
    let dir = tempfile::tempdir().unwrap();
    // One block a second ...
    let (session, _handle, mut conn) = seeding_to(dir.path(), request.repeat(3000), Some(16384)).await;
    tokio::time::sleep(Duration::from_millis(1500)).await;
    // ... and then as fast as it goes: what was kept comes.
    session.ratelimits.set_upload_bps(None);
    let sent = count(&mut conn, |m| m[0] == 7).await;
    assert!((500..=520).contains(&sent), "{sent} blocks");
}

/// Trackers and other peers name addresses in the user's own network: nobody knocks there.
#[tokio::test]
async fn nobody_in_the_own_network_is_called() {
    let info = info(&[("", 1000)], 16384, &[7u8; 20]);
    let dir = tempfile::tempdir().unwrap();
    let options = SessionOptions {
        dht: None,
        disable_local_service_discovery: true,
        no_local_peers: true,
        ..Default::default()
    };
    let session = Session::new_with_opts(dir.path().to_owned(), options)
        .await
        .unwrap();
    let home = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = home.local_addr().unwrap();
    let options = || AddTorrentOptions {
        output_folder: Some(dir.path().to_str().unwrap().to_owned()),
        initial_peers: Some(vec![addr]),
        disable_trackers: true,
        ..Default::default()
    };

    let magnet = format!("magnet:?xt=urn:btih:{}", Id20::new(sha1(&info)).as_string());
    let open = session.add_torrent(AddTorrent::from_url(magnet), Some(options()));
    tokio::select! {
        _ = tokio::time::timeout(Duration::from_secs(1), open) => {}
        _ = home.accept() => panic!("called for the file list"),
    }

    let torrent = [b"d4:info".as_slice(), &info, b"e"].concat();
    let handle = session
        .add_torrent(AddTorrent::from_bytes(torrent), Some(options()))
        .await
        .unwrap()
        .into_handle()
        .unwrap();
    handle.wait_until_initialized().await.unwrap();
    // (As when another peer names it.)
    handle.live().unwrap().add_peer_if_not_seen(addr).unwrap();
    tokio::select! {
        _ = tokio::time::sleep(Duration::from_secs(1)) => {}
        _ = home.accept() => panic!("called for data"),
    }
}
