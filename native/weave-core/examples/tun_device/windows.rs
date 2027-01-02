//! Only the disposable test runner supplies the pinned Wintun 0.14.1 library.
use super::*;
use std::{ffi::c_void, os::windows::io::BorrowedHandle, ptr};

#[cfg(feature = "device-test")]
#[path = "windows/duplex.rs"]
mod duplex;
#[cfg(feature = "device-test")]
#[path = "windows/memory.rs"]
mod memory;
#[cfg(feature = "device-test")]
#[path = "../tun_bench/timing.rs"]
mod timing;
type Handle = *mut c_void;
#[link(name = "wintun", kind = "raw-dylib")]
unsafe extern "system" {
    fn WintunCreateAdapter(name: *const u16, kind: *const u16, guid: *const c_void) -> Handle;
    fn WintunStartSession(adapter: Handle, capacity: u32) -> Handle;
    fn WintunReceivePacket(session: Handle, size: *mut u32) -> *mut u8;
    fn WintunReleaseReceivePacket(session: Handle, packet: *mut u8);
    fn WintunAllocateSendPacket(session: Handle, size: u32) -> *mut u8;
    fn WintunSendPacket(session: Handle, packet: *mut u8);
    fn WintunGetReadWaitEvent(session: Handle) -> Handle;
    fn WintunEndSession(session: Handle);
    fn WintunCloseAdapter(adapter: Handle);
}
struct Adapter(Handle);
impl Drop for Adapter {
    fn drop(&mut self) {
        // SAFETY: the created session has already been released.
        unsafe { WintunCloseAdapter(self.0) }
    }
}
struct Ring(Handle);
impl Drop for Ring {
    fn drop(&mut self) {
        // SAFETY: no packet or event borrow survives the packet loop.
        unsafe { WintunEndSession(self.0) }
    }
}
enum Input<'a> {
    Native(&'a Ring),
    #[cfg(feature = "device-test")]
    Owned(&'a mut memory::Ring),
}

impl Input<'_> {
    fn receive(&mut self, consume: impl FnOnce(&[u8]) -> io::Result<()>) -> io::Result<bool> {
        let ring = match self {
            Self::Native(ring) => ring,
            #[cfg(feature = "device-test")]
            Self::Owned(ring) => return ring.receive(consume),
        };
        let mut n = 0;
        // SAFETY: borrow a packet until the callback completes, then release
        // it exactly once, including on an I/O error.
        let packet = unsafe { WintunReceivePacket(ring.0, &mut n) };
        if packet.is_null() {
            let e = io::Error::last_os_error();
            if e.raw_os_error() == Some(259) {
                return Ok(false);
            }
            return Err(e);
        }
        let result = consume(unsafe { std::slice::from_raw_parts(packet, n as usize) });
        unsafe { WintunReleaseReceivePacket(ring.0, packet) };
        result.map(|_| true)
    }
}

impl Ring {
    fn send(&self, packet: &[u8]) -> io::Result<()> {
        // SAFETY: one owner, exact-length copy before releasing to the driver.
        let buf = unsafe { WintunAllocateSendPacket(self.0, packet.len() as u32) };
        if buf.is_null() {
            return Err(io::Error::last_os_error());
        }
        unsafe {
            ptr::copy_nonoverlapping(packet.as_ptr(), buf, packet.len());
            WintunSendPacket(self.0, buf);
        }
        Ok(())
    }
}

fn send(
    submit: &mut impl FnMut(&[u8]) -> io::Result<()>,
    packet: &[u8],
    stalled: &mut usize,
) -> io::Result<()> {
    const ERROR_BUFFER_OVERFLOW: i32 = 111;
    let mut deadline = None;
    loop {
        let error = match submit(packet) {
            Ok(()) => {
                #[cfg(feature = "device-test")]
                trace("output", packet);
                return Ok(());
            }
            Err(e) => e,
        };
        if error.raw_os_error() != Some(ERROR_BUFFER_OVERFLOW) {
            return Err(error);
        }
        // Wintun has a read event but no send-space event. Give the driver
        // a bounded turn to consume a burst before reporting ring pressure.
        let now = std::time::Instant::now();
        let end = deadline.get_or_insert_with(|| {
            *stalled += 1;
            now + Duration::from_millis(10)
        });
        if now >= *end {
            return Err(error);
        }
        std::thread::yield_now();
    }
}
fn checked(handle: Handle) -> io::Result<Handle> {
    if handle.is_null() {
        Err(io::Error::last_os_error())
    } else {
        Ok(handle)
    }
}

