//! The base HTTP client builder every client in the app starts from, so the TLS setup is in one
//! place:
//! - Windows: SChannel (native-tls) with the Windows certificate store.
//! - Android/Linux: rustls with the `ring` crypto provider and the bundled Mozilla root
//!   certificates (webpki-roots). No JNI, no platform verifier, no init call needed.
//!
//! HTTP/1.1, unless the server is offered HTTP/2 with `client_builder_h2`.

/// A `reqwest::ClientBuilder` with the platform's TLS setup. No `Referer` after a redirect: the
/// address before it can have a key in it (configured addons), and is nobody else's business.
#[cfg(windows)]
pub fn client_builder() -> reqwest::ClientBuilder {
    client_builder_h2().http1_only()
}

/// For many small answers of one server at once: offers HTTP/2 (reqwest's `http2` feature), in which they share one
/// connection.
#[cfg(windows)]
pub fn client_builder_h2() -> reqwest::ClientBuilder {
    reqwest::Client::builder().referer(false)
}

/// A `reqwest::ClientBuilder` with the platform's TLS setup. No `Referer` after a redirect: the
/// address before it can have a key in it (configured addons), and is nobody else's business.
#[cfg(not(windows))]
pub fn client_builder() -> reqwest::ClientBuilder {
    reqwest::Client::builder().referer(false).tls_backend_preconfigured(tls())
}

/// For many small answers of one server at once: offers HTTP/2, in which they share one
/// connection. (Needs reqwest's `http2` feature; without it nothing else than HTTP/1.1 is spoken.)
#[cfg(not(windows))]
pub fn client_builder_h2() -> reqwest::ClientBuilder {
    let mut tls = tls();
    tls.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    reqwest::Client::builder().referer(false).tls_backend_preconfigured(tls)
}

#[cfg(not(windows))]
fn tls() -> rustls::ClientConfig {
    static CONFIG: std::sync::OnceLock<rustls::ClientConfig> = std::sync::OnceLock::new();
    CONFIG.get_or_init(new_tls).clone()
}

#[cfg(not(windows))]
#[allow(deprecated)] // ring has no post-quantum key exchange; fine for this app
fn new_tls() -> rustls::ClientConfig {
    use std::sync::Arc;
    let roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    let mut provider = rustls::crypto::ring::default_provider();
    if cfg!(target_arch = "arm") {
        // ring uses no instructions for AES there, and ChaCha20 takes about half the work.
        provider.cipher_suites.sort_by_key(|s| !format!("{:?}", s.suite()).contains("CHACHA20"));
    }
    rustls::ClientConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()
        .expect("ring supports the default TLS versions")
        .with_root_certificates(roots)
        .with_no_client_auth()
}

/// Hides the value of every `token=` parameter in `s` (such a link may work only for this user).
pub fn redact(s: &str) -> String {
    let lower = s.to_ascii_lowercase();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    while let Some(p) = lower[pos..].find("token=") {
        let start = pos + p + "token=".len();
        out.push_str(&s[pos..start]);
        let end = s[start..]
            .find(|c: char| c == '&' || c == '#' || c.is_whitespace() || "\"'<>".contains(c))
            .map_or(s.len(), |e| start + e);
        if end > start {
            out.push_str("***");
        }
        pos = end;
    }
    out.push_str(&s[pos..]);
    out
}
