//! Experimental input boundary for SubscriptionImport.decodeBase64. No JNI dependency.
//! The caller applies documentText (BOM and outer trimming), as in the baseline.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DecodeError {
    InvalidBase64,
    InvalidUtf8,
}

const fn make_table() -> [u16; 256] {
    let mut t = [256; 256];
    let mut i = 0;
    while i < 26 {
        t[65 + i] = i as u16;
        t[97 + i] = 26 + i as u16;
        i += 1;
    }
    i = 0;
    while i < 10 {
        t[48 + i] = 52 + i as u16;
        i += 1;
    }
    t[43] = 64 | 62;
    t[45] = 128 | 62;
    t[47] = 64 | 63;
    t[95] = 128 | 63;
    t
}
const TABLE: [u16; 256] = make_table();

// Kotlin/JVM Char.isWhitespace is Java isWhitespace OR isSpaceChar, not Unicode White_Space.
fn java_space(c: char) -> bool {
    matches!(c,'\u{9}'..='\u{d}'|'\u{1c}'..='\u{20}'|'\u{a0}'|'\u{1680}'|'\u{2000}'..='\u{200a}'|'\u{2028}'|'\u{2029}'|'\u{202f}'|'\u{205f}'|'\u{3000}')
}

pub fn decode(input: &str) -> Result<String, DecodeError> {
    use DecodeError::*;
    let mut out = Vec::with_capacity(input.len().min(1024 * 1024) / 4 * 3);
    let bytes = input.as_bytes();
    let (mut i, mut n, mut acc, mut padding, mut alphabet) = (0usize, 0u32, 0u32, 0usize, 0u16);
    while i < bytes.len() {
        // Decode contiguous unexceptional quartets in one batch, falling back for line breaks.
        if n == 0 && padding == 0 {
            while let Some(q) = bytes.get(i..).and_then(|rest| rest.first_chunk::<4>()) {
                let [a, b, c, d] = q.map(|x| TABLE[x as usize]);
                let flags = a | b | c | d;
                if flags & 256 != 0 {
                    break;
                }
                alphabet |= flags;
                let triple = [
                    ((a << 2) | ((b & 63) >> 4)) as u8,
                    ((b << 4) | ((c & 63) >> 2)) as u8,
                    ((c << 6) | (d & 63)) as u8,
                ];
                out.extend_from_slice(&triple);
                i += 4;
            }
            if i == bytes.len() {
                break;
            }
        }
        let b = bytes[i];
        i += 1;
        let v = TABLE[b as usize];
        if v == 256 {
            if b == b'=' {
                padding += 1;
                if padding > 2 {
                    return Err(InvalidBase64);
                }
                continue;
            }
            if matches!(b,9..=13|28..=32) {
                continue;
            }
            if b >= 128 {
                let c = input[i - 1..].chars().next().unwrap();
                if java_space(c) {
                    i += c.len_utf8() - 1;
                    continue;
                }
            }
            return Err(InvalidBase64);
        }
        if padding > 0 {
            return Err(InvalidBase64);
        }
        alphabet |= v;
        if alphabet & 192 == 192 {
            return Err(InvalidBase64);
        }
        acc = (acc << 6) | (v & 63) as u32;
        n += 1;
        if n == 4 {
            out.extend_from_slice(&[(acc >> 16) as u8, (acc >> 8) as u8, acc as u8]);
            n = 0;
            acc = 0;
        }
    }
    if alphabet & 192 == 192 {
        return Err(InvalidBase64);
    }
    match (n, padding) {
        (0, 0) => (),
        (2, 0..=2) => out.push((acc >> 4) as u8),
        (3, 0..=1) => out.extend_from_slice(&[(acc >> 10) as u8, (acc >> 2) as u8]),
        _ => return Err(InvalidBase64),
    }
    String::from_utf8(out).map_err(|_| InvalidUtf8)
}

/// Host bridge: returns bytes written, or -1 to use the JVM reference path.
///
/// # Safety
/// Non-null pointers must refer to nonoverlapping buffers of the supplied lengths.
#[no_mangle]
pub unsafe extern "C" fn weave_subscription_decode(
    source: *const u8,
    length: usize,
    destination: *mut u8,
    capacity: usize,
) -> isize {
    if source.is_null() || destination.is_null() || length > isize::MAX as usize {
        return -1;
    }
    let input = unsafe { std::slice::from_raw_parts(source, length) };
    let Some(decoded) = std::str::from_utf8(input).ok().and_then(|s| decode(s).ok()) else {
        return -1;
    };
    if decoded.len() > capacity || decoded.len() > isize::MAX as usize {
        return -1;
    }
    unsafe {
        std::ptr::copy_nonoverlapping(decoded.as_ptr(), destination, decoded.len());
    }
    decoded.len() as isize
}
