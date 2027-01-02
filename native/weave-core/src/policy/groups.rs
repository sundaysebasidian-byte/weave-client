use super::{HashMap, InvalidLine, Network, Policy, Rules};
use std::collections::HashSet;

/// A detached, explicit selection snapshot is bounded to 32 manual groups.
pub const MAX_SELECTION_BATCH: usize = 32;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SelectionBatchError {
    TooMany,
    TooLong(usize),
    Duplicate(usize),
    Invalid {
        index: usize,
        reason: InvalidSelection,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InvalidSelection {
    Group,
    Member,
}

pub(super) struct Definition<'a> {
    pub name: &'a str,
    pub members: Vec<&'a str>,
    pub line: InvalidLine,
}

struct Group {
    name: String,
    members: Vec<usize>,
}

#[derive(Default)]
pub(super) struct Groups {
    nodes: Vec<Group>,
    order: Vec<usize>,
}

#[derive(Clone, Copy)]
pub(super) struct Choice {
    member: usize,
    exit: usize,
}

impl Groups {
    pub fn compile<'a>(
        definitions: Vec<Definition<'a>>,
        labels: &mut HashMap<&'a str, usize>,
    ) -> Result<Self, InvalidLine> {
        // Leaf IDs precede group IDs. Resolve all names before checking the
        // graph, so a group can refer to a later group or node.
        let leaves = labels.len();
        for (i, def) in definitions.iter().enumerate() {
            if labels.insert(def.name, leaves + i).is_some() {
                return Err(def.line);
            }
        }
        let mut nodes = Vec::with_capacity(definitions.len());
        let mut parents = vec![Vec::new(); definitions.len()];
        let mut dependencies = vec![0; definitions.len()];
        let mut order = Vec::with_capacity(definitions.len());
        for (i, def) in definitions.iter().enumerate() {
            let mut members = Vec::with_capacity(def.members.len());
            let mut seen = HashSet::new();
            for name in &def.members {
                let id = *labels.get(name).ok_or(def.line)?;
                if !seen.insert(id) {
                    return Err(def.line);
                }
                members.push(id);
                if id >= leaves {
                    parents[id - leaves].push(i);
                    dependencies[i] += 1;
                }
            }
            nodes.push(Group {
                name: def.name.into(),
                members,
            });
            if dependencies[i] == 0 {
                order.push(i);
            }
        }
        // Compile all alternatives, including those not initially selected.
        let mut i = 0;
        while i < order.len() {
            for &parent in &parents[order[i]] {
                dependencies[parent] -= 1;
                if dependencies[parent] == 0 {
                    order.push(parent);
                }
            }
            i += 1;
        }
        if let Some(i) = dependencies.iter().position(|&n| n != 0) {
            return Err(definitions[i].line);
        }
        Ok(Self { nodes, order })
    }

    fn find(&self, group: &str) -> Option<usize> {
        self.nodes.iter().position(|item| item.name == group)
    }
}

impl Rules {
    fn name(&self, id: usize) -> &str {
        if id < self.exits.len() {
            &self.exits[id].0
        } else {
            &self.groups.nodes[id - self.exits.len()].name
        }
    }

    pub(super) fn terminal(&self, id: usize, choices: &[Choice]) -> usize {
        if id < self.exits.len() {
            id
        } else {
            choices[id - self.exits.len()].exit
        }
    }

    fn resolve(&self, choices: &mut [Choice]) {
        for &i in &self.groups.order {
            choices[i].exit = self.terminal(choices[i].member, choices);
        }
    }

    pub(super) fn initial(&self) -> Vec<Choice> {
        let mut choices = self
            .groups
            .nodes
            .iter()
            .map(|node| Choice {
                member: node.members[0],
                exit: node.members[0],
            })
            .collect::<Vec<_>>();
        self.resolve(&mut choices);
        choices
    }
}

impl Policy {
    /// Return the immediate member, even when it is itself a selector.
    pub fn selected(&self, group: &str) -> Option<&str> {
        self.selected_with_choices(group, &self.choices)
    }

    fn selected_with_choices(&self, group: &str, choices: &[Choice]) -> Option<&str> {
        let index = self.rules.groups.find(group)?;
        Some(self.rules.name(choices[index].member))
    }

    fn selection(&self, group: &str, member: &str) -> Result<(usize, usize), InvalidSelection> {
        let index = self
            .rules
            .groups
            .find(group)
            .ok_or(InvalidSelection::Group)?;
        let id = self.rules.groups.nodes[index]
            .members
            .iter()
            .copied()
            .find(|&id| self.rules.name(id) == member)
            .ok_or(InvalidSelection::Member)?;
        Ok((index, id))
    }

    fn change(
        &self,
        group: &str,
        member: &str,
    ) -> Result<Option<(usize, usize)>, InvalidSelection> {
        let (index, id) = self.selection(group, member)?;
        Ok((self.choices[index].member != id).then_some((index, id)))
    }

