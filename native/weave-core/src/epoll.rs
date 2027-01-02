//! Linux and Android TCP readiness. Each descriptor stays registered until
//! its interest changes. Tokens identify a connection even across fd reuse.
use super::*;
use std::collections::HashMap;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

const INPUT: u32 = 1;
const OUTPUT: u32 = 4;
const ERROR: u32 = 8 | 16;
const ADD: i32 = 1;
const DELETE: i32 = 2;
const MODIFY: i32 = 3;

#[repr(C)]
#[cfg_attr(target_arch = "x86_64", repr(packed))]
#[derive(Clone, Copy, Default)]
struct Event {
    mask: u32,
    token: u64,
}

unsafe extern "C" {
    fn epoll_create1(flags: i32) -> i32;
    fn epoll_ctl(queue: i32, op: i32, fd: i32, event: *mut Event) -> i32;
    fn epoll_wait(queue: i32, events: *mut Event, capacity: i32, timeout: i32) -> i32;
}

pub(crate) struct Queue(OwnedFd);

impl AsRawFd for Queue {
    fn as_raw_fd(&self) -> i32 {
        self.0.as_raw_fd()
    }
}

impl Queue {
    pub(crate) fn new() -> io::Result<Self> {
        // SAFETY: successful creation with EPOLL_CLOEXEC returns a new descriptor.
        let fd = unsafe { epoll_create1(0x80000) };
        if fd < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(Self(unsafe { OwnedFd::from_raw_fd(fd) }))
    }

    pub(crate) fn interest(&self, socket: &impl AsRawFd, old: u8, mask: u8) -> io::Result<()> {
        self.change(
            socket,
            socket.as_raw_fd() as u64,
            u32::from(old),
            u32::from(mask),
        )
    }

    pub(crate) fn datagram(
        &self,
        data: &std::net::UdpSocket,
        control: Option<&TcpStream>,
        add: bool,
    ) -> io::Result<()> {
        let (old, next) = if add { (0, 1) } else { (1, 0) };
        self.interest(data, old, next)?;
        if let Some(tcp) = control {
            self.interest(tcp, old, next)?;
        }
        Ok(())
    }

    pub(crate) fn collect(&self, out: &mut Vec<usize>) -> io::Result<()> {
        let mut events = [Event::default(); 64];
        let n = self.wait(&mut events, Some(Instant::now()))?;
        out.extend(events[..n].iter().map(|e| e.token as usize));
        Ok(())
    }

    fn change(&self, socket: &impl AsRawFd, token: u64, old: u32, mask: u32) -> io::Result<()> {
        if old == mask {
            return Ok(());
        }
        let op = if old == 0 {
            ADD
        } else if mask == 0 {
            DELETE
        } else {
            MODIFY
        };
        let mut event = Event { mask, token };
        // SAFETY: the kernel copies event on this call. Neither descriptor transfers ownership.
        if unsafe { epoll_ctl(self.0.as_raw_fd(), op, socket.as_raw_fd(), &mut event) } < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }

    fn wait(&self, events: &mut [Event], deadline: Option<Instant>) -> io::Result<usize> {
        let timeout = deadline.map_or(-1, |end| {
            end.saturating_duration_since(Instant::now())
                .as_nanos()
                .div_ceil(1_000_000) as i32
        });
        // SAFETY: epoll_event is packed on x86_64, naturally aligned on ARM.
        // The array is initialized and exclusively borrowed until return.
        let n = unsafe {
            epoll_wait(
                self.0.as_raw_fd(),
                events.as_mut_ptr(),
                events.len() as i32,
                timeout,
            )
        };
        if n < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(n as usize)
    }
}

fn flags(source: &Flow, destination: &Flow) -> u32 {
    (u32::from(source.reading()) * INPUT) | (u32::from(destination.pending.is_some()) * OUTPUT)
}

impl Tunnel {
    fn interests(&self) -> [u32; 2] {
        [
            flags(&self.upload, &self.download),
            flags(&self.download, &self.upload),
        ]
    }

