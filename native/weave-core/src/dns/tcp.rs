//! Explicit TCP-only upstreams and same-server retries for truncated UDP.
use super::{remaining, stream, Query, Reply};
use std::io::{self, BufRead, BufReader, ErrorKind, Read, Write};
use std::net::TcpStream;
use std::sync::Mutex;
use std::time::Instant;

struct Connection {
    socket: TcpStream,
    deadline: Instant,
}

impl Read for Connection {
    fn read(&mut self, bytes: &mut [u8]) -> io::Result<usize> {
        self.socket
            .set_read_timeout(Some(remaining(self.deadline)?))?;
        self.socket.read(bytes)
    }
}

impl Connection {
    fn resume(&mut self, request: &[u8], deadline: Instant) -> io::Result<()> {
        // An idle close can surface as InvalidInput on macOS. Check for
        // EOF first instead of treating arbitrary input errors as disconnects.
        self.socket.set_nonblocking(true)?;
        match self.socket.peek(&mut [0]) {
            Ok(0) => return Err(ErrorKind::UnexpectedEof.into()),
            Ok(_) => return Err(stream::invalid()),
            Err(e) if e.kind() == ErrorKind::WouldBlock => (),
            Err(e) => return Err(e),
        }
        self.socket.set_nonblocking(false)?;
        self.send(request, deadline)
    }

    fn send(&mut self, mut data: &[u8], deadline: Instant) -> io::Result<()> {
        self.deadline = deadline;
        while !data.is_empty() {
            self.socket.set_write_timeout(Some(remaining(deadline)?))?;
            let n = self.socket.write(data)?;
            if n == 0 {
                return Err(ErrorKind::WriteZero.into());
            }
            data = &data[n..];
        }
        Ok(())
    }
}

type Reader = BufReader<Connection>;

#[derive(Default)]
pub(super) struct Idle(Mutex<Option<(Instant, Reader)>>);

impl Idle {
    pub fn trim(&self) {
        self.0.lock().unwrap().take();
    }

    pub fn expire(&self, now: Instant) -> Option<Instant> {
        let mut slot = self.0.lock().unwrap();
        let next = slot.as_ref()?.0 + super::IDLE;
        if next > now {
            return Some(next);
        }
        let stale = slot.take();
        drop(slot);
        drop(stale);
        None
    }

    fn take(&self) -> Option<Reader> {
        self.0
            .lock()
            .unwrap()
            .take()
            .filter(|(at, _)| at.elapsed() < super::IDLE)
            .map(|(_, reader)| reader)
    }
}

impl Query<'_> {
    pub(super) fn tcp_pair(
        &self,
        idle: &Idle,
        name: &str,
        deadline: Instant,
    ) -> io::Result<[Reply; 2]> {
        let pair = stream::Pair::new(name)?;
        {
            let mut state = self.resolver.state.lock().unwrap();
            state.stats.tcp_queries += 2;
            state.stats.tcp_pipelined += 1;
        }
        self.transaction(Some(idle), &pair.request, deadline, |reader| {
            pair.read(reader, deadline)
        })
    }

    pub(super) fn tcp_query(
        &self,
        idle: Option<&Idle>,
        id: [u8; 2],
        name: &str,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<Reply> {
        let mut request = Vec::new();
        stream::push(&mut request, id, name, kind);
        self.resolver.state.lock().unwrap().stats.tcp_queries += 1;
        self.transaction(idle, &request, deadline, |reader| {
            stream::read_reply(reader, id, name, kind)
        })
    }

    fn transaction<T>(
        &self,
        idle: Option<&Idle>,
        request: &[u8],
        deadline: Instant,
        decode: impl FnOnce(&mut Reader) -> io::Result<T>,
    ) -> io::Result<T> {
        let mut stream = None;
        if let Some(mut reader) = idle.and_then(Idle::take) {
            let ready = reader
                .get_mut()
                .resume(request, deadline)
                .and_then(|()| reader.fill_buf().map(|data| !data.is_empty()));
            if stream::reply_started(ready)? {
                self.resolver.state.lock().unwrap().stats.tcp_reused += 1;
                stream = Some(reader);
            }
        }
        let mut reader = if let Some(reader) = stream {
            reader
        } else {
            let socket = self
                .resolver
                .sockets
                .tcp(self.upstream.server.numeric(), remaining(deadline)?)?;
            socket.set_nodelay(true)?;
            self.resolver.state.lock().unwrap().stats.tcp_opened += 1;
            let mut connection = Connection { socket, deadline };
            connection.send(request, deadline)?;
            BufReader::with_capacity(2048, connection)
        };
        let value = decode(&mut reader)?;
        if !reader.buffer().is_empty() {
            return Err(stream::invalid());
        }
        remaining(deadline)?;
        if let Some(idle) = idle {
            *idle.0.lock().unwrap() = Some((Instant::now(), reader));
        }
        Ok(value)
    }
}
