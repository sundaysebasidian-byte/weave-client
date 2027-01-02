use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};
use weave_core::{Core, Policy};

const LOCAL: Ipv4Addr = Ipv4Addr::LOCALHOST;
const WAIT: Duration = Duration::from_secs(5);
const NAME: &str = "item.test";
const OK: &[u8] = b"HTTP/1.1 200 Connection Established\r\n\r\n";

fn socket() -> UdpSocket {
    let s = UdpSocket::bind((LOCAL, 0)).unwrap();
    s.set_read_timeout(Some(WAIT)).unwrap();
    s
}
fn rules(s: &UdpSocket, mode: &str) -> String {
    format!(
        "DNS,{},{mode}\nDOMAIN,item.test,DIRECT\nMATCH,REJECT",
        s.local_addr().unwrap()
    )
}
fn policy(s: &UdpSocket, mode: &str) -> Policy {
    Policy::compile(&rules(s, mode)).unwrap()
}
fn read(s: &UdpSocket) -> (Vec<u8>, SocketAddr) {
    let mut data = [0; 1024];
    let (n, from) = s.recv_from(&mut data).unwrap();
    (data[..n].to_vec(), from)
}
fn query(s: &UdpSocket) -> (Vec<u8>, SocketAddr) {
    let (q, from) = read(s);
    assert_eq!(&q[2..12], &[1, 0, 0, 1, 0, 0, 0, 0, 0, 0]);
    assert_eq!(&q[q.len() - 2..], &[0, 1]);
    (q, from)
}
fn reply(q: &[u8], flags: u16, n: u8) -> Vec<u8> {
    let mut data = q.to_vec();
    data[2..4].copy_from_slice(&flags.to_be_bytes());
    data[7] = n;
    data
}
fn rr(out: &mut Vec<u8>, owner: &[u8], ty: u16, ttl: u32, body: &[u8]) {
    out.extend(owner);
    out.extend(ty.to_be_bytes());
    out.extend([0, 1]);
    out.extend(ttl.to_be_bytes());
    out.extend((body.len() as u16).to_be_bytes());
    out.extend(body);
}
fn positive(q: &[u8], ttl: u32) -> Vec<u8> {
    let mut data = reply(q, 0x8180, 1);
    match q[q.len() - 3] {
        1 => rr(&mut data, &[192, 12], 1, ttl, &LOCAL.octets()),
        28 => rr(
            &mut data,
            &[192, 12],
            28,
            ttl,
            &Ipv6Addr::LOCALHOST.octets(),
        ),
        _ => panic!("unexpected query type"),
    }
    data
}
fn respond(s: &UdpSocket, ttl: u32) {
    let (q, from) = query(s);
    s.send_to(&positive(&q, ttl), from).unwrap();
}
fn lookup(p: &Policy) {
    assert_eq!(
        p.resolver().unwrap().resolve(NAME).unwrap().as_ref(),
        &[IpAddr::V4(LOCAL)]
    );
}
fn accept(server: &TcpListener) -> TcpStream {
    server.set_nonblocking(true).unwrap();
    let start = Instant::now();
    let stream = loop {
        match server.accept() {
            Ok((s, _)) => break s,
            Err(e) if e.kind() == ErrorKind::WouldBlock && start.elapsed() < WAIT => {
                thread::sleep(Duration::from_millis(1))
            }
            Err(e) => panic!("{e}"),
        }
    };
    stream.set_nonblocking(false).unwrap();
    stream.set_read_timeout(Some(WAIT)).unwrap();
    stream
}
fn connect(core: &Core, name: &str, port: u16) -> TcpStream {
    let mut socket = TcpStream::connect(core.addr()).unwrap();
    socket.set_read_timeout(Some(WAIT)).unwrap();
    write!(socket, "CONNECT {name}:{port} HTTP/1.1\r\n\r\n").unwrap();
    socket
}
fn expect(mut s: &TcpStream, expected: &[u8]) {
    let mut data = vec![0; expected.len()];
    s.read_exact(&mut data).unwrap();
    assert_eq!(data, expected);
}
fn until(check: impl Fn() -> bool) {
    let start = Instant::now();
    while !check() {
        assert!(start.elapsed() < WAIT, "timeout");
        thread::sleep(Duration::from_millis(2));
    }
}

