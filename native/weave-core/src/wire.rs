use crate::policy::{Exit, Host};
use std::io::{self, BufRead, BufReader, ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

pub(crate) const HANDSHAKE: Duration = Duration::from_secs(6);

pub(crate) enum Request {
    Connect(Protocol, Target),
    Associate(Target),
}

#[derive(Clone, PartialEq, Eq)]
pub(crate) struct Target {
    pub host: Host,
    pub port: u16,
}

pub(crate) enum Protocol {
    Socks,
    Http,
}

fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}

// A slow peer must not be able to extend the header deadline one byte at a time.
pub(crate) struct Timed<'a> {
    stream: &'a TcpStream,
    deadline: Instant,
    shared: &'a crate::Shared,
}

impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        loop {
            let mut left = self.deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Err(ErrorKind::TimedOut.into());
            }
            if cfg!(windows) {
                left = left.min(crate::WINDOWS_POLL);
            }
            self.stream.set_read_timeout(Some(left))?;
            match self.stream.read(buf) {
                Err(e) if self.shared.pending_read(&e) => continue,
                result => return result,
            }
        }
    }
}

pub(crate) fn reader<'a>(
    stream: &'a TcpStream,
    shared: &'a crate::Shared,
) -> io::Result<BufReader<Timed<'a>>> {
    stream.set_nodelay(true)?;
    stream.set_write_timeout(Some(HANDSHAKE))?;
    // Most control messages fit in one small read. Longer headers use HEADER_LIMIT.
    Ok(BufReader::with_capacity(
        512,
        Timed {
            stream,
            deadline: Instant::now() + HANDSHAKE,
            shared,
        },
    ))
}

fn bytes<const N: usize>(r: &mut impl Read) -> io::Result<[u8; N]> {
    let mut out = [0; N];
    r.read_exact(&mut out)?;
    Ok(out)
}

fn field(r: &mut impl Read) -> io::Result<Vec<u8>> {
    let mut data = vec![0; bytes::<1>(r)?[0] as usize];
    if data.is_empty() {
        return Err(invalid());
    }
    r.read_exact(&mut data)?;
    Ok(data)
}

pub(crate) fn address(r: &mut impl Read, kind: u8) -> io::Result<Target> {
    let host = match kind {
        1 => Host::Ip(Ipv4Addr::from(bytes::<4>(r)?).into()),
        4 => Host::Ip(Ipv6Addr::from(bytes::<16>(r)?).into()),
        3 => Host::parse(std::str::from_utf8(&field(r)?).map_err(|_| invalid())?)
            .ok_or_else(invalid)?,
        _ => return Err(invalid()),
    };
    Ok(Target {
        host,
        port: u16::from_be_bytes(bytes(r)?),
    })
}

const HEADER_LIMIT: usize = 8192;

fn header(input: &mut impl BufRead, limit: usize) -> io::Result<String> {
    let mut buf = Vec::with_capacity(256);
    let mut input = input.take(limit as u64);
    while !buf.ends_with(b"\r\n\r\n") {
        if input.read_until(b'\n', &mut buf)? == 0 || !buf.ends_with(b"\r\n") {
            return Err(invalid());
        }
    }
    if buf.contains(&0) {
        return Err(invalid());
    }
    String::from_utf8(buf).map_err(|_| invalid())
}

// RFC 9110 CONNECT: interim responses do not establish a tunnel; any final
// 2xx does. All headers share the previous aggregate byte and read deadline.
fn connect_response(input: &mut impl BufRead) -> io::Result<()> {
    let mut remaining = HEADER_LIMIT;
    let mut interim = 0;
    loop {
        let response = header(input, remaining)?;
        remaining -= response.len();
        let mut words = response.lines().next().ok_or_else(invalid)?.split(' ');
        let version = words.next().ok_or_else(invalid)?;
        let code = words.next().ok_or_else(invalid)?.as_bytes();
        if !matches!(version, "HTTP/1.1" | "HTTP/1.0")
            || code.len() != 3
            || !code.iter().all(u8::is_ascii_digit)
        {
            return Err(invalid());
        }
        match code[0] {
            b'2' => return Ok(()),
            b'1' if version == "HTTP/1.1" && code != b"101" && interim < 8 => {
                interim += 1;
            }
            _ => return Err(invalid()),
        }
    }
}

