//! Single-owner half of a Wintun packet ring. The other end lives in the
//! signed driver. Layout and wrap rules follow Wintun 0.14.1 api/session.c.
use std::cell::UnsafeCell;
use std::io;
use std::sync::atomic::{AtomicU32, Ordering};

const MAX: usize = 65535;
pub const NORMAL: usize = 2 * 1024 * 1024 + MAX + 1;
pub const UPLOAD: usize = 4 * 1024 * 1024 + MAX + 1;
pub const DOWNLOAD: usize = 16 * 1024 * 1024 + MAX + 1;
const ALIGN: usize = 4;

// The extra tail holds a complete packet that starts at the last aligned slot.
#[repr(C)]
struct Region<const N: usize> {
    head: AtomicU32,
    tail: AtomicU32,
    alertable: AtomicU32,
    bytes: UnsafeCell<[u8; N]>,
}

pub struct Ring<const N: usize = NORMAL> {
    region: Box<Region<N>>,
    pub peak: usize,
}

impl<const N: usize> Ring<N> {
    const CAPACITY: usize = N - MAX - 1;
    const MASK: usize = Self::CAPACITY - 1;
    pub const SIZE: u32 = size_of::<Region<N>>() as u32;

    pub fn new() -> Self {
        const {
            assert!(Self::CAPACITY.is_power_of_two() && Self::CAPACITY > MAX);
        }
        let mut region = Box::<Region<N>>::new_uninit();
        // SAFETY: zero is valid for the atomic counters and data. Initialize
        // directly on the heap, before passing the region to the driver.
        unsafe {
            region.as_mut_ptr().write_bytes(0, 1);
            Self {
                region: region.assume_init(),
                peak: 0,
            }
        }
    }

    pub fn address(&self) -> *mut std::ffi::c_void {
        std::ptr::from_ref(&*self.region).cast_mut().cast()
    }

    fn positions(&self) -> io::Result<(usize, usize)> {
        let head = self.region.head.load(Ordering::Acquire) as usize;
        let tail = self.region.tail.load(Ordering::Acquire) as usize;
        if head >= Self::CAPACITY || tail >= Self::CAPACITY {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        if (head | tail) % ALIGN != 0 {
            return Err(io::ErrorKind::InvalidData.into());
        }
        Ok((head, tail))
    }

    pub fn receive(&mut self, consume: impl FnOnce(&[u8]) -> io::Result<()>) -> io::Result<bool> {
        let (head, tail) = self.positions()?;
        let used = tail.wrapping_sub(head) & Self::MASK;
        self.peak = self.peak.max(used);
        if used == 0 {
            return Ok(false);
        }
        // SAFETY: head and tail are distinct, aligned, in range, and published.
        // The producer cannot use this slot until head advances below.
        let slot = unsafe { self.region.bytes.get().cast::<u8>().add(head) };
        let len = unsafe { slot.cast::<u32>().read() } as usize;
        if len > MAX || len + ALIGN > used {
            return Err(io::ErrorKind::InvalidData.into());
        }
        // SAFETY: the length is checked against the available bytes, including
        // the contiguous tail. The borrow ends before the release store.
        let result = consume(unsafe { std::slice::from_raw_parts(slot.add(ALIGN), len) });
        let next = (head + ALIGN + len.next_multiple_of(ALIGN)) & Self::MASK;
        self.region.head.store(next as u32, Ordering::Release);
        result.map(|_| true)
    }

    pub fn send(&mut self, data: &[u8]) -> io::Result<()> {
        if data.is_empty() || data.len() > MAX {
            return Err(io::ErrorKind::InvalidInput.into());
        }
        let (head, tail) = self.positions()?;
        let space = head.wrapping_sub(tail + ALIGN) & Self::MASK;
        let size = ALIGN + data.len().next_multiple_of(ALIGN);
        if size > space {
            return Err(io::Error::from_raw_os_error(111)); // ERROR_BUFFER_OVERFLOW
        }
        self.peak = self.peak.max(Self::CAPACITY - ALIGN - space + size);
        // SAFETY: single producer, consumer has released this much space,
        // and the extra tail handles the full packet even at CAPACITY - 4.
        unsafe {
            let slot = self.region.bytes.get().cast::<u8>().add(tail);
            slot.cast::<u32>().write(data.len() as u32);
            std::ptr::copy_nonoverlapping(data.as_ptr(), slot.add(ALIGN), data.len());
        }
        let next = (tail + size) & Self::MASK;
        self.region.tail.store(next as u32, Ordering::Release);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wrap_full_and_release() {
        exercise::<NORMAL>();
        exercise::<UPLOAD>();
        exercise::<DOWNLOAD>();
    }

    fn exercise<const N: usize>() {
        let mut r = Ring::<N>::new();
        let capacity = N - MAX - 1;
        assert_eq!(Ring::<N>::SIZE, (capacity + 12 + 65536) as u32);
        assert_eq!(r.address() as usize % ALIGN, 0);
        assert!(!r.receive(|_| panic!()).unwrap());
        for shift in [0, capacity - 4, capacity - 8, capacity - 65536] {
            r.region.head.store(shift as u32, Ordering::Relaxed);
            r.region.tail.store(shift as u32, Ordering::Relaxed);
            let mut sizes = Vec::new();
            for n in [1, 2, 3, 4, 5, 1500, MAX]
                .into_iter()
                .chain(std::iter::repeat(MAX))
            {
                let bytes = vec![sizes.len() as u8; n];
                if let Err(e) = r.send(&bytes) {
                    assert_eq!(e.raw_os_error(), Some(111));
                    break;
                }
                sizes.push(n);
                assert!(sizes.len() < capacity / 65536 + 7);
            }
            assert_eq!(sizes.len(), capacity / 65536 + 5);
            assert!(r.peak >= capacity - 65540 && r.peak < capacity);
            for (i, n) in sizes.into_iter().enumerate() {
                assert!(r
                    .receive(|packet| {
                        assert_eq!(packet.len(), n);
                        assert!(packet.iter().all(|&b| b == i as u8));
                        Ok(())
                    })
                    .unwrap());
            }
            assert!(!r.receive(|_| panic!()).unwrap());
        }
        r.send(b"next").unwrap();
        assert!(r
            .receive(|_| Err(io::ErrorKind::Interrupted.into()))
            .is_err());
        assert!(!r.receive(|_| panic!()).unwrap());
    }

    #[test]
    fn reject_invalid_bounds_and_driver_disconnect() {
        let mut r = Ring::<NORMAL>::new();
        assert!(r.send(&[]).is_err());
        assert!(r.send(&vec![0; MAX + 1]).is_err());
        r.send(b"payload").unwrap();
        for tail in [4, 7, u32::MAX] {
            r.region.tail.store(tail, Ordering::Release);
            assert!(r.receive(|_| panic!()).is_err());
        }
        r.region.head.store(u32::MAX, Ordering::Release);
        assert_eq!(r.send(&[1]).unwrap_err().kind(), io::ErrorKind::BrokenPipe);
    }
}
