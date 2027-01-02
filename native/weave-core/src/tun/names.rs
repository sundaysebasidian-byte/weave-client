//! Map virtual addresses back to names before routing. Never hand out one
//! client's cached address to a different name while its lease is active.
use super::dial::{Dialers, Job, Work};
use super::packet::Flow;
use crate::dns::{LocalAnswer, LocalKey, Question};
use crate::{policy::Host, Network, Shared};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::Arc;
use std::time::{Duration, Instant};

const LIMIT: usize = 4096;
const MAX_FOLLOWERS: usize = 512;
const LEASE: Duration = Duration::from_secs(300);
const TTL: u32 = 60;
const FIRST: u16 = 4;
const V4: u32 = u32::from_be_bytes([198, 18, 0, 0]);
const V6: u128 = 0xfdfe_dcba_9876_0001_0000_0000_0000_0000;

/// Network-order bytes. A zero DNS address disables that IP family. Pools
/// are network bases. IDs 0 through 3 are reserved for the host and gateway.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct TunAddresses {
    pub dns_v4: [u8; 4],
    pub dns_v6: [u8; 16],
    pub pool_v4: [u8; 4],
    pub pool_v6: [u8; 16],
    pub prefix_v4: u8,
}

impl Default for TunAddresses {
    fn default() -> Self {
        Self {
            dns_v4: (V4 | 2).to_be_bytes(),
            dns_v6: (V6 | 2).to_be_bytes(),
            pool_v4: V4.to_be_bytes(),
            pool_v6: V6.to_be_bytes(),
            prefix_v4: 16,
        }
    }
}

impl TunAddresses {
    pub(super) fn enabled(&self, v4: bool) -> bool {
        if v4 {
            self.dns_v4 != [0; 4]
        } else {
            self.dns_v6 != [0; 16]
        }
    }

    fn valid(&self) -> bool {
        let v4 = self.enabled(true);
        let v6 = self.enabled(false);
        let valid = super::packet::unicast;
        if !v4 && !v6 {
            return false;
        }
        if v4 {
            if !(16..=29).contains(&self.prefix_v4)
                || !valid(self.dns_v4.into())
                || !valid(self.pool_v4.into())
            {
                return false;
            }
            let mask = u32::from(self.end());
            let base = u32::from_be_bytes(self.pool_v4);
            let dns = u32::from_be_bytes(self.dns_v4);
            if base & mask != 0 || (dns & !mask == base && dns & mask >= u32::from(FIRST)) {
                return false;
            }
        }
        if v6 {
            let base = u128::from_be_bytes(self.pool_v6);
            let dns = u128::from_be_bytes(self.dns_v6);
            if !valid(self.dns_v6.into())
                || !valid(self.pool_v6.into())
                || base & 65535 != 0
                || (dns & !65535 == base && dns & 65535 >= u128::from(FIRST))
            {
                return false;
            }
        }
        true
    }

    pub(super) fn broadcast(&self, addr: IpAddr) -> bool {
        let last = u32::from_be_bytes(self.pool_v4) | u32::from(self.end());
        matches!(addr, IpAddr::V4(ip) if u32::from(ip) == last)
    }

    fn pool_id(&self, ip: IpAddr) -> Option<u16> {
        if !self.enabled(ip.is_ipv4()) {
            return None;
        }
        let id = match ip {
            IpAddr::V4(v) => {
                let mask = u32::from(self.end());
                let addr = u32::from(v);
                if addr & !mask != u32::from_be_bytes(self.pool_v4) {
                    return None;
                }
                (addr & mask) as u16
            }
            IpAddr::V6(v) if u128::from(v) & !65535 == u128::from_be_bytes(self.pool_v6) => {
                u128::from(v) as u16
            }
            _ => return None,
        };
        Some(id)
    }

    fn end(&self) -> u16 {
        if self.enabled(true) {
            u16::MAX >> (self.prefix_v4 - 16)
        } else {
            u16::MAX
        }
    }
}

