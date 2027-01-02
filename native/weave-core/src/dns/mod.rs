//! Opt-in stub resolver. A single bounded cache per policy generation, including split DNS.
mod cache;
mod endpoint;
use endpoint::Server;
mod packet;
use cache::State;
pub(crate) use packet::records::{supported as record_kind, RecordAnswer};
pub(crate) use packet::{local_question, push_name, Question};
mod routes;
mod secure;
mod stream;
mod tcp;
use packet::{Reply, A, AAAA};
pub use secure::{DnsTls, TlsStream};
use std::collections::HashMap;
use std::io::{self, ErrorKind};
use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, Condvar, Mutex, OnceLock};
use std::time::{Duration, Instant};

const CAPACITY: usize = 512;
pub(crate) const IDLE: Duration = Duration::from_secs(15);
pub(crate) const TIMEOUT: Duration = Duration::from_secs(2);

#[derive(Clone, Copy, Default, Debug)]
pub struct DnsStats {
    pub hits: u64,
    pub misses: u64,
    pub coalesced: u64,
    pub errors: u64,
    pub udp_queries: u64,
    pub tcp_queries: u64,
    pub tcp_opened: u64,
    pub tcp_reused: u64,
    pub tcp_pipelined: u64,
    pub dot_queries: u64,
    /// Additional queries sent in a single DoT write, separate from connection reuse.
    pub dot_pipelined: u64,
    pub doh_queries: u64,
    pub doh_pipelined: u64,
    pub evictions: u64,
    pub expired: u64,
    pub tls_opened: u64,
    pub tls_reused: u64,
    pub tls_reconnected: u64,
    pub tls_alternate_attempts: u64,
    pub tls_idle: usize,
    pub tls_active: usize,
    pub tls_peak: usize,
    pub tls_waits: u64,
    pub entries: usize,
    pub in_flight: usize,
}

// The route fixes the address families, so A and AAAA share a flight.
// Other record types must never share an answer just because the names match.
#[derive(Clone, PartialEq, Eq, Hash)]
pub(crate) struct LocalKey {
    pub name: String,
    pub record: Option<u16>,
}

pub(crate) enum LocalAnswer {
    Addresses(Answer),
    Records(Arc<RecordAnswer>),
}

#[derive(Clone)]
pub(crate) struct Answer {
    pub ips: Arc<[IpAddr]>,
    pub expires: Instant,
    pub nxdomain: bool,
}

#[derive(Default)]
struct Flight {
    ready: Condvar,
    result: OnceLock<Result<Answer, ErrorKind>>,
}

struct Upstream {
    server: Server,
    protocol: Protocol,
}

