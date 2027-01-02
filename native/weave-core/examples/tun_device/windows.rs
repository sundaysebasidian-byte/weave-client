//! Only the disposable test runner supplies the pinned Wintun 0.14.1 library.
use super::*;
use std::{ffi::c_void, ptr, sync::mpsc};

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
#[link(name = "kernel32")]
unsafe extern "system" {
    fn WaitForSingleObject(handle: Handle, millis: u32) -> u32;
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
        // SAFETY: no packet or waiting thread survives the scoped loop.
        unsafe { WintunEndSession(self.0) }
    }
}
impl Ring {
    fn send(&self, packet: &[u8], stalled: &mut usize) -> io::Result<()> {
        const ERROR_BUFFER_OVERFLOW: i32 = 111;
        let mut deadline = None;
        loop {
            // SAFETY: one owner, exact-length copy before releasing to the driver.
            let buf = unsafe { WintunAllocateSendPacket(self.0, packet.len() as u32) };
            if !buf.is_null() {
                unsafe {
                    ptr::copy_nonoverlapping(packet.as_ptr(), buf, packet.len());
                    WintunSendPacket(self.0, buf);
                }
                return Ok(());
            }
            let error = io::Error::last_os_error();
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
}
fn checked(handle: Handle) -> io::Result<Handle> {
    if handle.is_null() {
        Err(io::Error::last_os_error())
    } else {
        Ok(handle)
    }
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
    // SAFETY: the two nul-terminated name pointers are valid during creation.
    let adapter = Adapter(checked(unsafe {
        WintunCreateAdapter(name.as_ptr(), name.as_ptr(), ptr::null())
    })?);
    // SAFETY: ring borrows a live adapter. The event belongs to the ring.
    let ring = Ring(checked(unsafe {
        WintunStartSession(adapter.0, 2 * 1024 * 1024)
    })?);
    let event = checked(unsafe { WintunGetReadWaitEvent(ring.0) })? as usize;
    let mut stalled = 0;
    let wake = tun.waker();
    let (tx, rx) = mpsc::sync_channel(1);
    std::thread::scope(|scope| {
        let finished = Arc::new(AtomicBool::new(false));
        let done = finished.clone();
        let waiter = scope.spawn(move || -> io::Result<()> {
            while !done.load(Ordering::Relaxed) {
                // SAFETY: the ring outlives this thread, which never closes the event.
                match unsafe { WaitForSingleObject(event as Handle, 100) } {
                    0 => {
                        wake.wake()?;
                        if rx.recv().is_err() {
                            break;
                        }
                    }
                    258 => (),
                    _ => return Err(io::Error::last_os_error()),
                }
            }
            Ok(())
        });
        #[cfg(feature = "device-test")]
        let mut other = std::collections::BTreeMap::new();
        println!("DEVICE_READY");
        let result = (|| -> io::Result<()> {
            while !stop.load(Ordering::Relaxed) && !waiter.is_finished() {
                let mut drained = false;
                for _ in 0..128 {
                    let mut n = 0;
                    // SAFETY: borrowed packet remains live through input, then
                    // is returned exactly once, including on an I/O error.
                    let packet = unsafe { WintunReceivePacket(ring.0, &mut n) };
                    if packet.is_null() {
                        let e = io::Error::last_os_error();
                        if e.raw_os_error() != Some(259) {
                            return Err(e);
                        }
                        let _ = tx.try_send(());
                        drained = true;
                        break;
                    }
                    let frame = unsafe { std::slice::from_raw_parts(packet, n as usize) };
                    #[cfg(feature = "device-test")]
                    let before = tun.stats();
                    let mut sent = Ok(());
                    let result = tun.input(frame, |packet| {
                        if sent.is_ok() {
                            sent = ring.send(packet, &mut stalled);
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
                    unsafe { WintunReleaseReceivePacket(ring.0, packet) };
                    result?;
                    sent?;
                }
                let mut sent = Ok(());
                tun.poll(
                    if drained {
                        Duration::from_millis(250)
                    } else {
                        Duration::ZERO
                    },
                    |packet| {
                        if sent.is_ok() {
                            sent = ring.send(packet, &mut stalled);
                        }
                    },
                )?;
                sent?;
            }
            Ok(())
        })();
        #[cfg(feature = "device-test")]
        println!("LIVE_OTHER version/proto/service/destination/invalid {other:?}");
        println!("DEVICE_RING backpressure={stalled} result={result:?}");
        finished.store(true, Ordering::Relaxed);
        drop(tx);
        waiter.join().unwrap()?;
        result
    })
}