struct Lease {
    name: Arc<str>,
    until: Instant,
}

pub(super) struct Names {
    pub addresses: TunAddresses,
    next: u16,
    request_id: u64,
    pending: HashMap<LocalKey, u64>,
    followers: HashMap<u64, Vec<Client>>,
    queued: usize,
    pub coalesced: u64,
    pub overloaded: u64,
    hosts: HashMap<Arc<str>, u16>,
    leases: HashMap<u16, Lease>,
    earliest: Option<Instant>,
}
impl Names {
    pub fn new() -> Self {
        Self {
            addresses: TunAddresses::default(),
            next: FIRST,
            request_id: 0,
            pending: HashMap::new(),
            followers: HashMap::new(),
            queued: 0,
            coalesced: 0,
            overloaded: 0,
            hosts: HashMap::new(),
            leases: HashMap::new(),
            earliest: None,
        }
    }

    pub fn configure(&mut self, addresses: TunAddresses) -> std::io::Result<()> {
        if !addresses.valid() {
            return Err(std::io::ErrorKind::InvalidInput.into());
        }
        self.addresses = addresses;
        Ok(())
    }

    pub fn gateway(&self, address: IpAddr) -> bool {
        match address {
            IpAddr::V4(ip) => ip.octets() == self.addresses.dns_v4,
            IpAddr::V6(ip) => ip.octets() == self.addresses.dns_v6,
        }
    }

    fn assign(&mut self, name: String, now: Instant) -> Option<u16> {
        let until = now + LEASE;
        if let Some(&id) = self.hosts.get(name.as_str()) {
            self.leases.get_mut(&id).unwrap().until = until;
            return Some(id);
        }
        let end = self.addresses.end();
        let limit = LIMIT.min(usize::from(end - FIRST));
        if self.hosts.len() == limit {
            self.expire(now);
            if self.hosts.len() == limit {
                return None;
            }
        }
        let id = loop {
            let next = self.next;
            self.next = if next == end - 1 { FIRST } else { next + 1 };
            if !self.leases.contains_key(&next) {
                break next;
            }
        };
        let name: Arc<str> = name.into();
        self.hosts.insert(name.clone(), id);
        // All leases have the same duration. Renewals only move the
        // deadline forward, so a full pool need not be scanned on each miss.
        self.earliest.get_or_insert(until);
        self.leases.insert(id, Lease { name, until });
        Some(id)
    }

    fn expire(&mut self, now: Instant) {
        if self.earliest.is_none_or(|at| now < at) {
            return;
        }
        self.earliest = None;
        self.leases.retain(|_, lease| {
            if lease.until <= now {
                self.hosts.remove(&lease.name);
                return false;
            }
            if self.earliest.is_none_or(|at| lease.until < at) {
                self.earliest = Some(lease.until);
            }
            true
        });
    }

    pub fn trim_memory(&mut self, now: Instant) {
        self.expire(now);
        self.pending.shrink_to_fit();
        self.followers.shrink_to_fit();
        self.hosts.shrink_to_fit();
        self.leases.shrink_to_fit();
    }

    pub fn reload(&mut self) {
        // Old clients keep their tickets until the old worker reports SERVFAIL.
        // They cannot join a lookup using a replacement resolver.
        self.pending.clear();
        self.coalesced = 0;
    }

    pub fn complete(&mut self, first: Client) -> impl Iterator<Item = Client> {
        if self.pending.get(&first.query.key) == Some(&first.ticket) {
            self.pending.remove(&first.query.key);
        }
        let followers = self.followers.remove(&first.ticket).unwrap_or_default();
        self.queued -= followers.len();
        std::iter::once(first).chain(followers)
    }

