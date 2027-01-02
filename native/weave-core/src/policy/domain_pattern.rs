//! Explicit product-compatible domain membership for materialized rule entries.
//! This does not change legacy DOMAIN-SUFFIX or DNS selector syntax.
use super::domain_candidate;
use std::net::IpAddr;

pub(super) enum Kind {
    Exact,
    Inclusive,
    Strict,
    Single,
}

pub(super) fn parse(value: &str) -> Option<(Kind, String)> {
    let (kind, name) = checked_pattern(value)?;
    Some((kind, name.to_ascii_lowercase()))
}

pub(super) fn validate(value: &str) -> bool {
    checked_pattern(value).is_some()
}

/// Same normalized-name admission as Host::parse, but no owned lowercase
/// allocation until a validated entry is actually materialized.
fn checked_pattern(value: &str) -> Option<(Kind, &str)> {
    let (kind, name) = if let Some(name) = value.strip_prefix("+.") {
        (Kind::Inclusive, name)
    } else if let Some(name) = value.strip_prefix("*.") {
        (Kind::Single, name)
    } else if let Some(name) = value.strip_prefix('.') {
        (Kind::Strict, name)
    } else {
        (Kind::Exact, value)
    };
    // The product's admitted provider grammar only allows a whole leading
    // wildcard. Do not silently normalize a trailing dot in a pattern.
    if name.ends_with('.') {
        return None;
    }
    if name.parse::<IpAddr>().is_ok() {
        return None;
    }
    let name = domain_candidate(name)?;
    if name.split('.').all(|label| {
        label.bytes().all(|b| b.is_ascii_digit())
            || (label
                .get(..2)
                .is_some_and(|prefix| prefix.eq_ignore_ascii_case("0x"))
                && label
                    .get(2..)
                    .is_some_and(|tail| tail.bytes().all(|b| b.is_ascii_hexdigit())))
    }) {
        return None;
    }
    Some((kind, name))
}

/// The fixed-width anchored pattern actually emitted by the product's
/// RouteExpression parser. This is not a general regular expression engine.
pub(super) struct FixedPattern {
    slots: Vec<Slot>,
}

#[derive(Clone, Copy)]
enum Slot {
    Alphanumeric,
    Letter,
    Digit,
    Exact(u8),
}

impl FixedPattern {
    pub(super) fn parse(value: &str) -> Option<Self> {
        let bytes = value.as_bytes();
        if !(4..=128).contains(&bytes.len()) {
            return None;
        }
        let mut input = bytes.strip_prefix(b"^")?.strip_suffix(b"$")?;
        let mut slots = Vec::new();
        let mut labels = 1;
        let mut width = 0;
        while !input.is_empty() {
            let (slot, rest) = if let Some(rest) = input.strip_prefix(b"[a-z0-9]") {
                (Slot::Alphanumeric, rest)
            } else if let Some(rest) = input.strip_prefix(b"[a-z]") {
                (Slot::Letter, rest)
            } else if let Some(rest) = input.strip_prefix(b"[0-9]") {
                (Slot::Digit, rest)
            } else if let Some(rest) = input.strip_prefix(b"\\.") {
                if width == 0 {
                    return None;
                }
                labels += 1;
                width = 0;
                slots.push(Slot::Exact(b'.'));
                input = rest;
                continue;
            } else {
                let (&first, rest) = input.split_first()?;
                if !(first.is_ascii_lowercase() || first.is_ascii_digit() || first == b'-') {
                    return None;
                }
                (Slot::Exact(first), rest)
            };
            width += 1;
            if width > 63 {
                return None;
            }
            slots.push(slot);
            input = rest;
        }
        if labels < 2 || width == 0 {
            return None;
        }
        Some(Self { slots })
    }

    pub(super) fn matches(&self, name: &str) -> bool {
        name.len() == self.slots.len()
            && name
                .bytes()
                .zip(&self.slots)
                .all(|(byte, slot)| match slot {
                    Slot::Alphanumeric => byte.is_ascii_lowercase() || byte.is_ascii_digit(),
                    Slot::Letter => byte.is_ascii_lowercase(),
                    Slot::Digit => byte.is_ascii_digit(),
                    Slot::Exact(expected) => byte == *expected,
                })
    }
}

#[cfg(test)]
mod borrowed_validation_tests {
    use super::*;
    use crate::policy::Host;

    #[test]
    fn borrowed_domain_pattern_matches_legacy_host_name_admission() {
        let tokens = [
            "0",
            "12",
            "0x",
            "0X",
            "0XFF",
            "AbC",
            "a",
            "-a",
            "a-",
            "a_b",
            "",
            "é",
            "::1",
            "192.0.2.1",
            "foo",
        ];
        let mut values = Vec::new();
        for left in tokens {
            for right in tokens {
                values.push(format!("{left}.{right}"));
            }
        }
        values.extend(tokens.into_iter().map(str::to_owned));
        values.push("valid.test.".into());
        values.push(format!("{}.test", "a".repeat(63)));
        values.push(format!("{}.test", "a".repeat(64)));
        for last in [61, 62] {
            let label = "a".repeat(63);
            values.push(format!("{label}.{label}.{label}.{}", "b".repeat(last)));
        }
        for value in values {
            for prefix in ["", ".", "*.", "+."] {
                let pattern = format!("{prefix}{value}");
                let legacy = pattern
                    .strip_prefix("+.")
                    .or_else(|| pattern.strip_prefix("*."))
                    .or_else(|| pattern.strip_prefix('.'))
                    .unwrap_or(&pattern);
                let expected = if legacy.ends_with('.') {
                    None
                } else {
                    match Host::parse(legacy) {
                        Some(Host::Name(name)) => Some(name),
                        _ => None,
                    }
                };
                assert_eq!(validate(&pattern), expected.is_some(), "{pattern}");
                assert_eq!(parse(&pattern).map(|(_, name)| name), expected, "{pattern}");
            }
        }
    }
}