#[test]
fn configuration_is_opt_in_and_fails_closed() {
    assert!(Policy::compile("MATCH,DIRECT")
        .unwrap()
        .resolver()
        .is_none());
    for bad in [
        "DNS,local.test:53,A",
        "DNS,127.0.0.1:0,A",
        "DNS,0.0.0.0:53,A",
        "DNS,224.0.0.1:53,A",
        "DNS,[::1]:53,ALL",
        "DNS,127.0.0.1:53,A\nDNS,127.0.0.1:54,A",
        "DOMAIN,foo.test,DIRECT\nDNS,[::1]:53,A",
    ] {
        assert!(Policy::compile(&format!("{bad}\nMATCH,DIRECT")).is_err());
    }
    let p = policy(&socket(), "A");
    let r = p.resolver().unwrap();
    for input in ["a..test", "127.0.0.1", "bad port", "x\0y", "127.1"] {
        assert_eq!(
            r.resolve(input).unwrap_err().kind(),
            ErrorKind::InvalidInput
        );
    }
    assert_eq!(r.stats().udp_queries, 0);
}

#[test]
fn parallel_dual_stack_and_case_insensitive_cache() {
    let s = socket();
    let p = policy(&s, "DUAL");
    let r = p.resolver().unwrap();
    thread::scope(|scope| {
        scope.spawn(|| {
            let (a, from_a) = query(&s);
            let (b, from_b) = query(&s);
            assert_ne!(a[a.len() - 3], b[b.len() - 3]);
            s.send_to(&positive(&b, 60), from_b).unwrap();
            s.send_to(&positive(&a, 60), from_a).unwrap();
        });
        for name in ["ITEM.Test.", NAME] {
            let ips = r.resolve(name).unwrap();
            assert_eq!(
                ips.as_ref(),
                &[IpAddr::V4(LOCAL), IpAddr::V6(Ipv6Addr::LOCALHOST)]
            );
        }
    });
    assert_eq!((r.stats().udp_queries, r.stats().hits), (2, 1));
}

#[test]
fn ipv6_nameserver_and_aaaa_direct_tunnel() {
    let s = UdpSocket::bind((Ipv6Addr::LOCALHOST, 0)).unwrap();
    s.set_read_timeout(Some(WAIT)).unwrap();
    let c = Core::bind(0, policy(&s, "AAAA"), 4).unwrap();
    let server = TcpListener::bind((Ipv6Addr::LOCALHOST, 0)).unwrap();
    let client = connect(&c, NAME, server.local_addr().unwrap().port());
    respond(&s, 90);
    expect(&client, OK);
    let mut peer = server.accept().unwrap().0;
    peer.write_all(b"v6").unwrap();
    expect(&client, b"v6");
    c.stop().unwrap();
}

#[test]
fn simultaneous_queries_share_one_lookup_without_blocking_other_names() {
    let s = socket();
    let p = policy(&s, "A");
    let r = p.resolver().unwrap();
    thread::scope(|scope| {
        for _ in 0..16 {
            scope.spawn(|| lookup(&p));
        }
        let (q, from) = query(&s);
        until(|| r.stats().coalesced == 15);
        let other = scope.spawn(|| r.resolve("other.test").unwrap());
        respond(&s, 60);
        assert_eq!(other.join().unwrap().as_ref(), &[IpAddr::V4(LOCAL)]);
        s.send_to(&positive(&q, 60), from).unwrap();
    });
    let v = r.stats();
    assert_eq!(
        (v.misses, v.udp_queries, v.in_flight, v.entries),
        (2, 2, 0, 2)
    );
}

