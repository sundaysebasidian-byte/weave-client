//! Explicit product-compatible domain membership for materialized rule entries.
//! This does not change legacy DOMAIN-SUFFIX or DNS selector syntax.
use super::Host;

pub(super) enum Kind {
    Exact,
    Inclusive,
    Strict,
    Single,
}

pub(super) fn parse(value: &str) -> Option<(Kind, String)> {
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
    let Host::Name(name) = Host::parse(name)? else {
        return None;
    };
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
