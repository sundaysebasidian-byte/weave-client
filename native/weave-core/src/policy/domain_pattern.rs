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
