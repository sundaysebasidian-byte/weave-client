//! Windows TCP. Each worker drains a private completion port in batches.
//! A direction has one outstanding operation: a read notification or a pending send.
use crate::{Outcome, Shared};
use std::collections::HashMap;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

#[allow(unsafe_code)]
#[path = "port.rs"]
mod port;
use port::{Event, Operation, Port};

struct Tunnel {
    id: u64,
    sockets: [Arc<TcpStream>; 2],
    sent: [u64; 2],
    half_closed: bool,
}

#[derive(Default)]
struct TrimState {
    requested: AtomicBool,
    #[cfg(test)]
    attempts: std::sync::atomic::AtomicUsize,
    #[cfg(test)]
    scratch_bytes: std::sync::atomic::AtomicUsize,
}

pub(super) struct Sender {
    port: Arc<Port>,
    incoming: Arc<Mutex<Option<Vec<Tunnel>>>>,
    trim: Arc<TrimState>,
}

impl Sender {
    pub fn start(shared: Arc<Shared>) -> io::Result<(Arc<Self>, JoinHandle<io::Result<()>>)> {
        let port = Arc::new(Port::new()?);
        let incoming = Arc::new(Mutex::new(Some(Vec::new())));
        let trim = Arc::new(TrimState::default());
        let sender = Arc::new(Self {
            port: port.clone(),
            incoming: incoming.clone(),
            trim: trim.clone(),
        });
        let worker = thread::Builder::new()
            .name("weave-iocp".into())
            .stack_size(256 * 1024)
            .spawn(move || {
                let mut sessions = HashMap::new();
                let result = run(&port, &shared, &incoming, &trim, &mut sessions);
                let queued = incoming.lock().unwrap().take().unwrap();
                for t in sessions.into_values().chain(queued) {
                    shared.finish(t.id, Outcome::Failed);
                }
                result
            })?;
        Ok((sender, worker))
    }

    // Best effort; normal incoming wake is also handled with an empty queue.
    pub(crate) fn trim_idle(&self) {
        if !self.trim.requested.swap(true, Ordering::AcqRel) && self.port.wake(false).is_err() {
            self.trim.requested.store(false, Ordering::Release);
        }
    }

    pub fn submit(
        &self,
        id: u64,
        client: Arc<TcpStream>,
        remote: Arc<TcpStream>,
        up: u64,
        down: u64,
    ) -> io::Result<()> {
        for s in [&client, &remote] {
            s.set_nonblocking(true)?;
            self.port.attach(s)?;
        }
        let mut queue = self.incoming.lock().unwrap();
        let tunnels = queue.as_mut().ok_or(ErrorKind::BrokenPipe)?;
        if tunnels.is_empty() {
            self.port.wake(false)?;
        }
        tunnels.push(Tunnel {
            id,
            sockets: [client, remote],
            sent: [up, down],
            half_closed: false,
        });
        Ok(())
    }
}

impl Drop for Sender {
    fn drop(&mut self) {
        // Last owner disappears after accept and every in-flight handshake.
        let _ = self.port.wake(true);
    }
}

type Deadlines = HashMap<(u64, usize), Instant>;

impl Tunnel {
    fn advance(
        &mut self,
        op: &mut Operation,
        bytes: usize,
        scratch: &mut [u8],
    ) -> io::Result<bool> {
        let side = op.side;
        let mut sink = self.sockets[1 - side].as_ref();
        if !op.pending.is_empty() {
            if bytes == 0 {
                return Err(ErrorKind::WriteZero.into());
            }
            self.sent[side] += bytes as u64;
            op.offset += bytes;
            if op.offset == op.pending.len() {
                op.pending = Vec::new();
                op.offset = 0;
            }
            return Ok(false);
        }
        // The zero-length notification itself cannot distinguish FIN from data.
        // Drain a bounded burst when a full read suggests there is more data.
        for _ in 0..4 {
            let n = match self.sockets[side].as_ref().read(scratch) {
                Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(false),
                r => r?,
            };
            if n == 0 {
                let _ = sink.shutdown(Shutdown::Write);
                return Ok(true);
            }
            let sent = match sink.write(&scratch[..n]) {
                Err(e) if e.kind() == ErrorKind::WouldBlock => 0,
                Ok(0) => return Err(ErrorKind::WriteZero.into()),
                r => r?,
            };
            self.sent[side] += sent as u64;
            if sent < n {
                op.pending = scratch[sent..n].to_vec();
                break;
            }
            if n < scratch.len() {
                break;
            }
        }
        Ok(false)
    }
}

