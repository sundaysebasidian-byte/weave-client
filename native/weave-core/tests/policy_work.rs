use std::hint::black_box;
use std::time::Instant;
use weave_core::{Network, Policy};

#[test]
fn bounded_synthetic_conjunction_lookup_work() {
    // No sockets, resolver calls, or user configuration. Identical generated
    // policies and queries are retained for the later indexed comparison.
    for count in [32usize, 256, 2048, 10_000] {
        let mut config = String::new();
        let mut hosts = Vec::with_capacity(count);
        for i in 0..count {
            let (condition, host) = match i % 3 {
                0 => (format!("DOMAIN,e{i}.test"), format!("e{i}.test")),
                1 => (
                    format!("DOMAIN-SUFFIX,s{i}.test"),
                    format!("child.s{i}.test"),
                ),
                _ => {
                    let address = format!("198.18.{}.{}", i / 256, i % 256);
                    (format!("IP-CIDR,{address}/32,no-resolve"), address)
                }
            };
            config.push_str(&format!(
                "AND,(({condition}),(DST-PORT,443),(NETWORK,TCP)),REJECT\n"
            ));
            hosts.push(host);
        }
        config.push_str("MATCH,DIRECT");
        let start = Instant::now();
        let policy = Policy::compile(&config).unwrap();
        let compile_ns = start.elapsed().as_nanos();
        let miss = "miss.test";
        let mut queries = Vec::with_capacity(1024);
        let mut linear_visits = 0usize;
        for i in 0..1024 {
            if i % 4 == 0 {
                queries.push((miss, 443, Network::Tcp, "DIRECT"));
                linear_visits += count;
            } else {
                let selected = (i * 7919) % count;
                if i % 4 == 1 {
                    queries.push((&hosts[selected], 443, Network::Tcp, "REJECT"));
                    linear_visits += selected + 1;
                } else if i % 4 == 2 {
                    queries.push((&hosts[selected], 444, Network::Tcp, "DIRECT"));
                    linear_visits += count;
                } else {
                    queries.push((&hosts[selected], 443, Network::Udp, "DIRECT"));
                    linear_visits += count;
                }
            }
        }
        for &(host, port, network, expected) in &queries {
            assert_eq!(policy.route_network(host, port, network), Some(expected));
        }
        let mut samples = [0u128; 3];
        for elapsed in &mut samples {
            let start = Instant::now();
            for &(host, port, network, expected) in &queries {
                let result = policy.route_network(black_box(host), black_box(port), network);
                assert_eq!(black_box(result), Some(expected));
            }
            *elapsed = start.elapsed().as_nanos();
        }
        samples.sort_unstable();
        println!(
            "POLICY_CONJUNCTION_WORK rules={count} queries={} prior_linear_visits={linear_visits} compile_ns={compile_ns} lookup_median_ns={} samples_ns={samples:?}",
            queries.len(),
            samples[1]
        );
    }
}
