//! Map virtual addresses back to names before routing. Never hand out one
//! client's cached address to a different name while its lease is active.
use super::dial::{Dialers, Job, Work};
use super::packet::Flow;
use crate::dns::{Answer, Question};
use crate::{policy::Host, Network, Policy, Shared};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::Arc;
use std::time::{Duration, Instant};

const LIMIT: usize = 4096;
const LEASE: Duration = Duration::from_secs(300);
const TTL: u32 = 60;
const FIRST: u16 = 4;
const V4: u32 = u32::from_be_bytes([198, 18, 0, 0]);
const V6: u128 = 0xfdfe_dcba_9876_0001_0000_0000_0000_0000;

pub(super) fn gateway(address: IpAddr) -> bool {
    match address {
        IpAddr::V4(ip) => u32::from(ip) == V4 | 2,
        IpAddr::V6(ip) => u128::from(ip) == V6 | 2,
    }
}

struct Lease {
    name: Arc<str>,
    until: Instant,
}

pub(super) struct Names {
    next: u16,
    request_id: u64,
    hosts: HashMap<Arc<str>, u16>,
    leases: HashMap<u16, Lease>,
}
impl Names {
    pub fn new() -> Self {
        Self {
            next: FIRST,
            request_id: 0,
            hosts: HashMap::new(),
            leases: HashMap::new(),
        }
    }

    fn assign(&mut self, name: String, now: Instant) -> Option<u16> {
        let until = now + LEASE;
        if let Some(&id) = self.hosts.get(name.as_str()) {
            self.leases.get_mut(&id).unwrap().until = until;
            return Some(id);
        }
        if self.hosts.len() == LIMIT {
            self.expire(now);
            if self.hosts.len() == LIMIT {
                return None;
            }
        }
        let id = loop {
            let next = self.next;
            self.next = if next == u16::MAX - 1 {
                FIRST
            } else {
                next + 1
            };
            if !self.leases.contains_key(&next) {
                break next;
            }
        };
        let name: Arc<str> = name.into();
        self.hosts.insert(name.clone(), id);
        self.leases.insert(id, Lease { name, until });
        Some(id)
    }

    fn expire(&mut self, now: Instant) {
        self.leases.retain(|_, lease| {
            if lease.until <= now {
                self.hosts.remove(&lease.name);
                return false;
            }
            true
        });
    }

    pub fn trim_memory(&mut self, now: Instant) {
        self.expire(now);
        self.hosts.shrink_to_fit();
        self.leases.shrink_to_fit();
    }

    pub fn host(&mut self, ip: IpAddr, now: Instant) -> Option<Host> {
        let id = match ip {
            IpAddr::V4(v) if u32::from(v) & !65535 == V4 => u32::from(v) as u16,
            IpAddr::V6(v) if u128::from(v) & !65535 == V6 => u128::from(v) as u16,
            _ => return Some(Host::Ip(ip)),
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
                    out.extend(Ipv4Addr::from(V4 | u32::from(id)).octets());
                } else {
                    out.extend([0, 16]);
                    out.extend(Ipv6Addr::from(V6 | u128::from(id)).octets());
                }
            } else {
                out[3] |= 2; // SERVFAIL rather than evicting a live mapping.
            }
        } else if !matches!(q.kind, 64 | 65) {
            out[3] |= 4; // NOTIMP
        }
        extension(out, q.opt)
    }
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
    pub name: String,
    kind: u16,
    wire: Vec<u8>,
    opt: Option<u16>,
    limit: usize,
}

impl Real {
    fn new(q: Question<'_>, network: Network) -> Self {
        Self {
            name: q.name,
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

    pub fn reply(self, answer: Option<&Answer>, now: Instant) -> Vec<u8> {
        let mut out = self.wire;
        if let Some(answer) = answer {
            if answer.nxdomain {
                out[3] |= 3;
            }
            let ttl = answer.expires.saturating_duration_since(now).as_secs() as u32;
            let end = out.len();
            let reserve = if self.opt.is_some() { 11 } else { 0 };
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
        let policy = self.shared.policy.read().unwrap();
        let resolver = policy
            .resolver()
            .filter(|r| matches!(q.kind, 1 | 28) && r.real_address(&q.name));
        let Some(resolver) = resolver else {
            return Some(Response::Ready(self.names.virtual_reply(q, now)));
        };
        let query = Real::new(q, network);
        if let Some(answer) = resolver.cached(&query.name) {
            return Some(Response::Ready(query.reply(Some(&answer), now)));
        }
        self.names.request_id = self.names.request_id.wrapping_add(1);
        let ticket = self.names.request_id;
        let job = Job {
            key: (flow, network),
            ticket,
            policy: policy.clone(),
            work: Work::Resolve(query),
            until: now + crate::dns::TIMEOUT,
        };
        match self.workers.submit(job) {
            Ok(()) => Some(Response::Waiting(ticket)),
            Err(Work::Resolve(query)) => Some(Response::Ready(query.reply(None, now))),
            Err(_) => unreachable!(),
        }
    }
}

pub(super) struct Resolved {
    pub query: Real,
    pub answer: Option<Answer>,
    pub generation: std::sync::Weak<Policy>,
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
}
