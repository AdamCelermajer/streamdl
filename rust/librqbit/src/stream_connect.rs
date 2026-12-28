use std::net::SocketAddr;

use librqbit_dualstack_sockets::{BindDevice, ConnectOpts};
use serde::Serialize;
use tracing::debug;

use crate::{
    Error, PeerConnectionOptions, Result,
    type_aliases::{BoxAsyncReadVectored, BoxAsyncWrite},
};

#[derive(Debug, Clone, Copy, Serialize)]
pub enum ConnectionKind {
    #[serde(rename = "tcp")]
    Tcp,
}

impl std::fmt::Display for ConnectionKind {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ConnectionKind::Tcp => f.write_str("tcp"),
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

#[derive(Debug)]
pub(crate) struct StreamConnector {
    bind_device: Option<BindDevice>,
    stats: ConnectStatsAtomic,
    ipv4_only: bool,
}

impl StreamConnector {
    pub fn new(config: StreamConnectorArgs) -> Self {
        Self {
            bind_device: config.bind_device,
            stats: Default::default(),
            ipv4_only: config.ipv4_only,
        }
    }

    pub fn stats(&self) -> &ConnectStatsAtomic {
        &self.stats
    }

    pub async fn connect(
        &self,
        addr: SocketAddr,
    ) -> Result<(ConnectionKind, BoxAsyncReadVectored, BoxAsyncWrite)> {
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
        let (r, w) = stream.into_split();
        Ok((ConnectionKind::Tcp, Box::new(r), Box::new(w)))
    }
}
