//! A single packet owner waits for either the Wintun read event or Winsock.
//! The shared network event is only a wakeup. WSAPoll(0) identifies sockets.
use super::WSAGetLastError;
use std::io;
use std::net::UdpSocket;
use std::os::windows::io::{
    AsRawHandle, AsRawSocket, BorrowedHandle, FromRawHandle, OwnedHandle, RawHandle, RawSocket,
};
use std::ptr;

const FD_READ: i32 = 1;
const FD_WRITE: i32 = 2;
const FD_CLOSE: i32 = 32;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateEventW(attr: *mut (), manual: i32, set: i32, name: *const u16) -> RawHandle;
    fn WaitForMultipleObjects(count: u32, handles: *const RawHandle, all: i32, millis: u32) -> u32;
}
#[link(name = "ws2_32")]
unsafe extern "system" {
    fn WSAEventSelect(socket: RawSocket, event: RawHandle, mask: i32) -> i32;
    fn WSAEnumNetworkEvents(socket: RawSocket, event: RawHandle, events: *mut [i32; 11]) -> i32;
}

pub(super) struct Network {
    event: OwnedHandle,
    pub probe: bool,
}

fn last_error() -> io::Error {
    // SAFETY: Winsock records errors on this thread.
    io::Error::from_raw_os_error(unsafe { WSAGetLastError() })
}

impl Network {
    pub fn new(signal: &UdpSocket) -> io::Result<Self> {
        // SAFETY: unnamed manual-reset event. The owner closes it after the sockets.
        let handle = unsafe { CreateEventW(ptr::null_mut(), 1, 0, ptr::null()) };
        if handle.is_null() {
            return Err(io::Error::last_os_error());
        }
        let mut network = Self {
            event: unsafe { OwnedHandle::from_raw_handle(handle) },
            probe: true,
        };
        network.register(signal, false)?;
        Ok(network)
    }

    pub fn register(&mut self, socket: &impl AsRawSocket, write: bool) -> io::Result<()> {
        let mask = FD_READ | FD_CLOSE | if write { FD_WRITE } else { 0 };
        // SAFETY: these sockets are owned by the packet engine, already
        // nonblocking, and remain associated only until closesocket.
        if unsafe { WSAEventSelect(socket.as_raw_socket(), self.event.as_raw_handle(), mask) } != 0
        {
            return Err(last_error());
        }
        self.probe = true;
        Ok(())
    }

    pub fn wait(
        &mut self,
        signal: &UdpSocket,
        device: BorrowedHandle<'_>,
        timeout: u32,
    ) -> io::Result<bool> {
        let probe = std::mem::take(&mut self.probe);
        let handles = [self.event.as_raw_handle(), device.as_raw_handle()];
        // SAFETY: both handles stay live throughout the wait. Device ownership stays with Wintun.
        match unsafe {
            WaitForMultipleObjects(2, handles.as_ptr(), 0, if probe { 0 } else { timeout })
        } {
            0 => {
                // Reset before checking all socket levels. Arrivals after
                // this point signal the next wait. WSANETWORKEVENTS is one
                // LONG followed by FD_MAX_EVENTS (10) integer error codes.
                let mut events = [0; 11];
                if unsafe { WSAEnumNetworkEvents(signal.as_raw_socket(), handles[0], &mut events) }
                    != 0
                {
                    return Err(last_error());
                }
                Ok(true)
            }
            1 | 258 => Ok(probe),
            _ => Err(io::Error::last_os_error()),
        }
    }
}
