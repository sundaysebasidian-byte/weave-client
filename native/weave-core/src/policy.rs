mod conjunction;
mod domain_pattern;
mod groups;
mod logical;
mod materialized;
use groups::{Choice, Definition, Groups};
pub use groups::{InvalidSelection, SelectionBatchError, SelectionSnapshot, MAX_SELECTION_BATCH};
pub use materialized::{
    MaterializedClassicalRuleSet, MaterializedEntries, MaterializedError, MaterializedRuleSet,
};
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;

pub(crate) enum Exit {
    Direct,
    Reject,
    Socks(SocketAddr, Option<(String, String)>),
    Http(SocketAddr),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidLine(pub usize);

#[derive(Clone, Copy)]
struct Hit {
    line: usize,
    exit: usize,
}

#[derive(Default)]
struct Networks {
    // Only visit prefix lengths that actually occur in this configuration.
    prefixes: Vec<(u128, HashMap<u128, Hit>)>,
}

impl Networks {
    fn insert(&mut self, ip: IpAddr, length: u32, hit: Hit) -> Option<()> {
        let (mask, key) = network_key(ip, length)?;
        if let Some((_, map)) = self.prefixes.iter_mut().find(|(m, _)| *m == mask) {
            map.entry(key).or_insert(hit);
        } else {
            self.prefixes.push((mask, HashMap::from([(key, hit)])));
        }
        Some(())
    }