#[test]
fn compressed_cname_ttl_and_unrelated_answer() {
    let s = socket();
    let p = policy(&s, "A");
    thread::scope(|scope| {
        scope.spawn(|| {
            let (q, from) = query(&s);
            assert_eq!(&q[12..], b"\x04item\x04test\x00\x00\x01\x00\x01");
            let alias = b"\x05alias\xc0\x11";
            let mut out = reply(&q, 0x8180, 3);
            rr(&mut out, b"\x05other\xc0\x11", 1, 300, &[127, 0, 0, 2]);
            rr(&mut out, alias, 1, 300, &LOCAL.octets());
            rr(&mut out, &[192, 12], 5, 1, alias);
            s.send_to(&out, from).unwrap();
            respond(&s, 0);
            respond(&s, 0);
        });
        lookup(&p);
        lookup(&p);
        assert_eq!(p.resolver().unwrap().stats().hits, 1);
        thread::sleep(Duration::from_millis(1100));
        lookup(&p);
        lookup(&p);
    });
    assert_eq!(p.resolver().unwrap().stats().entries, 0);
}

#[test]
fn alias_without_address_is_resolved_at_same_upstream() {
    let s = socket();
    let p = policy(&s, "A");
    thread::scope(|scope| {
        scope.spawn(|| {
            let (q, from) = query(&s);
            let mut out = reply(&q, 0x8180, 1);
            rr(&mut out, &[192, 12], 5, 120, b"\x04edge\xc0\x11");
            s.send_to(&out, from).unwrap();
            let (q, from) = query(&s);
            assert_eq!(&q[12..17], b"\x04edge");
            s.send_to(&positive(&q, 60), from).unwrap();
        });
        lookup(&p);
        lookup(&p);
    });
    assert_eq!(p.resolver().unwrap().stats().udp_queries, 2);
}

#[test]
fn negative_cache_obeys_soa_minimum_and_never_caches_servfail() {
    let s = socket();
    let p = policy(&s, "A");
    let r = p.resolver().unwrap();
    thread::scope(|scope| {
        scope.spawn(|| {
            let (q, from) = query(&s);
            let mut out = reply(&q, 0x8183, 0);
            out[9] = 1;
            let mut soa = vec![192, 17, 192, 17];
            soa.extend([0; 16]);
            soa.extend(1u32.to_be_bytes());
            rr(&mut out, &[192, 17], 6, 90, &soa);
            s.send_to(&out, from).unwrap();
            let (q, from) = query(&s);
            s.send_to(&reply(&q, 0x8182, 0), from).unwrap();
            respond(&s, 60);
        });
        for _ in 0..2 {
            assert_eq!(r.resolve(NAME).unwrap_err().kind(), ErrorKind::NotFound);
        }
        assert_eq!(r.stats().hits, 1);
        thread::sleep(Duration::from_millis(1100));
        assert_eq!(r.resolve(NAME).unwrap_err().kind(), ErrorKind::Other);
        lookup(&p);
    });
    assert_eq!(r.stats().udp_queries, 3);
}

#[test]
fn ignore_wrong_id_reject_wrong_question_and_malformed_answers() {
    let s = socket();
    let p = policy(&s, "A");
    thread::scope(|scope| {
        scope.spawn(|| {
            for case in 0..5 {
                let (q, from) = query(&s);
                let mut out = positive(&q, 60);
                match case {
                    0 => out[13] = b'z',
                    1 => out[q.len() + 1] = q.len() as u8,
                    2 => {
                        out.pop();
                    }
                    3 => out[2] = 0,
                    4 => {
                        out[0] ^= 1;
                    }
                    _ => unreachable!(),
                }
                s.send_to(&out, from).unwrap();
                if case == 4 {
                    s.send_to(&positive(&q, 60), from).unwrap();
                }
            }
        });
        for _ in 0..4 {
            assert_eq!(
                p.resolver().unwrap().resolve(NAME).unwrap_err().kind(),
                ErrorKind::InvalidData
            );
        }
        lookup(&p);
    });
    assert_eq!(p.resolver().unwrap().stats().errors, 4);
}

