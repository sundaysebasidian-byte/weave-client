//! Socket readiness for TCP relays and UDP associations. No callbacks or borrowed buffers escape poll.
#[cfg(windows)]
#[path = "win_event.rs"]
mod win_event;
use std::io::{self, ErrorKind};
use std::net::TcpStream;
#[cfg(windows)]
pub(crate) use std::net::UdpSocket as Signal;
#[cfg(unix)]
use std::os::fd::{AsRawFd, RawFd};
#[cfg(unix)]
pub(crate) use std::os::unix::net::UnixStream as Signal;
#[cfg(windows)]
use std::os::windows::io::{AsRawSocket, RawSocket};
use std::sync::Arc;

/// Wakes a blocked owner without borrowing the tunnel on the signaling thread.
#[derive(Clone)]
pub struct Waker(Arc<Signal>);

impl Waker {
    pub fn wake(&self) -> io::Result<()> {
        #[cfg(unix)]
        let sent = std::io::Write::write_all(&mut &*self.0, &[1]);
        #[cfg(windows)]
        let sent = self.0.send(&[1]).map(|_| ());
        match sent {
            // There is already an unread wakeup on the other side.
            Err(e) if e.kind() == ErrorKind::WouldBlock => Ok(()),
            result => result,
        }
    }
}

pub(crate) fn channel() -> io::Result<(Signal, Waker)> {
    #[cfg(unix)]
    let (signal, notify) = Signal::pair()?;
    #[cfg(windows)]
    let (signal, notify) = {
        let local = (std::net::Ipv4Addr::LOCALHOST, 0);
        let signal = Signal::bind(local)?;
        let notify = Signal::bind(local)?;
        signal.connect(notify.local_addr()?)?;
        notify.connect(signal.local_addr()?)?;
        (signal, notify)
    };
    signal.set_nonblocking(true)?;
    notify.set_nonblocking(true)?;
    Ok((signal, Waker(Arc::new(notify))))
}

pub(crate) fn drain(signal: &Signal) -> io::Result<()> {
    #[cfg(unix)]
    let mut signal = signal;
    loop {
        #[cfg(unix)]
        let read = std::io::Read::read(&mut signal, &mut [0; 256]);
        #[cfg(windows)]
        let read = signal.recv(&mut [0; 1]);
        match read {
            Ok(0) => return Err(ErrorKind::UnexpectedEof.into()),
            Ok(_) => (),
            Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(()),
            Err(e) => return Err(e),
        }
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
struct Entry {
    #[cfg(unix)]
    fd: RawFd,
    #[cfg(windows)]
    fd: RawSocket,
    events: i16,
    returned: i16,
}

#[cfg(unix)]
unsafe extern "C" {
    fn poll(fds: *mut Entry, count: Count, timeout_ms: i32) -> i32;
}

#[cfg(target_os = "linux")]
type Count = std::ffi::c_ulong;
#[cfg(any(target_os = "macos", target_os = "android", target_os = "ios", windows))]
type Count = u32;

#[cfg(windows)]
#[link(name = "ws2_32")]
unsafe extern "system" {
    #[link_name = "WSAPoll"]
    fn poll(fds: *mut Entry, count: Count, timeout_ms: i32) -> i32;
    fn WSAGetLastError() -> i32;
}

#[derive(Default)]
pub(super) struct Ready {
    entries: Vec<Entry>,
    #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
    streams: Option<Streams>,
    #[cfg(windows)]
    network: Option<win_event::Network>,
}

#[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
struct Streams {
    queue: crate::relay::Queue,
    signaled: Vec<usize>,
}

#[derive(Default)]
pub(super) struct Interest {
    index: Option<usize>,
    #[cfg(any(
        windows,
        target_os = "linux",
        target_os = "android",
        target_os = "macos"
    ))]
    mask: u8,
}

impl Ready {
    pub fn clear(&mut self) {
        self.entries.clear();
    }

    // Keep a small poll set for the adapter, datagrams and dial completions.
    // Once TCP is busy, the queue tracks sockets until their owner closes them.
    #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
    pub fn streams(&mut self, count: usize) -> io::Result<()> {
        if self.streams.is_none() && count >= 16 {
            self.streams = Some(Streams {
                queue: crate::relay::Queue::new()?,
                signaled: Vec::with_capacity(64),
            });
        }
        Ok(())
    }

