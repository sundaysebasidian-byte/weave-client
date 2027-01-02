//! QA-only child for the existing synthetic trim/control profile.
// Same Core bind defaults and policy parser as standalone, no product CLI change.
#![forbid(unsafe_code)]
use std::io::{self, BufRead, Read, Write};
use weave_core::{Core, Policy};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<_> = std::env::args().collect();
    if args.len() != 3 {
        return Err("owned fixture requires rules and port".into());
    }
    let mut text = String::new();
    std::fs::File::open(&args[1])?
        .take(8 * 1024 * 1024 + 1)
        .read_to_string(&mut text)?;
    let policy = Policy::compile(&text).map_err(|_| "invalid synthetic policy")?;
    let core = Core::bind(args[2].parse()?, policy, 128)?;
    println!("READY {}", core.addr());
    io::stdout().flush()?;
    for line in io::stdin().lock().lines() {
        match line?.as_str() {
            "trim" => {
                core.trim_memory();
                println!("TRIM_PROFILE_ACTION trim");
            }
            "noop" => println!("TRIM_PROFILE_ACTION control"),
            "stop" => break,
            _ => return Err("unexpected fixture command".into()),
        }
        io::stdout().flush()?;
    }
    core.stop()?;
    Ok(())
}
