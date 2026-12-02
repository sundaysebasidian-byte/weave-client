//! Prepared, stable-order substring search for an installed application catalog.
//! Rust only decides ASCII/ASCII comparisons. The caller retains the JVM strings
//! and checks ambiguous rows with the exact Android ignoreCase implementation.
//! No strings cross the boundary on each keystroke except the search term.
use std::ops::Range;

const NON_ASCII: u32 = u32::MAX;

#[derive(Debug, PartialEq, Eq)]
pub enum BuildError {
    CatalogTooLarge,
}

#[derive(Clone, Copy)]
struct Field {
    end: u32,
    start: u32,
}

#[derive(Default)]
pub struct Catalog {
    folded: Vec<u8>,
    rows: Vec<[Field; 2]>,
}

impl Catalog {
    /// Append one catalog row, preserving duplicates. Non-ASCII fields cost no bytes.
    pub fn push(&mut self, label: &str, package: &str) -> Result<(), BuildError> {
        let required = [label, package]
            .iter()
            .filter(|s| s.is_ascii())
            .try_fold(self.folded.len(), |n, s| n.checked_add(s.len()))
            .ok_or(BuildError::CatalogTooLarge)?;
        if required >= NON_ASCII as usize {
            return Err(BuildError::CatalogTooLarge);
        }
        let mut fields = [Field {
            start: NON_ASCII,
            end: NON_ASCII,
        }; 2];
        for (dst, s) in fields.iter_mut().zip([label, package]) {
            if s.is_ascii() {
                let start = self.folded.len() as u32;
                self.folded
                    .extend(s.bytes().map(|b| b.to_ascii_lowercase()));
                *dst = Field {
                    start,
                    end: self.folded.len() as u32,
                };
            }
        }
        self.rows.push(fields);
        Ok(())
    }
    pub fn len(&self) -> usize {
        self.rows.len()
    }
    pub fn is_empty(&self) -> bool {
        self.rows.is_empty()
    }
    pub fn heap_capacity_bytes(&self) -> usize {
        self.folded.capacity() + self.rows.capacity() * std::mem::size_of::<[Field; 2]>()
    }
    /// Caller checks cancellation between successive <=128-row ranges. Reuse the
    /// output buffer; each byte is a decision at the corresponding row offset.
    pub fn scan(&self, range: Range<usize>, term: &Query, out: &mut Vec<Decision>) {
        out.clear();
        for fields in &self.rows[range] {
            let decision = match &term.0 {
                Some(q) if q.is_empty() => Decision::Match,
                None => Decision::JvmCheck,
                Some(q) => {
                    let mut decision = Decision::Miss;
                    for field in fields {
                        if field.start == NON_ASCII {
                            decision = Decision::JvmCheck;
                            continue;
                        }
                        let input = &self.folded[field.start as usize..field.end as usize];
                        if contains(input, q) {
                            decision = Decision::Match;
                            break;
                        }
                    }
                    decision
                }
            };
            out.push(decision);
        }
    }
}

pub struct Query(Option<Vec<u8>>);
impl Query {
    pub fn new(q: &str) -> Self {
        Self(
            q.is_ascii()
                .then(|| q.bytes().map(|b| b.to_ascii_lowercase()).collect()),
        )
    }
    pub fn requires_full_jvm_scan(&self) -> bool {
        self.0.is_none()
    }
}
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Decision {
    Miss,
    Match,
    JvmCheck,
}

fn contains(h: &[u8], q: &[u8]) -> bool {
    if q.len() > h.len() {
        return false;
    }
    let (first, tail) = q.split_first().expect("empty queries bypass contains");
    h[..=h.len() - q.len()]
        .iter()
        .enumerate()
        .any(|(idx, c)| c == first && &h[idx + 1..idx + q.len()] == tail)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn preserves_unicode_uncertainty_and_order() {
        use Decision::*;
        let mut c = Catalog::default();
        for (l, p) in [
            ("Music", "com.a"),
            ("中文", "com.music"),
            ("K", "p"),
            ("İ", "p"),
            ("ſ", "p"),
            ("🚀", "p"),
            ("Music", "com.a"),
            ("abc", "def"),
        ] {
            c.push(l, p).unwrap();
        }
        let mut d = vec![];
        c.scan(0..8, &Query::new("MuSiC"), &mut d);
        assert_eq!(
            d,
            [Match, Match, JvmCheck, JvmCheck, JvmCheck, JvmCheck, Match, Miss]
        );
        c.scan(7..8, &Query::new("cd"), &mut d);
        assert_eq!(d, [Miss]);
        c.scan(0..8, &Query::new(""), &mut d);
        assert_eq!(d, [Match; 8]);
        c.scan(0..8, &Query::new("𝔄"), &mut d);
        assert_eq!(d, [JvmCheck; 8]);
    }
    #[test]
    fn compared_with_reference_across_batches() {
        let mut c = Catalog::default();
        let rows: Vec<_> = (0..4099)
            .map(|i| {
                (
                    format!("Editor {i}"),
                    format!("ORG.example.{}", (i * 19) % 67),
                )
            })
            .collect();
        for (l, p) in &rows {
            c.push(l, p).unwrap();
        }
        for raw in [
            "",
            "eDiToR",
            ".",
            "17",
            "ORG.ExAmPlE.1",
            "zzzzzz",
            " ",
            "99",
            "\u{0}",
        ] {
            let q = Query::new(raw);
            let mut d = vec![];
            for start in (0..rows.len()).step_by(128) {
                c.scan(start..(start + 128).min(rows.len()), &q, &mut d);
                for (n, decision) in d.iter().enumerate() {
                    let (l, p) = &rows[start + n];
                    let t = raw.to_ascii_lowercase();
                    let reference =
                        l.to_ascii_lowercase().contains(&t) || p.to_ascii_lowercase().contains(&t);
                    assert_eq!(*decision == Decision::Match, reference);
                }
            }
        }
    }
}