fn run(
    port: &Port,
    shared: &Shared,
    incoming: &Mutex<Option<Vec<Tunnel>>>,
    trim: &TrimState,
    sessions: &mut HashMap<u64, Tunnel>,
) -> io::Result<()> {
    let mut scratch = Vec::new();
    let mut deadlines = Deadlines::new();
    let mut events = Vec::new();
    let mut outstanding = 0usize;
    let mut stopping = false;
    while !stopping || outstanding != 0 {
        let timeout = deadlines.values().min().map_or(u32::MAX, |t| {
            t.saturating_duration_since(Instant::now()).as_millis() as u32 + 1
        });
        port.wait(timeout, &mut events)?;
        let now = Instant::now();
        deadlines.retain(|&(id, _), end| {
            if now >= *end && sessions.remove(&id).is_some() {
                shared.finish(id, Outcome::Failed);
            }
            sessions.contains_key(&id)
        });
        for event in events.drain(..) {
            match event {
                Event::Incoming => {
                    let mut queue = incoming.lock().unwrap();
                    let tunnels = queue.as_mut().unwrap();
                    let requested = trim.requested.swap(false, Ordering::AcqRel);
                    if requested
                        && sessions.is_empty()
                        && outstanding == 0
                        && tunnels.is_empty()
                    {
                        scratch = Vec::new();
                        *sessions = HashMap::new();
                        deadlines = Deadlines::new();
                    }
                    if !tunnels.is_empty() {
                        scratch.resize(128 * 1024, 0);
                    }
                    #[cfg(test)]
                    {
                        trim.scratch_bytes.store(scratch.capacity(), Ordering::SeqCst);
                        if requested {
                            trim.attempts.fetch_add(1, Ordering::SeqCst);
                        }
                    }
                    for t in tunnels.drain(..) {
                        let mut ok = true;
                        for side in 0..2 {
                            if port
                                .submit(&t.sockets[side], Operation::new(t.id, side))
                                .is_err()
                            {
                                ok = false;
                                break;
                            }
                            outstanding += 1;
                        }
                        if ok {
                            sessions.insert(t.id, t);
                        } else {
                            shared.finish(t.id, Outcome::Failed);
                        }
                    }
                }
                Event::Stop => {
                    stopping = true;
                    for (id, _) in sessions.drain() {
                        shared.finish(id, Outcome::Failed);
                    }
                    deadlines.clear();
                }
                Event::Done(mut op, bytes, success) => {
                    outstanding -= 1;
                    let (id, side) = (op.id, op.side);
                    // Closing a tunnel cancels outstanding operations. The completion
                    // still owns its allocation, and IDs never alias later sessions.
                    let Some(t) = sessions.get_mut(&id) else {
                        continue;
                    };
                    let was_blocked = !op.pending.is_empty();
                    if was_blocked {
                        deadlines.remove(&(id, side));
                        if success && bytes != 0 {
                            shared.state.lock().unwrap().stats.tcp_resumed_bytes += bytes as u64;
                        }
                    }
                    let outcome = if success {
                        match t.advance(&mut op, bytes, &mut scratch) {
                            Ok(true) if t.half_closed => Outcome::Complete(t.sent[0], t.sent[1]),
                            Ok(true) => {
                                t.half_closed = true;
                                continue;
                            }
                            Ok(false) => {
                                let writing = !op.pending.is_empty();
                                if writing {
                                    if !was_blocked {
                                        shared.state.lock().unwrap().stats.tcp_backpressure += 1;
                                    }
                                    deadlines.insert((id, side), now + Duration::from_secs(6));
                                }
                                let socket = if writing { 1 - side } else { side };
                                if port.submit(&t.sockets[socket], op).is_ok() {
                                    outstanding += 1;
                                    continue;
                                }
                                Outcome::Failed
                            }
                            Err(_) => Outcome::Failed,
                        }
                    } else {
                        Outcome::Failed
                    };
                    sessions.remove(&id);
                    shared.finish(id, outcome);
                }
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod trim_tests {
    use super::*;
    use crate::{Core, Policy};
    use std::net::{Ipv4Addr, TcpListener};
    use std::sync::atomic::Ordering::SeqCst;

    fn until(mut condition: impl FnMut() -> bool) {
        let start = Instant::now();
        while !condition() {
            assert!(start.elapsed() < Duration::from_secs(5));
            thread::sleep(Duration::from_millis(2));
        }
    }

    fn pair(core: &Core, listener: &TcpListener) -> (TcpStream, TcpStream) {
        let mut client = TcpStream::connect(core.addr()).unwrap();
        client.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        write!(
            client,
            "CONNECT {} HTTP/1.1\r\n\r\n",
            listener.local_addr().unwrap()
        )
        .unwrap();
        let mut reply = [0; 39];
        client.read_exact(&mut reply).unwrap();
        assert_eq!(&reply, b"HTTP/1.1 200 Connection Established\r\n\r\n");
        let mut accepted = None;
        until(|| match listener.accept() {
            Ok((peer, _)) => {
                accepted = Some(peer);
                true
            }
            Err(error) if error.kind() == ErrorKind::WouldBlock => false,
            Err(error) => panic!("owned listener error: {error}"),
        });
        let mut peer = accepted.unwrap();
        peer.set_nonblocking(false).unwrap();
        peer.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        client.write_all(b"q").unwrap();
        let mut byte = [0; 1];
        peer.read_exact(&mut byte).unwrap();
        assert_eq!(byte, [b'q']);
        peer.write_all(b"r").unwrap();
        client.read_exact(&mut byte).unwrap();
        assert_eq!(byte, [b'r']);
        (client, peer)
    }

    fn finish(mut client: TcpStream, mut peer: TcpStream) {
        client.shutdown(Shutdown::Write).unwrap();
        assert_eq!(peer.read(&mut [0; 1]).unwrap(), 0);
        peer.shutdown(Shutdown::Write).unwrap();
        assert_eq!(client.read(&mut [0; 1]).unwrap(), 0);
    }

    #[test]
    fn explicit_trim_keeps_active_relay_and_reclaims_only_idle_scratch() {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        listener.set_nonblocking(true).unwrap();
        let core = Core::bind_with_relays(0, Policy::compile("MATCH,DIRECT").unwrap(), 8, 1)
            .unwrap();
        let sender = core.relay_senders[0].upgrade().unwrap();
        let (client, peer) = pair(&core, &listener);
        until(|| sender.trim.scratch_bytes.load(SeqCst) >= 128 * 1024);
        let attempts = sender.trim.attempts.load(SeqCst);
        core.trim_memory();
        until(|| sender.trim.attempts.load(SeqCst) > attempts);
        assert!(sender.trim.scratch_bytes.load(SeqCst) >= 128 * 1024);
        finish(client, peer);
        until(|| core.stats().completed == 1);

        let attempts = sender.trim.attempts.load(SeqCst);
        core.trim_memory();
        until(|| sender.trim.attempts.load(SeqCst) > attempts);
        assert_eq!(sender.trim.scratch_bytes.load(SeqCst), 0);

        let (client, peer) = pair(&core, &listener);
        until(|| sender.trim.scratch_bytes.load(SeqCst) >= 128 * 1024);
        finish(client, peer);
        until(|| core.stats().completed == 2);
        drop(sender); // Do not hold the last sender across Core::stop.
        core.stop().unwrap();
    }
}
