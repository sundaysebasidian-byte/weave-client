use super::{Answer, DnsStats, Flight, LocalKey, RecordAnswer, CAPACITY};
use std::borrow::Borrow;
use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap, HashSet};
use std::hash::{Hash, Hasher};
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::Arc;
use std::time::Instant;

struct Cached {
    name: Box<str>,
    answer: Answer,
    reused: AtomicBool,
}

// Both indices own the same record and store only a pointer per slot.
struct ByName(Arc<Cached>);
impl Borrow<str> for ByName {
    fn borrow(&self) -> &str {
        &self.0.name
    }
}
impl Hash for ByName {
    fn hash<H: Hasher>(&self, state: &mut H) {
        self.0.name.hash(state)
    }
}
impl PartialEq for ByName {
    fn eq(&self, other: &Self) -> bool {
        self.0.name == other.0.name
    }
}
impl Eq for ByName {}

struct ByExpiry(Arc<Cached>);
impl Ord for ByExpiry {
    fn cmp(&self, other: &Self) -> Ordering {
        // BinaryHeap pops the greatest key first.
        other.0.answer.expires.cmp(&self.0.answer.expires)
    }
}
impl PartialOrd for ByExpiry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}
impl PartialEq for ByExpiry {
    fn eq(&self, other: &Self) -> bool {
        self.0.answer.expires == other.0.answer.expires
    }
}
impl Eq for ByExpiry {}

#[derive(Default)]
pub(super) struct State {
    records: HashSet<ByName>,
    expires: BinaryHeap<ByExpiry>,
    frequent: BinaryHeap<ByExpiry>,
    pub(super) flights: HashMap<Box<str>, Option<Arc<Flight>>>,
    // Larger record sets are separately bounded and allocated only on use.
    other: HashMap<LocalKey, Arc<RecordAnswer>>,
    pub(super) record_flights: usize,
    pub(super) stats: DnsStats,
}

impl State {
    pub(super) fn trim_memory(&mut self) {
        self.records = HashSet::new();
        self.expires = BinaryHeap::new();
        self.frequent = BinaryHeap::new();
        self.flights.shrink_to_fit();
        self.other = HashMap::new();
    }

    fn evict(&mut self) {
        // One-off names must not evict a whole working set. Defer promotion
        // until pressure, keeping hits free of heap changes. Both heaps use
        // the original DNS expiry and share the same total capacity.
        let victim = loop {
            let candidate = self.expires.pop().unwrap();
            if !candidate.0.reused.load(Relaxed) {
                break candidate;
            }
            if self.frequent.len() == CAPACITY / 2 {
                let victim = self.frequent.pop().unwrap();
                self.frequent.push(candidate);
                break victim;
            }
            self.frequent.push(candidate);
        };
        self.records.remove(victim.0.name.as_ref());
        self.stats.evictions += 1;
    }

    fn expire(&mut self, now: Instant) {
        for heap in [&mut self.expires, &mut self.frequent] {
            while heap.peek().is_some_and(|item| item.0.answer.expires <= now) {
                let ByExpiry(record) = heap.pop().unwrap();
                self.records.remove(record.name.as_ref());
                self.stats.expired += 1;
            }
        }
    }

    pub(super) fn entries(&mut self, now: Instant) -> usize {
        self.expire(now);
        self.expire_records(now);
        self.records.len() + self.other.len()
    }

    fn expire_records(&mut self, now: Instant) {
        let before = self.other.len();
        self.other.retain(|_, set| set.expires > now);
        self.stats.expired += (before - self.other.len()) as u64;
    }

    pub(super) fn record(&mut self, key: &LocalKey, now: Instant) -> Option<Arc<RecordAnswer>> {
        let hit = self.other.get(key)?;
        if hit.expires <= now {
            self.other.remove(key);
            self.stats.expired += 1;
            return None;
        }
        self.stats.hits += 1;
        Some(hit.clone())
    }

    pub(super) fn store_record(
        &mut self,
        key: &LocalKey,
        answer: &Arc<RecordAnswer>,
        now: Instant,
    ) {
        if answer.expires <= now {
            return;
        }
        if self.other.len() == 64 {
            self.expire_records(now);
            if self.other.len() == 64 {
                let first = self
                    .other
                    .iter()
                    .min_by_key(|(_, set)| set.expires)
                    .unwrap()
                    .0
                    .clone();
                self.other.remove(&first);
                self.stats.evictions += 1;
            }
        }
        self.other.insert(key.clone(), answer.clone());
    }

    pub(super) fn get(&mut self, name: &str, now: Instant) -> Option<Answer> {
        self.expire(now);
        let hit = &self.records.get(name)?.0;
        hit.reused.store(true, Relaxed);
        self.stats.hits += 1;
        Some(hit.answer.clone())
    }

