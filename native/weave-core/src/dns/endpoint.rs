//! Named encrypted resolvers use an explicitly configured, numeric bootstrap.
//! Resolve only on a cold open. A warm session already has a verified peer.
use super::{secure, tcp, DnsTls, Protocol, Query, Upstream};
use std::io::{self, ErrorKind};
use std::net::{IpAddr, Ipv6Addr, SocketAddr};
use std::sync::Arc;
use std::time::Instant;

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Server {
    Numeric(SocketAddr),
    Named(u16),
}

impl Server {
    pub(super) fn numeric(self) -> SocketAddr {
        match self {
            Self::Numeric(addr) => addr,
            Self::Named(_) => unreachable!("only TLS endpoints can require bootstrap"),
        }
    }
}

fn usable(ip: IpAddr) -> bool {
    !ip.is_unspecified() && !ip.is_multicast()
}

fn authority(input: &str, default: u16) -> Option<(&str, u16)> {
    let (host, suffix) = if let Some(rest) = input.strip_prefix('[') {
        let (ip, tail) = rest.split_once(']')?;
        ip.parse::<Ipv6Addr>().ok()?;
        (ip, tail)
    } else {
        input.split_at(input.find(':').unwrap_or(input.len()))
    };
    let port = if suffix.is_empty() {
        default
    } else {
        let digits = suffix.strip_prefix(':')?;
        if !digits.bytes().all(|c| c.is_ascii_digit()) {
            return None;
        }
        digits.parse().ok()?
    };
    (port != 0).then_some((host, port))
}

impl Upstream {
    pub(super) fn parse(
        address: &str,
        options: &[&str],
        tls: Option<Arc<dyn DnsTls>>,
        bootstrap: bool,
    ) -> Option<Self> {
        let numeric = |addr: SocketAddr, options: &[&str]| {
            if !usable(addr.ip()) || addr.port() == 0 {
                return None;
            }
            Some(Self {
                server: Server::Numeric(addr),
                protocol: match options {
                    [] | ["UDP"] => Protocol::Udp,
                    ["TCP"] => Protocol::Tcp(tcp::Idle::default()),
                    _ => {
                        Protocol::Encrypted(Box::new(secure::Secure::parse(options, tls.clone()?)?))
                    }
                },
            })
        };
        let Some((scheme, rest)) = address.split_once("://") else {
            let addr = match address.parse() {
                Ok(addr) => addr,
                Err(_) => {
                    let port = match options.first() {
                        Some(&"DOT") => 853,
                        Some(&"DOH") => 443,
                        _ => 53,
                    };
                    SocketAddr::new(address.parse().ok()?, port)
                }
            };
            return numeric(addr, options);
        };
        if !options.is_empty() {
            return None;
        }
        let (location, path) = rest.split_at(rest.find('/').unwrap_or(rest.len()));
        let scheme = scheme.to_ascii_lowercase();
        let default = match scheme.as_str() {
            "https" => 443,
            "tls" if path.is_empty() => 853,
            "udp" | "tcp" if path.is_empty() => 53,
            _ => return None,
        };
        let (host, port) = authority(location, default)?;
        if scheme == "udp" || scheme == "tcp" {
            let target = SocketAddr::new(host.parse().ok()?, port);
            return numeric(target, &[if scheme == "tcp" { "TCP" } else { "UDP" }]);
        }
        let transport = if scheme == "https" {
            let path = if path.is_empty() { "/dns-query" } else { path };
            secure::Secure::parse(&["DOH", host, path], tls?)?
        } else {
            secure::Secure::parse(&["DOT", host], tls?)?
        };
        let server = match host.parse() {
            Ok(ip) if usable(ip) => Server::Numeric(SocketAddr::new(ip, port)),
            Err(_) if bootstrap => Server::Named(port),
            _ => return None,
        };
        Some(Self {
            server,
            protocol: Protocol::Encrypted(Box::new(transport)),
        })
    }
}

