//! The only operations posted on this private port are boxed Winsock requests
//! and null-pointer control packets. Ownership returns on dequeue, even on error.
use std::io;
use std::net::TcpStream;
use std::os::windows::io::{
    AsRawHandle, AsRawSocket, FromRawHandle, OwnedHandle, RawHandle, RawSocket,
};
use std::ptr;

#[derive(Default)]
#[repr(C)]
struct Overlapped {
    internal: usize,
    high: usize,
    offset: [u32; 2],
    event: usize,
}

#[repr(C)]
pub(super) struct Operation {
    overlapped: Overlapped,
    pub id: u64,
    pub side: usize,
    pub pending: Vec<u8>,
    pub offset: usize,
}

impl Operation {
    pub fn new(id: u64, side: usize) -> Box<Self> {
        Box::new(Self {
            overlapped: Overlapped::default(),
            id,
            side,
            pending: Vec::new(),
            offset: 0,
        })
    }
}

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct Entry {
    key: usize,
    request: *mut Overlapped,
    internal: usize,
    bytes: u32,
}

#[repr(C)]
struct Buffer {
    len: u32,
    data: *mut u8,
}

#[link(name = "kernel32")]
unsafe extern "system" {
    fn SetFileCompletionNotificationModes(file: RawHandle, flags: u8) -> i32;
    fn CreateIoCompletionPort(
        file: RawHandle,
        port: RawHandle,
        key: usize,
        threads: u32,
    ) -> RawHandle;
    fn PostQueuedCompletionStatus(
        port: RawHandle,
        bytes: u32,
        key: usize,
        request: *mut Overlapped,
    ) -> i32;
    fn GetQueuedCompletionStatusEx(
        port: RawHandle,
        entries: *mut Entry,
        count: u32,
        removed: *mut u32,
        timeout: u32,
        alertable: i32,
    ) -> i32;
}

#[link(name = "ws2_32")]
unsafe extern "system" {
    fn setsockopt(socket: RawSocket, level: i32, name: i32, value: *const i32, length: i32) -> i32;
    fn WSARecv(
        socket: RawSocket,
        buf: *mut Buffer,
        count: u32,
        received: *mut u32,
        flags: *mut u32,
        request: *mut Overlapped,
        callback: *mut (),
    ) -> i32;
    fn WSASend(
        socket: RawSocket,
        buf: *mut Buffer,
        count: u32,
        sent: *mut u32,
        flags: u32,
        request: *mut Overlapped,
        callback: *mut (),
    ) -> i32;
    fn WSAGetLastError() -> i32;
}

pub(super) enum Event {
    Incoming,
    Stop,
    Done(Box<Operation>, usize, bool),
}

pub(super) struct Port(OwnedHandle);
impl Port {
    pub fn new() -> io::Result<Self> {
        // SAFETY: INVALID_HANDLE_VALUE with a null port creates a new owned handle.
        let h = unsafe { CreateIoCompletionPort(usize::MAX as RawHandle, ptr::null_mut(), 0, 1) };
        if h.is_null() {
            return Err(io::Error::last_os_error());
        }
        Ok(Self(unsafe { OwnedHandle::from_raw_handle(h) }))
    }
    pub fn attach(&self, stream: &TcpStream) -> io::Result<()> {
        // SAFETY: both handles are borrowed for this call; no ownership transfer.
        let h = unsafe {
            CreateIoCompletionPort(
                stream.as_raw_socket() as RawHandle,
                self.0.as_raw_handle(),
                0,
                0,
            )
        };
        if h.is_null() {
            return Err(io::Error::last_os_error());
        }
        // Leave space for the next read while the last burst is being forwarded.
        let bytes: i32 = 256 * 1024;
        for option in [0x1001, 0x1002] {
            // SO_SNDBUF, SO_RCVBUF
            // SAFETY: setsockopt copies the 32-bit value before returning.
            if unsafe { setsockopt(stream.as_raw_socket(), 0xffff, option, &bytes, 4) } != 0 {
                return Err(io::Error::from_raw_os_error(unsafe { WSAGetLastError() }));
            }
        }
        // FILE_SKIP_SET_EVENT_ON_HANDLE suppresses redundant handle signaling.
        // Completions (including synchronous ones) still go to the port.
        if unsafe { SetFileCompletionNotificationModes(stream.as_raw_socket() as RawHandle, 2) }
            == 0
        {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
    pub fn wake(&self, stop: bool) -> io::Result<()> {
        // SAFETY: control packets contain no borrowed data.
        if unsafe {
            PostQueuedCompletionStatus(
                self.0.as_raw_handle(),
                0,
                usize::from(stop),
                ptr::null_mut(),
            )
        } == 0
        {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
    pub fn submit(&self, socket: &TcpStream, mut op: Box<Operation>) -> io::Result<()> {
        op.overlapped = Overlapped::default();
        let buf = &mut op.pending[op.offset..];
        let mut wsabuf = Buffer {
            len: buf.len() as u32,
            data: if buf.is_empty() {
                ptr::null_mut()
            } else {
                buf.as_mut_ptr()
            },
        };
        let pointer = Box::into_raw(op);
        let mut flags = 0;
        // SAFETY: OVERLAPPED is the first repr(C) field. Winsock captures the
        // WSABUF during submission. The allocation and any payload remain owned
        // by this port until completion, including immediate success.
        let err = unsafe {
            let result = if wsabuf.len == 0 {
                WSARecv(
                    socket.as_raw_socket(),
                    &mut wsabuf,
                    1,
                    ptr::null_mut(),
                    &mut flags,
                    pointer.cast(),
                    ptr::null_mut(),
                )
            } else {
                WSASend(
                    socket.as_raw_socket(),
                    &mut wsabuf,
                    1,
                    ptr::null_mut(),
                    0,
                    pointer.cast(),
                    ptr::null_mut(),
                )
            };
            if result == 0 {
                return Ok(());
            }
            WSAGetLastError()
        };
        if err == 997 {
            return Ok(());
        } // WSA_IO_PENDING
          // SAFETY: synchronous rejection never produces a completion.
        drop(unsafe { Box::from_raw(pointer) });
        Err(io::Error::from_raw_os_error(err))
    }
    pub fn wait(&self, timeout: u32, events: &mut Vec<Event>) -> io::Result<()> {
        let mut entries = [Entry::default(); 64];
        let mut count = 0;
        // SAFETY: the array and count are valid until this synchronous call returns.
        if unsafe {
            GetQueuedCompletionStatusEx(
                self.0.as_raw_handle(),
                entries.as_mut_ptr(),
                entries.len() as u32,
                &mut count,
                timeout,
                0,
            )
        } == 0
        {
            let e = io::Error::last_os_error();
            if e.raw_os_error() == Some(258) {
                return Ok(());
            } // WAIT_TIMEOUT
            return Err(e);
        }
        for e in &entries[..count as usize] {
            events.push(if e.request.is_null() {
                if e.key == 0 {
                    Event::Incoming
                } else {
                    Event::Stop
                }
            } else {
                // SAFETY: one completion per accepted request, including cancellation.
                let op = unsafe { Box::from_raw(e.request.cast::<Operation>()) };
                let success = op.overlapped.internal == 0;
                Event::Done(op, e.bytes as usize, success)
            });
        }
        Ok(())
    }
}
