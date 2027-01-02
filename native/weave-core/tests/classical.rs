use weave_core::{
    InvalidLine, MaterializedClassicalRuleSet, MaterializedEntries, MaterializedError,
    MaterializedRuleSet, Network, Policy,
};

#[test]
fn admitted_classical_matches_flattened_supported_rows() {
    let domains = ["+.pre.test"];
    let ips = ["198.51.100.0/24"];
    let old = [
        MaterializedRuleSet {
            name: "domains",
            entries: MaterializedEntries::Domain(&domains),
        },
        MaterializedRuleSet {
            name: "ips",
            entries: MaterializedEntries::IpCidr(&ips),
        },
    ];
    let mixed = [
        "DOMAIN,Exact.TEST",
        "DOMAIN-SUFFIX,foo.test",
        "DOMAIN-KEYWORD,Marker",
        "IP-CIDR,192.0.2.0/24,no-resolve",
        "IP-CIDR6,2001:db8::/32,no-resolve",
        "DST-PORT,2000-2002",
        "DST-PORT,65535",
    ];
    let tail = ["DOMAIN,tail.test", "DST-PORT,1"];
    let classical = [
        MaterializedClassicalRuleSet {
            name: "mixed",
            entries: &mixed,
        },
        MaterializedClassicalRuleSet {
            name: "tail",
            entries: &tail,
        },
    ];
    let source = "SELECT,choice,DIRECT,REJECT
        DOMAIN,allow.foo.test,DIRECT
        RULE-SET,domains,REJECT
        IP-CIDR,192.0.2.1/32,DIRECT,no-resolve
        RULE-SET,mixed,choice
        DST-PORT,2001,REJECT
        RULE-SET,mixed,REJECT
        RULE-SET,ips,DIRECT,no-resolve
        RULE-SET,tail,REJECT
        MATCH,DIRECT";
    let flattened = "SELECT,choice,DIRECT,REJECT
        DOMAIN,allow.foo.test,DIRECT
        CLASH-DOMAIN,+.pre.test,REJECT
        IP-CIDR,192.0.2.1/32,DIRECT,no-resolve
        DOMAIN,Exact.TEST,choice
        DOMAIN-SUFFIX,foo.test,choice
        DOMAIN-KEYWORD,Marker,choice
        IP-CIDR,192.0.2.0/24,choice,no-resolve
        IP-CIDR6,2001:db8::/32,choice,no-resolve
        DST-PORT,2000-2002,choice
        DST-PORT,65535,choice
        DST-PORT,2001,REJECT
        IP-CIDR,198.51.100.0/24,DIRECT,no-resolve
        DOMAIN,tail.test,REJECT
        DST-PORT,1,REJECT
        MATCH,DIRECT";
    let mut actual =
        Policy::compile_materialized_with_classical(source, &old, &classical).unwrap();
    let mut reference = Policy::compile(flattened).unwrap();
    for choice in ["DIRECT", "REJECT"] {
        actual.select("choice", choice).unwrap();
        reference.select("choice", choice).unwrap();
        for host in [
            "allow.foo.test",
            "exact.test",
            "a.exact.test",
            "foo.test",
            "a.b.foo.test",
            "notfoo.test",
            "hasmarker.test",
            "MARKER.TEST",
            "192.0.2.1",
            "192.0.2.2",
            "192.0.3.1",
            "198.51.100.2",
            "2001:db8::1",
            "2001:db9::1",
            "entry.pre.test",
            "tail.test",
            "unknown.test",
        ] {
            for port in [1, 443, 1999, 2000, 2001, 2002, 2003, 65535] {
                for protocol in [Network::Tcp, Network::Udp] {
                    assert_eq!(
                        actual.route_network(host, port, protocol),
                        reference.route_network(host, port, protocol),
                        "{host} {port} {protocol:?} {choice}"
                    );
                }
            }
        }
    }
    assert_eq!(
        actual.route_network("allow.foo.test", 2001, Network::Tcp),
        Some("DIRECT")
    );
    assert_eq!(
        actual.route_network("unknown.test", 2000, Network::Udp),
        Some("REJECT")
    );
    // A name is never resolved to satisfy the literal-only classical rows.
    assert_eq!(
        actual.route_network("unknown.test", 443, Network::Tcp),
        Some("DIRECT")
    );
    assert!(Policy::compile_materialized(source, &old).is_err());
}

