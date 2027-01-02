//! A single lab instance per library. Hosts own the input only for this call.
use std::sync::Mutex;
use weave_core::{Core, Policy};

static INSTANCE: Mutex<Option<Core>> = Mutex::new(None);

/// # Safety
/// The host must supply a readable immutable byte slice for the duration of the call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_apply(bytes: *const u8, length: usize) -> i32 {
    if bytes.is_null() || length == 0 || length > 8 * 1024 * 1024 {
        return -1;
    }
    // The slice is never stored. Compiling owns the strings needed by the workers.
    let data = unsafe { std::slice::from_raw_parts(bytes, length) };
    let Ok(text) = std::str::from_utf8(data) else {
        return -1;
    };
    let mut slot = INSTANCE.lock().unwrap();
    if let Some(core) = slot.as_ref() {
        if core.reload(text).is_err() {
            return -1;
        }
        return core.addr().port().into();
    }
    let Ok(policy) = Policy::compile(text) else {
        return -1;
    };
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
