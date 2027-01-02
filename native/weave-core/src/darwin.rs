use std::io;
use std::net::UdpSocket;
use std::os::fd::{AsFd, AsRawFd, BorrowedFd};

unsafe extern "C" {
    fn setsockopt(fd: i32, level: i32, name: i32, value: *const i32, len: u32) -> i32;
}

pub fn udp_send_buffer(socket: &UdpSocket) -> io::Result<()> {
    // XNU uses the UDP socket send high-water mark as its datagram size limit.
    // Set it on the lab sockets only, leaving the host's udp.maxdgram unchanged.
    const SOL_SOCKET: i32 = 0xffff;
    const SO_SNDBUF: i32 = 0x1001;
    set_option(socket.as_fd(), SOL_SOCKET, SO_SNDBUF, 65535)
}

pub fn set_option(socket: BorrowedFd<'_>, level: i32, key: i32, value: i32) -> io::Result<()> {
    // SAFETY: the socket stays open and the integer is read during this call.
    let rc = unsafe {
        setsockopt(
            socket.as_raw_fd(),
            level,
            key,
            &value,
            size_of::<i32>() as u32,
        )
    };
    if rc != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}
