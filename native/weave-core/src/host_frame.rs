//! Bounded, compile-only host frame. No file, fetch, or active instance access.
use crate::{
    DnsTls, MaterializedClassicalRuleSet, MaterializedEntries, MaterializedError,
    MaterializedRuleSet, Policy,
};
use std::sync::Arc;

const MAX_TEXT: usize = 8 * 1024 * 1024;
const MAX_ENTRY_BYTES: usize = 8 * 1024 * 1024;
const MAX_SETS: usize = 32;
const MAX_SET_ENTRIES: usize = 100_000;
const MAX_ENTRIES: usize = 200_000;
const MAX_NAME: usize = 128;
const MAX_ENTRY: usize = 300;
/// Exact upper bound including all fixed and length-prefix fields.
pub const MAX_HOST_FRAME: usize =
    4 + 4 + MAX_TEXT + 2 + MAX_SETS * (1 + 2 + 4 + MAX_NAME) + MAX_ENTRIES * 2 + MAX_ENTRY_BYTES;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HostFrameError {
    Malformed,
    Budget,
    Materialized(MaterializedError),
}

struct Cursor<'a>(&'a [u8]);

impl<'a> Cursor<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], HostFrameError> {
        if n > self.0.len() {
            return Err(HostFrameError::Malformed);
        }
        let (value, rest) = self.0.split_at(n);
        self.0 = rest;
        Ok(value)
    }
    fn u8(&mut self) -> Result<u8, HostFrameError> {
        Ok(self.take(1)?[0])
    }
    fn u16(&mut self) -> Result<usize, HostFrameError> {
        let b = self.take(2)?;
        Ok(u16::from_le_bytes([b[0], b[1]]) as usize)
    }
    fn u32(&mut self) -> Result<usize, HostFrameError> {
        let b = self.take(4)?;
        usize::try_from(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
            .map_err(|_| HostFrameError::Budget)
    }
    fn text(&mut self, n: usize) -> Result<&'a str, HostFrameError> {
        std::str::from_utf8(self.take(n)?).map_err(|_| HostFrameError::Malformed)
    }
}

struct Set<'a> {
    kind: u8,
    name: &'a str,
    entries: Vec<&'a str>,
}

fn scan(frame: &[u8], collect: bool, v2: bool) -> Result<(&str, Vec<Set<'_>>), HostFrameError> {
    use HostFrameError::{Budget, Malformed};
    if frame.len() > MAX_HOST_FRAME {
        return Err(Budget);
    }
    let mut c = Cursor(frame);
    let magic = if v2 { b"WCP2" } else { b"WCP1" };
    if c.take(4)? != magic {
        return Err(Malformed);
    }
    let len = c.u32()?;
    if len == 0 {
        return Err(Malformed);
    }
    if len > MAX_TEXT {
        return Err(Budget);
    }
    let policy = c.text(len)?;
    let n = c.u16()?;
    if n > MAX_SETS {
        return Err(Budget);
    }
    let mut names = [""; MAX_SETS];
    let mut result = Vec::new();
    let mut count = 0;
    let mut bytes = 0;
    let max_kind = if v2 { 2 } else { 1 };
    let mut classical = false;
    for index in 0..n {
        let kind = c.u8()?;
        if kind > max_kind || (classical && kind != 2) {
            return Err(Malformed);
        }
        classical |= kind == 2;
        let size = c.u16()?;
        let entries = c.u32()?;
        if size == 0 || size > MAX_NAME || entries == 0 {
            return Err(Malformed);
        }
        if entries > MAX_SET_ENTRIES || entries > MAX_ENTRIES - count {
            return Err(Budget);
        }
        count += entries;
        let name = c.text(size)?;
        if !name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
            || names[..index].contains(&name)
        {
            return Err(Malformed);
        }
        names[index] = name;
        let mut values = if collect {
            Vec::with_capacity(entries)
        } else {
            Vec::new()
        };
        for _ in 0..entries {
            let size = c.u16()?;
            if size == 0 || size > MAX_ENTRY {
                return Err(Malformed);
            }
            if size > MAX_ENTRY_BYTES - bytes {
                return Err(Budget);
            }
            bytes += size;
            let value = c.text(size)?;
            if collect {
                values.push(value);
            }
        }
        if collect {
            result.push(Set {
                kind,
                name,
                entries: values,
            });
        }
    }
    if !c.0.is_empty() {
        return Err(Malformed);
    }
    Ok((policy, result))
}

/// Validate the complete immutable frame before allocating entry descriptors.
/// Compile the same typed policy as the Rust API, then immediately discard it.
/// The supplied TLS adapter, if any, is not called or retained.
pub fn check_host_frame(frame: &[u8], tls: Option<Arc<dyn DnsTls>>) -> Result<(), HostFrameError> {
    scan(frame, false, false)?;
    let (text, sets) = scan(frame, true, false)?;
    let borrowed: Vec<_> = sets
        .iter()
        .map(|s| MaterializedRuleSet {
            name: s.name,
            entries: if s.kind == 0 {
                MaterializedEntries::Domain(&s.entries)
            } else {
                MaterializedEntries::IpCidr(&s.entries)
            },
        })
        .collect();
    Policy::compile_materialized_with_tls(text, &borrowed, tls)
        .map(|_| ())
        .map_err(HostFrameError::Materialized)
}

/// Explicit WCP2 admission, without a TLS adapter. The envelope is WCP1-shaped,
/// with magic WCP2 and kind 2 for classical entries. All kind 2 sets follow
/// kinds 0/1, preserving one-based materialization error positions.
/// This checks and discards a policy; neither version accepts the other.
pub fn check_host_frame_v2(frame: &[u8]) -> Result<(), HostFrameError> {
    scan(frame, false, true)?;
    let (text, sets) = scan(frame, true, true)?;
    let mut ordinary = Vec::new();
    let mut classical = Vec::new();
    for set in &sets {
        match set.kind {
            0 | 1 => ordinary.push(MaterializedRuleSet {
                name: set.name,
                entries: if set.kind == 0 {
                    MaterializedEntries::Domain(&set.entries)
                } else {
                    MaterializedEntries::IpCidr(&set.entries)
                },
            }),
            2 => classical.push(MaterializedClassicalRuleSet {
                name: set.name,
                entries: &set.entries,
            }),
            _ => return Err(HostFrameError::Malformed),
        }
    }
    Policy::compile_materialized_with_classical(text, &ordinary, &classical)
        .map(|_| ())
        .map_err(HostFrameError::Materialized)
}
