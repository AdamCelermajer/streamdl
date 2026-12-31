//! Encrypted connections (Message Stream Encryption, also called Protocol Encryption). StreamDL: new
//! (CHANGES.md). Some people accept nothing else, and some networks cut the connections in which they
//! recognize the usual first words.
//!
//! It hides what is said from such a network, and no more: the key comes from the torrent's info hash and
//! a small key exchange, RC4 is weak, and nobody proves who they are. So nothing here has to take the same
//! time for every key. Only the calling side is here (the app takes no calls); the answering side, for the
//! tests, is in `tests/mse_answer.rs`.
//!
//! The caller A and the other side B say, in this order:
//! 1. A: its public key (96 bytes), and 0 to 512 bytes of anything
//! 2. B: the same
//! 3. A: hash("req1", S), hash("req2", info hash) ^ hash("req3", S), and encrypted: 8 zeros, what it can do
//!    (4 bytes), padding (its length: 2 bytes), its first words (their length: 2 bytes)
//! 4. B: encrypted: 8 zeros, what it has chosen (4 bytes), padding (its length: 2 bytes); then its words
//!
//! (S is the secret that both have computed.)

// (Cutting numbers in halves is what most of this does.)
#![allow(clippy::cast_possible_truncation)]

use std::{
    io::{ErrorKind, IoSliceMut, Result},
    ops::Range,
    pin::Pin,
    task::{Context, Poll, ready},
};

use sha1w::{ISha1, Sha1};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadBuf};

use crate::vectored_traits::AsyncReadVectored;

/// Bytes of a public key.
pub(crate) const KEY: usize = 96;
/// The most padding there can be, wherever there is some.
pub(crate) const MAX_PADDING: usize = 512;
/// What follows the handshake is not encrypted, or it is.
pub(crate) const PLAIN: u32 = 1;
pub(crate) const RC4: u32 = 2;

/// A number of 768 bits, the lowest first.
type Big = [u32; KEY / 4];

/// Both sides compute modulo this prime number.
#[rustfmt::skip]
const PRIME: Big = [
    0x00090563, 0x00000000, 0xa63a3621, 0xf44c42e9, 0x625e7ec6, 0xe485b576, 0x6d51c245, 0x4fe1356d,
    0xf25f1437, 0x302b0a6d, 0xcd3a431b, 0xef9519b3, 0x8e3404dd, 0x514a0879, 0x3b139b22, 0x020bbea6,
    0x8a67cc74, 0x29024e08, 0x80dc1cd1, 0xc4c6628b, 0x2168c234, 0xc90fdaa2, 0xffffffff, 0xffffffff,
];
/// `PRIME[0] * MINUS_INVERSE` is -1 in 32 bits.
const MINUS_INVERSE: u32 = 0x95075bb5;
/// 2^768 and 2^1536, modulo the prime.
const R: Big = minus_prime([0; KEY / 4]);
const R_SQUARED: Big = {
    let (mut n, mut i) = (R, 0);
    while i < 768 {
        n = doubled(n);
        i += 1;
    }
    n
};

const fn minus_prime(mut a: Big) -> Big {
    let (mut i, mut borrow) = (0, false);
    while i < a.len() {
        let (d, b1) = a[i].overflowing_sub(PRIME[i]);
        let (d, b2) = d.overflowing_sub(borrow as u32);
        (a[i], borrow) = (d, b1 || b2);
        i += 1;
    }
    a
}

const fn is_too_large(a: &Big) -> bool {
    let mut i = a.len();
    while i > 0 {
        i -= 1;
        if a[i] != PRIME[i] {
            return a[i] > PRIME[i];
        }
    }
    true
}

const fn doubled(mut a: Big) -> Big {
    let (mut i, mut carry) = (0, 0);
    while i < a.len() {
        (a[i], carry) = (a[i] << 1 | carry, a[i] >> 31);
        i += 1;
    }
    if carry == 1 || is_too_large(&a) { minus_prime(a) } else { a }
}