    fn lookup(&self, ip: IpAddr, best: &mut Hit) {
        let address = numeric(ip);
        for (mask, entries) in &self.prefixes {
            best.consider(entries.get(&(address & mask)));
        }
    }
}

fn network_key(ip: IpAddr, length: u32) -> Option<(u128, u128)> {
    let bits: u32 = if ip.is_ipv4() { 32 } else { 128 };
    let host_bits = bits.checked_sub(length)?;
    let mask = u128::MAX.checked_shl(host_bits).unwrap_or(0);
    Some((mask, numeric(ip) & mask))
}

fn numeric(ip: IpAddr) -> u128 {
    match ip {
        IpAddr::V4(v) => u32::from(v).into(),
        IpAddr::V6(v) => v.into(),
    }
}

impl Hit {
    fn consider(&mut self, hit: Option<&Hit>) {
        if let Some(h) = hit {
            if h.line < self.line {
                *self = *h;
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Network {
    Tcp,
    Udp,
}

impl Network {
    fn parse(value: &str) -> Option<Self> {
        match value {
            "TCP" => Some(Self::Tcp),
            "UDP" => Some(Self::Udp),
            _ => None,
        }
    }
}

// Every range on a line shares its rule identity and transport. Normalize
// that one union before it becomes lookup rows, without changing rule order.
fn port_ranges(value: &str) -> Option<Vec<(u16, u16)>> {
    let mut ranges: Vec<(u16, u16)> = Vec::new();
    for range in value.split('/') {
        let (first, last) = range.split_once('-').unwrap_or((range, range));
        let first = first.parse().ok()?;
        let last = last.parse().ok()?;
        if first == 0 || first > last {
            return None;
        }
        ranges.push((first, last));
    }
    if ranges.len() < 2 {
        return Some(ranges);
    }
    ranges.sort_unstable();
    let mut used = 0;
    for i in 0..ranges.len() {
        let (lo, hi) = ranges[i];
        if used > 0 && lo <= ranges[used - 1].1.saturating_add(1) {
            ranges[used - 1].1 = ranges[used - 1].1.max(hi);
        } else {
            ranges[used] = (lo, hi);
            used += 1;
        }
    }
    ranges.truncate(used);
    if ranges.capacity() > used.saturating_mul(2) {
        ranges.shrink_to_fit();
    }
    Some(ranges)
}

fn intersect_ports(left: &[(u16, u16)], right: &[(u16, u16)]) -> Vec<(u16, u16)> {
    let mut result = Vec::new();
    let (mut i, mut j) = (0, 0);
    while i < left.len() && j < right.len() {
        let (a, b) = left[i];
        let (c, d) = right[j];
        let (lo, hi) = (a.max(c), b.min(d));
        if lo <= hi {
            result.push((lo, hi));
        }
        if b <= d {
            i += 1;
        }
        if d <= b {
            j += 1;
        }
    }
    result
}

/// Match the product's flat port/network base rule plus at most one extra
/// port and one extra transport. Conflicting constraints are valid but empty.
/// Every operand is still validated, including those following a conflict.
fn port_conjunction(parts: &[&str], hit: Hit) -> Option<Vec<PortRule>> {
    if !matches!(parts.len(), 6 | 8) || parts[0] != "AND" {
        return None;
    }
    let mut ranges: Option<Vec<(u16, u16)>> = None;
    let mut protocol = None;
    let mut conflict = false;
    let mut extra_ports = false;
    let mut extra_network = false;
    let operands = &parts[1..parts.len() - 1];
    for (i, pair) in operands.chunks_exact(2).enumerate() {
        let kind = if i == 0 {
            pair[0].strip_prefix("((")?
        } else {
            pair[0].strip_prefix('(')?
        };
        let value = if (i + 1) * 2 == operands.len() {
            pair[1].strip_suffix("))")?
        } else {
            pair[1].strip_suffix(')')?
        };
        match kind {
            "DST-PORT" if i == 0 || !extra_ports => {
                extra_ports |= i != 0;
                let next = port_ranges(value)?;
                ranges = Some(match ranges {
                    Some(ref prior) => intersect_ports(prior, &next),
                    None => next,
                });
            }
            "NETWORK" if i == 0 || !extra_network => {
                extra_network |= i != 0;
                let next = Network::parse(value)?;
                conflict |= protocol.is_some_and(|prior| prior != next);
                protocol = Some(next);
            }
            _ => return None,
        }
    }
    if conflict {
        return Some(Vec::new());
    }
    Some(
        ranges
            .unwrap_or_else(|| vec![(1, u16::MAX)])
            .into_iter()
            .map(|(lo, hi)| PortRule {
                lo,
                hi,
                network: protocol,
                hit,
            })
            .collect(),
    )
}

struct PortRule {
    lo: u16,
    hi: u16,
    network: Option<Network>,
    hit: Hit,
}

pub struct Policy {
    pub(crate) sockets: crate::sockets::Sockets,
    pub(crate) rules: Arc<Rules>,
    choices: Vec<Choice>,
}

pub(crate) struct Rules {
    groups: Groups,
    resolver: Option<crate::Resolver>,
    exits: Vec<(String, Exit)>,
    exact: HashMap<String, Hit>,
    suffix: HashMap<String, Hit>,
    strict_suffix: HashMap<String, Hit>,
    single_label: HashMap<String, Hit>,
    keywords: Vec<(String, Hit)>,
    fixed_patterns: Vec<(domain_pattern::FixedPattern, Hit)>,
    conjunctions: conjunction::Conjunctions,
    logical: logical::LogicalRules,
    v4: Networks,
    v6: Networks,
    ports: Vec<PortRule>,
    default: Hit,
}

impl Rules {
    fn insert_domain_pattern(&mut self, kind: domain_pattern::Kind, name: String, hit: Hit) {
        let index = match kind {
            domain_pattern::Kind::Exact => &mut self.exact,
            domain_pattern::Kind::Inclusive => &mut self.suffix,
            domain_pattern::Kind::Strict => &mut self.strict_suffix,
            domain_pattern::Kind::Single => &mut self.single_label,
        };
        index.entry(name).or_insert(hit);
    }

    fn consider_domain_patterns(&self, name: &str, best: &mut Hit) {
        if self.single_label.is_empty() && self.strict_suffix.is_empty() {
            return;
        }
        let Some((_, parent)) = name.split_once('.') else {
            return;
        };
        best.consider(self.single_label.get(parent));
        if self.strict_suffix.is_empty() {
            return;
        }
        let mut tail = parent;
        loop {
            best.consider(self.strict_suffix.get(tail));
            let Some((_, next)) = tail.split_once('.') else {
                break;
            };
            tail = next;
        }
    }
}

pub(crate) fn domain(input: &str) -> Option<String> {
    domain_candidate(input).map(str::to_ascii_lowercase)
}

/// The same validated spelling, without allocating the normalized name.
fn domain_candidate(input: &str) -> Option<&str> {
    let value = input.strip_suffix('.').unwrap_or(input);
    if value.len() > 253
        || value.split('.').any(|label| {
            label.is_empty()
                || label.len() > 63
                || label.starts_with('-')
                || label.ends_with('-')
                || !label
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
        })
    {
        return None;
    }
    Some(value)
}

#[derive(Clone, PartialEq, Eq)]
pub(crate) enum Host {
    Name(String),
    Ip(IpAddr),
}

impl Host {
    pub(crate) fn parse(value: &str) -> Option<Self> {
        if let Ok(ip) = value.parse() {
            return Some(Self::Ip(ip));
        }
        let name = domain(value)?;
        // Do not let an alternate numeric spelling reach the system resolver as a name.
        if name.split('.').all(|s| {
            s.bytes().all(|b| b.is_ascii_digit())
                || s.strip_prefix("0x")
                    .is_some_and(|x| x.bytes().all(|b| b.is_ascii_hexdigit()))
        }) {
            return None;
        }
        Some(Self::Name(name))
    }
}

impl Policy {
    // Only pre-publication setup mutates the resolver. Active routing
    // snapshots share immutable rule and transport configuration.
    fn resolver_mut(&mut self) -> Option<&mut crate::Resolver> {
        Arc::get_mut(&mut self.rules).unwrap().resolver.as_mut()
    }

    pub(crate) fn install_sockets(&mut self, sockets: crate::sockets::Sockets) {
        if let Some(resolver) = self.resolver_mut() {
            resolver.install_sockets(sockets.clone());
        }
        self.sockets = sockets;
    }

    pub(crate) fn recompile(&self, text: &str) -> Result<Self, InvalidLine> {
        let previous = self.resolver();
        let mut next = Self::compile_with_tls(text, previous.and_then(crate::Resolver::provider))?;
        if let (Some(new), Some(old)) = (next.resolver_mut(), previous) {
            new.inherit_connections(old);
        }
        Ok(next)
    }

    pub fn compile(text: &str) -> Result<Self, InvalidLine> {
        Self::compile_with_tls(text, None)
    }

    pub fn compile_with_tls(
        text: &str,
        tls: Option<std::sync::Arc<dyn crate::DnsTls>>,
    ) -> Result<Self, InvalidLine> {
        Self::compile_inner(text, tls, &mut materialized::Prepared::default())
    }

    /// Compile with immutable rule-provider payloads already admitted by the
    /// host. No provider is fetched or opened by the core.
    pub fn compile_materialized(
        text: &str,
        sets: &[MaterializedRuleSet<'_>],
    ) -> Result<Self, MaterializedError> {
        Self::compile_materialized_with_tls(text, sets, None)
    }

    pub fn compile_materialized_with_tls(
        text: &str,
        sets: &[MaterializedRuleSet<'_>],
        tls: Option<std::sync::Arc<dyn crate::DnsTls>>,
    ) -> Result<Self, MaterializedError> {
        if text.len() > 8 * 1024 * 1024 {
            return Err(MaterializedError::Policy(InvalidLine(0)));
        }
        let mut prepared = materialized::Prepared::new(sets)?;
        Self::compile_inner(text, tls, &mut prepared).map_err(MaterializedError::Policy)
    }

    /// Compile already materialized classical subsets alongside the existing
    /// static lists. Ordinary host frame and materialized APIs remain v1.
    /// No DNS resolution, file or provider I/O is introduced by these entries.
    pub fn compile_materialized_with_classical(
        text: &str,
        sets: &[MaterializedRuleSet<'_>],
        classical: &[MaterializedClassicalRuleSet<'_>],
    ) -> Result<Self, MaterializedError> {
        if text.len() > 8 * 1024 * 1024 {
            return Err(MaterializedError::Policy(InvalidLine(0)));
        }
        let mut prepared = materialized::Prepared::new_all(sets, classical)?;
        Self::compile_inner(text, None, &mut prepared).map_err(MaterializedError::Policy)
    }

    fn compile_inner(
        text: &str,
        tls: Option<std::sync::Arc<dyn crate::DnsTls>>,
        materialized: &mut materialized::Prepared<'_>,
    ) -> Result<Self, InvalidLine> {
        if text.len() > 8 * 1024 * 1024 {
            return Err(InvalidLine(0));
        }
        let mut definitions = Vec::new();
        let mut policy = Rules {
            groups: Groups::default(),
            resolver: None,
            exits: vec![
                ("DIRECT".into(), Exit::Direct),
                ("REJECT".into(), Exit::Reject),
            ],
            exact: HashMap::new(),
            suffix: HashMap::new(),
            strict_suffix: HashMap::new(),
            single_label: HashMap::new(),
            keywords: Vec::new(),
            fixed_patterns: Vec::new(),
            conjunctions: conjunction::Conjunctions::default(),
            logical: logical::LogicalRules::default(),
            v4: Networks::default(),
            v6: Networks::default(),
            ports: Vec::new(),
            default: Hit {
                line: usize::MAX,
                exit: 1,
            },
        };
        let mut labels = HashMap::from([("DIRECT", 0), ("REJECT", 1)]);
        let mut in_rules = false;
        let mut bootstrap = None;
        for (i, raw) in text.lines().enumerate() {
            let bad = InvalidLine(i + 1);
            let line = raw.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            if line.len() > 2048 || i >= 100_000 || policy.default.line != usize::MAX {
                return Err(bad);
            }
            let parts = line.split(',').map(str::trim).collect::<Vec<_>>();
            if let [kind @ ("DNS" | "DNS-BOOTSTRAP"), server, mode, options @ ..] = parts.as_slice()
            {
                if in_rules || policy.resolver.is_some() {
                    return Err(bad);
                }
                if *kind == "DNS-BOOTSTRAP" && bootstrap.is_some() {
                    return Err(bad);
                }
                let resolver =
                    crate::Resolver::new(server, mode, options, tls.clone(), bootstrap.take())
                        .ok_or(bad)?;
                if *kind == "DNS-BOOTSTRAP" {
                    bootstrap = Some(Box::new(resolver));
                } else {
                    policy.resolver = Some(resolver);
                }
                continue;
            }
            if matches!(
                parts[0],
                "DNS-HOST" | "DNS-REAL" | "DNS-POLICY" | "DNS-MODE"
            ) {
                if in_rules {
                    return Err(bad);
                }
                policy
                    .resolver
                    .as_mut()
                    .ok_or(bad)?
                    .configure(&parts, tls.clone())
                    .ok_or(bad)?;
                continue;
            }
            if matches!(parts[0], "SOCKS5" | "HTTP") {
                let [kind, name, addr, rest @ ..] = parts.as_slice() else {
                    return Err(bad);
                };
                if in_rules || name.is_empty() || labels.insert(*name, policy.exits.len()).is_some()
                {
                    return Err(bad);
                }
                let addr: SocketAddr = addr.parse().map_err(|_| bad)?;
                if addr.port() == 0 || addr.ip().is_unspecified() {
                    return Err(bad);
                }
                let exit = match (*kind, rest) {
                    ("HTTP", []) => Exit::Http(addr),
                    ("SOCKS5", []) => Exit::Socks(addr, None),
                    ("SOCKS5", [user, password])
                        if [user, password]
                            .iter()
                            .all(|s| (1..=255).contains(&s.len())) =>
                    {
                        Exit::Socks(addr, Some((user.to_string(), password.to_string())))
                    }
                    _ => return Err(bad),
                };
                policy.exits.push((name.to_string(), exit));
                continue;
            }
            if parts[0] == "SELECT" {
                if in_rules || parts.len() < 3 || parts[1].is_empty() {
                    return Err(bad);
                }
                definitions.push(Definition {
                    name: parts[1],
                    members: parts.into_iter().skip(2).collect(),
                    line: bad,
                });
                continue;
            }
            if !in_rules {
                policy.groups = Groups::compile(std::mem::take(&mut definitions), &mut labels)?;
                in_rules = true;
            }
            if parts[0] == "RULE-SET" {
                let (name, label, no_resolve) = match parts.as_slice() {
                    ["RULE-SET", name, label] => (*name, *label, false),
                    ["RULE-SET", name, label, "no-resolve"] => (*name, *label, true),
                    _ => return Err(bad),
                };
                let hit = Hit {
                    line: i,
                    exit: *labels.get(label).ok_or(bad)?,
                };
                match materialized.take(name, no_resolve).ok_or(bad)? {
                    materialized::Taken::Domain(entries) => {
                        for entry in entries {
                            let (kind, name) = domain_pattern::parse(entry).ok_or(bad)?;
                            policy.insert_domain_pattern(kind, name, hit);
                        }
                    }
                    materialized::Taken::Ip(entries) => {
                        for entry in entries {
                            let (addr, length) = materialized::parse_ip(entry).ok_or(bad)?;
                            let nets = if addr.is_ipv4() {
                                &mut policy.v4
                            } else {
                                &mut policy.v6
                            };
                            nets.insert(addr, length, hit).ok_or(bad)?;
                        }
                    }
                    materialized::Taken::Classical(entries) => {
                        use materialized::ClassicalEntry;
                        for entry in entries {
                            match ClassicalEntry::parse(entry).ok_or(bad)? {
                                ClassicalEntry::Domain { suffix, name } => {
                                    let index = if suffix {
                                        &mut policy.suffix
                                    } else {
                                        &mut policy.exact
                                    };
                                    index.entry(name).or_insert(hit);
                                }
                                ClassicalEntry::Keyword(value) => {
                                    policy.keywords.push((value, hit));
                                }
                                ClassicalEntry::Ip(addr, length) => {
                                    let nets = if addr.is_ipv4() {
                                        &mut policy.v4
                                    } else {
                                        &mut policy.v6
                                    };
                                    nets.insert(addr, length, hit).ok_or(bad)?;
                                }
                                ClassicalEntry::Port(lo, hi) => {
                                    policy.ports.push(PortRule {
                                        lo,
                                        hi,
                                        network: None,
                                        hit,
                                    });
                                }
                            }
                        }
                    }
                    materialized::Taken::Repeated => {}
                }
                continue;
            }
            if logical::Logical::supports(&parts) {
                let hit = Hit {
                    line: i,
                    exit: *labels.get(parts.last().ok_or(bad)?).ok_or(bad)?,
                };
                let (condition, _) = line.rsplit_once(',').ok_or(bad)?;
                let rule = logical::Logical::compile(condition, hit).ok_or(bad)?;
                if let Some(rule) = rule.index_exact_union(&mut policy.exact) {
                    policy.logical.push(rule);
                }
                continue;
            }
            if parts[0] == "AND" && conjunction::Conjunction::supports(parts.get(1).copied()) {
                let hit = Hit {
                    line: i,
                    exit: *labels.get(parts.last().ok_or(bad)?).ok_or(bad)?,
                };
                let rule = conjunction::Conjunction::compile(&parts, hit).ok_or(bad)?;
                policy.conjunctions.push(rule);
                continue;
            }
            if parts[0] == "AND"
                && matches!(parts.get(1).copied(), Some("((NETWORK" | "((DST-PORT"))
            {
                let hit = Hit {
                    line: i,
                    exit: *labels.get(parts.last().ok_or(bad)?).ok_or(bad)?,
                };
                policy
                    .ports
                    .extend(port_conjunction(&parts, hit).ok_or(bad)?);
                continue;
            }
            let (kind, value, label) = match parts.as_slice() {
                ["MATCH", label] => ("MATCH", "", *label),
                ["IP-CIDR" | "IP-CIDR6", value, label, "no-resolve"] => (parts[0], *value, *label),
                [kind, value, label] if *kind != "MATCH" => (*kind, *value, *label),
                _ => return Err(bad),
            };
            let hit = Hit {
                line: i,
                exit: *labels.get(label).ok_or(bad)?,
            };
            match kind {
                "MATCH" => policy.default = hit,
                "DOMAIN" | "DOMAIN-SUFFIX" => {
                    let index = if kind == "DOMAIN" {
                        &mut policy.exact
                    } else {
                        &mut policy.suffix
                    };
                    index.entry(domain(value).ok_or(bad)?).or_insert(hit);
                }
                "CLASH-DOMAIN" => {
                    let (kind, name) = domain_pattern::parse(value).ok_or(bad)?;
                    policy.insert_domain_pattern(kind, name, hit);
                }
                "DOMAIN-REGEX" => {
                    let pattern = domain_pattern::FixedPattern::parse(value).ok_or(bad)?;
                    policy.fixed_patterns.push((pattern, hit));
                }
                "DOMAIN-KEYWORD" if !value.is_empty() && value.is_ascii() => {
                    policy.keywords.push((value.to_ascii_lowercase(), hit));
                }
                "NETWORK" => policy.ports.push(PortRule {
                    lo: 1,
                    hi: u16::MAX,
                    network: Some(Network::parse(value).ok_or(bad)?),
                    hit,
                }),
                "DST-PORT" => {
                    for (lo, hi) in port_ranges(value).ok_or(bad)? {
                        policy.ports.push(PortRule {
                            lo,
                            hi,
                            network: None,
                            hit,
                        });
                    }
                }
                "IP-CIDR" | "IP-CIDR6" if parts.len() == 4 => {
                    let (addr, len) = value.split_once('/').ok_or(bad)?;
                    let addr: IpAddr = addr.parse().map_err(|_| bad)?;
                    if (kind == "IP-CIDR") != addr.is_ipv4() {
                        return Err(bad);
                    }
                    let nets = if addr.is_ipv4() {
                        &mut policy.v4
                    } else {
                        &mut policy.v6
                    };
                    nets.insert(addr, len.parse().map_err(|_| bad)?, hit)
                        .ok_or(bad)?;
                }
                _ => return Err(bad),
            }
        }
        if policy.default.line == usize::MAX || bootstrap.is_some() {
            return Err(InvalidLine(text.lines().count() + 1));
        }
        policy.conjunctions.finish();
        policy.logical.finish();
        Ok(Self {
            sockets: crate::sockets::Sockets::default(),
            choices: policy.initial(),
            rules: Arc::new(policy),
        })
    }

    pub(crate) fn lookup(&self, host: &Host, port: u16, protocol: Network) -> &(String, Exit) {
        self.lookup_with_choices(host, port, protocol, &self.choices)
    }

    fn lookup_with_choices(
        &self,
        host: &Host,
        port: u16,
        protocol: Network,
        choices: &[Choice],
    ) -> &(String, Exit) {
        // The earliest rule wins even across indices. A longer suffix need not win.
        let mut best = self.rules.default;
        match host {
            Host::Ip(ip) if ip.is_ipv4() => self.rules.v4.lookup(*ip, &mut best),
            Host::Ip(ip) => self.rules.v6.lookup(*ip, &mut best),
            Host::Name(name) => {
                best.consider(self.rules.exact.get(name));
                let mut tail = name.as_str();
                loop {
                    best.consider(self.rules.suffix.get(tail));
                    let Some((_, next)) = tail.split_once('.') else {
                        break;
                    };
                    tail = next;
                }
                self.rules.consider_domain_patterns(name, &mut best);
                for (pattern, hit) in &self.rules.fixed_patterns {
                    if hit.line >= best.line {
                        break;
                    }
                    if pattern.matches(name) {
                        best = *hit;
                        break;
                    }
                }
                for (keyword, hit) in &self.rules.keywords {
                    if hit.line >= best.line {
                        break;
                    }
                    if name.contains(keyword) {
                        best = *hit;
                        break;
                    }
                }
            }
        }
        self.rules
            .conjunctions
            .consider(host, port, protocol, &mut best);
        self.rules.logical.consider(host, port, protocol, &mut best);
        for &PortRule {
            lo,
            hi,
            network,
            hit,
        } in &self.rules.ports
        {
            if hit.line >= best.line {
                break;
            }
            if network.is_none_or(|n| n == protocol) && (lo..=hi).contains(&port) {
                best = hit;
                break;
            }
        }
        &self.rules.exits[self.rules.terminal(best.exit, choices)]
    }

    pub(crate) fn watch_idle(&mut self, wake: &crate::ready::Waker) {
        if let Some(resolver) = self.resolver_mut() {
            resolver.watch_idle(wake);
        }
    }

    pub fn resolver(&self) -> Option<&crate::Resolver> {
        self.rules.resolver.as_ref()
    }

    pub fn route(&self, host: &str, port: u16) -> Option<&str> {
        self.route_network(host, port, Network::Tcp)
    }

    pub fn route_network(&self, host: &str, port: u16, network: Network) -> Option<&str> {
        self.route_with_choices(host, port, network, &self.choices)
    }

    fn route_with_choices(
        &self,
        host: &str,
        port: u16,
        network: Network,
        choices: &[Choice],
    ) -> Option<&str> {
        if port == 0 {
            return None;
        }
        Some(
            &self
                .lookup_with_choices(&Host::parse(host)?, port, network, choices)
                .0,
        )
    }

    pub(crate) fn exit(&self, host: &Host, port: u16) -> &Exit {
        &self.lookup(host, port, Network::Tcp).1
    }
}

#[cfg(test)]
mod range_tests {
    use super::*;

    #[test]
    fn union_preserves_every_port_and_rejects_invalid_ranges() {
        let merged = port_ranges("65535/5-10/1-4/8-12/65534/20/20/19").unwrap();
        assert_eq!(merged, vec![(1, 12), (19, 20), (65534, 65535)]);
        for port in 1..=u16::MAX {
            let expected = (1..=12).contains(&port)
                || (19..=20).contains(&port)
                || (65534..=65535).contains(&port);
            assert_eq!(
                merged.iter().any(|(lo, hi)| (*lo..=*hi).contains(&port)),
                expected
            );
        }
        for input in ["", "1/", "0", "9-8", "65536", "1-2-3", "1//2"] {
            assert!(port_ranges(input).is_none(), "{input}");
        }
    }

    #[test]
    fn repeated_synthetic_range_tokens_do_not_expand_lookup_rows() {
        let ranges = std::iter::repeat_n("1", 1000).collect::<Vec<_>>().join("/");
        let line = format!("DST-PORT,{ranges},REJECT\n");
        let mut config = line.repeat(512);
        config.push_str("MATCH,DIRECT");
        let policy = Policy::compile(&config).unwrap();
        assert_eq!(policy.rules.ports.len(), 512);
        assert_eq!(policy.route("name.test", 1), Some("REJECT"));
        assert_eq!(policy.route("name.test", 2), Some("DIRECT"));
        println!(
            "POLICY_PORT_UNION_ROWS prior_rows=512000 rows={} capacity={} row_bytes={}",
            policy.rules.ports.len(),
            policy.rules.ports.capacity(),
            std::mem::size_of::<PortRule>()
        );
    }
}
