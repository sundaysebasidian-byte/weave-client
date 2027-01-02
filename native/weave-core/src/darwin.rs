use std::io;
use std::net::UdpSocket;
use std::os::fd::AsRawFd;

unsafe extern "C" {
    fn setsockopt(fd: i32, level: i32, name: i32, value: *const i32, len: u32) -> i32;
}

pub fn udp_send_buffer(socket: &UdpSocket) -> io::Result<()> {
    // XNU uses the UDP socket send high-water mark as its datagram size limit.
    // Set it on the lab sockets only, leaving the host's udp.maxdgram unchanged.
    const SOL_SOCKET: i32 = 0xffff;
    const SO_SNDBUF: i32 = 0x1001;
    let size: i32 = 65535;
    // SAFETY: setsockopt reads this initialized int during the call, and
    // the borrowed socket remains open for its duration.
    let result = unsafe {
        setsockopt(
            socket.as_raw_fd(),
            SOL_SOCKET,
            SO_SNDBUF,
            &size,
            size_of::<i32>() as u32,
        )
    };
    if result != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}
