//! UDP-only IP reassembly. Unfragmented traffic never allocates a slot.
use super::packet::Flow;
use std::collections::HashMap;
use std::time::{Duration, Instant};

const LIFETIME: Duration = Duration::from_secs(60);
const SLOTS: usize = 64;
const PIECES: usize = 64;
const BUDGET: usize = 512 * 1024;

#[derive(Clone, Copy)]
pub(super) struct Fragment<'a> {
    pub id: u32,
    pub offset: usize,
    pub more: bool,
    pub data: &'a [u8],
}

struct Group {
    until: Instant,
    pieces: Vec<(usize, Box<[u8]>)>,
    stored: usize,
    end: Option<usize>,
}

#[derive(Default)]
pub(super) struct Groups {
    map: HashMap<(Flow, u32), Group>,
    bytes: usize,
}

pub(super) enum Outcome {
    Pending,
    Datagram(Vec<u8>),
    Invalid,
    Full,
}

impl Groups {
    pub fn expires(&self) -> Option<Instant> {
        self.map.values().map(|g| g.until).min()
    }

    pub fn expire(&mut self, now: Instant) -> u64 {
        let mut dropped = 0;
        self.map.retain(|_, group| {
            if group.until > now {
                return true;
            }
            if group.stored > 0 {
                self.bytes -= group.stored;
                dropped += 1;
            }
            false
        });
        dropped
    }

