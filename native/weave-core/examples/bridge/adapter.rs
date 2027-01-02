//! Exclusive owner ABI for packet providers. No packet or writer outlives a call.
use super::{compile, tls::Callbacks};
use std::ffi::c_void;
use std::time::Duration;
use weave_core::{Tun, TunAddresses, TunStats, TunWaker};

type Writer = unsafe extern "C" fn(*mut c_void, *const u8, usize) -> i32;

/// # Safety
/// Supply readable config bytes and an optional v2 table. Keep callbacks and
/// their host objects alive until weave_lab_tun_close has returned.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_open_v2(
    bytes: *const u8,
    len: usize,
    tls: *const Callbacks,
    mtu: usize,
    limit: usize,
) -> *mut Tun {
    let Some(policy) = (unsafe { compile(bytes, len, tls) }) else {
        return std::ptr::null_mut();
    };
    start(policy, mtu, limit)
}

/// # Safety
/// As for open_v2. The protection callback must outlive all workers. It
/// borrows an open socket only until return and must never close it.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_open_protected_v2(
    bytes: *const u8,
    len: usize,
    tls: *const Callbacks,
    mtu: usize,
    limit: usize,
    protect: Option<unsafe extern "C" fn(i32) -> i32>,
) -> *mut Tun {
    use std::os::fd::AsRawFd;
    let (Some(policy), Some(protect)) = (unsafe { compile(bytes, len, tls) }, protect) else {
        return std::ptr::null_mut();
    };
    start(
        policy.with_socket_protector(move |fd| {
            // SAFETY: the host keeps the callback alive and borrows the descriptor.
            if unsafe { protect(fd.as_raw_fd()) } == 0 {
                Ok(())
            } else {
                Err(std::io::ErrorKind::PermissionDenied.into())
            }
        }),
        mtu,
        limit,
    )
}

fn start(policy: weave_core::Policy, mtu: usize, limit: usize) -> *mut Tun {
    match Tun::new(policy, mtu, limit) {
        Ok(tun) => Box::into_raw(Box::new(tun)),
        Err(_) => std::ptr::null_mut(),
    }
}

/// # Safety
/// The owner supplies a live handle and readable network-order address bytes
/// for this call only. Changes after packet processing has begun are rejected.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_set_addresses_v1(
    handle: *mut Tun,
    addresses: *const TunAddresses,
    size: usize,
) -> i32 {
    if addresses.is_null() || size != std::mem::size_of::<TunAddresses>() {
        return -1;
    }
    let Some(tun) = (unsafe { handle.as_mut() }) else {
        return -1;
    };
    tun.set_addresses(unsafe { *addresses }).map_or(-1, |_| 0)
}

/// # Safety
/// As for open. Handle must be live and exclusively held throughout the call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_apply_v2(
    handle: *mut Tun,
    bytes: *const u8,
    len: usize,
    tls: *const Callbacks,
) -> i32 {
    let Some(tun) = (unsafe { handle.as_mut() }) else {
        return -1;
    };
    let Some(policy) = (unsafe { compile(bytes, len, tls) }) else {
        return -1;
    };
    tun.apply_policy(policy);
    0
}

/// # Safety
/// As for apply_v2 with the same provider, trust and network context.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_reload_rules_v1(
    handle: *mut Tun,
    bytes: *const u8,
    len: usize,
) -> i32 {
    let (Some(tun), Some(text)) = (unsafe { handle.as_mut() }, unsafe {
        super::configuration(bytes, len)
    }) else {
        return -1;
    };
    tun.reload_rules(text).map_or(-1, |_| 0)
}

/// # Safety
/// Exclusive packet owner. Both names must be readable for this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_select_v1(
    handle: *mut Tun,
    group: *const u8,
    group_len: usize,
    member: *const u8,
    member_len: usize,
) -> i32 {
    let (Some(tun), Some(group), Some(member)) = (
        unsafe { handle.as_mut() },
        unsafe { super::configuration(group, group_len) },
        unsafe { super::configuration(member, member_len) },
    ) else {
        return -1;
    };
    tun.select(group, member).map_or(-1, i32::from)
}

/// # Safety
/// The packet owner must hold the live handle exclusively for this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_trim_memory_v1(handle: *mut Tun) -> i32 {
    let Some(tun) = (unsafe { handle.as_mut() }) else {
        return -1;
    };
    tun.trim_memory();
    0
}