    pub fn host(&mut self, ip: IpAddr, now: Instant) -> Option<Host> {
        if self.gateway(ip) {
            return None;
        }
        let Some(id) = self.addresses.pool_id(ip) else {
            return Some(Host::Ip(ip));
        };
        let lease = self.leases.get_mut(&id)?;
        if lease.until <= now {
            return None;
        }
        lease.until = now + LEASE;
        Some(Host::Name(lease.name.to_string()))
    }

    #[cfg(test)]
    pub fn reply(&mut self, message: &[u8], now: Instant) -> Option<Vec<u8>> {
        Some(self.virtual_reply(crate::dns::local_question(message)?, now))
    }

    fn virtual_reply(&mut self, q: Question<'_>, now: Instant) -> Vec<u8> {
        let mut out = header(q.wire);
        if matches!(q.kind, 1 | 28) {
            if let Some(id) = self.assign(q.name, now) {
                out[7] = 1;
                out.extend([192, 12, 0, q.kind as u8, 0, 1]);
                out.extend(TTL.to_be_bytes());
                if q.kind == 1 {
                    out.extend([0, 4]);
                    out.extend(
                        Ipv4Addr::from(u32::from_be_bytes(self.addresses.pool_v4) | u32::from(id))
                            .octets(),
                    );
                } else {
                    out.extend([0, 16]);
                    out.extend(
                        Ipv6Addr::from(
                            u128::from_be_bytes(self.addresses.pool_v6) | u128::from(id),
                        )
                        .octets(),
                    );
                }
            } else {
                out[3] |= 2; // SERVFAIL rather than evicting a live mapping.
            }
        } else if q.kind == 12 {
            // A reverse lookup must not keep a stale mapping alive or tell
            // the upstream resolver about a private virtual address.
            match reverse_address(&q.name).and_then(|ip| self.addresses.pool_id(ip)) {
                Some(id) => {
                    if let Some(lease) = self.leases.get(&id).filter(|lease| lease.until > now) {
                        let ttl = lease
                            .until
                            .duration_since(now)
                            .as_secs()
                            .min(u64::from(TTL)) as u32;
                        out[7] = 1;
                        out.extend([192, 12, 0, 12, 0, 1]);
                        out.extend(ttl.to_be_bytes());
                        out.extend(((lease.name.len() + 2) as u16).to_be_bytes());
                        crate::dns::push_name(&mut out, &lease.name);
                    } else {
                        out[3] |= 3;
                    }
                }
                None => out[3] |= 4,
            }
        } else if !matches!(q.kind, 64 | 65) {
            out[3] |= 4; // NOTIMP
        }
        extension(out, q.opt)
    }
}

fn reverse_address(name: &str) -> Option<IpAddr> {
    if let Some(labels) = name.strip_suffix(".in-addr.arpa") {
        let mut parts = labels.rsplit('.');
        let mut octets = [0u8; 4];
        for octet in &mut octets {
            let label = parts.next()?;
            if label.len() > 1 && label.starts_with('0') {
                return None;
            }
            *octet = label.parse().ok()?;
        }
        return parts.next().is_none().then_some(octets.into());
    }
    let labels = name.strip_suffix(".ip6.arpa")?;
    if labels.len() != 63 {
        return None;
    }
    let mut address = 0u128;
    for digit in labels.rsplit('.') {
        if digit.len() != 1 {
            return None;
        }
        address = (address << 4) | u128::from_str_radix(digit, 16).ok()?;
    }
    Some(Ipv6Addr::from(address).into())
}

fn header(wire: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(wire.len() + 39);
    out.extend_from_slice(wire);
    out[2] |= 0x80;
    out[3] = 0x80 | (out[3] & 0x10);
    out
}

fn extension(mut out: Vec<u8>, opt: Option<u16>) -> Vec<u8> {
    if let Some(flags) = opt {
        out.extend([0, 0, 41, 4, 208, 0, 0]);
        out.extend(flags.to_be_bytes());
        out.extend([0, 0]);
    }
    out
}

