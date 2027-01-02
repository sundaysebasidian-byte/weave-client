//! DNS over TCP and DoT use the same length prefix and ID matching rules.
use super::{
    packet::{self, Reply},
    remaining,
};
use std::io::{self, BufRead, ErrorKind};
use std::time::Instant;

// An idle peer can close between requests. A new connection is allowed
// only before any reply byte, once and on the same deadline.
pub(super) fn reply_started(ready: io::Result<bool>) -> io::Result<bool> {
    match ready {
        Err(e)
            if matches!(
                e.kind(),
                ErrorKind::BrokenPipe
                    | ErrorKind::ConnectionAborted
                    | ErrorKind::ConnectionReset
                    | ErrorKind::UnexpectedEof
            ) =>
        {
            Ok(false)
        }
        result => result,
    }
}

pub(super) fn push(out: &mut Vec<u8>, id: [u8; 2], name: &str, kind: u16) {
    let n = packet::question_len(name);
    out.reserve(n + 2);
    out.extend((n as u16).to_be_bytes());
    packet::push_question(out, id, name, kind);
}

pub(super) struct Pair<'a> {
    name: &'a str,
    id4: [u8; 2],
    id6: [u8; 2],
    pub request: Vec<u8>,
}

impl<'a> Pair<'a> {
    pub fn new(name: &'a str) -> io::Result<Self> {
        let [a, b, c, d] = crate::random::bytes()?;
        let id4 = [a, b];
        let mut id6 = [c, d];
        if id4 == id6 {
            id6[1] ^= 1;
        }
        let mut request = Vec::with_capacity((packet::question_len(name) + 2) * 2);
        push(&mut request, id4, name, packet::A);
        push(&mut request, id6, name, packet::AAAA);
        Ok(Self {
            name,
            id4,
            id6,
            request,
        })
    }

    pub fn read(&self, reader: &mut impl BufRead, deadline: Instant) -> io::Result<[Reply; 2]> {
        // RFC 7766 section 7. Each response must match one distinct question.
        let a = (self.id4, packet::A);
        let aaaa = (self.id6, packet::AAAA);
        let (first, reverse) = read_frame(reader, |data| {
            let reverse = data[..2] == self.id6;
            let (id, kind) = if reverse { aaaa } else { a };
            Ok((decode(data, id, self.name, kind)?, reverse))
        })?;
        remaining(deadline)?;
        let (id, kind) = if reverse { a } else { aaaa };
        let second = read_reply(reader, id, self.name, kind)?;
        remaining(deadline)?;
        Ok(if reverse {
            [second, first]
        } else {
            [first, second]
        })
    }
}

fn decode(data: &[u8], id: [u8; 2], name: &str, kind: u16) -> io::Result<Reply> {
    match packet::decode(data, id, name, kind)? {
        Reply::Truncated => Err(invalid()),
        reply => Ok(reply),
    }
}

pub(super) fn read_reply(
    reader: &mut impl BufRead,
    id: [u8; 2],
    name: &str,
    kind: u16,
) -> io::Result<Reply> {
    read_frame(reader, |data| decode(data, id, name, kind))
}

pub(super) fn read_frame<T>(
    stream: &mut impl BufRead,
    decode: impl FnOnce(&[u8]) -> io::Result<T>,
) -> io::Result<T> {
    let mut size = [0; 2];
    stream.read_exact(&mut size)?;
    read_body(stream, u16::from_be_bytes(size) as usize, decode)
}

pub(super) fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}

pub(super) fn read_body<T>(
    reader: &mut impl BufRead,
    n: usize,
    decode: impl FnOnce(&[u8]) -> io::Result<T>,
) -> io::Result<T> {
    if !(12..=65535).contains(&n) {
        return Err(invalid());
    }
    // One stream read often contains the complete response and part of the
    // next one. Borrow only this message and leave the next frame intact.
    let bytes = reader.fill_buf()?;
    if bytes.len() >= n {
        let value = decode(&bytes[..n])?;
        reader.consume(n);
        return Ok(value);
    }
    let mut data = vec![0; n];
    reader.read_exact(&mut data)?;
    decode(&data)
}
