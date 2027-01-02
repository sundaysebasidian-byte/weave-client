//! Only combine encrypted DNS queries that were already waiting for a busy endpoint.
//! The first waiter owns the write. Other callers never share its TLS handle.
use super::{
    invalid, packet, read_frame, remaining, stream, Permit, Query, Reply, Secure, MAX_ACTIVE,
};
use std::io::{self, ErrorKind};
use std::sync::atomic::Ordering::Relaxed;
use std::sync::mpsc;
use std::time::Instant;

pub(super) const MAX_NAMES: usize = 8;

type Replies = (Reply, Option<Reply>);

pub(super) enum Admission<'a> {
    Single(Permit<'a>),
    Batched(Replies),
}

pub(super) struct Batch {
    generation: u64,
    id: u64,
    deadline: Instant,
    followers: Vec<Follower>,
}

struct Follower {
    name: Box<str>,
    kind: Option<u16>,
    result: mpsc::Sender<io::Result<Replies>>,
}

impl Secure {
    pub(in crate::dns) fn group_size(&self) -> usize {
        // HTTP/1.1 replies are ordered. A smaller write limits head-of-line blocking.
        if self.path.is_some() {
            4
        } else {
            MAX_NAMES
        }
    }

    pub(super) fn acquire(
        &self,
        server: &Query<'_>,
        name: &str,
        kind: Option<u16>,
        deadline: Instant,
    ) -> io::Result<Admission<'_>> {
        let mut p = self.connections.pool.lock().unwrap();
        let mut followers = Vec::new();
        if p.active == MAX_ACTIVE {
            let budget = remaining(deadline)?;
            let id = self.counters.waits.fetch_add(1, Relaxed);
            let limit = self.group_size();
            if let Some(batch) = p.pending.last_mut().filter(|b| {
                b.generation == self.generation
                    && b.followers.len() + 1 < limit
                    && b.deadline <= deadline
            }) {
                let (tx, rx) = mpsc::channel();
                batch.followers.push(Follower {
                    name: name.into(),
                    kind,
                    result: tx,
                });
                drop(p);
                let answers = rx
                    .recv_timeout(remaining(deadline)?)
                    .map_err(|_| ErrorKind::TimedOut)??;
                remaining(deadline)?;
                return Ok(Admission::Batched(answers));
            }
            p.pending.push(Batch {
                generation: self.generation,
                id,
                deadline,
                followers: Vec::new(),
            });
            (p, _) = self
                .connections
                .available
                .wait_timeout_while(p, budget, |pool| pool.active == MAX_ACTIVE)
                .unwrap();
            let index = p
                .pending
                .iter()
                .position(|b| b.generation == self.generation && b.id == id)
                .unwrap();
            followers = p.pending.remove(index).followers;
            if p.active == MAX_ACTIVE {
                return Err(ErrorKind::TimedOut.into());
            }
        }
        p.active += 1;
        self.counters.peak.fetch_max(p.active, Relaxed);
        drop(p);
        let permit = Permit(self);
        if followers.is_empty() {
            return Ok(Admission::Single(permit));
        }

        let names =
            std::iter::once((name, kind)).chain(followers.iter().map(|f| (&*f.name, f.kind)));
        let result = self.exchange_batch(server, names, deadline);
        let mut replies = match result {
            Ok(replies) => replies.into_iter(),
            Err(e) => {
                for f in followers {
                    let _ = f.result.send(Err(e.kind().into()));
                }
                return Err(e);
            }
        };
        let mut take = |kind: Option<u16>| {
            let first = replies.next().unwrap();
            (first, kind.is_none().then(|| replies.next().unwrap()))
        };
        let own = take(kind);
        if self.path.is_none() {
            self.counters
                .dot_batched
                .fetch_add(followers.len() as u64, Relaxed);
        }
        for f in followers {
            let _ = f.result.send(Ok(take(f.kind)));
        }
        Ok(Admission::Batched(own))
    }

    // A TUN worker can already have a compatible group in hand. Use the
    // same connection cap and deadline as individually submitted questions.
    pub(in crate::dns) fn queued(
        &self,
        server: &Query<'_>,
        names: &[(&str, Option<u16>)],
        deadline: Instant,
    ) -> io::Result<Vec<Reply>> {
        let mut p = self.connections.pool.lock().unwrap();
        if p.active == MAX_ACTIVE {
            self.counters.waits.fetch_add(1, Relaxed);
            (p, _) = self
                .connections
                .available
                .wait_timeout_while(p, remaining(deadline)?, |pool| pool.active == MAX_ACTIVE)
                .unwrap();
            if p.active == MAX_ACTIVE {
                return Err(ErrorKind::TimedOut.into());
            }
        }
        p.active += 1;
        self.counters.peak.fetch_max(p.active, Relaxed);
        drop(p);
        let _permit = Permit(self);
        let replies = self.exchange_batch(server, names.iter().copied(), deadline)?;
        if self.path.is_none() {
            self.counters
                .dot_batched
                .fetch_add(names.len() as u64 - 1, Relaxed);
        }
        Ok(replies)
    }

    fn exchange_batch<'a>(
        &self,
        server: &Query<'_>,
        names: impl Iterator<Item = (&'a str, Option<u16>)>,
        deadline: Instant,
    ) -> io::Result<Vec<Reply>> {
        let mut questions = Vec::with_capacity(names.size_hint().0 * 2);
        let mut size = 0;
        for (host, family) in names {
            let kinds = match family {
                Some(ref k) => std::slice::from_ref(k),
                None => &[packet::A, packet::AAAA][..],
            };
            for &qtype in kinds {
                questions.push((host, qtype));
                size += packet::question_len(host) + 2;
            }
        }
        if let Some(path) = &self.path {
            let mut replies: Vec<_> = questions.iter().map(|_| Reply::Failure).collect();
            self.http_questions(server, path, &questions, deadline, &mut replies)?;
            return Ok(replies);
        }
        let mut request = Vec::with_capacity(size);
        let first = u16::from_be_bytes(crate::random::bytes()?);
        for (index, &(host, qtype)) in questions.iter().enumerate() {
            let id = first.wrapping_add(index as u16).to_be_bytes();
            stream::push(&mut request, id, host, qtype);
        }
        let mut session = self.start(server, &request, deadline)?;
        let mut replies: Vec<Option<Reply>> = (0..questions.len()).map(|_| None).collect();
        for _ in 0..questions.len() {
            remaining(deadline)?;
            read_frame(&mut session.reader, |frame| {
                let id = [frame[0], frame[1]];
                let index = u16::from_be_bytes(id).wrapping_sub(first) as usize;
                let &(host, qtype) = questions.get(index).ok_or_else(invalid)?;
                if replies[index].is_some() {
                    return Err(invalid());
                }
                let reply = packet::decode(frame, id, host, qtype)?;
                if matches!(reply, Reply::Truncated) {
                    return Err(invalid());
                }
                replies[index] = Some(reply);
                Ok(())
            })?;
        }
        remaining(deadline)?;
        self.finish(session, true)?;
        Ok(replies.into_iter().map(Option::unwrap).collect())
    }
}
