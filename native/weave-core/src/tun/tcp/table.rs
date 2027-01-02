//! Keep sessions contiguous and index socket notifications by slot. Only
//! revisit registration for streams affected by input, readiness or a timer.
use super::{io, Dns, Flow, Instant, Output, Ready, Session};
use std::collections::HashMap;
#[cfg(unix)]
use std::os::fd::AsRawFd;

#[derive(Default)]
pub(in crate::tun) struct Table {
    peers: Vec<Session>,
    detached: usize,
    limit: usize,
    flows: HashMap<Flow, usize>,
    #[cfg(unix)]
    index: Option<Index>,
}

#[cfg(unix)]
#[derive(Default)]
struct Index {
    sockets: HashMap<usize, usize>,
    changed: Vec<usize>,
    next: Option<Instant>,
}

#[cfg(unix)]
impl Index {
    fn schedule(&mut self, slot: usize, peer: &mut Session) {
        if peer.queued.is_none() {
            // One pending visit per entry, including at most 512 closing records.
            peer.queued = Some(self.changed.len() as u16);
            self.changed.push(slot);
        }
    }

    fn register(&mut self, slot: usize, peer: &mut Session) {
        if let Some(socket) = &peer.remote {
            self.sockets.insert(socket.as_raw_fd() as usize, slot);
        }
        self.schedule(slot, peer);
    }

    fn unregister(&mut self, slot: usize, peers: &mut [Session]) {
        if let Some(socket) = &peers[slot].remote {
            self.sockets.remove(&(socket.as_raw_fd() as usize));
        }
        if let Some(position) = peers[slot].queued {
            self.changed.swap_remove(usize::from(position));
            if let Some(&displaced) = self.changed.get(usize::from(position)) {
                peers[displaced].queued = Some(position);
            }
        }
        // The last peer will take this slot, even if it is waiting to run.
        if slot + 1 != peers.len() {
            let last = peers.last().unwrap();
            if let Some(position) = last.queued {
                self.changed[usize::from(position)] = slot;
            }
            if let Some(socket) = &last.remote {
                self.sockets.insert(socket.as_raw_fd() as usize, slot);
            }
        }
    }

    fn watch(
        &mut self,
        peers: &mut [Session],
        ready: &mut Ready,
        now: Instant,
        end: Instant,
    ) -> io::Result<Instant> {
        for &slot in &self.changed {
            peers[slot].watch(ready)?;
        }
        let mut count = 0;
        for i in 0..self.changed.len() {
            let slot = self.changed[i];
            let peer = &mut peers[slot];
            let deadline = peer.deadline();
            self.next = Some(deadline.min(self.next.unwrap_or(deadline)));
            // Flush pending ACKs and coalesced writes without sleeping.
            peer.queued = peer.immediate().then_some(count as u16);
            if peer.queued.is_some() {
                self.changed[count] = slot;
                count += 1;
            }
        }
        self.changed.truncate(count);
        Ok(if count != 0 {
            now
        } else {
            end.min(self.next.unwrap_or(end))
        })
    }

    fn wake(&mut self, peers: &mut [Session], events: &[usize], now: Instant) {
        if self.next.is_some_and(|t| t <= now) {
            self.next = None;
            for (slot, peer) in peers.iter_mut().enumerate() {
                let due = peer.deadline();
                if due <= now {
                    self.schedule(slot, peer)
                } else {
                    self.next = Some(due.min(self.next.unwrap_or(due)))
                }
            }
        }
        for id in events {
            let slot = self.sockets[id];
            peers[slot].notified = true;
            self.schedule(slot, &mut peers[slot]);
        }
    }
}

impl Table {
    pub fn new(limit: usize) -> Self {
        Self {
            limit,
            ..Self::default()
        }
    }

    pub fn len(&self) -> usize {
        self.peers.len() - self.detached
    }