impl Query<'_> {
    pub(super) fn port(&self) -> u16 {
        match self.upstream.server {
            Server::Numeric(addr) => addr.port(),
            Server::Named(port) => port,
        }
    }

    pub(super) fn endpoints(
        &self,
        name: &str,
        deadline: Instant,
    ) -> io::Result<(SocketAddr, Option<SocketAddr>)> {
        match self.upstream.server {
            Server::Numeric(addr) => Ok((addr, None)),
            Server::Named(port) => {
                let bootstrap = self.resolver.bootstrap.as_ref().unwrap();
                let answer = bootstrap.lookup_before(name, deadline)?;
                let ip = answer
                    .ips
                    .iter()
                    .copied()
                    .find(|&ip| usable(ip))
                    .ok_or(ErrorKind::NotFound)?;
                let alternate = answer
                    .ips
                    .iter()
                    .copied()
                    .filter(|&other| usable(other) && other != ip)
                    .min_by_key(|other| other.is_ipv4() == ip.is_ipv4())
                    .map(|other| SocketAddr::new(other, port));
                Ok((SocketAddr::new(ip, port), alternate))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Resolver, TlsStream};
    use std::sync::Mutex;

    struct Unavailable {
        error: ErrorKind,
        attempts: Mutex<Vec<(SocketAddr, Instant)>>,
    }

    impl DnsTls for Unavailable {
        fn request(
            &self,
            peer: SocketAddr,
            name: &str,
            _: &[u8],
            deadline: Instant,
        ) -> io::Result<Box<dyn TlsStream>> {
            assert_eq!(name, "resolver.test");
            let mut attempts = self.attempts.lock().unwrap();
            attempts.push((peer, deadline));
            Err(if attempts.len() == 1 {
                self.error
            } else {
                ErrorKind::NetworkUnreachable
            }
            .into())
        }
    }

    #[test]
    fn one_alternate_family_only_on_a_refused_or_unreachable_connect() {
        for (error, alternate) in [
            (ErrorKind::ConnectionRefused, true),
            (ErrorKind::HostUnreachable, true),
            (ErrorKind::NetworkUnreachable, true),
            (ErrorKind::PermissionDenied, false),
            (ErrorKind::InvalidData, false),
            (ErrorKind::TimedOut, false),
            (ErrorKind::ConnectionReset, false),
            (ErrorKind::Other, false),
        ] {
            let tls = Arc::new(Unavailable {
                error,
                attempts: Mutex::default(),
            });
            let mut bootstrap = Resolver::new("127.0.0.1:53", "DUAL", &[], None, None).unwrap();
            bootstrap.hosts.insert(
                "resolver.test".into(),
                Arc::from([
                    [0, 0, 0, 0].into(),
                    [127, 0, 0, 2].into(),
                    [127, 0, 0, 2].into(),
                    [127, 0, 0, 3].into(),
                    Ipv6Addr::LOCALHOST.into(),
                ]),
            );
            let resolver = Resolver::new(
                "tls://resolver.test",
                "A",
                &[],
                Some(tls.clone()),
                Some(Box::new(bootstrap)),
            )
            .unwrap();
            let reason = resolver.resolve("site.test").unwrap_err().kind();
            let attempts = tls.attempts.lock().unwrap();
            assert_eq!(attempts[0].0, "127.0.0.2:853".parse().unwrap());
            assert_eq!(attempts.len(), 1 + usize::from(alternate));
            if alternate {
                assert_eq!(attempts[1].0, "[::1]:853".parse().unwrap());
                assert_eq!(attempts[0].1, attempts[1].1);
                assert_eq!(reason, ErrorKind::NetworkUnreachable);
            } else {
                assert_eq!(reason, error);
            }
            let s = resolver.stats();
            assert_eq!(s.tls_alternate_attempts, u64::from(alternate));
            assert_eq!(
                (
                    s.tls_opened,
                    s.errors,
                    s.entries,
                    s.udp_queries,
                    s.tcp_queries
                ),
                (0, 1, 0, 0, 0)
            );
        }
    }
}
