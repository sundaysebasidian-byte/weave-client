//! A fixed set of event loops owns established tunnels. Only blocked writes retain data.
#[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
use crate::ready::Ready;
use crate::{Outcome, Shared};
#[cfg(target_os = "macos")]
#[allow(unsafe_code)]
#[path = "kqueue.rs"]
mod kqueue;
#[cfg(target_os = "macos")]
use kqueue::run;
#[cfg(target_os = "macos")]
pub(crate) use kqueue::Queue;
#[cfg(any(target_os = "linux", target_os = "android"))]
#[allow(unsafe_code)]
#[path = "epoll.rs"]
mod epoll;
#[cfg(any(target_os = "linux", target_os = "android"))]
use epoll::run;
#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) use epoll::Queue;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::os::unix::net::UnixStream as Signal;
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

const WRITE_TIMEOUT: Duration = Duration::from_secs(6);

pub(super) struct Sender {
    signal: Signal,
    queue: Arc<Mutex<Option<Vec<Tunnel>>>>,
}

impl Sender {
    pub fn start(shared: Arc<Shared>) -> io::Result<(Arc<Self>, JoinHandle<io::Result<()>>)> {
        let (signal, receiver) = Signal::pair()?;
        let queue = Arc::new(Mutex::new(Some(Vec::new())));
        let sender = Arc::new(Self {
            signal,
            queue: queue.clone(),
        });
        let handle = thread::Builder::new()
            .name("weave-relay".into())
            .stack_size(256 * 1024)
            .spawn(move || {
                let mut tunnels = Vec::new();
                let result = run(&shared, receiver, &queue, &mut tunnels);
                let queued = queue.lock().unwrap().take().unwrap();
                for t in tunnels.into_iter().chain(queued) {
                    shared.finish(t.id, Outcome::Failed);
                }
                result
            })?;
        Ok((sender, handle))
    }

    pub fn submit(
        &self,
        id: u64,
        client: Arc<TcpStream>,
        remote: Arc<TcpStream>,
        up: u64,
        down: u64,
    ) -> io::Result<()> {
        client.set_nonblocking(true)?;
        remote.set_nonblocking(true)?;
        let mut queue = self.queue.lock().unwrap();
        let incoming = queue.as_mut().ok_or(ErrorKind::BrokenPipe)?;
        // The lock keeps the wakeup and the empty -> nonempty transition together.
        if incoming.is_empty() {
            (&self.signal).write_all(&[1])?;
        }
        incoming.push(Tunnel {
            id,
            client,
            remote,
            upload: Flow::new(up),
            download: Flow::new(down),
            #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
            left: None,
            #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
            right: None,
        });
        Ok(())
    }
}

struct Pending {
    bytes: Vec<u8>,
    offset: usize,
    deadline: Instant,
}

struct Flow {
    count: u64,
    closed: bool,
    pending: Option<Pending>,
}

impl Flow {
    fn new(count: u64) -> Self {
        Self {
            count,
            closed: false,
            pending: None,
        }
    }

    fn reading(&self) -> bool {
        !self.closed && self.pending.is_none()
    }

    fn step(
        &mut self,
        mut source: &TcpStream,
        dest: &TcpStream,
        readable: bool,
        writable: bool,
        scratch: &mut [u8],
        now: Instant,
    ) -> io::Result<()> {
        if let Some(pending) = &mut self.pending {
            if now >= pending.deadline {
                return Err(ErrorKind::TimedOut.into());
            }
            if writable {
                let n = send(dest, &pending.bytes[pending.offset..])?;
                self.count += n as u64;
                pending.offset += n;
                if pending.offset == pending.bytes.len() {
                    self.pending = None;
                } else if n > 0 {
                    pending.deadline = now + WRITE_TIMEOUT;
                }
            }
        } else if readable && !self.closed {
            let size = match source.read(scratch) {
                Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(()),
                result => result?,
            };
            if size == 0 {
                self.closed = true;
                let _ = dest.shutdown(Shutdown::Write);
            } else {
                let n = send(dest, &scratch[..size])?;
                self.count += n as u64;
                if n < size {
                    self.pending = Some(Pending {
                        bytes: scratch[n..size].to_vec(),
                        offset: 0,
                        deadline: now + WRITE_TIMEOUT,
                    });
                }
            }
        }
        Ok(())
    }
}

