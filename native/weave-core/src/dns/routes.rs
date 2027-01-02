//! Domain routing belongs to the policy generation, just like the cache.
use super::{AddressMode, DnsTls, Resolver, Route, Upstream};
use crate::policy::Host;
use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::Arc;

#[derive(Default)]
pub(super) struct Patterns<T> {
    exact: HashMap<String, T>,
    descendants: HashMap<String, T>,
}

impl<T: Copy> Patterns<T> {
    fn insert(&mut self, pattern: &str, value: T) -> Option<()> {
        let (input, exact, children) = if let Some(name) = pattern.strip_prefix("+.") {
            (name, true, true)
        } else if let Some(name) = pattern.strip_prefix("*.") {
            (name, false, true)
        } else {
            (pattern, true, false)
        };
        let Host::Name(name) = Host::parse(input)? else {
            return None;
        };
        if children && self.descendants.insert(name.clone(), value).is_some() {
            return None;
        }
        if exact && self.exact.insert(name, value).is_some() {
            return None;
        }
        Some(())
    }

    pub fn get(&self, name: &str) -> Option<T> {
        if let Some(v) = self.exact.get(name) {
            return Some(*v);
        }
        if !self.descendants.is_empty() {
            for (n, _) in name.match_indices('.') {
                if let Some(v) = self.descendants.get(&name[n + 1..]) {
                    return Some(*v);
                }
            }
        }
        None
    }
}

impl Resolver {
    pub(crate) fn configure(&mut self, parts: &[&str], tls: Option<Arc<dyn DnsTls>>) -> Option<()> {
        match parts {
            ["DNS-HOST", host, ips @ ..] if (1..=64).contains(&ips.len()) => {
                let Host::Name(name) = Host::parse(host)? else {
                    return None;
                };
                let ips = ips
                    .iter()
                    .map(|ip| ip.parse::<IpAddr>())
                    .collect::<Result<Vec<_>, _>>()
                    .ok()?;
                self.hosts.insert(name, ips.into()).is_none().then_some(())
            }
            ["DNS-MODE", mode] if self.mode.is_none() => {
                self.mode = Some(match *mode {
                    "fake-ip" => AddressMode::FakeIp,
                    "redir-host" => AddressMode::RedirHost,
                    _ => return None,
                });
                Some(())
            }
            ["DNS-REAL", pattern] => self.real.insert(pattern, ()),
            ["DNS-POLICY", pattern, address, mode, options @ ..] => {
                let candidate = Upstream::parse(address, options, tls, self.bootstrap.is_some())?;
                let id = if let Some(index) = self
                    .upstreams
                    .iter()
                    .position(|endpoint| endpoint.same(&candidate))
                {
                    index
                } else {
                    if self.upstreams.len() == 16 {
                        return None;
                    }
                    self.upstreams.push(candidate);
                    self.upstreams.len() - 1
                };
                self.routes.insert(pattern, Route::new(id, mode)?)
            }
            _ => None,
        }
    }

    pub(crate) fn real_address(&self, name: &str) -> bool {
        self.mode == Some(AddressMode::RedirHost)
            || self.hosts.contains_key(name)
            || self.real.get(name).is_some()
    }
}
