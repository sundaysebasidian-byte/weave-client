//! A single packet owner waits for either the Wintun read event or Winsock.
//! Group sockets so a single reply does not require WSAPoll on all 512 streams.
use super::{Entry, WSAGetLastError};
use std::io;
use std::net::UdpSocket;
use std::os::windows::io::{
    AsRawHandle, AsRawSocket, BorrowedHandle, FromRawHandle, OwnedHandle, RawHandle, RawSocket,
};
use std::ptr;

const GROUPS: usize = 8;

fn group(fd: RawSocket) -> usize {
    ((fd >> 2) ^ (fd >> 8)) as usize % GROUPS
}

const FD_READ: i32 = 1;
const FD_WRITE: i32 = 2;
const FD_CLOSE: i32 = 32;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateEventW(attr: *mut (), manual: i32, set: i32, name: *const u16) -> RawHandle;
    fn ResetEvent(handle: RawHandle) -> i32;
    fn WaitForMultipleObjects(count: u32, handles: *const RawHandle, all: i32, millis: u32) -> u32;
}
#[link(name = "ws2_32")]
unsafe extern "system" {
    fn WSAEventSelect(socket: RawSocket, event: RawHandle, mask: i32) -> i32;
    fn WSAEnumNetworkEvents(socket: RawSocket, event: RawHandle, events: *mut [i32; 11]) -> i32;
}

pub(super) struct Network {
    events: Vec<OwnedHandle>,
    subset: Vec<Entry>,
    pub probe: bool,
}

fn last_error() -> io::Error {
    // SAFETY: Winsock records errors on this thread.
    io::Error::from_raw_os_error(unsafe { WSAGetLastError() })
}

impl Network {
    pub fn new(signal: &UdpSocket) -> io::Result<Self> {
        let mut events = Vec::with_capacity(GROUPS);
        for _ in 0..GROUPS {
            // SAFETY: unnamed manual-reset events, closed after the sockets.
            let handle = unsafe { CreateEventW(ptr::null_mut(), 1, 0, ptr::null()) };
            if handle.is_null() {
                return Err(io::Error::last_os_error());
            }
            events.push(unsafe { OwnedHandle::from_raw_handle(handle) });
        }
        let mut network = Self {
            events,
            subset: Vec::new(),
            probe: true,
        };
        network.register(signal, false)?;
        Ok(network)
    }

    pub fn register(&mut self, socket: &impl AsRawSocket, write: bool) -> io::Result<()> {
        let mask = FD_READ | FD_CLOSE | if write { FD_WRITE } else { 0 };
        let event = self.events[group(socket.as_raw_socket())].as_raw_handle();
        // SAFETY: these sockets are owned by the packet engine, already
        // nonblocking, and remain associated only until closesocket.
        if unsafe { WSAEventSelect(socket.as_raw_socket(), event, mask) } != 0 {
            return Err(last_error());
        }
        self.probe = true;
        Ok(())
    }

    pub fn wait(
        &mut self,
        entries: &mut [Entry],
        device: BorrowedHandle<'_>,
        timeout: u32,
    ) -> io::Result<()> {
        let probe = std::mem::take(&mut self.probe);
        let mut handles = [device.as_raw_handle(); GROUPS + 1];
        for (i, event) in self.events.iter().enumerate() {
            handles[i] = event.as_raw_handle();
        }
        let mut mask = 0u32;
        let mut first = 0;
        let mut millis = if probe { 0 } else { timeout };
        while first < GROUPS {
            // Windows returns the lowest signaled index. Check only later
            // handles without waiting, so a busy group cannot starve others.
            let tail = &handles[first..];
            // SAFETY: all handles stay live through this wait.
            let code =
                unsafe { WaitForMultipleObjects(tail.len() as u32, tail.as_ptr(), 0, millis) };
            if code == 258 {
                if millis != 0 {
                    // A notification is a hint. At an actual deadline verify the
                    // socket levels once before returning an empty wait.
                    super::poll_entries(entries, 0)?;
                    #[cfg(feature = "device-test")]
                    if entries.iter().any(|e| e.returned != 0) {
                        eprintln!(
                            "DEVICE_AT_DEADLINE wait_ms={millis} signaled={}",
                            entries.iter().filter(|e| e.returned != 0).count()
                        );
                    }
                    return Ok(());
                }
                break;
            }
            if code == u32::MAX {
                return Err(io::Error::last_os_error());
            }
            let index = first + code as usize;
            if index == GROUPS {
                break;
            }
            mask |= 1 << index;
            first = index + 1;
            millis = 0;
            let handle = handles[index];
            if let Some(e) = entries.iter().find(|e| group(e.fd) == index) {
                // Reset before probing socket levels. WSANETWORKEVENTS
                // contains one LONG and FD_MAX_EVENTS (10) error codes.
                let mut record = [0; 11];
                // SAFETY: this socket is still registered with this event.
                if unsafe { WSAEnumNetworkEvents(e.fd, handle, &mut record) } != 0 {
                    return Err(last_error());
                }
            } else {
                // SAFETY: no current interests. Re-enabling a socket always
                // requests a fresh probe even if a window held it paused.
                if unsafe { ResetEvent(handle) } == 0 {
                    return Err(io::Error::last_os_error());
                }
            }
        }
        if probe || mask.count_ones() >= GROUPS as u32 / 2 {
            return super::poll_entries(entries, 0);
        }
        if mask != 0 {
            let interested = |e: &Entry| mask & (1 << group(e.fd)) != 0;
            self.subset.clear();
            self.subset
                .extend(entries.iter().filter(|e| interested(e)).copied());
            if !self.subset.is_empty() {
                super::poll_entries(&mut self.subset, 0)?;
                for (entry, hit) in entries
                    .iter_mut()
                    .filter(|e| interested(e))
                    .zip(&self.subset)
                {
                    entry.returned = hit.returned;
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::windows::io::AsHandle;

    #[test]
    fn deadline_catches_a_datagram_after_notification_was_consumed() {
        let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
        let peer = UdpSocket::bind("127.0.0.1:0").unwrap();
        let mut network = Network::new(&socket).unwrap();
        let fd = socket.as_raw_socket();
        let slot = group(fd);
        let handle = network.events[slot].as_raw_handle();
        peer.send_to(b"x", socket.local_addr().unwrap()).unwrap();
        // SAFETY: the event and socket belong to this fixture throughout.
        assert_eq!(unsafe { WaitForMultipleObjects(1, &handle, 0, 2000) }, 0);
        let mut flags = [0; 11];
        assert_eq!(unsafe { WSAEnumNetworkEvents(fd, handle, &mut flags) }, 0);
        assert_eq!(flags[0] & FD_READ, FD_READ);
        network.probe = false;
        // A distinct unsignaled event stands in for the Wintun device.
        // SAFETY: on success this is a fresh event with a single owner.
        let signal = unsafe { CreateEventW(ptr::null_mut(), 1, 0, ptr::null()) };
        assert!(!signal.is_null());
        let device = unsafe { OwnedHandle::from_raw_handle(signal) };
        let mut entries = [Entry {
            fd,
            events: 0x100,
            returned: 0,
        }];
        network.wait(&mut entries, device.as_handle(), 10).unwrap();
        assert_ne!(entries[0].returned, 0);
        let mut buf = [0];
        assert_eq!(socket.recv_from(&mut buf).unwrap().0, 1);
        assert_eq!(&buf, b"x");
    }
}