/// a * b / 2^768 modulo the prime (Montgomery's way: no division). `b` is smaller than the prime.
fn times(a: &Big, b: &Big) -> Big {
    let wide = |a: u32, b: u32, more: u32, carry: u64| u64::from(a) * u64::from(b) + u64::from(more) + carry;
    let (mut t, mut top) = ([0; KEY / 4], 0u32);
    for a in a {
        let mut carry = 0;
        for (t, b) in t.iter_mut().zip(b) {
            let n = wide(*a, *b, *t, carry);
            (*t, carry) = (n as u32, n >> 32);
        }
        let high = u64::from(top) + carry;
        let m = t[0].wrapping_mul(MINUS_INVERSE);
        carry = wide(m, PRIME[0], t[0], 0) >> 32;
        for i in 1..t.len() {
            let n = wide(m, PRIME[i], t[i], carry);
            (t[i - 1], carry) = (n as u32, n >> 32);
        }
        let n = high + carry;
        (t[KEY / 4 - 1], top) = (n as u32, (n >> 32) as u32);
    }
    if top > 0 || is_too_large(&t) { minus_prime(t) } else { t }
}

/// base ^ exponent modulo the prime.
fn power(base: &Big, exponent: &[u8]) -> Big {
    let base = times(base, &R_SQUARED);
    let mut n = R;
    for bit in exponent.iter().flat_map(|byte| (0..8).rev().map(move |i| byte >> i & 1)) {
        n = times(&n, &n);
        if bit == 1 {
            n = times(&n, &base);
        }
    }
    let mut one = [0; KEY / 4];
    one[0] = 1;
    times(&one, &n)
}

fn to_bytes(n: &Big) -> [u8; KEY] {
    let mut bytes = [0; KEY];
    for (four, n) in bytes.rchunks_exact_mut(4).zip(n) {
        four.copy_from_slice(&n.to_be_bytes());
    }
    bytes
}

/// The secret number of one connection.
pub(crate) struct Secret(pub [u8; 20]);

impl Secret {
    pub fn new() -> Self {
        Secret(rand::random())
    }

    pub fn public_key(&self) -> [u8; KEY] {
        let mut two = [0; KEY / 4];
        two[0] = 2;
        to_bytes(&power(&two, &self.0))
    }

    /// What only the two of them know.
    pub fn shared(&self, their_key: &[u8; KEY]) -> [u8; KEY] {
        let mut key = [0; KEY / 4];
        for (n, four) in key.iter_mut().zip(their_key.rchunks_exact(4)) {
            *n = four.iter().fold(0, |n, b| n << 8 | u32::from(*b));
        }
        to_bytes(&power(&key, &self.0))
    }
}

pub(crate) fn hash(parts: &[&[u8]]) -> [u8; 20] {
    let mut h = Sha1::new();
    parts.iter().for_each(|p| h.update(p));
    h.finish()
}

/// One direction of a connection. (Its 256 numbers are kept in 32 bits each: that is 1.5 times as fast.)
pub(crate) struct Rc4 {
    s: [u32; 256],
    i: u8,
    j: u8,
}

impl Rc4 {
    /// As everybody does, without its first 1024 bytes.
    pub fn new(key: &[u8; 20]) -> Self {
        let mut s = std::array::from_fn(|i| i as u32);
        let mut j = 0u8;
        for i in 0..256 {
            j = j.wrapping_add(s[i] as u8).wrapping_add(key[i % key.len()]);
            s.swap(i, j.into());
        }
        let mut new = Rc4 { s, i: 0, j: 0 };
        new.apply(&mut [0; 1024]);
        new
    }

    /// Encrypts, or decrypts.
    pub fn apply(&mut self, data: &mut [u8]) {
        let (mut i, mut j, s) = (self.i, self.j, &mut self.s);
        for byte in data {
            i = i.wrapping_add(1);
            let a = s[usize::from(i)];
            j = j.wrapping_add(a as u8);
            let b = s[usize::from(j)];
            (s[usize::from(i)], s[usize::from(j)]) = (b, a);
            *byte ^= s[usize::from((a + b) as u8)] as u8;
        }
        (self.i, self.j) = (i, j);
    }
}

