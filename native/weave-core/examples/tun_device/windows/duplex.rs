//! Isolated benchmark with application-owned Wintun 0.14.1 packet rings.
//! Only the stock signed DLL creates/removes the adapter. Do not inspect
//! opaque handles. Use the published ring registration on this adapter only.
//! https://github.com/WireGuard/wintun/blob/0.14.1/api/session.c
use super::Control;
use super::{checked, drive, memory, Adapter, Handle, Input, WintunCreateAdapter};
use std::ffi::{c_void, OsString};
use std::fs::OpenOptions;
use std::io;
use std::os::windows::ffi::OsStringExt;
use std::os::windows::io::{AsHandle, AsRawHandle, FromRawHandle, OwnedHandle};
use std::ptr::{null, null_mut};
use weave_core::Tun;

#[repr(C)]
struct Guid(u32, u16, u16, [u8; 8]);

const NETWORK: Guid = Guid(
    0xcac88484,
    0x7515,
    0x4c03,
    [0x82, 0xe6, 0x71, 0xa8, 0x7a, 0xba, 0xc3, 0x61],
);
const REGISTER_RINGS: u32 = 0xca6ce5c0;

#[repr(C)]
struct Descriptor {
    size: u32,
    region: *mut c_void,
    moved: Handle,
}

#[link(name = "ole32")]
unsafe extern "system" {
    fn CoCreateGuid(id: *mut Guid) -> i32;
    fn StringFromGUID2(id: *const Guid, out: *mut u16, len: i32) -> i32;
}

#[link(name = "cfgmgr32")]
unsafe extern "system" {
    fn CM_Get_Device_Interface_List_SizeW(
        len: *mut u32,
        class: *const Guid,
        id: *const u16,
        flags: u32,
    ) -> u32;
    fn CM_Get_Device_Interface_ListW(
        class: *const Guid,
        id: *const u16,
        out: *mut u16,
        len: u32,
        flags: u32,
    ) -> u32;
}

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateEventW(attr: *mut (), manual: i32, set: i32, name: *const u16) -> Handle;
    fn SetEvent(event: Handle) -> i32;
    fn DeviceIoControl(
        file: Handle,
        code: u32,
        input: *const c_void,
        len: u32,
        output: *mut c_void,
        size: u32,
        written: *mut u32,
        overlapped: *mut c_void,
    ) -> i32;
}

fn link(id: &Guid) -> io::Result<OsString> {
    let mut instance: Vec<_> = "SWD\\Wintun\\".encode_utf16().collect();
    let mut guid = [0; 39];
    // SAFETY: StringFromGUID2 includes the terminator in the returned count.
    if unsafe { StringFromGUID2(id, guid.as_mut_ptr(), 39) } != 39 {
        return Err(io::Error::other("cannot format Wintun instance ID"));
    }
    instance.extend(guid);
    let mut len = 0;
    // SAFETY: query only the GUID supplied at creation, never enumerate other adapters.
    let code =
        unsafe { CM_Get_Device_Interface_List_SizeW(&mut len, &NETWORK, instance.as_ptr(), 0) };
    if code != 0 || len < 2 {
        return Err(io::Error::other(format!(
            "Wintun interface size: CM {code}, length {len}"
        )));
    }
    let mut links = vec![0; len as usize];
    // SAFETY: flags and terminated instance ID match the size query.
    let code = unsafe {
        CM_Get_Device_Interface_ListW(&NETWORK, instance.as_ptr(), links.as_mut_ptr(), len, 0)
    };
    if code != 0 {
        return Err(io::Error::other(format!("Wintun interface: CM {code}")));
    }
    let path = links.split(|&c| c == 0).next().unwrap();
    if path.is_empty() {
        return Err(io::Error::other("new Wintun interface is missing"));
    }
    Ok(OsString::from_wide(path))
}

fn event() -> io::Result<OwnedHandle> {
    // SAFETY: a fresh unnamed auto-reset event with one owner.
    let h = checked(unsafe { CreateEventW(null_mut(), 0, 0, null()) })?;
    Ok(unsafe { OwnedHandle::from_raw_handle(h) })
}

pub(super) fn run(tun: &mut Tun, control: &Control, name: &[u16]) -> io::Result<()> {
    // Under 512 simultaneous 16 KiB writes, a single outstanding receive
    // can hold up reclamation of the entire 8 MiB burst plus packet headers.
    // The reverse ring peaked below 3 MiB in that same test.
    if std::env::var("WEAVE_TUN_SCALE").as_deref() == Ok("512") {
        run_sized::<{ memory::UPLOAD }, { memory::DOWNLOAD }>(tun, control, name)
    } else {
        run_sized::<{ memory::NORMAL }, { memory::NORMAL }>(tun, control, name)
    }
}

fn run_sized<const IN: usize, const OUT: usize>(
    tun: &mut Tun,
    control: &Control,
    name: &[u16],
) -> io::Result<()> {
    let mut id = Guid(0, 0, 0, [0; 8]);
    // SAFETY: one writable GUID. Its value identifies only this temporary adapter.
    if unsafe { CoCreateGuid(&mut id) } != 0 {
        return Err(io::Error::other("cannot generate a Wintun instance ID"));
    }
    // SAFETY: the caller supplies a terminated adapter name.
    let _adapter = Adapter(checked(unsafe {
        WintunCreateAdapter(name.as_ptr(), name.as_ptr(), (&raw const id).cast())
    })?);
    let mut input = memory::Ring::<IN>::new();
    let mut output = memory::Ring::<OUT>::new();
    let read = event()?;
    let wake = event()?;
    // Declare the device last: it must deregister the regions before either
    // event or buffer is released, including on errors and during unwinding.
    let device = OpenOptions::new().read(true).write(true).open(link(&id)?)?;
    let descriptors = [
        Descriptor {
            size: memory::Ring::<IN>::SIZE,
            region: input.address(),
            moved: read.as_raw_handle(),
        },
        Descriptor {
            size: memory::Ring::<OUT>::SIZE,
            region: output.address(),
            moved: wake.as_raw_handle(),
        },
    ];
    let mut bytes = 0;
    // SAFETY: the descriptor pair is in driver send/receive order. Synchronous
    // registration borrows the two aligned heap regions until device close.
    if unsafe {
        DeviceIoControl(
            device.as_raw_handle(),
            REGISTER_RINGS,
            descriptors.as_ptr().cast(),
            size_of_val(&descriptors) as u32,
            null_mut(),
            0,
            &mut bytes,
            null_mut(),
        )
    } == 0
    {
        return Err(io::Error::last_os_error());
    }
    println!(
        "DEVICE_WINTUN signed=0.14.1 notify=always input_bytes={} output_bytes={}",
        descriptors[0].size, descriptors[1].size
    );
    let result = drive(
        tun,
        control,
        read.as_handle(),
        Input::Owned(&mut input),
        |packet| {
            output.send(packet)?;
            // Wintun ec0a6b9 documents a missed wakeup if both ends condition
            // their work on the other end's flag. Always notify for this version.
            // SAFETY: wake is the live receive-ring event passed at registration.
            if unsafe { SetEvent(wake.as_raw_handle()) } == 0 {
                // Publication already succeeded. This error must never retry the packet.
                return Err(io::Error::other(io::Error::last_os_error()));
            }
            Ok(())
        },
    );
    println!(
        "DEVICE_RING_PEAK input_bytes={} output_bytes={}",
        input.peak, output.peak
    );
    result
}
