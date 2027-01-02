use weave_core::{
    check_host_frame, check_host_frame_v2, HostFrameError, InvalidLine, MaterializedError, Policy,
    MAX_HOST_FRAME,
};

fn frame(policy: &[u8], sets: &[(u8, &str, &[&str])]) -> Vec<u8> {
    let mut out = b"WCP1".to_vec();
    out.extend_from_slice(&(policy.len() as u32).to_le_bytes());
    out.extend_from_slice(policy);
    out.extend_from_slice(&(sets.len() as u16).to_le_bytes());
    for (kind, name, entries) in sets {
        out.push(*kind);
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
        out.extend_from_slice(name.as_bytes());
        for e in *entries {
            out.extend_from_slice(&(e.len() as u16).to_le_bytes());
            out.extend_from_slice(e.as_bytes());
        }
    }
    out
}

#[test]
fn admission_and_legacy_separation() {
    let sets: &[(u8, &str, &[&str])] = &[
        (
            0,
            "d",
            &["exact.test", "*.one.test", ".strict.test", "+.wide.test"],
        ),
        (1, "i", &["192.0.2.0/24", "2001:db8::/32"]),
    ];
    assert_eq!(check_host_frame(&frame(b"MATCH,DIRECT", &[]), None), Ok(()));
    let source = "RULE-SET,d,DIRECT\nRULE-SET,i,REJECT,no-resolve\nMATCH,DIRECT";
    assert_eq!(
        check_host_frame(&frame(source.as_bytes(), sets), None),
        Ok(())
    );
    assert!(Policy::compile(source).is_err());
    for source in [
        "RULE-SET,missing,DIRECT",
        "RULE-SET,d,DIRECT,no-resolve",
        "RULE-SET,i,DIRECT",
        "RULE-SET,d,missing",
        "RULE-SET,d,DIRECT,resolve",
    ] {
        let text = format!("{source}\nMATCH,REJECT");
        assert_eq!(
            check_host_frame(&frame(text.as_bytes(), sets), None),
            Err(HostFrameError::Materialized(MaterializedError::Policy(
                InvalidLine(1)
            )))
        );
    }
    for (kind, value) in [(0, "a.*.test"), (1, "host.test/24"), (1, "192.0.2.1/33")] {
        assert_eq!(
            check_host_frame(&frame(b"MATCH,DIRECT", &[(kind, "d", &[value])]), None),
            Err(HostFrameError::Materialized(
                MaterializedError::InvalidEntry { set: 1, entry: 1 }
            ))
        );
    }
}

#[test]
fn malformed_and_truncation() {
    let good = frame(b"RULE-SET,d,DIRECT\nMATCH,REJECT", &[(0, "d", &["a.test"])]);
    for n in 0..good.len() {
        assert!(check_host_frame(&good[..n], None).is_err(), "prefix {n}");
    }
    let mut trailing = good.clone();
    trailing.push(0);
    assert_eq!(
        check_host_frame(&trailing, None),
        Err(HostFrameError::Malformed)
    );
    let mut version = good.clone();
    version[3] = b'2';
    assert_eq!(
        check_host_frame(&version, None),
        Err(HostFrameError::Malformed)
    );
    assert_eq!(
        check_host_frame(&frame(&[0xff], &[]), None),
        Err(HostFrameError::Malformed)
    );
    for sets in [
        vec![(2, "d", &["a.test"][..])],
        vec![(0, "a/b", &["a.test"][..])],
        vec![(0, "", &["a.test"][..])],
        vec![(0, "d", &[][..])],
        vec![(0, "d", &[""][..])],
        vec![(0, "d", &["a.test"][..]), (1, "d", &["192.0.2.0/24"][..])],
    ] {
        assert_eq!(
            check_host_frame(&frame(b"MATCH,DIRECT", &sets), None),
            Err(HostFrameError::Malformed)
        );
    }
    let mut utf8 = good;
    *utf8.last_mut().unwrap() = 0xff;
    assert_eq!(
        check_host_frame(&utf8, None),
        Err(HostFrameError::Malformed)
    );
}

#[test]
fn bounded_frame_and_declarations() {
    assert_eq!(
        check_host_frame(&vec![0; MAX_HOST_FRAME + 1], None),
        Err(HostFrameError::Budget)
    );
    let mut declared = b"WCP1".to_vec();
    declared.extend_from_slice(&u32::MAX.to_le_bytes());
    assert_eq!(
        check_host_frame(&declared, None),
        Err(HostFrameError::Budget)
    );
    let mut too_many = frame(b"MATCH,DIRECT", &[]);
    let n = too_many.len();
    too_many[n - 2..].copy_from_slice(&33u16.to_le_bytes());
    assert_eq!(
        check_host_frame(&too_many, None),
        Err(HostFrameError::Budget)
    );
    let entries = vec!["a.test"; 100_001];
    assert_eq!(
        check_host_frame(&frame(b"MATCH,DIRECT", &[(0, "d", &entries)]), None),
        Err(HostFrameError::Budget)
    );
    let entries = vec!["a.test"; 100_000];
    assert_eq!(
        check_host_frame(
            &frame(
                b"MATCH,DIRECT",
                &[
                    (0, "a", &entries),
                    (0, "b", &entries),
                    (0, "c", &entries[..1])
                ]
            ),
            None
        ),
        Err(HostFrameError::Budget)
    );
    let line = "a".repeat(300);
    let entries = vec![line.as_str(); 28_000];
    assert_eq!(
        check_host_frame(&frame(b"MATCH,DIRECT", &[(0, "a", &entries)]), None),
        Err(HostFrameError::Budget)
    );
}

