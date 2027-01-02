//! Already materialized, bounded host rule-set entries. This layer performs
//! no provider downloads, file reads, DNS resolution or callbacks.
use super::{domain_pattern, network_key, InvalidLine};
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

enum Set {
    Domain(Option<Vec<(domain_pattern::Kind, String)>>),
    Ip(Option<Vec<(IpAddr, u32)>>),
}

pub(super) enum Taken {
    Domain(Vec<(domain_pattern::Kind, String)>),
    Ip(Vec<(IpAddr, u32)>),
    Repeated,
}

#[derive(Default)]
pub(super) struct Prepared<'a> {
    sets: HashMap<&'a str, Set>,
}

impl<'a> Prepared<'a> {
    pub(super) fn new(sets: &[MaterializedRuleSet<'a>]) -> Result<Self, MaterializedError> {
        if sets.len() > MAX_SETS {
            return Err(MaterializedError::TooManySets);
        }
        let mut names = HashSet::new();
        let mut total = 0usize;
        let mut bytes = 0usize;
        for (index, set) in sets.iter().enumerate() {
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
            let entries = match set.entries {
                MaterializedEntries::Domain(entries) | MaterializedEntries::IpCidr(entries) => {
                    entries
                }
            };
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
        // Check the entire shape and resource budget before allocating parsed
        // entries. No part of a malformed provider is published.
        let mut out = Self::default();
        for (index, set) in sets.iter().enumerate() {
            let (entries, mut prepared) = match set.entries {
                MaterializedEntries::Domain(entries) => (entries, Set::Domain(Some(Vec::new()))),
                MaterializedEntries::IpCidr(entries) => (entries, Set::Ip(Some(Vec::new()))),
            };
            for (entry, value) in entries.iter().enumerate() {
                let bad = MaterializedError::InvalidEntry {
                    set: index + 1,
                    entry: entry + 1,
                };
                match &mut prepared {
                    Set::Domain(Some(values)) => {
                        values.push(domain_pattern::parse(value).ok_or(bad)?);
                    }
                    Set::Ip(Some(values)) => {
                        let (addr, len) = value.split_once('/').ok_or(bad)?;
                        let addr: IpAddr = addr.parse().map_err(|_| bad)?;
                        let len: u32 = len.parse().map_err(|_| bad)?;
                        network_key(addr, len).ok_or(bad)?;
                        values.push((addr, len));
                    }
                    _ => unreachable!("new prepared set owns its entries"),
                }
            }
            out.sets.insert(set.name, prepared);
        }
        Ok(out)
    }

    // A later reference to an identical immutable set cannot beat its first
    // reference. Validate reference type and exit before discarding a repeat.
    pub(super) fn take(&mut self, name: &str, no_resolve: bool) -> Option<Taken> {
        match (self.sets.get_mut(name)?, no_resolve) {
            (Set::Domain(entries), false) => {
                Some(entries.take().map_or(Taken::Repeated, Taken::Domain))
            }
            (Set::Ip(entries), true) => Some(entries.take().map_or(Taken::Repeated, Taken::Ip)),
            _ => None,
        }
    }
}
