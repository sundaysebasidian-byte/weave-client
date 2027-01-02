//! Non-address replies for real-name DNS on the virtual adapter.
//! Expand names before moving RDATA to a different DNS message.
use super::{invalid, push_name, Cursor, CNAME, IN};
use std::io;
use std::time::{Duration, Instant};

const PTR: u16 = 12;
const MX: u16 = 15;
const TXT: u16 = 16;
const SRV: u16 = 33;
const SVCB: u16 = 64;
const HTTPS: u16 = 65;

pub(crate) fn supported(kind: u16) -> bool {
    matches!(kind, PTR | MX | TXT | SRV | SVCB | HTTPS)
}

// RFC 9460 §2.2. Keep unknown parameter values opaque and in wire order.
// Only service clients can decide which mandatory keys they understand.
fn service_params(r: &mut Cursor<'_>) -> io::Result<()> {
    let mut prev = None;
    let mut mandatory = &[][..];
    let mut alpn = false;
    while r.pos < r.msg.len() {
        let k = r.word()?;
        if prev.is_some_and(|last| last >= k) || k == u16::MAX {
            return Err(invalid());
        }
        prev = Some(k);
        let n = usize::from(r.word()?);
        let v = r.take(n)?;
        if !mandatory.is_empty() {
            let needed = u16::from_be_bytes([mandatory[0], mandatory[1]]);
            if needed < k {
                return Err(invalid());
            }
            if needed == k {
                mandatory = &mandatory[2..];
            }
        }
        match k {
            0 => {
                if n == 0 || n % 2 != 0 {
                    return Err(invalid());
                }
                let mut prior = 0;
                for pair in v.chunks_exact(2) {
                    let key = u16::from_be_bytes([pair[0], pair[1]]);
                    if key <= prior {
                        return Err(invalid());
                    }
                    prior = key;
                }
                mandatory = v;
            }
            1 => {
                let mut protocols = v;
                if protocols.is_empty() {
                    return Err(invalid());
                }
                while let Some(&len) = protocols.first() {
                    if len == 0 {
                        return Err(invalid());
                    }
                    protocols = protocols.get(1 + usize::from(len)..).ok_or_else(invalid)?;
                }
                alpn = true;
            }
            2 if !alpn || n != 0 => return Err(invalid()),
            3 if n != 2 => return Err(invalid()),
            4 if n == 0 || n % 4 != 0 => return Err(invalid()),
            5 if n < 6 || usize::from(u16::from_be_bytes([v[0], v[1]])) != n - 2 => {
                return Err(invalid())
            }
            6 if n == 0 || n % 16 != 0 => return Err(invalid()),
            7 if std::str::from_utf8(v).is_err() => return Err(invalid()),
            _ => (),
        }
    }
    if !mandatory.is_empty() {
        return Err(invalid());
    }
    Ok(())
}

fn value(msg: &[u8], start: usize, size: usize, kind: u16) -> io::Result<Vec<u8>> {
    let end = start + size;
    let mut r = Cursor {
        msg: &msg[..end],
        pos: start,
    };
    if kind == TXT {
        // One or more length-prefixed byte strings. Empty strings are legal.
        loop {
            let n = usize::from(r.take(1)?[0]);
            r.take(n)?;
            if r.pos == end {
                return Ok(msg[start..end].to_vec());
            }
        }
    }
    let mut data = match kind {
        PTR => Vec::new(),
        MX | SVCB | HTTPS => r.take(2)?.to_vec(),
        SRV => r.take(6)?.to_vec(),
        _ => unreachable!(),
    };
    let pos = r.pos;
    let target = r.name()?;
    if matches!(kind, SRV | SVCB | HTTPS) && msg[pos..r.pos].iter().any(|&b| b >= 192) {
        return Err(invalid());
    }
    if matches!(kind, SVCB | HTTPS) {
        service_params(&mut r)?;
        return Ok(msg[start..end].to_vec());
    }
    if r.pos != end {
        return Err(invalid());
    }
    if target.is_empty() {
        data.push(0);
    } else {
        push_name(&mut data, &target);
    }
    Ok(data)
}

