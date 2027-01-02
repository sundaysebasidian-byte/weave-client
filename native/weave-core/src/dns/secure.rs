//! DNS framing is shared across hosts. The embedding supplies authenticated TLS.
use super::packet::{self, Reply};
use super::remaining;
use std::io::{self, BufRead, BufReader, ErrorKind, Read};
use std::net::SocketAddr;
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

/// Connect to the numeric endpoint, verify the chain and the supplied DNS name or IP,
/// then write the request. The reader must enforce the same absolute deadline.
/// IP identities require a matching iPAddress SAN and no TLS server_name.
/// Do not redirect, resolve the name or retry in plaintext.
pub trait DnsTls: Send + Sync {
    fn request(
        &self,
        endpoint: SocketAddr,
        server_name: &str,
        request: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>>;
}

/// The stream has a single owner. Each new request resets the absolute deadline.
pub trait TlsStream: Read + Send {
    fn send_next(&mut self, request: &[u8], deadline: Instant) -> io::Result<()>;
}

const MAX_ACTIVE: usize = 8;
const MAX_IDLE: usize = 4;
const IDLE: Duration = Duration::from_secs(15);
struct Session {
    reader: BufReader<Box<dyn TlsStream>>,
    since: Instant,
}
#[derive(Default)]
struct Pool {
    idle: Vec<Session>,
    opened: u64,
    reused: u64,
    reconnected: u64,
    doh_pipelined: u64,
    active: usize,
    peak: usize,
    waits: u64,
}

pub(super) struct Secure {
    name: String,
    pub path: Option<String>,
    pub(super) tls: Arc<dyn DnsTls>,
    pool: Mutex<Pool>,
    available: Condvar,
}

// Includes opening, sending and validating. No network or host callbacks run
// with the pool locked. A failed query also wakes the next waiter.
struct Permit<'a>(&'a Secure);

impl Drop for Permit<'_> {
    fn drop(&mut self) {
        self.0.pool.lock().unwrap().active -= 1;
        self.0.available.notify_one();
    }
}

impl Secure {
    pub fn parse(options: &[&str], tls: Arc<dyn DnsTls>) -> Option<Self> {
        let (name, path) = match options {
            ["DOT", name] => (*name, None),
            ["DOH", name, path]
                if path.starts_with('/')
                    && !path.starts_with("//")
                    && path
                        .bytes()
                        .all(|b| b.is_ascii_graphic() && !matches!(b, b'#' | b'\\')) =>
            {
                (*name, Some((*path).to_owned()))
            }
            _ => return None,
        };
        let name = match crate::policy::Host::parse(name)? {
            crate::policy::Host::Name(host) if !host.contains('_') => host,
            crate::policy::Host::Ip(ip) => ip.to_string(),
            _ => return None,
        };
        Some(Self {
            name,
            path,
            tls,
            pool: Mutex::default(),
            available: Condvar::new(),
        })
    }

    pub fn identity(&self) -> (&str, Option<&str>) {
        (&self.name, self.path.as_deref())
    }

    pub fn trim_memory(&self) {
        // Closing a stream calls back into the host, outside the pool lock.
        let idle = std::mem::take(&mut self.pool.lock().unwrap().idle);
        drop(idle);
    }

    pub fn inherit_idle(&mut self, from: &Self) {
        // The new policy is not yet visible. A checked-out stream always
        // finishes in its original pool, even when reload races a query.
        let sessions = std::mem::take(&mut from.pool.lock().unwrap().idle);
        self.pool.get_mut().unwrap().idle = sessions;
    }

    pub fn stats(&self, stats: &mut super::DnsStats) {
        let p = self.pool.lock().unwrap();
        stats.tls_opened += p.opened;
        stats.tls_reused += p.reused;
        stats.tls_reconnected += p.reconnected;
        stats.doh_pipelined += p.doh_pipelined;
        stats.tls_idle += p.idle.len();
        stats.tls_active += p.active;
        stats.tls_peak = stats.tls_peak.max(p.peak);
        stats.tls_waits += p.waits;
    }