    // A missing last ACK must not pin an upstream or its buffers. Keep the
    // original TCP sequence space and timer until the FIN is acknowledged.
    // If this separate allowance fills, retain the regular admission bound.
    pub fn detach(&mut self, key: &Flow) {
        if self.detached == self.limit {
            return;
        }
        let peer = &mut self.peers[self.flows[key]];
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index
                .sockets
                .remove(&(peer.remote.as_ref().unwrap().as_raw_fd() as usize));
        }
        peer.interest = Default::default();
        peer.remote = None;
        peer.trim_memory();
        peer.detached = true;
        self.detached += 1;
    }

    pub fn buffer_bytes(&self) -> usize {
        self.peers.iter().map(Session::buffer_bytes).sum()
    }

    pub fn trim_memory(&mut self) {
        for peer in &mut self.peers {
            peer.trim_memory();
        }
        self.peers.shrink_to_fit();
        self.flows.shrink_to_fit();
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index.sockets.shrink_to_fit();
            index.changed.shrink_to_fit();
        }
    }

    pub fn insert(&mut self, peer: Session) {
        let slot = self.peers.len();
        self.flows.insert(peer.flow, slot);
        self.peers.push(peer);
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index.register(slot, &mut self.peers[slot]);
        }
    }

    pub fn get_mut(&mut self, key: &Flow) -> Option<&mut Session> {
        let &slot = self.flows.get(key)?;
        let peer = &mut self.peers[slot];
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index.schedule(slot, peer);
        }
        Some(peer)
    }

    pub fn remove(&mut self, key: &Flow) {
        self.remove_slot(self.flows[key]);
    }

    fn remove_slot(&mut self, slot: usize) {
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index.unregister(slot, &mut self.peers);
        }
        let peer = self.peers.swap_remove(slot);
        self.detached -= usize::from(peer.detached);
        self.flows.remove(&peer.flow);
        if let Some(moved) = self.peers.get(slot) {
            *self.flows.get_mut(&moved.flow).unwrap() = slot;
        }
    }

    pub fn watch(
        &mut self,
        ready: &mut Ready,
        now: Instant,
        mut end: Instant,
    ) -> io::Result<Instant> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        ready.streams(self.len())?;
        #[cfg(unix)]
        if ready.stream_events().is_some() {
            let index = self.index.get_or_insert_with(|| {
                let mut index = Index::default();
                for (slot, peer) in self.peers.iter_mut().enumerate() {
                    index.register(slot, peer);
                }
                index
            });
            return index.watch(&mut self.peers, ready, now, end);
        }
        for peer in &mut self.peers {
            peer.watch(ready)?;
            end = if peer.immediate() {
                now
            } else {
                end.min(peer.deadline())
            };
        }
        Ok(end)
    }

    pub fn poll(
        &mut self,
        ready: &Ready,
        buf: &mut [u8],
        dns: &mut Dns<'_>,
        now: Instant,
        out: &mut Output<'_>,
    ) {
        let mut step = |peer: &mut Session, signaled| match peer.poll(signaled, buf, dns, now, out)
        {
            Ok(keep) => keep,
            Err(_) => {
                out.stats.failed += 1;
                peer.reset(out);
                false
            }
        };
        #[cfg(unix)]
        if let Some(index) = &mut self.index {
            index.wake(&mut self.peers, ready.stream_events().unwrap(), now);
            // Deletions can swap a previously processed entry into this position.
            for i in (0..index.changed.len()).rev() {
                let slot = self.index.as_ref().unwrap().changed[i];
                let peer = &mut self.peers[slot];
                let notified = std::mem::take(&mut peer.notified);
                if !step(peer, notified) {
                    self.remove_slot(slot);
                } else if peer.awaiting_final_ack() {
                    let key = peer.flow;
                    self.detach(&key);
                }
            }
            return;
        }
        for slot in (0..self.peers.len()).rev() {
            let peer = &mut self.peers[slot];
            if !step(peer, ready.stream_signaled(&peer.interest)) {
                self.remove_slot(slot);
            } else if peer.awaiting_final_ack() {
                let key = peer.flow;
                self.detach(&key);
            }
        }
    }
}
