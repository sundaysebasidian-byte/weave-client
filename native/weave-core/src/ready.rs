//! Socket readiness for a single association. No callbacks or borrowed buffers escape poll.
use std::io;
#[cfg(unix)]
use std::os::fd::{AsRawFd, RawFd};
#[cfg(windows)]
use std::os::windows::io::{AsRawSocket, RawSocket};

#[repr(C)]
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
pub(super) struct Ready(Vec<Entry>);

impl Ready {
    pub fn clear(&mut self) {
        self.0.clear();
    }

    pub fn watch(
        &mut self,
        #[cfg(unix)] socket: &impl AsRawFd,
        #[cfg(windows)] socket: &impl AsRawSocket,
    ) -> usize {
        self.0.push(Entry {
            #[cfg(unix)]
            fd: socket.as_raw_fd(),
            #[cfg(windows)]
            fd: socket.as_raw_socket(),
            #[cfg(unix)]
            events: 1, // POLLIN
            #[cfg(windows)]
            events: 0x100, // POLLRDNORM
            returned: 0,
        });
        self.0.len() - 1
    }

    pub fn wait(&mut self, timeout_ms: i32) -> io::Result<()> {
        // SAFETY: repr(C) matches pollfd / WSAPOLLFD. The OS only updates
        // returned in these initialized entries during this synchronous call.
        let n = unsafe { poll(self.0.as_mut_ptr(), self.0.len() as Count, timeout_ms) };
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

    pub fn signaled(&self, index: usize) -> bool {
        self.0[index].returned != 0
    }
}
