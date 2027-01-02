//! Millisecond timestamps for correlating slow synthetic UDP echoes between processes.
pub fn millis() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64
}

pub fn elapsed(stage: &str, data: &[u8]) {
    if data.len() != 1200 || &data[4..8] != b"LAB6" {
        return;
    }
    let start = u64::from_be_bytes(data[8..16].try_into().unwrap());
    let ms = millis().saturating_sub(start);
    if ms >= 50 {
        let seq = u32::from_be_bytes(data[..4].try_into().unwrap());
        eprintln!("TUN_UDP_LATE stage={stage} sequence={seq} elapsed_ms={ms}");
    }
}
