use std::io;
use std::sync::{
    atomic::{AtomicU8, Ordering},
    Arc,
};
use std::time::Duration;
use weave_core::Tun;

// Input, worker completion, TCP timers and the control pipe all wake the owner.
const IDLE_WAIT: Duration = Duration::from_secs(60);

struct Control(AtomicU8);

const RUN: u8 = 0;
const SAMPLE: u8 = 1;
const STOP: u8 = 2;

impl Control {
    fn running(&self, tun: &Tun) -> bool {
        if self.0.load(Ordering::Acquire) == RUN {
            return true;
        }
        if self
            .0
            .compare_exchange(SAMPLE, RUN, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return false;
        }
        let s = tun.stats();
        println!(
            "DEVICE_CAPACITY tcp={} udp={} bytes={} retransmits={}",
            s.active_tcp,
            s.active_udp,
            tun.tcp_buffer_bytes(),
            s.tcp_retransmits
        );
        true
    }
}

#[cfg(target_os = "macos")]
#[path = "utun.rs"]
mod utun;

#[cfg(windows)]
#[path = "windows.rs"]
mod windows;

#[cfg(unix)]
fn run(
    tun: &mut Tun,
    descriptor: &str,
    control: &Control,
    batch: Option<(usize, usize)>,
) -> io::Result<()> {
    use std::io::{Read, Write};
    use std::os::fd::{AsFd, FromRawFd};
    let fd: i32 = descriptor.parse().unwrap();
    assert!(fd >= 3);
    // SAFETY: the parent passes a dedicated nonblocking TUN fd to this process.
    let device = unsafe { std::fs::File::from_raw_fd(fd) };
    #[cfg(target_os = "macos")]
    let offset = {
        if let Ok(request) = std::env::var("WEAVE_UTUN_QUEUE") {
            let (rx_kib, frames) = request.split_once(',').unwrap();
            tun.prepare_utun_queue(
                device.as_fd(),
                rx_kib.parse().unwrap(),
                frames.parse().unwrap(),
            )?;
        } else {
            tun.prepare_utun(device.as_fd())?;
        }
        if let Some((mtu, count)) = batch {
            return utun::run(tun, &device, control, mtu, count);
        }
        4
    };
    #[cfg(not(target_os = "macos"))]
    let offset = {
        let _ = batch;
        0
    };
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
    while control.running(tun) {
        let mut drained = false;
        // Let upstream reads drain between bursts of interleaved uploads.
        let budget = if tun.stats().active_tcp > 128 {
            64
        } else {
            128
        };
        for _ in 0..budget {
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
        let timeout = if drained { IDLE_WAIT } else { Duration::ZERO };
        tun.poll_fd(device.as_fd(), timeout, &mut send)?;
    }
    Ok(())
}

pub fn drive(tun: &mut Tun, descriptor: &str, batch: Option<(usize, usize)>) -> io::Result<()> {
    let control = Arc::new(Control(AtomicU8::new(RUN)));
    let wake = tun.waker();
    let commands = control.clone();
    std::thread::spawn(move || loop {
        let mut line = String::new();
        io::stdin().read_line(&mut line).unwrap();
        let command = if line.trim() == "sample" {
            SAMPLE
        } else {
            STOP
        };
        commands.0.store(command, Ordering::Release);
        wake.wake().unwrap();
        if command == STOP {
            return;
        }
    });
    #[cfg(unix)]
    run(tun, descriptor, &control, batch)?;
    #[cfg(windows)]
    {
        let _ = (descriptor, batch);
        windows::run(tun, &control)?;
    }
    Ok(())
}
