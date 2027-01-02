use super::{domain, network_key, numeric, Hit, Host, Network};
use std::net::IpAddr;

enum Matcher {
    Exact(String),
    Suffix(String),
    Keyword(String),
    Network {
        v4: bool,
        mask: u128,
        key: u128,
    },
}

/// The limited conjunction grammar emitted for a name or literal network
/// matcher with an optional port and/or transport qualifier.
pub(super) struct Conjunction {
    matcher: Matcher,
    ranges: Vec<(u16, u16)>,
    protocol: Option<Network>,
    pub(super) hit: Hit,
}

impl Conjunction {
    pub(super) fn supports(kind: Option<&str>) -> bool {
        matches!(
            kind,
            Some("((DOMAIN" | "((DOMAIN-SUFFIX" | "((DOMAIN-KEYWORD")
        ) || matches!(kind, Some("((IP-CIDR" | "((IP-CIDR6"))
    }

    pub(super) fn compile(parts: &[&str], hit: Hit) -> Option<Self> {
        if parts.len() < 6 || parts[0] != "AND" {
            return None;
        }
        let (matcher, start) = match parts[1] {
            "((IP-CIDR" | "((IP-CIDR6" => {
                if !matches!(parts.len(), 7 | 9) || parts[3] != "no-resolve)" {
                    return None;
                }
                let (addr, len) = parts[2].split_once('/')?;
                let addr: IpAddr = addr.parse().ok()?;
                let v4 = parts[1] == "((IP-CIDR";
                if addr.is_ipv4() != v4 {
                    return None;
                }
                let (mask, key) = network_key(addr, len.parse().ok()?)?;
                (Matcher::Network { v4, mask, key }, 4)
            }
            kind => {
                if !matches!(parts.len(), 6 | 8) {
                    return None;
                }
                let value = parts[2].strip_suffix(')')?;
                if value.contains(['(', ')']) {
                    return None;
                }
                let matcher = match kind {
                    "((DOMAIN" => Matcher::Exact(domain(value)?),
                    "((DOMAIN-SUFFIX" => Matcher::Suffix(domain(value)?),
                    "((DOMAIN-KEYWORD" if !value.is_empty() && value.is_ascii() => {
                        Matcher::Keyword(value.to_ascii_lowercase())
                    }
                    _ => return None,
                };
                (matcher, 3)
            }
        };
        let mut ranges = Vec::new();
        let mut protocol = None;
        let qualifiers = &parts[start..parts.len() - 1];
        for (i, pair) in qualifiers.chunks_exact(2).enumerate() {
            let value = if (i + 1) * 2 == qualifiers.len() {
                pair[1].strip_suffix("))")?
            } else {
                pair[1].strip_suffix(')')?
            };
            match pair[0] {
                "(DST-PORT" if ranges.is_empty() => {
                    for range in value.split('/') {
                        let (first, last) = range.split_once('-').unwrap_or((range, range));
                        let first = first.parse().ok()?;
                        let last = last.parse().ok()?;
                        if first == 0 || first > last {
                            return None;
                        }
                        ranges.push((first, last));
                    }
                }
                "(NETWORK" if protocol.is_none() => protocol = Some(Network::parse(value)?),
                _ => return None,
            }
        }
        Some(Self {
            matcher,
            ranges,
            protocol,
            hit,
        })
    }

    pub(super) fn matches(&self, host: &Host, port: u16, protocol: Network) -> bool {
        if port == 0
            || self.protocol.is_some_and(|expected| expected != protocol)
            || (!self.ranges.is_empty()
                && !self
                    .ranges
                    .iter()
                    .any(|(lo, hi)| (*lo..=*hi).contains(&port)))
        {
            return false;
        }
        match (&self.matcher, host) {
            (Matcher::Exact(value), Host::Name(name)) => name == value,
            (Matcher::Suffix(value), Host::Name(name)) => {
                name == value
                    || name
                        .strip_suffix(value.as_str())
                        .is_some_and(|prefix| prefix.ends_with('.'))
            }
            (Matcher::Keyword(value), Host::Name(name)) => name.contains(value.as_str()),
            (Matcher::Network { v4, mask, key }, Host::Ip(addr)) => {
                addr.is_ipv4() == *v4 && numeric(*addr) & *mask == *key
            }
            _ => false,
        }
    }
}
