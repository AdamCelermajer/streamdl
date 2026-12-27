//! SHA-1 and SHA-256 for librqbit, with RustCrypto (see Cargo.toml). The interface is that of
//! librqbit-sha1-wrapper 9.1.0.

#[cfg(any(test, all(target_arch = "arm", target_os = "android")))]
mod armv8;
#[cfg(all(target_arch = "arm", target_os = "android"))]
pub use armv8::Sha1;

pub trait ISha1 {
    fn new() -> Self;
    fn update(&mut self, buf: &[u8]);
    fn finish(self) -> [u8; 20];
}

pub trait ISha256 {
    fn new() -> Self;
    fn update(&mut self, buf: &[u8]);
    fn finish(self) -> [u8; 32];

    fn finish_id32(self) -> [u8; 32]
    where
        Self: Sized,
    {
        self.finish()
    }
}

#[cfg(not(all(target_arch = "arm", target_os = "android")))]
pub struct Sha1(sha1::Sha1);

#[cfg(not(all(target_arch = "arm", target_os = "android")))]
impl ISha1 for Sha1 {
    fn new() -> Self {
        Sha1(sha1::Digest::new())
    }
    fn update(&mut self, buf: &[u8]) {
        sha1::Digest::update(&mut self.0, buf)
    }
    fn finish(self) -> [u8; 20] {
        sha1::Digest::finalize(self.0).into()
    }
}

pub struct Sha256(sha2::Sha256);

impl ISha256 for Sha256 {
    fn new() -> Self {
        Sha256(sha2::Digest::new())
    }
    fn update(&mut self, buf: &[u8]) {
        sha2::Digest::update(&mut self.0, buf)
    }
    fn finish(self) -> [u8; 32] {
        sha2::Digest::finalize(self.0).into()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_values() {
        let mut h = Sha1::new();
        h.update(b"ab");
        h.update(b"c");
        assert_eq!(h.finish()[..4], [0xa9, 0x99, 0x3e, 0x36]);
        let h = <Sha256 as ISha256>::new();
        assert_eq!(h.finish()[..4], [0xe3, 0xb0, 0xc4, 0x42]);
    }
}
