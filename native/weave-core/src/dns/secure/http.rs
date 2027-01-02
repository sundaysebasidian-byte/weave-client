//! Bounded HTTP/1.1 framing for persistent DNS connections.
use super::{invalid, packet, stream::read_body, Reply, Session};
use std::io::{self, BufRead, Read};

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
    if line.bytes().any(|b| b.is_ascii_control() && b != b'\t') {
        return Err(invalid());
    }
    Ok(line)
}

fn token(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b"!#$%&'*+-.^_\x60|~".contains(&b)
}

fn field(header: &mut str) -> io::Result<(&str, &str)> {
    // All fields and directives consumed here are ASCII case insensitive.
    header.make_ascii_lowercase();
    let (key, value) = header.split_once(':').ok_or_else(invalid)?;
    if key.is_empty() || !key.bytes().all(token) {
        return Err(invalid());
    }
    Ok((key, value.trim_matches([' ', '\t'])))
}

fn take_token(input: &str) -> io::Result<&str> {
    let size = input.bytes().take_while(|&b| token(b)).count();
    if size == 0 {
        return Err(invalid());
    }
    Ok(&input[size..])
}

fn quoted(value: &str) -> io::Result<&str> {
    let mut bytes = value.bytes().enumerate();
    while let Some((i, b)) = bytes.next() {
        match b {
            b'"' => return Ok(&value[i + 1..]),
            b'\\' => {
                bytes.next();
            }
            _ => (),
        }
    }
    Err(invalid())
}

// RFC 9112 §7.1.1. Ignore extensions after checking token/quoted-string syntax.
fn chunk_size(line: &str) -> io::Result<usize> {
    let digits = line.bytes().take_while(u8::is_ascii_hexdigit).count();
    let n = u16::from_str_radix(&line[..digits], 16).map_err(|_| invalid())?;
    let mut rest = &line[digits..];
    let ws = [' ', '\t'];
    while !rest.is_empty() {
        let key = rest
            .trim_start_matches(ws)
            .strip_prefix(';')
            .ok_or_else(invalid)?;
        rest = take_token(key.trim_start_matches(ws))?;
        if let Some(value) = rest.trim_start_matches(ws).strip_prefix('=') {
            let value = value.trim_start_matches(ws);
            rest = match value.strip_prefix('"') {
                Some(text) => quoted(text)?,
                None => take_token(value)?,
            };
        }
    }
    Ok(n.into())
}

fn trailers(reader: &mut impl BufRead, budget: &mut usize, buf: &mut String) -> io::Result<()> {
    loop {
        let trailer = line(reader, budget, buf)?;
        if trailer.is_empty() {
            return Ok(());
        }
        let (key, _) = field(trailer)?;
        if key.starts_with("content-")
            || matches!(
                key,
                "host"
                    | "connection"
                    | "transfer-encoding"
                    | "upgrade"
                    | "trailer"
                    | "te"
                    | "age"
                    | "cache-control"
                    | "expires"
                    | "vary"
            )
        {
            return Err(invalid());
        }
    }
}

fn closes(value: &str) -> bool {
    value.split(',').any(|k| k.trim() == "close")
}

struct Freshness {
    age: u32,
    max_age: u32,
}

pub(super) fn http_answer(
    session: &mut Session,
    name: &str,
    kind: u16,
) -> io::Result<(Reply, bool)> {
    let (mut reply, fresh, keep) = response(&mut session.reader, name, kind, &mut session.header)?;
    if session.header.capacity() > 512 {
        session.header = String::new();
    }
    match &mut reply {
        Reply::Answer(_, ttl)
        | Reply::Records(_, ttl)
        | Reply::Negative(ttl, _)
        | Reply::Alias(_, ttl) => *ttl = (*ttl).min(fresh.max_age).saturating_sub(fresh.age),
        Reply::Truncated => return Err(invalid()),
        Reply::Failure => (),
    }
    Ok((reply, keep))
}

fn response(
    mut reader: impl BufRead,
    name: &str,
    kind: u16,
    buf: &mut String,
) -> io::Result<(Reply, Freshness, bool)> {
    let decode = |body: &[u8]| packet::decode(body, [0; 2], name, kind);
    buf.clear();
    buf.reserve(64);
    // A single budget covers the entire response, even across Early Hints.
    let mut budget = 16384;
    let mut keep = true;
    loop {
        let status = line(&mut reader, &mut budget, buf)?;
        let (code, _) = status
            .strip_prefix("HTTP/1.1 ")
            .and_then(|s| s.split_once(' '))
            .ok_or_else(invalid)?;
        if code.len() != 3 || !code.bytes().all(|b| b.is_ascii_digit()) {
            return Err(invalid());
        }
        if code.starts_with('2') && !matches!(code, "204" | "205" | "206") {
            break;
        }
        if !code.starts_with('1') || code == "101" {
            return Err(invalid());
        }
        loop {
            let header = line(&mut reader, &mut budget, buf)?;
            if header.is_empty() {
                break;
            }
            match field(header)? {
                ("content-length" | "transfer-encoding" | "upgrade", _) => return Err(invalid()),
                ("connection", value) => keep &= !closes(value),
                _ => (),
            }
        }
    }
    let mut length = None;
    let mut chunked = false;
    let mut dns = false;
    let mut age = None;
    let mut max_age = u32::MAX;
    loop {
        let header = line(&mut reader, &mut budget, buf)?;
        if header.is_empty() {
            break;
        }
        let (key, value) = field(header)?;
        match key {
            "content-type" if !dns && value == "application/dns-message" => dns = true,
            "content-length" if length.is_none() && value.bytes().all(|b| b.is_ascii_digit()) => {
                length = Some(value.parse().map_err(|_| invalid())?)
            }
            "transfer-encoding" if !chunked && value == "chunked" => chunked = true,
            "age" if age.is_none() => age = Some(value.parse::<u32>().map_err(|_| invalid())?),
            "connection" => keep &= !closes(value),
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
            | "content-range" | "upgrade" | "age" => return Err(invalid()),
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
        let n = chunk_size(line(&mut reader, &mut budget, buf)?)?;
        if n == 0 {
            if body.len() < 12 {
                return Err(invalid());
            }
            trailers(&mut reader, &mut budget, buf)?;
            return Ok((decode(&body)?, fresh, keep));
        }
        let start = body.len();
        if start + n > 65535 {
            return Err(invalid());
        }
        body.resize(start + n, 0);
        reader.read_exact(&mut body[start..])?;
        if !line(&mut reader, &mut budget, buf)?.is_empty() {
            return Err(invalid());
        }
    }
}
