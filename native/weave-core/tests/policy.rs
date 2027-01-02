use weave_core::{InvalidLine, Policy};

#[test]
fn first_hit_across_indices() {
    let p = Policy::compile(
        "SOCKS5,默认,127.0.0.1:1234
        DST-PORT,3478-3479/19302-19309,REJECT
        DOMAIN-SUFFIX,example.org,DIRECT
        DOMAIN,www.example.org,REJECT
        DOMAIN-KEYWORD,ban,REJECT
        DOMAIN,bank.net,DIRECT
        DOMAIN,exact.test,DIRECT
        DOMAIN,exact.test,REJECT
        IP-CIDR,10.0.0.0/8,DIRECT,no-resolve
        IP-CIDR,10.1.0.0/16,REJECT,no-resolve
        IP-CIDR6,2001:db8::/32,REJECT,no-resolve
        IP-CIDR6,::/0,DIRECT,no-resolve
        MATCH,默认",
    )
    .unwrap();
    for (host, port, expected) in [
        ("example.org", 443, "DIRECT"),
        ("www.EXAMPLE.org.", 80, "DIRECT"),
        ("notexample.org", 80, "默认"),
        ("exact.test", 443, "DIRECT"),
        ("example.org", 3479, "REJECT"),
        ("bank.net", 443, "REJECT"),
        ("10.1.0.2", 8080, "DIRECT"),
        ("10.2.3.4", 19302, "REJECT"),
        ("2001:db8::1", 443, "REJECT"),
        ("::1", 80, "DIRECT"),
        ("1.2.3.4", 443, "默认"),
    ] {
        assert_eq!(p.route(host, port), Some(expected), "{host}:{port}");
    }
    for host in [
        "",
        "..",
        "127.1",
        "127.0.0.1.",
        "0x7f000001",
        "a\r\nb",
        "a b",
        "1::2::3",
    ] {
        assert!(p.route(host, 80).is_none());
    }
}

#[test]
fn reject_unsupported_or_ambiguous_input() {
    for text in [
        "",
        "DOMAIN,a.com,DIRECT",
        "MATCH,undefined",
        "MATCH,DIRECT\nMATCH,REJECT",
        "IP-CIDR,10.0.0.0/8,REJECT\nMATCH,DIRECT",
        "IP-CIDR,::1/128,DIRECT,no-resolve\nMATCH,REJECT",
        "IP-CIDR6,::1/129,DIRECT,no-resolve\nMATCH,REJECT",
        "DOMAIN,,DIRECT\nMATCH,REJECT",
        "DST-PORT,443-80,DIRECT\nMATCH,REJECT",
        "HTTP,DIRECT,127.0.0.1:81\nMATCH,DIRECT",
        "SOCKS5,x,127.0.0.1:0\nMATCH,x",
        "SOCKS5,x,127.0.0.1:1,user,\nMATCH,x",
        "GEOSITE,private,REJECT\nMATCH,DIRECT",
        "rules:\n  - MATCH,DIRECT",
    ] {
        assert!(Policy::compile(text).is_err(), "{text}");
    }
    assert_eq!(
        Policy::compile("# test\nMATCH,missing").err(),
        Some(InvalidLine(2))
    );
}

#[test]
fn large_table_matches_sequential_oracle() {
    let mut input = String::new();
    for n in 0..10_000 {
        input.push_str(&format!(
            "DOMAIN-SUFFIX,n{n}.test,{}\n",
            if n % 3 == 0 { "DIRECT" } else { "REJECT" }
        ));
    }
    input.push_str("MATCH,REJECT");
    let p = Policy::compile(&input).unwrap();
    for n in 0..11_000 {
        let expected = if n < 10_000 && n % 3 == 0 {
            "DIRECT"
        } else {
            "REJECT"
        };
        assert_eq!(p.route(&format!("a.n{n}.test"), 443), Some(expected));
    }
}

#[test]
fn three_thousand_named_nodes_keep_their_rules() {
    let mut text = String::new();
    for i in 1..=3000 {
        text.push_str(&format!("SOCKS5,节点{i},127.0.0.1:{}\n", 10000 + i));
    }
    for i in 1..=3000 {
        text.push_str(&format!("DOMAIN,n{i}.invalid,节点{i}\n"));
    }
    text.push_str("MATCH,REJECT");
    let p = Policy::compile(&text).unwrap();
    for i in 1..=3000 {
        let expected = format!("节点{i}");
        assert_eq!(
            p.route(&format!("n{i}.invalid"), 443),
            Some(expected.as_str())
        );
    }
}
#[test]
fn nested_selectors_resolve_forward_members_and_keep_rule_order() {
    let cfg = "SOCKS5,北,127.0.0.1:2000\nHTTP,南,127.0.0.1:3000\nSELECT,总线,日常,备用,REJECT\nSELECT,备用,南,DIRECT\nSELECT,日常,北,备用\nDOMAIN,block.test,REJECT\nNETWORK,UDP,日常\nMATCH,总线";
    let mut policy = Policy::compile(cfg).unwrap();
    let route = |p: &Policy| p.route("example.test", 443).unwrap().to_owned();
    assert_eq!(policy.selected("总线"), Some("日常"));
    assert_eq!(route(&policy), "北");
    assert!(policy.select("日常", "备用").unwrap());
    assert_eq!(route(&policy), "南");
    assert!(policy.select("备用", "DIRECT").unwrap());
    assert_eq!(route(&policy), "DIRECT");
    assert_eq!(policy.route("block.test", 443), Some("REJECT"));
    assert!(!policy.select("备用", "DIRECT").unwrap());
    assert!(policy.select("总线", "DIRECT").is_err());
    assert!(policy.select("北", "南").is_err());
    assert_eq!(route(&policy), "DIRECT");
    assert!(policy.select("总线", "REJECT").unwrap());
    assert_eq!(route(&policy), "REJECT");
    assert_eq!(
        policy.route_network("example.test", 53, weave_core::Network::Udp),
        Some("DIRECT")
    );
}