/// # Safety
/// A live exclusive handle, readable input or NULL for polling, and a non-reentrant
/// writer and context valid for this call. The writer must not retain the slice.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_step(
    handle: *mut Tun,
    bytes: *const u8,
    len: usize,
    ms: u32,
    write: Option<Writer>,
    context: *mut c_void,
) -> i32 {
    let (Some(tun), Some(write)) = (unsafe { handle.as_mut() }, write) else {
        return -1;
    };
    let mut rc = 0;
    let mut emit = |frame: &[u8]| {
        if rc == 0 && unsafe { write(context, frame.as_ptr(), frame.len()) } != 0 {
            rc = -3;
        }
    };
    let result = if bytes.is_null() && len == 0 {
        tun.poll(Duration::from_millis(ms.into()), &mut emit)
    } else if !bytes.is_null() && (1..=65535).contains(&len) && ms == 0 {
        tun.input(unsafe { std::slice::from_raw_parts(bytes, len) }, &mut emit)
    } else {
        return -1;
    };
    if result.is_err() {
        return -2;
    }
    rc
}

/// # Safety
/// Live exclusive handle and aligned writable destination, with no overlap.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_stats_v1(
    handle: *mut Tun,
    stats: *mut TunStats,
    size: usize,
) -> i32 {
    let Some(tun) = (unsafe { handle.as_ref() }) else {
        return -1;
    };
    if stats.is_null() || size != std::mem::size_of::<TunStats>() {
        return -1;
    }
    unsafe {
        stats.write(tun.stats());
    }
    0
}

/// # Safety
/// Exactly once for each non-null result of open, with no concurrent calls.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_close(handle: *mut Tun) {
    if !handle.is_null() {
        drop(unsafe { Box::from_raw(handle) });
    }
}

/// # Safety
/// Pass a live tunnel and its connected, exclusively owned utun control socket.
#[cfg(target_os = "macos")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_prepare_utun(handle: *mut Tun, fd: i32) -> i32 {
    let Some(tun) = (unsafe { handle.as_mut() }) else {
        return -1;
    };
    if fd < 0 {
        return -1;
    }
    let device = unsafe { std::os::fd::BorrowedFd::borrow_raw(fd) };
    match tun.prepare_utun(device) {
        Ok(()) => 0,
        Err(_) => -2,
    }
}

/// # Safety
/// The same ownership rules as step. The descriptor must stay open through return.
#[cfg(unix)]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_wait_fd(
    handle: *mut Tun,
    fd: i32,
    ms: u32,
    write: Option<Writer>,
    context: *mut c_void,
) -> i32 {
    use std::os::fd::BorrowedFd;
    let (Some(tun), Some(write)) = (unsafe { handle.as_mut() }, write) else {
        return -1;
    };
    if fd < 0 {
        return -1;
    }
    let device = unsafe { BorrowedFd::borrow_raw(fd) };
    let mut rc = 0;
    let result = tun.poll_fd(device, Duration::from_millis(ms.into()), |frame| {
        if rc == 0 && unsafe { write(context, frame.as_ptr(), frame.len()) } != 0 {
            rc = -3;
        }
    });
    if result.is_err() {
        return -2;
    }
    rc
}

/// # Safety
/// The same ownership rules as step. The Wintun read event must stay valid through return.
#[cfg(windows)]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_wait_event(
    handle: *mut Tun,
    event: *mut c_void,
    ms: u32,
    write: Option<Writer>,
    context: *mut c_void,
) -> i32 {
    use std::os::windows::io::BorrowedHandle;
    let (Some(tun), Some(write)) = (unsafe { handle.as_mut() }, write) else {
        return -1;
    };
    if event.is_null() || event as usize == usize::MAX {
        return -1;
    }
    let device = unsafe { BorrowedHandle::borrow_raw(event) };
    let mut rc = 0;
    let result = tun.poll_event(device, Duration::from_millis(ms.into()), |frame| {
        if rc == 0 && unsafe { write(context, frame.as_ptr(), frame.len()) } != 0 {
            rc = -3;
        }
    });
    if result.is_err() {
        return -2;
    }
    rc
}

/// # Safety
/// Obtain a waker before starting the event and packet threads.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_waker(handle: *mut Tun) -> *mut TunWaker {
    let Some(tun) = (unsafe { handle.as_ref() }) else {
        return std::ptr::null_mut();
    };
    Box::into_raw(Box::new(tun.waker()))
}

/// # Safety
/// Live waker, independently owned until all concurrent wake calls return.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_wake(handle: *const TunWaker) -> i32 {
    let Some(waker) = (unsafe { handle.as_ref() }) else {
        return -1;
    };
    if waker.wake().is_ok() {
        0
    } else {
        -2
    }
}

/// # Safety
/// Pass exactly one live waker with no outstanding calls.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_tun_waker_close(handle: *mut TunWaker) {
    if !handle.is_null() {
        drop(unsafe { Box::from_raw(handle) });
    }
}
