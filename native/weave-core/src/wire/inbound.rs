//! Incremental loopback handshakes. No worker or remote socket is reserved
//! until the entire command is available.
use super::{address, connect_request, invalid, Protocol, Request, HEADER_LIMIT};
use std::io::{self, ErrorKind, Read, Write};
use std::net::TcpStream;

const BAD_REQUEST: &[u8] = b"HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n";

#[derive(Default)]
enum Phase {
    #[default]
    Start,
    Method(usize),
    Command,
}

#[derive(Default)]
pub(crate) struct Incoming {
    phase: Phase,
    data: Vec<u8>,
}

impl Incoming {
    pub fn writing(&self) -> bool {
        matches!(self.phase, Phase::Method(_))
    }

    pub fn advance(&mut self, mut socket: &TcpStream) -> io::Result<Option<(Request, Vec<u8>)>> {
        loop {
            if let Phase::Method(sent) = &mut self.phase {
                match socket.write(&[5, 0][*sent..]) {
                    Ok(0) => return Err(ErrorKind::WriteZero.into()),
                    Ok(n) => *sent += n,
                    Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(None),
                    Err(e) => return Err(e),
                }
                if *sent == 2 {
                    self.phase = Phase::Command;
                    if let Some(request) = self.command(socket)? {
                        return Ok(Some(request));
                    }
                }
                continue;
            }
            let mut buffer = [0; 512];
            let limit = buffer.len().min(HEADER_LIMIT - self.data.len());
            let n = match socket.read(&mut buffer[..limit]) {
                Ok(0) => {
                    if matches!(self.phase, Phase::Start)
                        && self.data.first().is_some_and(|b| *b != 5)
                    {
                        socket.write_all(BAD_REQUEST)?;
                    } else if matches!(self.phase, Phase::Command) && self.data.len() >= 4 {
                        Protocol::Socks.reject(socket, 8)?;
                    }
                    return Err(ErrorKind::UnexpectedEof.into());
                }
                Ok(n) => n,
                Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(None),
                Err(e) => return Err(e),
            };
            let previous = self.data.len();
            self.data.extend_from_slice(&buffer[..n]);
            if matches!(self.phase, Phase::Command) {
                if let Some(request) = self.command(socket)? {
                    return Ok(Some(request));
                }
            } else if self.data[0] == 5 {
                if self.data.len() < 2 {
                    continue;
                }
                let end = 2 + usize::from(self.data[1]);
                if self.data.len() < end {
                    continue;
                }
                if !self.data[2..end].contains(&0) {
                    socket.write_all(&[5, 255])?;
                    return Err(invalid());
                }
                self.data.drain(..end);
                self.phase = Phase::Method(0);
            } else {
                match self.http(previous) {
                    Ok(None) => continue,
                    Ok(request) => return Ok(request),
                    Err(e) => {
                        socket.write_all(BAD_REQUEST)?;
                        return Err(e);
                    }
                }
            }
        }
    }

    fn http(&self, previous: usize) -> io::Result<Option<(Request, Vec<u8>)>> {
        // Scan each header byte once. Bytes after the terminator are opaque.
        for i in previous..self.data.len() {
            match self.data[i] {
                0 => return Err(invalid()),
                b'\n' if i == 0 || self.data[i - 1] != b'\r' => return Err(invalid()),
                b'\n' if i >= 3 && &self.data[i - 3..=i] == b"\r\n\r\n" => {
                    let target = connect_request(&self.data[..=i])?;
                    if target.port == 0 {
                        return Err(invalid());
                    }
                    return Ok(Some((
                        Request::Connect(Protocol::Http, target),
                        self.data[i + 1..].to_vec(),
                    )));
                }
                _ => (),
            }
        }
        if self.data.len() == HEADER_LIMIT {
            return Err(invalid());
        }
        Ok(None)
    }

    fn command(&self, socket: &TcpStream) -> io::Result<Option<(Request, Vec<u8>)>> {
        let [version, command, reserved, kind, rest @ ..] = self.data.as_slice() else {
            return Ok(None);
        };
        if *version != 5 || *reserved != 0 || !matches!(command, 1 | 3) {
            Protocol::Socks.reject(socket, 7)?;
            return Err(invalid());
        }
        // Wait for the complete name and port before allocating a name.
        if *kind == 3
            && rest
                .first()
                .is_some_and(|n| *n != 0 && rest.len() < 3 + *n as usize)
        {
            return Ok(None);
        }
        let mut data = rest;
        match address(&mut data, *kind) {
            Ok(target) if *command == 3 => Ok(Some((Request::Associate(target), data.to_vec()))),
            Ok(target) if target.port != 0 => Ok(Some((
                Request::Connect(Protocol::Socks, target),
                data.to_vec(),
            ))),
            Err(e) if e.kind() == ErrorKind::UnexpectedEof => Ok(None),
            _ => {
                Protocol::Socks.reject(socket, 8)?;
                Err(invalid())
            }
        }
    }
}
