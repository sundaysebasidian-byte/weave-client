//! Selective acknowledgment on the local TCP leg. A SACK never replaces
//! the cumulative ACK or releases any bytes from the retransmission queue.
use super::packet::Sack;

fn ranges(wire: &[u8]) -> impl Iterator<Item = (u32, u32)> + '_ {
    wire.chunks_exact(8).map(|b| {
        (
            u32::from_be_bytes(b[..4].try_into().unwrap()),
            u32::from_be_bytes(b[4..].try_into().unwrap()),
        )
    })
}

// Kept in the out-of-order buffer only while there is a real gap.
#[derive(Default)]
pub(super) struct Report {
    wire: [u8; 32],
    len: usize,
}

impl Report {
    pub fn option(&self) -> Sack<'_> {
        if self.len == 0 {
            Sack::Off
        } else {
            Sack::Blocks(&self.wire[..self.len])
        }
    }

    pub fn update(&mut self, trigger: Option<u32>, held: impl Iterator<Item = (u32, u32)>) {
        let mut report = Self::default();
        let mut ranks = [usize::MAX; 4];
        // RFC 2018 §4. First report the contiguous range that triggered the
        // ACK, then the most recently reported ranges that are still held.
        for (left, right) in held {
            let contains = |pos: u32| pos.wrapping_sub(left) < right.wrapping_sub(left);
            let rank = if trigger.is_some_and(contains) {
                0
            } else {
                1 + ranges(&self.wire[..self.len])
                    .position(|(pos, _)| contains(pos))
                    .unwrap_or(4)
            };
            let slot = ranks.partition_point(|&r| r <= rank);
            if slot == 4 {
                continue;
            }
            ranks.copy_within(slot..3, slot + 1);
            ranks[slot] = rank;
            let i = slot * 8;
            report.wire.copy_within(i..24, i + 8);
            report.wire[i..i + 4].copy_from_slice(&left.to_be_bytes());
            report.wire[i + 4..i + 8].copy_from_slice(&right.to_be_bytes());
            report.len = (report.len + 8).min(32);
        }
        *self = report;
    }
}

// Offsets from SND.UNA fit within the virtual leg's 32 KiB maximum flight.
// Ignore additional disjoint intervals at capacity. The cumulative ACK and
// normal timeout remain authoritative even if the receiver drops queued data.
#[derive(Default)]
pub(super) struct Score {
    held: Vec<(u16, u16)>,
}

impl Score {
    pub fn advance(&mut self, bytes: usize) {
        self.held.retain_mut(|(l, r)| {
            if usize::from(*l) <= bytes {
                return false;
            }
            *l -= bytes as u16;
            *r -= bytes as u16;
            true
        });
    }

    pub fn update(&mut self, wire: &[u8], oldest: u32, sent: usize) -> bool {
        let mut changed = false;
        for (left, right) in ranges(wire) {
            let l = left.wrapping_sub(oldest) as usize;
            let r = right.wrapping_sub(oldest) as usize;
            if l == 0 || l >= r || r > sent {
                continue;
            }
            let (l, r) = (l as u16, r as u16);
            let i = self.held.partition_point(|&(_, end)| end < l);
            let j = self.held.partition_point(|&(start, _)| start <= r);
            if i == j {
                if self.held.len() == 32 {
                    continue;
                }
                self.held.insert(i, (l, r));
            } else {
                if self.held[i].0 <= l && r <= self.held[i].1 {
                    continue;
                }
                self.held[i] = (l.min(self.held[i].0), r.max(self.held[j - 1].1));
                self.held.drain(i + 1..j);
            }
            changed = true;
        }
        changed
    }

    pub fn first_gap(&self) -> Option<usize> {
        self.held.first().map(|&(l, _)| usize::from(l))
    }

    pub fn lost(&self, mss: usize) -> bool {
        // RFC 6675 IsLost with DupThresh = 3.
        self.held.len() >= 3
            || self
                .held
                .iter()
                .map(|&(l, r)| usize::from(r - l))
                .sum::<usize>()
                > 2 * mss
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn encoded(base: u32, start: u32, end: u32) -> [u8; 8] {
        let mut wire = [0; 8];
        wire[..4].copy_from_slice(&base.wrapping_add(start).to_be_bytes());
        wire[4..].copy_from_slice(&base.wrapping_add(end).to_be_bytes());
        wire
    }

    #[test]
    fn wrap_duplicates_repacketization_and_cumulative_progress() {
        let base = u32::MAX - 30;
        let mut score = Score::default();
        for (l, r) in [(0, 10), (100, 90), (4, 101), (u32::MAX, 12)] {
            assert!(!score.update(&encoded(base, l, r), base, 100));
        }
        assert_eq!(score.first_gap(), None);
        for (l, r) in [(40, 60), (70, 80), (10, 20)] {
            assert!(score.update(&encoded(base, l, r), base, 100));
        }
        assert!(score.lost(32));
        assert!(!score.update(&encoded(base, 42, 55), base, 100));
        assert!(score.update(&encoded(base, 20, 44), base, 100));
        assert_eq!(score.held, [(10, 60), (70, 80)]);
        assert!(!score.lost(32));
        assert!(score.lost(24));
        score.advance(60);
        assert_eq!(score.held, [(10, 20)]);
        score.advance(15);
        assert_eq!(score.first_gap(), None);
    }

    #[test]
    fn many_fragments_are_bounded_without_discarding_cumulative_state() {
        let mut score = Score::default();
        for i in 0..128 {
            score.update(&encoded(0, i * 2 + 1, i * 2 + 2), 0, 256);
        }
        assert_eq!(score.held.len(), 32);
        assert_eq!(score.first_gap(), Some(1));
        assert!(score.update(&encoded(0, 1, 250), 0, 256));
        assert_eq!(score.held, [(1, 250)]);
        score.advance(256);
        assert!(score.held.is_empty());
    }
}
