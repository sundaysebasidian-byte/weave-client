//! Bounded boolean conditions in the normalized spelling emitted by
//! RouteExpression. No general expression language, resolver or callbacks.
use super::{domain, domain_pattern::FixedPattern, Hit, Host, Network};
use std::collections::{hash_map::RandomState, HashMap};
use std::hash::BuildHasher;

const MAX_NODES: usize = 96;
const MAX_DEPTH: usize = 32;
const INDEX_MIN: usize = 256;
const MAX_INDEX_ENTRIES: usize = 200_000;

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

    /// Finite overapproximation of names necessary for a true expression.
    /// Unknown means no finite exact-name filter was established. In AND,
    /// any finite child is necessary; OR must cover both; NOT is unknown.
    /// This never replaces evaluating the original expression.
    fn necessary_names(&self) -> Option<Vec<&str>> {
        let mut stack: Vec<Option<Vec<&str>>> = Vec::new();
        for step in &self.steps {
            match step {
                Step::Exact(name) => stack.push(Some(vec![name.as_str()])),
                Step::All(count) => {
                    let start = stack.len() - count;
                    let best = stack
                        .drain(start..)
                        .flatten()
                        .min_by_key(|names| names.len());
                    stack.push(best);
                }
                Step::Any => {
                    let right = stack.pop()?;
                    let left = stack.pop()?;
                    let union = match (left, right) {
                        (Some(mut left), Some(right)) => {
                            left.extend(right);
                            Some(left)
                        }
                        _ => None,
                    };
                    stack.push(union);
                }
                Step::Not => {
                    let _ = stack.pop()?;
                    stack.push(None);
                }
                _ => stack.push(None),
            }
        }
        debug_assert_eq!(stack.len(), 1);
        stack.pop().flatten()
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

/// Compact candidate index, preserving all original ASTs. A keyed hash
/// collision can only add work because every candidate is evaluated fully.
struct LogicalIndex {
    hasher: RandomState,
    entries: Vec<(u64, usize)>,
    fallback: Vec<usize>,
}

#[derive(Default)]
pub(super) struct LogicalRules {
    rules: Vec<Logical>,
    index: Option<LogicalIndex>,
}

impl LogicalRules {
    pub(super) fn push(&mut self, rule: Logical) {
        self.rules.push(rule);
    }

    pub(super) fn finish(&mut self) {
        if self.rules.len() < INDEX_MIN {
            return;
        }
        let hasher = RandomState::new();
        let mut entries = Vec::new();
        let mut fallback = Vec::new();
        let mut anchored = 0;
        for (i, rule) in self.rules.iter().enumerate() {
            let Some(names) = rule.necessary_names() else {
                fallback.push(i);
                continue;
            };
            if names.len() > MAX_INDEX_ENTRIES - entries.len() {
                return;
            }
            anchored += 1;
            entries.extend(names.into_iter().map(|name| (hasher.hash_one(name), i)));
        }
        if anchored < INDEX_MIN {
            return;
        }
        entries.sort_unstable();
        entries.dedup();
        entries.shrink_to_fit();
        self.index = Some(LogicalIndex {
            hasher,
            entries,
            fallback,
        });
    }

    fn consider_indices(
        &self,
        indices: impl Iterator<Item = usize>,
        host: &Host,
        port: u16,
        network: Network,
        best: &mut Hit,
    ) {
        for i in indices {
            let rule = &self.rules[i];
            if rule.hit.line >= best.line {
                break;
            }
            rule.consider(host, port, network, best);
        }
    }

    pub(super) fn consider(&self, host: &Host, port: u16, network: Network, best: &mut Hit) {
        let Some(index) = &self.index else {
            self.consider_indices(0..self.rules.len(), host, port, network, best);
            return;
        };
        if let Host::Name(name) = host {
            let hash = index.hasher.hash_one(name.as_str());
            let start = index.entries.partition_point(|&(key, _)| key < hash);
            let end = index.entries.partition_point(|&(key, _)| key <= hash);
            self.consider_indices(
                index.entries[start..end].iter().map(|&(_, i)| i),
                host,
                port,
                network,
                best,
            );
        }
        self.consider_indices(index.fallback.iter().copied(), host, port, network, best);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hash_collision_only_adds_candidates() {
        let rules = vec![
            Logical::compile(
                "AND,((DOMAIN,false.test),(NETWORK,TCP))",
                Hit { line: 1, exit: 1 },
            )
            .unwrap(),
            Logical::compile(
                "AND,((DOMAIN,target.test),(NETWORK,TCP))",
                Hit { line: 2, exit: 2 },
            )
            .unwrap(),
        ];
        let hasher = RandomState::new();
        let hash = hasher.hash_one("target.test");
        // Force unrelated false.test into the exact same candidate bucket.
        let indexed = LogicalRules {
            rules,
            index: Some(LogicalIndex {
                hasher,
                entries: vec![(hash, 0), (hash, 1)],
                fallback: Vec::new(),
            }),
        };
        let host = Host::parse("target.test").unwrap();
        let mut best = Hit { line: 10, exit: 0 };
        indexed.consider(&host, 443, Network::Tcp, &mut best);
        assert_eq!((best.line, best.exit), (2, 2));
        let mut best = Hit { line: 10, exit: 0 };
        indexed.consider(&host, 443, Network::Udp, &mut best);
        assert_eq!((best.line, best.exit), (10, 0));
    }
}
