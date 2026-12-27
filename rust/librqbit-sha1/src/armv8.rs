//! SHA-1 for 32-bit Android: with the instructions of an ARMv8 processor (armv8.c), which the sha1
//! crate uses in 64-bit programs only. Many TVs run 32-bit programs on such a processor.

use std::sync::OnceLock;

type Compress = fn(&mut [u32; 5], &[[u8; 64]]);

const START: [u32; 5] = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476, 0xc3d2e1f0];

/// The fastest way that works here.
fn compress() -> Compress {
    static ONE: OnceLock<Compress> = OnceLock::new();
    *ONE.get_or_init(|| with_instructions().filter(|c| works(*c)).unwrap_or(sha1::block_api::compress))
}

/// The sum of "abc" comes out right, and two blocks at once as one after the other.
fn works(compress: Compress) -> bool {
    let mut block = [0; 64];
    block[..4].copy_from_slice(b"abc\x80");
    block[63] = 24;
    let mut one = START;
    compress(&mut one, &[block]);
    let (mut two, mut known) = (START, one);
    compress(&mut two, &[block, block]);
    sha1::block_api::compress(&mut known, &[block]);
    one == [0xa9993e36, 0x4706816a, 0xba3e2571, 0x7850c26c, 0x9cd0d89d] && two == known
}

#[cfg(all(target_arch = "arm", target_os = "android"))]
fn with_instructions() -> Option<Compress> {
    extern "C" {
        fn streamdl_sha1_armv8(state: *mut u32, block: *const u8, blocks: usize);
        fn getauxval(kind: usize) -> usize;
    }
    const AT_HWCAP2: usize = 26;
    const HWCAP2_SHA1: usize = 1 << 2;
    // SAFETY: the system says that the processor has them; both pointers are good for what is named.
    (unsafe { getauxval(AT_HWCAP2) } & HWCAP2_SHA1 != 0)
        .then_some(|state, blocks| unsafe { streamdl_sha1_armv8(state.as_mut_ptr(), blocks.as_ptr().cast(), blocks.len()) })
}

#[cfg(not(all(target_arch = "arm", target_os = "android")))]
fn with_instructions() -> Option<Compress> {
    None
}

pub struct Sha1 {
    state: [u32; 5],
    len: u64,
    /// The bytes after the last whole block.
    rest: [u8; 64],
}

impl crate::ISha1 for Sha1 {
    fn new() -> Self {
        Sha1 { state: START, len: 0, rest: [0; 64] }
    }

    fn update(&mut self, mut buf: &[u8]) {
        let have = (self.len % 64) as usize;
        self.len += buf.len() as u64;
        if have > 0 {
            let (now, later) = buf.split_at(buf.len().min(64 - have));
            self.rest[have..have + now.len()].copy_from_slice(now);
            if have + now.len() < 64 {
                return;
            }
            compress()(&mut self.state, &[self.rest]);
            buf = later;
        }
        let (blocks, rest) = buf.as_chunks();
        compress()(&mut self.state, blocks);
        self.rest[..rest.len()].copy_from_slice(rest);
    }

    fn finish(mut self) -> [u8; 20] {
        let bits = self.len * 8;
        let zeros = (119 - self.len % 64) % 64;
        self.update(&[0x80]);
        self.update(&[0; 64][..zeros as usize]);
        self.update(&bits.to_be_bytes());
        let mut sum = [0; 20];
        for (four, word) in sum.chunks_exact_mut(4).zip(self.state) {
            four.copy_from_slice(&word.to_be_bytes());
        }
        sum
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ISha1;

    #[test]
    fn the_same_as_the_sha1_crate() {
        assert!(works(sha1::block_api::compress));
        assert!(!works(|_, _| ()));
        let bytes: Vec<u8> = (0..1000u32).map(|i| (i * 7 + i / 256) as u8).collect();
        for len in 0..300 {
            for piece in [1, 3, 55, 64, 65, 200, 1000] {
                let mut h = Sha1::new();
                bytes[..len].chunks(piece).for_each(|p| h.update(p));
                assert_eq!(h.finish(), <[u8; 20]>::from(<sha1::Sha1 as sha1::Digest>::digest(&bytes[..len])), "{len} by {piece}");
            }
        }
    }
}
