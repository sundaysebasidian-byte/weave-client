//! Watch large groups of UDP paths without enumerating every idle socket
//! for every TUN packet. A SOCKS control close invalidates its data socket.
use super::{Datagram, Flow, Ready};
use std::collections::HashMap;
use std::io;
use std::time::Instant;

#[derive(Default)]
pub(super) struct Table {
    pub peers: HashMap<Flow, Box<Datagram>>,
    #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
    index: Option<indexed::Index>,
}

impl Table {
    pub fn insert(&mut self, key: Flow, peer: Datagram) -> io::Result<()> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(index) = &mut self.index {
            index.add(key, &peer)?;
        }
        self.peers.insert(key, Box::new(peer));
        Ok(())
    }

    pub fn remove(&mut self, key: &Flow) -> io::Result<Option<Box<Datagram>>> {
        let peer = self.peers.remove(key);
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let (Some(index), Some(path)) = (&mut self.index, &peer) {
            // A DNS refresh may move the still-open socket to a worker, then
            // back to this queue. Remove the watch before transferring it.
            index.detach(path)?;
        }
        Ok(peer)
    }

    pub fn shrink_to_fit(&mut self) {
        self.peers.shrink_to_fit();
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(index) = &mut self.index {
            index.shrink_to_fit();
        }
    }

    pub fn watch(&mut self, ready: &mut Ready, mut end: Instant) -> io::Result<Instant> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        {
            if self.index.is_none() && self.peers.len() >= 8 {
                let mut index = indexed::Index::new()?;
                for (&key, path) in &self.peers {
                    index.add(key, path)?;
                }
                self.index = Some(index);
            }
            if let Some(index) = &mut self.index {
                return Ok(index.watch(ready, end));
            }
        }
        for peer in self.peers.values_mut() {
            peer.path.watch(ready)?;
            end = end.min(peer.until);
        }
        Ok(end)
    }

    pub fn poll(
        &mut self,
        ready: &Ready,
        now: Instant,
        mut receive: impl FnMut(Flow, &mut Datagram) -> bool,
    ) -> io::Result<()> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(index) = &mut self.index {
            return index.poll(&mut self.peers, ready, now, receive);
        }
        self.peers.retain(|&key, peer| {
            now < peer.until
                && match peer.path.signaled(ready) {
                    Ok(false) => true,
                    Err(_) => false,
                    Ok(true) => receive(key, peer),
                }
        });
        Ok(())
    }
}

#[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
mod indexed {
    use super::*;
    use crate::relay::Queue;
    use std::os::fd::AsRawFd;

    pub(super) struct Index {
        queue: Queue,
        owners: HashMap<usize, (Flow, bool)>,
        events: Vec<usize>,
        expires: Option<Instant>,
        watch: usize,
    }

    impl Index {
        pub fn new() -> io::Result<Self> {
            Ok(Self {
                queue: Queue::new()?,
                owners: HashMap::new(),
                events: Vec::with_capacity(64),
                expires: None,
                watch: 0,
            })
        }

        pub fn shrink_to_fit(&mut self) {
            self.owners.shrink_to_fit();
        }

        pub fn add(&mut self, key: Flow, peer: &Datagram) -> io::Result<()> {
            let (data, control) = peer.path.sockets();
            self.queue.interest(data, 0, 1)?;
            if let Some(socket) = control {
                self.queue.interest(socket, 0, 1)?;
                self.owners.insert(socket.as_raw_fd() as usize, (key, true));
            }
            self.owners.insert(data.as_raw_fd() as usize, (key, false));
            self.schedule(peer);
            Ok(())
        }

        fn schedule(&mut self, peer: &Datagram) {
            self.expires = Some(peer.until.min(self.expires.unwrap_or(peer.until)));
        }

        fn forget(&mut self, peer: &Datagram) {
            let (data, control) = peer.path.sockets();
            self.owners.remove(&(data.as_raw_fd() as usize));
            if let Some(socket) = control {
                self.owners.remove(&(socket.as_raw_fd() as usize));
            }
        }

        pub fn detach(&mut self, peer: &Datagram) -> io::Result<()> {
            self.forget(peer);
            let (data, control) = peer.path.sockets();
            self.queue.interest(data, 1, 0)?;
            if let Some(socket) = control {
                self.queue.interest(socket, 1, 0)?;
            }
            Ok(())
        }

        pub fn watch(&mut self, ready: &mut Ready, end: Instant) -> Instant {
            self.watch = ready.watch(&self.queue);
            end.min(self.expires.unwrap_or(end))
        }

        pub fn poll(
            &mut self,
            peers: &mut HashMap<Flow, Box<Datagram>>,
            ready: &Ready,
            now: Instant,
            mut receive: impl FnMut(Flow, &mut Datagram) -> bool,
        ) -> io::Result<()> {
            // Active paths can only extend their own deadlines. Scan on
            // expiration, never on unassociated TCP or adapter activity.
            if self.expires.is_some_and(|t| t <= now) {
                self.expires = None;
                peers.retain(|_, peer| {
                    if peer.until <= now {
                        self.forget(peer);
                        return false;
                    }
                    self.schedule(peer);
                    true
                });
            }
            if !ready.signaled(self.watch) {
                return Ok(());
            }
            self.events.clear();
            self.queue.collect(&mut self.events)?;
            // Deliver control closes before payloads from the same event batch.
            for control in [true, false] {
                for i in 0..self.events.len() {
                    let Some(&(key, is_control)) = self.owners.get(&self.events[i]) else {
                        continue;
                    };
                    if control == is_control
                        && (control || !receive(key, peers.get_mut(&key).unwrap()))
                    {
                        let closed = peers.remove(&key).unwrap();
                        self.forget(&closed);
                    }
                }
            }
            Ok(())
        }
    }
}
