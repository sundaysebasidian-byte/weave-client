//! Owned synthetic offline policy benchmark: equivalent domain rules only.
use std::fmt::Write;
use std::hint::black_box;
use std::time::Instant;
use weave_core::{Network, Policy};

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
    let (logical, mixed) = match args[0].as_str() {
        "indexed" => (false, false),
        "logical" => (true, false),
        "mixed-indexed" => (false, true),
        "mixed-logical" => (true, true),
        _ => panic!("invalid benchmark mode"),
    };
    let mut text = String::new();
    for i in 0..pairs {
        if mixed && logical {
            writeln!(
                text,
                "AND,((OR,((DOMAIN,a{i}.example.test),(DOMAIN,b{i}.example.test))),(NETWORK,TCP)),REJECT"
            )
            .unwrap();
        } else if mixed {
            writeln!(
                text,
                "AND,((DOMAIN,a{i}.example.test),(NETWORK,TCP)),REJECT"
            )
            .unwrap();
            writeln!(
                text,
                "AND,((DOMAIN,b{i}.example.test),(NETWORK,TCP)),REJECT"
            )
            .unwrap();
        } else if logical {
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
            let network = if mixed && i % 8 >= 4 {
                Network::Udp
            } else {
                Network::Tcp
            };
            let expected = i % 4 != 3 && network == Network::Tcp;
            (format!("{prefix}{id}.example.test"), network, expected)
        })
        .collect();
    // Identical untimed warm-up in both modes.
    for (host, network, expected) in probes.iter().take(32) {
        assert_eq!(
            policy.route_network(host, 443, *network) == Some("REJECT"),
            *expected
        );
    }
    let start = Instant::now();
    let mut matched = 0;
    for (host, network, expected) in &probes {
        let route = policy
            .route_network(black_box(host), 443, *network)
            .unwrap();
        let reject = route == "REJECT";
        assert_eq!(reject, *expected);
        assert!(matches!(route, "DIRECT" | "REJECT"));
        matched += usize::from(reject);
    }
    let lookup_ns = start.elapsed().as_nanos();
    assert_eq!(matched, QUERIES * 3 / if mixed { 8 } else { 4 });
    let lookup_rss = rss_kib();
    println!(
        "LOGIC_PROFILE {} {} {} {} {} {} {} {} {}",
        args[0], pairs, bytes, compile_ns, lookup_ns, compile_rss, lookup_rss, QUERIES, matched
    );
}
