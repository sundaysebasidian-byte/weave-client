use std::io;
#[cfg(unix)]
use std::io::Read;

#[cfg(unix)]
pub(crate) fn bytes<const N: usize>() -> io::Result<[u8; N]> {
    let mut bytes = [0; N];
    std::fs::File::open("/dev/urandom")?.read_exact(&mut bytes)?;
    Ok(bytes)
}

#[cfg(windows)]
#[allow(unsafe_code)]
pub(crate) fn bytes<const N: usize>() -> io::Result<[u8; N]> {
    #[link(name = "bcrypt")]
    unsafe extern "system" {
        fn BCryptGenRandom(handle: *mut (), buf: *mut u8, len: u32, flags: u32) -> i32;
    }
    let mut bytes = [0; N];
    // SAFETY: N writable bytes, synchronous call, system-preferred provider.
    let status = unsafe { BCryptGenRandom(std::ptr::null_mut(), bytes.as_mut_ptr(), N as u32, 2) };
    if status != 0 {
        return Err(io::Error::other("system random source failed"));
    }
    Ok(bytes)
}
