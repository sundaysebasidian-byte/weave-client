//! DNS framing is shared across hosts. The embedding supplies authenticated TLS.
mod batch;
mod http;
use super::packet::{self, Reply};
use super::stream::{self, invalid, read_frame, Pair};
use super::{remaining, Query, IDLE};
use batch::Admission;
use http::http_answer;
use std::io::{self, BufRead, BufReader, ErrorKind, Read};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering::Relaxed};
use std::sync::{Arc, Condvar, Mutex};
use std::time::Instant;

/// Connect to the numeric endpoint, verify the chain and the supplied DNS name or IP,
/// then write the request. The reader must enforce the same absolute deadline.
/// IP identities require a matching iPAddress SAN and no TLS server_name.
/// Do not redirect, resolve the name or retry in plaintext. Only return
/// ConnectionRefused, HostUnreachable or NetworkUnreachable for a failed
/// TCP connect (including a cancelled dial) before starting TLS or
/// transmitting the request.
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

const MAX_ACTIVE: usize = 4;
const MAX_IDLE: usize = MAX_ACTIVE;
struct Session {
    reader: BufReader<Box<dyn TlsStream>>,
    since: Instant,
    header: String,
}
#[derive(Default)]
struct Pool {
    idle: Vec<Session>,
    pending: Vec<batch::Batch>,
    active: usize,
}

#[derive(Default)]
struct Connections {
    pool: Mutex<Pool>,
    available: Condvar,
}

// Answers and counters belong to the requesting policy, even when its
// authenticated stream is subsequently used by a newer generation.
#[derive(Default)]
struct Counters {
    opened: AtomicU64,
    reused: AtomicU64,
    reconnected: AtomicU64,
    alternate_attempts: AtomicU64,
    doh_pipelined: AtomicU64,
    dot_batched: AtomicU64,
    peak: AtomicUsize,
    waits: AtomicU64,
}

pub(super) struct Secure {
    name: String,
    pub path: Option<String>,
    pub(super) tls: Arc<dyn DnsTls>,
    connections: Arc<Connections>,
    generation: u64,
    counters: Counters,
}

// Includes opening, sending and validating. No network or host callbacks run
// with the pool locked. A failed query also wakes the next waiter.
struct Permit<'a>(&'a Secure);