#[derive(Default, Debug)]
pub(crate) struct Records {
    aliases: Vec<String>,
    values: Vec<Vec<u8>>,
    bytes: usize,
    pub(super) nxdomain: bool,
    pub(super) incomplete: bool,
}

impl Records {
    pub(super) fn alias(&mut self, name: &str) -> io::Result<()> {
        if self.aliases.len() == 8 || self.aliases.iter().any(|item| item == name) {
            return Err(invalid());
        }
        self.bytes += name.len() + 14;
        self.aliases.push(name.to_owned());
        Ok(())
    }

    pub(super) fn add(
        &mut self,
        msg: &[u8],
        start: usize,
        size: usize,
        kind: u16,
    ) -> io::Result<()> {
        let data = value(msg, start, size, kind)?;
        self.bytes += 12 + data.len();
        if self.bytes > 4094 || self.values.len() == 128 {
            return Err(invalid());
        }
        self.values.push(data);
        Ok(())
    }

    pub(super) fn positive(&self) -> bool {
        !self.values.is_empty()
    }

    pub(in crate::dns) fn next(&self) -> Option<&str> {
        self.incomplete
            .then(|| self.aliases.last().unwrap().as_str())
    }

    pub(in crate::dns) fn extend(&mut self, other: Self) -> io::Result<()> {
        if self.aliases.is_empty() {
            *self = other;
            return Ok(());
        }
        for alias in &other.aliases {
            self.alias(alias)?;
        }
        self.bytes += other.values.iter().map(|v| v.len() + 12).sum::<usize>();
        if self.bytes > 4094 {
            return Err(invalid());
        }
        self.values = other.values;
        self.nxdomain = other.nxdomain;
        self.incomplete = other.incomplete;
        Ok(())
    }
}

pub(crate) struct RecordAnswer {
    pub(crate) expires: Instant,
    data: Records,
}

impl RecordAnswer {
    pub(in crate::dns) fn new(start: Instant, ttl: u32, data: Records) -> Self {
        let lifetime = ttl.min(if data.positive() { 3600 } else { 60 });
        Self {
            expires: start + Duration::from_secs(lifetime.into()),
            data,
        }
    }