fn connect_request(input: &[u8]) -> io::Result<Target> {
    let header = std::str::from_utf8(input).map_err(|_| invalid())?;
    let mut words = header.lines().next().ok_or_else(invalid)?.split(' ');
    let (Some("CONNECT"), Some(authority), Some("HTTP/1.1" | "HTTP/1.0"), None) =
        (words.next(), words.next(), words.next(), words.next())
    else {
        return Err(invalid());
    };
    let (name, port) = authority.rsplit_once(':').ok_or_else(invalid)?;
    let host = if let Some(inner) = name.strip_prefix('[').and_then(|s| s.strip_suffix(']')) {
        Host::Ip(IpAddr::V6(inner.parse().map_err(|_| invalid())?))
    } else {
        if name.contains(':') {
            return Err(invalid());
        }
        Host::parse(name).ok_or_else(invalid)?
    };
    if !port.bytes().all(|b| b.is_ascii_digit()) {
        return Err(invalid());
    }
    Ok(Target {
        host,
        port: port.parse().map_err(|_| invalid())?,
    })
}

mod inbound;
pub(crate) use inbound::Incoming;

impl Protocol {
    pub(crate) fn reject(&self, mut out: &TcpStream, status: u8) -> io::Result<()> {
        match self {
            Self::Socks => out.write_all(&[5, status, 0, 1, 0, 0, 0, 0, 0, 0]),
            Self::Http if status == 2 => out.write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n"),
            Self::Http => out.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n"),
        }
    }
    pub(crate) fn ready(&self, mut out: &TcpStream, bound: SocketAddr) -> io::Result<()> {
        match self {
            Self::Http => out.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n"),
            Self::Socks => out.write_all(&socks_header(
                [5, 0, 0],
                &Host::Ip(bound.ip()),
                bound.port(),
            )),
        }
    }
}

pub(crate) fn socks_header(prefix: [u8; 3], host: &Host, port: u16) -> Vec<u8> {
    let n = match host {
        Host::Ip(IpAddr::V4(_)) => 10,
        Host::Ip(IpAddr::V6(_)) => 22,
        Host::Name(name) => 7 + name.len(),
    };
    let mut buf = Vec::with_capacity(n);
    buf.extend(prefix);
    match host {
        Host::Ip(IpAddr::V4(v)) => {
            buf.push(1);
            buf.extend(v.octets());
        }
        Host::Ip(IpAddr::V6(v)) => {
            buf.push(4);
            buf.extend(v.octets());
        }
        Host::Name(name) => {
            buf.extend([3, name.len() as u8]);
            buf.extend(name.as_bytes());
        }
    }
    buf.extend(port.to_be_bytes());
    buf
}

pub(crate) fn dial(
    exit: &Exit,
    target: &Target,
    shared: &crate::Shared,
    policy: &crate::Policy,
) -> io::Result<TcpStream> {
    let connect = |addr: SocketAddr| policy.sockets.tcp(addr, HANDSHAKE);
    match exit {
        Exit::Reject => Err(ErrorKind::PermissionDenied.into()),
        Exit::Socks(addr, _) | Exit::Http(addr) => connect(*addr),
        Exit::Direct => match &target.host {
            Host::Ip(ip) => connect(SocketAddr::new(*ip, target.port)),
            Host::Name(name) => {
                let until = Instant::now() + HANDSHAKE;
                let addrs = if let Some(resolver) = policy.resolver() {
                    let answer = resolver.lookup(name)?;
                    let stopping = shared.state.lock().unwrap().stopping;
                    if stopping || !std::ptr::eq(policy, shared.policy.read().unwrap().as_ref()) {
                        return Err(ErrorKind::Interrupted.into());
                    }
                    answer
                        .ips
                        .iter()
                        .map(|ip| SocketAddr::new(*ip, target.port))
                        .collect::<Vec<_>>()
                        .into_iter()
                } else if policy.sockets.protected() {
                    return Err(ErrorKind::PermissionDenied.into());
                } else {
                    (name.as_str(), target.port).to_socket_addrs()?
                };
                let mut last = io::Error::from(ErrorKind::AddrNotAvailable);
                for addr in addrs {
                    let remaining = until.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        return Err(ErrorKind::TimedOut.into());
                    }
                    match policy.sockets.tcp(addr, remaining) {
                        Ok(stream) => return Ok(stream),
                        Err(e) => last = e,
                    }
                }
                Err(last)
            }
        },
    }
}