pub(super) struct Real {
    pub key: LocalKey,
    kind: u16,
    wire: Vec<u8>,
    opt: Option<u16>,
    limit: usize,
}

impl Real {
    fn new(q: Question<'_>, network: Network) -> Self {
        Self {
            key: LocalKey {
                name: q.name,
                record: crate::dns::record_kind(q.kind).then_some(q.kind),
            },
            kind: q.kind,
            wire: header(q.wire),
            opt: q.opt,
            limit: if network == Network::Udp {
                q.udp_limit
            } else {
                4094
            },
        }
    }

    pub fn reply(self, answer: Option<&LocalAnswer>, now: Instant) -> Vec<u8> {
        let mut out = self.wire;
        let reserve = if self.opt.is_some() { 11 } else { 0 };
        if let Some(LocalAnswer::Records(set)) = answer {
            set.append(&mut out, self.kind, self.limit - reserve, now);
        } else if let Some(LocalAnswer::Addresses(answer)) = answer {
            if answer.nxdomain {
                out[3] |= 3;
            }
            let ttl = answer.expires.saturating_duration_since(now).as_secs() as u32;
            let end = out.len();
            for &ip in answer
                .ips
                .iter()
                .filter(|ip| ip.is_ipv4() == (self.kind == 1))
            {
                let n = if ip.is_ipv4() { 4 } else { 16 };
                if out.len() + 12 + n + reserve > self.limit {
                    // Truncate the entire RRset. A TCP retry can receive all records.
                    out[2] |= 2;
                    out[7] = 0;
                    out.truncate(end);
                    break;
                }
                out[7] += 1;
                out.extend([192, 12, 0, self.kind as u8, 0, 1]);
                out.extend(ttl.to_be_bytes());
                out.extend([0, n as u8]);
                match ip {
                    IpAddr::V4(addr) => out.extend(addr.octets()),
                    IpAddr::V6(addr) => out.extend(addr.octets()),
                }
            }
        } else {
            out[3] |= 2;
        }
        extension(out, self.opt)
    }
}

pub(super) enum Response {
    Ready(Vec<u8>),
    Waiting(u64),
}

pub(super) struct Client {
    pub flow: Flow,
    pub network: Network,
    pub ticket: u64,
    pub query: Real,
}

pub(super) struct Dns<'a> {
    pub names: &'a mut Names,
    pub shared: &'a Shared,
    pub workers: &'a mut Dialers,
}

impl Dns<'_> {
    pub fn request(
        &mut self,
        flow: Flow,
        network: Network,
        message: &[u8],
        now: Instant,
    ) -> Option<Response> {
        let q = crate::dns::local_question(message)?;
        if matches!(q.kind, 1 | 28) && !self.names.addresses.enabled(q.kind == 1) {
            return Some(Response::Ready(extension(header(q.wire), q.opt)));
        }
        let policy = self.shared.policy.read().unwrap();
        let resolver = policy.resolver().filter(|r| {
            if matches!(q.kind, 1 | 28) {
                return r.real_address(&q.name);
            }
            if q.kind == 12
                && [".in-addr.arpa", ".ip6.arpa"]
                    .iter()
                    .any(|suffix| q.name.ends_with(suffix))
                && reverse_address(&q.name).is_none_or(|ip| {
                    self.names.addresses.pool_id(ip).is_some() || self.names.gateway(ip)
                })
            {
                return false;
            }
            crate::dns::record_kind(q.kind) && r.local_records(&q.name)
        });
        let Some(resolver) = resolver else {
            return Some(Response::Ready(self.names.virtual_reply(q, now)));
        };
        let query = Real::new(q, network);
        if let Some(answer) = resolver.cached_local(&query.key, now) {
            return Some(Response::Ready(query.reply(Some(&answer), now)));
        }
        self.names.request_id = self.names.request_id.wrapping_add(1);
        let ticket = self.names.request_id;
        if let Some(&leader) = self.names.pending.get(&query.key) {
            if self.names.queued == MAX_FOLLOWERS {
                self.names.overloaded += 1;
                return Some(Response::Ready(query.reply(None, now)));
            }
            self.names
                .followers
                .entry(leader)
                .or_default()
                .push(Client {
                    flow,
                    network,
                    ticket,
                    query,
                });
            self.names.queued += 1;
            self.names.coalesced += 1;
            return Some(Response::Waiting(ticket));
        }
        let key = query.key.clone();
        let job = Job {
            key: (flow, network),
            ticket,
            policy: policy.clone(),
            work: Work::Resolve(query),
            until: now + crate::dns::TIMEOUT,
        };
        match self.workers.submit(job) {
            Ok(()) => {
                self.names.pending.insert(key, ticket);
                Some(Response::Waiting(ticket))
            }
            Err(Work::Resolve(query)) => {
                self.names.overloaded += 1;
                Some(Response::Ready(query.reply(None, now)))
            }
            Err(_) => unreachable!(),
        }
    }
}

