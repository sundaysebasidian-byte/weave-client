use weave_core::{
    check_host_frame, HostFrameError, InvalidLine, MaterializedError, Policy, MAX_HOST_FRAME,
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
