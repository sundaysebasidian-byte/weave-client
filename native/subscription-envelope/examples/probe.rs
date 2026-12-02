use std::{
    fmt::Write,
    io::{self, BufRead},
    time::Instant,
};
use weave_subscription_envelope::{decode, DecodeError};
fn main() {
    if let Some(path) = std::env::args().nth(1) {
        let s = std::fs::read_to_string(path).unwrap();
        for j in 0..60 {
            let t = Instant::now();
            std::hint::black_box(decode(&s).unwrap());
            let ns = t.elapsed().as_nanos();
            if j >= 20 {
                println!("{ns}");
            }
        }
        return;
    }
    for line in io::stdin().lock().lines() {
        let l = line.unwrap();
        let bytes = (0..l.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&l[i..i + 2], 16).unwrap())
            .collect();
        match decode(&String::from_utf8(bytes).unwrap()) {
            Ok(s) => {
                let mut out = String::from("ok:");
                for b in s.bytes() {
                    write!(out, "{b:02x}").unwrap();
                }
                println!("{out}");
            }
            Err(DecodeError::InvalidBase64) => println!("base64"),
            Err(DecodeError::InvalidUtf8) => println!("utf8"),
        }
    }
}