    #[cfg(unix)]
    pub fn stream_events(&self) -> Option<&[usize]> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(streams) = &self.streams {
            return Some(&streams.signaled);
        }
        None
    }

    #[cfg(windows)]
    pub fn start_network(&mut self, signal: &std::net::UdpSocket) -> io::Result<()> {
        if self.network.is_none() {
            self.network = Some(win_event::Network::new(signal)?);
        }
        Ok(())
    }

    #[cfg(windows)]
    pub fn watch_path(
        &mut self,
        data: &std::net::UdpSocket,
        control: Option<&TcpStream>,
    ) -> io::Result<bool> {
        let Some(net) = &mut self.network else {
            return Ok(false);
        };
        net.register(data, false)?;
        if let Some(socket) = control {
            net.register(socket, false)?;
        }
        Ok(true)
    }

    #[cfg(windows)]
    pub fn wait_event(
        &mut self,
        device: std::os::windows::io::BorrowedHandle<'_>,
        ms: u32,
    ) -> io::Result<()> {
        self.network
            .as_mut()
            .unwrap()
            .wait(&mut self.entries, device, ms)
    }

    pub fn stream(
        &mut self,
        socket: &TcpStream,
        read: bool,
        write: bool,
        state: &mut Interest,
    ) -> io::Result<()> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(s) = &self.streams {
            let mask = u8::from(read) | (u8::from(write) * 4);
            if mask != state.mask {
                s.queue.interest(socket, state.mask, mask)?;
                state.mask = mask;
            }
            state.index = (mask != 0).then_some(socket.as_raw_fd() as usize);
            return Ok(());
        }
        #[cfg(windows)]
        if let Some(net) = &mut self.network {
            // A window update can re-enable reading bytes already queued.
            // A batched upload may also be ready before the first FD_WRITE.
            let mask = 8 | u8::from(read) | (u8::from(write) * 4);
            if state.mask == 0 {
                net.register(socket, true)?;
            }
            net.probe |= mask & !state.mask != 0;
            state.mask = mask;
        }
        state.index = self.interest(socket, read, write);
        Ok(())
    }

    pub fn stream_signaled(&self, state: &Interest) -> bool {
        let Some(index) = state.index else {
            return false;
        };
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(s) = &self.streams {
            return s.signaled.contains(&index);
        }
        self.signaled(index)
    }

    pub fn watch(
        &mut self,
        #[cfg(unix)] socket: &impl AsRawFd,
        #[cfg(windows)] socket: &impl AsRawSocket,
    ) -> usize {
        self.interest(socket, true, false).unwrap()
    }

    pub fn interest(
        &mut self,
        #[cfg(unix)] socket: &impl AsRawFd,
        #[cfg(windows)] socket: &impl AsRawSocket,
        read: bool,
        write: bool,
    ) -> Option<usize> {
        if !read && !write {
            return None;
        }
        #[cfg(unix)]
        let (input, output) = (1, 4); // POLLIN, POLLOUT
        #[cfg(windows)]
        let (input, output) = (0x100, 0x10); // POLLRDNORM, POLLWRNORM
        self.entries.push(Entry {
            #[cfg(unix)]
            fd: socket.as_raw_fd(),
            #[cfg(windows)]
            fd: socket.as_raw_socket(),
            events: (if read { input } else { 0 }) | (if write { output } else { 0 }),
            returned: 0,
        });
        Some(self.entries.len() - 1)
    }

    pub fn wait(&mut self, timeout_ms: i32) -> io::Result<()> {
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(s) = &self.streams {
            self.entries.push(Entry {
                fd: s.queue.as_raw_fd(),
                events: 1,
                returned: 0,
            });
        }
        poll_entries(&mut self.entries, timeout_ms)?;
        #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
        if let Some(s) = &mut self.streams {
            s.signaled.clear();
            if self.entries.pop().unwrap().returned != 0 {
                // Sessions exclusively own their sockets. No fd can be replaced
                // between this wait and dispatch in the same owner loop.
                s.queue.collect(&mut s.signaled)?;
            }
        }
        Ok(())
    }

    pub fn signaled(&self, index: usize) -> bool {
        self.entries[index].returned != 0
    }
}

fn poll_entries(entries: &mut [Entry], timeout_ms: i32) -> io::Result<()> {
    // SAFETY: repr(C) matches pollfd / WSAPOLLFD. The OS only updates
    // returned in these initialized entries during this synchronous call.
    let n = unsafe { poll(entries.as_mut_ptr(), entries.len() as Count, timeout_ms) };
    if n < 0 {
        #[cfg(windows)]
        // SAFETY: no arguments. Winsock records the error on this thread.
        let e = io::Error::from_raw_os_error(unsafe { WSAGetLastError() });
        #[cfg(unix)]
        let e = io::Error::last_os_error();
        return Err(e);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::{Ipv4Addr, TcpListener};

    #[test]
    fn tcp_interest_tracks_backpressure_half_close_and_descriptor_turnover() {
        let accept = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let mut ready = Ready::default();
        for _ in 0..4 {
            let mut sender = TcpStream::connect(accept.local_addr().unwrap()).unwrap();
            let (mut socket, _) = accept.accept().unwrap();
            socket.set_nonblocking(true).unwrap();
            let mut interest = Interest::default();
            let mut step = |read, write, busy: bool, expect: bool| {
                ready.clear();
                ready.watch(&accept);
                #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
                ready.streams(if busy { 32 } else { 1 })?;
                let _ = busy;
                ready.stream(&socket, read, write, &mut interest)?;
                ready.wait(if expect { 2000 } else { 0 })?;
                assert_eq!(ready.stream_signaled(&interest), expect);
                io::Result::Ok(())
            };
            step(true, false, false, false).unwrap();
            step(true, true, true, true).unwrap();
            step(true, false, true, false).unwrap();
            sender.write_all(b"x").unwrap();
            step(false, false, true, false).unwrap();
            step(false, true, true, true).unwrap();
            step(true, false, true, true).unwrap();
            let mut b = [0];
            (&socket).read_exact(&mut b).unwrap();
            assert_eq!(b, *b"x");
            step(true, false, true, false).unwrap();
            sender.shutdown(std::net::Shutdown::Write).unwrap();
            step(true, false, true, true).unwrap();
            assert_eq!(socket.read(&mut b).unwrap(), 0);
        }
    }
}