#[test]
fn invalid_group_graphs_are_rejected_before_activation() {
    for bad in [
        "SELECT,x",
        "SELECT,,DIRECT",
        "SELECT,x,DIRECT,",
        "SELECT,x,x",
        "SELECT,x,missing",
        "SELECT,x,DIRECT,DIRECT",
        "SELECT,x,DIRECT,y\nSELECT,y,REJECT,x",
        "SELECT,x,DIRECT\nSELECT,x,REJECT",
        "SOCKS5,x,127.0.0.1:88\nSELECT,x,DIRECT",
        "SELECT,DIRECT,REJECT",
        "DOMAIN,x.test,DIRECT\nSELECT,x,DIRECT",
    ] {
        assert!(
            Policy::compile(&format!("{bad}\nMATCH,DIRECT")).is_err(),
            "{bad}"
        );
    }
}

#[test]
fn deep_groups_are_compiled_iteratively() {
    let mut cfg = String::new();
    for i in 0..8192 {
        cfg.push_str(&format!("SELECT,g{i},g{}\n", i + 1));
    }
    cfg.push_str("SELECT,g8192,REJECT,DIRECT\nMATCH,g0");
    let mut p = Policy::compile(&cfg).unwrap();
    assert_eq!(p.route("first.test", 1), Some("REJECT"));
    assert!(p.select("g8192", "DIRECT").unwrap());
    assert_eq!(p.route("second.test", 1), Some("DIRECT"));
}

#[test]
fn generated_port_transport_conjunction_matches_existing_order() {
    use weave_core::Network;
    let canonical = Policy::compile(
        "DOMAIN,first.test,DIRECT\nAND,((NETWORK,UDP),(DST-PORT,1/443/1000-1003/65535)),REJECT\nMATCH,DIRECT",
    )
    .unwrap();
    let generated = Policy::compile(
        "DOMAIN,first.test,DIRECT\nAND,((DST-PORT,1/443/1000-1003/65535),(NETWORK,UDP)),REJECT\nMATCH,DIRECT",
    )
    .unwrap();
    for host in ["first.test", "other.test", "127.0.0.1", "::1"] {
        for network in [Network::Tcp, Network::Udp] {
            for port in [
                1, 2, 442, 443, 444, 999, 1000, 1001, 1002, 1003, 1004, 65534, 65535,
            ] {
                assert_eq!(
                    generated.route_network(host, port, network),
                    canonical.route_network(host, port, network),
                    "{host}:{port} {network:?}"
                );
            }
        }
    }
    assert_eq!(
        generated.route_network("other.test", 443, Network::Udp),
        Some("REJECT")
    );
    assert_eq!(
        generated.route_network("other.test", 443, Network::Tcp),
        Some("DIRECT")
    );
    assert_eq!(
        generated.route_network("first.test", 443, Network::Udp),
        Some("DIRECT")
    );
    for line in [
        "AND,((DST-PORT,443),(NETWORK,UDP),REJECT",
        "AND,((DST-PORT,443),(NETWORK,SCTP)),REJECT",
        "AND,((DST-PORT,0),(NETWORK,UDP)),REJECT",
        "AND,((DST-PORT,443-80),(NETWORK,UDP)),REJECT",
        "AND,((DST-PORT,443),(NETWORK,UDP),(DOMAIN,x.test)),REJECT",
    ] {
        assert!(
            Policy::compile(&format!("{line}\nMATCH,DIRECT")).is_err(),
            "{line}"
        );
    }
}

#[test]
fn generated_domain_conjunctions_keep_first_match_and_name_boundaries() {
    use weave_core::Network::{Tcp, Udp};
    let policy = Policy::compile(
        "DOMAIN,first.test,DIRECT
        AND,((DOMAIN,first.test),(NETWORK,UDP)),REJECT
        AND,((DOMAIN,networkonly.test),(NETWORK,TCP)),REJECT
        AND,((DOMAIN,Exact.Test.),(DST-PORT,443),(NETWORK,TCP)),REJECT
        AND,((DOMAIN-SUFFIX,local.test),(NETWORK,UDP)),REJECT
        AND,((DOMAIN-KEYWORD,frag),(DST-PORT,1000-1003/65535)),REJECT
        DOMAIN,exact.test,DIRECT
        DST-PORT,8000,REJECT
        AND,((DOMAIN,late.test),(DST-PORT,8000)),DIRECT
        MATCH,DIRECT",
    )
    .unwrap();
    for (host, port, protocol, expected) in [
        ("first.test", 53, Udp, "DIRECT"),
        ("networkonly.test", 443, Tcp, "REJECT"),
        ("networkonly.test", 443, Udp, "DIRECT"),
        ("EXACT.test.", 443, Tcp, "REJECT"),
        ("exact.test", 443, Udp, "DIRECT"),
        ("exact.test", 444, Tcp, "DIRECT"),
        ("local.test", 53, Udp, "REJECT"),
        ("a.local.test", 53, Udp, "REJECT"),
        ("notlocal.test", 53, Udp, "DIRECT"),
        ("local.test", 53, Tcp, "DIRECT"),
        ("bigFRAG.test", 1000, Tcp, "REJECT"),
        ("bigfrag.test", 1003, Udp, "REJECT"),
        ("bigfrag.test", 65535, Udp, "REJECT"),
        ("bigfrag.test", 999, Tcp, "DIRECT"),
        ("bigfrag.test", 1004, Tcp, "DIRECT"),
        ("late.test", 8000, Tcp, "REJECT"),
        ("127.0.0.1", 443, Tcp, "DIRECT"),
        ("::1", 443, Tcp, "DIRECT"),
    ] {
        assert_eq!(
            policy.route_network(host, port, protocol),
            Some(expected),
            "{host}:{port} {protocol:?}"
        );
    }
    let opposite = Policy::compile(
        "AND,((DOMAIN,example.test),(NETWORK,TCP),(DST-PORT,443)),REJECT\nMATCH,DIRECT",
    )
    .unwrap();
    assert_eq!(
        opposite.route_network("example.test", 443, Tcp),
        Some("REJECT")
    );
    assert_eq!(
        opposite.route_network("example.test", 443, Udp),
        Some("DIRECT")
    );
}

