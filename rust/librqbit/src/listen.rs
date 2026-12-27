use std::net::{Ipv6Addr, SocketAddr};

use anyhow::Context;
use librqbit_dualstack_sockets::{BindDevice, BindOpts, TcpListener};
use tokio::io::AsyncWrite;
use tracing::info;

use crate::{stream_connect::ConnectionKind, vectored_traits::AsyncReadVectored};

pub(crate) struct ListenResult {
    pub tcp_socket: TcpListener,
    pub addr: SocketAddr,
    pub announce_port: Option<u16>,
    pub max_pending_incoming_handshake_checks: usize,
}

pub const DEFAULT_MAX_PENDING_INCOMING_HANDSHAKE_CHECKS: usize = 256;

#[derive(Debug, Clone)]
pub struct ListenerOptions {
    pub listen_addr: SocketAddr,
    pub announce_port: Option<u16>,
    pub ipv4_only: bool,
    pub max_pending_incoming_handshake_checks: usize,
}

impl Default for ListenerOptions {
    fn default() -> Self {
        Self {
            listen_addr: (Ipv6Addr::UNSPECIFIED, 0).into(),
            announce_port: None,
            ipv4_only: false,
            max_pending_incoming_handshake_checks: DEFAULT_MAX_PENDING_INCOMING_HANDSHAKE_CHECKS,
        }
    }
}

impl ListenerOptions {
    pub(crate) async fn start(
        self,
        bind_device: Option<&BindDevice>,
    ) -> anyhow::Result<ListenResult> {
        let mut listen_addr = self.listen_addr;
        if self.ipv4_only && listen_addr.is_ipv6() && listen_addr.ip().is_unspecified() {
            // Force to IPv4 unspecified if IPv6 unspecified was requested but we are v4 only
            listen_addr = SocketAddr::from(([0, 0, 0, 0], listen_addr.port()));
        }
        let tcp_socket = TcpListener::bind_tcp(
            listen_addr,
            BindOpts {
                request_dualstack: !self.ipv4_only,
                reuseport: false,
                device: bind_device,
            },
        )
        .context("error starting TCP listener")?;
        listen_addr = tcp_socket.bind_addr();
        info!("Listening on TCP {listen_addr:?} for incoming peer connections");

        let announce_port = if let Some(p) = self.announce_port {
            Some(p)
        } else if listen_addr.ip().is_loopback() {
            None
        } else {
            Some(listen_addr.port())
        };
        Ok(ListenResult {
            tcp_socket,
            announce_port,
            addr: listen_addr,
            max_pending_incoming_handshake_checks: self.max_pending_incoming_handshake_checks,
        })
    }
}

pub(crate) trait Accept {
    const KIND: ConnectionKind;

    async fn accept(
        &self,
    ) -> anyhow::Result<(
        SocketAddr,
        (
            impl AsyncReadVectored + Send + 'static,
            impl AsyncWrite + Unpin + Send + 'static,
        ),
    )>;
}

impl Accept for TcpListener {
    const KIND: ConnectionKind = ConnectionKind::Tcp;
    async fn accept(
        &self,
    ) -> anyhow::Result<(
        SocketAddr,
        (
            impl AsyncReadVectored + Send + 'static,
            impl AsyncWrite + Send + 'static,
        ),
    )> {
        let (stream, addr) = self.accept().await.context("error accepting TCP")?;
        let (read, write) = stream.into_split();
        Ok((addr, (read, write)))
    }
}
