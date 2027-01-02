//! Owned synthetic offline policy benchmark: equivalent domain rules only.
use std::fmt::Write;
use std::hint::black_box;
use std::time::Instant;
use weave_core::Policy;

const QUERIES: usize = 2048;

fn rss_kib() -> u64 {
    let status = std::fs::read_to_string("/proc/self/status").unwrap();
    let line = status
        .lines()
        .find(|line| line.starts_with("VmRSS:"))
        .unwrap();
    line.split_whitespace().nth(1).unwrap().parse().unwrap()
}

fn main() {
    let args: Vec<_> = std::env::args().skip(1).collect();
    assert_eq!(args.len(), 2);
    let pairs: usize = args[1].parse().unwrap();
    assert!(matches!(pairs, 128 | 2048 | 10000));
    let logical = match args[0].as_str() {
        "indexed" => false,
        "logical" => true,
        _ => panic!("invalid benchmark mode"),
    };
    let mut text = String::new();
    for i in 0..pairs {
        if logical {
            writeln!(
                text,
                "OR,((DOMAIN,a{i}.example.test),(DOMAIN,b{i}.example.test)),REJECT"
            )
            .unwrap();
        } else {
            writeln!(text, "DOMAIN,a{i}.example.test,REJECT").unwrap();
            writeln!(text, "DOMAIN,b{i}.example.test,REJECT").unwrap();
        }
    }
    text.push_str("MATCH,DIRECT");
    let bytes = text.len();
    let start = Instant::now();
    let policy = Policy::compile(&text).unwrap();
    let compile_ns = start.elapsed().as_nanos();
    drop(text);
    let compile_rss = rss_kib();
    let probes: Vec<_> = (0..QUERIES)
        .map(|i| {
            let id = i * 7919 % pairs;
            let prefix = match i % 4 {
                0 | 2 => "a",
                1 => "b",
                _ => "miss",
            };
            (format!("{prefix}{id}.example.test"), i % 4 != 3)
        })
        .collect();
    // Identical untimed warm-up in both modes.
    for (host, expected) in probes.iter().take(32) {
        assert_eq!(policy.route(host, 443) == Some("REJECT"), *expected);
    }
    let start = Instant::now();
    let mut matched = 0;
    for (host, expected) in &probes {
        let route = policy.route(black_box(host), 443).unwrap();
        let reject = route == "REJECT";
        assert_eq!(reject, *expected);
        assert!(matches!(route, "DIRECT" | "REJECT"));
        matched += usize::from(reject);
    }
    let lookup_ns = start.elapsed().as_nanos();
    assert_eq!(matched, QUERIES * 3 / 4);
    let lookup_rss = rss_kib();
    println!(
        "LOGIC_PROFILE {} {} {} {} {} {} {} {} {}",
        args[0],
        pairs,
        bytes,
        compile_ns,
        lookup_ns,
        compile_rss,
        lookup_rss,
        QUERIES,
        matched
    );
}