#[test]
fn unsupported_or_ambiguous_domain_conjunctions_fail_closed() {
    for line in [
        "AND,((DOMAIN,foo.test),(NETWORK,TCP),(NETWORK,UDP)),REJECT",
        "AND,((DOMAIN,foo.test),(DST-PORT,443),(DST-PORT,80)),REJECT",
        "AND,((DOMAIN,foo.test),(NETWORK,TCP),REJECT",
        "AND,((DOMAIN,foo.test),(NETWORK,TCP))),REJECT",
        "AND,((DOMAIN,foo.test),(NETWORK,TCP),(DST-PORT,443),(NETWORK,UDP)),REJECT",
        "AND,((DOMAIN,foo.test),(UID,100)),REJECT",
        "AND,((DOMAIN,foo.test),(PROCESS-NAME,app)),REJECT",
        "AND,((DOMAIN,foo.test),(DST-PORT,0)),REJECT",
        "AND,((DOMAIN,foo.test),(DST-PORT,65536)),REJECT",
        "AND,((DOMAIN,foo.test),(DST-PORT,443-80)),REJECT",
        "AND,((DOMAIN,foo.test),(NETWORK,SCTP)),REJECT",
        "AND,((DOMAIN,foo.test),(NETWORK,TCP)),unknown",
        "AND,((DOMAIN,),(NETWORK,TCP)),REJECT",
        "AND,((DOMAIN-KEYWORD,fo(o),(NETWORK,TCP)),REJECT",
        "OR,((DOMAIN,foo.test),(NETWORK,SCTP)),REJECT",
        "AND,((IP-CIDR,127.0.0.0/8),(NETWORK,TCP)),REJECT",
    ] {
        assert_eq!(
            Policy::compile(&format!("{line}\nMATCH,DIRECT")).err(),
            Some(InvalidLine(1)),
            "{line}"
        );
    }
}

#[test]
fn generated_literal_network_conjunctions_share_prefix_and_first_match_semantics() {
    use weave_core::Network::{Tcp, Udp};
    let policy = Policy::compile(
        "IP-CIDR,192.0.2.1/32,DIRECT,no-resolve
        AND,((IP-CIDR,192.0.2.99/24,no-resolve),(DST-PORT,443),(NETWORK,TCP)),REJECT
        AND,((IP-CIDR6,2001:db8::1/32,no-resolve),(NETWORK,UDP)),REJECT
        AND,((IP-CIDR,0.0.0.0/0,no-resolve),(DST-PORT,53)),REJECT
        AND,((IP-CIDR6,::/0,no-resolve),(DST-PORT,853)),REJECT
        AND,((IP-CIDR6,::1/128,no-resolve),(NETWORK,TCP)),REJECT
        AND,((IP-CIDR,203.0.113.7/32,no-resolve),(NETWORK,UDP)),REJECT
        DST-PORT,8000,REJECT
        AND,((IP-CIDR,198.51.100.0/24,no-resolve),(DST-PORT,8000)),DIRECT
        MATCH,DIRECT",
    )
    .unwrap();
    for (host, port, protocol, expected) in [
        ("192.0.2.1", 443, Tcp, "DIRECT"),
        ("192.0.2.0", 443, Tcp, "REJECT"),
        ("192.0.2.255", 443, Tcp, "REJECT"),
        ("192.0.3.0", 443, Tcp, "DIRECT"),
        ("192.0.2.2", 443, Udp, "DIRECT"),
        ("192.0.2.2", 444, Tcp, "DIRECT"),
        ("2001:db8::1", 443, Udp, "REJECT"),
        ("2001:db9::1", 443, Udp, "DIRECT"),
        ("2001:db8::1", 443, Tcp, "DIRECT"),
        ("127.0.0.1", 53, Udp, "REJECT"),
        ("::1", 53, Udp, "DIRECT"),
        ("::2", 853, Tcp, "REJECT"),
        ("127.0.0.1", 853, Tcp, "DIRECT"),
        ("::1", 443, Tcp, "REJECT"),
        ("::2", 443, Tcp, "DIRECT"),
        ("203.0.113.7", 443, Udp, "REJECT"),
        ("203.0.113.8", 443, Udp, "DIRECT"),
        ("203.0.113.7", 443, Tcp, "DIRECT"),
        ("198.51.100.1", 8000, Tcp, "REJECT"),
        ("n.example.test", 53, Udp, "DIRECT"),
        ("n.example.test", 853, Tcp, "DIRECT"),
    ] {
        assert_eq!(
            policy.route_network(host, port, protocol),
            Some(expected),
            "{host}:{port} {protocol:?}"
        );
    }
}

#[test]
fn literal_network_conjunctions_reject_resolution_or_wrong_family() {
    for line in [
        "AND,((IP-CIDR,192.0.2.0/24),(DST-PORT,443)),REJECT",
        "AND,((IP-CIDR,192.0.2.0/24,resolve),(DST-PORT,443)),REJECT",
        "AND,((IP-CIDR,192.0.2.0/33,no-resolve),(NETWORK,TCP)),REJECT",
        "AND,((IP-CIDR6,::1/129,no-resolve),(NETWORK,TCP)),REJECT",
        "AND,((IP-CIDR,::1/32,no-resolve),(NETWORK,TCP)),REJECT",
        "AND,((IP-CIDR6,192.0.2.0/32,no-resolve),(NETWORK,TCP)),REJECT",
        "AND,((IP-CIDR,host.test/24,no-resolve),(NETWORK,TCP)),REJECT",
        "AND,((IP-CIDR,192.0.2.0/24,no-resolve),(NETWORK,TCP),(NETWORK,UDP)),REJECT",
        "AND,((IP-CIDR,192.0.2.0/24,no-resolve),(DST-PORT,0)),REJECT",
        "AND,((IP-CIDR,192.0.2.0/24,no-resolve),(DST-PORT,443)),missing",
    ] {
        assert_eq!(
            Policy::compile(&format!("{line}\nMATCH,DIRECT")).err(),
            Some(InvalidLine(1)),
            "{line}"
        );
    }
}

