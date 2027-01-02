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
