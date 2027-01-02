//! Opt-in stub resolver. A single bounded cache per policy generation, including split DNS.
mod packet;
pub(crate) use packet::{local_question, Question};
mod routes;
mod secure;
use packet::{Reply, A, AAAA};
pub use secure::{DnsTls, TlsStream};
use std::collections::HashMap;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpStream};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

const CAPACITY: usize = 512;
pub(crate) const TIMEOUT: Duration = Duration::from_secs(2);

#[derive(Clone, Copy, Default, Debug)]
pub struct DnsStats {
    pub hits: u64,
    pub misses: u64,
    pub coalesced: u64,
    pub errors: u64,
    pub udp_queries: u64,
    pub tcp_queries: u64,
    pub dot_queries: u64,
    /// Additional queries sent in a single DoT write, separate from connection reuse.
    pub dot_pipelined: u64,
    pub doh_queries: u64,
    pub doh_pipelined: u64,
    pub evictions: u64,
    pub tls_opened: u64,
    pub tls_reused: u64,
    pub tls_reconnected: u64,
    pub tls_idle: usize,
    pub tls_active: usize,
    pub tls_peak: usize,
    pub tls_waits: u64,
    pub entries: usize,
    pub in_flight: usize,
}

#[derive(Clone)]
pub(crate) struct Answer {
    pub ips: Arc<[IpAddr]>,
    pub expires: Instant,
    pub nxdomain: bool,
}

type Flight = OnceLock<Result<Answer, ErrorKind>>;

#[derive(Default)]
struct State {
    records: HashMap<String, Answer>,
    flights: HashMap<String, Arc<Flight>>,
    stats: DnsStats,
}

struct Upstream {
    server: SocketAddr,
    secure: Option<secure::Secure>,
}

// Address family is a query property. It must not split an authenticated pool.
#[derive(Clone, Copy, Default)]
struct Route {
    endpoint: usize,
    kind: Option<u16>,
}

impl Route {
    fn new(endpoint: usize, mode: &str) -> Option<Self> {
        let kind = match mode {
            "A" => Some(A),
            "AAAA" => Some(AAAA),
            "DUAL" => None,
            _ => return None,
        };
        Some(Self { endpoint, kind })
    }
}

impl Upstream {
    pub(crate) fn new(
        server: SocketAddr,
        options: &[&str],
        tls: Option<Arc<dyn DnsTls>>,
    ) -> Option<Self> {
        if server.ip().is_unspecified() || server.ip().is_multicast() || server.port() == 0 {
            return None;
        }
        Some(Self {
            server,
            secure: if options.is_empty() {
                None
            } else {
                Some(secure::Secure::parse(options, tls?)?)
            },
        })
    }

    fn same(&self, other: &Self) -> bool {
        self.server == other.server
            && self.secure.as_ref().map(secure::Secure::identity)
                == other.secure.as_ref().map(secure::Secure::identity)
    }
}

pub struct Resolver {
    pub(crate) sockets: crate::sockets::Sockets,
    upstreams: Vec<Upstream>,
    default: Route,
    routes: routes::Patterns<Route>,
    real: routes::Patterns<()>,
    hosts: HashMap<String, Arc<[IpAddr]>>,
    state: Mutex<State>,
}

impl Resolver {
    pub(crate) fn new(
        server: SocketAddr,
        mode: &str,
        options: &[&str],
        tls: Option<Arc<dyn DnsTls>>,
    ) -> Option<Self> {
        Some(Self {
            sockets: crate::sockets::Sockets::default(),
            default: Route::new(0, mode)?,
            upstreams: vec![Upstream::new(server, options, tls)?],
            routes: routes::Patterns::default(),
            real: routes::Patterns::default(),
            hosts: HashMap::new(),
            state: Mutex::default(),
        })
    }

    pub fn stats(&self) -> DnsStats {
        let state = self.state.lock().unwrap();
        let mut stats = DnsStats {
            entries: state.records.len(),
            in_flight: state.flights.len(),
            ..state.stats
        };
        drop(state);
        for endpoint in &self.upstreams {
            if let Some(secure) = &endpoint.secure {
                secure.stats(&mut stats);
            }
        }
        stats
    }

    pub fn resolve(&self, host: &str) -> io::Result<Arc<[IpAddr]>> {
        let Some(crate::policy::Host::Name(name)) = crate::policy::Host::parse(host) else {
            return Err(ErrorKind::InvalidInput.into());
        };
        Ok(self.lookup(&name)?.ips)
    }