#[test]
fn indexed_conjunction_buckets_preserve_linear_first_match_oracle() {
    use weave_core::Network::{Tcp, Udp};
    let common = "SELECT,choice,DIRECT,REJECT
        DOMAIN,primitive.test,REJECT
        AND,((DOMAIN,primitive.test),(NETWORK,TCP)),DIRECT
        AND,((DOMAIN-SUFFIX,local.test),(NETWORK,UDP)),REJECT
        AND,((DOMAIN,child.local.test),(NETWORK,UDP)),DIRECT
        AND,((DOMAIN,child.local.test),(DST-PORT,443),(NETWORK,TCP)),choice
        AND,((DOMAIN,child.local.test),(DST-PORT,443),(NETWORK,TCP)),REJECT
        AND,((DOMAIN-KEYWORD,frag),(NETWORK,UDP)),REJECT
        AND,((DOMAIN,frag.test),(NETWORK,UDP)),DIRECT
        AND,((IP-CIDR,192.0.2.0/24,no-resolve),(NETWORK,UDP)),REJECT
        AND,((IP-CIDR,192.0.2.7/32,no-resolve),(NETWORK,UDP)),DIRECT
        AND,((IP-CIDR,192.0.2.7/32,no-resolve),(DST-PORT,443),(NETWORK,TCP)),choice
        AND,((IP-CIDR,192.0.2.7/32,no-resolve),(DST-PORT,443),(NETWORK,TCP)),REJECT
        AND,((IP-CIDR6,2001:db8::/32,no-resolve),(NETWORK,UDP)),REJECT
        AND,((IP-CIDR6,2001:db8::7/128,no-resolve),(NETWORK,UDP)),DIRECT
        DST-PORT,8000,REJECT
        AND,((DOMAIN,late.test),(DST-PORT,8000)),DIRECT";
    let mut linear = Policy::compile(&format!("{common}\nMATCH,DIRECT")).unwrap();
    let mut large = format!("{common}\n");
    for n in 0..300 {
        large.push_str(&format!(
            "AND,((DOMAIN,filler{n}.test),(NETWORK,TCP)),REJECT\n"
        ));
    }
    large.push_str("MATCH,DIRECT");
    let mut indexed = Policy::compile(&large).unwrap();
    for selected in ["DIRECT", "REJECT"] {
        linear.select("choice", selected).unwrap();
        indexed.select("choice", selected).unwrap();
        for host in [
            "primitive.test",
            "child.local.test",
            "other.local.test",
            "notlocal.test",
            "frag.test",
            "late.test",
            "192.0.2.7",
            "192.0.2.8",
            "192.0.3.7",
            "2001:db8::7",
            "2001:db8::8",
            "2001:db9::7",
            "unknown.test",
        ] {
            for protocol in [Tcp, Udp] {
                for port in [1, 53, 442, 443, 444, 8000, 65535] {
                    assert_eq!(
                        indexed.route_network(host, port, protocol),
                        linear.route_network(host, port, protocol),
                        "{host}:{port} {protocol:?} {selected}"
                    );
                }
            }
        }
    }
    assert_eq!(
        indexed.route_network("filler299.test", 443, Tcp),
        Some("REJECT")
    );
    assert_eq!(
        indexed.route_network("filler299.test", 443, Udp),
        Some("DIRECT")
    );
}

#[test]
fn normalized_port_union_preserves_first_hit_and_transport() {
    use weave_core::Network::{Tcp, Udp};
    let p = Policy::compile(
        "AND,((NETWORK,UDP),(DST-PORT,443/442/444/444)),REJECT
        DST-PORT,443/80/443,DIRECT
        DST-PORT,80/443,REJECT
        AND,((DOMAIN,late.test),(DST-PORT,443/442-444)),REJECT
        MATCH,DIRECT",
    )
    .unwrap();
    for port in [442, 443, 444] {
        assert_eq!(p.route_network("name.test", port, Udp), Some("REJECT"));
    }
    assert_eq!(p.route_network("name.test", 443, Tcp), Some("DIRECT"));
    assert_eq!(p.route_network("late.test", 443, Tcp), Some("DIRECT"));
    assert_eq!(p.route_network("late.test", 444, Tcp), Some("REJECT"));
    assert_eq!(p.route_network("late.test", 445, Tcp), Some("DIRECT"));
}

#[test]
fn explicit_clash_domain_patterns_preserve_exact_membership() {
    // Pinned Mihomo Clash syntax: a bare name is exact, *. is one label,
    // . is all strict descendants, and +. includes the name itself.
    for (pattern, wanted) in [
        ("example.test", [true, false, false, false]),
        ("*.example.test", [false, true, false, false]),
        (".example.test", [false, true, true, false]),
        ("+.example.test", [true, true, true, false]),
    ] {
        let p = Policy::compile(&format!("CLASH-DOMAIN,{pattern},REJECT\nMATCH,DIRECT")).unwrap();
        for (host, expected) in [
            "example.test",
            "a.example.test",
            "a.b.example.test",
            "notexample.test",
        ]
        .into_iter()
        .zip(wanted)
        {
            assert_eq!(
                p.route(host, 443),
                Some(if expected { "REJECT" } else { "DIRECT" }),
                "{pattern} {host}"
            );
        }
    }
}