/// For the two directions after the handshake.
pub(crate) struct Keys {
    pub send: Rc4,
    pub receive: Rc4,
}

/// Reads until `len` bytes of `buf` are filled, or more.
pub(crate) async fn fill(s: &mut (impl AsyncRead + Unpin), buf: &mut [u8], filled: &mut usize, len: usize) -> Result<()> {
    while *filled < len {
        match s.read(&mut buf[*filled..]).await? {
            0 => return Err(ErrorKind::UnexpectedEof.into()),
            n => *filled += n,
        }
    }
    Ok(())
}

/// Reads until `mark` is there, at `from` or up to 512 bytes behind it. Returns where it ends.
pub(crate) async fn find(s: &mut (impl AsyncRead + Unpin), buf: &mut [u8], filled: &mut usize, from: usize, mark: &[u8]) -> Result<usize> {
    let mut at = from;
    loop {
        while at + mark.len() <= *filled {
            if buf[at..].starts_with(mark) {
                return Ok(at + mark.len());
            }
            at += 1;
            if at > from + MAX_PADDING {
                return Err(ErrorKind::InvalidData.into());
            }
        }
        fill(s, buf, filled, *filled + 1).await?;
    }
}

pub(crate) fn random_padding() -> Vec<u8> {
    let mut padding = vec![0; rand::random_range(0..=MAX_PADDING)];
    rand::fill(&mut padding[..]);
    padding
}

/// The caller's side of the handshake, with `words` as the first that is said in it. `buf` (at least 2 KB) is
/// read into. Returns where in it the other side's words begin and where they end so far, decrypted, and the
/// keys if everything after them is encrypted, too. The caller limits the time.
pub(crate) async fn call(s: &mut (impl AsyncRead + AsyncWrite + Unpin), secret: Secret, info_hash: &[u8; 20], words: &[u8], buf: &mut [u8]) -> Result<(Range<usize>, Option<Keys>)> {
    s.write_all(&[&secret.public_key()[..], &random_padding()].concat()).await?;
    let mut filled = 0;
    fill(s, buf, &mut filled, KEY).await?;
    let shared = secret.shared(buf[..KEY].try_into().unwrap());
    let mut keys = Keys { send: Rc4::new(&hash(&[b"keyA", &shared, info_hash])), receive: Rc4::new(&hash(&[b"keyB", &shared, info_hash])) };

    let mut out = hash(&[b"req1", &shared]).to_vec();
    out.extend(hash(&[b"req2", info_hash]).iter().zip(hash(&[b"req3", &shared])).map(|(a, b)| a ^ b));
    let open = out.len();
    out.extend([0; 8]);
    out.extend((PLAIN | RC4).to_be_bytes());
    out.extend([0; 2]);
    out.extend((words.len() as u16).to_be_bytes());
    out.extend(words);
    keys.send.apply(&mut out[open..]);
    s.write_all(&out).await?;

    // Behind its key and the padding: the encrypted zeros.
    let mut mark = [0; 8];
    keys.receive.apply(&mut mark);
    let at = find(s, buf, &mut filled, KEY, &mark).await?;
    fill(s, buf, &mut filled, at + 6).await?;
    keys.receive.apply(&mut buf[at..at + 6]);
    let chosen = u32::from_be_bytes(buf[at..at + 4].try_into().unwrap());
    let padding = usize::from(u16::from_be_bytes([buf[at + 4], buf[at + 5]]));
    if padding > MAX_PADDING || ![PLAIN, RC4].contains(&chosen) {
        return Err(ErrorKind::InvalidData.into());
    }
    let begin = at + 6 + padding;
    fill(s, buf, &mut filled, begin).await?;
    keys.receive.apply(&mut buf[at + 6..begin]);
    if chosen == PLAIN {
        return Ok((begin..filled, None));
    }
    keys.receive.apply(&mut buf[begin..filled]);
    Ok((begin..filled, Some(keys)))
}

