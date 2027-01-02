pub(super) mod records;
use records::Records;
use std::io::{self, ErrorKind};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};

pub(super) const A: u16 = 1;
pub(super) const AAAA: u16 = 28;
const CNAME: u16 = 5;
const SOA: u16 = 6;
const IN: u16 = 1;

pub(super) fn question_len(name: &str) -> usize {
    // Header, initial label length, root label, QTYPE and QCLASS.
    name.len() + 12 + 2 + 4
}

pub(super) fn question(id: [u8; 2], name: &str, kind: u16) -> Vec<u8> {
    let mut buf = Vec::with_capacity(question_len(name));
    push_question(&mut buf, id, name, kind);
    buf
}

pub(super) fn push_question(buf: &mut Vec<u8>, id: [u8; 2], name: &str, kind: u16) {
    buf.extend(id);
    buf.extend([1, 0, 0, 1, 0, 0, 0, 0, 0, 0]); // RD, one question
    push_name(buf, name);
    buf.extend(kind.to_be_bytes());
    buf.extend(IN.to_be_bytes());
}

pub(crate) fn push_name(buf: &mut Vec<u8>, name: &str) {
    for label in name.split('.') {
        buf.push(label.len() as u8);
        buf.extend(label.as_bytes());
    }
    buf.push(0);
}

#[derive(Debug)]
pub(super) enum Reply {
    Truncated,
    Failure,
    Answer(Vec<IpAddr>, u32),
    Records(Box<Records>, u32),
    Alias(String, u32),
    Negative(u32, bool),
}

fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}

struct Cursor<'a> {
    msg: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn take(&mut self, n: usize) -> io::Result<&'a [u8]> {
        let data = self.msg.get(self.pos..self.pos + n).ok_or_else(invalid)?;
        self.pos += n;
        Ok(data)
    }
    fn word(&mut self) -> io::Result<u16> {
        Ok(u16::from_be_bytes(self.take(2)?.try_into().unwrap()))
    }
    fn long(&mut self) -> io::Result<u32> {
        Ok(u32::from_be_bytes(self.take(4)?.try_into().unwrap()))
    }

    fn question(&mut self, name: &str) -> io::Result<()> {
        // The first name cannot refer to an earlier name. Compare the
        // validated query label by label without building another String.
        for label in name.split('.') {
            if self.take(1)?[0] as usize != label.len()
                || !self
                    .take(label.len())?
                    .eq_ignore_ascii_case(label.as_bytes())
            {
                return Err(invalid());
            }
        }
        if self.take(1)?[0] != 0 {
            return Err(invalid());
        }
        Ok(())
    }

    fn owner<'n>(&mut self, question: &'n str) -> io::Result<std::borrow::Cow<'n, str>> {
        if self.msg[self.pos..].starts_with(&[0xc0, 12]) {
            self.pos += 2;
            Ok(std::borrow::Cow::Borrowed(question))
        } else {
            self.name().map(std::borrow::Cow::Owned)
        }
    }

    fn name(&mut self) -> io::Result<String> {
        let mut limit = self.pos;
        let mut resume = None;
        let mut name = String::new();
        let mut jumps = 0;
        loop {
            let n = self.take(1)?[0] as usize;
            if n == 0 {
                if let Some(pos) = resume {
                    self.pos = pos;
                }
                return Ok(name);
            }
            if n >= 192 {
                let offset = ((n & 63) << 8) | self.take(1)?[0] as usize;
                // A compression pointer must refer to an earlier name, never itself.
                if !(12..limit).contains(&offset) || jumps >= 32 {
                    return Err(invalid());
                }
                jumps += 1;
                resume.get_or_insert(self.pos);
                limit = offset;
                self.pos = offset;
                continue;
            }
            if n > 63 {
                return Err(invalid());
            }
            let label = self.take(n)?;
            if !name.is_empty() {
                name.push('.');
            }
            if name.len() + n > 253
                || !label
                    .iter()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_'))
            {
                return Err(invalid());
            }
            name.extend(label.iter().map(|b| b.to_ascii_lowercase() as char));
        }
    }
}

enum Data {
    Ip(IpAddr),
    Alias(String),
    Negative(u32),
    Record(usize, usize),
}