    pub(crate) fn append(&self, out: &mut Vec<u8>, kind: u16, limit: usize, now: Instant) {
        let data = &self.data;
        if data.nxdomain {
            out[3] |= 3;
        }
        if out.len() + data.bytes > limit {
            out[2] |= 2;
            return;
        }
        let ttl = self.expires.saturating_duration_since(now).as_secs() as u32;
        let mut pointer: u16 = 0xc00c;
        let head = |out: &mut Vec<u8>, owner: u16, ty: u16, n: usize| {
            out[7] += 1;
            out.extend(owner.to_be_bytes());
            out.extend(ty.to_be_bytes());
            out.extend(IN.to_be_bytes());
            out.extend(ttl.to_be_bytes());
            out.extend((n as u16).to_be_bytes());
        };
        for target in &data.aliases {
            head(out, pointer, CNAME, target.len() + 2);
            pointer = 0xc000 | out.len() as u16;
            push_name(out, target);
        }
        for item in &data.values {
            head(out, pointer, kind, item.len());
            out.extend(item);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dns::packet::{decode, question, Reply};

    #[test]
    fn binary_strings_must_fit_and_compressed_names_are_rebuilt() {
        for raw in [&[][..], &[2, 1], &[0, 1]] {
            assert!(value(raw, 0, raw.len(), TXT).is_err());
        }
        let raw = [0, 2, 0xff, 0];
        assert_eq!(value(&raw, 0, 4, TXT).unwrap(), raw);
        let mut wire = question([0, 7], "base.test", PTR);
        let start = wire.len();
        wire.extend([4, b'h', b'o', b's', b't', 192, 17]);
        assert_eq!(value(&wire, start, 7, PTR).unwrap(), b"\x04host\x04test\0");
        wire.extend([0, 0, 0, 0, 0, 3, 192, 12]);
        assert!(value(&wire, start + 7, 8, SRV).is_err());
        assert_eq!(value(&[0, 0, 0], 0, 3, MX).unwrap(), [0, 0, 0]);
    }

    #[test]
    fn service_parameters_remain_ordered_and_unknown_values_pass_through() {
        let v = [
            0, 1, 0, 0, 0, 0, 4, 0, 1, 0xfa, 0x20, 0, 1, 0, 3, 2, b'h', b'2', 0, 2, 0, 0, 0xfa,
            0x20, 0, 2, 0xff, 0xfe,
        ];
        for k in [HTTPS, SVCB] {
            assert_eq!(value(&v, 0, v.len(), k).unwrap(), v);
            for bad in [
                &v[..v.len() - 6], // Missing an advertised mandatory key.
                &[0, 1, 0, 0, 1, 0, 2, 2, b'h'],
                &[0, 1, 0, 0, 2, 0, 0],
                &[0, 1, 0, 0, 3, 0, 2, 0, 1, 0, 3, 0, 2, 0, 2],
                &[0, 1, 0, 0, 4, 0, 3, 1, 2, 3],
                &[0, 1, 0, 0, 6, 0, 0],
                &[0, 1, 0, 0, 0, 0, 2, 0, 0],
                &[0, 1, 0, 0, 0, 0, 4, 0, 2, 0, 1],
                &[0, 1, 0, 0, 5, 0, 1, 0],
                &[0, 1, 0, 0, 9, 0, 3],
            ] {
                assert!(value(bad, 0, bad.len(), k).is_err(), "{bad:?}");
            }
            let mut wire = question([0, 4], "test.test", k);
            let start = wire.len();
            wire.extend([0, 1, 192, 12]);
            assert!(value(&wire, start, 4, k).is_err());
        }
    }

    #[test]
    fn alias_chain_excludes_unrelated_records_and_relocates_owner_pointers() {
        let name = "base.test";
        let mut q = question([1, 2], name, TXT);
        q[2] = 129;
        q[3] = 128;
        let mut wire = q.clone();
        wire[7] = 3;
        let mut stranger = Vec::new();
        push_name(&mut stranger, "other.test");
        wire.extend(stranger);
        wire.extend([0, 16, 0, 1, 0, 0, 0, 1, 0, 2, 1, 9]);
        wire.extend([192, 12, 0, 5, 0, 1, 0, 0, 0, 30, 0, 4]);
        let alias_at = wire.len() as u8;
        wire.extend([1, b'x', 192, 17]);
        wire.extend([192, alias_at, 0, 16, 0, 1, 0, 0, 0, 60, 0, 2, 1, 5]);
        let Reply::Records(data, ttl) = decode(&wire, [1, 2], name, TXT).unwrap() else {
            panic!()
        };
        assert_eq!(ttl, 30);
        let now = Instant::now();
        let answer = RecordAnswer::new(now, ttl, *data);
        let mut small = q.clone();
        answer.append(&mut small, TXT, q.len() + 32, now);
        assert_eq!((small.len(), small[2], small[7]), (q.len(), 131, 0));
        answer.append(&mut q, TXT, 512, now + Duration::from_secs(4));
        assert_eq!(q[7], 2);
        let Reply::Records(data, ttl) = decode(&q, [1, 2], name, TXT).unwrap() else {
            panic!()
        };
        assert_eq!(
            (ttl, data.values, data.aliases),
            (26, vec![vec![1, 5]], vec!["x.test".to_owned()])
        );
    }
}
