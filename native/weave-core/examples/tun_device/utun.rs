//! macOS experiment only. The multi-message operations are in XNU's
//! socket_private.h. The portable Tun API does not depend on these symbols.
use std::ffi::c_void;
use std::io::{self, ErrorKind};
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
            used: 0,
            capacity,
            calls: 0,
            frames: 0,
        }
    }

    fn transfer(&mut self, device: BorrowedFd<'_>, receive: bool) -> io::Result<()> {
        let count = if receive { self.capacity } else { self.used };
        if count == 0 {
            return Ok(());
        }
        let mut iov = [Io {
            data: null_mut(),
            len: 0,
        }; MAX];
        let mut headers = [Message {
            name: null_mut(),
            name_len: 0,
            iov: null_mut(),
            count: 1,
            control: null_mut(),
            control_len: 0,
            flags: 0,
            len: 0,
        }; MAX];
        for (i, data) in self
            .bytes
            .chunks_exact_mut(self.stride)
            .take(count)
            .enumerate()
        {
            iov[i] = Io {
                data: data.as_mut_ptr(),
                len: if receive { self.stride } else { self.sizes[i] },
            };
            headers[i].iov = &raw mut iov[i];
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

    fn queue(&mut self, fd: BorrowedFd<'_>, packet: &[u8]) -> io::Result<()> {
        if self.used == self.capacity {
            self.transfer(fd, false)?;
        }
        let start = self.used * self.stride;
        let slot = &mut self.bytes[start..start + self.stride];
        let size = 4 + packet.len();
        let family = if packet[0] >> 4 == 4 { 2u32 } else { 30 };
        slot[..4].copy_from_slice(&family.to_be_bytes());
        slot[4..size].copy_from_slice(packet);
        self.sizes[self.used] = size;
        self.used += 1;
        Ok(())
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
    let mut input = Batch::new(mtu, count);
    let mut output = Batch::new(mtu, count);
    println!("DEVICE_READY");
    while !stop.load(Ordering::Relaxed) {
        input.transfer(fd, true)?;
        let mut result = Ok(());
        let mut send = |packet: &[u8]| {
            if result.is_ok() {
                result = output.queue(fd, packet);
            }
        };
        for i in 0..input.used {
            let start = i * input.stride;
            tun.input(&input.bytes[start + 4..start + input.sizes[i]], &mut send)?;
        }
        // Never hold a partial batch across a blocking poll.
        let wait = if input.used == 0 {
            Duration::from_secs(1)
        } else {
            Duration::ZERO
        };
        tun.poll_fd(fd, wait, &mut send)?;
        result?;
        output.transfer(fd, false)?;
    }
    println!(
        "DEVICE_BATCH count={count} input={} read_calls={} output={} write_calls={}",
        input.frames, input.calls, output.frames, output.calls
    );
    Ok(())
}
