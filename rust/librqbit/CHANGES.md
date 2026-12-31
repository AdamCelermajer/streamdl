# What StreamDL changed in librqbit

This folder is librqbit 9.1.0 (https://github.com/ikatson/rqbit, Copyright Igor Katson and the rqbit
contributors, Apache-2.0: `LICENSE`), changed for one use: playing a video on a phone while it downloads.
Changed files say so in their text ("StreamDL"). The app uses it through `rust/bridge/src/torrents`.

Upstream asks every peer for whole pieces and keeps 128 requests (2 MB) waiting at each one. That is good for
downloading, but on a phone's line the piece the player waits for is behind many seconds of other data: a jump in
the video took 9 to over 90 seconds.

## Changed

- **Who is asked for what** (`src/piece_tracker.rs`, rewritten). A piece is shared out block by block (16 KB) to
  many peers, so the piece the player waits for comes from everybody at once. A block that is late is asked of a
  second peer, and the first answer counts: where the player reads next, 0.3 s after it was asked of somebody who has
  not sent anything yet. A piece with a wrong checksum is fetched again from one peer alone, to
  find out who sends bad data. Only selected pieces are queued.
- **How much is asked** (`src/torrent_state/live/pace.rs`, new; the requester in `live/mod.rs`). The requests at a
  peer follow its measured speed and answer time. Peers that stop sending lose their requests to others. For 2 s after a
  jump less waits at each one, so that whoever helps out with a late block sends it soon.
- **Jumps** (`streaming.rs`, `live/mod.rs`). A jump in a stream takes back the requests outside its new window; what
  has arrived of the pieces is kept.
- **Look-ahead** (`streaming.rs`). 4% of the file, 48 to 160 MB, filled up again when half of it is used (upstream:
  always 32 MB). The end of the file is asked for early: there Matroska and MP4 files often have their index.
- `ManagedTorrent::stream_from(file, position)`: a stream that is opened where it will be read. Peers are kept for
  30 s when the last stream ends, for the next one. An open stream no longer holds one of the few permits for work
  with files (eight open streams stopped all downloads).
- `ManagedTorrent::bytes_ahead(file, position)`: how much is there from a place in the file on, for the seek bar.
- `ManagedTorrent::arrived_ahead(file, position, len)`: how much of what playing needs first has arrived, counted in
  blocks, for the bar while a video starts. The download speed is measured over 2 s, not half a second.
- `ManagedTorrent::forget_files`: the data of a file was moved away; the torrent goes on without it.
- `ManagedTorrent::forget_pieces`: the data of a few pieces is deleted while the torrent is open, for a video that is
  larger than the free space. Not of those that a stream needs soon. A peer that asks for a piece that is gone gets no
  answer (upstream ends the connection). `ManagedTorrent::limit_look_ahead` fetches less ahead for it.
- **Places** (`live/places.rs`, new). Upstream gives an address one of the places for connections before it calls it, and
  most addresses never answer: with 60 places, 50 were held by nobody while a video started. Now a place is taken by who
  has answered, and up to 150 addresses are called at a time. When all places are taken and the peers do not send
  enough, the slowest tenth makes room for others every 10 s, until that brings nothing more.
- **Writing** (`live/disk.rs`, new). Blocks wait in memory until their piece is complete (or there are 2 MB of them),
  and one thread writes them together and compares the checksum. Upstream writes each block of 16 KB from the thread
  that has received it. Requests go out several in a packet (`peer_connection.rs`). For 1 GB from 60 people: 3.5 s of
  processor time instead of 5.9, and 7 threads instead of up to 90.
- **People are not lost while a torrent opens** (`live/mod.rs`, `streaming.rs`). A torrent with nothing selected counts
  as finished, and peers with everything are sent away. When a stream was opened in that moment, they were never
  called back: with a single seeder the video did not start (5 of 1,400 starts on a busy machine). Now nobody is
  sent away in the first 30 s, who was is called back when needed, an old connection no longer changes the state of
  the new one, and an idle peer notices a new stream at once, not after up to 5 s.
- `SessionOptions::http_client`: the app's own HTTP client for trackers. This crate is built without TLS.
- `SessionOptions::bitv_factory`: where the list of the pieces that are there is kept.
- Resuming (`initializing.rs`) compares the checksums of the pieces it samples (upstream only finds read errors).
- A connection where nobody has anything to say is not closed after 10 s (`peer_connection.rs`).
- **Sizes are checked** (`metainfo_check.rs`, new; `session.rs`). A torrent whose sizes do not fit together, or are more
  than a phone can handle, is refused before memory is reserved for it.
- **Reading the file list from peers** (`peer_info_reader/mod.rs`). Metadata that was not asked for ended the task that
  opens the torrent (a panic); now only that peer is left. A peer that sends nothing of it for 10 s loses its place.
- **Limits for one peer** (`Allowance` in `live/mod.rs`). Requests that wait for the upload limit (512), addresses it
  names (1,000), the file list it gets (twice: the upload limit does not count it), and one task that tells it about
  others, not one for every hello. A torrent knows 20,000 people at most.
- **Addresses wait** while a torrent opens (`dht_utils.rs`): 512 are asked or in line, the rest is taken when there is
  room. Upstream takes all that trackers and the DHT send, at once.
- `SessionOptions::no_local_peers`: nobody in the user's own network is called, whoever names the address (`is_local`
  in `ip_ranges.rs`). Trackers and other peers can name any address and port.