pub(crate) fn upstream(
    exit: &Exit,
    target: &Target,
    mut stream: &TcpStream,
    shared: &crate::Shared,
) -> io::Result<Vec<u8>> {
    if matches!(exit, Exit::Direct) {
        stream.set_nodelay(true)?;
        return Ok(Vec::new());
    }
    let mut input = reader(stream, shared)?;
    match exit {
        Exit::Socks(_, auth) => {
            socks_request(&mut input, stream, auth.as_ref(), 1, target)?;
        }
        Exit::Http(_) => {
            let authority = match &target.host {
                Host::Ip(ip) => SocketAddr::new(*ip, target.port).to_string(),
                Host::Name(name) => format!("{name}:{}", target.port),
            };
            let request = format!("CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\n\r\n");
            stream.write_all(request.as_bytes())?;
            connect_response(&mut input)?;
        }
        _ => unreachable!(),
    }
    // Data from the peer may be in the very same TCP segment as the reply.
    Ok(input.buffer().to_vec())
}

// Only a fully parsed, assigned upstream protocol reply may retain a specific
// failure status. Malformed/unassigned failures stay generic.
#[derive(Debug)]
struct SocksReplyFailure(u8);

impl std::fmt::Display for SocksReplyFailure {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "SOCKS request refused ({})", self.0)
    }
}
impl std::error::Error for SocksReplyFailure {}

impl Protocol {
    pub(crate) fn backend_failure(&self, out: &TcpStream, error: &io::Error) -> io::Result<()> {
        let status = match self {
            Self::Http => 1, // Preserve existing HTTP 502 on backend failure.
            Self::Socks => error
                .get_ref()
                .and_then(|cause| cause.downcast_ref::<SocksReplyFailure>())
                .map_or(1, |failure| failure.0),
        };
        self.reject(out, status)
    }
}

fn socks_reply(input: &mut impl Read) -> io::Result<Target> {
    let [5, status, 0, kind] = bytes(input)? else {
        return Err(invalid());
    };
    if status > 8 {
        return Err(invalid());
    }
    let bound = address(input, kind)?;
    if status != 0 {
        return Err(io::Error::other(SocksReplyFailure(status)));
    }
    Ok(bound)
}

pub(crate) fn socks_request(
    input: &mut impl Read,
    mut stream: &TcpStream,
    auth: Option<&(String, String)>,
    command: u8,
    target: &Target,
) -> io::Result<Target> {
    let method = if auth.is_some() { 2 } else { 0 };
    stream.write_all(&[5, 1, method])?;
    if bytes::<2>(input)? != [5, method] {
        return Err(invalid());
    }
    if let Some((user, password)) = auth {
        let mut frame = Vec::with_capacity(3 + user.len() + password.len());
        frame.extend([1, user.len() as u8]);
        frame.extend(user.as_bytes());
        frame.push(password.len() as u8);
        frame.extend(password.as_bytes());
        stream.write_all(&frame)?;
        if bytes::<2>(input)? != [1, 0] {
            return Err(ErrorKind::PermissionDenied.into());
        }
    }
    let request = socks_header([5, command, 0], &target.host, target.port);
    stream.write_all(&request)?;
    socks_reply(input)
}

