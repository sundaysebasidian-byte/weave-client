//! Native macOS readiness. Register each flow once, switching to its sink only on backpressure.
use super::*;
use std::collections::HashMap;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::ptr;

const READ: i16 = -1;
const WRITE: i16 = -2;
const ADD: u16 = 1;
const DELETE: u16 = 2;
const ERROR: u16 = 0x4000;

#[repr(C, packed(4))]
#[derive(Default, Clone, Copy)]
struct Event {
    fd: usize,
    filter: i16,
    flags: u16,
    fflags: u32,
    data: isize,
    token: usize,
}
#[repr(C)]
struct Timeout {
    seconds: i64,
    nanos: i64,
}

unsafe extern "C" {
    fn kqueue() -> i32;
    fn kevent(
        kq: i32,
        changes: *const Event,
        n: i32,
        out: *mut Event,
        capacity: i32,
        timeout: *const Timeout,
    ) -> i32;
}

pub(crate) struct Queue(OwnedFd);

impl AsRawFd for Queue {
    fn as_raw_fd(&self) -> i32 {
        self.0.as_raw_fd()
    }
}

impl Queue {
    pub(crate) fn new() -> io::Result<Self> {
        // SAFETY: a successful kqueue call returns a fresh descriptor.
        let fd = unsafe { kqueue() };
        if fd < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(Self(unsafe { OwnedFd::from_raw_fd(fd) }))
    }
    pub(crate) fn interest(&self, socket: &impl AsRawFd, old: u8, mask: u8) -> io::Result<()> {
        let mut changes = [Event::default(); 2];
        let mut count = 0;
        for (bit, filter) in [(1, READ), (4, WRITE)] {
            if (old ^ mask) & bit != 0 {
                let flags = if mask & bit != 0 { ADD } else { DELETE };
                changes[count] = event(socket, filter, flags, 0);
                count += 1;
            }
        }
        self.change(&changes[..count])
    }

    pub(crate) fn datagram(
        &self,
        data: &std::net::UdpSocket,
        control: Option<&TcpStream>,
        add: bool,
    ) -> io::Result<()> {
        let flags = if add { ADD } else { DELETE };
        let read = event(data, READ, flags, 0);
        match control {
            Some(tcp) => self.change(&[read, event(tcp, READ, flags, 0)]),
            None => self.change(&[read]),
        }
    }

    pub(crate) fn collect(&self, out: &mut Vec<usize>) -> io::Result<()> {
        let mut events = [Event::default(); 64];
        let n = self.wait(&mut events, Some(Instant::now()))?;
        out.extend(events[..n].iter().map(|e| e.fd));
        Ok(())
    }