pub(super) struct Resolved {
    pub query: Real,
    pub answer: Option<LocalAnswer>,
    pub generation: std::sync::Weak<crate::policy::Rules>,
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn virtual_names_share_an_id_and_preserve_case_and_edns() {
        let now = Instant::now();
        let mut names = Names::new();
        let mut q = b"\x01\x02\x01\x20\0\x01\0\0\0\0\0\0\x04ItEm\x04test\0\0\x01\0\x01".to_vec();
        let reply = names.reply(&q, now).unwrap();
        assert_eq!(&reply[2..8], &[129, 128, 0, 1, 0, 1]);
        assert_eq!(&reply[12..q.len()], &q[12..]);
        assert_eq!(&reply[reply.len() - 4..], &[198, 18, 0, 4]);
        q[13] = b'i';
        q[24] = 28;
        q[11] = 1;
        q.extend([0, 0, 41, 16, 0, 0, 0, 128, 0, 0, 4, 0, 12, 0, 0]);
        let reply = names.reply(&q, now).unwrap();
        assert_eq!(
            &reply[reply.len() - 11..],
            &[0, 0, 41, 4, 208, 0, 0, 128, 0, 0, 0]
        );
        assert_eq!(
            &reply[reply.len() - 27..reply.len() - 11],
            &(V6 | 4).to_be_bytes()
        );
        assert_eq!(names.leases.len(), 1);
        for addr in ["198.18.0.4", "fdfe:dcba:9876:1::4"] {
            let ip = addr.parse().unwrap();
            assert!(matches!(names.host(ip,now),Some(Host::Name(v)) if v=="item.test"));
            assert!(names.host(ip, now + LEASE).is_none());
        }
        assert!(names.host("198.18.0.5".parse().unwrap(), now).is_none());
        for n in 0..q.len() {
            assert!(names.reply(&q[..n], now).is_none());
        }
    }