#[test]
fn reject_unsupported_classical_rows_and_bad_references() {
    for invalid in [
        "MATCH",
        "RULE-SET,nested",
        "PROCESS-NAME,fixture",
        "DOMAIN-REGEX,.*",
        "GEOSITE,fixture",
        "GEOIP,fixture,no-resolve",
        "IP-ASN,123,no-resolve",
        "NETWORK,TCP",
        "DOMAIN,foo.test,REJECT",
        "DOMAIN,foo.test.",
        "DOMAIN,foo..test",
        "DOMAIN-KEYWORD,",
        "DOMAIN-KEYWORD,a b",
        "DOMAIN-KEYWORD,a\u{7f}",
        "IP-CIDR,192.0.2.0/24",
        "IP-CIDR,2001:db8::/32,no-resolve",
        "IP-CIDR6,192.0.2.0/24,no-resolve",
        "IP-CIDR,192.0.2.0/33,no-resolve",
        "IP-CIDR,192.0.2.0/024,no-resolve",
        "IP-CIDR,192.0.2.0/+24,no-resolve",
        "IP-CIDR,fixture.test/24,no-resolve",
        "DST-PORT,0",
        "DST-PORT,65536",
        "DST-PORT,10-9",
        "DST-PORT,1/2",
        "DST-PORT,+1",
        "DST-PORT,1,no-resolve",
    ] {
        let entries = ["DOMAIN,valid.test", invalid];
        let sets = [MaterializedClassicalRuleSet {
            name: "mixed",
            entries: &entries,
        }];
        assert_eq!(
            Policy::compile_materialized_with_classical("MATCH,DIRECT", &[], &sets).err(),
            Some(MaterializedError::InvalidEntry { set: 1, entry: 2 }),
            "{invalid}"
        );
    }
    let good = ["DOMAIN,valid.test"];
    let sets = [MaterializedClassicalRuleSet {
        name: "mixed",
        entries: &good,
    }];
    for line in [
        "RULE-SET,mixed,DIRECT,no-resolve",
        "RULE-SET,mixed,DIRECT,resolve",
        "RULE-SET,mixed,unknown",
    ] {
        assert_eq!(
            Policy::compile_materialized_with_classical(
                &format!("{line}\nMATCH,REJECT"),
                &[],
                &sets
            )
            .err(),
            Some(MaterializedError::Policy(InvalidLine(1)))
        );
    }
    assert_eq!(
        Policy::compile_materialized_with_classical(
            "RULE-SET,mixed,DIRECT\nRULE-SET,mixed,unknown\nMATCH,REJECT",
            &[],
            &sets
        )
        .err(),
        Some(MaterializedError::Policy(InvalidLine(2)))
    );
}

#[test]
fn combined_shape_caps_and_namespace_remain_atomic() {
    let domains = ["valid.test"];
    let one = [MaterializedRuleSet {
        name: "shared",
        entries: MaterializedEntries::Domain(&domains),
    }];
    let good = ["DOMAIN,valid.test"];
    let duplicate = [MaterializedClassicalRuleSet {
        name: "shared",
        entries: &good,
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical("MATCH,DIRECT", &one, &duplicate).err(),
        Some(MaterializedError::DuplicateSet(2))
    );
    let too_many = (0..32)
        .map(|_| MaterializedRuleSet {
            name: "shared",
            entries: MaterializedEntries::Domain(&domains),
        })
        .collect::<Vec<_>>();
    assert_eq!(
        Policy::compile_materialized_with_classical("MATCH,DIRECT", &too_many, &duplicate).err(),
        Some(MaterializedError::TooManySets)
    );
    let too_many_entries = vec!["DOMAIN,valid.test"; 100_001];
    let oversized = [MaterializedClassicalRuleSet {
        name: "oversized",
        entries: &too_many_entries,
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical("MATCH,DIRECT", &one, &oversized).err(),
        Some(MaterializedError::TooManyEntries(2))
    );
    // The combined raw budget is rejected before any invalid 300B row is parsed.
    let long = "x".repeat(300);
    let old_rows = vec![long.as_str(); 27_000];
    let classical_rows = vec![long.as_str(); 1_000];
    let old = [MaterializedRuleSet {
        name: "old",
        entries: MaterializedEntries::Domain(&old_rows),
    }];
    let new = [MaterializedClassicalRuleSet {
        name: "new",
        entries: &classical_rows,
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical("MATCH,DIRECT", &old, &new).err(),
        Some(MaterializedError::TooManyBytes(2))
    );
}