    fn acquire(&self, deadline: Instant) -> io::Result<Permit<'_>> {
        let mut p = self.pool.lock().unwrap();
        if p.active == MAX_ACTIVE {
            p.waits += 1;
            let budget = remaining(deadline)?;
            (p, _) = self
                .available
                .wait_timeout_while(p, budget, |pool| pool.active == MAX_ACTIVE)
                .unwrap();
            if p.active == MAX_ACTIVE {
                return Err(ErrorKind::TimedOut.into());
            }
        }
        p.active += 1;
        p.peak = p.peak.max(p.active);
        Ok(Permit(self))
    }

    fn take(&self) -> Option<Session> {
        loop {
            let stale = {
                let mut pool = self.pool.lock().unwrap();
                if pool.idle.first()?.since.elapsed() < IDLE {
                    return pool.idle.pop();
                }
                pool.idle.remove(0)
            };
            drop(stale);
        }
    }

    fn reuse(&self, request: &[u8], deadline: Instant) -> io::Result<Option<Session>> {
        remaining(deadline)?;
        if let Some(mut item) = self.take() {
            let ready = item
                .reader
                .get_mut()
                .send_next(request, deadline)
                .and_then(|_| item.reader.fill_buf().map(|data| !data.is_empty()));
            match ready {
                Ok(true) => {
                    self.pool.lock().unwrap().reused += 1;
                    return Ok(Some(item));
                }
                // Idle peers may close before the next query. Only retry before
                // receiving any response byte, once, on the original deadline.
                Ok(false) => (),
                Err(e)
                    if matches!(
                        e.kind(),
                        ErrorKind::BrokenPipe
                            | ErrorKind::ConnectionReset
                            | ErrorKind::UnexpectedEof
                    ) => {}
                Err(e) => return Err(e),
            }
            self.pool.lock().unwrap().reconnected += 1;
        }
        Ok(None)
    }

    fn start(&self, server: SocketAddr, request: &[u8], deadline: Instant) -> io::Result<Session> {
        if let Some(s) = self.reuse(request, deadline)? {
            return Ok(s);
        }
        self.open(server, request, deadline)
    }

    fn open(&self, server: SocketAddr, request: &[u8], deadline: Instant) -> io::Result<Session> {
        remaining(deadline)?;
        let stream = self.tls.request(server, &self.name, request, deadline)?;
        self.pool.lock().unwrap().opened += 1;
        Ok(Session {
            reader: BufReader::with_capacity(2048, stream),
            since: Instant::now(),
        })
    }

    pub fn pair(
        &self,
        server: SocketAddr,
        name: &str,
        deadline: Instant,
    ) -> io::Result<[Reply; 2]> {
        let _permit = self.acquire(deadline)?;
        if let Some(path) = &self.path {
            return self.http_pair(server, path, name, deadline);
        }
        let [a, b, c, d] = crate::random::bytes()?;
        let id4 = [a, b];
        let mut id6 = [c, d];
        if id4 == id6 {
            id6[1] ^= 1;
        }
        let mut request = Vec::with_capacity((packet::question_len(name) + 2) * 2);
        for (id, kind) in [(id4, packet::A), (id6, packet::AAAA)] {
            let offset = request.len();
            request.extend([0, 0]);
            packet::push_question(&mut request, id, name, kind);
            let len = (request.len() - offset - 2) as u16;
            request[offset..offset + 2].copy_from_slice(&len.to_be_bytes());
        }
        let mut session = self.start(server, &request, deadline)?;
        // RFC 7858 §3.3: replies can arrive in either order. Decode verifies
        // each question's name, type and class as well as its distinct ID.
        let (one, reverse) = read_dot(&mut session.reader, |first| {
            let reverse = first[..2] == id6;
            let (id, kind) = if reverse {
                (id6, packet::AAAA)
            } else {
                (id4, packet::A)
            };
            Ok((packet::decode(first, id, name, kind)?, reverse))
        })?;
        if matches!(one, Reply::Truncated) {
            return Err(invalid());
        }
        remaining(deadline)?;
        let (id, kind) = if reverse {
            (id4, packet::A)
        } else {
            (id6, packet::AAAA)
        };
        let two = read_dot(&mut session.reader, |data| {
            packet::decode(data, id, name, kind)
        })?;
        if matches!(two, Reply::Truncated) {
            return Err(invalid());
        }
        remaining(deadline)?;
        self.finish(session, true)?;
        Ok(if reverse { [two, one] } else { [one, two] })
    }

    fn push_http(&self, out: &mut Vec<u8>, path: &str, port: u16, name: &str, kind: u16) {
        use std::io::Write;
        write!(out, "POST {path} HTTP/1.1\r\nHost: ").unwrap();
        if self.name.contains(':') {
            write!(out, "[{}]", self.name).unwrap();
        } else {
            out.extend(self.name.as_bytes());
        }
        if port != 443 {
            write!(out, ":{port}").unwrap();
        }
        write!(out, "\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message\r\nContent-Length: {}\r\n\r\n",packet::question_len(name)).unwrap();
        packet::push_question(out, [0; 2], name, kind);
    }

    fn http_pair(
        &self,
        server: SocketAddr,
        path: &str,
        name: &str,
        deadline: Instant,
    ) -> io::Result<[Reply; 2]> {
        let mut request = Vec::with_capacity(2 * (160 + path.len() + self.name.len() + name.len()));
        self.push_http(&mut request, path, server.port(), name, packet::A);
        let split = request.len();
        self.push_http(&mut request, path, server.port(), name, packet::AAAA);
        // Pipeline only known read-only DNS questions on a peer that has
        // already accepted persistence. HTTP/1.1 replies must be in order.
        let (first, mut next) = if let Some(mut session) = self.reuse(&request, deadline)? {
            let (a, keep) = http_answer(&mut session, name, packet::A)?;
            remaining(deadline)?;
            if keep && !session.reader.fill_buf()?.is_empty() {
                let (aaaa, keep) = http_answer(&mut session, name, packet::AAAA)?;
                remaining(deadline)?;
                self.finish(session, keep)?;
                self.pool.lock().unwrap().doh_pipelined += 1;
                return Ok([a, aaaa]);
            }
            // No bytes of the second reply arrived. Repeat only that
            // unanswered question once, never a malformed or partial reply.
            self.finish(session, false)?;
            self.pool.lock().unwrap().reconnected += 1;
            (a, self.open(server, &request[split..], deadline)?)
        } else {
            let mut session = self.open(server, &request[..split], deadline)?;
            let (a, keep) = http_answer(&mut session, name, packet::A)?;
            self.finish(session, keep)?;
            (a, self.start(server, &request[split..], deadline)?)
        };
        let (second, keep) = http_answer(&mut next, name, packet::AAAA)?;
        remaining(deadline)?;
        self.finish(next, keep)?;
        Ok([first, second])
    }

    pub fn exchange(
        &self,
        server: SocketAddr,
        id: [u8; 2],
        name: &str,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<Reply> {
        let _permit = self.acquire(deadline)?;
        let mut request = Vec::new();
        if let Some(path) = &self.path {
            request.reserve(160 + path.len() + self.name.len() + name.len());
            self.push_http(&mut request, path, server.port(), name, kind);
        } else {
            request.reserve(packet::question_len(name) + 2);
            request.extend((packet::question_len(name) as u16).to_be_bytes());
            packet::push_question(&mut request, id, name, kind);
        }
        let mut session = self.start(server, &request, deadline)?;
        let (reply, keep) = if self.path.is_some() {
            http_answer(&mut session, name, kind)?
        } else {
            let reply = read_dot(&mut session.reader, |data| {
                packet::decode(data, id, name, kind)
            })?;
            if matches!(reply, Reply::Truncated) {
                return Err(invalid());
            }
            (reply, true)
        };
        remaining(deadline)?;
        self.finish(session, keep)?;
        Ok(reply)
    }

    fn finish(&self, mut session: Session, keep: bool) -> io::Result<()> {
        if !session.reader.buffer().is_empty() {
            return Err(invalid());
        }
        if keep {
            let mut pool = self.pool.lock().unwrap();
            session.since = Instant::now();
            if pool.idle.len() < MAX_IDLE {
                pool.idle.push(session);
            }
        }
        Ok(())
    }
}

