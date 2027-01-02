//! Owned synthetic materialized-policy resource fixture, no runtime.
use std::hint::black_box;
use std::time::Instant;
use weave_core::{MaterializedClassicalRuleSet, MaterializedEntries, MaterializedRuleSet, Policy};

const QUERIES: usize = 2048;

fn rss_kib() -> u64 {
    let status = std::fs::read_to_string("/proc/self/status").unwrap();
    status
        .lines()
        .find(|line| line.starts_with("VmRSS:"))
        .unwrap()
        .split_whitespace()
        .nth(1)
        .unwrap()
        .parse()
        .unwrap()
}

fn cpu_ticks() -> u64 {
    let stat = std::fs::read_to_string("/proc/self/stat").unwrap();
    let (_, tail) = stat.rsplit_once(')').unwrap();
    let fields: Vec<_> = tail.split_whitespace().collect();
    let user: u64 = fields[11].parse().unwrap();
    let system: u64 = fields[12].parse().unwrap();
    user + system
}

fn main() {
    let args: Vec<_> = std::env::args().skip(1).collect();
    assert_eq!(args.len(), 2);
    let n: usize = args[1].parse().unwrap();
    assert!(matches!(n, 1000 | 100000));
    let (mixed, unused) = match args[0].as_str() {
        "domain" => (false, false),
        "mixed" => (true, false),
        "unused" => (true, true),
        _ => panic!("invalid fixture"),
    };
    let first: Vec<_> = (0..n).map(|i| format!("a{i}.example.test")).collect();
    let second: Vec<_> = (0..n)
        .map(|i| {
            if mixed {
                format!("DOMAIN,b{i}.example.test")
            } else {
                format!("b{i}.example.test")
            }
        })
        .collect();
    let bytes: usize = first.iter().chain(&second).map(String::len).sum();
    let first_refs: Vec<_> = first.iter().map(String::as_str).collect();
    let second_refs: Vec<_> = second.iter().map(String::as_str).collect();
    let source = if unused {
        "DOMAIN,a0.example.test,REJECT\nRULE-SET,first,DIRECT\nRULE-SET,first,REJECT\nMATCH,REJECT"
    } else {
        "DOMAIN,a0.example.test,REJECT\nRULE-SET,first,DIRECT\nRULE-SET,second,DIRECT\nRULE-SET,first,REJECT\nMATCH,REJECT"
    };
    let before_rss = rss_kib();
    let ticks = cpu_ticks();
    let start = Instant::now();
    let policy = if mixed {
        Policy::compile_materialized_with_classical(
            source,
            &[MaterializedRuleSet {
                name: "first",
                entries: MaterializedEntries::Domain(&first_refs),
            }],
            &[MaterializedClassicalRuleSet {
                name: "second",
                entries: &second_refs,
            }],
        )
        .unwrap()
    } else {
        Policy::compile_materialized(
            source,
            &[
                MaterializedRuleSet {
                    name: "first",
                    entries: MaterializedEntries::Domain(&first_refs),
                },
                MaterializedRuleSet {
                    name: "second",
                    entries: MaterializedEntries::Domain(&second_refs),
                },
            ],
        )
        .unwrap()
    };
    let compile_ns = start.elapsed().as_nanos();
    let compile_ticks = cpu_ticks() - ticks;
    let compile_rss = rss_kib();
    drop(first_refs);
    drop(second_refs);
    drop(first);
    drop(second);
    let retained_rss = rss_kib();
    let probes: Vec<_> = (0..QUERIES)
        .map(|i| {
            let id = i * 7919 % n;
            let prefix = match i % 4 {
                0 => "a",
                1 | 2 => "b",
                _ => "miss",
            };
            let expected = (prefix == "a" && id != 0) || (prefix == "b" && !unused);
            (format!("{prefix}{id}.example.test"), expected)
        })
        .collect();
    for (host, expected) in probes.iter().take(32) {
        assert_eq!(policy.route(host, 443) == Some("DIRECT"), *expected);
    }
    let start = Instant::now();
    let mut matched = 0;
    for (host, expected) in &probes {
        let route = policy.route(black_box(host), 443).unwrap();
        let direct = route == "DIRECT";
        assert_eq!(direct, *expected);
        assert!(matches!(route, "DIRECT" | "REJECT"));
        matched += usize::from(direct);
    }
    let lookup_ns = start.elapsed().as_nanos();
    let lookup_rss = rss_kib();
    assert_eq!(
        matched,
        probes.iter().filter(|(_, expected)| *expected).count()
    );
    println!(
        "MATERIALIZED_PROFILE {} {} {} {} {} {} {} {} {} {} {} {}",
        args[0],
        n,
        bytes,
        compile_ns,
        compile_ticks,
        before_rss,
        compile_rss,
        retained_rss,
        lookup_ns,
        lookup_rss,
        QUERIES,
        matched
    );
}
