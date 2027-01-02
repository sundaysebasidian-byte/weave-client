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

#[cfg(target_os = "macos")]
pub fn prepare_utun(fd: std::os::fd::BorrowedFd<'_>, mtu: usize) -> io::Result<()> {
    const SOL_SOCKET: i32 = 0xffff;
    const SO_RCVBUF: i32 = 0x1002;
    const SYSPROTO_CONTROL: i32 = 2;
    const UTUN_OPT_MAX_PENDING_PACKETS: i32 = 16;
    const RECEIVE_BYTES: i32 = 512 * 1024;
    // XNU pauses output once the packet count hits this independent limit
    // (one by default), even with room in the socket receive buffer.
    let pending = (RECEIVE_BYTES / 2 / (mtu as i32 + 4)).min(64);
    for (level, key, value) in [
        (SOL_SOCKET, SO_RCVBUF, RECEIVE_BYTES),
        (SYSPROTO_CONTROL, UTUN_OPT_MAX_PENDING_PACKETS, pending),
    ] {
        // SAFETY: the descriptor stays borrowed and the initialized integer
        // is read synchronously by setsockopt.
        let rc = unsafe { setsockopt(fd.as_raw_fd(), level, key, &value, size_of::<i32>() as u32) };
        if rc != 0 {
            return Err(io::Error::last_os_error());
        }
    }
    Ok(())
}
