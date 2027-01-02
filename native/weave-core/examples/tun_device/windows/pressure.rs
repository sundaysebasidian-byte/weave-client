//! A full Wintun ring has no writable event. Only retry packets that
//! have not been published. Keep the same two MiB allocation under load.
use std::io;
use std::time::{Duration, Instant};

const FULL: i32 = 111; // ERROR_BUFFER_OVERFLOW
const LIMIT: Duration = Duration::from_millis(250);

#[derive(Default)]
pub(super) struct Pressure {
    pub stalls: usize,
    pub longest: Duration,
    pub total: Duration,
}

impl Pressure {
    pub fn send(&mut self, mut submit: impl FnMut() -> io::Result<()>) -> io::Result<()> {
        match submit() {
            Err(e) if e.raw_os_error() == Some(FULL) => (),
            result => return result,
        }
        self.stalls += 1;
        let start = Instant::now();
        let result = loop {
            if start.elapsed() < Duration::from_micros(100) {
                std::thread::yield_now();
            } else {
                std::thread::sleep(Duration::from_millis(1));
            }
            match submit() {
                Err(e) if e.raw_os_error() == Some(FULL) && start.elapsed() < LIMIT => (),
                result => break result,
            }
        };
        let waited = start.elapsed();
        self.total += waited;
        self.longest = self.longest.max(waited);
        result
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn delayed_consumer_accepts_exactly_one_packet() {
        let mut pressure = Pressure::default();
        let mut calls = 0;
        pressure
            .send(|| {
                calls += 1;
                if calls == 2 {
                    std::thread::sleep(Duration::from_millis(15));
                }
                if calls <= 2 {
                    return Err(io::Error::from_raw_os_error(FULL));
                }
                Ok(())
            })
            .unwrap();
        assert_eq!((calls, pressure.stalls), (3, 1));
        assert!(pressure.longest >= Duration::from_millis(15));
    }

    #[test]
    fn terminal_driver_errors_and_exhausted_ring_are_reported() {
        let mut pressure = Pressure::default();
        let mut calls = 0;
        let error = pressure
            .send(|| {
                calls += 1;
                Err(io::ErrorKind::BrokenPipe.into())
            })
            .unwrap_err();
        assert_eq!(
            (calls, error.kind(), pressure.stalls),
            (1, io::ErrorKind::BrokenPipe, 0)
        );
        let error = pressure
            .send(|| Err(io::Error::from_raw_os_error(FULL)))
            .unwrap_err();
        assert_eq!((error.raw_os_error(), pressure.stalls), (Some(FULL), 1));
        assert!(pressure.total >= LIMIT);
    }
}