#[test]
fn truncated_udp_uses_length_framed_tcp() {
    // A free UDP port may still be unavailable to TCP on a busy Windows runner.
    let mut attempts = 0;
    let (s, tcp) = loop {
        attempts += 1;
        let tcp = TcpListener::bind((LOCAL, 0)).unwrap();
        let addr = tcp.local_addr().unwrap();
        match UdpSocket::bind(addr) {
            Ok(udp) => break (udp, tcp),
            Err(e) if e.kind() == ErrorKind::AddrInUse && attempts < 16 => continue,
            Err(e) => {
                panic!("DNS fixture could not bind UDP on {addr} after {attempts} attempts: {e}")
            }
        }
    };
    s.set_read_timeout(Some(WAIT)).unwrap();
    let p = policy(&s, "A");
    #[cfg(any(target_os = "linux", target_os = "android"))]
    let guards = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
    #[cfg(any(target_os = "linux", target_os = "android"))]
    let p = p.with_socket_protector({
        let guards = guards.clone();
        move |_| {
            guards.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            Ok(())
        }
    });
    let r = p.resolver().unwrap();
    thread::scope(|scope| {
        let call = scope.spawn(|| lookup(&p));
        let (q, from) = query(&s);
        s.send_to(&reply(&q, 0x8380, 0), from).unwrap();
        let mut stream = accept(&tcp);
        expect(&stream, &(q.len() as u16).to_be_bytes());
        expect(&stream, &q);
        let mut data = positive(&q, 60);
        data[11] = 1;
        rr(&mut data, &[192, 12], 16, 60, &[0; 600]);
        stream
            .write_all(&(data.len() as u16).to_be_bytes())
            .unwrap();
        for part in data.chunks(29) {
            stream.write_all(part).unwrap();
        }
        call.join().unwrap();
        lookup(&p);
    });
    #[cfg(any(target_os = "linux", target_os = "android"))]
    assert_eq!(guards.load(std::sync::atomic::Ordering::SeqCst), 2);
    assert_eq!(
        (r.stats().udp_queries, r.stats().tcp_queries, r.stats().hits),
        (1, 1, 1)
    );
}

#[test]
fn reload_during_resolution_cancels_old_dial_and_discards_cache() {
    let s = socket();
    let next = socket();
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let port = server.local_addr().unwrap().port();
    let c = Core::bind(0, policy(&s, "A"), 4).unwrap();
    let client = connect(&c, NAME, port);
    let (q, from) = query(&s);
    c.reload(&rules(&next, "A")).unwrap();
    s.send_to(&positive(&q, 60), from).unwrap();
    expect(&client, b"HTTP/1.1 502 ");
    server.set_nonblocking(true).unwrap();
    assert_eq!(server.accept().unwrap_err().kind(), ErrorKind::WouldBlock);
    let client = connect(&c, NAME, port);
    respond(&next, 60);
    expect(&client, OK);
    let _peer = server.accept().unwrap().0;
    assert!(c.reload("DNS,bad,A\nMATCH,DIRECT").is_err());
    let second = connect(&c, NAME, port);
    expect(&second, OK);
    assert_eq!(c.dns_stats().unwrap().hits, 1);
    c.reload(&rules(&next, "A")).unwrap();
    assert_eq!(c.dns_stats().unwrap().entries, 0);
    c.stop().unwrap();
}

