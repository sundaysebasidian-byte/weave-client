//! Benchmark-only adapter process. The parent configures the isolated interface.
#![cfg(not(test))]

use std::io;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};
use std::time::Duration;
use weave_core::{Policy, Tun};

#[cfg(target_os = "macos")]
#[path = "tun_device/utun.rs"]
mod utun;

#[cfg(windows)]
#[path = "tun_device/windows.rs"]
mod windows;

#[cfg(unix)]
fn run(tun: &mut Tun, descriptor: &str, stop: &AtomicBool) -> io::Result<()> {
    use std::io::{Read, Write};
    use std::os::fd::{AsFd, FromRawFd};
    let fd: i32 = descriptor.parse().unwrap();
    assert!(fd >= 3);
    // SAFETY: the parent passes a dedicated nonblocking TUN fd to this process.
    let device = unsafe { std::fs::File::from_raw_fd(fd) };
    #[cfg(target_os = "macos")]
    let offset = {
        tun.prepare_utun(device.as_fd())?;
        let mut args = std::env::args().skip(3);
        if let (Some(mtu), Some(batch)) = (args.next(), args.next()) {
            return utun::run(
                tun,
                &device,
                stop,
                mtu.parse().unwrap(),
                batch.parse().unwrap(),
            );
        }
        4
    };
    #[cfg(not(target_os = "macos"))]
    let offset = 0;
    let mut buffer = [0u8; 65540];
    let mut send = |packet: &[u8]| {
        #[cfg(target_os = "macos")]
        let n = {
            let family = if packet[0] >> 4 == 6 { 30u32 } else { 2u32 };
            (&device)
                .write_vectored(&[
                    io::IoSlice::new(&family.to_be_bytes()),
                    io::IoSlice::new(packet),
                ])
                .unwrap()
        };
        #[cfg(not(target_os = "macos"))]
        let n = (&device).write(packet).unwrap();
        assert_eq!(n, packet.len() + offset);
    };
    println!("DEVICE_READY");
    while !stop.load(Ordering::Relaxed) {
        let mut drained = false;
        for _ in 0..32 {
            match (&device).read(&mut buffer) {
                Ok(n) if n > offset => tun.input(&buffer[offset..n], &mut send)?,
                Ok(_) => return Err(io::ErrorKind::UnexpectedEof.into()),
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                    drained = true;
                    break;
                }
                Err(e) => return Err(e),
            }
        }
        let timeout = if drained {
            Duration::from_secs(1)
        } else {
            Duration::ZERO
        };
        tun.poll_fd(device.as_fd(), timeout, &mut send)?;
    }
    Ok(())
}

fn main() -> io::Result<()> {
    let args: Vec<_> = std::env::args().collect();
    let port: u16 = args[1].parse().unwrap();
    let cfg=format!("SOCKS5,lab,127.0.0.1:{port}\nIP-CIDR,192.0.2.7/32,lab,no-resolve\nIP-CIDR6,2001:db8:4::7/128,lab,no-resolve\nMATCH,REJECT");
    let mtu = args.get(3).map_or(1500, |v| v.parse().unwrap());
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), mtu, 128)?;
    let stop = Arc::new(AtomicBool::new(false));
    let wake = tun.waker();
    let done = stop.clone();
    std::thread::spawn(move || {
        let mut line = String::new();
        io::stdin().read_line(&mut line).unwrap();
        done.store(true, Ordering::Relaxed);
        wake.wake().unwrap();
    });
    #[cfg(unix)]
    run(&mut tun, &args[2], &stop)?;
    #[cfg(windows)]
    windows::run(&mut tun, &stop)?;
    let s = tun.stats();
    println!("DEVICE_STATS packets={} frames={} retransmits={} invalid={} failed={} overloaded={} udp_dropped={} payload_capacity={}",s.received,s.emitted,s.tcp_retransmits,s.invalid,s.failed,s.overloaded,s.udp_dropped,tun.tcp_buffer_bytes());
    assert_eq!((s.failed, s.overloaded, s.udp_dropped), (0, 0, 0));
    Ok(())
}
