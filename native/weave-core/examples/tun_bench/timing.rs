//! Millisecond timestamps for correlating slow synthetic UDP echoes between processes.
use std::sync::atomic::{AtomicU32, Ordering};

static INPUT: AtomicU32 = AtomicU32::new(0);
static OUTPUT: AtomicU32 = AtomicU32::new(0);
static ECHO: AtomicU32 = AtomicU32::new(0);

pub fn progress() {
    for (stage, last) in [("input", &INPUT), ("output", &OUTPUT), ("echo", &ECHO)] {
        let next = last.swap(0, Ordering::Relaxed);
        if next != 0 {
            eprintln!("TUN_LAST stage={stage} sequence={}", next - 1);
        }
    }
}

pub fn millis() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64
}

pub fn elapsed(stage: &str, data: &[u8]) {
    if !matches!(data.len(), 64 | 1200) || &data[4..8] != b"LAB6" {
        return;
    }
    let seq = u32::from_be_bytes(data[..4].try_into().unwrap());
    if data.len() == 64 {
        let marker = match stage {
            "input" => Some(&INPUT),
            "output" => Some(&OUTPUT),
            "fixture" => Some(&ECHO),
            _ => None,
        };
        if let Some(last) = marker {
            last.store(seq.wrapping_add(1), Ordering::Relaxed);
        }
    }
    let start = u64::from_be_bytes(data[8..16].try_into().unwrap());
    let ms = millis().saturating_sub(start);
    if ms >= 50 {
        eprintln!("TUN_UDP_LATE stage={stage} sequence={seq} elapsed_ms={ms}");
    }
}
