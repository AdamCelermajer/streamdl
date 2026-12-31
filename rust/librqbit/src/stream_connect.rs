use std::{
    collections::HashSet,
    net::SocketAddr,
    sync::atomic::{AtomicU32, Ordering},
};

use librqbit_dualstack_sockets::{BindDevice, ConnectOpts};
use parking_lot::Mutex;
use serde::Serialize;
use tokio::net::TcpStream;
use tracing::debug;

use crate::{Error, PeerConnectionOptions, Result, error::HungUp};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
pub enum ConnectionKind {
    #[serde(rename = "tcp")]
    Tcp,
    /// StreamDL: over TCP too, encrypted (`mse.rs`).
    #[serde(rename = "encrypted")]
    Encrypted,
}

impl ConnectionKind {
    pub fn other(self) -> Self {
        match self {
            ConnectionKind::Tcp => ConnectionKind::Encrypted,
            ConnectionKind::Encrypted => ConnectionKind::Tcp,
        }
    }
}

impl std::fmt::Display for ConnectionKind {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ConnectionKind::Tcp => f.write_str("tcp"),
            ConnectionKind::Encrypted => f.write_str("encrypted"),
        }
    }
}

#[derive(Default)]
pub struct ConnectionOptions {
    pub peer_opts: Option<PeerConnectionOptions>,
}

#[derive(Default, Debug, Clone)]
pub(crate) struct StreamConnectorArgs {
    pub bind_device: Option<BindDevice>,
    pub ipv4_only: bool,
}

gen_stats!(SingleStatAtomic SingleStatSnapshot, [
    attempts u64,
    successes u64,
    errors u64
], []);
gen_stats!(ConnectStatsAtomic ConnectStatsSnapshot, [], [
    v4 SingleStatAtomic SingleStatSnapshot,
    v6 SingleStatAtomic SingleStatSnapshot
]);

/// StreamDL: after so many encrypted handshakes without a plain one the network seems to cut plain connections,
/// and the encrypted call comes first.
const ENCRYPTED_FIRST: u32 = 10;
/// It may do so when so many plain calls in a row were taken and brought no handshake. (With real people there were
/// up to 104 in a row: that alone means little.)
const MANY_FAILED: u32 = 20;
/// Addresses that are remembered.
const MAX_REMEMBERED: usize = 2000;

/// StreamDL: how people have to be called.
#[derive(Debug, Default)]
pub(crate) struct Ways {
    /// With whom an encrypted connection worked, and a plain one did not (or was not tried).
    encrypted: Mutex<HashSet<SocketAddr>>,
    /// Since the last plain handshake: encrypted ones, and plain calls that brought none.
    worked: AtomicU32,
    failed: AtomicU32,
}

impl Ways {
    /// How an address is called first.
    pub fn first(&self, addr: SocketAddr) -> ConnectionKind {
        if self.worked.load(Ordering::Relaxed) >= ENCRYPTED_FIRST || self.encrypted.lock().contains(&addr) {
            ConnectionKind::Encrypted
        } else {
            ConnectionKind::Tcp
        }
    }

    /// Whether the other way can be tried after this one, and if there is a good chance. Of 156 real people who had
    /// ended the connection politely 44 took an encrypted call, of 794 who had cut it 6. (Those are full, mostly.)
    pub fn other_way(&self, kind: ConnectionKind, error: &Error) -> Option<bool> {
        let many_failed = self.failed.load(Ordering::Relaxed) >= MANY_FAILED;
        match error.hung_up() {
            Some(HungUp::Politely) => Some(true),
            Some(HungUp::Reset) => Some(many_failed),
            // Never answered: there are networks that let such a connection wait for ever.
            None => (kind == ConnectionKind::Tcp && many_failed && matches!(error, Error::Timeout("reading"))).then_some(true),
        }
    }

    /// It has taken the call: did it also say its handshake?
    pub fn called(&self, addr: SocketAddr, kind: ConnectionKind, answered: bool) {
        match (kind, answered) {
            (ConnectionKind::Tcp, true) => {
                self.worked.store(0, Ordering::Relaxed);
                self.failed.store(0, Ordering::Relaxed);
                self.encrypted.lock().remove(&addr);
            }
            (ConnectionKind::Tcp, false) => {
                self.failed.fetch_add(1, Ordering::Relaxed);
            }
            (ConnectionKind::Encrypted, true) => {
                self.worked.fetch_add(1, Ordering::Relaxed);
                let mut known = self.encrypted.lock();
                if known.len() < MAX_REMEMBERED {
                    known.insert(addr);
                }
            }
            (ConnectionKind::Encrypted, false) => {}
        }
    }
}

#[derive(Debug)]
pub(crate) struct StreamConnector {
    bind_device: Option<BindDevice>,
    stats: ConnectStatsAtomic,
    ipv4_only: bool,
    pub ways: Ways,
}

impl StreamConnector {
    pub fn new(config: StreamConnectorArgs) -> Self {
        Self {
            bind_device: config.bind_device,
            stats: Default::default(),
            ipv4_only: config.ipv4_only,
            ways: Default::default(),
        }
    }

    pub fn stats(&self) -> &ConnectStatsAtomic {
        &self.stats
    }

    pub async fn connect(&self, addr: SocketAddr) -> Result<TcpStream> {
        if addr.port() == 0 {
            return Err(Error::Anyhow(anyhow::anyhow!(
                "invalid peer address (port 0): {}",
                addr
            )));
        }

        if self.ipv4_only && addr.is_ipv6() {
            return Err(Error::Anyhow(anyhow::anyhow!(
                "ipv6 disabled, skipping connection to {}",
                addr
            )));
        }

        let stat = if addr.is_ipv6() { &self.stats.v6 } else { &self.stats.v4 };
        stat.attempts(1);
        let stream = librqbit_dualstack_sockets::tcp_connect(
            addr,
            ConnectOpts {
                // Setting source port doesn't work with cloudflare warp on linux
                source_port: None,
                bind_device: self.bind_device.as_ref(),
            },
        )
        .await
        .inspect(|_| stat.successes(1))
        .inspect_err(|_| stat.errors(1))
        .map_err(Error::TcpConnect)?;
        debug!(?addr, "connected over TCP");
        Ok(stream)
    }
}