#[test]
fn reject_literal_and_socks_domains_do_not_trigger_dns() {
    let s = socket();
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let port = server.local_addr().unwrap().port();
    let text = format!(
        "DNS,{},A\nSOCKS5,up,127.0.0.1:{port}\nDOMAIN,item.test,up\nIP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT",
        s.local_addr().unwrap()
    );
    let c = Core::bind(0, Policy::compile(&text).unwrap(), 4).unwrap();
    expect(&connect(&c, "reject.test", port), b"HTTP/1.1 403 ");
    let direct = connect(&c, "127.0.0.1", port);
    expect(&direct, OK);
    let _peer = server.accept().unwrap().0;
    let outer = connect(&c, NAME, 443);
    let mut peer = accept(&server);
    expect(&peer, &[5, 1, 0]);
    peer.write_all(&[5, 0]).unwrap();
    expect(&peer, b"\x05\x01\x00\x03\x09item.test\x01\xbb");
    peer.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 0, 1]).unwrap();
    expect(&outer, OK);
    assert_eq!(c.dns_stats().unwrap().udp_queries, 0);
    c.stop().unwrap();
}

#[test]
fn no_system_lookup_after_upstream_failure() {
    let s = socket();
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let c = Core::bind(
        0,
        Policy::compile(&format!("DNS,{},A\nMATCH,DIRECT", s.local_addr().unwrap())).unwrap(),
        4,
    )
    .unwrap();
    let client = connect(&c, "localhost", server.local_addr().unwrap().port());
    let (q, from) = query(&s);
    s.send_to(&reply(&q, 0x8182, 0), from).unwrap();
    expect(&client, b"HTTP/1.1 502 ");
    server.set_nonblocking(true).unwrap();
    assert_eq!(server.accept().unwrap_err().kind(), ErrorKind::WouldBlock);
    assert_eq!(c.dns_stats().unwrap().errors, 1);
    c.stop().unwrap();
}

#[test]
fn udp_and_tcp_share_answers_and_udp_refreshes_before_reuse() {
    let s = socket();
    let c = Core::bind(0, policy(&s, "A"), 8).unwrap();
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let tcp = connect(&c, NAME, server.local_addr().unwrap().port());
    respond(&s, 60);
    expect(&tcp, OK);
    let _peer = server.accept().unwrap().0;
    let mut ctrl = TcpStream::connect(c.addr()).unwrap();
    ctrl.set_read_timeout(Some(WAIT)).unwrap();
    ctrl.write_all(&[5, 1, 0, 5, 3, 0, 1, 0, 0, 0, 0, 0, 0])
        .unwrap();
    expect(&ctrl, &[5, 0, 5, 0, 0, 1, 127, 0, 0, 1]);
    let mut port = [0; 2];
    ctrl.read_exact(&mut port).unwrap();
    let udp = socket();
    udp.connect((LOCAL, u16::from_be_bytes(port))).unwrap();
    let dest = socket();
    let mut frame = b"\x00\x00\x00\x03\x09item.test".to_vec();
    frame.extend(dest.local_addr().unwrap().port().to_be_bytes());
    frame.extend(b"test");
    udp.send(&frame).unwrap();
    let (data, _) = read(&dest);
    assert_eq!(data, b"test");
    assert_eq!(c.dns_stats().unwrap().hits, 1);
    c.reload(&rules(&s, "A")).unwrap();
    let mut last = None;
    for _ in 0..2 {
        udp.send(&frame).unwrap();
        respond(&s, 0);
        let (data, from) = read(&dest);
        assert_eq!(data, b"test");
        if let Some(prior) = last {
            assert_eq!(prior, from);
        }
        last = Some(from);
        dest.send_to(&data, from).unwrap();
        let (echo, _) = read(&udp);
        assert_eq!(&echo[10..], b"test");
    }
    assert_eq!(c.dns_stats().unwrap().udp_queries, 2);
    udp.send(&frame).unwrap();
    let (q, from) = query(&s);
    c.reload("MATCH,REJECT").unwrap();
    s.send_to(&positive(&q, 60), from).unwrap();
    until(|| c.stats().udp_dropped == 1);
    dest.set_nonblocking(true).unwrap();
    assert_eq!(
        dest.recv_from(&mut [0; 16]).unwrap_err().kind(),
        ErrorKind::WouldBlock
    );
    c.stop().unwrap();
}

