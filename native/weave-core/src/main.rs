#![forbid(unsafe_code)]
use std::{
    env, fs,
    io::{self, BufRead, Read, Write},
};
use weave_core::{Core, Policy};

fn rules(path: &str) -> io::Result<String> {
    let mut text = String::new();
    fs::File::open(path)?
        .take(8 * 1024 * 1024 + 1)
        .read_to_string(&mut text)?;
    Ok(text)
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args().skip(1);
    let path = args
        .next()
        .ok_or("usage: weave-core POLICY [PORT [RELAY_THREADS [LIMIT]]]")?;
    let port = args.next().map(|s| s.parse()).transpose()?.unwrap_or(0);
    let relays = args.next().map(|s| s.parse()).transpose()?;
    let limit = args.next().map(|s| s.parse()).transpose()?.unwrap_or(128);
    if args.next().is_some() {
        return Err("too many arguments".into());
    }
    let policy =
        Policy::compile(&rules(&path)?).map_err(|e| format!("invalid policy line {}", e.0))?;
    let core = match relays {
        Some(count) => Core::bind_with_relays(port, policy, limit, count)?,
        None => Core::bind(port, policy, limit)?,
    };
    println!("READY {}", core.addr());
    io::stdout().flush()?;
    for line in io::stdin().lock().lines() {
        match line?.as_str() {
            "stop" => break,
            "dns" => println!("{:?}", core.dns_stats()),
            "stats" => println!("{:?}", core.stats()),
            "reload" => match rules(&path) {
                Ok(text) => match core.reload(&text) {
                    Ok(()) => println!("OK"),
                    Err(e) => println!("ERROR invalid policy line {}", e.0),
                },
                Err(e) => println!("ERROR {}", e.kind()),
            },
            _ => println!("ERROR expected reload, stats, dns or stop"),
        }
        io::stdout().flush()?;
    }
    core.stop()?;
    Ok(())
}