    // The TUN owner already coalesces by (name, type). Only address
    // lookups can also be in flight on a direct outbound socket.
    pub(super) fn reserve(&mut self, keys: &[&LocalKey], now: Instant) -> bool {
        self.expire(now);
        if self.flights.len() + self.record_flights + keys.len() > CAPACITY
            || keys.iter().any(|key| {
                key.record.is_none()
                    && (self.records.contains(key.name.as_str())
                        || self.flights.contains_key(key.name.as_str()))
            })
        {
            return false;
        }
        for key in keys {
            if key.record.is_some() {
                self.record_flights += 1;
            } else {
                self.flights.insert(key.name.as_str().into(), None);
            }
        }
        self.stats.misses += keys.len() as u64;
        true
    }

    // Called by the flight owner only for a name that missed the cache.
    pub(super) fn insert(&mut self, name: Box<str>, answer: &Answer, now: Instant) {
        if answer.expires <= now {
            return;
        }
        self.expire(now);
        if self.records.len() == CAPACITY {
            self.evict();
        }
        let record = Arc::new(Cached {
            name,
            answer: answer.clone(),
            reused: AtomicBool::new(false),
        });
        self.expires.push(ByExpiry(record.clone()));
        self.records.insert(ByName(record));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::Ipv4Addr;
    use std::time::Duration;

    #[test]
    fn equal_deadlines_and_refresh_do_not_leave_old_names_in_either_index() {
        let mut cache = State::default();
        let now = Instant::now();
        let expires = now + Duration::from_secs(1);
        let mut answer = Answer {
            ips: Arc::from([Ipv4Addr::LOCALHOST.into()]),
            expires,
            nxdomain: false,
        };
        cache.insert("alpha.test".into(), &answer, now);
        cache.insert("beta.test".into(), &answer, now);
        let held = cache.get("beta.test", now).unwrap();
        assert_eq!(cache.entries(expires), 0);
        assert_eq!(Arc::strong_count(&answer.ips), 2);
        assert_eq!(held.ips, answer.ips);
        cache.insert("alpha.test".into(), &answer, expires);
        assert_eq!(cache.entries(expires), 0);
        answer.expires += Duration::from_secs(20);
        cache.insert("beta.test".into(), &answer, expires);
        assert!(cache.get("beta.test", expires).is_some());
        assert_eq!(cache.records.len(), cache.expires.len());
        assert_eq!(cache.stats.expired, 2);
    }

    #[test]
    fn pressure_removes_the_soonest_expiry_even_if_inserted_last() {
        let mut cache = State::default();
        let now = Instant::now();
        let mut a = Answer {
            ips: Arc::from([]),
            expires: now + Duration::from_secs(10),
            nxdomain: true,
        };
        for i in 0..CAPACITY - 1 {
            cache.insert(format!("{i}.test").into(), &a, now);
        }
        a.expires -= Duration::from_secs(1);
        cache.insert("early.test".into(), &a, now);
        cache.insert("new.test".into(), &a, now);
        assert!(cache.get("early.test", now).is_none());
        assert!(cache.get("new.test", now).unwrap().nxdomain);
        assert_eq!(cache.entries(now), CAPACITY);
        assert_eq!(cache.stats.evictions, 1);
        assert_eq!(cache.entries(a.expires), CAPACITY - 1);
        assert_eq!(cache.stats.expired, 1);
    }

    #[test]
    fn promotion_respects_dns_expiry_and_both_indexes_stay_bounded() {
        let mut cache = State::default();
        let now = Instant::now();
        let mut answer = Answer {
            ips: Arc::from([Ipv4Addr::LOCALHOST.into()]),
            expires: now + Duration::from_secs(1),
            nxdomain: false,
        };
        cache.insert("popular.test".into(), &answer, now);
        assert!(cache.get("popular.test", now).is_some());
        answer.expires += Duration::from_secs(60);
        for i in 1..=CAPACITY {
            cache.insert(format!("first{i}.test").into(), &answer, now);
        }
        assert_eq!(cache.frequent.len(), 1);
        assert!(cache.get("popular.test", now).is_some());
        let later = now + Duration::from_secs(1);
        assert!(cache.get("popular.test", later).is_none());
        assert_eq!(cache.frequent.len(), 0);
        assert_eq!((cache.stats.evictions, cache.stats.expired), (1, 1));
        for i in 0..4 * CAPACITY {
            let name = format!("warm{i}.test");
            cache.insert(name.clone().into(), &answer, later);
            assert!(cache.get(&name, later).is_some());
            assert_eq!(cache.entries(later), CAPACITY);
            assert_eq!(cache.frequent.len() + cache.expires.len(), CAPACITY);
            assert!(cache.frequent.len() <= CAPACITY / 2);
        }
        assert_eq!(cache.frequent.len(), CAPACITY / 2);
        cache.trim_memory();
        assert_eq!(cache.entries(later), 0);
        assert_eq!(
            (cache.frequent.capacity(), cache.expires.capacity()),
            (0, 0)
        );
        assert_eq!(Arc::strong_count(&answer.ips), 1);
    }
}