#[test]
fn bounded_cache_measures_network_and_hit_costs() {
    let s = socket();
    let p = policy(&s, "A");
    let r = p.resolver().unwrap();
    let names: Vec<_> = (0..512).map(|i| format!("n{i}.test")).collect();
    let mut cold = Vec::new();
    let mut warm = Vec::new();
    thread::scope(|scope| {
        scope.spawn(|| {
            for _ in 0..513 {
                respond(&s, 600);
            }
        });
        for name in &names {
            let start = Instant::now();
            let result = r.resolve(name).unwrap();
            cold.push(start.elapsed().as_nanos());
            assert_eq!(result.as_ref(), &[IpAddr::V4(LOCAL)]);
        }
        for _ in 0..32 {
            for name in &names {
                let start = Instant::now();
                let result = r.resolve(name).unwrap();
                warm.push(start.elapsed().as_nanos());
                assert_eq!(result.as_ref(), &[IpAddr::V4(LOCAL)]);
            }
        }
        lookup(&p);
    });
    let v = r.stats();
    assert_eq!(
        (v.entries, v.evictions, v.udp_queries, v.hits),
        (512, 1, 513, 16384)
    );
    warm.sort_unstable();
    cold.sort_unstable();
    println!("DNSBENCH cold_p50_ns={} cold_p95_ns={} hit_p50_ns={} hit_p95_ns={} udp_queries={} hits={} entries={}",cold[255],cold[486],warm[8191],warm[15564],v.udp_queries,v.hits,v.entries);
}

#[test]
fn silent_upstream_has_a_deadline_and_no_stale_flight() {
    let s = socket();
    let p = policy(&s, "A");
    let r = p.resolver().unwrap();
    let start = Instant::now();
    assert!(matches!(
        r.resolve(NAME).unwrap_err().kind(),
        ErrorKind::TimedOut | ErrorKind::WouldBlock
    ));
    assert!(start.elapsed() < WAIT);
    assert_eq!(
        (r.stats().entries, r.stats().in_flight, r.stats().errors),
        (0, 0, 1)
    );
    let _ = query(&s);
    thread::scope(|scope| {
        scope.spawn(|| respond(&s, 60));
        lookup(&p);
    });
}

#[test]
fn partial_dual_stack_success_is_usable_but_not_cached() {
    let s = socket();
    let p = policy(&s, "DUAL");
    thread::scope(|scope| {
        scope.spawn(|| {
            for _ in 0..2 {
                let (q, from) = query(&s);
                let out = if q[q.len() - 3] == 1 {
                    positive(&q, 60)
                } else {
                    reply(&q, 0x8182, 0)
                };
                s.send_to(&out, from).unwrap();
            }
        });
        lookup(&p);
    });
    assert_eq!(p.resolver().unwrap().stats().entries, 0);
}