fn frame_v2(policy: &[u8], sets: &[(u8, &str, &[&str])]) -> Vec<u8> {
    let mut out = frame(policy, sets);
    out[3] = b'2';
    out
}

#[test]
fn version_two_mixed_lowering_and_refusal() {
    let sets: &[(u8, &str, &[&str])] = &[
        (0, "d", &["*.local.test"]),
        (1, "i", &["192.0.2.0/24"]),
        (
            2,
            "c",
            &[
                "DOMAIN,exact.test",
                "DOMAIN-SUFFIX,local.test",
                "DOMAIN-KEYWORD,example",
                "IP-CIDR,198.51.100.0/24,no-resolve",
                "IP-CIDR6,2001:db8::/32,no-resolve",
                "DST-PORT,1-65535",
            ],
        ),
    ];
    let policy =
        b"RULE-SET,d,REJECT\nRULE-SET,i,DIRECT,no-resolve\nRULE-SET,c,REJECT\nMATCH,DIRECT";
    let good = frame_v2(policy, sets);
    assert_eq!(check_host_frame_v2(&good), Ok(()));
    assert_eq!(
        check_host_frame(&good, None),
        Err(HostFrameError::Malformed)
    );
    assert_eq!(
        check_host_frame_v2(&frame(b"MATCH,DIRECT", &[])),
        Err(HostFrameError::Malformed)
    );
    for n in 0..good.len() {
        assert!(check_host_frame_v2(&good[..n]).is_err(), "prefix {n}");
    }
    for invalid in [
        "IP-CIDR,192.0.2.0/24",
        "PROCESS-NAME,example",
        "NETWORK,TCP",
        "RULE-SET,nested",
        "DST-PORT,0",
        "DST-PORT,10-1",
    ] {
        assert_eq!(
            check_host_frame_v2(&frame_v2(
                b"MATCH,DIRECT",
                &[(0, "d", &["exact.test"]), (2, "c", &[invalid])]
            )),
            Err(HostFrameError::Materialized(
                MaterializedError::InvalidEntry { set: 2, entry: 1 }
            ))
        );
    }
    let mut trailing = good;
    trailing.push(0);
    assert_eq!(
        check_host_frame_v2(&trailing),
        Err(HostFrameError::Malformed)
    );
    for invalid in [
        vec![(3, "c", &["DOMAIN,exact.test"][..])],
        vec![
            (2, "c", &["DOMAIN,exact.test"][..]),
            (0, "d", &["a.test"][..]),
        ],
        vec![
            (0, "c", &["a.test"][..]),
            (2, "c", &["DOMAIN,exact.test"][..]),
        ],
    ] {
        assert_eq!(
            check_host_frame_v2(&frame_v2(b"MATCH,DIRECT", &invalid)),
            Err(HostFrameError::Malformed)
        );
    }
    assert!(check_host_frame_v2(&frame_v2(
        b"DNS,127.0.0.1:8853,DUAL,DOT,resolver.test\nMATCH,DIRECT",
        &[]
    ))
    .is_err());
}

#[test]
fn version_two_same_budget_and_legacy_subset() {
    let old = frame(
        b"RULE-SET,d,DIRECT\nMATCH,REJECT",
        &[(0, "d", &["exact.test"])],
    );
    let mut new = old.clone();
    new[3] = b'2';
    assert_eq!(check_host_frame(&old, None), Ok(()));
    assert_eq!(check_host_frame_v2(&new), Ok(()));
    assert_eq!(old.len(), new.len());
    assert_eq!(
        check_host_frame_v2(&vec![0; MAX_HOST_FRAME + 1]),
        Err(HostFrameError::Budget)
    );
    let entries = vec!["DOMAIN,exact.test"; 100_000];
    assert_eq!(
        check_host_frame_v2(&frame_v2(
            b"MATCH,DIRECT",
            &[(2, "a", &entries), (2, "b", &entries)]
        )),
        Ok(())
    );
    assert_eq!(
        check_host_frame_v2(&frame_v2(
            b"MATCH,DIRECT",
            &[
                (2, "a", &entries),
                (2, "b", &entries),
                (2, "c", &entries[..1])
            ]
        )),
        Err(HostFrameError::Budget)
    );
}
