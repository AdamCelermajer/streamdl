//! The base HTTP client builder every client in the app starts from, so the TLS setup is in one
//! place:
//! - Windows: SChannel (native-tls) with the Windows certificate store.
//! - Android/Linux: rustls with the `ring` crypto provider and the bundled Mozilla root
//!   certificates (webpki-roots). No JNI, no platform verifier, no init call needed.
//!
//! HTTP/1.1 only on every platform (reqwest's `http2` feature is off in this workspace).

/// A `reqwest::ClientBuilder` with the platform's TLS setup. No `Referer` after a redirect: the
/// address before it can have a key in it (configured addons), and is nobody else's business.
#[cfg(windows)]
pub fn client_builder() -> reqwest::ClientBuilder {
    reqwest::Client::builder().referer(false)
}

/// A `reqwest::ClientBuilder` with the platform's TLS setup. No `Referer` after a redirect: the
/// address before it can have a key in it (configured addons), and is nobody else's business.
#[cfg(not(windows))]
#[allow(deprecated)] // ring has no post-quantum key exchange; fine for this app
pub fn client_builder() -> reqwest::ClientBuilder {
    use std::sync::Arc;
    let roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    let config = rustls::ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .expect("ring supports the default TLS versions")
        .with_root_certificates(roots)
        .with_no_client_auth();
    reqwest::Client::builder().referer(false).tls_backend_preconfigured(config)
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