pub(super) fn decode(msg: &[u8], id: [u8; 2], name: &str, kind: u16) -> io::Result<Reply> {
    let mut r = Cursor { msg, pos: 0 };
    if r.take(2)? != id {
        return Err(invalid());
    }
    let flags = r.word()?;
    if flags & 0xf840 != 0x8000 || r.word()? != 1 {
        return Err(invalid());
    }
    let answers = r.word()? as usize;
    let authority = r.word()? as usize;
    let extra = r.word()? as usize;
    r.question(name)?;
    if r.word()? != kind || r.word()? != IN {
        return Err(invalid());
    }
    if flags & 0x0200 != 0 {
        return Ok(Reply::Truncated);
    }
    let code = flags & 15;
    let mut records = Vec::new();
    for i in 0..answers + authority + extra {
        let owner = r.owner(name)?;
        let ty = r.word()?;
        let class = r.word()?;
        let ttl = r.long()?;
        let ttl = if ttl > i32::MAX as u32 { 0 } else { ttl };
        let size = r.word()? as usize;
        let mut body = Cursor { msg, pos: r.pos };
        let raw = r.take(size)?;
        // Upstream questions in this resolver never advertise EDNS. RFC 6891
        // forbids an OPT response to an unextended question. Do not silently
        // ignore its extended status bits as an unrelated record.
        if ty == 41 {
            return Err(invalid());
        }
        if class != IN {
            continue;
        }
        let data = match ty {
            A if i < answers && kind == A => {
                Data::Ip(Ipv4Addr::from(<[u8; 4]>::try_from(raw).map_err(|_| invalid())?).into())
            }
            AAAA if i < answers && kind == AAAA => {
                Data::Ip(Ipv6Addr::from(<[u8; 16]>::try_from(raw).map_err(|_| invalid())?).into())
            }
            _ if i < answers && ty == kind && records::supported(kind) => {
                Data::Record(body.pos, size)
            }
            CNAME if i < answers => {
                let alias = body.name()?;
                if body.pos != r.pos || crate::policy::domain(&alias).is_none() {
                    return Err(invalid());
                }
                Data::Alias(alias)
            }
            SOA if (answers..answers + authority).contains(&i) => {
                body.name()?;
                body.name()?;
                body.take(16)?;
                let minimum = body.long()?;
                if body.pos != r.pos {
                    return Err(invalid());
                }
                Data::Negative(ttl.min(minimum))
            }
            _ => continue,
        };
        // A complete single-address answer cannot contain an alias or
        // additional records. Avoid allocating the chain for this common case.
        if let Data::Ip(ip) = data {
            if code == 0
                && answers == 1
                && authority == 0
                && extra == 0
                && owner == name
                && r.pos == msg.len()
            {
                return Ok(Reply::Answer(vec![ip], ttl));
            }
        }
        records.push((owner, data, ttl));
    }
    if r.pos != msg.len() {
        return Err(invalid());
    }
    if !matches!(code, 0 | 3) {
        return Ok(Reply::Failure);
    }
    // Never accept glue, unrelated A records or names outside the answer chain.
    let mut other = records::supported(kind).then(Box::<Records>::default);
    let mut current = name;
    let mut lifetime = u32::MAX;
    for _ in 0..=8 {
        let mut next = None;
        let mut ips = Vec::new();
        let mut negative = None;
        for (owner, data, ttl) in &records {
            match data {
                Data::Negative(seconds)
                    if owner.is_empty()
                        || current == owner
                        || current
                            .strip_suffix(owner.as_ref())
                            .is_some_and(|prefix| prefix.ends_with('.')) =>
                {
                    negative = Some(*seconds);
                }
                Data::Alias(alias) if current == owner => {
                    if next.replace(alias.as_str()).is_some() {
                        return Err(invalid());
                    }
                    lifetime = lifetime.min(*ttl);
                }
                Data::Record(start, size) if current == owner => {
                    lifetime = lifetime.min(*ttl);
                    other.as_mut().unwrap().add(msg, *start, *size, kind)?;
                }
                Data::Ip(ip) if current == owner => {
                    lifetime = lifetime.min(*ttl);
                    if ips.len() < 64 {
                        ips.push(*ip);
                    }
                }
                _ => (),
            }
        }
        if let Some(set) = &mut other {
            if set.positive() {
                if next.is_some() || code != 0 {
                    return Err(invalid());
                }
                return Ok(Reply::Records(other.unwrap(), lifetime));
            }
            if let Some(alias) = next {
                if alias == name {
                    return Err(invalid());
                }
                set.alias(alias)?;
                current = alias;
                continue;
            }
            set.incomplete = code == 0 && negative.is_none() && current != name;
            set.nxdomain = code == 3;
            if !set.incomplete {
                lifetime = lifetime.min(negative.unwrap_or(0));
            }
            return Ok(Reply::Records(other.unwrap(), lifetime));
        }
        if !ips.is_empty() {
            if next.is_some() || code != 0 {
                return Err(invalid());
            }
            return Ok(Reply::Answer(ips, lifetime));
        }
        if let Some(alias) = next {
            current = alias;
        } else if code == 0 && negative.is_none() && current != name {
            return Ok(Reply::Alias(current.to_owned(), lifetime));
        } else {
            return Ok(Reply::Negative(
                negative.unwrap_or(0).min(lifetime),
                code == 3,
            ));
        }
    }
    Err(invalid())
}