    pub(crate) fn lookup(&self, name: &str) -> io::Result<Answer> {
        found(self.lookup_before(name, Instant::now() + TIMEOUT)?)
    }

    fn fixed(&self, name: &str) -> Option<Answer> {
        self.hosts.get(name).map(|ips| Answer {
            ips: ips.clone(),
            expires: Instant::now() + Duration::from_secs(60),
            nxdomain: false,
        })
    }

    pub(crate) fn cached(&self, name: &str) -> Option<Answer> {
        self.fixed(name)
            .or_else(|| Self::cached_record(&mut self.state.lock().unwrap(), name))
    }

    fn cached_record(state: &mut State, name: &str) -> Option<Answer> {
        let hit = state
            .records
            .get(name)
            .filter(|a| a.expires > Instant::now())?
            .clone();
        state.stats.hits += 1;
        Some(hit)
    }

    pub(crate) fn lookup_before(&self, name: &str, deadline: Instant) -> io::Result<Answer> {
        if let Some(answer) = self.fixed(name) {
            return Ok(answer);
        }
        let mut state = self.state.lock().unwrap();
        if let Some(hit) = Self::cached_record(&mut state, name) {
            return Ok(hit);
        }
        state.records.remove(name);
        let (flight, owner) = if let Some(existing) = state.flights.get(name).cloned() {
            state.stats.coalesced += 1;
            (existing, false)
        } else {
            if state.flights.len() >= CAPACITY {
                return Err(ErrorKind::WouldBlock.into());
            }
            let flight = Arc::new(OnceLock::new());
            state.flights.insert(name.to_owned(), flight.clone());
            state.stats.misses += 1;
            (flight, true)
        };
        drop(state);
        // Unrelated names can resolve while this query is waiting for the network.
        let result = flight
            .get_or_init(|| {
                let route = self.routes.get(name).unwrap_or(self.default);
                Query {
                    upstream: &self.upstreams[route.endpoint],
                    sockets: &self.sockets,
                    state: &self.state,
                }
                .query(name, route.kind, deadline)
                .map_err(|e| e.kind())
            })
            .clone();
        if owner {
            let mut state = self.state.lock().unwrap();
            state.flights.remove(name);
            match &result {
                Ok(answer) if answer.expires > Instant::now() => {
                    if state.records.len() == CAPACITY {
                        let oldest = state
                            .records
                            .iter()
                            .min_by_key(|(_, a)| a.expires)
                            .unwrap()
                            .0
                            .clone();
                        state.records.remove(&oldest);
                        state.stats.evictions += 1;
                    }
                    state.records.insert(name.into(), answer.clone());
                }
                Err(_) => state.stats.errors += 1,
                _ => (),
            }
        }
        Ok(result?)
    }
}

struct Query<'a> {
    sockets: &'a crate::sockets::Sockets,
    upstream: &'a Upstream,
    state: &'a Mutex<State>,
}