#[test]
fn clash_pattern_lowering_keeps_source_order_and_legacy_suffix() {
    let p = Policy::compile(
        "DOMAIN,allow.example.test,DIRECT
        CLASH-DOMAIN,*.example.test,REJECT
        CLASH-DOMAIN,.strict.test,REJECT
        DOMAIN,special.strict.test,DIRECT
        CLASH-DOMAIN,+.both.test,REJECT
        DOMAIN-SUFFIX,legacy.test,REJECT
        DST-PORT,80,REJECT
        MATCH,DIRECT",
    )
    .unwrap();
    for (host, port, expected) in [
        ("allow.example.test", 443, "DIRECT"),
        ("a.example.test", 443, "REJECT"),
        ("A.EXAMPLE.TEST.", 443, "REJECT"),
        ("a.b.example.test", 443, "DIRECT"),
        ("example.test", 443, "DIRECT"),
        ("special.strict.test", 443, "REJECT"),
        ("a.b.strict.test", 443, "REJECT"),
        ("strict.test", 443, "DIRECT"),
        ("both.test", 443, "REJECT"),
        ("a.b.both.test", 443, "REJECT"),
        ("legacy.test", 443, "REJECT"),
        ("a.b.legacy.test", 443, "REJECT"),
        ("a.b.example.test", 80, "REJECT"),
        ("192.0.2.1", 443, "DIRECT"),
    ] {
        assert_eq!(p.route(host, port), Some(expected), "{host}:{port}");
    }
}

#[test]
fn unsupported_clash_domain_pattern_is_not_silently_widened() {
    for pattern in [
        "",
        "*",
        "*.",
        "+.",
        ".",
        "example.test.",
        "*.example.test.",
        "a.*.test",
        "*a.example.test",
        "..example.test",
        "127.0.0.1",
        "*.127.0.0.1",
        "bad label.test",
    ] {
        assert_eq!(
            Policy::compile(&format!("CLASH-DOMAIN,{pattern},REJECT\nMATCH,DIRECT")).err(),
            Some(InvalidLine(1)),
            "{pattern}"
        );
    }
}

#[test]
fn detached_checked_manual_selection_snapshot() {
    use weave_core::Network;
    let config = "SELECT,main,child,REJECT\nSELECT,child,leaf,REJECT\nSELECT,leaf,REJECT,DIRECT\nDOMAIN,fixed.test,DIRECT\nNETWORK,UDP,child\nMATCH,main";
    let original = Policy::compile(config).unwrap();
    for main in ["child", "REJECT"] {
        for child in ["leaf", "REJECT"] {
            for leaf in ["DIRECT", "REJECT"] {
                let batch = [("main", main), ("child", child), ("leaf", leaf)];
                let mut sequential = Policy::compile(config).unwrap();
                let mut changed = false;
                for (group, member) in batch {
                    changed |= sequential.select(group, member).unwrap();
                }
                for order in [
                    [0, 1, 2],
                    [0, 2, 1],
                    [1, 0, 2],
                    [1, 2, 0],
                    [2, 0, 1],
                    [2, 1, 0],
                ] {
                    let ordered = order.map(|i| batch[i]);
                    let result = original.with_checked_selections(&ordered).unwrap();
                    assert_eq!(result.is_some(), changed);
                    for group in ["main", "child", "leaf"] {
                        let actual = match &result {
                            Some(staged) => staged.selected(group),
                            None => original.selected(group),
                        };
                        assert_eq!(actual, sequential.selected(group));
                    }
                    for host in ["fixed.test", "other.test", "192.0.2.1", "2001:db8::1"] {
                        for network in [Network::Tcp, Network::Udp] {
                            let actual = match &result {
                                Some(staged) => staged.route_network(host, 443, network),
                                None => original.route_network(host, 443, network),
                            };
                            assert_eq!(actual, sequential.route_network(host, 443, network));
                        }
                    }
                    if let Some(staged) = result {
                        assert!(staged.with_checked_selections(&ordered).unwrap().is_none());
                    } else {
                        assert!(original
                            .with_checked_selections(&ordered)
                            .unwrap()
                            .is_none());
                    }
                }
            }
        }
    }
    assert_eq!(original.selected("main"), Some("child"));
    assert_eq!(original.selected("child"), Some("leaf"));
    assert_eq!(original.selected("leaf"), Some("REJECT"));
    assert_eq!(original.route("other.test", 443), Some("REJECT"));
}

#[test]
fn detached_checked_manual_selection_refusals_are_atomic() {
    use weave_core::{InvalidSelection, SelectionBatchError, MAX_SELECTION_BATCH};
    let original =
        Policy::compile("SELECT,main,child,REJECT\nSELECT,child,REJECT,DIRECT\nMATCH,main")
            .unwrap();
    let assert_error = |batch: &[(&str, &str)], expected| {
        assert_eq!(
            original.with_checked_selections(batch).err(),
            Some(expected)
        );
        assert_eq!(original.selected("main"), Some("child"));
        assert_eq!(original.selected("child"), Some("REJECT"));
        assert_eq!(original.route("fixed.test", 443), Some("REJECT"));
    };
    assert_error(
        &[("child", "DIRECT"), ("missing", "DIRECT")],
        SelectionBatchError::Invalid {
            index: 2,
            reason: InvalidSelection::Group,
        },
    );
    assert_error(
        &[("child", "DIRECT"), ("main", "DIRECT")],
        SelectionBatchError::Invalid {
            index: 2,
            reason: InvalidSelection::Member,
        },
    );
    assert_error(
        &[("child", "DIRECT"), ("child", "DIRECT")],
        SelectionBatchError::Duplicate(2),
    );
    assert_error(
        &[("child", "REJECT"), ("child", "DIRECT")],
        SelectionBatchError::Duplicate(2),
    );
    assert_error(
        &[("child", "DIRECT"), (&"x".repeat(2049), "REJECT")],
        SelectionBatchError::TooLong(2),
    );
    assert_error(
        &[("child", "DIRECT"); MAX_SELECTION_BATCH + 1],
        SelectionBatchError::TooMany,
    );
    assert!(original.with_checked_selections(&[]).unwrap().is_none());
    let mut config = String::new();
    let names: Vec<_> = (0..MAX_SELECTION_BATCH).map(|i| format!("g{i}")).collect();
    for name in &names {
        config.push_str(&format!("SELECT,{name},REJECT,DIRECT\n"));
    }
    config.push_str("MATCH,g0");
    let original = Policy::compile(&config).unwrap();
    let batch: Vec<_> = names.iter().map(|name| (name.as_str(), "DIRECT")).collect();
    let staged = original.with_checked_selections(&batch).unwrap().unwrap();
    assert!(names
        .iter()
        .all(|name| staged.selected(name) == Some("DIRECT")));
    assert!(names
        .iter()
        .all(|name| original.selected(name) == Some("REJECT")));
}

