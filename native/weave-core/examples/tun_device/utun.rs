//! macOS experiment only. The multi-message operations are in XNU's
//! socket_private.h. The portable Tun API does not depend on these symbols.
use std::ffi::c_void;
use std::io::{self, ErrorKind, Read, Write};
use std::os::fd::{AsFd, AsRawFd, BorrowedFd};
use std::ptr::null_mut;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use weave_core::Tun;

const MAX: usize = 64;
const MSG_DONTWAIT: i32 = 0x80;
const MSG_TRUNC: i32 = 0x10;

#[repr(C)]
#[derive(Clone, Copy)]
struct Io {
    data: *mut u8,
    len: usize,
}
#[repr(C)]
#[derive(Clone, Copy)]
struct Message {
    name: *mut c_void,
    name_len: u32,
    iov: *mut Io,
    count: i32,
    control: *mut c_void,
    control_len: u32,
    flags: i32,
    len: usize,
}

unsafe extern "C" {
    fn recvmsg_x(fd: i32, messages: *mut Message, count: u32, flags: i32) -> isize;
    fn sendmsg_x(fd: i32, messages: *const Message, count: u32, flags: i32) -> isize;
}

struct Batch {
    bytes: Vec<u8>,
    stride: usize,
    sizes: [usize; MAX],
    iov: [Io; MAX],
    headers: [Message; MAX],
    used: usize,
    capacity: usize,
    calls: usize,
    frames: usize,
}

impl Batch {
    fn new(mtu: usize, capacity: usize) -> Self {
        assert!((1..=MAX).contains(&capacity));
        Self {
            bytes: vec![0; (mtu + 4) * capacity],
            stride: mtu + 4,
            sizes: [0; MAX],
            iov: [Io {
                data: null_mut(),
                len: 0,
            }; MAX],
            headers: [Message {
                name: null_mut(),
                name_len: 0,
                iov: null_mut(),
                count: 1,
                control: null_mut(),
                control_len: 0,
                flags: 0,
                len: 0,
            }; MAX],
            used: 0,
            capacity,
            calls: 0,
            frames: 0,
        }
    }

    fn receive(&mut self, mut device: &std::fs::File, shallow: usize) -> io::Result<()> {
        if shallow == 1 && self.used == 0 {
            match device.read(&mut self.bytes[..self.stride]) {
                Ok(n) if n > 4 => {
                    self.used = 1;
                    self.sizes[0] = n;
                    self.frames += 1;
                    self.calls += 1;
                }
                Ok(_) => return Err(ErrorKind::InvalidData.into()),
                Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                Err(e) => return Err(e),
            }
            return Ok(());
        }
        let count = if self.used <= 1 && shallow > 1 {
            shallow.min(self.capacity)
        } else {
            self.capacity
        };
        self.transfer(device.as_fd(), true, count)
    }

    fn flush(&mut self, mut device: &std::fs::File, direct: bool) -> io::Result<()> {
        if direct && self.used == 1 {
            let n = self.sizes[0];
            if device.write(&self.bytes[..n])? != n {
                return Err(ErrorKind::WriteZero.into());
            }
            self.frames += 1;
            self.calls += 1;
            self.used = 0;
            return Ok(());
        }
        self.transfer(device.as_fd(), false, self.used)
    }

    fn transfer(&mut self, device: BorrowedFd<'_>, receive: bool, count: usize) -> io::Result<()> {
        if count == 0 {
            return Ok(());
        }
        // The batch can move between calls. Rebind each active slot before
        // borrowing the arrays for XNU. Only flags and length are outputs.
        let headers = &mut self.headers[..count];
        for (i, ((header, io), data)) in headers
            .iter_mut()
            .zip(self.iov.iter_mut())
            .zip(self.bytes.chunks_exact_mut(self.stride))
            .enumerate()
        {
            io.data = data.as_mut_ptr();
            io.len = if receive { self.stride } else { self.sizes[i] };
            header.iov = io;
            header.flags = 0;
            header.len = 0;
        }
        let fd = device.as_raw_fd();
        if receive {
            // SAFETY: every header points to a distinct initialized iovec
            // backed by a distinct full-size slice. No pointer escapes.
            let n = unsafe { recvmsg_x(fd, headers.as_mut_ptr(), count as u32, MSG_DONTWAIT) };
            if n < 0 {
                let e = io::Error::last_os_error();
                return if e.kind() == ErrorKind::WouldBlock {
                    self.used = 0;
                    Ok(())
                } else {
                    Err(e)
                };
            }
            if n == 0 {
                return Err(ErrorKind::UnexpectedEof.into());
            }
            self.used = n as usize;
            for (i, h) in headers[..self.used].iter().enumerate() {
                if h.flags & MSG_TRUNC != 0 || h.len <= 4 || h.len > self.stride {
                    return Err(ErrorKind::InvalidData.into());
                }
                self.sizes[i] = h.len;
            }
            self.calls += 1;
            self.frames += self.used;
        } else {
            let mut cursor = 0;
            while cursor < count {
                let rest = &headers[cursor..count];
                // SAFETY: each header borrows an initialized prefix of the
                // corresponding slot for this synchronous call only.
                let n = unsafe { sendmsg_x(fd, rest.as_ptr(), rest.len() as u32, MSG_DONTWAIT) };
                if n < 0 {
                    return Err(io::Error::last_os_error());
                }
                if n == 0 {
                    return Err(ErrorKind::WriteZero.into());
                }
                cursor += n as usize;
                self.calls += 1;
            }
            self.frames += count;
            self.used = 0;
        }
        Ok(())
    }

