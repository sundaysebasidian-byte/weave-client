//! Read the client's own TCP counters, separately from the virtual peer.
use std::net::TcpStream;
use std::os::fd::AsRawFd;

// Darwin netinet/tcp.h tcp_connection_info, through tcpi_txretransmitpackets.
#[derive(Default)]
#[repr(C)]
struct Info {
    state_and_scales: u32,
    options: u32,
    flags: u32,
    rto: u32,
    maxseg: u32,
    ssthresh: u32,
    cwnd: u32,
    snd_wnd: u32,
    snd_sbbytes: u32,
    rcv_wnd: u32,
    rttcur: u32,
    srtt: u32,
    rttvar: u32,
    tfo: u32,
    tx_packets: u64,
    tx_bytes: u64,
    retrans_bytes: u64,
    rx_packets: u64,
    rx_bytes: u64,
    reordered_bytes: u64,
    retrans_packets: u64,
}
unsafe extern "C" {
    fn getsockopt(fd: i32, level: i32, key: i32, data: *mut Info, length: *mut u32) -> i32;
}

pub fn counters(sockets: &[TcpStream], version: &str) {
    const IPPROTO_TCP: i32 = 6;
    const TCP_CONNECTION_INFO: i32 = 0x106;
    let mut retrans = 0;
    let mut retrans_bytes = 0;
    let mut reordered = 0;
    let mut packets = 0;
    let mut mss = u32::MAX;
    let mut min_cwnd = u32::MAX;
    for s in sockets {
        let mut info = Info::default();
        let mut len = size_of::<Info>() as u32;
        // SAFETY: the kernel writes at most len bytes to our initialized,
        // aligned structure. The stream and both pointers live until return.
        let r = unsafe {
            getsockopt(
                s.as_raw_fd(),
                IPPROTO_TCP,
                TCP_CONNECTION_INFO,
                &mut info,
                &mut len,
            )
        };
        assert_eq!(r, 0, "{}", std::io::Error::last_os_error());
        assert_eq!(len as usize, size_of::<Info>());
        retrans += info.retrans_packets;
        retrans_bytes += info.retrans_bytes;
        reordered += info.reordered_bytes;
        packets += info.tx_packets;
        mss = mss.min(info.maxseg);
        min_cwnd = min_cwnd.min(info.cwnd);
    }
    println!("TUN_CLIENT ip={version} mss={mss} min_cwnd={min_cwnd} packets={packets} retrans={retrans} retrans_bytes={retrans_bytes} reordered_bytes={reordered}");
}
