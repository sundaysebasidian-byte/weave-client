#![deny(unsafe_code)]

#[cfg(target_vendor = "apple")]
#[allow(unsafe_code)]
mod darwin;
mod dns;
mod host_frame;
mod listener;
pub use dns::{DnsStats, DnsTls, Resolver, TlsStream};
pub use host_frame::{check_host_frame, check_host_frame_v2, HostFrameError, MAX_HOST_FRAME};
mod policy;
#[allow(unsafe_code)]
mod random;
mod sockets;
pub use policy::{
    InvalidLine, InvalidSelection, MaterializedClassicalRuleSet, MaterializedEntries,
    MaterializedError, MaterializedRuleSet, Network, Policy, SelectionBatchError,
    SelectionSnapshot, MAX_SELECTION_BATCH,
};
#[allow(unsafe_code)]
mod ready;
#[cfg(unix)]
mod relay;
#[cfg(windows)]
#[path = "iocp.rs"]
mod relay;
mod tun;
pub use tun::{Tun, TunAddresses, TunStats, TunWaker};
mod udp;
mod wire;

use std::collections::HashMap;
use std::io::{self, ErrorKind};
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::{Arc, Condvar, Mutex, RwLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

const WINDOWS_POLL: Duration = Duration::from_secs(1);

pub struct Core {
    addr: SocketAddr,
    shared: Arc<Shared>,
    wake: ready::Waker,
    acceptor: Option<JoinHandle<io::Result<()>>>,
    relays: Vec<JoinHandle<io::Result<()>>>,
    #[cfg(windows)]
    relay_senders: Vec<std::sync::Weak<relay::Sender>>,
}

struct Shared {
    policy: RwLock<Arc<Policy>>,
    state: Mutex<State>,
    drained: Condvar,
}

enum Outcome {
    Complete(u64, u64),
    Rejected,
    Failed,
    Relaying,
}

impl Shared {
    fn new(policy: Policy) -> Arc<Self> {
        Arc::new(Self {
            policy: RwLock::new(Arc::new(policy)),
            state: Mutex::default(),
            drained: Condvar::new(),
        })
    }

    fn trim_memory(&self) {
        let current = self.policy.read().unwrap().clone();
        if let Some(resolver) = current.resolver() {
            resolver.trim_memory();
        }
    }

    fn expire_dns(&self, now: Instant) -> Option<Instant> {
        let current = self.policy.read().unwrap().clone();
        current.resolver()?.expire_idle(now)
    }

    fn select(&self, group: &str, member: &str) -> Result<bool, InvalidSelection> {
        let mut current = self.policy.write().unwrap();
        let Some(next) = current.with_selection(group, member)? else {
            return Ok(false);
        };
        *current = Arc::new(next);
        Ok(true)
    }

    fn replace_policy(&self, mut policy: Policy) {
        let mut current = self.policy.write().unwrap();
        if current.sockets.protected() && !policy.sockets.protected() {
            policy.install_sockets(current.sockets.clone());
        }
        let old = std::mem::replace(&mut *current, Arc::new(policy));
        drop(current);
        drop(old);
    }

    fn finish(&self, id: u64, outcome: Outcome) {
        if matches!(outcome, Outcome::Relaying) {
            return;
        }
        let mut state = self.state.lock().unwrap();
        state.sessions.remove(&id);
        match outcome {
            Outcome::Complete(up, down) => {
                state.stats.uploaded += up;
                state.stats.downloaded += down;
                state.stats.completed += 1;
            }
            Outcome::Rejected => state.stats.rejected += 1,
            Outcome::Failed => state.stats.failed += 1,
            Outcome::Relaying => unreachable!(),
        }
        if state.sessions.is_empty() {
            self.drained.notify_all();
        }
    }

    fn pending_read(&self, error: &io::Error) -> bool {
        cfg!(windows)
            && matches!(error.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock)
            && !self.state.lock().unwrap().stopping
    }
}

struct Pair {
    client: Arc<TcpStream>,
    remote: Option<Arc<TcpStream>>,
}

#[derive(Default)]
struct State {
    stopping: bool,
    sessions: HashMap<u64, Pair>,
    stats: Stats,
}

#[derive(Default, Clone, Copy, Debug)]
pub struct Stats {
    pub active: usize,
    pub rejected: u64,
    pub failed: u64,
    pub overloaded: u64,
    pub completed: u64,
    pub tcp_backpressure: u64,
    /// Bytes actually written from the backlog after a short write.
    pub tcp_resumed_bytes: u64,
    pub udp_sent: u64,
    pub udp_received: u64,
    pub udp_dropped: u64,
    pub udp_errors: u64,
    pub uploaded: u64,
    pub downloaded: u64,
}

impl Core {
    pub fn bind(port: u16, policy: Policy, limit: usize) -> io::Result<Self> {
        // Windows and macOS 128-tunnel sweeps favor two workers. Keep four for the
        // larger capacity profile tested with 512 simultaneous tunnels.
        let workers = if cfg!(any(windows, target_os = "macos")) && limit <= 128 {
            2
        } else {
            4
        };
        Self::bind_with_relays(port, policy, limit, workers.min(limit))
    }

    pub fn bind_with_relays(
        port: u16,
        mut policy: Policy,
        limit: usize,
        relay_threads: usize,
    ) -> io::Result<Self> {
        let max_sessions = if cfg!(any(windows, target_os = "macos")) {
            512
        } else {
            256
        };
        if !(1..=max_sessions).contains(&limit) || !(1..=8.min(limit)).contains(&relay_threads) {
            return Err(ErrorKind::InvalidInput.into());
        }
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, port))?;
        let addr = listener.local_addr()?;
        listener.set_nonblocking(true)?;
        let (signal, wake) = ready::channel()?;
        policy.watch_idle(&wake);
        let shared = Shared::new(policy);
        let mut senders = Vec::new();
        let mut relays = Vec::new();
        for _ in 0..relay_threads {
            let (sender, handle) = relay::Sender::start(shared.clone())?;
            senders.push(sender);
            relays.push(handle);
        }
        #[cfg(windows)]
        let relay_senders = senders.iter().map(Arc::downgrade).collect();
        let accept = shared.clone();
        let acceptor = thread::Builder::new()
            .name("weave-listen".into())
            .spawn(move || listener::accept_loop(listener, signal, accept, limit, senders))?;
        Ok(Self {
            addr,
            shared,
            wake,
            acceptor: Some(acceptor),
            relays,
            #[cfg(windows)]
            relay_senders,
        })
    }

    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    /// Only when network and TLS trust are unchanged. Reuse matching TLS pools
    /// with a fresh policy and cache. Use apply_policy otherwise.
    pub fn reload_rules(&mut self, text: &str) -> Result<(), crate::InvalidLine> {
        let current = self.shared.policy.read().unwrap().clone();
        self.apply_policy(current.recompile(text)?);
        Ok(())
    }

    pub fn reload(&self, text: &str) -> Result<(), InvalidLine> {
        self.apply_policy(Policy::compile(text)?);
        Ok(())
    }

    /// Established TCP tunnels keep their sockets. New requests use the new
    /// choice and UDP paths are invalidated by the policy generation change.
    pub fn select(&self, group: &str, member: &str) -> Result<bool, InvalidSelection> {
        self.shared.select(group, member)
    }

    pub fn selected(&self, group: &str) -> Option<String> {
        self.shared
            .policy
            .read()
            .unwrap()
            .selected(group)
            .map(str::to_owned)
    }

    pub fn apply_policy(&self, mut policy: Policy) {
        policy.watch_idle(&self.wake);
        self.shared.replace_policy(policy);
        // A pre-warmed policy may carry an earlier expiry.
        let _ = self.wake.wake();
    }

    /// Release DNS cache storage and idle encrypted streams on memory pressure.
    pub fn trim_memory(&self) {
        self.shared.trim_memory();
        #[cfg(windows)]
        for weak in &self.relay_senders {
            if let Some(sender) = weak.upgrade() {
                sender.trim_idle();
            }
        }
    }

    pub fn dns_stats(&self) -> Option<DnsStats> {
        self.shared
            .policy
            .read()
            .unwrap()
            .resolver()
            .map(Resolver::stats)
    }

    pub fn stats(&self) -> Stats {
        let state = self.shared.state.lock().unwrap();
        Stats {
            active: state.sessions.len(),
            ..state.stats
        }
    }

    pub fn stop(mut self) -> io::Result<()> {
        self.close()
    }

    fn close(&mut self) -> io::Result<()> {
        let Some(worker) = self.acceptor.take() else {
            return Ok(());
        };
        {
            let mut state = self.shared.state.lock().unwrap();
            state.stopping = true;
            for pair in state.sessions.values() {
                let _ = pair.client.shutdown(Shutdown::Both);
                if let Some(remote) = &pair.remote {
                    let _ = remote.shutdown(Shutdown::Both);
                }
            }
        }
        if !worker.is_finished() {
            self.wake.wake()?;
        }
        let accepted = worker.join().unwrap();
        let state = self.shared.state.lock().unwrap();
        let (state, _) = self
            .shared
            .drained
            .wait_timeout_while(state, Duration::from_secs(8), |s| !s.sessions.is_empty())
            .unwrap();
        if !state.sessions.is_empty() {
            return Err(ErrorKind::TimedOut.into());
        }
        drop(state);
        for relay in self.relays.drain(..) {
            relay.join().unwrap()?;
        }
        accepted
    }
}

impl Drop for Core {
    fn drop(&mut self) {
        let _ = self.close();
    }
}