    fn sync(&self, q: &Queue, key: u64, old: [u32; 2]) -> io::Result<()> {
        let [left, right] = self.interests();
        q.change(self.client.as_ref(), key << 1, old[0], left)?;
        q.change(self.remote.as_ref(), key << 1 | 1, old[1], right)
    }

    fn step(
        &mut self,
        shared: &Shared,
        event: Event,
        scratch: &mut [u8],
        now: Instant,
    ) -> io::Result<()> {
        let (incoming, outgoing, src, dst) = if event.token & 1 == 0 {
            (
                &mut self.upload,
                &mut self.download,
                self.client.as_ref(),
                self.remote.as_ref(),
            )
        } else {
            (
                &mut self.download,
                &mut self.upload,
                self.remote.as_ref(),
                self.client.as_ref(),
            )
        };
        if event.mask & (INPUT | ERROR) != 0 && incoming.reading() {
            incoming.step(src, dst, true, false, scratch, now)?;
        }
        if event.mask & (OUTPUT | ERROR) != 0 && outgoing.pending.is_some() {
            let before = outgoing.count;
            outgoing.step(dst, src, false, true, scratch, now)?;
            if before != outgoing.count {
                shared.state.lock().unwrap().stats.tcp_resumed_bytes += outgoing.count - before;
            }
        }
        Ok(())
    }
}

pub(super) fn run(
    shared: &Shared,
    mut signal: Signal,
    incoming: &Mutex<Option<Vec<Tunnel>>>,
    drain: &mut Vec<Tunnel>,
) -> io::Result<()> {
    let q = Queue::new()?;
    q.change(&signal, 0, 0, INPUT)?;
    let mut sessions = HashMap::<u64, Tunnel>::new();
    let mut deadlines = HashMap::<u64, Instant>::new();
    let mut scratch = Vec::new();
    let mut events = [Event::default(); 64];
    let result = (|| loop {
        let next = deadlines.values().min().copied();
        let n = match q.wait(&mut events, next) {
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            result => result?,
        };
        let now = Instant::now();
        if next.is_some_and(|end| end <= now) {
            deadlines.retain(|key, end| {
                if *end > now {
                    return true;
                }
                let t = sessions.remove(key).unwrap();
                shared.finish(t.id, Outcome::Failed);
                false
            });
        }
        for &event in &events[..n] {
            if event.token == 0 {
                if signal.read(&mut [0])? == 0 {
                    return Ok(());
                }
                scratch.resize(128 * 1024, 0);
                for t in incoming.lock().unwrap().as_mut().unwrap().drain(..) {
                    let key = t.id + 1;
                    if t.sync(&q, key, [0; 2]).is_ok() {
                        sessions.insert(key, t);
                    } else {
                        shared.finish(t.id, Outcome::Failed);
                    }
                }
                continue;
            }
            let key = event.token >> 1;
            let Some(t) = sessions.get_mut(&key) else {
                continue;
            };
            let old = t.interests();
            let status = t
                .step(shared, event, &mut scratch, now)
                .and_then(|()| t.sync(&q, key, old));
            let outcome = match status {
                Err(_) => Outcome::Failed,
                Ok(()) if t.upload.closed && t.download.closed => {
                    Outcome::Complete(t.upload.count, t.download.count)
                }
                Ok(()) => {
                    let after = t.interests();
                    if old
                        .iter()
                        .zip(after)
                        .any(|(a, b)| a & OUTPUT == 0 && b & OUTPUT != 0)
                    {
                        shared.state.lock().unwrap().stats.tcp_backpressure += 1;
                    }
                    if (after[0] | after[1]) & OUTPUT != 0 {
                        let end = [&t.upload, &t.download]
                            .into_iter()
                            .filter_map(|f| f.pending.as_ref().map(|p| p.deadline))
                            .min()
                            .unwrap();
                        deadlines.insert(key, end);
                    } else if (old[0] | old[1]) & OUTPUT != 0 {
                        deadlines.remove(&key);
                    }
                    continue;
                }
            };
            deadlines.remove(&key);
            let t = sessions.remove(&key).unwrap();
            shared.finish(t.id, outcome);
        }
    })();
    drain.extend(sessions.into_values());
    result
}