#[test]
fn exact_and_closest_split_dns_share_a_cache_without_leaking_names() {
    let base = socket();
    let local = socket();
    let branch = socket();
    let cfg = format!("DNS,{},A\nDNS-POLICY,*.test,{},AAAA\nDNS-POLICY,+.deep.test,{},A\nDNS-POLICY,foo.deep.test,{},AAAA\nDNS-HOST,private.test,192.0.2.10,2001:db8::10\nMATCH,REJECT",base.local_addr().unwrap(),local.local_addr().unwrap(),branch.local_addr().unwrap(),local.local_addr().unwrap());
    let p = Policy::compile(&cfg).unwrap();
    let resolver = p.resolver().unwrap();
    thread::scope(|jobs| {
        for (s, expected) in [
            (&base, vec!["test", "other.example"]),
            (&local, vec!["a.test", "foo.deep.test"]),
            (&branch, vec!["deep.test", "sub.deep.test"]),
        ] {
            jobs.spawn(move || {
                for name in expected {
                    let (q, from) = query(s);
                    let mut wire = vec![];
                    for label in name.split('.') {
                        wire.push(label.len() as u8);
                        wire.extend(label.as_bytes());
                    }
                    assert_eq!(q[12..q.len() - 5], wire);
                    s.send_to(&positive(&q, 60), from).unwrap();
                }
            });
        }
        for _ in 0..2 {
            for (host, v4) in [
                ("test", true),
                ("other.example", true),
                ("a.test", false),
                ("Foo.DEEP.test.", false),
                ("deep.test", true),
                ("sub.deep.test", true),
            ] {
                assert_eq!(resolver.resolve(host).unwrap()[0].is_ipv4(), v4, "{host}");
            }
            let ips = resolver.resolve("Private.test").unwrap();
            assert_eq!(
                ips.as_ref(),
                &[
                    "192.0.2.10".parse::<IpAddr>().unwrap(),
                    "2001:db8::10".parse().unwrap()
                ]
            );
        }
    });
    let s = resolver.stats();
    assert_eq!((s.entries, s.hits, s.misses, s.udp_queries), (6, 6, 6, 6));
}

#[test]
fn invalid_dns_selectors_cannot_change_resolution() {
    for invalid in [
        "DNS-MODE,real",
        "DNS-MODE,redir-host,extra",
        "DNS-MODE,fake-ip\nDNS-MODE,redir-host",
        "DNS-REAL,*",
        "DNS-REAL,+.",
        "DNS-REAL,127.0.0.1",
        "DNS-POLICY,*.test,127.0.0.1:0,A",
        "DNS-POLICY,bar.test,127.0.0.1:53,A,DOT,example.test",
        "DNS-POLICY,*.test,127.0.0.1:53,A\nDNS-POLICY,*.TEST,127.0.0.2:53,A",
        "DNS-HOST,a.test",
        "DNS-HOST,a.test,invalid",
        "DNS-HOST,*.test,127.0.0.1",
        "DNS-HOST,a.test,::1\nDNS-HOST,A.TEST,127.0.0.1",
    ] {
        assert!(
            Policy::compile(&format!("DNS,127.0.0.1:53,A\n{invalid}\nMATCH,REJECT")).is_err(),
            "{invalid}"
        );
    }
    assert!(Policy::compile("DNS-REAL,+.example\nMATCH,REJECT").is_err());
}

fn framed_query(stream: &mut TcpStream) -> Vec<u8> {
    let mut n = [0; 2];
    stream.read_exact(&mut n).unwrap();
    let mut q = vec![0; u16::from_be_bytes(n) as usize];
    stream.read_exact(&mut q).unwrap();
    assert_eq!(&q[2..12], &[1, 0, 0, 1, 0, 0, 0, 0, 0, 0]);
    q
}

fn framed_reply(stream: &mut TcpStream, q: &[u8]) {
    let data = positive(q, 5);
    let mut framed = (data.len() as u16).to_be_bytes().to_vec();
    framed.extend(data);
    stream.write_all(&framed).unwrap();
}

