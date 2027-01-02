//! Windows TCP. Each worker drains a private completion port in batches.
//! A direction has one outstanding operation: a read notification or a pending send.
use crate::{Outcome, Shared};
use std::collections::HashMap;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Shutdown, TcpStream};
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

pub(super) struct Sender {
    port: Arc<Port>,
    incoming: Arc<Mutex<Option<Vec<Tunnel>>>>,
}

impl Sender {
    pub fn start(shared: Arc<Shared>) -> io::Result<(Arc<Self>, JoinHandle<io::Result<()>>)> {
        let port = Arc::new(Port::new()?);
        let incoming = Arc::new(Mutex::new(Some(Vec::new())));
        let sender = Arc::new(Self {
            port: port.clone(),
            incoming: incoming.clone(),
        });
        let worker = thread::Builder::new()
            .name("weave-iocp".into())
            .stack_size(256 * 1024)
            .spawn(move || {
                let mut sessions = HashMap::new();
                let result = run(&port, &shared, &incoming, &mut sessions);
                let queued = incoming.lock().unwrap().take().unwrap();
                for t in sessions.into_values().chain(queued) {
                    shared.finish(t.id, Outcome::Failed);
                }
                result
            })?;
        Ok((sender, worker))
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
                    scratch.resize(128 * 1024, 0);
                    for t in incoming.lock().unwrap().as_mut().unwrap().drain(..) {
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