    pub fn push(&mut self, flow: Flow, part: Fragment<'_>, now: Instant) -> Outcome {
        let key = (flow, part.id);
        let start = part.offset;
        let end = start + part.data.len();
        let limit = if flow.client.is_ipv4() { 65515 } else { 65535 };
        if part.data.is_empty() || part.more && part.data.len() % 8 != 0 || end > limit {
            return Outcome::Invalid;
        }
        if self.map.len() == SLOTS && !self.map.contains_key(&key)
            || self.bytes + part.data.len() > BUDGET
        {
            return Outcome::Full;
        }
        let group = self.map.entry(key).or_insert_with(|| Group {
            until: now + LIFETIME,
            pieces: Vec::new(),
            stored: 0,
            end: None,
        });
        let index = group.pieces.partition_point(|(offset, _)| *offset < start);
        if group.end.is_some_and(|last| !part.more || end >= last)
            || index > 0 && {
                let (offset, bytes) = &group.pieces[index - 1];
                offset + bytes.len() > start
            }
            || group
                .pieces
                .get(index)
                .is_some_and(|(offset, _)| !part.more || end > *offset)
            || group.pieces.len() == PIECES
        {
            // Keep the ID unavailable until the original deadline after overlap.
            self.bytes -= group.stored;
            group.pieces.clear();
            group.stored = 0;
            group.end = Some(0);
            return Outcome::Invalid;
        }
        if !part.more {
            group.end = Some(end);
        }
        group.pieces.insert(index, (start, part.data.into()));
        group.stored += part.data.len();
        self.bytes += part.data.len();
        if group.end != Some(group.stored) {
            return Outcome::Pending;
        }
        let group = self.map.remove(&key).unwrap();
        self.bytes -= group.stored;
        let mut data = Vec::with_capacity(group.stored);
        for (_, bytes) in group.pieces {
            data.extend_from_slice(&bytes);
        }
        Outcome::Datagram(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tun::packet::{self, Transport};

    fn flow(v6: bool) -> Flow {
        if v6 {
            Flow {
                client: "[fdfe:dcba:9876:1::1]:10001".parse().unwrap(),
                remote: "[fdfe:dcba:9876:1::7]:22222".parse().unwrap(),
            }
        } else {
            Flow {
                client: "10.0.0.1:10001".parse().unwrap(),
                remote: "198.18.0.8:22222".parse().unwrap(),
            }
        }
    }

    #[test]
    fn reverse_order_and_maximum_udp_lengths_round_trip() {
        let now = Instant::now();
        let mut groups = Groups::default();
        for v6 in [false, true] {
            let key = flow(v6);
            for mtu in [1280, 1500, 9000] {
                for size in [
                    mtu - 7 - key.ip_len(),
                    mtu * 2 + 1,
                    if v6 { 65527 } else { 65507 },
                ] {
                    let original: Vec<_> = (0..size).map(|x| (x % 251) as u8).collect();
                    let mut frames = vec![];
                    let mut frame = Vec::with_capacity(mtu);
                    key.split_udp(&mut frame, &original, mtu, 0x0001_2345, |p| {
                        frames.push(p.to_vec())
                    });
                    assert!(frames.len() >= 2);
                    assert!(frame.capacity() <= mtu);
                    for (i, frame) in frames.iter().enumerate().rev() {
                        assert!(frame.len() <= mtu);
                        let (src, Transport::Fragment(piece)) = packet::parse(frame).unwrap()
                        else {
                            panic!()
                        };
                        assert_eq!(piece.id, if v6 { 0x12345 } else { 0x2345 });
                        assert_eq!(piece.more, i + 1 < frames.len());
                        let result = groups.push(src, piece, now);
                        if i > 0 {
                            assert!(matches!(result, Outcome::Pending));
                        } else {
                            let Outcome::Datagram(mut bytes) = result else {
                                panic!()
                            };
                            let (route, payload) =
                                packet::udp_packet(frame, src.client.ip(), src.remote.ip(), &bytes)
                                    .unwrap();
                            assert_eq!((route.client, route.remote), (key.remote, key.client));
                            assert_eq!(payload, original);
                            bytes[12] ^= 1;
                            assert!(packet::udp_packet(
                                frame,
                                src.client.ip(),
                                src.remote.ip(),
                                &bytes
                            )
                            .is_none());
                        }
                    }
                    assert_eq!((groups.map.len(), groups.bytes), (0, 0));
                }
            }
        }
    }

    #[test]
    fn overlap_is_discarded_until_expiry_and_storage_is_bounded() {
        let mut groups = Groups::default();
        let now = Instant::now();
        let key = flow(false);
        let base = Fragment {
            id: 1,
            offset: 0,
            more: true,
            data: &[0; 16],
        };
        assert!(matches!(groups.push(key, base, now), Outcome::Pending));
        let overlap = Fragment {
            offset: 8,
            more: false,
            ..base
        };
        assert!(matches!(groups.push(key, overlap, now), Outcome::Invalid));
        assert!(matches!(groups.push(key, base, now), Outcome::Invalid));
        assert_eq!(groups.bytes, 0);
        assert_eq!(groups.expire(now + LIFETIME), 0);
        assert!(matches!(
            groups.push(
                key,
                Fragment {
                    offset: 65528,
                    ..base
                },
                now
            ),
            Outcome::Invalid
        ));
        assert!(matches!(
            groups.push(
                key,
                Fragment {
                    data: &[0; 9],
                    ..base
                },
                now
            ),
            Outcome::Invalid
        ));
        for i in 0..SLOTS {
            assert!(matches!(
                groups.push(
                    key,
                    Fragment {
                        id: i as u32,
                        data: &[0; 8192],
                        ..base
                    },
                    now
                ),
                Outcome::Pending
            ));
        }
        assert_eq!(groups.bytes, BUDGET);
        assert!(matches!(
            groups.push(key, Fragment { id: 100, ..base }, now),
            Outcome::Full
        ));
        assert!(matches!(
            groups.push(
                key,
                Fragment {
                    offset: 8192,
                    ..base
                },
                now
            ),
            Outcome::Full
        ));
        assert_eq!(groups.expire(now + LIFETIME), SLOTS as u64);
        assert_eq!((groups.map.len(), groups.bytes), (0, 0));
    }

    #[test]
    fn atomic_ipv6_is_not_part_of_an_assembly() {
        let mut frame = vec![];
        flow(true).udp(&mut frame, b"separate");
        frame[6] = 44;
        frame[5] += 8;
        frame.splice(40..40, [17, 0, 0, 0, 0, 0, 0, 1]);
        assert!(matches!(
            packet::parse(&frame),
            Some((_, Transport::Udp(b"separate")))
        ));
    }
}