enum Protocol {
    Udp,
    Tcp(tcp::Idle),
    Encrypted(Box<secure::Secure>),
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
    fn same(&self, other: &Self) -> bool {
        self.server == other.server
            && match (&self.protocol, &other.protocol) {
                (Protocol::Udp, Protocol::Udp) | (Protocol::Tcp(_), Protocol::Tcp(_)) => true,
                (Protocol::Encrypted(a), Protocol::Encrypted(b)) => a.identity() == b.identity(),
                _ => false,
            }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum AddressMode {
    FakeIp,
    RedirHost,
}

pub struct Resolver {
    pub(crate) sockets: crate::sockets::Sockets,
    listener: Option<(crate::ready::Waker, Arc<AtomicBool>)>,
    upstreams: Vec<Upstream>,
    bootstrap: Option<Box<Resolver>>,
    default: Route,
    routes: routes::Patterns<Route>,
    mode: Option<AddressMode>,
    real: routes::Patterns<()>,
    hosts: HashMap<String, Arc<[IpAddr]>>,
    state: Mutex<State>,
}

impl Resolver {
    pub(crate) fn new(
        server: &str,
        mode: &str,
        options: &[&str],
        tls: Option<Arc<dyn DnsTls>>,
        bootstrap: Option<Box<Self>>,
    ) -> Option<Self> {
        Some(Self {
            sockets: crate::sockets::Sockets::default(),
            listener: None,
            default: Route::new(0, mode)?,
            upstreams: vec![Upstream::parse(server, options, tls, bootstrap.is_some())?],
            bootstrap,
            routes: routes::Patterns::default(),
            mode: None,
            real: routes::Patterns::default(),
            hosts: HashMap::new(),
            state: Mutex::default(),
        })
    }

    pub(crate) fn install_sockets(&mut self, sockets: crate::sockets::Sockets) {
        if let Some(bootstrap) = &mut self.bootstrap {
            bootstrap.sockets = sockets.clone();
        }
        self.sockets = sockets;
    }

    pub fn bootstrap_stats(&self) -> Option<DnsStats> {
        self.bootstrap.as_ref().map(|resolver| resolver.stats())
    }

    pub(crate) fn provider(&self) -> Option<Arc<dyn DnsTls>> {
        self.upstreams
            .iter()
            .find_map(|u| match &u.protocol {
                Protocol::Encrypted(s) => Some(s.tls.clone()),
                _ => None,
            })
            .or_else(|| self.bootstrap.as_ref()?.provider())
    }

    pub(crate) fn inherit_connections(&mut self, from: &Self) {
        // A checked-out connection may be returned after the listener starts
        // watching the replacement resolver. Both publishers need the same flag.
        if self.has_streams() {
            self.listener.clone_from(&from.listener);
        }
        let bootstrap_unchanged = match (&mut self.bootstrap, &from.bootstrap) {
            (Some(new), Some(old))
                if new.default.kind == old.default.kind
                    && new.upstreams[0].same(&old.upstreams[0]) =>
            {
                new.inherit_connections(old);
                true
            }
            _ => false,
        };
        for next in &mut self.upstreams {
            if matches!(next.server, Server::Named(_)) && !bootstrap_unchanged {
                continue;
            }
            if let Some(previous) = from.upstreams.iter().find(|old| old.same(next)) {
                if let (Protocol::Encrypted(new), Protocol::Encrypted(old)) =
                    (&mut next.protocol, &previous.protocol)
                {
                    new.inherit_connections(old);
                }
            }
        }
    }

    pub(crate) fn watch_idle(&mut self, wake: &crate::ready::Waker) {
        if self.listener.is_none() && self.has_streams() {
            self.listener = Some((wake.clone(), Arc::default()));
        }
    }

    pub(crate) fn has_streams(&self) -> bool {
        self.upstreams
            .iter()
            .any(|u| !matches!(u.protocol, Protocol::Udp))
            || self.bootstrap.as_ref().is_some_and(|r| r.has_streams())
    }

    /// Only discard unused connections. A stream leased to a query is
    /// outside these pools, even while its TLS handshake is in progress.
    pub(crate) fn expire_idle(&self, now: Instant) -> Option<Instant> {
        if let Some((_, scheduled)) = &self.listener {
            // Rearm before scanning. A connection returned during the scan
            // must wake the listener even if its endpoint was already visited.
            scheduled.store(false, Relaxed);
        }
        let next = self
            .upstreams
            .iter()
            .filter_map(|endpoint| match &endpoint.protocol {
                Protocol::Encrypted(secure) => secure.expire(now),
                Protocol::Tcp(idle) => idle.expire(now),
                Protocol::Udp => None,
            })
            .chain(self.bootstrap.as_ref().and_then(|r| r.expire_idle(now)))
            .min();
        if let (Some(_), Some((_, scheduled))) = (next, &self.listener) {
            scheduled.store(true, Relaxed);
        }
        next
    }

    /// Release cached answers and idle streams on a host memory warning.
    /// Static host overrides, active queries and counters survive.
    pub fn trim_memory(&self) {
        self.state.lock().unwrap().trim_memory();
        if let Some(bootstrap) = &self.bootstrap {
            bootstrap.trim_memory();
        }
        for upstream in &self.upstreams {
            match &upstream.protocol {
                Protocol::Encrypted(secure) => secure.trim_memory(),
                Protocol::Tcp(idle) => idle.trim(),
                Protocol::Udp => (),
            }
        }
    }

    pub fn stats(&self) -> DnsStats {
        let mut state = self.state.lock().unwrap();
        let mut stats = DnsStats {
            entries: state.entries(Instant::now()),
            in_flight: state.flights.len() + state.record_flights,
            ..state.stats
        };
        drop(state);
        for endpoint in &self.upstreams {
            if let Protocol::Encrypted(secure) = &endpoint.protocol {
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
            .or_else(|| self.state.lock().unwrap().get(name, Instant::now()))
    }

    pub(crate) fn local_records(&self, name: &str) -> bool {
        !self.hosts.contains_key(name) && self.real_address(name)
    }

    pub(crate) fn cached_local(&self, key: &LocalKey, now: Instant) -> Option<LocalAnswer> {
        if key.record.is_none() {
            return self.cached(&key.name).map(LocalAnswer::Addresses);
        }
        self.state
            .lock()
            .unwrap()
            .record(key, now)
            .map(LocalAnswer::Records)
    }

    pub(crate) fn local(&self, key: &LocalKey, deadline: Instant) -> io::Result<LocalAnswer> {
        let Some(kind) = key.record else {
            return self
                .lookup_before(&key.name, deadline)
                .map(LocalAnswer::Addresses);
        };
        let mut state = self.state.lock().unwrap();
        state.stats.misses += 1;
        state.record_flights += 1;
        drop(state);
        let route = self.routes.get(&key.name).unwrap_or(self.default);
        let query = Query {
            upstream: &self.upstreams[route.endpoint],
            resolver: self,
        };
        let start = Instant::now();
        let result = query
            .exchange(&key.name, kind, deadline)
            .and_then(|first| query.records(&key.name, kind, first, start, deadline));
        self.publish_record(key, result)
    }

    fn publish_record(
        &self,
        key: &LocalKey,
        result: io::Result<RecordAnswer>,
    ) -> io::Result<LocalAnswer> {
        let mut state = self.state.lock().unwrap();
        state.record_flights -= 1;
        match result {
            Ok(answer) => {
                let answer = Arc::new(answer);
                state.store_record(key, &answer, Instant::now());
                Ok(LocalAnswer::Records(answer))
            }
            Err(error) => {
                state.stats.errors += 1;
                Err(error)
            }
        }
    }

    pub(crate) fn lookup_before(&self, name: &str, deadline: Instant) -> io::Result<Answer> {
        if let Some(answer) = self.fixed(name) {
            return Ok(answer);
        }
        let mut state = self.state.lock().unwrap();
        if let Some(hit) = state.get(name, Instant::now()) {
            return Ok(hit);
        }
        if let Some(slot) = state.flights.get_mut(name) {
            // Wait on the cache mutex, with a separate deadline per caller.
            // The common case of one caller never allocates a shared result.
            let flight = slot.get_or_insert_with(Arc::default).clone();
            state.stats.coalesced += 1;
            let (state, _) = flight
                .ready
                .wait_timeout_while(state, remaining(deadline)?, |_| {
                    flight.result.get().is_none()
                })
                .unwrap();
            drop(state);
            remaining(deadline)?;
            return Ok(flight.result.get().ok_or(ErrorKind::TimedOut)?.clone()?);
        }
        if state.flights.len() >= CAPACITY {
            return Err(ErrorKind::WouldBlock.into());
        }
        state.flights.insert(name.into(), None);
        state.stats.misses += 1;
        drop(state);

        let route = self.routes.get(name).unwrap_or(self.default);
        let result = Query {
            upstream: &self.upstreams[route.endpoint],
            resolver: self,
        }
        .query(name, route.kind, deadline);
        self.publish(name, result)
    }

    fn publish(&self, name: &str, value: io::Result<Answer>) -> io::Result<Answer> {
        let result = value.map_err(|e| e.kind());
        let mut state = self.state.lock().unwrap();
        let (name, flight) = state.flights.remove_entry(name).unwrap();
        match &result {
            Ok(answer) => state.insert(name, answer, Instant::now()),
            Err(_) => state.stats.errors += 1,
        }
        if let Some((wake, scheduled)) = &self.listener {
            if !scheduled.swap(true, Relaxed) && wake.wake().is_err() {
                scheduled.store(false, Relaxed);
            }
        }
        if let Some(flight) = flight {
            flight.result.get_or_init(|| result.clone());
            drop(state);
            flight.ready.notify_all();
        }
        Ok(result?)
    }

    pub(crate) fn group(&self, name: &str) -> Option<(usize, usize)> {
        let route = self.routes.get(name).unwrap_or(self.default);
        match &self.upstreams[route.endpoint].protocol {
            Protocol::Encrypted(secure) => Some((route.endpoint, secure.group_size())),
            _ => None,
        }
    }

    /// Distinct TUN misses for one endpoint and policy generation. Do not
    /// wait to fill a group. If a direct dial raced us, use normal lookup.
    pub(crate) fn lookup_group(
        &self,
        keys: &[&LocalKey],
        deadline: Instant,
    ) -> Option<Vec<Option<LocalAnswer>>> {
        let start = Instant::now();
        let mut questions = Vec::with_capacity(keys.len());
        let mut dual = 0;
        let endpoint = self
            .routes
            .get(&keys[0].name)
            .unwrap_or(self.default)
            .endpoint;
        let upstream = &self.upstreams[endpoint];
        let Protocol::Encrypted(secure) = &upstream.protocol else {
            unreachable!()
        };
        for key in keys {
            let kind = key
                .record
                .or_else(|| self.routes.get(&key.name).unwrap_or(self.default).kind);
            dual += u64::from(kind.is_none());
            questions.push((key.name.as_str(), kind));
        }
        let mut state = self.state.lock().unwrap();
        if start >= deadline || !state.reserve(keys, start) {
            return None;
        }
        let count = keys.len() as u64 + dual;
        if secure.path.is_some() {
            state.stats.doh_queries += count;
        } else {
            state.stats.dot_queries += count;
            state.stats.dot_pipelined += dual;
        }
        drop(state);
        let query = Query {
            resolver: self,
            upstream,
        };
        let mut replies = secure
            .queued(&query, &questions, deadline)
            .map(Vec::into_iter);
        let mut answers = Vec::with_capacity(keys.len());
        for (key, (name, kind)) in keys.iter().zip(questions) {
            let mut pop = || match &mut replies {
                Err(e) => Err(e.kind().into()),
                Ok(items) => Ok(items.next().unwrap()),
            };
            let first = pop();
            let result = if let Some(record) = key.record {
                let result =
                    first.and_then(|reply| query.records(name, record, reply, start, deadline));
                self.publish_record(key, result)
            } else {
                let parts = match kind {
                    Some(family) => first.and_then(|reply| query.follow(reply, family, deadline)),
                    None => combine(
                        first.and_then(|reply| query.follow(reply, A, deadline)),
                        pop().and_then(|reply| query.follow(reply, AAAA, deadline)),
                    ),
                };
                self.publish(name, parts.map(|parts| answer(start, parts)))
                    .map(LocalAnswer::Addresses)
            };
            answers.push(result.ok());
        }
        Some(answers)
    }
}

type Family = (Vec<IpAddr>, u32, bool);

fn combine(v4: io::Result<Family>, v6: io::Result<Family>) -> io::Result<Family> {
    Ok(match (v4, v6) {
        (Ok((mut a, t, n4)), Ok((b, u, n6))) => {
            a.extend(b);
            (a, t.min(u), n4 && n6)
        }
        (Ok((ips, ..)), Err(_)) | (Err(_), Ok((ips, ..))) if !ips.is_empty() => (ips, 0, false),
        (Err(e), _) | (_, Err(e)) => return Err(e),
    })
}

fn answer(start: Instant, (ips, ttl, nxdomain): Family) -> Answer {
    Answer {
        ips: ips.into(),
        expires: start + Duration::from_secs(ttl.into()),
        nxdomain,
    }
}

struct Query<'a> {
    resolver: &'a Resolver,
    upstream: &'a Upstream,
}

impl Query<'_> {
    fn query(&self, name: &str, kind: Option<u16>, deadline: Instant) -> io::Result<Answer> {
        let start = Instant::now();
        let parts = if let Some(kind) = kind {
            self.family(name, kind, deadline)?
        } else {
            let (v4, v6) = match &self.upstream.protocol {
                Protocol::Tcp(idle) => {
                    let [a, b] = self.tcp_pair(idle, name, deadline)?;
                    (self.follow(a, A, deadline), self.follow(b, AAAA, deadline))
                }
                Protocol::Encrypted(secure) => {
                    {
                        let mut state = self.resolver.state.lock().unwrap();
                        if secure.path.is_some() {
                            state.stats.doh_queries += 2;
                        } else {
                            state.stats.dot_queries += 2;
                            state.stats.dot_pipelined += 1;
                        }
                    }
                    let [a, b] = secure.pair(self, name, deadline)?;
                    (self.follow(a, A, deadline), self.follow(b, AAAA, deadline))
                }
                Protocol::Udp => std::thread::scope(|scope| {
                    let v6 = std::thread::Builder::new()
                        .name("weave-aaaa".into())
                        .stack_size(256 * 1024)
                        .spawn_scoped(scope, || self.family(name, AAAA, deadline))?;
                    let v4 = self.family(name, A, deadline);
                    Ok::<_, io::Error>((v4, v6.join().unwrap()))
                })?,
            };
            combine(v4, v6)?
        };
        Ok(answer(start, parts))
    }

    fn records(
        &self,
        name: &str,
        kind: u16,
        mut reply: Reply,
        start: Instant,
        deadline: Instant,
    ) -> io::Result<RecordAnswer> {
        let mut all = packet::records::Records::default();
        let mut ttl = 3600;
        loop {
            let Reply::Records(set, seconds) = reply else {
                return Err(io::Error::other("DNS upstream error"));
            };
            ttl = ttl.min(seconds);
            all.extend(*set)?;
            match all.next() {
                None => return Ok(RecordAnswer::new(start, ttl, all)),
                Some(next) if next != name => reply = self.exchange(next, kind, deadline)?,
                Some(_) => return Err(ErrorKind::InvalidData.into()),
            }
        }
    }

    fn family(&self, name: &str, kind: u16, deadline: Instant) -> io::Result<Family> {
        self.follow(self.exchange(name, kind, deadline)?, kind, deadline)
    }

    fn follow(&self, mut reply: Reply, kind: u16, deadline: Instant) -> io::Result<Family> {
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
                Reply::Alias(..) | Reply::Records(..) | Reply::Truncated => break,
            }
        }
        Err(ErrorKind::InvalidData.into())
    }

