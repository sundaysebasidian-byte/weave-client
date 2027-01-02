//! Private test fixtures, with process-local uniqueness independent of clock
//! resolution. No product paths, locking policy or data formats are changed.
use std::{
    fs, io, os::unix::fs::DirBuilderExt, path::PathBuf,
    sync::atomic::{AtomicU64, Ordering},
    time::{SystemTime, UNIX_EPOCH},
};
static FIXTURE_SEQ: AtomicU64 = AtomicU64::new(0);
pub fn unique_dir(prefix: &str) -> PathBuf {
    unique_dir_at(prefix, SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos())
}
pub fn unique_dir_at(prefix: &str, clock: u128) -> PathBuf {
    // PID and time alone can coincide in concurrently scheduled tests on
    // hosted systems. The sequence disambiguates all threads in this
    // executable. A preexisting path is never removed or adopted.
    for _ in 0..128 {
        let seq = FIXTURE_SEQ.fetch_add(1, Ordering::Relaxed);
        let path = std::env::temp_dir().join(format!(
            "{prefix}-{}-{clock}-{seq}", std::process::id()
        ));
        match fs::DirBuilder::new().mode(0o700).create(&path) {
            Ok(()) => return path,
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(e) => panic!("cannot create private fixture: {e}"),
        }
    }
    panic!("cannot allocate a unique private test fixture");
}
