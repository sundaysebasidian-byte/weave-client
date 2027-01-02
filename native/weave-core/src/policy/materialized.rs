//! Already materialized, bounded host rule-set entries. This layer performs
//! no provider downloads, file reads, DNS resolution or callbacks.
use super::{domain_candidate, domain_pattern, network_key, InvalidLine};
use std::collections::{HashMap, HashSet};
use std::net::IpAddr;

const MAX_SETS: usize = 32;
const MAX_SET_ENTRIES: usize = 100_000;
const MAX_TOTAL_ENTRIES: usize = 200_000;
const MAX_BYTES: usize = 8 * 1024 * 1024;

#[derive(Clone, Copy)]
pub enum MaterializedEntries<'a> {
    Domain(&'a [&'a str]),
    IpCidr(&'a [&'a str]),
}

pub struct MaterializedRuleSet<'a> {
    pub name: &'a str,
    pub entries: MaterializedEntries<'a>,
}

/// Bounded, already normalized local classical entries. This separate input
/// keeps the existing materialized enum and WCP1 format unchanged.
pub struct MaterializedClassicalRuleSet<'a> {
    pub name: &'a str,
    pub entries: &'a [&'a str],
}

pub(super) enum ClassicalEntry {
    Domain { suffix: bool, name: String },
    Keyword(String),
    Ip(IpAddr, u32),
    Port(u16, u16),
}

enum ClassicalRow<'a> {
    Domain { suffix: bool, name: &'a str },
    Keyword(&'a str),
    Ip(IpAddr, u32),
    Port(u16, u16),
}

impl<'a> ClassicalRow<'a> {
    fn parse(entry: &'a str) -> Option<Self> {
        if !entry.bytes().all(|b| (32..=126).contains(&b)) {
            return None;
        }
        let mut parts = entry.split(',');
        let kind = parts.next()?;
        let value = parts.next()?;
        let option = parts.next();
        if parts.next().is_some() {
            return None;
        }
        match (kind, option) {
            ("DOMAIN" | "DOMAIN-SUFFIX", None) if !value.ends_with('.') => Some(Self::Domain {
                suffix: kind == "DOMAIN-SUFFIX",
                name: domain_candidate(value)?,
            }),
            ("DOMAIN-KEYWORD", None)
                if (1..=128).contains(&value.len())
                    && value
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_.@!+-".contains(&b)) =>
            {
                Some(Self::Keyword(value))
            }
            ("IP-CIDR" | "IP-CIDR6", Some("no-resolve")) => {
                let (addr, length) = value.split_once('/')?;
                let addr: IpAddr = addr.parse().ok()?;
                if !length.bytes().all(|b| b.is_ascii_digit())
                    || (length.len() > 1 && length.starts_with('0'))
                {
                    return None;
                }
                let len: u32 = length.parse().ok()?;
                if (kind == "IP-CIDR") != addr.is_ipv4() {
                    return None;
                }
                network_key(addr, len)?;
                Some(Self::Ip(addr, len))
            }
            ("DST-PORT", None) => {
                // One row per materialized entry; no union amplification.
                let (lo, hi) = value.split_once('-').unwrap_or((value, value));
                let number = |s: &str| {
                    if !(1..=5).contains(&s.len()) || !s.bytes().all(|b| b.is_ascii_digit()) {
                        return None;
                    }
                    s.parse::<u16>().ok()
                };
                let lo = number(lo)?;
                let hi = number(hi)?;
                (lo != 0 && lo <= hi).then_some(Self::Port(lo, hi))
            }
            _ => None,
        }
    }
}

impl ClassicalEntry {
    pub(super) fn parse(entry: &str) -> Option<Self> {
        Some(match ClassicalRow::parse(entry)? {
            ClassicalRow::Domain { suffix, name } => Self::Domain {
                suffix,
                name: name.to_ascii_lowercase(),
            },
            ClassicalRow::Keyword(value) => Self::Keyword(value.to_ascii_lowercase()),
            ClassicalRow::Ip(addr, len) => Self::Ip(addr, len),
            ClassicalRow::Port(lo, hi) => Self::Port(lo, hi),
        })
    }

    fn validate(entry: &str) -> bool {
        ClassicalRow::parse(entry).is_some()
    }
}

#[derive(Clone, Copy)]
enum Kind {
    Domain,
    Ip,
    Classical,
}

struct Input<'a> {
    name: &'a str,
    entries: &'a [&'a str],
    kind: Kind,
}

/// One-based set and entry numbers, never raw names or configuration values.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MaterializedError {
    TooManySets,
    InvalidSet(usize),
    DuplicateSet(usize),
    TooManyEntries(usize),
    TooManyBytes(usize),
    InvalidEntry { set: usize, entry: usize },
    Policy(InvalidLine),
}

