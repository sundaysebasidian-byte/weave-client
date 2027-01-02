//! Out-of-order TCP data on the device leg. Only allocate for a real gap.
use super::packet::{Segment, FIN};
use std::collections::VecDeque;

const MAX_PIECES: usize = 64;

struct Piece {
    seq: u32,
    bytes: Box<[u8]>,
}

#[derive(Default)]
pub(super) struct Ahead {
    pieces: VecDeque<Piece>,
    fin: Option<u32>,
    pub report: super::sack::Report,
}

impl Ahead {
    pub fn bytes(&self) -> usize {
        self.pieces.iter().map(|p| p.bytes.len()).sum()
    }

    pub fn until_fin(&self, next: u32) -> usize {
        self.fin
            .map_or(usize::MAX, |s| s.wrapping_sub(next) as usize)
    }

    // Every saved byte is inside the advertised receive window. Relative
    // offsets stay ordered when the absolute sequence number wraps at 2^32.
    pub fn save(&mut self, next: u32, window: usize, seg: Segment<'_>) {
        let from = seg.seq.wrapping_sub(next) as usize;
        let last = from + seg.data.len();
        if seg.flags & FIN != 0 && last < window && self.fin.is_none() {
            self.fin = Some(next.wrapping_add(last as u32));
        }
        let end = last.min(window).min(self.until_fin(next));
        let mut pos = from;
        let mut index = 0;
        while pos < end && self.pieces.len() < MAX_PIECES {
            let mut stop = end;
            if let Some(piece) = self.pieces.get(index) {
                let at = piece.seq.wrapping_sub(next) as usize;
                if at <= pos {
                    pos = pos.max(at + piece.bytes.len());
                    index += 1;
                    continue;
                }
                stop = stop.min(at);
            }
            self.pieces.insert(
                index,
                Piece {
                    seq: next.wrapping_add(pos as u32),
                    bytes: seg.data[pos - from..stop - from].into(),
                },
            );
            pos = stop;
            index += 1;
        }
    }

    pub fn report_held(&mut self, next: u32, trigger: Option<u32>) {
        let limit = self.until_fin(next);
        let mut pieces = self.pieces.iter().peekable();
        let contiguous = std::iter::from_fn(|| {
            let piece = pieces.next()?;
            let left = piece.seq;
            let mut end = left.wrapping_sub(next) as usize;
            if end >= limit {
                return None;
            }
            end += piece.bytes.len();
            while let Some(part) = pieces.next_if(|p| p.seq.wrapping_sub(next) as usize == end) {
                end += part.bytes.len();
            }
            Some((left, next.wrapping_add(end.min(limit) as u32)))
        });
        self.report.update(trigger, contiguous);
    }

    pub fn drain(&mut self, next: &mut u32, upload: &mut VecDeque<u8>) {
        while let Some(piece) = self.pieces.front() {
            let skip = next.wrapping_sub(piece.seq) as usize;
            if skip > u16::MAX as usize {
                break;
            }
            let piece = self.pieces.pop_front().unwrap();
            if skip < piece.bytes.len() {
                let n = (piece.bytes.len() - skip).min(self.until_fin(*next));
                upload.extend(&piece.bytes[skip..skip + n]);
                *next = next.wrapping_add(n as u32);
            }
        }
    }

    pub fn empty(&self) -> bool {
        self.pieces.is_empty() && self.fin.is_none()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tun::packet::ACK;

    fn piece(seq: u32, data: &[u8]) -> Segment<'_> {
        Segment {
            seq,
            ack: 0,
            flags: ACK,
            window: 1,
            mss: None,
            sack: Default::default(),
            data,
        }
    }

    #[test]
    fn clip_at_right_edge_and_cap_the_number_of_disjoint_ranges() {
        let mut a = Ahead::default();
        let mut next = u32::MAX - 8;
        let mut data = VecDeque::new();
        a.save(
            next,
            8,
            Segment {
                flags: FIN | ACK,
                ..piece(next.wrapping_add(4), b"abcdefgh")
            },
        );
        assert_eq!(a.bytes(), 4);
        assert_eq!(a.fin, None);
        next = next.wrapping_add(4);
        a.drain(&mut next, &mut data);
        assert_eq!(data, b"abcd");
        assert!(a.empty());
        for i in 1..=512 {
            a.save(next, 65535, piece(next.wrapping_add(i * 2), b"x"));
        }
        assert_eq!(a.bytes(), MAX_PIECES);
        assert_eq!(a.pieces.len(), MAX_PIECES);
    }

    #[test]
    fn shuffled_overlaps_never_duplicate_payload_or_strand_a_contiguous_piece() {
        let expected = (0..4096).map(|n| (n % 251) as u8).collect::<Vec<_>>();
        for start in [0, u32::MAX - 2048, u32::MAX] {
            for step in [1, 3, 7, 17, 29, 31] {
                let mut queue = Ahead::default();
                for i in 0..32 {
                    let at = 1 + (i * step % 32) * 128;
                    let seg = piece(
                        start.wrapping_add(at as u32),
                        &expected[at..(at + 160).min(4096)],
                    );
                    queue.save(start, 4096, seg);
                    queue.save(start, 4096, seg);
                }
                assert_eq!(queue.bytes(), 4095);
                let mut next = start.wrapping_add(1);
                let mut out = VecDeque::from([expected[0]]);
                queue.drain(&mut next, &mut out);
                assert!(queue.empty());
                assert_eq!(next, start.wrapping_add(4096));
                assert_eq!(out, expected);
            }
        }
    }
}