impl Drop for Permit<'_> {
    fn drop(&mut self) {
        self.0.connections.pool.lock().unwrap().active -= 1;
        self.0.connections.available.notify_one();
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
            connections: Arc::default(),
            generation: 0,
            counters: Counters::default(),
        })
    }

    pub fn identity(&self) -> (&str, Option<&str>) {
        (&self.name, self.path.as_deref())
    }

    pub fn trim_memory(&self) {
        // Closing a stream calls back into the host, outside the pool lock.
        let idle = std::mem::take(&mut self.connections.pool.lock().unwrap().idle);
        drop(idle);
    }

    pub fn inherit_connections(&mut self, from: &Self) {
        self.connections = from.connections.clone();
        self.generation = from.generation + 1;
        let active = self.connections.pool.lock().unwrap().active;
        self.counters.peak.store(active, Relaxed);
    }

    pub fn stats(&self, stats: &mut super::DnsStats) {
        let p = self.connections.pool.lock().unwrap();
        let c = &self.counters;
        stats.tls_opened += c.opened.load(Relaxed);
        stats.tls_reused += c.reused.load(Relaxed);
        stats.tls_reconnected += c.reconnected.load(Relaxed);
        stats.tls_alternate_attempts += c.alternate_attempts.load(Relaxed);
        stats.doh_pipelined += c.doh_pipelined.load(Relaxed);
        stats.dot_pipelined += c.dot_batched.load(Relaxed);
        stats.tls_idle += p.idle.len();
        stats.tls_active += p.active;
        stats.tls_peak = stats.tls_peak.max(c.peak.load(Relaxed));
        stats.tls_waits += c.waits.load(Relaxed);
    }

    fn fresh(&self, now: Instant) -> Option<std::sync::MutexGuard<'_, Pool>> {
        loop {
            let mut pool = self.connections.pool.lock().unwrap();
            if pool.idle.first()?.since + IDLE > now {
                return Some(pool);
            }
            let stale = pool.idle.remove(0);
            drop(pool);
            drop(stale);
        }
    }

    pub fn expire(&self, now: Instant) -> Option<Instant> {
        Some(self.fresh(now)?.idle[0].since + IDLE)
    }

    fn take(&self) -> Option<Session> {
        self.fresh(Instant::now())?.idle.pop()
    }

    fn reuse(&self, request: &[u8], deadline: Instant) -> io::Result<Option<Session>> {
        remaining(deadline)?;
        if let Some(mut item) = self.take() {
            let ready = item
                .reader
                .get_mut()
                .send_next(request, deadline)
                .and_then(|_| item.reader.fill_buf().map(|data| !data.is_empty()));
            if stream::reply_started(ready)? {
                self.counters.reused.fetch_add(1, Relaxed);
                return Ok(Some(item));
            }
            self.counters.reconnected.fetch_add(1, Relaxed);
        }
        Ok(None)
    }

    fn start(&self, server: &Query<'_>, request: &[u8], deadline: Instant) -> io::Result<Session> {
        if let Some(s) = self.reuse(request, deadline)? {
            return Ok(s);
        }
        self.open(server, request, deadline)
    }

    fn open(&self, server: &Query<'_>, request: &[u8], deadline: Instant) -> io::Result<Session> {
        let (endpoint, alternate) = server.endpoints(&self.name, deadline)?;
        let connect = |addr| {
            remaining(deadline)?;
            self.tls.request(addr, &self.name, request, deadline)
        };
        let stream = match (connect(endpoint), alternate) {
            (Err(e), Some(addr))
                if matches!(
                    e.kind(),
                    ErrorKind::ConnectionRefused
                        | ErrorKind::HostUnreachable
                        | ErrorKind::NetworkUnreachable
                ) =>
            {
                self.counters.alternate_attempts.fetch_add(1, Relaxed);
                connect(addr)?
            }
            (result, _) => result?,
        };
        self.counters.opened.fetch_add(1, Relaxed);
        Ok(Session {
            reader: BufReader::with_capacity(2048, stream),
            since: Instant::now(),
            header: String::new(),
        })
    }

    pub fn pair(
        &self,
        server: &Query<'_>,
        name: &str,
        deadline: Instant,
    ) -> io::Result<[Reply; 2]> {
        let _permit = match self.acquire(server, name, None, deadline)? {
            Admission::Single(permit) => permit,
            Admission::Batched((a, b)) => return Ok([a, b.unwrap()]),
        };
        if let Some(path) = &self.path {
            let mut replies = [Reply::Failure, Reply::Failure];
            self.http_questions(
                server,
                path,
                &[(name, packet::A), (name, packet::AAAA)],
                deadline,
                &mut replies,
            )?;
            return Ok(replies);
        }
        let pair = Pair::new(name)?;
        let mut session = self.start(server, &pair.request, deadline)?;
        let replies = pair.read(&mut session.reader, deadline)?;
        self.finish(session, true)?;
        Ok(replies)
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

    fn http_questions(
        &self,
        server: &Query<'_>,
        path: &str,
        questions: &[(&str, u16)],
        deadline: Instant,
        replies: &mut [Reply],
    ) -> io::Result<()> {
        let base = 160 + path.len() + self.name.len();
        let mut request = Vec::with_capacity(questions.iter().map(|q| base + q.0.len()).sum());
        let mut offsets = [0; 2 * batch::MAX_NAMES + 1];
        for (i, &(name, kind)) in questions.iter().enumerate() {
            self.push_http(&mut request, path, server.port(), name, kind);
            offsets[i + 1] = request.len();
        }
        // RFC 9112 §9.3.2. Only known read-only DNS questions on a peer that
        // already accepted persistence. Match each ordered reply before use.
        let mut answered = 0;
        let mut warm = self.reuse(&request, deadline)?;
        if warm.is_none() && questions.len() > 2 {
            // One complete reply establishes persistence. The rest of this
            // already queued group can then share a write, even on a cold start.
            let mut session = self.open(server, &request[..offsets[1]], deadline)?;
            let (name, kind) = questions[0];
            let (reply, keep) = http_answer(&mut session, name, kind)?;
            remaining(deadline)?;
            self.finish(session, keep)?;
            replies[0] = reply;
            answered = 1;
            if keep {
                warm = self.reuse(&request[offsets[1]..], deadline)?;
            }
        }
        if let Some(mut session) = warm {
            let mut keep = true;
            let first = answered;
            for (i, &(name, kind)) in questions.iter().enumerate().skip(first) {
                if i != first
                    && (!keep
                        || !stream::reply_started(
                            session.reader.fill_buf().map(|b| !b.is_empty()),
                        )?)
                {
                    keep = false;
                    break;
                }
                (replies[i], keep) = http_answer(&mut session, name, kind)?;
                remaining(deadline)?;
                answered += 1;
            }
            self.finish(session, keep)?;
            self.counters
                .doh_pipelined
                .fetch_add((answered - first - 1) as u64, Relaxed);
            if answered == questions.len() {
                return Ok(());
            }
            self.counters.reconnected.fetch_add(1, Relaxed);
        }
        // Cold peer or a clean boundary before an unanswered request. Start
        // with just that request. Never repeat a partial or malformed reply.
        for i in answered..questions.len() {
            let data = &request[offsets[i]..offsets[i + 1]];
            let mut session = if i == answered {
                self.open(server, data, deadline)?
            } else {
                self.start(server, data, deadline)?
            };
            let (name, kind) = questions[i];
            let (reply, keep) = http_answer(&mut session, name, kind)?;
            remaining(deadline)?;
            self.finish(session, keep)?;
            replies[i] = reply;
        }
        Ok(())
    }
    pub fn exchange(
        &self,
        server: &Query<'_>,
        id: [u8; 2],
        name: &str,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<Reply> {
        let _permit = match self.acquire(server, name, Some(kind), deadline)? {
            Admission::Single(permit) => permit,
            Admission::Batched((reply, _)) => return Ok(reply),
        };
        let mut request = Vec::new();
        if let Some(path) = &self.path {
            request.reserve(160 + path.len() + self.name.len() + name.len());
            self.push_http(&mut request, path, server.port(), name, kind);
        } else {
            stream::push(&mut request, id, name, kind);
        }
        let mut session = self.start(server, &request, deadline)?;
        let (reply, keep) = if self.path.is_some() {
            http_answer(&mut session, name, kind)?
        } else {
            (
                stream::read_reply(&mut session.reader, id, name, kind)?,
                true,
            )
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
            let mut pool = self.connections.pool.lock().unwrap();
            session.since = Instant::now();
            if pool.idle.len() < MAX_IDLE {
                pool.idle.push(session);
            }
        }
        Ok(())
    }
}
