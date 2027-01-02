use super::{HashMap, InvalidLine, Policy, Rules};
use std::collections::HashSet;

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
        let index = self.rules.groups.find(group)?;
        Some(self.rules.name(self.choices[index].member))
    }

    fn change(
        &self,
        group: &str,
        member: &str,
    ) -> Result<Option<(usize, usize)>, InvalidSelection> {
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
        Ok((self.choices[index].member != id).then_some((index, id)))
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