enum Set<'a> {
    Domain(Option<&'a [&'a str]>),
    Ip(Option<&'a [&'a str]>),
    Classical(Option<&'a [&'a str]>),
}

pub(super) enum Taken<'a> {
    Domain(&'a [&'a str]),
    Ip(&'a [&'a str]),
    Classical(&'a [&'a str]),
    Repeated,
}

pub(super) fn parse_ip(value: &str) -> Option<(IpAddr, u32)> {
    let (addr, len) = value.split_once('/')?;
    let addr: IpAddr = addr.parse().ok()?;
    let len: u32 = len.parse().ok()?;
    network_key(addr, len)?;
    Some((addr, len))
}

#[derive(Default)]
pub(super) struct Prepared<'a> {
    sets: HashMap<&'a str, Set<'a>>,
}

impl<'a> Prepared<'a> {
    pub(super) fn new(sets: &[MaterializedRuleSet<'a>]) -> Result<Self, MaterializedError> {
        Self::new_all(sets, &[])
    }

    pub(super) fn new_all(
        sets: &[MaterializedRuleSet<'a>],
        classical: &[MaterializedClassicalRuleSet<'a>],
    ) -> Result<Self, MaterializedError> {
        if sets.len() > MAX_SETS || classical.len() > MAX_SETS - sets.len() {
            return Err(MaterializedError::TooManySets);
        }
        let inputs = || {
            sets.iter()
                .map(|set| {
                    let (kind, entries) = match set.entries {
                        MaterializedEntries::Domain(entries) => (Kind::Domain, entries),
                        MaterializedEntries::IpCidr(entries) => (Kind::Ip, entries),
                    };
                    Input {
                        name: set.name,
                        entries,
                        kind,
                    }
                })
                .chain(classical.iter().map(|set| Input {
                    name: set.name,
                    entries: set.entries,
                    kind: Kind::Classical,
                }))
        };
        let mut names = HashSet::new();
        let mut total = 0usize;
        let mut bytes = 0usize;
        for (index, set) in inputs().enumerate() {
            let index = index + 1;
            if set.name.is_empty()
                || set.name.len() > 128
                || !set
                    .name
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'_' | b'-'))
            {
                return Err(MaterializedError::InvalidSet(index));
            }
            if !names.insert(set.name) {
                return Err(MaterializedError::DuplicateSet(index));
            }
            let entries = set.entries;
            if entries.is_empty() {
                return Err(MaterializedError::InvalidSet(index));
            }
            if entries.len() > MAX_SET_ENTRIES || entries.len() > MAX_TOTAL_ENTRIES - total {
                return Err(MaterializedError::TooManyEntries(index));
            }
            total += entries.len();
            for (entry, value) in entries.iter().enumerate() {
                if value.len() > 300 {
                    return Err(MaterializedError::InvalidEntry {
                        set: index,
                        entry: entry + 1,
                    });
                }
                if value.len() > MAX_BYTES - bytes {
                    return Err(MaterializedError::TooManyBytes(index));
                }
                bytes += value.len();
            }
        }
        // Validate the entire payload in original order, including unused
        // sets, before policy compilation. Retain only borrowed immutable
        // descriptors, not a second full parsed copy of every entry.
        let mut out = Self::default();
        for (index, set) in inputs().enumerate() {
            for (entry, value) in set.entries.iter().enumerate() {
                let valid = match set.kind {
                    Kind::Domain => domain_pattern::validate(value),
                    Kind::Ip => parse_ip(value).is_some(),
                    Kind::Classical => ClassicalEntry::validate(value),
                };
                if !valid {
                    return Err(MaterializedError::InvalidEntry {
                        set: index + 1,
                        entry: entry + 1,
                    });
                }
            }
            let prepared = match set.kind {
                Kind::Domain => Set::Domain(Some(set.entries)),
                Kind::Ip => Set::Ip(Some(set.entries)),
                Kind::Classical => Set::Classical(Some(set.entries)),
            };
            out.sets.insert(set.name, prepared);
        }
        Ok(out)
    }

    // A later reference to an identical immutable set cannot beat its first
    // reference. Validate reference type and exit before discarding a repeat.
    pub(super) fn take(&mut self, name: &str, no_resolve: bool) -> Option<Taken<'a>> {
        match (self.sets.get_mut(name)?, no_resolve) {
            (Set::Domain(entries), false) => {
                Some(entries.take().map_or(Taken::Repeated, Taken::Domain))
            }
            (Set::Ip(entries), true) => Some(entries.take().map_or(Taken::Repeated, Taken::Ip)),
            (Set::Classical(entries), false) => {
                Some(entries.take().map_or(Taken::Repeated, Taken::Classical))
            }
            _ => None,
        }
    }
}