    fn exchange(&self, name: &str, kind: u16, deadline: Instant) -> io::Result<Reply> {
        match &self.upstream.protocol {
            Protocol::Tcp(idle) => {
                return self.tcp_query(Some(idle), crate::random::bytes()?, name, kind, deadline)
            }
            Protocol::Encrypted(secure) => {
                let id = if secure.path.is_some() {
                    self.resolver.state.lock().unwrap().stats.doh_queries += 1;
                    [0, 0]
                } else {
                    self.resolver.state.lock().unwrap().stats.dot_queries += 1;
                    crate::random::bytes()?
                };
                return secure.exchange(self, id, name, kind, deadline);
            }
            Protocol::Udp => (),
        }
        let id = crate::random::bytes()?;
        let q = packet::question(id, name, kind);
        let udp = self.resolver.sockets.udp(self.upstream.server.numeric())?;
        udp.set_write_timeout(Some(remaining(deadline)?))?;
        self.resolver.state.lock().unwrap().stats.udp_queries += 1;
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
        self.tcp_query(None, id, name, kind, deadline)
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{Ipv4Addr, UdpSocket};

    #[test]
    fn a_coalesced_query_can_leave_before_the_original_deadline() {
        let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        socket.set_read_timeout(Some(TIMEOUT)).unwrap();
        let resolver = Resolver::new(
            &socket.local_addr().unwrap().to_string(),
            "A",
            &[],
            None,
            None,
        )
        .unwrap();
        let name = "pending.test";
        std::thread::scope(|scope| {
            let original = scope.spawn(|| resolver.resolve(name));
            let mut query = [0; 512];
            let (n, source) = socket.recv_from(&mut query).unwrap();
            // Only the waiter has a short remaining budget. Keep the original
            // request blocked until this lookup has returned.
            let limit = Instant::now() + Duration::from_millis(30);
            let waiter = resolver.lookup_before(name, limit);
            let during = resolver.stats();
            let mut response = query[..n].to_vec();
            response[2..4].copy_from_slice(&[0x81, 0x80]);
            response[7] = 1;
            response.extend([0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 127, 0, 0, 1]);
            socket.send_to(&response, source).unwrap();
            assert!(matches!(waiter, Err(ref e) if e.kind()==ErrorKind::TimedOut));
            assert_eq!(
                (during.in_flight, during.coalesced, during.udp_queries),
                (1, 1, 1)
            );
            assert_eq!(
                original.join().unwrap().unwrap().as_ref(),
                &[Ipv4Addr::LOCALHOST]
            );
        });
        assert_eq!(
            resolver.resolve(name).unwrap().as_ref(),
            &[Ipv4Addr::LOCALHOST]
        );
        let stats = resolver.stats();
        assert_eq!(
            (stats.entries, stats.in_flight, stats.hits, stats.errors),
            (1, 0, 1, 0)
        );
    }
}
