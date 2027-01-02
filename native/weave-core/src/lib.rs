#![deny(unsafe_code)]

#[cfg(target_vendor = "apple")]
#[allow(unsafe_code)]
mod darwin;
mod dns;
pub use dns::{DnsStats, DnsTls, Resolver, TlsStream};
mod policy;
#[allow(unsafe_code)]
mod random;
mod sockets;
pub use policy::{InvalidLine, Network, Policy};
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

use policy::Exit;
use std::collections::HashMap;
use std::io::{self, ErrorKind, Write};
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
        let accept = shared.clone();
        let acceptor = thread::Builder::new()
            .name("weave-listen".into())
            .spawn(move || accept_loop(listener, signal, accept, limit, senders))?;
        Ok(Self {
            addr,
            shared,
            wake,
            acceptor: Some(acceptor),
            relays,
        })
    }

    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    /// Only when network and TLS trust are unchanged. Move matching idle
    /// connections into a fresh policy and cache. Use apply_policy otherwise.
    pub fn reload_rules(&mut self, text: &str) -> Result<(), crate::InvalidLine> {
        let current = self.shared.policy.read().unwrap().clone();
        self.apply_policy(current.recompile(text)?);
        Ok(())
    }

    pub fn reload(&self, text: &str) -> Result<(), InvalidLine> {
        self.apply_policy(Policy::compile(text)?);
        Ok(())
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

fn worker() -> thread::Builder {
    thread::Builder::new()
        .name("weave-tcp".into())
        .stack_size(256 * 1024)
}

fn accept_loop(
    listener: TcpListener,
    signal: ready::Signal,
    shared: Arc<Shared>,
    limit: usize,
    senders: Vec<Arc<relay::Sender>>,
) -> io::Result<()> {
    let idle = Arc::new(Mutex::new(Vec::<std::sync::mpsc::Sender<Handshake>>::new()));
    let retained = if cfg!(any(windows, target_os = "macos")) {
        4
    } else {
        2
    };
    let mut events = ready::Ready::default();
    let incoming = events.watch(&listener);
    let notify = events.watch(&signal);
    let mut next = shared.expire_dns(Instant::now());
    let mut id = 0;
    loop {
        let ms = next.map_or(-1, |end| {
            end.saturating_duration_since(Instant::now()).as_millis() as i32 + 1
        });
        match events.wait(ms) {
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            result => result?,
        }
        if events.signaled(notify) {
            ready::drain(&signal)?;
            if shared.state.lock().unwrap().stopping {
                return Ok(());
            }
        }
        if events.signaled(notify) || next.is_some_and(|end| end <= Instant::now()) {
            next = shared.expire_dns(Instant::now());
        }
        if !events.signaled(incoming) {
            continue;
        }
        let (stream, _) = match listener.accept() {
            Err(e) if e.kind() == ErrorKind::WouldBlock => continue,
            result => result?,
        };
        // Accepted sockets inherit nonblocking mode on some platforms.
        stream.set_nonblocking(false)?;
        id += 1;
        let client = Arc::new(stream);
        {
            let mut state = shared.state.lock().unwrap();
            if state.stopping {
                return Ok(());
            }
            if state.sessions.len() >= limit {
                state.stats.overloaded += 1;
                continue;
            }
            state.sessions.insert(
                id,
                Pair {
                    client: client.clone(),
                    remote: None,
                },
            );
        }
        let context = shared.clone();
        let relay = senders[id as usize % senders.len()].clone();
        let job = Handshake {
            context,
            id,
            client,
            relay,
        };
        let started = {
            let ready = idle.lock().unwrap().pop();
            if let Some(worker) = ready {
                worker.send(job).is_ok()
            } else {
                let pool = Arc::downgrade(&idle);
                worker()
                    .spawn(move || {
                        let mut next = job;
                        loop {
                            next.run();
                            let (tx, rx) = std::sync::mpsc::channel();
                            // Idle workers hold neither sessions nor relay handles. Dropping
                            // the listener closes all parked channels, including on stop.
                            {
                                let Some(pool) = pool.upgrade() else { break };
                                let mut waiting = pool.lock().unwrap();
                                if waiting.len() == retained {
                                    break;
                                }
                                waiting.push(tx);
                            }
                            let Ok(value) = rx.recv() else { break };
                            next = value;
                        }
                    })
                    .is_ok()
            }
        };
        if !started {
            shared.finish(id, Outcome::Failed);
        }
    }
}

struct Handshake {
    context: Arc<Shared>,
    id: u64,
    client: Arc<TcpStream>,
    relay: Arc<relay::Sender>,
}

impl Handshake {
    fn run(self) {
        let outcome = session(&self.context, self.id, &self.client, &self.relay);
        self.context
            .finish(self.id, outcome.unwrap_or(Outcome::Failed));
    }
}

fn session(
    shared: &Shared,
    id: u64,
    socket: &Arc<TcpStream>,
    relay: &relay::Sender,
) -> io::Result<Outcome> {
    let mut client = socket.as_ref();
    let mut input = wire::reader(client, shared)?;
    let (proto, target) = match wire::inbound(&mut input, client)? {
        wire::Request::Connect(protocol, target) => (protocol, target),
        wire::Request::Associate(source) => {
            if !input.buffer().is_empty() {
                wire::Protocol::Socks.reject(client, 1)?;
                return Ok(Outcome::Rejected);
            }
            drop(input);
            return udp::associate(shared, id, client, source);
        }
    };
    let snapshot = shared.policy.read().unwrap().clone();
    let exit = snapshot.exit(&target.host, target.port);
    if matches!(exit, Exit::Reject) {
        proto.reject(client, 2)?;
        return Ok(Outcome::Rejected);
    }
    let open = || -> io::Result<_> {
        let remote = Arc::new(wire::dial(exit, &target, shared, &snapshot)?);
        {
            let mut state = shared.state.lock().unwrap();
            if state.stopping {
                return Err(ErrorKind::Interrupted.into());
            }
            state.sessions.get_mut(&id).unwrap().remote = Some(remote.clone());
        }
        let early = wire::upstream(exit, &target, &remote, shared)?;
        Ok((remote, early))
    };
    let (remote, early) = open().inspect_err(|_| {
        let _ = proto.reject(client, 1);
    })?;
    drop(snapshot);
    remote.set_write_timeout(Some(wire::HANDSHAKE))?;
    proto.ready(client, remote.local_addr()?)?;
    client.write_all(&early)?;
    (&*remote).write_all(input.buffer())?;
    relay.submit(
        id,
        socket.clone(),
        remote,
        input.buffer().len() as u64,
        early.len() as u64,
    )?;
    Ok(Outcome::Relaying)
}