#[test]
fn product_port_and_transport_repeated_base_conditions() {
    use weave_core::Network;
    let cases = [
        (
            "AND,((DST-PORT,1-100/300-500),(DST-PORT,50-400),(NETWORK,UDP)),REJECT",
            "AND,((NETWORK,UDP),(DST-PORT,50-100/300-400)),REJECT",
        ),
        (
            "AND,((NETWORK,UDP),(DST-PORT,1/443/65535),(NETWORK,UDP)),REJECT",
            "AND,((NETWORK,UDP),(DST-PORT,1/443/65535)),REJECT",
        ),
        ("AND,((DST-PORT,1-2),(DST-PORT,65535)),REJECT", ""),
        (
            "AND,((NETWORK,TCP),(DST-PORT,443),(NETWORK,UDP)),REJECT",
            "",
        ),
        (
            "AND,((NETWORK,UDP),(NETWORK,UDP)),REJECT",
            "NETWORK,UDP,REJECT",
        ),
        (
            "AND,((DST-PORT,1/65535),(DST-PORT,1/65535)),REJECT",
            "DST-PORT,1/65535,REJECT",
        ),
    ];
    for (actual, reference) in cases {
        let prefix = "DOMAIN,first.test,DIRECT\n";
        let suffix = "\nDST-PORT,443,DIRECT\nMATCH,DIRECT";
        let candidate = Policy::compile(&format!("{prefix}{actual}{suffix}")).unwrap();
        let reference = Policy::compile(&format!("{prefix}{reference}{suffix}")).unwrap();
        for network in [Network::Tcp, Network::Udp] {
            for port in 1..=u16::MAX {
                assert_eq!(
                    candidate.route_network("other.test", port, network),
                    reference.route_network("other.test", port, network)
                );
            }
            assert_eq!(
                candidate.route_network("first.test", 443, network),
                Some("DIRECT")
            );
        }
    }
}

#[test]
fn port_transport_conflict_does_not_hide_malformed_operands() {
    for bad in [
        "AND,((NETWORK,TCP),(NETWORK,UDP),(DST-PORT,0)),REJECT",
        "AND,((DST-PORT,1),(DST-PORT,2),(NETWORK,SCTP)),REJECT",
        "AND,((DST-PORT,1),(DST-PORT,2),(DST-PORT,3)),REJECT",
        "AND,((NETWORK,TCP),(NETWORK,UDP),(NETWORK,TCP)),REJECT",
        "AND,((NETWORK,TCP),(NETWORK,UDP),(DOMAIN,example.test)),REJECT",
        "AND,((NETWORK,TCP),(NETWORK,UDP)),missing",
        "AND,((DST-PORT,1),(DST-PORT,2))),REJECT",
        "AND,((NETWORK,TCP),(NETWORK,UDP),REJECT",
    ] {
        assert!(Policy::compile(&format!("{bad}\nMATCH,DIRECT")).is_err());
    }
}

#[test]
fn generated_fixed_width_domain_pattern() {
    use weave_core::Network;
    let policy = Policy::compile(
        r"DOMAIN,cdn0.example.com,DIRECT
DOMAIN-REGEX,^cdn[0-9]\.example\.com$,REJECT
DOMAIN-SUFFIX,example.com,DIRECT
DOMAIN-REGEX,^[a-z][a-z0-9]-[0-9]\.test$,REJECT
DOMAIN-KEYWORD,test,DIRECT
MATCH,DIRECT",
    )
    .unwrap();
    for network in [Network::Tcp, Network::Udp] {
        for i in 0..=9 {
            let host = format!("cdn{i}.example.com");
            let expected = if i == 0 { "DIRECT" } else { "REJECT" };
            assert_eq!(policy.route_network(&host, 443, network), Some(expected));
        }
        for host in ["a0-1.test", "az-9.test", "A9-3.TEST", "CDN7.EXAMPLE.COM"] {
            assert_eq!(policy.route_network(host, 443, network), Some("REJECT"));
        }
        for host in [
            "cdnx.example.com",
            "cdn10.example.com",
            "a.cdn7.example.com",
            "cdn7.example.net",
            "a0-1.test.other",
            "00-1.test",
            "a_-1.test",
            "a0-x.test",
            "192.0.2.1",
            "2001:db8::1",
        ] {
            assert_eq!(policy.route_network(host, 443, network), Some("DIRECT"));
        }
    }
    let prior_keyword = Policy::compile(
        r"DOMAIN-KEYWORD,cdn,DIRECT
DOMAIN-REGEX,^cdn[0-9]\.example\.com$,REJECT
MATCH,REJECT",
    )
    .unwrap();
    assert_eq!(prior_keyword.route("cdn9.example.com", 443), Some("DIRECT"));
    let prior_port = Policy::compile(
        r"DST-PORT,443,DIRECT
DOMAIN-REGEX,^cdn[0-9]\.example\.com$,REJECT
MATCH,REJECT",
    )
    .unwrap();
    assert_eq!(prior_port.route("cdn9.example.com", 443), Some("DIRECT"));
    assert_eq!(prior_port.route("cdn9.example.com", 80), Some("REJECT"));
}