- A file that shares its piece with an empty one is counted as complete (`on_piece_completed` in `live/mod.rs`).
- A block that begins where a file begins no longer opens the file before it (`file_ops.rs`).
- Trackers (`rust/librqbit-trackers`, a copy of `librqbit-tracker-comms`): a web tracker's answer is read up to 1 MB. What
  is asked by UDP is sent again after 1 s and 3 s. Upstream sends one packet, and asked again after 70 s when it got lost.
  A tracker that stays silent is asked less and less, a web tracker never more often than every 5 s.
- **The directory** (`rust/librqbit-dht`, a copy of `librqbit-dht`): only the 16 nodes nearest to a torrent are asked for its
  people, and the next ones after half a second until 100 people are named. Upstream asks nodes that have answered
  before those that are nearer: 700 to 800 for a film, and often not the ones that know the people. It also checks its whole
  saved table first; now after 5 s. The first address comes after 0.2 to 0.4 s instead of 1.1 to 1.3. The table is saved after 15 s
  already, the one for IPv6 is read again, and an error of the socket no longer ends the search until the next start.
- **Large file lists** (`dht_utils.rs`): at most 1 MB of them is on its way at once, and 300 KB more every 100 ms. When 60 people sent
  one of 300 KB at once, it took 7 s on a line of 20 Mbit/s, now 1 s (`examples/list.rs`).
- An address that never answered is called again after 5 minutes, not after 10 s, when many others are known. With everything
  there, one is called at a time. Of the addresses another peer names, those it is connected to come first.
- **Encrypted connections** (`mse.rs`, new; `greet` in `peer_connection.rs`, `Ways` in `stream_connect.rs`): Message Stream
  Encryption, also called Protocol Encryption, for the connections the app makes. Some people accept nothing else, and some
  networks cut the connections in which they recognize the usual first words. It hides what is said from such a network, no
  more.
  - The plain call comes first. Who hangs up before the handshake is complete is called again at once, encrypted, one time for
    each address. Of 156 real people who had ended the connection politely 44 took that call; of 794 who had cut it only 6:
    those are called when nobody else waits for a call. A call that nobody answers is not repeated.
  - The second call is a part of the first: it counts for the same address, and takes a place only after the handshake. Of all
    the time that calls take it is 3 %.
  - How an address has to be called is remembered while the session runs, so the list of files and the data need one plain call
    together. After 10 encrypted handshakes without a plain one the encrypted call comes first, until a plain one works again:
    then the network cuts plain connections. When 20 plain calls in a row failed, those that were never answered are made again
    encrypted, too: in a network that lets them wait for ever the video starts after 12 s (before: never).
  - RC4 and "plain after the handshake" are offered, and the other side chooses: about one in six takes the second. Decrypting
    is done where the data was read to and takes 1.2 s of processor time for 1 GB (all the rest: 2.4 s). A plain connection
    does nothing more than before.
  - What a stranger sends is limited: 512 bytes of padding at each place, 520 bytes in which the start of the encrypted part
    has to be, the time limit of the plain handshake, and the buffer that the connection has anyway.
  - With real people (three free films, 45 starts with each engine in turns) 4 to 6 % more of them are connected, and 4 % of the
    data comes over encrypted connections. The start (2.1 s), jumps (0.6 s) and the speed are the same as without. It is worth
    it where nobody accepts anything else: there nothing came before. The app's library grows by 24 KB.

## Left out

The web API and its page, the command line's parts, PostgreSQL, UPnP, watched folders, the storage
examples, and the test data they need. Also what the app never turned on: uTP, SOCKS for peers, finding people in the
own network, lists of blocked addresses, sessions kept in a file, and file names chosen by a pattern. That made the
app's library 2.4 MB smaller (15%). `rust/librqbit-sha1` takes the place of `librqbit-sha1-wrapper`: hashing in
Rust instead of OpenSSL or aws-lc.

## Tests and measurements

`cargo test -p librqbit --lib` (`ulimit -n 8192` first: some tests open many connections).

`examples/swarm.rs` plays a made-up video from made-up seeders, the same every time. The time until the video can
start, and for a jump, in seconds:

| | start before | now | jumps before | now |
|---|---|---|---|---|
| phone: 25 Mbit/s, 60 seeders | 19.5 | 2.5 | 9-11 | 1.8-2.1 |
| the same with 8 MB pieces | 35.5 | 5.5 | 18-28 | 3.1 |
| home: 200 Mbit/s, 40 seeders of all kinds | 9.0 | 0.5 | 6-9 | 0.5-0.8 |
| 6 seeders with 12 Mbit/s together | 35.8 | 5.8 | 19-34 | 5.7 |
| 10 good seeders, 30 bad ones | 16.2 | 4.2 | 12-38 | 1.3-1.6 |

With 40 seeders among 600 addresses that mostly never answer it starts after 3.6 s (8.6 s when an address takes a place
before it answers), with 3 fast seeders among 50 after 0.8 s (12.5 s). Of 200 seeders whose first 100 are slow, the
fast ones take over within a minute.

Without encrypted connections these never start: 10 seeders who accept nothing else (now after 2.1 s), and 40 seeders in a
network that cuts plain connections (1.5 s) or lets them wait for ever (11.7 s).

Real torrents on a line held at 25 Mbit/s: Debian starts after 4.3 s and jumps in 3.5 to 4.3 s, Tears of Steel after
5.8 s and in 3.7 to 5.6 s (upstream there: 20 s, and 81 to over 90 s). When none of 140 addresses sends anything
(`swarm nobody`), one minute takes 0.24 s of processor time.
