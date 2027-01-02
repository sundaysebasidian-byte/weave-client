//! Only combine DoT queries that were already waiting for a busy endpoint.
//! The first waiter owns the write. Other callers never share its TLS handle.
use super::{invalid, packet, read_dot, remaining, Permit, Reply, Secure, MAX_ACTIVE};
use std::io::{self, ErrorKind};
use std::net::SocketAddr;
use std::sync::mpsc;
use std::time::Instant;

const MAX_NAMES: usize = 8;

type Replies = (Reply, Option<Reply>);

pub(super) enum Admission<'a> {
    Single(Permit<'a>),
    Batched(Replies),
}

pub(super) struct Batch {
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
    pub(super) fn acquire(
        &self,
        server: SocketAddr,
        name: &str,
        kind: Option<u16>,
        deadline: Instant,
    ) -> io::Result<Admission<'_>> {
        let mut p = self.pool.lock().unwrap();
        let mut followers = Vec::new();
        if p.active == MAX_ACTIVE {
            let budget = remaining(deadline)?;
            p.waits += 1;
            let id = p.waits;
            if self.path.is_none() {
                if let Some(batch) = p
                    .pending
                    .last_mut()
                    .filter(|b| b.followers.len() + 1 < MAX_NAMES && b.deadline <= deadline)
                {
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
                    id,
                    deadline,
                    followers: Vec::new(),
                });
            }
            (p, _) = self
                .available
                .wait_timeout_while(p, budget, |pool| pool.active == MAX_ACTIVE)
                .unwrap();
            if self.path.is_none() {
                let index = p.pending.iter().position(|b| b.id == id).unwrap();
                followers = p.pending.remove(index).followers;
            }
            if p.active == MAX_ACTIVE {
                return Err(ErrorKind::TimedOut.into());
            }
        }
        p.active += 1;
        p.peak = p.peak.max(p.active);
        drop(p);
        let permit = Permit(self);
        if followers.is_empty() {
            return Ok(Admission::Single(permit));
        }

        let result = self.dot_batch(server, name, kind, deadline, &followers);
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
        self.pool.lock().unwrap().dot_batched += followers.len() as u64;
        for f in followers {
            let _ = f.result.send(Ok(take(f.kind)));
        }
        Ok(Admission::Batched(own))
    }

    fn dot_batch(
        &self,
        server: SocketAddr,
        name: &str,
        kind: Option<u16>,
        deadline: Instant,
        followers: &[Follower],
    ) -> io::Result<Vec<Reply>> {
        let names =
            std::iter::once((name, kind)).chain(followers.iter().map(|f| (&*f.name, f.kind)));
        let mut questions = Vec::with_capacity((followers.len() + 1) * 2);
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
        let mut request = Vec::with_capacity(size);
        let first = u16::from_be_bytes(crate::random::bytes()?);
        for (index, &(host, qtype)) in questions.iter().enumerate() {
            let id = first.wrapping_add(index as u16).to_be_bytes();
            request.extend((packet::question_len(host) as u16).to_be_bytes());
            packet::push_question(&mut request, id, host, qtype);
        }
        let mut session = self.start(server, &request, deadline)?;
        let mut replies: Vec<Option<Reply>> = (0..questions.len()).map(|_| None).collect();
        for _ in 0..questions.len() {
            remaining(deadline)?;
            read_dot(&mut session.reader, |frame| {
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