    fn queue(&mut self, mut device: &std::fs::File, packet: &[u8]) -> io::Result<()> {
        let size = 4 + packet.len();
        let family = if packet[0] >> 4 == 4 { 2u32 } else { 30 };
        if self.used == self.capacity || size > self.stride {
            self.transfer(device.as_fd(), false, self.used)?;
        }
        if size > self.stride {
            // Avoid provisioning 64 maximum-length UDP slots for rare large packets.
            let n = device.write_vectored(&[
                io::IoSlice::new(&family.to_be_bytes()),
                io::IoSlice::new(packet),
            ])?;
            if n != size {
                return Err(ErrorKind::WriteZero.into());
            }
            self.frames += 1;
            self.calls += 1;
            return Ok(());
        }
        let start = self.used * self.stride;
        let slot = &mut self.bytes[start..start + self.stride];
        slot[..4].copy_from_slice(&family.to_be_bytes());
        slot[4..size].copy_from_slice(packet);
        self.sizes[self.used] = size;
        self.used += 1;
        Ok(())
    }
}

#[cfg(feature = "device-test")]
fn fragment(frame: &[u8], counts: &mut [u64; 2]) {
    match frame {
        [first, ..]
            if first >> 4 == 4 && frame.len() >= 20 && (frame[6] & 0x3f != 0 || frame[7] != 0) =>
        {
            counts[0] += 1
        }
        [first, ..] if first >> 4 == 6 && frame.get(6) == Some(&44) => counts[1] += 1,
        _ => (),
    }
}

pub fn run(
    tun: &mut Tun,
    device: &std::fs::File,
    stop: &AtomicBool,
    mtu: usize,
    count: usize,
) -> io::Result<()> {
    let fd = device.as_fd();
    let shallow: usize = std::env::var("WEAVE_UTUN_SHALLOW")
        .map(|v| v.parse().unwrap())
        .unwrap_or(32);
    let mut input = Batch::new(mtu, count);
    let mut output = Batch::new(mtu, count);
    #[cfg(feature = "device-test")]
    let (mut incoming, mut outgoing) = ([0; 2], [0; 2]);
    println!("DEVICE_READY");
    while !stop.load(Ordering::Relaxed) {
        input.receive(device, shallow)?;
        let mut result = Ok(());
        let mut send = |packet: &[u8]| {
            #[cfg(feature = "device-test")]
            fragment(packet, &mut outgoing);
            if result.is_ok() {
                result = output.queue(device, packet);
            }
        };
        for i in 0..input.used {
            let start = i * input.stride;
            let frame = &input.bytes[start + 4..start + input.sizes[i]];
            #[cfg(feature = "device-test")]
            fragment(frame, &mut incoming);
            tun.input(frame, &mut send)?;
        }
        // Never hold a partial batch across a blocking poll.
        let wait = if input.used == 0 {
            Duration::from_secs(1)
        } else {
            Duration::ZERO
        };
        tun.poll_fd(fd, wait, &mut send)?;
        result?;
        output.flush(device, shallow != 0)?;
    }
    #[cfg(feature = "device-test")]
    println!("DEVICE_FRAGMENTS ipv4_ipv6 from_os={incoming:?} to_os={outgoing:?}");
    println!(
        "DEVICE_BATCH count={count} shallow={shallow} input={} read_calls={} output={} write_calls={}",
        input.frames, input.calls, output.frames, output.calls
    );
    Ok(())
}