/// A single IN question from the virtual adapter. Keep its original case on reply.
pub(crate) struct Question<'a> {
    pub name: String,
    pub kind: u16,
    pub wire: &'a [u8],
    pub opt: Option<u16>,
    pub udp_limit: usize,
}

pub(crate) fn local_question(msg: &[u8]) -> Option<Question<'_>> {
    let mut r = Cursor { msg, pos: 2 };
    if r.word().ok()? & !0x0130 != 0 || r.word().ok()? != 1 || r.long().ok()? != 0 {
        return None;
    }
    let additional = r.word().ok()?;
    let crate::policy::Host::Name(name) = crate::policy::Host::parse(&r.name().ok()?)? else {
        return None;
    };
    let kind = r.word().ok()?;
    if r.word().ok()? != IN {
        return None;
    }
    let wire = &msg[..r.pos];
    let mut udp_limit = 512;
    let opt = match additional {
        0 => None,
        1 if r.take(1).ok()? == [0] && r.word().ok()? == 41 => {
            udp_limit = usize::from(r.word().ok()?).clamp(512, 1232);
            let flags = r.long().ok()?;
            if flags >> 16 != 0 {
                return None;
            }
            let n = r.word().ok()?;
            let mut options = r.take(usize::from(n)).ok()?;
            while !options.is_empty() {
                let len = u16::from_be_bytes(options.get(2..4)?.try_into().unwrap());
                options = options.get(4 + usize::from(len)..)?;
            }
            Some((flags & 0x8000) as u16)
        }
        _ => return None,
    };
    (r.pos == msg.len()).then_some(Question {
        name,
        kind,
        wire,
        opt,
        udp_limit,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unextended_upstream_reply_does_not_admit_unsolicited_opt() {
        let id = [13, 37];
        let mut ordinary = question(id, "fixture.test", A);
        ordinary[2] = 0x81;
        assert!(matches!(
            decode(&ordinary, id, "fixture.test", A),
            Ok(Reply::Negative(0, false))
        ));
        // Synthetic in-memory response, with no upstream EDNS negotiation.
        // The OPT status must never be interpreted as ordinary answer data.
        for status in [0, 1] {
            let mut unexpected = ordinary.clone();
            unexpected[11] = 1;
            unexpected.extend([0, 0, 41, 4, 208, status, 0, 0, 0, 0, 0]);
            assert!(decode(&unexpected, id, "fixture.test", A).is_err());
        }
        // The separate local adapter still accepts negotiated EDNS queries.
        let mut local = question(id, "fixture.test", A);
        local[11] = 1;
        local.extend([0, 0, 41, 4, 208, 0, 0, 0, 0, 0, 0]);
        assert!(matches!(
            local_question(&local),
            Some(q) if q.opt == Some(0) && q.udp_limit == 1232
        ));
    }

    #[test]
    fn compressed_single_address_still_requires_the_exact_question_and_end() {
        let id = [13, 37];
        for (kind, data) in [(A, &[127, 0, 0, 1][..]), (AAAA, &[1; 16][..])] {
            let mut msg = question(id, "MiXeD.test", kind);
            msg[2] = 0x81;
            msg[7] = 1;
            let owner = msg.len();
            msg.extend([0xc0, 12]);
            msg.extend(kind.to_be_bytes());
            msg.extend([0, 1, 0, 0, 0, 20, 0, data.len() as u8]);
            msg.extend(data);
            assert!(
                matches!(decode(&msg,id,"mixed.test",kind), Ok(Reply::Answer(ips,20)) if ips.len()==1)
            );
            assert!(decode(&msg, id, "mixe.dtest", kind).is_err());
            msg.push(0);
            assert!(decode(&msg, id, "mixed.test", kind).is_err());
            msg.pop();
            msg[11] = 1;
            assert!(decode(&msg, id, "mixed.test", kind).is_err());
            msg[11] = 0;
            msg[owner + 1] = 18;
            assert!(matches!(
                decode(&msg, id, "mixed.test", kind),
                Ok(Reply::Negative(0, false))
            ));
        }
    }
}
