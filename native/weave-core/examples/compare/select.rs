//! The same 10k domain lookups with and without nested group selection.
use super::{rss, Instant};
use std::fmt::Write;
use weave_core::{Core, Policy};

pub fn run() {
    const NAMES: usize = 10_000;
    const ROUNDS: usize = 10;
    let hosts: Vec<_> = (0..NAMES).map(|i| format!("domain{i}.test")).collect();
    for groups in [0, 32, 8192] {
        let mut text = String::new();
        let exit = if groups == 0 {
            "DIRECT"
        } else {
            for i in 1..groups {
                writeln!(text, "SELECT,g{},g{i},REJECT", i - 1).unwrap();
            }
            writeln!(text, "SELECT,g{},DIRECT,REJECT", groups - 1).unwrap();
            "g0"
        };
        for name in &hosts {
            writeln!(text, "DOMAIN,{name},{exit}").unwrap();
        }
        text.push_str("MATCH,REJECT");
        let start = Instant::now();
        let policy = Policy::compile(&text).unwrap();
        let compile_us = start.elapsed().as_micros();
        let mut timing = Vec::new();
        for _ in 0..ROUNDS {
            let start = Instant::now();
            for name in &hosts {
                assert_eq!(policy.route(name, 443), Some("DIRECT"));
            }
            timing.push(start.elapsed().as_nanos() / NAMES as u128);
        }
        timing.sort_unstable();
        println!("RULE_LOOKUP groups={groups} rules={NAMES} compile_us={compile_us} verified={} median_ns={}",NAMES*ROUNDS,timing[ROUNDS/2]);
        if groups == 0 {
            continue;
        }
        let core = Core::bind(0, policy, 8).unwrap();
        let group = format!("g{}", groups - 1);
        let pid = std::process::id();
        let before = rss(pid);
        let mut samples = Vec::with_capacity(1000);
        for i in 0..1000 {
            let member = if i % 2 == 0 { "REJECT" } else { "DIRECT" };
            let start = Instant::now();
            assert!(core.select(&group, member).unwrap());
            samples.push(start.elapsed().as_nanos());
            assert_eq!(core.selected(&group).as_deref(), Some(member));
        }
        samples.sort_unstable();
        println!("RULE_SELECT groups={groups} rules={NAMES} verified=1000 p50_ns={} p95_ns={} before_kib={before} after_kib={}", samples[499], samples[949],rss(pid));
        core.stop().unwrap();
    }
}
