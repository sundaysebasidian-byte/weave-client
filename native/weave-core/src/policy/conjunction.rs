use super::{domain, Hit, Network};

enum NameMatch {
    Exact(String),
    Suffix(String),
    Keyword(String),
}

/// The limited conjunction grammar emitted for a domain matcher with an
/// optional port and/or transport qualifier. No implicit DNS resolution.
pub(super) struct DomainConjunction {
    name: NameMatch,
    ranges: Vec<(u16, u16)>,
    protocol: Option<Network>,
    pub(super) hit: Hit,
}

impl DomainConjunction {
    pub(super) fn compile(parts: &[&str], hit: Hit) -> Option<Self> {
        if !matches!(parts.len(), 6 | 8) || parts[0] != "AND" {
            return None;
        }
        let value = parts[2].strip_suffix(')')?;
        // Nested expressions and delimiter-bearing keywords are not in this
        // typed subset. Do not interpret a malformed condition as a name.
        if value.contains(['(', ')']) {
            return None;
        }
        let name = match parts[1] {
            "((DOMAIN" => NameMatch::Exact(domain(value)?),
            "((DOMAIN-SUFFIX" => NameMatch::Suffix(domain(value)?),
            "((DOMAIN-KEYWORD" if !value.is_empty() && value.is_ascii() => {
                NameMatch::Keyword(value.to_ascii_lowercase())
            }
            _ => return None,
        };
        let mut ranges = Vec::new();
        let mut protocol = None;
        let qualifiers = &parts[3..parts.len() - 1];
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
            name,
            ranges,
            protocol,
            hit,
        })
    }

    pub(super) fn matches(&self, name: &str, port: u16, protocol: Network) -> bool {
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
        match &self.name {
            NameMatch::Exact(value) => name == value,
            NameMatch::Suffix(value) => {
                name == value
                    || name
                        .strip_suffix(value.as_str())
                        .is_some_and(|prefix| prefix.ends_with('.'))
            }
            NameMatch::Keyword(value) => name.contains(value.as_str()),
        }
    }
}