    /// Validate a whole manual choice batch and return a read-only snapshot.
    /// Duplicate groups are refused even if the two values agree. Unknown
    /// groups or non-immediate members reject the entire batch. The original
    /// policy is borrowed, not cloned or installed. No network operations.
    pub fn with_checked_selections(
        &self,
        selections: &[(&str, &str)],
    ) -> Result<Option<SelectionSnapshot<'_>>, SelectionBatchError> {
        Ok(self
            .checked_choices(&self.choices, selections)?
            .map(|choices| SelectionSnapshot {
                source: self,
                choices,
            }))
    }

    fn checked_choices(
        &self,
        current: &[Choice],
        selections: &[(&str, &str)],
    ) -> Result<Option<Vec<Choice>>, SelectionBatchError> {
        if selections.len() > MAX_SELECTION_BATCH {
            return Err(SelectionBatchError::TooMany);
        }
        let mut validated = Vec::with_capacity(selections.len());
        for (i, &(group, member)) in selections.iter().enumerate() {
            let position = i + 1;
            if group.len() > 2048 || member.len() > 2048 {
                return Err(SelectionBatchError::TooLong(position));
            }
            let (index, id) =
                self.selection(group, member)
                    .map_err(|reason| SelectionBatchError::Invalid {
                        index: position,
                        reason,
                    })?;
            if validated.iter().any(|&(old, _)| old == index) {
                return Err(SelectionBatchError::Duplicate(position));
            }
            validated.push((index, id));
        }
        if validated
            .iter()
            .all(|&(index, id)| current[index].member == id)
        {
            return Ok(None);
        }
        let mut choices = current.to_vec();
        for (index, id) in validated {
            choices[index].member = id;
        }
        self.rules.resolve(&mut choices);
        Ok(Some(choices))
    }

    /// Selection updates only the small routing snapshot, never the DNS cache,
    /// authenticated sessions, credentials or rule indexes.
    pub fn select(&mut self, group: &str, member: &str) -> Result<bool, InvalidSelection> {
        let Some((index, id)) = self.change(group, member)? else {
            return Ok(false);
        };
        self.choices[index].member = id;
        self.rules.resolve(&mut self.choices);
        Ok(true)
    }

    pub(crate) fn with_selection(
        &self,
        group: &str,
        member: &str,
    ) -> Result<Option<Self>, InvalidSelection> {
        let Some((index, id)) = self.change(group, member)? else {
            return Ok(None);
        };
        let mut choices = self.choices.clone();
        choices[index].member = id;
        self.rules.resolve(&mut choices);
        Ok(Some(Self {
            sockets: self.sockets.clone(),
            rules: self.rules.clone(),
            choices,
        }))
    }
}

/// A validated, read-only manual choice snapshot. It borrows the original
/// policy and owns only its choices, so it cannot clone an installable
/// policy's rule/connection ownership or be supplied to runtime install.
///
/// ```
/// use weave_core::{Policy, SelectionSnapshot};
/// let policy = Policy::compile("SELECT,g,REJECT,DIRECT\nMATCH,g").unwrap();
/// let snapshot: SelectionSnapshot<'_> = policy
///     .with_checked_selections(&[("g", "DIRECT")]).unwrap().unwrap();
/// assert_eq!(snapshot.route("example.test", 443), Some("DIRECT"));
/// assert_eq!(policy.selected("g"), Some("REJECT"));
/// ```
///
/// ```compile_fail
/// use weave_core::{Core, Policy};
/// let policy = Policy::compile("SELECT,g,REJECT,DIRECT\nMATCH,g").unwrap();
/// let snapshot = policy.with_checked_selections(&[("g", "DIRECT")]).unwrap().unwrap();
/// let _install = Core::bind(0, snapshot, 1);
/// ```
///
/// ```compile_fail
/// use weave_core::Policy;
/// let mut policy = Policy::compile("SELECT,g,REJECT,DIRECT\nMATCH,g").unwrap();
/// let snapshot = policy.with_checked_selections(&[("g", "DIRECT")]).unwrap().unwrap();
/// policy.select("g", "DIRECT").unwrap();
/// assert_eq!(snapshot.selected("g"), Some("DIRECT"));
/// ```
pub struct SelectionSnapshot<'a> {
    source: &'a Policy,
    choices: Vec<Choice>,
}

impl<'a> SelectionSnapshot<'a> {
    pub fn selected(&self, group: &str) -> Option<&str> {
        self.source.selected_with_choices(group, &self.choices)
    }

    pub fn route(&self, host: &str, port: u16) -> Option<&str> {
        self.route_network(host, port, Network::Tcp)
    }

    pub fn route_network(&self, host: &str, port: u16, network: Network) -> Option<&str> {
        self.source
            .route_with_choices(host, port, network, &self.choices)
    }

    pub fn with_checked_selections(
        &self,
        selections: &[(&str, &str)],
    ) -> Result<Option<SelectionSnapshot<'a>>, SelectionBatchError> {
        Ok(self
            .source
            .checked_choices(&self.choices, selections)?
            .map(|choices| SelectionSnapshot {
                source: self.source,
                choices,
            }))
    }
}

#[cfg(test)]
mod snapshot_tests {
    use super::*;
    use std::sync::Arc;

    #[test]
    fn borrowed_snapshot_does_not_share_installable_rules_ownership() {
        let mut policy = Policy::compile("SELECT,g,REJECT,DIRECT\nMATCH,g").unwrap();
        assert_eq!(Arc::strong_count(&policy.rules), 1);
        {
            let snapshot = policy
                .with_checked_selections(&[("g", "DIRECT")])
                .unwrap()
                .unwrap();
            assert_eq!(Arc::strong_count(&policy.rules), 1);
            assert_eq!(snapshot.selected("g"), Some("DIRECT"));
            assert_eq!(snapshot.route("example.test", 443), Some("DIRECT"));
            let nested = snapshot
                .with_checked_selections(&[("g", "REJECT")])
                .unwrap()
                .unwrap();
            assert_eq!(nested.selected("g"), Some("REJECT"));
            assert_eq!(Arc::strong_count(&policy.rules), 1);
            assert_eq!(snapshot.selected("g"), Some("DIRECT"));
            assert_eq!(policy.selected("g"), Some("REJECT"));
        }
        assert!(Arc::get_mut(&mut policy.rules).is_some());
        assert!(policy.select("g", "DIRECT").unwrap());
        assert_eq!(policy.route("example.test", 443), Some("DIRECT"));
    }
}