#[cfg(feature = "device-test")]
fn trace(stage: &str, packet: &[u8]) {
    let size = match packet.len() {
        1228 | 1248 => 1200,
        92 | 112 => 64,
        _ => return,
    };
    let data = &packet[packet.len() - size..];
    if &data[4..8] == b"LAB6" && stage == "output" {
        // Independently check the final synthetic UDP checksum at the driver boundary.
        let header = packet.len() - size - 8;
        let addresses = if header == 20 { 12 } else { 8 };
        let mut total = 17 + size as u32 + 8;
        for pair in packet[addresses..].chunks_exact(2) {
            total += u32::from(u16::from_be_bytes([pair[0], pair[1]]));
        }
        assert_eq!(total % 65535, 0);
    }
    timing::elapsed(stage, data);
}

// Count ambient link services without retaining host addresses or payloads.
#[cfg(feature = "device-test")]
fn category(frame: &[u8]) -> (u8, u8, u16, &'static str) {
    let (v, protocol, offset, destination) = match frame {
        [first, ..] if first >> 4 == 4 && frame.len() >= 20 => {
            let dest = if frame[18..20] == [255, 255] {
                "broadcast"
            } else if (224..240).contains(&frame[16]) {
                "multicast"
            } else {
                "other"
            };
            (4, frame[9], usize::from(first & 15) * 4, dest)
        }
        [first, ..] if first >> 4 == 6 && frame.len() >= 40 => (
            6,
            frame[6],
            40,
            if frame[24] == 255 {
                "multicast"
            } else {
                "other"
            },
        ),
        _ => return (0, 0, 0, "short"),
    };
    let service = match protocol {
        6 | 17 if frame.len() >= offset + 4 => {
            let port = u16::from_be_bytes([frame[offset + 2], frame[offset + 3]]);
            match port {
                53 | 67 | 68 | 137 | 138 | 546 | 547 | 1900 | 3702 | 5353 | 5355 => port,
                _ => 0,
            }
        }
        1 | 58 if frame.len() > offset => frame[offset].into(),
        _ => 0,
    };
    (v, protocol, service, destination)
}

pub(super) fn run(tun: &mut Tun, stop: &AtomicBool) -> io::Result<()> {
    let name: Vec<u16> = "WeaveBench\0".encode_utf16().collect();
    #[cfg(feature = "device-test")]
    if std::env::var("WEAVE_WINTUN_QUEUE").as_deref() == Ok("1") {
        return duplex::run(tun, stop, &name);
    }
    // SAFETY: the two nul-terminated name pointers are valid during creation.
    let adapter = Adapter(checked(unsafe {
        WintunCreateAdapter(name.as_ptr(), name.as_ptr(), ptr::null())
    })?);
    // SAFETY: ring borrows a live adapter. The event belongs to the ring.
    let ring = Ring(checked(unsafe {
        WintunStartSession(adapter.0, 2 * 1024 * 1024)
    })?);
    let handle = checked(unsafe { WintunGetReadWaitEvent(ring.0) })?;
    // SAFETY: Wintun owns the event for the lifetime of this ring.
    let event = unsafe { BorrowedHandle::borrow_raw(handle) };
    drive(tun, stop, event, Input::Native(&ring), |packet| {
        ring.send(packet)
    })
}

fn drive(
    tun: &mut Tun,
    stop: &AtomicBool,
    event: BorrowedHandle<'_>,
    mut input: Input<'_>,
    mut submit: impl FnMut(&[u8]) -> io::Result<()>,
) -> io::Result<()> {
    let mut stalled = 0;
    #[cfg(feature = "device-test")]
    let mut other = std::collections::BTreeMap::new();
    println!("DEVICE_READY");
    let result = (|| -> io::Result<()> {
        while !stop.load(Ordering::Relaxed) {
            let mut drained = false;
            for _ in 0..128 {
                let received = input.receive(|frame| {
                    #[cfg(feature = "device-test")]
                    let before = tun.stats();
                    #[cfg(feature = "device-test")]
                    trace("input", frame);
                    let mut sent = Ok(());
                    let result = tun.input(frame, |packet| {
                        if sent.is_ok() {
                            sent = send(&mut submit, packet, &mut stalled);
                        }
                    });
                    #[cfg(feature = "device-test")]
                    {
                        let after = tun.stats();
                        if before.invalid != after.invalid || before.rejected != after.rejected {
                            *other
                                .entry((category(frame), after.invalid > before.invalid))
                                .or_insert(0u64) += 1;
                        }
                    }
                    result?;
                    sent
                })?;
                if !received {
                    drained = true;
                    break;
                }
            }
            let mut sent = Ok(());
            tun.poll_event(
                event,
                if drained {
                    Duration::from_millis(250)
                } else {
                    Duration::ZERO
                },
                |packet| {
                    if sent.is_ok() {
                        sent = send(&mut submit, packet, &mut stalled);
                    }
                },
            )?;
            sent?;
        }
        Ok(())
    })();
    #[cfg(feature = "device-test")]
    timing::progress();
    #[cfg(feature = "device-test")]
    println!("LIVE_OTHER version/proto/service/destination/invalid {other:?}");
    println!("DEVICE_RING backpressure={stalled} result={result:?}");
    result
}
