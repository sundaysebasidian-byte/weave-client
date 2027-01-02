use weave_core::{
    InvalidLine, MaterializedEntries, MaterializedError, MaterializedRuleSet, Policy,
};

#[test]
fn materialized_domain_and_literal_ip_sets_keep_rule_order() {
    let domains = ["exact.test", "*.one.test", ".strict.test", "+.wide.test"];
    let networks = ["192.0.2.0/24", "2001:db8::/32"];
    let sets = [
        MaterializedRuleSet {
            name: "domain-set",
            entries: MaterializedEntries::Domain(&domains),
        },
        MaterializedRuleSet {
            name: "ip-set",
            entries: MaterializedEntries::IpCidr(&networks),
        },
    ];
    let source = "SELECT,choice,DIRECT,REJECT
        DOMAIN,allow.wide.test,DIRECT
        RULE-SET,domain-set,choice
        DOMAIN,exact.test,REJECT
        RULE-SET,domain-set,REJECT
        IP-CIDR,192.0.2.1/32,DIRECT,no-resolve
        RULE-SET,ip-set,REJECT,no-resolve
        RULE-SET,ip-set,DIRECT,no-resolve
        MATCH,DIRECT";
    let flattened = "SELECT,choice,DIRECT,REJECT
        DOMAIN,allow.wide.test,DIRECT
        CLASH-DOMAIN,exact.test,choice
        CLASH-DOMAIN,*.one.test,choice
        CLASH-DOMAIN,.strict.test,choice
        CLASH-DOMAIN,+.wide.test,choice
        DOMAIN,exact.test,REJECT
        IP-CIDR,192.0.2.1/32,DIRECT,no-resolve
        IP-CIDR,192.0.2.0/24,REJECT,no-resolve
        IP-CIDR6,2001:db8::/32,REJECT,no-resolve
        MATCH,DIRECT";
    let mut actual = Policy::compile_materialized(source, &sets).unwrap();
    let mut reference = Policy::compile(flattened).unwrap();
    for choice in ["DIRECT", "REJECT"] {
        actual.select("choice", choice).unwrap();
        reference.select("choice", choice).unwrap();
        for host in [
            "allow.wide.test",
            "exact.test",
            "a.exact.test",
            "one.test",
            "a.one.test",
            "a.b.one.test",
            "strict.test",
            "a.b.strict.test",
            "wide.test",
            "a.b.wide.test",
            "notwide.test",
            "192.0.2.1",
            "192.0.2.2",
            "192.0.3.1",
            "2001:db8::1",
            "2001:db9::1",
            "unknown.test",
        ] {
            for protocol in [weave_core::Network::Tcp, weave_core::Network::Udp] {
                assert_eq!(
                    actual.route_network(host, 443, protocol),
                    reference.route_network(host, 443, protocol),
                    "{host} {protocol:?} {choice}"
                );
            }
        }
    }
    assert!(Policy::compile(source).is_err());
}

#[test]
fn invalid_materialized_data_and_references_are_rejected() {
    let domain = ["+.good.test"];
    let ip = ["192.0.2.0/24"];
    let sets = [
        MaterializedRuleSet {
            name: "d",
            entries: MaterializedEntries::Domain(&domain),
        },
        MaterializedRuleSet {
            name: "i",
            entries: MaterializedEntries::IpCidr(&ip),
        },
    ];
    for source in [
        "RULE-SET,missing,DIRECT",
        "RULE-SET,d,DIRECT,no-resolve",
        "RULE-SET,i,DIRECT",
        "RULE-SET,d,missing",
        "RULE-SET,d,DIRECT,resolve",
    ] {
        assert_eq!(
            Policy::compile_materialized(&format!("{source}\nMATCH,REJECT"), &sets).err(),
            Some(MaterializedError::Policy(InvalidLine(1))),
            "{source}"
        );
    }
    assert_eq!(
        Policy::compile_materialized("RULE-SET,d,DIRECT\nRULE-SET,d,missing\nMATCH,REJECT", &sets)
            .err(),
        Some(MaterializedError::Policy(InvalidLine(2)))
    );
    let duplicate = [
        MaterializedRuleSet {
            name: "d",
            entries: MaterializedEntries::Domain(&domain),
        },
        MaterializedRuleSet {
            name: "d",
            entries: MaterializedEntries::IpCidr(&ip),
        },
    ];
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &duplicate).err(),
        Some(MaterializedError::DuplicateSet(2))
    );
    for entries in [
        MaterializedEntries::Domain(&["a.*.test"]),
        MaterializedEntries::IpCidr(&["host.test/24"]),
        MaterializedEntries::IpCidr(&["192.0.2.1/33"]),
    ] {
        let invalid = [MaterializedRuleSet { name: "d", entries }];
        assert_eq!(
            Policy::compile_materialized("MATCH,DIRECT", &invalid).err(),
            Some(MaterializedError::InvalidEntry { set: 1, entry: 1 })
        );
    }
    for name in ["", "a,b", "a/b", "a b"] {
        let invalid = [MaterializedRuleSet {
            name,
            entries: MaterializedEntries::Domain(&domain),
        }];
        assert_eq!(
            Policy::compile_materialized("MATCH,DIRECT", &invalid).err(),
            Some(MaterializedError::InvalidSet(1))
        );
    }
    let empty = [MaterializedRuleSet {
        name: "empty",
        entries: MaterializedEntries::Domain(&[]),
    }];
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &empty).err(),
        Some(MaterializedError::InvalidSet(1))
    );
}

