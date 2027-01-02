//! A single lab instance per library. Hosts own the input only for this call.
#[path = "bridge/adapter.rs"]
mod adapter;
#[cfg(all(feature = "device-test", not(target_os = "android")))]
#[path = "tun_device/pump.rs"]
mod pump;
#[path = "bridge/tls.rs"]
mod tls;
use std::sync::{Arc, Mutex};
use weave_core::{Core, Policy};

static INSTANCE: Mutex<Option<Core>> = Mutex::new(None);

/// # Safety
/// The host must supply a readable immutable byte slice for the duration of the call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_apply(bytes: *const u8, length: usize) -> i32 {
    unsafe { weave_lab_apply_tls_v2(bytes, length, std::ptr::null()) }
}

/// # Safety
/// A non-null input must be readable and immutable for the given length.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_check_v1(bytes: *const u8, length: usize) -> i32 {
    unsafe { weave_lab_check_tls_v2(bytes, length, std::ptr::null()) }
}

/// # Safety
/// Non-null input and callback table must be valid during this call only.
/// No callback is invoked or retained, and no instance is started or changed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_check_tls_v2(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> i32 {
    match unsafe { compile_checked(bytes, length, callbacks) } {
        Ok(_) => 0,
        Err(code) => code,
    }
}

/// # Safety
/// The non-null input must be readable and immutable for its declared length.
/// The optional callback table must also be valid for this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_check_frame_v1(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> i32 {
    use weave_core::{HostFrameError, MaterializedError, MAX_HOST_FRAME};
    if length > MAX_HOST_FRAME {
        return -2;
    }
    if bytes.is_null() || length == 0 {
        return -1;
    }
    let frame = unsafe { std::slice::from_raw_parts(bytes, length) };
    let tls =
        unsafe { callbacks.as_ref() }.map(|value| Arc::new(*value) as Arc<dyn weave_core::DnsTls>);
    match weave_core::check_host_frame(frame, tls) {
        Ok(()) => 0,
        Err(HostFrameError::Malformed) => -1,
        Err(HostFrameError::Budget) => -2,
        Err(HostFrameError::Materialized(MaterializedError::Policy(line))) => i32::try_from(line.0)
            .ok()
            .filter(|line| *line > 0)
            .unwrap_or(-3),
        Err(HostFrameError::Materialized(_)) => -3,
    }
}

/// # Safety
/// The non-null input must be readable and immutable for its declared length.
/// WCP2 is compile-only and accepts no TLS callback table.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_check_frame_v2(bytes: *const u8, length: usize) -> i32 {
    use weave_core::{HostFrameError, MaterializedError, MAX_HOST_FRAME};
    if length > MAX_HOST_FRAME {
        return -2;
    }
    if bytes.is_null() || length == 0 {
        return -1;
    }
    let frame = unsafe { std::slice::from_raw_parts(bytes, length) };
    match weave_core::check_host_frame_v2(frame) {
        Ok(()) => 0,
        Err(HostFrameError::Malformed) => -1,
        Err(HostFrameError::Budget) => -2,
        Err(HostFrameError::Materialized(MaterializedError::Policy(line))) => i32::try_from(line.0)
            .ok()
            .filter(|line| *line > 0)
            .unwrap_or(-3),
        Err(HostFrameError::Materialized(_)) => -3,
    }
}

/// # Safety
/// The input buffer and optional callback table must be valid during the call.
/// Functions must remain loaded until stop and support simultaneous native workers.
/// Stream handles must support serialized calls from different threads.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_apply_tls_v2(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> i32 {
    let Some(policy) = (unsafe { compile(bytes, length, callbacks) }) else {
        return -1;
    };
    let mut slot = INSTANCE.lock().unwrap();
    if let Some(core) = slot.as_ref() {
        core.apply_policy(policy);
        return core.addr().port().into();
    }
    let Ok(core) = Core::bind(0, policy, 128) else {
        return -2;
    };
    let port = core.addr().port();
    *slot = Some(core);
    port.into()
}

#[unsafe(no_mangle)]
pub extern "C" fn weave_lab_trim_memory_v1() -> i32 {
    let slot = INSTANCE.lock().unwrap();
    let Some(core) = slot.as_ref() else {
        return -2;
    };
    core.trim_memory();
    0
}

#[unsafe(no_mangle)]
pub extern "C" fn weave_lab_stop() -> i32 {
    let mut slot = INSTANCE.lock().unwrap();
    match slot.take() {
        Some(core) => {
            if core.stop().is_err() {
                -3
            } else {
                0
            }
        }
        None => 0,
    }
}

/// # Safety
/// The text is borrowed only during the call. Reuse the existing TLS provider
/// only while its network, trust settings and lifetime remain unchanged.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_reload_rules_v1(bytes: *const u8, length: usize) -> i32 {
    let Some(text) = (unsafe { configuration(bytes, length) }) else {
        return -1;
    };
    let mut slot = INSTANCE.lock().unwrap();
    let Some(core) = slot.as_mut() else {
        return -2;
    };
    core.reload_rules(text).map_or(-1, |_| 0)
}

/// # Safety
/// Both UTF-8 names are borrowed for the duration of this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_select_v1(
    group: *const u8,
    group_len: usize,
    member: *const u8,
    member_len: usize,
) -> i32 {
    let (Some(group), Some(member)) = (unsafe { configuration(group, group_len) }, unsafe {
        configuration(member, member_len)
    }) else {
        return -1;
    };
    let slot = INSTANCE.lock().unwrap();
    let Some(core) = slot.as_ref() else {
        return -2;
    };
    core.select(group, member).map_or(-1, i32::from)
}

// SAFETY: caller supplies a valid immutable slice for the returned lifetime.
unsafe fn configuration<'a>(bytes: *const u8, length: usize) -> Option<&'a str> {
    if bytes.is_null() || length == 0 || length > 8 * 1024 * 1024 {
        return None;
    }
    std::str::from_utf8(unsafe { std::slice::from_raw_parts(bytes, length) }).ok()
}

unsafe fn compile(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> Option<Policy> {
    unsafe { compile_checked(bytes, length, callbacks) }.ok()
}

unsafe fn compile_checked(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> Result<Policy, i32> {
    let text = unsafe { configuration(bytes, length) }.ok_or(-1)?;
    let tls =
        unsafe { callbacks.as_ref() }.map(|value| Arc::new(*value) as Arc<dyn weave_core::DnsTls>);
    Policy::compile_with_tls(text, tls).map_err(|e| {
        i32::try_from(e.0)
            .ok()
            .filter(|line| *line > 0)
            .unwrap_or(-1)
    })
}
