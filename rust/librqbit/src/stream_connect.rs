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

use crate::{Error, PeerConnectionOptions, Result};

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

/// StreamDL: so many plain calls in a row, to people who take calls, without a handshake: the network seems to
/// cut plain connections.
const ALL_CUT: u32 = 20;
/// Addresses that are remembered.
const MAX_REMEMBERED: usize = 2000;

/// StreamDL: how people have to be called.
#[derive(Debug, Default)]
pub(crate) struct Ways {
    /// With whom an encrypted connection worked, and a plain one did not (or was not tried).
    encrypted: Mutex<HashSet<SocketAddr>>,
    /// Plain calls in a row that brought no handshake.
    cut: AtomicU32,
}

impl Ways {
    /// How an address is called first.
    pub fn first(&self, addr: SocketAddr) -> ConnectionKind {
        if self.cut.load(Ordering::Relaxed) >= ALL_CUT || self.encrypted.lock().contains(&addr) {
            ConnectionKind::Encrypted
        } else {
            ConnectionKind::Tcp
        }
    }

    /// It has taken the call: did it also say its handshake?
    pub fn called(&self, addr: SocketAddr, kind: ConnectionKind, answered: bool) {
        match (kind, answered) {
            (ConnectionKind::Tcp, true) => {
                self.cut.store(0, Ordering::Relaxed);
                self.encrypted.lock().remove(&addr);
            }
            (ConnectionKind::Tcp, false) => {
                self.cut.fetch_add(1, Ordering::Relaxed);
            }
            (ConnectionKind::Encrypted, true) => {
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