fn read_dot<T>(
    stream: &mut impl BufRead,
    decode: impl FnOnce(&[u8]) -> io::Result<T>,
) -> io::Result<T> {
    let mut size = [0; 2];
    stream.read_exact(&mut size)?;
    read_body(stream, u16::from_be_bytes(size) as usize, decode)
}

fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}

fn read_body<T>(
    reader: &mut impl BufRead,
    n: usize,
    decode: impl FnOnce(&[u8]) -> io::Result<T>,
) -> io::Result<T> {
    if !(12..=65535).contains(&n) {
        return Err(invalid());
    }
    // One TLS read often contains the complete response and part of the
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

fn line<'a>(
    reader: &mut impl BufRead,
    budget: &mut usize,
    line: &'a mut String,
) -> io::Result<&'a mut str> {
    line.clear();
    *budget -= reader.take(*budget as u64).read_line(line)?;
    if !line.ends_with("\r\n") {
        return Err(invalid());
    }
    line.truncate(line.len() - 2);
    Ok(line)
}

struct Freshness {
    age: u32,
    max_age: u32,
}

fn http_answer(session: &mut Session, name: &str, kind: u16) -> io::Result<(Reply, bool)> {
    let (mut reply, fresh, keep) = response(&mut session.reader, name, kind)?;
    match &mut reply {
        Reply::Answer(_, ttl) | Reply::Negative(ttl, _) | Reply::Alias(_, ttl) => {
            *ttl = (*ttl).min(fresh.max_age).saturating_sub(fresh.age)
        }
        Reply::Truncated => return Err(invalid()),
        Reply::Failure => (),
    }
    Ok((reply, keep))
}