fn send(mut dest: &TcpStream, bytes: &[u8]) -> io::Result<usize> {
    match dest.write(bytes) {
        Err(e) if e.kind() == ErrorKind::WouldBlock => Ok(0),
        Ok(0) => Err(ErrorKind::WriteZero.into()),
        result => result,
    }
}

struct Tunnel {
    id: u64,
    client: Arc<TcpStream>,
    remote: Arc<TcpStream>,
    upload: Flow,
    download: Flow,
    #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
    left: Option<usize>,
    #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
    right: Option<usize>,
}

#[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
impl Tunnel {
    fn watch(&mut self, ready: &mut Ready) {
        self.left = ready.interest(
            self.client.as_ref(),
            self.upload.reading(),
            self.download.pending.is_some(),
        );
        self.right = ready.interest(
            self.remote.as_ref(),
            self.download.reading(),
            self.upload.pending.is_some(),
        );
    }

    fn step(
        &mut self,
        left: bool,
        right: bool,
        scratch: &mut [u8],
        now: Instant,
    ) -> io::Result<()> {
        self.upload
            .step(&self.client, &self.remote, left, right, scratch, now)?;
        self.download
            .step(&self.remote, &self.client, right, left, scratch, now)
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "android")))]
fn run(
    shared: &Shared,
    mut signal: Signal,
    queue: &Mutex<Option<Vec<Tunnel>>>,
    tunnels: &mut Vec<Tunnel>,
) -> io::Result<()> {
    let mut ready = Ready::default();
    let mut scratch = Vec::new();
    loop {
        ready.clear();
        let wake = ready.watch(&signal);
        let mut deadline: Option<Instant> = None;
        for t in &mut *tunnels {
            t.watch(&mut ready);
            for flow in [&t.upload, &t.download] {
                if let Some(pending) = &flow.pending {
                    deadline = Some(deadline.map_or(pending.deadline, |d| d.min(pending.deadline)));
                }
            }
        }
        let timeout = deadline.map_or(-1, |end| {
            end.saturating_duration_since(Instant::now()).as_millis() as i32 + 1
        });
        match ready.wait(timeout) {
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            result => result?,
        }
        let now = Instant::now();
        tunnels.retain_mut(|t| {
            let left = t.left.is_some_and(|i| ready.signaled(i));
            let right = t.right.is_some_and(|i| ready.signaled(i));
            if !left && !right && deadline.is_none_or(|end| end > now) {
                return true;
            }
            let reading_up = t.upload.reading();
            let reading_down = t.download.reading();
            let up = t.upload.count;
            let down = t.download.count;
            let progress = t.step(left, right, &mut scratch, now);
            let resumed = u64::from(!reading_up) * (t.upload.count - up)
                + u64::from(!reading_down) * (t.download.count - down);
            let stalls = u64::from(reading_up && t.upload.pending.is_some())
                + u64::from(reading_down && t.download.pending.is_some());
            if stalls > 0 || resumed > 0 {
                let mut state = shared.state.lock().unwrap();
                state.stats.tcp_backpressure += stalls;
                state.stats.tcp_resumed_bytes += resumed;
            }
            let outcome = match progress {
                Err(_) => Outcome::Failed,
                Ok(()) if t.upload.closed && t.download.closed => {
                    Outcome::Complete(t.upload.count, t.download.count)
                }
                Ok(()) => return true,
            };
            shared.finish(t.id, outcome);
            false
        });
        if ready.signaled(wake) {
            // EOF means the listener and all in-flight handshakes have exited.
            if signal.read(&mut [0])? == 0 {
                return Ok(());
            }
            tunnels.append(queue.lock().unwrap().as_mut().unwrap());
            scratch.resize(128 * 1024, 0);
        }
    }
}