/// What comes is decrypted where it was read to.
pub(crate) struct Decrypted<S> {
    pub from: S,
    pub key: Rc4,
}

impl<S: AsyncRead + Unpin> AsyncRead for Decrypted<S> {
    fn poll_read(self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &mut ReadBuf<'_>) -> Poll<Result<()>> {
        let this = self.get_mut();
        let before = buf.filled().len();
        ready!(Pin::new(&mut this.from).poll_read(cx, buf))?;
        this.key.apply(&mut buf.filled_mut()[before..]);
        Poll::Ready(Ok(()))
    }
}

impl<S: AsyncReadVectored> AsyncReadVectored for Decrypted<S> {
    fn poll_read_vectored(self: Pin<&mut Self>, cx: &mut Context<'_>, vec: &mut [IoSliceMut<'_>]) -> Poll<Result<usize>> {
        let this = self.get_mut();
        let n = ready!(Pin::new(&mut this.from).poll_read_vectored(cx, vec))?;
        let mut left = n;
        for part in vec {
            let len = part.len().min(left);
            this.key.apply(&mut part[..len]);
            left -= len;
        }
        Poll::Ready(Ok(n))
    }
}

/// What is sent is encrypted in a buffer of its own: it is little (requests, and up to 200 KB/s for others).
pub(crate) struct Encrypted<S> {
    to: S,
    key: Rc4,
    waiting: Vec<u8>,
    sent: usize,
}

impl<S> Encrypted<S> {
    pub fn new(to: S, key: Rc4) -> Self {
        Encrypted { to, key, waiting: Vec::new(), sent: 0 }
    }
}

