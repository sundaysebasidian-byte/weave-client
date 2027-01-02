use super::{domain, network_key, numeric, port_ranges, Hit, Host, Network};
use std::collections::{hash_map::Entry, HashMap};
use std::hash::Hash;
use std::net::IpAddr;

enum Matcher {
    Exact(String),
    Suffix(String),
    Keyword(String),
    Network { v4: bool, mask: u128, key: u128 },
}

/// The limited conjunction grammar emitted for a name or literal network
/// matcher with an optional port and/or transport qualifier.
pub(super) struct Conjunction {
    matcher: Matcher,
    qualifier: Qualifier,
}

struct Qualifier {
    ranges: Vec<(u16, u16)>,
    protocol: Option<Network>,
    hit: Hit,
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
                    ranges = port_ranges(value)?;
                }
                "(NETWORK" if protocol.is_none() => protocol = Some(Network::parse(value)?),
                _ => return None,
            }
        }
        Some(Self {
            matcher,
            qualifier: Qualifier {
                ranges,
                protocol,
                hit,
            },
        })
    }

    fn matches(&self, host: &Host, port: u16, protocol: Network) -> bool {
        self.qualifier.matches(port, protocol) && self.matcher.matches(host)
    }
}

impl Qualifier {
    fn matches(&self, port: u16, protocol: Network) -> bool {
        if port == 0 || self.protocol.is_some_and(|expected| expected != protocol) {
            return false;
        }
        self.ranges.is_empty()
            || self
                .ranges
                .iter()
                .any(|(lo, hi)| (*lo..=*hi).contains(&port))
    }
}

impl Matcher {
    fn matches(&self, host: &Host) -> bool {
        match (self, host) {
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

const INDEX_MIN: usize = 256;

/// Preserve the small-policy scan; large tables index the name or literal
/// prefix first. Each bucket still checks qualifiers in original line order.
#[derive(Default)]
pub(super) struct Conjunctions {
    linear: Vec<Conjunction>,
    indexed: Option<Indexed>,
}

impl Conjunctions {
    pub(super) fn push(&mut self, rule: Conjunction) {
        self.linear.push(rule);
    }

    pub(super) fn finish(&mut self) {
        let indexable = self
            .linear
            .iter()
            .filter(|rule| !matches!(&rule.matcher, Matcher::Keyword(_)))
            .take(INDEX_MIN)
            .count();
        if indexable < INDEX_MIN {
            return;
        }
        let mut indexed = Indexed::default();
        for rule in std::mem::take(&mut self.linear) {
            indexed.insert(rule);
        }
        self.indexed = Some(indexed);
    }

    pub(super) fn consider(&self, host: &Host, port: u16, protocol: Network, best: &mut Hit) {
        if let Some(indexed) = &self.indexed {
            indexed.consider(host, port, protocol, best);
            return;
        }
        for rule in &self.linear {
            if rule.qualifier.hit.line >= best.line {
                break;
            }
            if rule.matches(host, port, protocol) {
                *best = rule.qualifier.hit;
                break;
            }
        }
    }
}

struct Bucket {
    first: Qualifier,
    rest: Vec<Qualifier>,
}

impl Bucket {
    fn consider(&self, port: u16, protocol: Network, best: &mut Hit) {
        for rule in std::iter::once(&self.first).chain(self.rest.iter()) {
            if rule.hit.line >= best.line {
                break;
            }
            if rule.matches(port, protocol) {
                *best = rule.hit;
                break;
            }
        }
    }
}

fn add<K: Eq + Hash>(map: &mut HashMap<K, Bucket>, key: K, qualifier: Qualifier) {
    match map.entry(key) {
        Entry::Occupied(mut entry) => entry.get_mut().rest.push(qualifier),
        Entry::Vacant(entry) => {
            entry.insert(Bucket {
                first: qualifier,
                rest: Vec::new(),
            });
        }
    }
}

#[derive(Default)]
struct PrefixBuckets {
    prefixes: Vec<(u128, HashMap<u128, Bucket>)>,
}

impl PrefixBuckets {
    fn insert(&mut self, mask: u128, key: u128, qualifier: Qualifier) {
        if let Some((_, entries)) = self.prefixes.iter_mut().find(|(m, _)| *m == mask) {
            add(entries, key, qualifier);
        } else {
            let mut entries = HashMap::new();
            add(&mut entries, key, qualifier);
            self.prefixes.push((mask, entries));
        }
    }

    fn consider(&self, ip: IpAddr, port: u16, protocol: Network, best: &mut Hit) {
        let address = numeric(ip);
        for (mask, entries) in &self.prefixes {
            if let Some(bucket) = entries.get(&(address & mask)) {
                bucket.consider(port, protocol, best);
            }
        }
    }
}

#[derive(Default)]
struct Indexed {
    exact: HashMap<String, Bucket>,
    suffix: HashMap<String, Bucket>,
    keywords: Vec<(String, Qualifier)>,
    v4: PrefixBuckets,
    v6: PrefixBuckets,
}

impl Indexed {
    fn insert(&mut self, rule: Conjunction) {
        match rule.matcher {
            Matcher::Exact(value) => add(&mut self.exact, value, rule.qualifier),
            Matcher::Suffix(value) => add(&mut self.suffix, value, rule.qualifier),
            Matcher::Keyword(value) => self.keywords.push((value, rule.qualifier)),
            Matcher::Network { v4, mask, key } => {
                let prefixes = if v4 { &mut self.v4 } else { &mut self.v6 };
                prefixes.insert(mask, key, rule.qualifier);
            }
        }
    }

    fn consider(&self, host: &Host, port: u16, protocol: Network, best: &mut Hit) {
        match host {
            Host::Ip(ip) if ip.is_ipv4() => self.v4.consider(*ip, port, protocol, best),
            Host::Ip(ip) => self.v6.consider(*ip, port, protocol, best),
            Host::Name(name) => {
                if let Some(bucket) = self.exact.get(name) {
                    bucket.consider(port, protocol, best);
                }
                let mut tail = name.as_str();
                loop {
                    if let Some(bucket) = self.suffix.get(tail) {
                        bucket.consider(port, protocol, best);
                    }
                    let Some((_, next)) = tail.split_once('.') else {
                        break;
                    };
                    tail = next;
                }
                for (keyword, rule) in &self.keywords {
                    if rule.hit.line >= best.line {
                        break;
                    }
                    if name.contains(keyword) && rule.matches(port, protocol) {
                        *best = rule.hit;
                        break;
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod range_tests {
    use super::*;

    #[test]
    fn conjunction_uses_the_same_compact_port_union() {
        let repeated = std::iter::repeat_n("443", 400)
            .collect::<Vec<_>>()
            .join("/");
        let ports = format!("{repeated}/442/444))");
        let parts = [
            "AND",
            "((DOMAIN",
            "example.test)",
            "(DST-PORT",
            ports.as_str(),
            "REJECT",
        ];
        let rule = Conjunction::compile(&parts, Hit { line: 0, exit: 1 }).unwrap();
        assert_eq!(rule.qualifier.ranges, vec![(442, 444)]);
        assert!(rule.qualifier.matches(443, Network::Tcp));
        assert!(!rule.qualifier.matches(445, Network::Tcp));
        println!(
            "POLICY_CONJUNCTION_PORT_UNION prior_ranges=402 ranges={} capacity={}",
            rule.qualifier.ranges.len(),
            rule.qualifier.ranges.capacity()
        );
    }
}