    fn change(&self, changes: &[Event]) -> io::Result<()> {
        // SAFETY: the kernel copies the array synchronously. Tokens are never pointers.
        if unsafe {
            kevent(
                self.0.as_raw_fd(),
                changes.as_ptr(),
                changes.len() as i32,
                ptr::null_mut(),
                0,
                ptr::null(),
            )
        } < 0
        {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
    fn wait(&self, events: &mut [Event], end: Option<Instant>) -> io::Result<usize> {
        let timeout = end.map(|at| {
            let d = at.saturating_duration_since(Instant::now());
            Timeout {
                seconds: d.as_secs() as i64,
                nanos: d.subsec_nanos().into(),
            }
        });
        // SAFETY: all output slots and the optional timespec live through this call.
        let n = unsafe {
            kevent(
                self.0.as_raw_fd(),
                ptr::null(),
                0,
                events.as_mut_ptr(),
                events.len() as i32,
                timeout.as_ref().map_or(ptr::null(), ptr::from_ref),
            )
        };
        if n < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(n as usize)
    }
}
fn event(fd: &impl AsRawFd, filter: i16, flags: u16, token: usize) -> Event {
    Event {
        fd: fd.as_raw_fd() as usize,
        filter,
        flags,
        token,
        ..Event::default()
    }
}

type Deadlines = HashMap<usize, Instant>;
impl Tunnel {
    fn progress(
        &mut self,
        q: &Queue,
        shared: &Shared,
        e: Event,
        scratch: &mut [u8],
        now: Instant,
        deadlines: &mut Deadlines,
    ) -> io::Result<Option<Outcome>> {
        let token = e.token;
        let (flow, from, to) = if token & 1 == 0 {
            (&mut self.upload, self.client.as_ref(), self.remote.as_ref())
        } else {
            (
                &mut self.download,
                self.remote.as_ref(),
                self.client.as_ref(),
            )
        };
        let writing = e.filter == WRITE;
        let previous = flow.count;
        flow.step(from, to, !writing, writing, scratch, now)?;
        if writing && flow.count != previous {
            shared.state.lock().unwrap().stats.tcp_resumed_bytes += flow.count - previous;
        }
        if let Some(p) = &flow.pending {
            deadlines.insert(token, p.deadline);
        } else if writing {
            deadlines.remove(&token);
        }
        if flow.closed {
            q.change(&[event(from, READ, DELETE, token)])?;
            if self.upload.closed && self.download.closed {
                return Ok(Some(Outcome::Complete(
                    self.upload.count,
                    self.download.count,
                )));
            }
        } else if writing && flow.reading() {
            q.change(&[
                event(to, WRITE, DELETE, token),
                event(from, READ, ADD, token),
            ])?;
        } else if !writing && flow.pending.is_some() {
            q.change(&[
                event(from, READ, DELETE, token),
                event(to, WRITE, ADD, token),
            ])?;
        }
        Ok(None)
    }
}

pub(super) fn run(
    shared: &Shared,
    mut signal: Signal,
    incoming: &Mutex<Option<Vec<Tunnel>>>,
    drain: &mut Vec<Tunnel>,
) -> io::Result<()> {
    let q = Queue::new()?;
    q.change(&[event(&signal, READ, ADD, 0)])?;
    let mut sessions = HashMap::<usize, Tunnel>::new();
    let mut deadlines = Deadlines::new();
    let mut scratch = Vec::new();
    let mut events = [Event::default(); 64];
    let result = (|| loop {
        let next = deadlines.values().copied().min();
        let n = match q.wait(&mut events, next) {
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            r => r?,
        };
        let now = Instant::now();
        if next.is_some_and(|end| end <= now) {
            deadlines.retain(|&token, end| {
                if *end <= now {
                    if let Some(t) = sessions.remove(&(token >> 1)) {
                        shared.finish(t.id, Outcome::Failed);
                    }
                }
                sessions.contains_key(&(token >> 1))
            });
        }
        for &e in &events[..n] {
            let token = e.token;
            if token == 0 {
                if signal.read(&mut [0])? == 0 {
                    return Ok(());
                }
                scratch.resize(128 * 1024, 0);
                for t in incoming.lock().unwrap().as_mut().unwrap().drain(..) {
                    // IDs, unlike descriptor numbers, do not alias a later tunnel in this batch.
                    let key = t.id as usize + 1;
                    if q.change(&[
                        event(t.client.as_ref(), READ, ADD, key << 1),
                        event(t.remote.as_ref(), READ, ADD, (key << 1) | 1),
                    ])
                    .is_ok()
                    {
                        sessions.insert(key, t);
                    } else {
                        shared.finish(t.id, Outcome::Failed);
                    }
                }
                continue;
            }
            let key = token >> 1;
            let Some(t) = sessions.get_mut(&key) else {
                continue;
            };
            let outcome = if e.flags & ERROR != 0 {
                Outcome::Failed
            } else {
                match t.progress(&q, shared, e, &mut scratch, now, &mut deadlines) {
                    Ok(None) => {
                        if e.filter == READ && deadlines.contains_key(&token) {
                            shared.state.lock().unwrap().stats.tcp_backpressure += 1;
                        }
                        continue;
                    }
                    Ok(Some(outcome)) => outcome,
                    Err(_) => Outcome::Failed,
                }
            };
            let t = sessions.remove(&key).unwrap();
            deadlines.remove(&(key << 1));
            deadlines.remove(&((key << 1) | 1));
            shared.finish(t.id, outcome);
        }
    })();
    drain.extend(sessions.into_values());
    result
}