impl<S: AsyncWrite + Unpin> AsyncWrite for Encrypted<S> {
    /// Ready when all of `data` has gone out, so that there is nothing to flush. Whoever is told to wait has to
    /// come back with the same data, as `write_all` does.
    fn poll_write(self: Pin<&mut Self>, cx: &mut Context<'_>, data: &[u8]) -> Poll<Result<usize>> {
        let this = self.get_mut();
        if this.waiting.is_empty() {
            this.waiting.extend_from_slice(data);
            this.key.apply(&mut this.waiting);
        }
        while this.sent < this.waiting.len() {
            match ready!(Pin::new(&mut this.to).poll_write(cx, &this.waiting[this.sent..]))? {
                0 => return Poll::Ready(Err(ErrorKind::WriteZero.into())),
                n => this.sent += n,
            }
        }
        let len = this.waiting.len();
        this.waiting.clear();
        this.sent = 0;
        Poll::Ready(Ok(len))
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Result<()>> {
        Pin::new(&mut self.to).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Result<()>> {
        Pin::new(&mut self.to).poll_shutdown(cx)
    }
}

#[cfg(test)]
mod tests {
    use std::time::Duration;

    use tokio::{
        io::{DuplexStream, duplex},
        time::timeout,
    };

    use super::*;
    use crate::tests::mse_answer::answer;

    const HASH: [u8; 20] = *b"\xc8\xc9\xca\xcb\xcc\xcd\xce\xcf\xd0\xd1\xd2\xd3\xd4\xd5\xd6\xd7\xd8\xd9\xda\xdb";

    fn hex(text: &str) -> Vec<u8> {
        (0..text.len()).step_by(2).map(|i| u8::from_str_radix(&text[i..i + 2], 16).unwrap()).collect()
    }

    fn counting(from: u8) -> Secret {
        Secret(std::array::from_fn(|i| from + i as u8))
    }

    // (Computed with Python's own large numbers.)
    const KEY_OF_1: &str = "96e112dab29e8c5272accb9b17b26887ce54a144a4e3b697c7d159b7a817e556b0918db2b4c658e02a87f7e5fb14b18a553e084cbf3dad2d30f16596ccb982d406258c61b30c5c1dae2ddc60bdbd48d79896312aad63238c39e1a633821eb693";
    const KEY_OF_101: &str = "d32ae8cedd0de9ca4fe67e35626bb8c7cdb0966727d899f6a62fdb2b68817f9ddc4b684e3eb34030b8dba4e028b7cff3264020340cb4eab61923cdc4e4216ba873368d83f0a38e497f1f6b4e3d2012eb91a3ee6056f966f9eae732089b6fa46e";
    const SHARED: &str = "d05ed96a95215a89b44073afe5d0b1626289ac01cff7849392948b2470b346547e944d7562a897ae86976bc389999083ec09572dbdc8ed7f6a0a86a1aa42a3ca04209b72d8239890360435640643b76479ed7836f1857963fcc7cb72084c3ab4";
    const THIRD: &str = "78fffb0f23055a793ff7609f359e04e383ec350560aef34caf7a6c843c5fd96a73da28c44e040a270dc4355ae7cc67707ec66051e854158a0ca0f987a3";
    const FOURTH: &str = "a99e381373e3643a17294145626530250400746a577d";

    #[test]
    fn keys() {
        let (a, b) = (counting(1), counting(101));
        assert_eq!(a.public_key()[..], hex(KEY_OF_1));
        assert_eq!(b.public_key()[..], hex(KEY_OF_101));
        assert_eq!(a.shared(&b.public_key())[..], hex(SHARED));
        assert_eq!(b.shared(&a.public_key())[..], hex(SHARED));
        // Numbers that nobody should send: 0, 1, the prime and what is larger.
        let small = |n: u8| std::array::from_fn(|i| if i == KEY - 1 { n } else { 0 });
        let prime = to_bytes(&PRIME);
        let larger = std::array::from_fn(|i| if i == KEY - 1 { prime[i] + 2 } else { prime[i] });
        assert_eq!(a.shared(&small(0)), small(0));
        assert_eq!(a.shared(&small(1)), small(1));
        assert_eq!(a.shared(&prime), small(0));
        assert_eq!(a.shared(&larger), a.public_key());
        a.shared(&[255; KEY]);
    }

    #[test]
    fn rc4() {
        // RFC 6229: the key 01 02 03 04 05, from byte 1024 on. (Repeated it is the same key.)
        let key = std::array::from_fn(|i| i as u8 % 5 + 1);
        let mut all = [0; 16];
        Rc4::new(&key).apply(&mut all);
        assert_eq!(all[..], hex("30abbcc7c20b01609f23ee2d5f6bb7df"));
        // It makes no difference in which parts it comes.
        let (mut whole, mut parts) = ([7; 1000], [7; 1000]);
        Rc4::new(&key).apply(&mut whole);
        let mut rc4 = Rc4::new(&key);
        parts.chunks_mut(33).for_each(|p| rc4.apply(p));
        assert_eq!(whole, parts);
    }

    /// Plays the other side: `padding` behind its key, then `fourth`. Returns what the caller gets.
    async fn call_and(their_key: Vec<u8>, padding: usize, fourth: Vec<u8>, hangs_up: bool) -> Option<Result<(Vec<u8>, bool)>> {
        let (mut us, mut them) = duplex(100_000);
        let other = tokio::spawn(async move {
            let mut theirs = vec![0; KEY];
            them.read_exact(&mut theirs).await.unwrap();
            assert_eq!(theirs, hex(KEY_OF_1));
            them.write_all(&[their_key, vec![0; padding]].concat()).await.unwrap();
            // (Byte by byte: the worst that can happen on the way.)
            for byte in fourth {
                them.write_all(&[byte]).await.unwrap();
                tokio::task::yield_now().await;
            }
            if hangs_up {
                them.shutdown().await.unwrap();
            }
            let mut rest = Vec::new();
            let _ = timeout(Duration::from_millis(100), them.read_to_end(&mut rest)).await;
            rest
        });
        let mut buf = vec![0; 2048];
        let end = timeout(Duration::from_millis(80), call(&mut us, counting(1), &HASH, b"hello", &mut buf)).await;
        let sent = other.await.unwrap();
        if let Ok(Ok(_)) = &end {
            assert!(sent.len() <= MAX_PADDING + hex(THIRD).len() && sent.ends_with(&hex(THIRD)));
        }
        let mut words = |(there, keys): (Range<usize>, Option<Keys>)| (buf[there].to_vec(), keys.is_some());
        end.ok().map(|r| r.map(&mut words))
    }

    fn fourth(chosen: u32, padding: u16, more: usize) -> Vec<u8> {
        let mut key = Rc4::new(&hash(&[b"keyB", &hex(SHARED), &HASH]));
        let mut out = [&[0; 8][..], &chosen.to_be_bytes(), &padding.to_be_bytes(), &vec![0; more]].concat();
        key.apply(&mut out);
        out
    }

    #[tokio::test]
    async fn the_handshake_is_as_it_should_be() {
        for padding in [0, 1, MAX_PADDING] {
            let (words, encrypted) = call_and(hex(KEY_OF_101), padding, hex(FOURTH), false).await.unwrap().unwrap();
            assert!(encrypted && b"world".starts_with(&words[..]), "{words:?}");
        }
        for (chosen, encrypted) in [(RC4, true), (PLAIN, false)] {
            assert_eq!(call_and(hex(KEY_OF_101), 7, fourth(chosen, 512, 512), false).await.unwrap().unwrap(), (vec![], encrypted));
        }
    }

    #[tokio::test]
    async fn nonsense_is_an_error_and_ends() {
        let key = || hex(KEY_OF_101);
        let kind = |r: Option<Result<_>>| r.map(|r: Result<(Vec<u8>, bool)>| r.unwrap_err().kind());
        for (chosen, padding) in [(0, 0), (3, 0), (4, 0), (u32::MAX, 0), (RC4, 513), (PLAIN, 65535)] {
            assert_eq!(kind(call_and(key(), 0, fourth(chosen, padding, 600), false).await), Some(ErrorKind::InvalidData), "{chosen} {padding}");
        }
        // The zeros do not come, or too late.
        assert_eq!(kind(call_and(key(), 100_000 - KEY, vec![], false).await), Some(ErrorKind::InvalidData));
        assert_eq!(kind(call_and(key(), MAX_PADDING + 1, hex(FOURTH), false).await), Some(ErrorKind::InvalidData));
        // It speaks in plain words, or another torrent's key was used.
        assert_eq!(kind(call_and(b"\x13BitTorrent protocol".repeat(6)[..KEY].to_vec(), 600, vec![], false).await), Some(ErrorKind::InvalidData));
        // It hangs up in the middle, or says nothing more: then the caller's limit counts.
        for len in [0, 5, 8, 13] {
            assert_eq!(kind(call_and(key(), 3, hex(FOURTH)[..len].to_vec(), true).await), Some(ErrorKind::UnexpectedEof));
            assert!(call_and(key(), 3, hex(FOURTH)[..len].to_vec(), false).await.is_none());
        }
        for their_key in [vec![0; KEY], vec![255; KEY], to_bytes(&PRIME).to_vec()] {
            assert_eq!(kind(call_and(their_key, 600, vec![], false).await), Some(ErrorKind::InvalidData));
        }
    }

    /// Anything can come, at any place, and there is an end without a panic.
    #[tokio::test]
    async fn anything_can_come() {
        for round in 0..300 {
            let mut bytes = [hex(KEY_OF_101), vec![0; round % 40], fourth(RC4, 20, 600)].concat();
            for _ in 0..=round % 3 {
                let at = rand::random_range(0..bytes.len().min(200));
                bytes[at] = rand::random();
            }
            bytes.truncate(rand::random_range(0..=bytes.len()));
            let mut s = tokio_test::io::Builder::new().read(&bytes).build();
            // (What is written is of no interest.)
            struct Reads<S>(S);
            impl<S: AsyncRead + Unpin> AsyncRead for Reads<S> {
                fn poll_read(mut self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &mut ReadBuf<'_>) -> Poll<Result<()>> {
                    Pin::new(&mut self.0).poll_read(cx, buf)
                }
            }
            impl<S: Unpin> AsyncWrite for Reads<S> {
                fn poll_write(self: Pin<&mut Self>, _: &mut Context<'_>, buf: &[u8]) -> Poll<Result<usize>> {
                    Poll::Ready(Ok(buf.len()))
                }
                fn poll_flush(self: Pin<&mut Self>, _: &mut Context<'_>) -> Poll<Result<()>> {
                    Poll::Ready(Ok(()))
                }
                fn poll_shutdown(self: Pin<&mut Self>, _: &mut Context<'_>) -> Poll<Result<()>> {
                    Poll::Ready(Ok(()))
                }
            }
            let _ = timeout(Duration::from_secs(1), call(&mut Reads(&mut s), counting(1), &HASH, b"hello", &mut [0; 2048])).await.expect("an end");
        }
    }

    /// Much in both directions at once, in parts of all sizes, through a narrow pipe.
    #[tokio::test]
    async fn what_is_said_arrives() {
        let (mut us, mut them) = duplex(1000);
        let mut bufs = [vec![0; 2048], vec![0; 2048]];
        let [a, b] = &mut bufs;
        let (ours, theirs) = tokio::join!(call(&mut us, Secret::new(), &HASH, b"hello", a), answer(&mut them, Secret::new(), &HASH, RC4, b));
        let ((ours, our_keys), (theirs, their_keys)) = (ours.unwrap(), theirs.unwrap());
        assert_eq!((ours.len(), &bufs[1][theirs]), (0, &b"hello"[..]));
        let text: Vec<u8> = (0..200_000u32).map(|i| (i / 7) as u8).collect();
        async fn talk(s: DuplexStream, keys: Keys, text: &[u8]) {
            let (read, write) = tokio::io::split(s);
            let (mut read, mut write) = (Decrypted { from: read, key: keys.receive }, Encrypted::new(write, keys.send));
            let say = async {
                for (i, part) in text.chunks(3333).enumerate() {
                    write.write_all(&part[..i.min(part.len())]).await.unwrap();
                    write.write_all(&part[i.min(part.len())..]).await.unwrap();
                }
            };
            let mut all = vec![0; text.len()];
            let (_, heard) = tokio::join!(say, read.read_exact(&mut all));
            heard.unwrap();
            assert!(all == text);
        }
        tokio::join!(talk(us, our_keys.unwrap(), &text), talk(them, their_keys.unwrap(), &text));
    }

    /// The parts of a buffer that is read into at two places follow each other.
    #[tokio::test]
    async fn two_places_at_once() {
        struct Known(Vec<u8>);
        impl AsyncRead for Known {
            fn poll_read(self: Pin<&mut Self>, _: &mut Context<'_>, _: &mut ReadBuf<'_>) -> Poll<Result<()>> {
                unreachable!()
            }
        }
        impl AsyncReadVectored for Known {
            fn poll_read_vectored(self: Pin<&mut Self>, _: &mut Context<'_>, vec: &mut [IoSliceMut<'_>]) -> Poll<Result<usize>> {
                Poll::Ready(std::io::Read::read_vectored(&mut &self.0[..], vec))
            }
        }
        let mut text = b"twenty words or less".to_vec();
        Rc4::new(&HASH).apply(&mut text);
        let mut s = Decrypted { from: Known(text), key: Rc4::new(&HASH) };
        let (mut a, mut b) = ([0; 7], [9; 20]);
        let n = std::future::poll_fn(|cx| Pin::new(&mut s).poll_read_vectored(cx, &mut [IoSliceMut::new(&mut a), IoSliceMut::new(&mut b)])).await.unwrap();
        assert_eq!((n, &a, &b[..13], &b[13..]), (20, b"twenty ", &b"words or less"[..], &[9; 7][..]));
    }
}
