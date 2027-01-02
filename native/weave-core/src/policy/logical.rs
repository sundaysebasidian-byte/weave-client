//! Bounded boolean conditions in the normalized spelling emitted by
//! RouteExpression. No general expression language, resolver or callbacks.
use super::{domain, domain_pattern::FixedPattern, Hit, Host, Network};
use std::collections::HashMap;

const MAX_NODES: usize = 96;
const MAX_DEPTH: usize = 32;

enum Step {
    Exact(String),
    Suffix(String),
    Pattern(FixedPattern),
    Port(u16, u16),
    Network(Network),
    All(usize),
    Any,
    Not,
}

pub(super) struct Logical {
    steps: Vec<Step>,
    hit: Hit,
}

struct Parser<'a> {
    rest: &'a str,
    steps: Vec<Step>,
}

impl<'a> Parser<'a> {
    fn take(&mut self, token: char) -> Option<()> {
        self.rest = self.rest.strip_prefix(token)?;
        Some(())
    }

    fn push(&mut self, step: Step) -> Option<()> {
        if self.steps.len() == MAX_NODES {
            return None;
        }
        self.steps.push(step);
        Some(())
    }

    fn node(&mut self, depth: usize) -> Option<()> {
        if depth > MAX_DEPTH {
            return None;
        }
        let (kind, rest) = self.rest.split_once(',')?;
        self.rest = rest;
        match kind {
            "AND" | "OR" | "NOT" => {
                self.take('(')?;
                let mut count = 0;
                let mut qualifiers = [false; 2];
                loop {
                    if count == 3 {
                        return None;
                    }
                    self.take('(')?;
                    let start = self.steps.len();
                    self.node(depth + 1)?;
                    self.take(')')?;
                    // Third child only for the product's outer port/transport
                    // qualifiers. A binary user expression may use any leaves.
                    if count > 0 {
                        let qualifier = if self.steps.len() == start + 1 {
                            match self.steps[start] {
                                Step::Port(_, _) => Some(0),
                                Step::Network(_) => Some(1),
                                _ => None,
                            }
                        } else {
                            None
                        };
                        if let Some(index) = qualifier {
                            if !qualifiers[index] {
                                qualifiers[index] = true;
                            } else if count == 2 {
                                return None;
                            }
                        }
                    }
                    count += 1;
                    if self.rest.starts_with(',') {
                        self.take(',')?;
                    } else {
                        break;
                    }
                }
                self.take(')')?;
                let step = match (kind, count) {
                    ("AND", 2) => Step::All(2),
                    ("AND", 3) if qualifiers == [true, true] => Step::All(3),
                    ("OR", 2) => Step::Any,
                    ("NOT", 1) => Step::Not,
                    _ => return None,
                };
                self.push(step)
            }
            _ => {
                let end = self.rest.find(')').unwrap_or(self.rest.len());
                let value = &self.rest[..end];
                self.rest = &self.rest[end..];
                let step = match kind {
                    "DOMAIN" | "DOMAIN-SUFFIX" => {
                        let normalized = domain(value)?;
                        let (_, last) = value.rsplit_once('.')?;
                        if normalized != value
                            || value.contains('_')
                            || last.len() < 2
                            || !last.bytes().all(|b| b.is_ascii_lowercase())
                        {
                            return None;
                        }
                        if kind == "DOMAIN" {
                            Step::Exact(normalized)
                        } else {
                            Step::Suffix(normalized)
                        }
                    }
                    "DOMAIN-REGEX" => Step::Pattern(FixedPattern::parse(value)?),
                    "DST-PORT" => {
                        let (low, high) = value.split_once('-').unwrap_or((value, value));
                        let number = |text: &str| {
                            if text.is_empty() || !text.bytes().all(|b| b.is_ascii_digit()) {
                                return None;
                            }
                            text.parse::<u16>().ok()
                        };
                        let (low, high) = (number(low)?, number(high)?);
                        if low == 0 || low > high {
                            return None;
                        }
                        Step::Port(low, high)
                    }
                    "NETWORK" => Step::Network(Network::parse(value)?),
                    _ => return None,
                };
                self.push(step)
            }
        }
    }
}

impl Logical {
    /// Keep established indexed flat conjunctions on their existing path.
    pub(super) fn supports(parts: &[&str]) -> bool {
        match parts.first().copied() {
            Some("OR" | "NOT") => true,
            Some("AND") => {
                matches!(
                    parts.get(1).copied(),
                    Some("((AND" | "((OR" | "((NOT" | "((DOMAIN-REGEX")
                ) || parts.iter().skip(2).any(|part| {
                    matches!(
                        *part,
                        "(AND" | "(OR" | "(NOT" | "(DOMAIN" | "(DOMAIN-SUFFIX" | "(DOMAIN-REGEX"
                    )
                })
            }
            _ => false,
        }
    }

    pub(super) fn compile(condition: &str, hit: Hit) -> Option<Self> {
        if condition.len() > 2048 || !condition.bytes().all(|b| (33..=126).contains(&b)) {
            return None;
        }
        let mut parser = Parser {
            rest: condition,
            steps: Vec::new(),
        };
        parser.node(0)?;
        if !parser.rest.is_empty() {
            return None;
        }
        Some(Self {
            steps: parser.steps,
            hit,
        })
    }

    /// A fully validated, all-positive exact-domain OR tree is equivalent to
    /// its exact-domain union with the single original line hit. Move the
    /// names into the existing earliest-hit index; everything else stays AST.
    pub(super) fn index_exact_union(self, exact: &mut HashMap<String, Hit>) -> Option<Self> {
        if !self
            .steps
            .iter()
            .all(|step| matches!(step, Step::Exact(_) | Step::Any))
        {
            return Some(self);
        }
        for step in self.steps {
            if let Step::Exact(name) = step {
                exact.entry(name).or_insert(self.hit);
            }
        }
        None
    }

    fn matches(&self, host: &Host, port: u16, network: Network) -> bool {
        let mut stack = [false; MAX_NODES];
        let mut top = 0;
        for step in &self.steps {
            let value = match step {
                Step::Exact(expected) => matches!(host, Host::Name(name) if name == expected),
                Step::Suffix(expected) => {
                    matches!(host, Host::Name(name) if name == expected || name
                        .strip_suffix(expected.as_str())
                        .is_some_and(|prefix| prefix.ends_with('.')))
                }
                Step::Pattern(pattern) => {
                    matches!(host, Host::Name(name) if pattern.matches(name))
                }
                Step::Port(low, high) => (*low..=*high).contains(&port),
                Step::Network(expected) => *expected == network,
                Step::All(count) => {
                    top -= count;
                    stack[top..top + count].iter().all(|value| *value)
                }
                Step::Any => {
                    top -= 2;
                    stack[top] || stack[top + 1]
                }
                Step::Not => {
                    top -= 1;
                    !stack[top]
                }
            };
            stack[top] = value;
            top += 1;
        }
        debug_assert_eq!(top, 1);
        stack[0]
    }

    pub(super) fn consider(&self, host: &Host, port: u16, network: Network, best: &mut Hit) {
        if self.hit.line < best.line && self.matches(host, port, network) {
            *best = self.hit;
        }
    }
}