#[cfg(test)]
mod response_tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn connect_status_sequence_preserves_buffered_payload() {
        for response in [
            &b"HTTP/1.1 200 OK\r\n\r\nopaque"[..],
            &b"HTTP/1.0 201 Established\r\n\r\nopaque"[..],
            &b"HTTP/1.1 204 No Content\r\n\r\nopaque"[..],
            &b"HTTP/1.1 103 Early Hints\r\n\r\nHTTP/1.1 200 OK\r\n\r\nopaque"[..],
        ] {
            // Exercise several read boundaries including a one-byte source.
            for capacity in [1, 16, 512] {
                let mut reader = BufReader::with_capacity(capacity, Cursor::new(response));
                connect_response(&mut reader).unwrap();
                let mut tail = Vec::new();
                reader.read_to_end(&mut tail).unwrap();
                assert_eq!(tail, b"opaque");
            }
        }
    }

    #[test]
    fn connect_status_rejects_invalid_or_excessive_response() {
        for response in [
            &b"HTTP/1.1 101 Switching Protocols\r\n\r\n"[..],
            &b"HTTP/1.1 103 Early Hints\r\n\r\n"[..],
            &b"HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"[..],
            &b"HTTP/1.1 302 Found\r\n\r\n"[..],
            &b"HTTP/1.1 20 OK\r\n\r\n"[..],
            &b"HTTP/1.1 2000 OK\r\n\r\n"[..],
            &b"HTTP/1.1 2x0 OK\r\n\r\n"[..],
            &b"HTTP/2 200 OK\r\n\r\n"[..],
            &b"HTTP/1.1 200 OK\n\n"[..],
            &b"HTTP/1.1 200 OK\r\nX: \0\r\n\r\n"[..],
        ] {
            assert!(connect_response(&mut Cursor::new(response)).is_err());
        }
        let mut response = b"HTTP/1.1 103 Hint\r\n\r\n".repeat(9);
        response.extend(b"HTTP/1.1 200 OK\r\n\r\n");
        assert!(connect_response(&mut Cursor::new(response)).is_err());
        for extra in [0, 1] {
            let mut response = b"HTTP/1.1 103 Hint\r\nX: ".to_vec();
            let final_header = b"\r\n\r\nHTTP/1.1 200 OK\r\n\r\n";
            response.resize(HEADER_LIMIT + extra - final_header.len(), b'x');
            response.extend(final_header);
            response.extend(b"opaque");
            let mut r = Cursor::new(response);
            assert_eq!(connect_response(&mut r).is_err(), extra == 1);
            if extra == 0 {
                let mut tail = Vec::new();
                r.read_to_end(&mut tail).unwrap();
                assert_eq!(tail, b"opaque");
            }
        }
    }
}

#[cfg(test)]
mod socks_reply_tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn assigned_address_forms_preserve_bound_port() {
        let v4 = [5, 0, 0, 1, 127, 0, 0, 1, 1, 187];
        let target = socks_reply(&mut Cursor::new(v4)).unwrap();
        assert!(matches!(target.host, Host::Ip(ip) if ip == IpAddr::V4(Ipv4Addr::LOCALHOST)));
        assert_eq!(target.port, 443);
        let mut v6 = vec![5, 0, 0, 4];
        v6.extend(Ipv6Addr::LOCALHOST.octets());
        v6.extend(443u16.to_be_bytes());
        let target = socks_reply(&mut Cursor::new(v6)).unwrap();
        assert!(matches!(target.host, Host::Ip(ip) if ip == IpAddr::V6(Ipv6Addr::LOCALHOST)));
        assert_eq!(target.port, 443);
        let name = b"fixture.test";
        let mut reply = vec![5, 0, 0, 3, name.len() as u8];
        reply.extend(name);
        reply.extend(443u16.to_be_bytes());
        let target = socks_reply(&mut Cursor::new(reply)).unwrap();
        assert!(matches!(target.host, Host::Name(name) if name == "fixture.test"));
        assert_eq!(target.port, 443);
    }

    #[test]
    fn assigned_failures_require_complete_valid_reply() {
        for status in 1..=8 {
            let frame = [5, status, 0, 1, 127, 0, 0, 1, 0, 0];
            let err = match socks_reply(&mut Cursor::new(frame)) {
                Ok(_) => panic!("failure was successful"),
                Err(error) => error,
            };
            assert_eq!(
                err.get_ref()
                    .and_then(|e| e.downcast_ref::<SocksReplyFailure>())
                    .map(|e| e.0),
                Some(status)
            );
            for end in 0..frame.len() {
                let err = match socks_reply(&mut Cursor::new(&frame[..end])) {
                    Ok(_) => panic!("truncated was successful"),
                    Err(error) => error,
                };
                assert!(
                    err.get_ref()
                        .and_then(|e| e.downcast_ref::<SocksReplyFailure>())
                        .is_none()
                );
            }
        }
        for frame in [
            [4, 2, 0, 1, 127, 0, 0, 1, 0, 0],
            [5, 9, 0, 1, 127, 0, 0, 1, 0, 0],
            [5, 2, 1, 1, 127, 0, 0, 1, 0, 0],
            [5, 2, 0, 9, 127, 0, 0, 1, 0, 0],
        ] {
            assert!(socks_reply(&mut Cursor::new(frame)).is_err());
        }
    }
}