#[test]
fn fixed_width_pattern_bounds_and_refusals() {
    let left = "a".repeat(62);
    let right = "b".repeat(62);
    let pattern = format!(r"^{left}\.{right}$");
    assert_eq!(pattern.len(), 128);
    let policy = Policy::compile(&format!("DOMAIN-REGEX,{pattern},REJECT\nMATCH,DIRECT")).unwrap();
    assert_eq!(policy.route(&format!("{left}.{right}"), 1), Some("REJECT"));
    for bad in [
        r"^.*$",
        r"^a+\.com$",
        r"^a{1}\.com$",
        r"^a\.com|b\.com$",
        r"^(a)\.com$",
        r"^a[0-8]\.com$",
        r"^a[A-Z]\.com$",
        r"^a\d\.com$",
        r"^a.com$",
        r"^a\.com",
        r"a\.com$",
        r"^a$",
        r"^\.com$",
        r"^a\.$",
        r"^a\.\.com$",
        r"^A\.com$",
        r"^a_\.com$",
        r"^a\.cöm$",
    ] {
        assert!(Policy::compile(&format!("DOMAIN-REGEX,{bad},REJECT\nMATCH,DIRECT")).is_err());
    }
    let too_long = format!(r"^a{left}\.{right}$");
    assert_eq!(too_long.len(), 129);
    let wide_label = format!(r"^{}\.com$", "a".repeat(64));
    for bad in [too_long, wide_label] {
        assert!(Policy::compile(&format!("DOMAIN-REGEX,{bad},REJECT\nMATCH,DIRECT")).is_err());
    }
}

#[test]
fn exact_generated_bounded_boolean_expression() {
    use weave_core::Network;
    let text = "AND,((AND,((OR,((AND,((DOMAIN-SUFFIX,example.test),(NOT,((DOMAIN,example.test))))),(DOMAIN,api.test))),(NETWORK,TCP))),(DST-PORT,443))";
    let policy = Policy::compile(&format!(
        "DOMAIN,first.example.test,DIRECT\n{text},REJECT\nMATCH,DIRECT"
    ))
    .unwrap();
    for host in [
        "example.test",
        "a.example.test",
        "a.b.example.test",
        "api.test",
        "first.example.test",
        "fakeexample.test",
        "api.test.other",
        "other.test",
        "192.0.2.1",
        "2001:db8::1",
    ] {
        for network in [Network::Tcp, Network::Udp] {
            for port in [1, 442, 443, 444, 65535] {
                let matches = host != "first.example.test"
                    && (host.ends_with(".example.test") || host == "api.test")
                    && network == Network::Tcp
                    && port == 443;
                assert_eq!(
                    policy.route_network(host, port, network),
                    Some(if matches { "REJECT" } else { "DIRECT" }),
                    "{host}:{port} {network:?}"
                );
            }
        }
    }
    let negated =
        Policy::compile("NOT,((DOMAIN-SUFFIX,example.com)),REJECT\nMATCH,DIRECT").unwrap();
    assert_eq!(negated.route("other.test", 1), Some("REJECT"));
    assert_eq!(negated.route("a.example.com", 1), Some("DIRECT"));
    let either =
        Policy::compile("OR,((DST-PORT,8000-9000),(NETWORK,UDP)),REJECT\nMATCH,DIRECT").unwrap();
    for network in [Network::Tcp, Network::Udp] {
        for port in 1..=u16::MAX {
            let expected = (8000..=9000).contains(&port) || network == Network::Udp;
            assert_eq!(
                either.route_network("other.test", port, network),
                Some(if expected { "REJECT" } else { "DIRECT" })
            );
        }
    }
    let pattern = Policy::compile(
        r"OR,((DOMAIN-REGEX,^cdn[0-9]\.example\.com$),(DOMAIN,api.test)),REJECT
MATCH,DIRECT",
    )
    .unwrap();
    assert_eq!(pattern.route("cdn7.example.com", 1), Some("REJECT"));
    assert_eq!(pattern.route("cdnx.example.com", 1), Some("DIRECT"));
    assert_eq!(pattern.route("api.test", 1), Some("REJECT"));
}

#[test]
fn generated_boolean_expression_refuses_out_of_scope() {
    for bad in [
        "OR,((DOMAIN,a.test),(NETWORK,TCP),(DOMAIN,b.test))",
        "NOT,((DOMAIN,a.test),(DOMAIN,b.test))",
        "OR,((DOMAIN,a.test))",
        "OR,((DOMAIN,a.test),(PROCESS-NAME,client))",
        "OR,((DOMAIN,a.test),(IP-CIDR,192.0.2.0/24,no-resolve))",
        "OR,((DOMAIN,a.test),(DOMAIN,b.test)))",
        "OR,((DOMAIN,a.test),(DOMAIN,b.test)",
        "NOT,((DOMAIN,a.test)))",
        "OR,((DOMAIN,a.test),(DST-PORT,0))",
        "OR,((DOMAIN,a.test),(DST-PORT,9-1))",
        "OR,((DOMAIN,a.test),(DST-PORT,1/2))",
        "OR,((DOMAIN,a.test),(DOMAIN-REGEX,^.*$))",
        "OR,((DOMAIN,A.test),(DOMAIN,b.test))",
        "AND,((NETWORK,TCP),(DOMAIN,a.test),(DST-PORT,443))",
        "AND,((NETWORK,TCP),(DST-PORT,443),(DOMAIN,a.test))",
    ] {
        assert!(Policy::compile(&format!("{bad},REJECT\nMATCH,DIRECT")).is_err());
    }
    let mut deep = "DOMAIN,a.test".to_owned();
    for _ in 0..33 {
        deep = format!("NOT,(({deep}))");
    }
    assert!(Policy::compile(&format!("{deep},REJECT\nMATCH,DIRECT")).is_err());
}