#[test]
fn materialized_budgets_reject_before_payload_expansion() {
    let entries = ["a.test"];
    let many_sets = std::iter::repeat_with(|| MaterializedRuleSet {
        name: "d",
        entries: MaterializedEntries::Domain(&entries),
    })
    .take(33)
    .collect::<Vec<_>>();
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &many_sets).err(),
        Some(MaterializedError::TooManySets)
    );
    let many_entries = vec!["a.test"; 100_001];
    let sets = [MaterializedRuleSet {
        name: "d",
        entries: MaterializedEntries::Domain(&many_entries),
    }];
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &sets).err(),
        Some(MaterializedError::TooManyEntries(1))
    );
    let entries = vec!["a.test"; 100_000];
    let sets = ["a", "b", "c"].map(|name| MaterializedRuleSet {
        name,
        entries: MaterializedEntries::Domain(&entries),
    });
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &sets).err(),
        Some(MaterializedError::TooManyEntries(3))
    );
    let label = "a".repeat(60);
    let long_name = format!("{label}.{label}.{label}.{label}");
    let long_entries = vec![long_name.as_str(); 35_000];
    let sets = [MaterializedRuleSet {
        name: "d",
        entries: MaterializedEntries::Domain(&long_entries),
    }];
    assert_eq!(
        Policy::compile_materialized("MATCH,DIRECT", &sets).err(),
        Some(MaterializedError::TooManyBytes(1))
    );
}

#[test]
fn repeated_materialized_set_references_keep_the_first_outlet() {
    let owned = (0..10_000)
        .map(|i| format!("n{i}.test"))
        .collect::<Vec<_>>();
    let entries = owned.iter().map(String::as_str).collect::<Vec<_>>();
    let sets = [MaterializedRuleSet {
        name: "large",
        entries: MaterializedEntries::Domain(&entries),
    }];
    let mut source = String::from("RULE-SET,large,REJECT\n");
    source.push_str(&"RULE-SET,large,DIRECT\n".repeat(1000));
    source.push_str("MATCH,DIRECT");
    let policy = Policy::compile_materialized(&source, &sets).unwrap();
    assert_eq!(policy.route("n0.test", 443), Some("REJECT"));
    assert_eq!(policy.route("n9999.test", 443), Some("REJECT"));
    assert_eq!(policy.route("n10000.test", 443), Some("DIRECT"));
}

#[test]
fn borrowed_materialized_preparation_preserves_validation_and_ownership() {
    use weave_core::MaterializedClassicalRuleSet;
    let domain = ["exact.test", "*.one.test"];
    let bad_domain = ["a.test", "a.*.test"];
    let bad_classical = ["DOMAIN,unused.test", "PROCESS-NAME,unknown"];
    let domains = [MaterializedRuleSet {
        name: "domains",
        entries: MaterializedEntries::Domain(&domain),
    }];
    let unused = [MaterializedClassicalRuleSet {
        name: "unused",
        entries: &bad_classical,
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical(
            "RULE-SET,domains,DIRECT\nMATCH,REJECT",
            &domains,
            &unused,
        )
        .err(),
        Some(MaterializedError::InvalidEntry { set: 2, entry: 2 })
    );
    let invalid_domains = [MaterializedRuleSet {
        name: "domains",
        entries: MaterializedEntries::Domain(&bad_domain),
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical(
            "MATCH,REJECT",
            &invalid_domains,
            &unused,
        )
        .err(),
        Some(MaterializedError::InvalidEntry { set: 1, entry: 2 })
    );
    let bad_name = [MaterializedClassicalRuleSet {
        name: "bad/name",
        entries: &bad_classical,
    }];
    assert_eq!(
        Policy::compile_materialized_with_classical("MATCH,REJECT", &invalid_domains, &bad_name)
            .err(),
        Some(MaterializedError::InvalidSet(2))
    );

    let policy = {
        let owned = String::from("DOMAIN,exact.test");
        let rows = [owned.as_str(), "DST-PORT,443"];
        let classical = [MaterializedClassicalRuleSet {
            name: "classical",
            entries: &rows,
        }];
        Policy::compile_materialized_with_classical(
            "RULE-SET,domains,REJECT\nRULE-SET,classical,DIRECT\nRULE-SET,domains,DIRECT\nMATCH,REJECT",
            &domains,
            &classical,
        )
        .unwrap()
    };
    assert_eq!(policy.route("exact.test", 443), Some("REJECT"));
    assert_eq!(policy.route("a.one.test", 443), Some("REJECT"));
    assert_eq!(policy.route("other.test", 443), Some("DIRECT"));
    assert_eq!(policy.route("other.test", 80), Some("REJECT"));
}
