#![no_std]
#[no_mangle]
pub unsafe extern "C" fn grayscale(src:*const u32,out:*mut u8,n:usize) {
    let s=core::slice::from_raw_parts(src,n);
    let d=core::slice::from_raw_parts_mut(out,n);
    for (&p,q) in s.iter().zip(d) {
        *q=((((p>>16)&255)+2*((p>>8)&255)+(p&255))/4) as u8;
    }
}