fn response(
    mut reader: impl BufRead,
    name: &str,
    kind: u16,
) -> io::Result<(Reply, Freshness, bool)> {
    let decode = |body: &[u8]| packet::decode(body, [0; 2], name, kind);
    let mut buf = String::with_capacity(64);
    let mut budget = 16384;
    let status = line(&mut reader, &mut budget, &mut buf)?;
    if !status.starts_with("HTTP/1.1 200 ") {
        return Err(invalid());
    }
    let mut length = None;
    let mut keep = true;
    let mut chunked = false;
    let mut dns = false;
    let mut age = None;
    let mut max_age = u32::MAX;
    loop {
        let header = line(&mut reader, &mut budget, &mut buf)?;
        if header.is_empty() {
            break;
        }
        // All fields and directives consumed here are ASCII case insensitive.
        header.make_ascii_lowercase();
        let (key, value) = header.split_once(':').ok_or_else(invalid)?;
        if !key.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-') || key.is_empty() {
            return Err(invalid());
        }
        let value = value.trim_matches([' ', '\t']);
        match key {
            "content-type" if !dns && value == "application/dns-message" => dns = true,
            "content-length" if length.is_none() && value.bytes().all(|b| b.is_ascii_digit()) => {
                length = Some(value.parse().map_err(|_| invalid())?)
            }
            "transfer-encoding" if !chunked && value == "chunked" => chunked = true,
            "age" if age.is_none() => age = Some(value.parse::<u32>().map_err(|_| invalid())?),
            "connection" => keep &= !value.split(',').any(|k| k.trim() == "close"),
            "cache-control" => {
                for directive in value.split(',') {
                    let directive = directive.trim();
                    let (key, value) = directive.split_once('=').unwrap_or((directive, ""));
                    match key.trim_end() {
                        "no-cache" | "no-store" => max_age = 0,
                        "max-age" => {
                            let value = value.trim();
                            let seconds = value
                                .strip_prefix('"')
                                .and_then(|s| s.strip_suffix('"'))
                                .unwrap_or(value);
                            max_age = max_age.min(seconds.parse::<u32>().unwrap_or(0));
                        }
                        _ => (),
                    }
                }
            }
            "content-type" | "content-length" | "transfer-encoding" | "content-encoding"
            | "age" => return Err(invalid()),
            _ => (),
        }
    }
    if !dns || chunked == length.is_some() {
        return Err(invalid());
    }
    let fresh = Freshness {
        age: age.unwrap_or(0),
        max_age,
    };
    if let Some(n) = length {
        return Ok((read_body(&mut reader, n, decode)?, fresh, keep));
    }
    let mut body = Vec::new();
    loop {
        let size = line(&mut reader, &mut budget, &mut buf)?;
        if !size.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(invalid());
        }
        let n = u16::from_str_radix(size, 16).map_err(|_| invalid())? as usize;
        if n == 0 {
            if body.len() < 12 || !line(&mut reader, &mut budget, &mut buf)?.is_empty() {
                return Err(invalid());
            }
            return Ok((decode(&body)?, fresh, keep));
        }
        let start = body.len();
        if start + n > 65535 {
            return Err(invalid());
        }
        body.resize(start + n, 0);
        reader.read_exact(&mut body[start..])?;
        if !line(&mut reader, &mut budget, &mut buf)?.is_empty() {
            return Err(invalid());
        }
    }
}
