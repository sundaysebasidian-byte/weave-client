//! The listener owns incomplete requests. Only dialing and serving a UDP
//! association need blocking workers. The session limit covers every stage.
use crate::{policy::Exit, ready, relay, udp, wire, Outcome, Pair, Shared};
use std::io::{self, ErrorKind, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::Instant;

type Workers = Arc<Mutex<Vec<mpsc::Sender<Handshake>>>>;

struct Pending {
    client: Arc<TcpStream>,
    id: u64,
    until: Instant,
    input: wire::Incoming,
    interest: ready::Interest,
}

fn accept(
    listener: &TcpListener,
    shared: &Shared,
    id: u64,
    limit: usize,
) -> io::Result<Option<Pending>> {
    let stream = match listener.accept() {
        Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(None),
        Err(e) => return Err(e),
        Ok((stream, _)) => stream,
    };
    let mut state = shared.state.lock().unwrap();
    if state.stopping {
        return Ok(None);
    }
    if state.sessions.len() >= limit {
        state.stats.overloaded += 1;
        return Ok(None);
    }
    if stream
        .set_nonblocking(true)
        .and_then(|()| stream.set_nodelay(true))
        .is_err()
    {
        state.stats.failed += 1;
        return Ok(None);
    }
    let client = Arc::new(stream);
    state.sessions.insert(
        id,
        Pair {
            client: client.clone(),
            remote: None,
        },
    );
    Ok(Some(Pending {
        client,
        id,
        until: Instant::now() + wire::HANDSHAKE,
        input: wire::Incoming::default(),
        interest: ready::Interest::default(),
    }))
}

pub(super) fn accept_loop(
    listener: TcpListener,
    signal: ready::Signal,
    shared: Arc<Shared>,
    limit: usize,
    senders: Vec<Arc<relay::Sender>>,
) -> io::Result<()> {
    let idle = Workers::default();
    let mut events = ready::Ready::default();
    let mut pending = Vec::<Pending>::new();
    let mut expiry = shared.expire_dns(Instant::now());
    let mut id = 0;
    let result = 'listen: loop {
        events.clear();
        let incoming = events.watch(&listener);
        let notify = events.watch(&signal);
        let mut next = expiry;
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Err(e) = events.streams(pending.len()) {
            break Err(e);
        }
        for peer in &mut pending {
            let write = peer.input.writing();
            if let Err(e) = events.stream(&peer.client, !write, write, &mut peer.interest) {
                break 'listen Err(e);
            }
            next = Some(next.map_or(peer.until, |end| end.min(peer.until)));
        }
        let ms = next.map_or(-1, |end| {
            end.saturating_duration_since(Instant::now()).as_millis() as i32 + 1
        });
        match events.wait(ms) {
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            Err(e) => break Err(e),
            Ok(()) => (),
        }
        if events.signaled(notify) {
            if let Err(e) = ready::drain(&signal) {
                break Err(e);
            }
            if shared.state.lock().unwrap().stopping {
                break Ok(());
            }
        }
        let now = Instant::now();
        if events.signaled(notify) || expiry.is_some_and(|end| end <= now) {
            expiry = shared.expire_dns(now);
        }
        let watched = pending.len();
        if events.signaled(incoming) {
            id += 1;
            match accept(&listener, &shared, id, limit) {
                Ok(Some(peer)) => pending.push(peer),
                Ok(None) => (),
                Err(e) => break Err(e),
            }
        }
        for i in (0..pending.len()).rev() {
            let peer = &mut pending[i];
            if peer.until <= now {
                shared.finish(pending.swap_remove(i).id, Outcome::Failed);
                continue;
            }
            if i < watched && !events.stream_signaled(&peer.interest) {
                continue;
            }
            let (request, prefix) = match peer.input.advance(&peer.client) {
                Ok(None) => continue,
                Ok(Some(request)) => request,
                Err(_) => {
                    shared.finish(pending.swap_remove(i).id, Outcome::Failed);
                    continue;
                }
            };
            // The fd remains live in the relay after transfer of ownership.
            if let Err(e) = events.stream(&peer.client, false, false, &mut peer.interest) {
                break 'listen Err(e);
            }
            let Pending { id, client, .. } = pending.swap_remove(i);
            let job = Handshake {
                context: shared.clone(),
                id,
                client,
                relay: senders[id as usize % senders.len()].clone(),
                request,
                prefix,
            };
            if !job.start(&idle) {
                shared.finish(id, Outcome::Failed);
            }
        }
    };
    for peer in pending {
        shared.finish(peer.id, Outcome::Failed);
    }
    result
}

struct Handshake {
    context: Arc<Shared>,
    id: u64,
    client: Arc<TcpStream>,
    relay: Arc<relay::Sender>,
    request: wire::Request,
    prefix: Vec<u8>,
}

impl Handshake {
    fn start(self, idle: &Workers) -> bool {
        if let Some(worker) = idle.lock().unwrap().pop() {
            return worker.send(self).is_ok();
        }
        let pool = Arc::downgrade(idle);
        thread::Builder::new()
            .name("weave-tcp".into())
            .stack_size(256 * 1024)
            .spawn(move || {
                let mut next = self;
                let retained = if cfg!(any(windows, target_os = "macos")) {
                    4
                } else {
                    2
                };
                loop {
                    next.run();
                    let (tx, rx) = mpsc::channel();
                    // Park without a session, relay or strong reference to the pool.
                    // Closing the listener disconnects all parked channels.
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

    fn run(self) {
        let outcome = session(
            &self.context,
            self.id,
            &self.client,
            &self.relay,
            self.request,
            &self.prefix,
        );
        self.context
            .finish(self.id, outcome.unwrap_or(Outcome::Failed));
    }
}

fn session(
    shared: &Shared,
    id: u64,
    socket: &Arc<TcpStream>,
    relay: &relay::Sender,
    request: wire::Request,
    prefix: &[u8],
) -> io::Result<Outcome> {
    let mut client = socket.as_ref();
    client.set_nonblocking(false)?;
    client.set_write_timeout(Some(wire::HANDSHAKE))?;
    let (proto, target) = match request {
        wire::Request::Connect(protocol, target) => (protocol, target),
        wire::Request::Associate(source) => {
            if !prefix.is_empty() {
                wire::Protocol::Socks.reject(client, 1)?;
                return Ok(Outcome::Rejected);
            }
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
    let (remote, early) = open().inspect_err(|error| {
        let _ = proto.backend_failure(client, error);
    })?;
    drop(snapshot);
    remote.set_write_timeout(Some(wire::HANDSHAKE))?;
    proto.ready(client, remote.local_addr()?)?;
    client.write_all(&early)?;
    (&*remote).write_all(prefix)?;
    relay.submit(
        id,
        socket.clone(),
        remote,
        prefix.len() as u64,
        early.len() as u64,
    )?;
    Ok(Outcome::Relaying)
}