impl Query<'_> {
    fn query(&self, name: &str, kind: Option<u16>, deadline: Instant) -> io::Result<Answer> {
        let start = Instant::now();
        let (ips, ttl, nxdomain) = if let Some(kind) = kind {
            self.family(name, kind, deadline)?
        } else {
            let (v4, v6) = if let Some(secure) = &self.upstream.secure {
                {
                    let mut state = self.state.lock().unwrap();
                    if secure.path.is_some() {
                        state.stats.doh_queries += 2;
                    } else {
                        state.stats.dot_queries += 2;
                        state.stats.dot_pipelined += 1;
                    }
                }
                let [a, b] = secure.pair(self.upstream.server, name, deadline)?;
                (self.follow(a, A, deadline), self.follow(b, AAAA, deadline))
            } else {
                std::thread::scope(|scope| {
                    let v6 = std::thread::Builder::new()
                        .name("weave-aaaa".into())
                        .stack_size(256 * 1024)
                        .spawn_scoped(scope, || self.family(name, AAAA, deadline))?;
                    let v4 = self.family(name, A, deadline);
                    Ok::<_, io::Error>((v4, v6.join().unwrap()))
                })?
            };
            match (v4, v6) {
                (Ok((mut a, t, n4)), Ok((b, u, n6))) => {
                    a.extend(b);
                    (a, t.min(u), n4 && n6)
                }
                (Ok((ips, ..)), Err(_)) | (Err(_), Ok((ips, ..))) if !ips.is_empty() => {
                    (ips, 0, false)
                }
                (Err(e), _) | (_, Err(e)) => return Err(e),
            }
        };
        Ok(Answer {
            ips: ips.into(),
            expires: start + Duration::from_secs(ttl.into()),
            nxdomain,
        })
    }

    fn family(
        &self,
        name: &str,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<(Vec<IpAddr>, u32, bool)> {
        self.follow(self.exchange(name, kind, deadline)?, kind, deadline)
    }

    fn follow(
        &self,
        mut reply: Reply,
        kind: u16,
        deadline: Instant,
    ) -> io::Result<(Vec<IpAddr>, u32, bool)> {
        let mut ttl = 3600;
        for depth in 0..=8 {
            match reply {
                Reply::Answer(ips, seconds) => return Ok((ips, ttl.min(seconds), false)),
                Reply::Negative(seconds, nx) => {
                    return Ok((Vec::new(), ttl.min(seconds).min(60), nx))
                }
                Reply::Alias(alias, seconds) if depth < 8 => {
                    ttl = ttl.min(seconds);
                    reply = self.exchange(&alias, kind, deadline)?;
                }
                Reply::Failure => return Err(io::Error::other("DNS upstream error")),
                Reply::Alias(..) | Reply::Truncated => break,
            }
        }
        Err(ErrorKind::InvalidData.into())
    }

    fn exchange(&self, name: &str, kind: u16, deadline: Instant) -> io::Result<Reply> {
        if let Some(secure) = &self.upstream.secure {
            let id = if secure.path.is_some() {
                self.state.lock().unwrap().stats.doh_queries += 1;
                [0, 0]
            } else {
                self.state.lock().unwrap().stats.dot_queries += 1;
                crate::random::bytes()?
            };
            return secure.exchange(self.upstream.server, id, name, kind, deadline);
        }
        let id = crate::random::bytes()?;
        let q = packet::question(id, name, kind);
        let udp = self.sockets.udp(self.upstream.server)?;
        udp.set_write_timeout(Some(remaining(deadline)?))?;
        self.state.lock().unwrap().stats.udp_queries += 1;
        udp.send(&q)?;
        let mut packet = [0; 513];
        loop {
            udp.set_read_timeout(Some(remaining(deadline)?))?;
            let n = udp.recv(&mut packet)?;
            if n < 2 || packet[..2] != id {
                continue;
            }
            if n > 512 {
                return Err(ErrorKind::InvalidData.into());
            }
            let reply = packet::decode(&packet[..n], id, name, kind)?;
            if !matches!(reply, Reply::Truncated) {
                return Ok(reply);
            }
            break;
        }
        self.state.lock().unwrap().stats.tcp_queries += 1;
        let mut tcp = self
            .sockets
            .tcp(self.upstream.server, remaining(deadline)?)?;
        tcp.set_write_timeout(Some(remaining(deadline)?))?;
        let mut framed = (q.len() as u16).to_be_bytes().to_vec();
        framed.extend(q);
        tcp.write_all(&framed)?;
        let mut size = [0; 2];
        read_until(&mut tcp, &mut size, deadline)?;
        let mut data = vec![0; u16::from_be_bytes(size) as usize];
        read_until(&mut tcp, &mut data, deadline)?;
        let reply = packet::decode(&data, id, name, kind)?;
        if matches!(reply, Reply::Truncated) {
            return Err(ErrorKind::InvalidData.into());
        }
        Ok(reply)
    }
}

fn found(answer: Answer) -> io::Result<Answer> {
    if answer.ips.is_empty() {
        Err(ErrorKind::NotFound.into())
    } else {
        Ok(answer)
    }
}

fn remaining(deadline: Instant) -> io::Result<Duration> {
    let left = deadline.saturating_duration_since(Instant::now());
    if left.is_zero() {
        return Err(ErrorKind::TimedOut.into());
    }
    Ok(left)
}

fn read_until(stream: &mut TcpStream, mut data: &mut [u8], deadline: Instant) -> io::Result<()> {
    while !data.is_empty() {
        stream.set_read_timeout(Some(remaining(deadline)?))?;
        let n = stream.read(data)?;
        if n == 0 {
            return Err(ErrorKind::UnexpectedEof.into());
        }
        data = &mut data[n..];
    }
    Ok(())
}