    #[test]
    fn ptr_is_local_and_cannot_extend_or_cross_a_virtual_lease() {
        let now = Instant::now();
        let mut names = Names::new();
        assert_eq!(names.assign("item.test".into(), now), Some(4));
        let ptr = |host: &str| {
            let mut query = vec![1, 2, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0];
            crate::dns::push_name(&mut query, host);
            query.extend([0, 12, 0, 1]);
            query
        };
        let v6 = format!("{:032x}", V6 | 4)
            .chars()
            .rev()
            .map(|d| format!("{d}."))
            .collect::<String>()
            + "ip6.arpa";
        for name in ["4.0.18.198.IN-ADDR.ARPA", v6.as_str()] {
            let q = ptr(name);
            let packet = names
                .reply(&q, now + LEASE - Duration::from_secs(3))
                .unwrap();
            assert_eq!(&packet[..8], &[1, 2, 129, 128, 0, 1, 0, 1]);
            assert_eq!(&packet[12..q.len()], &q[12..]);
            assert_eq!(
                &packet[q.len()..],
                b"\xc0\x0c\0\x0c\0\x01\0\0\0\x03\0\x0b\x04item\x04test\0"
            );
            assert_eq!(names.reply(&q, now + LEASE).unwrap()[3], 131);
        }
        for bad in [
            "4.0.18.in-addr.arpa",
            "4.0.18.198.0.in-addr.arpa",
            "04.0.18.198.in-addr.arpa",
            "4.0.0.127.in-addr.arpa",
            "4.ip6.arpa",
        ] {
            assert_eq!(names.reply(&ptr(bad), now).unwrap()[3], 132);
        }
        assert_eq!(
            names.reply(&ptr("5.0.18.198.in-addr.arpa"), now).unwrap()[3],
            131
        );
        assert_eq!(names.leases.len(), 1);
    }

    #[test]
    fn small_ipv4_range_reserves_the_broadcast_and_wraps_only_after_expiry() {
        let mut names = Names::new();
        names
            .configure(TunAddresses {
                prefix_v4: 29,
                ..TunAddresses::default()
            })
            .unwrap();
        let now = Instant::now();
        for i in 4..7 {
            assert_eq!(names.assign(format!("s{i}.test"), now), Some(i));
        }
        assert!(names.assign("full.test".into(), now).is_none());
        assert!(names.host("198.18.0.7".parse().unwrap(), now).is_none());
        assert!(matches!(
            names.host("198.18.0.8".parse().unwrap(), now),
            Some(Host::Ip(_))
        ));
        assert_eq!(names.assign("new.test".into(), now + LEASE), Some(4));
    }

    #[test]
    fn no_reassignment_or_unbounded_growth_on_exhaustion() {
        let mut names = Names::new();
        let now = Instant::now();
        for i in 0..LIMIT {
            assert!(names.assign(format!("host{i}.test"), now).is_some());
        }
        assert!(names.assign("extra.test".into(), now).is_none());
        assert_eq!(names.assign("host0.test".into(), now), Some(FIRST));
        assert!(names.assign("extra.test".into(), now + LEASE).is_some());
        assert_eq!(names.leases.len(), 1);
        assert!(names
            .host("198.18.0.4".parse().unwrap(), now + LEASE)
            .is_none());
    }

    #[test]
    fn a_full_virtual_pool_keeps_renewed_mappings_and_handles_more_misses() {
        let mut names = Names::new();
        let now = Instant::now();
        for i in 0..LIMIT {
            names.assign(format!("first{i}.test"), now).unwrap();
        }
        let mut costs = Vec::with_capacity(LIMIT);
        for i in 0..LIMIT {
            let name = format!("miss{i}.test");
            let start = Instant::now();
            assert_eq!(names.assign(name, now), None);
            costs.push(start.elapsed().as_nanos());
        }
        costs.sort_unstable();
        println!(
            "TUN_DNS_FULL leases={LIMIT} rejected={LIMIT} p50_ns={} p95_ns={} max_ns={}",
            costs[LIMIT / 2 - 1],
            costs[LIMIT * 95 / 100],
            costs.last().unwrap()
        );
        let later = now + Duration::from_secs(30);
        assert_eq!(names.assign("first0.test".into(), later), Some(FIRST));
        let ip = "198.18.0.5".parse().unwrap();
        assert!(matches!(names.host(ip,later), Some(Host::Name(name)) if name == "first1.test"));
        assert!(names.assign("new.test".into(), now + LEASE).is_some());
        assert_eq!(names.leases.len(), 3);
        names.trim_memory(later + LEASE);
        assert_eq!(names.leases.len(), 1);
        names.trim_memory(now + LEASE * 2);
        assert!(names.hosts.is_empty() && names.leases.is_empty());
    }
}
