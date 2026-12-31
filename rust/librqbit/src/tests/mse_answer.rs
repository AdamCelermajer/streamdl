//! StreamDL: the side of an encrypted connection (`mse.rs`) that is called, for the tests and `examples/swarm.rs`.

use std::{
    io::{ErrorKind, Result},
    ops::Range,
};

use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};

use crate::mse::{KEY, Keys, PLAIN, RC4, Rc4, Secret, fill, find, hash, random_padding};

/// Like `mse::call`. `choose`: PLAIN or RC4, both of which the caller has to offer.
pub(crate) async fn answer(s: &mut (impl AsyncRead + AsyncWrite + Unpin), secret: Secret, info_hash: &[u8; 20], choose: u32, buf: &mut [u8]) -> Result<(Range<usize>, Option<Keys>)> {
    let wrong = || Err(ErrorKind::InvalidData.into());
    let mut filled = 0;
    fill(s, buf, &mut filled, KEY).await?;
    let shared = secret.shared(buf[..KEY].try_into().unwrap());
    s.write_all(&[&secret.public_key()[..], &random_padding()].concat()).await?;

    let at = find(s, buf, &mut filled, KEY, &hash(&[b"req1", &shared])).await?;
    fill(s, buf, &mut filled, at + 20 + 14).await?;
    let (which, mine) = (hash(&[b"req2", info_hash]), hash(&[b"req3", &shared]));
    if (0..20).any(|i| buf[at + i] != which[i] ^ mine[i]) {
        return wrong();
    }
    let mut keys = Keys { send: Rc4::new(&hash(&[b"keyB", &shared, info_hash])), receive: Rc4::new(&hash(&[b"keyA", &shared, info_hash])) };
    let at = at + 20;
    keys.receive.apply(&mut buf[at..at + 14]);
    if buf[at..at + 12] != [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (PLAIN | RC4) as u8] {
        return wrong();
    }
    let padding = usize::from(u16::from_be_bytes([buf[at + 12], buf[at + 13]]));
    let begin = at + 14 + padding + 2;
    fill(s, buf, &mut filled, begin).await?;
    keys.receive.apply(&mut buf[at + 14..begin]);
    let words = usize::from(u16::from_be_bytes([buf[begin - 2], buf[begin - 1]]));
    fill(s, buf, &mut filled, begin + words).await?;
    // (The caller's first words are encrypted in any case.)
    let end = if choose == RC4 { filled } else { begin + words };
    keys.receive.apply(&mut buf[begin..end]);

    let padding = random_padding();
    let mut out = [&[0; 8][..], &choose.to_be_bytes(), &(padding.len() as u16).to_be_bytes(), &padding].concat();
    keys.send.apply(&mut out);
    s.write_all(&out).await?;
    Ok((begin..filled, (choose == RC4).then_some(keys)))
}
