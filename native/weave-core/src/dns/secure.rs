//! DNS framing is shared across hosts. The embedding supplies authenticated TLS.
use super::packet::{self, Reply};
use super::remaining;
use std::io::{self, BufRead, BufReader, ErrorKind, Read};
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Instant;

/// Connect to the numeric endpoint, verify the chain and the supplied DNS name,
/// then write the request. The reader must enforce the same absolute deadline.
/// One connection per exchange. Do not redirect, resolve the name or retry in plaintext.
pub trait DnsTls: Send + Sync {
    fn request(
        &self,
        endpoint: SocketAddr,
        server_name: &str,
        request: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn Read + '_>>;
}

pub(super) struct Secure {
    name: String,
    pub path: Option<String>,
    tls: Arc<dyn DnsTls>,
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
        let crate::policy::Host::Name(name) = crate::policy::Host::parse(name)? else {
            return None;
        };
        if name.contains('_') {
            return None;
        }
        Some(Self { name, path, tls })
    }

    pub fn exchange(
        &self,
        server: SocketAddr,
        id: [u8; 2],
        name: &str,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<Reply> {
        let q = packet::question(id, name, kind);
        let mut request = if let Some(path) = &self.path {
            let host = if server.port() == 443 {
                self.name.clone()
            } else {
                format!("{}:{}", self.name, server.port())
            };
            format!("POST {path} HTTP/1.1\r\nHost: {host}\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",q.len()).into_bytes()
        } else {
            (q.len() as u16).to_be_bytes().to_vec()
        };
        request.extend(q);
        remaining(deadline)?;
        let mut stream = self.tls.request(server, &self.name, &request, deadline)?;
        let (body, age) = if self.path.is_some() {
            response(BufReader::new(stream))?
        } else {
            let mut size = [0; 2];
            stream.read_exact(&mut size)?;
            (
                read_body(&mut stream, u16::from_be_bytes(size) as usize)?,
                0,
            )
        };
        remaining(deadline)?;
        let mut reply = packet::decode(&body, id, name, kind)?;
        match &mut reply {
            Reply::Answer(_, ttl) | Reply::Negative(ttl) | Reply::Alias(_, ttl) => {
                *ttl = ttl.saturating_sub(age)
            }
            Reply::Truncated => return Err(invalid()),
        }
        Ok(reply)
    }
}

fn invalid() -> io::Error {
    ErrorKind::InvalidData.into()
}

fn read_body(reader: &mut impl Read, n: usize) -> io::Result<Vec<u8>> {
    if !(12..=65535).contains(&n) {
        return Err(invalid());
    }
    let mut data = vec![0; n];
    reader.read_exact(&mut data)?;
    Ok(data)
}

fn line(reader: &mut impl BufRead, budget: &mut usize) -> io::Result<String> {
    let mut line = String::new();
    *budget -= reader.take(*budget as u64).read_line(&mut line)?;
    if !line.ends_with("\r\n") {
        return Err(invalid());
    }
    line.truncate(line.len() - 2);
    Ok(line)
}

fn response(mut reader: impl BufRead) -> io::Result<(Vec<u8>, u32)> {
    let mut budget = 16384;
    let status = line(&mut reader, &mut budget)?;
    if !status.starts_with("HTTP/1.1 200 ") {
        return Err(invalid());
    }
    let mut length = None;
    let mut chunked = false;
    let mut dns = false;
    let mut age = None;
    let mut no_cache = false;
    loop {
        let header = line(&mut reader, &mut budget)?;
        if header.is_empty() {
            break;
        }
        let (key, value) = header.split_once(':').ok_or_else(invalid)?;
        if !key.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-') || key.is_empty() {
            return Err(invalid());
        }
        let value = value.trim_matches([' ', '\t']);
        match key.to_ascii_lowercase().as_str() {
            "content-type" if !dns && value.eq_ignore_ascii_case("application/dns-message") => {
                dns = true
            }
            "content-length" if length.is_none() && value.bytes().all(|b| b.is_ascii_digit()) => {
                length = Some(value.parse().map_err(|_| invalid())?)
            }
            "transfer-encoding" if !chunked && value.eq_ignore_ascii_case("chunked") => {
                chunked = true
            }
            "age" if age.is_none() => age = Some(value.parse::<u32>().map_err(|_| invalid())?),
            "cache-control" => {
                for directive in value.split(',') {
                    let directive = directive.trim().to_ascii_lowercase();
                    no_cache |= matches!(directive.as_str(), "no-cache" | "no-store" | "max-age=0");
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
    let age = if no_cache { u32::MAX } else { age.unwrap_or(0) };
    if let Some(n) = length {
        return Ok((read_body(&mut reader, n)?, age));
    }
    let mut body = Vec::new();
    loop {
        let size = line(&mut reader, &mut budget)?;
        if !size.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(invalid());
        }
        let n = u16::from_str_radix(&size, 16).map_err(|_| invalid())? as usize;
        if n == 0 {
            if body.len() < 12 || !line(&mut reader, &mut budget)?.is_empty() {
                return Err(invalid());
            }
            return Ok((body, age));
        }
        let start = body.len();
        if start + n > 65535 {
            return Err(invalid());
        }
        body.resize(start + n, 0);
        reader.read_exact(&mut body[start..])?;
        if !line(&mut reader, &mut budget)?.is_empty() {
            return Err(invalid());
        }
    }
}
