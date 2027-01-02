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

unsafe fn compile(
    bytes: *const u8,
    length: usize,
    callbacks: *const tls::Callbacks,
) -> Option<Policy> {
    if bytes.is_null() || length == 0 || length > 8 * 1024 * 1024 {
        return None;
    }
    // The slice is never stored. Compiling owns the strings needed by the workers.
    let data = unsafe { std::slice::from_raw_parts(bytes, length) };
    let Ok(text) = std::str::from_utf8(data) else {
        return None;
    };
    let tls =
        unsafe { callbacks.as_ref() }.map(|value| Arc::new(*value) as Arc<dyn weave_core::DnsTls>);
    Policy::compile_with_tls(text, tls).ok()
}
