#![deny(unsafe_code)]

#[cfg(target_vendor = "apple")]
#[allow(unsafe_code)]
mod darwin;
mod policy;
pub use policy::{InvalidLine, Network, Policy};
#[allow(unsafe_code)]
mod ready;
mod udp;
mod wire;

use policy::Exit;
use std::collections::HashMap;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::{Arc, Condvar, Mutex, RwLock};
use std::thread::{self, JoinHandle};
use std::time::Duration;

const WINDOWS_POLL: Duration = Duration::from_secs(1);
const WRITE_TIMEOUT: Duration = Duration::from_secs(6);

pub struct Core {
    addr: SocketAddr,
    shared: Arc<Shared>,
    acceptor: Option<JoinHandle<io::Result<()>>>,
}

struct Shared {
    policy: RwLock<Arc<Policy>>,
    state: Mutex<State>,
    drained: Condvar,
}

impl Shared {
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
    pub udp_sent: u64,
    pub udp_received: u64,
    pub udp_dropped: u64,
    pub udp_errors: u64,
    pub uploaded: u64,
    pub downloaded: u64,
}

impl Core {
    pub fn bind(port: u16, policy: Policy, limit: usize) -> io::Result<Self> {
        if !(1..=256).contains(&limit) {
            return Err(ErrorKind::InvalidInput.into());
        }
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, port))?;
        let addr = listener.local_addr()?;
        let shared = Arc::new(Shared {
            policy: RwLock::new(Arc::new(policy)),
            state: Mutex::default(),
            drained: Condvar::new(),
        });
        let accept = shared.clone();
        let acceptor = thread::Builder::new()
            .name("weave-listen".into())
            .spawn(move || accept_loop(listener, accept, limit))?;
        Ok(Self {
            addr,
            shared,
            acceptor: Some(acceptor),
        })
    }

    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    pub fn reload(&self, text: &str) -> Result<(), InvalidLine> {
        let next = Arc::new(Policy::compile(text)?);
        *self.shared.policy.write().unwrap() = next;
        Ok(())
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
        // Unblock the accept thread without polling while the VPN is idle.
        if !worker.is_finished() {
            if let Err(e) = TcpStream::connect_timeout(&self.addr, Duration::from_secs(2)) {
                if !worker.is_finished() && e.kind() != ErrorKind::ConnectionRefused {
                    return Err(e);
                }
            }
        }
        worker.join().unwrap()?;
        let state = self.shared.state.lock().unwrap();
        let (state, _) = self
            .shared
            .drained
            .wait_timeout_while(state, Duration::from_secs(8), |s| !s.sessions.is_empty())
            .unwrap();
        if !state.sessions.is_empty() {
            return Err(ErrorKind::TimedOut.into());
        }
        Ok(())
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

fn accept_loop(listener: TcpListener, shared: Arc<Shared>, limit: usize) -> io::Result<()> {
    for id in 0.. {
        let (stream, _) = listener.accept()?;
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
        if worker()
            .spawn(move || {
                let result = session(&context, id, &client);
                let mut state = context.state.lock().unwrap();
                state.sessions.remove(&id);
                match result {
                    Ok(Some((up, down))) => {
                        state.stats.uploaded += up;
                        state.stats.downloaded += down;
                        state.stats.completed += 1;
                    }
                    Ok(None) => state.stats.rejected += 1,
                    Err(_) => state.stats.failed += 1,
                }
                if state.sessions.is_empty() {
                    context.drained.notify_all();
                }
            })
            .is_err()
        {
            let mut state = shared.state.lock().unwrap();
            state.sessions.remove(&id);
            state.stats.failed += 1;
        }
    }
    unreachable!()
}

fn session(shared: &Shared, id: u64, mut client: &TcpStream) -> io::Result<Option<(u64, u64)>> {
    let mut input = wire::reader(client, shared)?;
    let (proto, target) = match wire::inbound(&mut input, client)? {
        wire::Request::Connect(protocol, target) => (protocol, target),
        wire::Request::Associate(source) => {
            if !input.buffer().is_empty() {
                wire::Protocol::Socks.reject(client, 1)?;
                return Ok(None);
            }
            drop(input);
            return udp::associate(shared, id, client, source);
        }
    };
    let snapshot = shared.policy.read().unwrap().clone();
    let exit = snapshot.exit(&target.host, target.port);
    if matches!(exit, Exit::Reject) {
        proto.reject(client, 2)?;
        return Ok(None);
    }
    let open = || -> io::Result<_> {
        let remote = Arc::new(wire::dial(exit, &target)?);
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
    let mut remote = remote.as_ref();
    proto.ready(client, remote.local_addr()?)?;
    client.write_all(&early)?;
    let down = early.len() as u64;
    drop(early);
    let up = input.buffer().len() as u64;
    for socket in [client, remote] {
        // Winsock can leave a synchronous recv pending across shutdown.
        socket.set_read_timeout(cfg!(windows).then_some(WINDOWS_POLL))?;
        socket.set_write_timeout(Some(WRITE_TIMEOUT))?;
    }
    remote.write_all(input.buffer())?;
    drop(input);
    thread::scope(|scope| {
        let upload = worker().spawn_scoped(scope, || copy(client, remote, shared))?;
        let download = copy(remote, client, shared);
        Ok(Some((up + upload.join().unwrap()?, down + download?)))
    })
}

fn copy(mut source: &TcpStream, mut sink: &TcpStream, shared: &Shared) -> io::Result<u64> {
    let result = (|| {
        // Only bulk traffic should pay for a 64 KiB buffer in each direction.
        const SMALL: usize = 2048;
        let mut buf = vec![0; SMALL];
        let mut count = 0;
        loop {
            let n = match source.read(&mut buf) {
                Err(e) if shared.pending_read(&e) => continue,
                result => result?,
            };
            if n == 0 {
                return Ok(count);
            }
            sink.write_all(&buf[..n])?;
            count += n as u64;
            if n == buf.len() && n < 64 * 1024 {
                buf.resize(if n == SMALL { 8192 } else { 64 * 1024 }, 0);
            }
        }
    })();
    if result.is_err() {
        let _ = source.shutdown(Shutdown::Both);
        let _ = sink.shutdown(Shutdown::Both);
    } else {
        let _ = sink.shutdown(Shutdown::Write);
    }
    result
}