#[test]
fn tcp_split_reuses_a_stream_across_families_and_accepts_reordered_replies() {
    let tcp = TcpListener::bind((LOCAL, 0)).unwrap();
    let address = tcp.local_addr().unwrap();
    let p = Policy::compile(&format!(
        "DNS,{address},A,UDP\nDNS-POLICY,+.test,{address},DUAL,TCP\nDNS-POLICY,other.test,{address},AAAA,TCP\nMATCH,REJECT"
    )).unwrap();
    #[cfg(any(target_os = "linux", target_os = "android"))]
    let guards = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
    #[cfg(any(target_os = "linux", target_os = "android"))]
    let p = p.with_socket_protector({
        let guards = guards.clone();
        move |_| {
            guards.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            Ok(())
        }
    });
    let r = p.resolver().unwrap();
    thread::scope(|jobs| {
        jobs.spawn(|| {
            let mut stream = accept(&tcp);
            let a = framed_query(&mut stream);
            let aaaa = framed_query(&mut stream);
            assert_ne!(&a[..2], &aaaa[..2]);
            assert_eq!((a[a.len() - 3], aaaa[aaaa.len() - 3]), (1, 28));
            framed_reply(&mut stream, &aaaa);
            framed_reply(&mut stream, &a);
            let next = framed_query(&mut stream);
            assert_eq!(next[next.len() - 3], 28);
            framed_reply(&mut stream, &next);
            assert_eq!(stream.read(&mut [0]).unwrap(), 0);
        });
        assert_eq!(
            r.resolve(NAME).unwrap().as_ref(),
            &[IpAddr::V4(LOCAL), IpAddr::V6(Ipv6Addr::LOCALHOST)]
        );
        assert_eq!(
            r.resolve("other.test").unwrap().as_ref(),
            &[IpAddr::V6(Ipv6Addr::LOCALHOST)]
        );
        let s = r.stats();
        assert_eq!(
            (s.udp_queries, s.tcp_queries, s.tls_opened, s.tls_reused),
            (0, 3, 0, 0)
        );
        assert_eq!((s.tcp_opened, s.tcp_reused, s.tcp_pipelined), (1, 1, 1));
        r.trim_memory();
    });
    #[cfg(any(target_os = "linux", target_os = "android"))]
    assert_eq!(guards.load(std::sync::atomic::Ordering::SeqCst), 1);
}

#[test]
fn tcp_only_does_not_retry_partial_or_invalid_replies_over_other_transports() {
    let tcp = TcpListener::bind((LOCAL, 0)).unwrap();
    let p = Policy::compile(&format!(
        "DNS,{},A,TCP\nMATCH,REJECT",
        tcp.local_addr().unwrap()
    ))
    .unwrap();
    let r = p.resolver().unwrap();
    thread::scope(|jobs| {
        jobs.spawn(|| {
            for partial in [true, false] {
                let mut stream = accept(&tcp);
                let mut q = framed_query(&mut stream);
                if partial {
                    stream.write_all(&[0]).unwrap();
                } else {
                    q[0] ^= 1;
                    framed_reply(&mut stream, &q);
                }
            }
        });
        for kind in [ErrorKind::UnexpectedEof, ErrorKind::InvalidData] {
            assert_eq!(r.resolve(NAME).unwrap_err().kind(), kind);
        }
    });
    let s = r.stats();
    assert_eq!(
        (s.errors, s.udp_queries, s.tcp_queries, s.entries),
        (2, 0, 2, 0)
    );
}

#[test]
fn tcp_only_handles_clean_idle_close_before_a_new_reply() {
    let tcp = TcpListener::bind((LOCAL, 0)).unwrap();
    let p = Policy::compile(&format!(
        "DNS,{},A,TCP\nMATCH,REJECT",
        tcp.local_addr().unwrap()
    ))
    .unwrap();
    let r = p.resolver().unwrap();
    thread::scope(|jobs| {
        jobs.spawn(|| {
            for _ in 0..2 {
                let mut stream = accept(&tcp);
                let q = framed_query(&mut stream);
                framed_reply(&mut stream, &q);
                stream.shutdown(std::net::Shutdown::Write).unwrap();
            }
        });
        for host in [NAME, "other.test"] {
            assert_eq!(r.resolve(host).unwrap().as_ref(), &[IpAddr::V4(LOCAL)]);
        }
    });
    assert_eq!((r.stats().udp_queries, r.stats().tcp_queries), (0, 2));
    assert_eq!((r.stats().tcp_opened, r.stats().tcp_reused), (2, 0));
}