#[test]
fn exact_positive_or_union_preserves_line_order_and_mixed_fallback() {
    use weave_core::Network;
    let candidate = Policy::compile(
        "DOMAIN,prior.test,DIRECT\n\
         OR,((OR,((DOMAIN,prior.test),(DOMAIN,a.test))),(DOMAIN,b.test)),REJECT\n\
         OR,((DOMAIN,a.test),(DOMAIN,b.test)),DIRECT\n\
         OR,((DOMAIN,c.test),(DOMAIN,c.test)),REJECT\n\
         DOMAIN,b.test,DIRECT\n\
         OR,((DOMAIN,d.test),(NETWORK,UDP)),REJECT\n\
         AND,((DOMAIN,e.test),(NOT,((DOMAIN,e.test))))),REJECT\n\
         MATCH,DIRECT",
    );
    // The malformed extra closing parenthesis must not be rescued by indexing.
    assert!(candidate.is_err());
    let candidate = Policy::compile(
        "DOMAIN,prior.test,DIRECT\n\
         OR,((OR,((DOMAIN,prior.test),(DOMAIN,a.test))),(DOMAIN,b.test)),REJECT\n\
         OR,((DOMAIN,a.test),(DOMAIN,b.test)),DIRECT\n\
         OR,((DOMAIN,c.test),(DOMAIN,c.test)),REJECT\n\
         DOMAIN,b.test,DIRECT\n\
         OR,((DOMAIN,d.test),(NETWORK,UDP)),REJECT\n\
         AND,((DOMAIN,e.test),(NOT,((DOMAIN,e.test)))),REJECT\n\
         MATCH,DIRECT",
    )
    .unwrap();
    let reference = Policy::compile(
        "DOMAIN,prior.test,DIRECT\n\
         DOMAIN,prior.test,REJECT\nDOMAIN,a.test,REJECT\nDOMAIN,b.test,REJECT\n\
         DOMAIN,a.test,DIRECT\nDOMAIN,b.test,DIRECT\n\
         DOMAIN,c.test,REJECT\nDOMAIN,c.test,REJECT\n\
         DOMAIN,b.test,DIRECT\nDOMAIN,d.test,REJECT\nNETWORK,UDP,REJECT\n\
         MATCH,DIRECT",
    )
    .unwrap();
    for network in [Network::Tcp, Network::Udp] {
        for host in [
            "prior.test",
            "a.test",
            "b.test",
            "c.test",
            "d.test",
            "e.test",
            "unknown.test",
            "a.test.other",
            "192.0.2.1",
        ] {
            for port in [1, 443, 65535] {
                assert_eq!(
                    candidate.route_network(host, port, network),
                    reference.route_network(host, port, network)
                );
            }
        }
    }
    for bad in [
        "OR,((DOMAIN,a.test),(DOMAIN,invalid))",
        "OR,((DOMAIN,a.test),(DOMAIN,b.test)))",
        "OR,((DOMAIN,a.test),(DOMAIN,b.test),(DOMAIN,c.test))",
    ] {
        assert!(Policy::compile(&format!("{bad},REJECT\nMATCH,DIRECT")).is_err());
    }
}

#[test]
fn mixed_logical_candidate_filter_preserves_linear_oracle() {
    use weave_core::Network;
    let source = "OR,((DOMAIN,fallback.test),(NETWORK,UDP)),REJECT\n\
                  AND,((OR,((DOMAIN,overlap.test),(DOMAIN,a.test))),(NETWORK,TCP)),REJECT\n\
                  AND,((DOMAIN,guard.test),(NOT,((DOMAIN,blocked.test)))),REJECT\n\
                  OR,((AND,((DOMAIN,b.test),(NETWORK,TCP))),(AND,((DOMAIN,c.test),(DST-PORT,53)))),REJECT\n\
                  AND,((OR,((DOMAIN,duplicate.test),(DOMAIN,duplicate.test))),(NETWORK,TCP)),REJECT\n\
                  AND,((DOMAIN,conflict.test),(DOMAIN,other.test)),REJECT\n\
                  AND,((NOT,((DOMAIN-SUFFIX,skip.test))),(DST-PORT,53)),REJECT\n\
                  AND,((OR,((DOMAIN,overlap.test),(DOMAIN,later.test))),(NETWORK,TCP)),DIRECT\n";
    let plain = Policy::compile(&format!("{source}MATCH,DIRECT")).unwrap();
    let mut large = source.to_owned();
    for i in 0..256 {
        large.push_str(&format!(
            "AND,((OR,((DOMAIN,filler{i}.test),(DOMAIN,extra{i}.test))),(NETWORK,TCP)),REJECT\n"
        ));
    }
    large.push_str("MATCH,DIRECT");
    let indexed = Policy::compile(&large).unwrap();
    for host in [
        "fallback.test",
        "overlap.test",
        "a.test",
        "b.test",
        "c.test",
        "guard.test",
        "blocked.test",
        "duplicate.test",
        "conflict.test",
        "other.test",
        "skip.test",
        "sub.skip.test",
        "later.test",
        "miss.test",
        "192.0.2.1",
        "2001:db8::1",
    ] {
        for network in [Network::Tcp, Network::Udp] {
            for port in [1, 53, 443, 65535] {
                assert_eq!(
                    indexed.route_network(host, port, network),
                    plain.route_network(host, port, network),
                    "{host}:{port} {network:?}"
                );
            }
        }
    }
    for host in ["filler0.test", "extra255.test"] {
        assert_eq!(indexed.route(host, 443), Some("REJECT"));
    }
    assert_eq!(indexed.route("overlap.test", 443), Some("REJECT"));
    assert_eq!(indexed.route("miss.test", 443), Some("DIRECT"));
    assert_eq!(indexed.route("guard.test", 443), Some("REJECT"));
    assert_eq!(indexed.route("conflict.test", 443), Some("DIRECT"));
}
