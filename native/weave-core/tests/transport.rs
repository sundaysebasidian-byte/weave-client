use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};
use weave_core::{Core, Policy};

fn listener() -> TcpListener {
    TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap()
}

fn stream(socket: TcpStream) -> TcpStream {
    socket
        .set_read_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    socket
        .set_write_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    socket
}

fn open(core: &Core) -> TcpStream {
    stream(TcpStream::connect(core.addr()).unwrap())
}

fn fixture(
    server: TcpListener,
    f: impl FnOnce(TcpStream) + Send + 'static,
) -> (SocketAddr, JoinHandle<()>) {
    let addr = server.local_addr().unwrap();
    (
        addr,
        thread::spawn(move || f(stream(server.accept().unwrap().0))),
    )
}
fn core(text: &str) -> Core {
    Core::bind(0, Policy::compile(text).unwrap(), 64).unwrap()
}
fn expect(mut input: impl Read, expected: &[u8]) {
    let mut buf = vec![0; expected.len()];
    input.read_exact(&mut buf).unwrap();
    assert_eq!(buf, expected);
}
fn until(condition: impl Fn() -> bool) {
    let start = Instant::now();
    while !condition() {
        assert!(start.elapsed() < Duration::from_secs(4));
        thread::sleep(Duration::from_millis(2));
    }
}
const OK: &[u8] = b"HTTP/1.1 200 Connection Established\r\n\r\n";
const CONNECT: &[u8] = b"CONNECT fixture.invalid:443 HTTP/1.1\r\nHost: fixture.invalid:443\r\n\r\n";

#[test]
fn connect_to_socks_with_and_without_authentication() {
    // Same wire exchange as ManualSocksNodeIntegrationTest.kt.
    for auth in [false, true] {
        let (addr, worker) = fixture(listener(), move |mut s| {
            let method = if auth { 2 } else { 0 };
            expect(&s, &[5, 1, method]);
            s.write_all(&[5, method]).unwrap();
            if auth {
                expect(&s, b"\x01\x04test\x04pass");
                s.write_all(&[1, 0]).unwrap();
            }
            expect(&s, b"\x05\x01\x00\x03\x0ffixture.invalid\x01\xbb");
            s.write_all(b"\x05\x00\x00\x01\x7f\x00\x00\x01\x01\xbbearly")
                .unwrap();
            expect(&s, b"local-ping\n");
            s.write_all(b"reply\n").unwrap();
        });
        let credentials = if auth { ",test,pass" } else { "" };
        let c = core(&format!("SOCKS5,node,{addr}{credentials}\nMATCH,node"));
        let mut client = open(&c);
        client
            .write_all(&[CONNECT, b"local-ping\n"].concat())
            .unwrap();
        expect(&client, OK);
        expect(&client, b"earlyreply\n");
        drop(client);
        worker.join().unwrap();
        until(|| c.stats().completed == 1);
        assert_eq!((c.stats().uploaded, c.stats().downloaded), (11, 11));
        c.stop().unwrap();
    }
}

#[test]
fn remote_auth_rejection_is_not_a_direct_connection() {
    let decoy = listener();
    let (addr, worker) = fixture(listener(), |mut s| {
        expect(&s, &[5, 1, 2]);
        s.write_all(&[5, 2]).unwrap();
        expect(&s, b"\x01\x01u\x01p");
        s.write_all(&[1, 1]).unwrap();
    });
    let c = core(&format!("SOCKS5,node,{addr},u,p\nMATCH,node"));
    let mut client = open(&c);
    write!(
        client,
        "CONNECT {} HTTP/1.1\r\n\r\n",
        decoy.local_addr().unwrap()
    )
    .unwrap();
    expect(&client, b"HTTP/1.1 502 ");
    worker.join().unwrap();
    decoy.set_nonblocking(true).unwrap();
    assert_eq!(
        decoy.accept().unwrap_err().kind(),
        std::io::ErrorKind::WouldBlock
    );
}

#[test]
fn fragmented_socks_to_http_and_pipelined_bytes() {
    let (addr, worker) = fixture(listener(), |mut s| {
        expect(&s, CONNECT);
        s.write_all(b"HTTP/1.1 200 OK\r\nX-Test: true\r\n\r\nfirst")
            .unwrap();
        expect(&s, b"payload");
    });
    let c = core(&format!(
        "HTTP,x,{addr}\nDOMAIN-SUFFIX,invalid,x\nMATCH,REJECT"
    ));
    let mut client = open(&c);
    for byte in [5, 2, 2, 0] {
        client.write_all(&[byte]).unwrap();
    }
    expect(&client, &[5, 0]);
    client
        .write_all(b"\x05\x01\x00\x03\x0ffixture.invalid\x01\xbbpayload")
        .unwrap();
    expect(&client, &[5, 0, 0, 1]);
    expect(&client, &[127, 0, 0, 1]);
    let mut port = [0; 2];
    client.read_exact(&mut port).unwrap();
    expect(&client, b"first");
    worker.join().unwrap();
}

#[test]
fn reload_preserves_established_tunnel_and_rolls_back_bad_policy() {
    let (addr, worker) = fixture(listener(), |mut s| {
        let mut data = Vec::new();
        s.read_to_end(&mut data).unwrap();
        assert_eq!(data, b"beforeafter");
        s.write_all(b"after FIN").unwrap();
    });
    let c = core("MATCH,DIRECT");
    let mut client = open(&c);
    let request = format!("CONNECT {addr} HTTP/1.1\r\n\r\n");
    write!(client, "{request}before").unwrap();
    expect(&client, OK);
    c.reload("MATCH,REJECT").unwrap();
    assert!(c.reload("MATCH,missing").is_err());
    let mut second = open(&c);
    second.write_all(request.as_bytes()).unwrap();
    expect(&second, b"HTTP/1.1 403 ");
    client.write_all(b"after").unwrap();
    client.shutdown(Shutdown::Write).unwrap();
    expect(&client, b"after FIN");
    worker.join().unwrap();
    c.stop().unwrap();
}

#[test]
fn ipv6_target_with_socks_and_http() {
    let server = TcpListener::bind((Ipv6Addr::LOCALHOST, 0)).unwrap();
    let addr = server.local_addr().unwrap();
    let c = core("IP-CIDR6,::1/128,DIRECT,no-resolve\nMATCH,REJECT");
    let mut client = open(&c);
    let mut message = vec![5, 1, 0, 5, 1, 0, 4];
    message.extend(Ipv6Addr::LOCALHOST.octets());
    message.extend(addr.port().to_be_bytes());
    client.write_all(&message).unwrap();
    expect(&client, &[5, 0, 5, 0, 0, 4]);
    let mut rest = [0; 18];
    client.read_exact(&mut rest).unwrap();
    server.accept().unwrap().0.write_all(b"v6").unwrap();
    expect(&client, b"v6");
    let mut second = open(&c);
    write!(second, "CONNECT {addr} HTTP/1.0\r\n\r\n").unwrap();
    expect(&second, OK);
}

#[test]
fn reject_invalid_requests_and_unsupported_commands() {
    let c = core("MATCH,REJECT");
    for (input, response) in [
        (&[5, 1, 2][..], &[5, 255][..]),
        (&[5, 1, 0, 5, 2, 0, 1], &[5, 0, 5, 7]),
        (&[5, 1, 0, 5, 1, 0, 9], &[5, 0, 5, 8]),
        (&[5, 1, 0, 5, 1, 0, 1, 127, 0, 0, 1, 0, 80], &[5, 0, 5, 2]),
        (b"GET / HTTP/1.1\r\n\r\n", b"HTTP/1.1 400 "),
        (b"CONNECT x:80 HTTP/1.1\n\n", b"HTTP/1.1 400 "),
        (b"CONNECT x:0 HTTP/1.1\r\n\r\n", b"HTTP/1.1 400 "),
        (b"CONNECT user@host:443 HTTP/1.1\r\n\r\n", b"HTTP/1.1 400 "),
        (&[b'A'; 8192], b"HTTP/1.1 400 "),
    ] {
        let mut client = open(&c);
        client.write_all(input).unwrap();
        expect(&client, response);
    }
}

#[test]
fn capacity_and_shutdown_cancel_idle_handshakes_and_relays() {
    let c = Core::bind(0, Policy::compile("MATCH,DIRECT").unwrap(), 2).unwrap();
    let addr = c.addr();
    let server = listener();
    let mut client = open(&c);
    write!(
        client,
        "CONNECT {} HTTP/1.1\r\n\r\n",
        server.local_addr().unwrap()
    )
    .unwrap();
    expect(&client, OK);
    let mut peer = stream(server.accept().unwrap().0);
    let mut slow = open(&c);
    slow.write_all(b"C").unwrap();
    until(|| c.stats().active == 2);
    let _excess = open(&c);
    until(|| c.stats().overloaded == 1);
    c.stop().unwrap();
    for s in [&mut client, &mut peer, &mut slow] {
        expect_closed(s);
    }
    assert!(TcpStream::connect_timeout(&addr, Duration::from_millis(500)).is_err());
}

#[test]
fn concurrent_binary_round_trip_through_two_cores() {
    let direct = core("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT");
    let outer = core(&format!("SOCKS5,inner,{}\nMATCH,inner", direct.addr()));
    let server = listener();
    let addr = server.local_addr().unwrap();
    thread::scope(|scope| {
        for i in 0..16 {
            let outer = &outer;
            scope.spawn(move || {
                let mut client = open(outer);
                write!(client, "CONNECT {addr} HTTP/1.1\r\n\r\n").unwrap();
                expect(&client, OK);
                let bytes = vec![i; 131_073];
                client.write_all(&bytes).unwrap();
                client.shutdown(Shutdown::Write).unwrap();
                let mut reply = Vec::new();
                client.read_to_end(&mut reply).unwrap();
                assert_eq!(reply, bytes);
            });
            let server = &server;
            scope.spawn(move || {
                let mut peer = stream(server.accept().unwrap().0);
                let mut buf = BufReader::new(&peer);
                while !buf.fill_buf().unwrap().is_empty() {
                    let n = buf.buffer().len();
                    (&peer).write_all(buf.buffer()).unwrap();
                    buf.consume(n);
                }
                peer.flush().unwrap();
            });
        }
    });
    until(|| outer.stats().completed == 16 && direct.stats().completed == 16);
    assert_eq!(outer.stats().uploaded, 16 * 131_073);
    assert_eq!(outer.stats().downloaded, direct.stats().uploaded);
}

#[test]
fn full_capacity_survives_idle_reload_then_drains() {
    let c = Core::bind(0, Policy::compile("MATCH,DIRECT").unwrap(), 128).unwrap();
    let server = listener();
    let dest = server.local_addr().unwrap();
    let mut tunnels = Vec::new();
    for _ in 0..128 {
        let mut client = open(&c);
        write!(client, "CONNECT {dest} HTTP/1.1\r\n\r\n").unwrap();
        expect(&client, OK);
        tunnels.push((client, stream(server.accept().unwrap().0)));
    }
    assert_eq!(c.stats().active, 128);
    for i in 0..20 {
        c.reload(&format!("DST-PORT,{},DIRECT\nMATCH,REJECT", i + 1))
            .unwrap();
    }
    // Keep the connections idle across the reload, then resume in both directions.
    thread::sleep(Duration::from_millis(1200));
    for (id, (client, peer)) in tunnels.iter_mut().enumerate() {
        let bytes = vec![id as u8; [1, 2047, 2048, 2049, 32768, 32769][id % 6]];
        client.write_all(&bytes).unwrap();
        expect(&*peer, &bytes);
        peer.write_all(&bytes).unwrap();
        expect(&*client, &bytes);
    }
    drop(tunnels);
    until(|| c.stats().active == 0);
    assert_eq!(c.stats().completed, 128);
    assert_eq!(c.stats().failed, 0);
    let mut client = open(&c);
    write!(client, "CONNECT {dest} HTTP/1.1\r\n\r\n").unwrap();
    expect(&client, b"HTTP/1.1 403 ");
    c.stop().unwrap();
}

fn tunnel(core: &Core, server: &TcpListener) -> (TcpStream, TcpStream) {
    let mut client = open(core);
    write!(
        client,
        "CONNECT {} HTTP/1.1\r\n\r\n",
        server.local_addr().unwrap()
    )
    .unwrap();
    expect(&client, OK);
    (client, stream(server.accept().unwrap().0))
}

#[test]
fn stalled_upload_preserves_reverse_data_neighbors_and_fin() {
    let c = core("MATCH,DIRECT");
    let server = listener();
    let (mut client, mut peer) = tunnel(&c, &server);
    let mut others: Vec<_> = (0..4).map(|_| tunnel(&c, &server)).collect();
    // Withhold all reads on one destination until the relay has a pending write.
    let reverse = client.try_clone().unwrap();
    let mut block: Vec<_> = (0..65536).map(|i| (i % 251) as u8).collect();
    thread::scope(|scope| {
        let sender = scope.spawn(|| {
            for seq in 0..512u32 {
                block[..4].copy_from_slice(&seq.to_be_bytes());
                client.write_all(&block).unwrap();
            }
            client.shutdown(Shutdown::Write).unwrap();
        });
        until(|| c.stats().tcp_backpressure > 0);
        peer.write_all(b"still here").unwrap();
        expect(&reverse, b"still here");
        for (n, (sender, reader)) in others.iter_mut().enumerate() {
            sender.write_all(&[n as u8; 7]).unwrap();
            expect(&*reader, &[n as u8; 7]);
        }
        let mut received = vec![0u8; 65536];
        for seq in 0..512u32 {
            peer.read_exact(&mut received).unwrap();
            assert_eq!(&received[..4], &seq.to_be_bytes());
            assert!(received[4..]
                .iter()
                .enumerate()
                .all(|(i, &b)| b == ((i + 4) % 251) as u8));
        }
        assert_eq!(peer.read(&mut [0]).unwrap(), 0);
        sender.join().unwrap();
    });
    peer.write_all(b"tail").unwrap();
    peer.shutdown(Shutdown::Write).unwrap();
    expect(&client, b"tail");
    assert_eq!(client.read(&mut [0]).unwrap(), 0);
    drop(others);
    until(|| c.stats().active == 0);
    assert_eq!(c.stats().uploaded, 32 * 1024 * 1024 + 28);
    assert_eq!(c.stats().downloaded, 14);
    assert_eq!(c.stats().completed, 5);
}

#[test]
fn stalled_write_expires_and_releases_capacity() {
    stalled_case(listener(), "default");
}

#[cfg(target_os = "macos")]
#[test]
fn stalled_write_fixed_receive_window() {
    use std::os::fd::AsRawFd;
    unsafe extern "C" {
        fn setsockopt(fd: i32, level: i32, name: i32, value: *const i32, len: u32) -> i32;
    }
    let server = listener();
    // The listener's advertised receive window must stay small before accept.
    let size = 16384i32;
    let result = unsafe { setsockopt(server.as_raw_fd(), 0xffff, 0x1002, &size, 4) };
    assert_eq!(result, 0);
    stalled_case(server, "fixed");
}

fn stalled_case(server: TcpListener, label: &str) {
    let c = Core::bind(0, Policy::compile("MATCH,DIRECT").unwrap(), 1).unwrap();
    let (mut client, peer) = tunnel(&c, &server);
    client
        .set_write_timeout(Some(Duration::from_secs(15)))
        .unwrap();
    let start = Instant::now();
    let sender = thread::spawn(move || {
        let bytes = vec![0x5f; 65536];
        for _ in 0..512 {
            if client.write_all(&bytes).is_err() {
                break;
            }
        }
    });
    until(|| c.stats().tcp_backpressure > 0);
    let mut last = (0, 0);
    let mut changed = start.elapsed();
    while c.stats().active != 0 {
        let stats = c.stats();
        // Darwin sometimes accepts another partial write five seconds into the stall.
        let progress = (stats.tcp_backpressure, stats.tcp_resumed_bytes);
        if progress != last {
            last = progress;
            changed = start.elapsed();
        }
        assert!(
            start.elapsed() - changed < Duration::from_secs(8)
                && start.elapsed() < Duration::from_secs(24),
            "{label} last progress at {changed:?}, {stats:?}"
        );
        thread::sleep(Duration::from_millis(25));
    }
    println!(
        "BLOCKED {label} count={} resumed={} last_ms={} closed_ms={}",
        last.0,
        last.1,
        changed.as_millis(),
        start.elapsed().as_millis()
    );
    assert!(start.elapsed() >= Duration::from_secs(6));
    assert!(start.elapsed() - changed >= Duration::from_millis(5500));
    assert_eq!(c.stats().failed, 1);
    drop(peer);
    sender.join().unwrap();
    let (mut client, peer) = tunnel(&c, &server);
    client.write_all(b"next").unwrap();
    expect(&peer, b"next");
}

#[test]
fn simultaneous_admission_and_shutdown_drains_queued_tunnels() {
    let c = core("MATCH,DIRECT");
    let server = listener();
    for _ in 0..3 {
        let barrier = std::sync::Barrier::new(17);
        thread::scope(|scope| {
            for _ in 0..16 {
                scope.spawn(|| {
                    let mut client = open(&c);
                    barrier.wait();
                    write!(
                        client,
                        "CONNECT {} HTTP/1.1\r\n\r\n",
                        server.local_addr().unwrap()
                    )
                    .unwrap();
                    expect(&client, OK);
                });
            }
            barrier.wait();
            for _ in 0..16 {
                let mut peer = stream(server.accept().unwrap().0);
                assert_eq!(peer.read(&mut [0]).unwrap(), 0);
            }
        });
        until(|| c.stats().active == 0);
    }
    assert_eq!(c.stats().completed, 48);
    let mut pending: Vec<_> = (0..32).map(|_| open(&c)).collect();
    for socket in &mut pending {
        write!(
            socket,
            "CONNECT {} HTTP/1.1\r\n\r\n",
            server.local_addr().unwrap()
        )
        .unwrap();
    }
    for socket in &pending {
        expect(socket, OK);
    }
    c.stop().unwrap();
    for socket in pending {
        expect_closed(&socket);
    }
}

fn expect_closed(mut s: &TcpStream) {
    match s.read(&mut [0]) {
        Ok(0) => (),
        Err(e)
            if matches!(
                e.kind(),
                std::io::ErrorKind::ConnectionReset | std::io::ErrorKind::ConnectionAborted
            ) => {}
        other => panic!("socket still active: {other:?}"),
    }
}

#[test]
fn relay_count_is_bounded_and_eight_workers_can_share_the_listener() {
    for count in [0, 9] {
        assert!(
            Core::bind_with_relays(0, Policy::compile("MATCH,DIRECT").unwrap(), 128, count)
                .is_err()
        );
    }
    assert!(Core::bind_with_relays(0, Policy::compile("MATCH,DIRECT").unwrap(), 2, 3).is_err());
    let c = Core::bind_with_relays(0, Policy::compile("MATCH,DIRECT").unwrap(), 128, 8).unwrap();
    let server = listener();
    let mut pairs: Vec<_> = (0..16).map(|_| tunnel(&c, &server)).collect();
    for (i, (client, peer)) in pairs.iter_mut().enumerate() {
        peer.write_all(&[i as u8; 9]).unwrap();
        expect(&*client, &[i as u8; 9]);
    }
    drop(pairs);
    until(|| c.stats().completed == 16);
    assert_eq!(c.stats().downloaded, 144);
    c.stop().unwrap();
}

#[test]
fn stopping_with_pending_writes_releases_the_port() {
    let c = core("MATCH,DIRECT");
    let old = c.addr();
    let server = listener();
    let (mut client, peer) = tunnel(&c, &server);
    let sender = thread::spawn(move || {
        let block = vec![7; 65536];
        for _ in 0..512 {
            if client.write_all(&block).is_err() {
                break;
            }
        }
    });
    until(|| c.stats().tcp_backpressure > 0);
    c.stop().unwrap();
    drop(peer);
    sender.join().unwrap();
    assert!(TcpStream::connect_timeout(&old, Duration::from_millis(500)).is_err());
}

#[test]
fn long_connect_headers_preserve_both_sides_pipelined_payloads() {
    let (addr, worker) = fixture(listener(), |mut s| {
        expect(&s, CONNECT);
        let mut response = b"HTTP/1.1 200 OK\r\nX-Trace: ".to_vec();
        response.extend([b'a'; 5900]);
        response.extend(b"\r\n\r\n");
        response.extend([0x52; 16385]);
        s.write_all(&response).unwrap();
        expect(&s, &[0x4c; 16387]);
        s.shutdown(Shutdown::Write).unwrap();
    });
    let c = core(&format!("HTTP,fixture,{addr}\nMATCH,fixture"));
    let mut client = open(&c);
    let mut bytes = CONNECT[..CONNECT.len() - 2].to_vec();
    bytes.extend(b"X-Trace: ");
    bytes.extend([b'b'; 6820]);
    bytes.extend(b"\r\n\r\n");
    bytes.extend([0x4c; 16387]);
    client.write_all(&bytes).unwrap();
    client.shutdown(Shutdown::Write).unwrap();
    expect(&client, OK);
    expect(&client, &[0x52; 16385]);
    assert_eq!(client.read(&mut [0]).unwrap(), 0);
    worker.join().unwrap();
    until(|| c.stats().completed == 1);
    assert_eq!((c.stats().uploaded, c.stats().downloaded), (16387, 16385));
}

#[test]
fn partial_handshakes_leave_a_slot_for_traffic_and_keep_their_own_bytes() {
    let server = listener();
    let c = Core::bind(0, Policy::compile("MATCH,DIRECT").unwrap(), 128).unwrap();
    let mut waiting = Vec::new();
    let mut greeting = vec![5, 255];
    greeting.extend([2; 254]);
    greeting.push(0);
    for split in 0..120 {
        let mut s = open(&c);
        s.write_all(&greeting[..split + 1]).unwrap();
        s.write_all(&greeting[split + 1..]).unwrap();
        expect(&s, &[5, 0]);
        s.write_all(&[5, 1, 0, 1, 127]).unwrap();
        waiting.push(s);
    }
    let (mut client, upstream) = tunnel(&c, &server);
    client.write_all(b"available").unwrap();
    expect(&upstream, b"available");
    let port = server.local_addr().unwrap().port().to_be_bytes();
    for i in [119, 0, 61] {
        let s = &mut waiting[i];
        s.write_all(&[0, 0, 1, port[0], port[1], i as u8]).unwrap();
        let mut reply = [0; 10];
        s.read_exact(&mut reply).unwrap();
        assert_eq!(&reply[..4], &[5, 0, 0, 1]);
        let mut peer = stream(server.accept().unwrap().0);
        expect(&peer, &[i as u8]);
        peer.write_all(&[i as u8]).unwrap();
        expect(s, &[i as u8]);
    }
    c.stop().unwrap();
    expect_closed(&waiting[1]);
}

#[test]
fn handshake_deadline_is_shared_across_socks_stages() {
    let c = Core::bind(0, Policy::compile("MATCH,REJECT").unwrap(), 1).unwrap();
    let mut s = open(&c);
    s.write_all(&[5, 1, 0]).unwrap();
    expect(&s, &[5, 0]);
    thread::sleep(Duration::from_secs(3));
    s.write_all(&[5, 1, 0, 1]).unwrap();
    until(|| c.stats().active == 0);
    assert_eq!(c.stats().failed, 1);
    let mut next = open(&c);
    next.write_all(&[5, 1, 0]).unwrap();
    expect(&next, &[5, 0]);
    c.stop().unwrap();
}

#[test]
fn connect_header_limit_ignores_early_payload_and_rejects_one_extra_byte() {
    let c = core("MATCH,REJECT");
    for size in [8192usize, 8193] {
        let mut client = open(&c);
        let mut header = b"CONNECT item.test:80 HTTP/1.1\r\nX: ".to_vec();
        header.resize(size - 4, b'x');
        client.write_all(&header).unwrap();
        for byte in b"\r\n\r" {
            client.write_all(&[*byte]).unwrap();
        }
        client.write_all(b"\n\0data").unwrap();
        expect(
            &client,
            if size == 8192 {
                b"HTTP/1.1 403"
            } else {
                b"HTTP/1.1 400"
            },
        );
    }
}

#[test]
fn selecting_an_exit_changes_new_dials_and_keeps_established_tcp() {
    let (addr, worker) = fixture(listener(), |mut s| {
        let mut data = Vec::new();
        s.read_to_end(&mut data).unwrap();
        assert_eq!(data, b"beforeafter");
        s.write_all(b"done").unwrap();
    });
    let c = core("SELECT,入口,出口\nSELECT,出口,DIRECT,REJECT\nMATCH,入口");
    let mut client = open(&c);
    let request = format!("CONNECT {addr} HTTP/1.1\r\n\r\n");
    write!(client, "{request}before").unwrap();
    expect(&client, OK);
    assert!(c.select("出口", "REJECT").unwrap());
    assert!(c.select("出口", "入口").is_err());
    assert_eq!(c.selected("入口").as_deref(), Some("出口"));
    assert_eq!(c.selected("出口").as_deref(), Some("REJECT"));
    let mut second = open(&c);
    second.write_all(request.as_bytes()).unwrap();
    expect(&second, b"HTTP/1.1 403 ");
    client.write_all(b"after").unwrap();
    client.shutdown(Shutdown::Write).unwrap();
    expect(&client, b"done");
    worker.join().unwrap();
    c.stop().unwrap();
}

#[test]
fn connect_response_sequence_interoperates_with_fixed_local_peer() {
    let (addr, worker) = fixture(listener(), |mut s| {
        expect(&s, CONNECT);
        s.write_all(b"HTTP/1.1 103 Hint\r\n\r\nHTTP/1.1 204 No Content\r\n\r\nfirst")
            .unwrap();
        expect(&s, b"ping");
        s.write_all(b"pong").unwrap();
    });
    let c = core(&format!("HTTP,fixture,{addr}\nMATCH,fixture"));
    let mut client = open(&c);
    client.write_all(&[CONNECT, b"ping"].concat()).unwrap();
    expect(&client, OK);
    expect(&client, b"firstpong");
    drop(client);
    worker.join().unwrap();
    until(|| c.stats().completed == 1);
    assert_eq!((c.stats().uploaded, c.stats().downloaded), (4, 9));
    c.stop().unwrap();
}

#[test]
fn connect_interim_then_refusal_does_not_connect_directly() {
    let decoy = listener();
    let authority = decoy.local_addr().unwrap();
    let request = format!("CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\n\r\n");
    let expected = request.clone();
    let (addr, worker) = fixture(listener(), move |mut s| {
        expect(&s, expected.as_bytes());
        s.write_all(b"HTTP/1.1 103 Hint\r\n\r\nHTTP/1.1 407 Refused\r\n\r\n")
            .unwrap();
    });
    let c = core(&format!("HTTP,fixture,{addr}\nMATCH,fixture"));
    let mut client = open(&c);
    client.write_all(request.as_bytes()).unwrap();
    expect(&client, b"HTTP/1.1 502 ");
    worker.join().unwrap();
    decoy.set_nonblocking(true).unwrap();
    assert_eq!(
        decoy.accept().unwrap_err().kind(),
        std::io::ErrorKind::WouldBlock
    );
    c.stop().unwrap();
}

#[test]
fn validated_upstream_socks_failure_reaches_socks_client_only() {
    for status in [2, 3, 4, 5, 6, 7, 8, 9] {
        let decoy = listener();
        let port = decoy.local_addr().unwrap().port().to_be_bytes();
        let (addr, worker) = fixture(listener(), move |mut peer| {
            expect(&peer, &[5, 1, 0]);
            peer.write_all(&[5, 0]).unwrap();
            expect(&peer, &[5, 1, 0, 1, 127, 0, 0, 1, port[0], port[1]]);
            peer.write_all(&[5, status, 0, 1, 0, 0, 0, 0, 0, 0])
                .unwrap();
        });
        let c = core(&format!("SOCKS5,fixture,{addr}\nMATCH,fixture"));
        let mut client = open(&c);
        client
            .write_all(&[5, 1, 0, 5, 1, 0, 1, 127, 0, 0, 1, port[0], port[1]])
            .unwrap();
        let expected = [
            5,
            0,
            5,
            if status <= 8 { status } else { 1 },
            0,
            1,
            0,
            0,
            0,
            0,
            0,
            0,
        ];
        expect(&client, &expected);
        worker.join().unwrap();
        decoy.set_nonblocking(true).unwrap();
        assert_eq!(
            decoy.accept().unwrap_err().kind(),
            std::io::ErrorKind::WouldBlock
        );
        c.stop().unwrap();
    }
}

#[test]
fn upstream_socks_policy_refusal_preserves_http_bad_gateway() {
    let decoy = listener();
    let authority = decoy.local_addr().unwrap();
    let port = authority.port().to_be_bytes();
    let request = format!("CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\n\r\n");
    let (addr, worker) = fixture(listener(), move |mut peer| {
        expect(&peer, &[5, 1, 0]);
        peer.write_all(&[5, 0]).unwrap();
        expect(&peer, &[5, 1, 0, 1, 127, 0, 0, 1, port[0], port[1]]);
        peer.write_all(&[5, 2, 0, 1, 0, 0, 0, 0, 0, 0])
            .unwrap();
    });
    let c = core(&format!("SOCKS5,fixture,{addr}\nMATCH,fixture"));
    let mut client = open(&c);
    client.write_all(request.as_bytes()).unwrap();
    expect(&client, b"HTTP/1.1 502 ");
    worker.join().unwrap();
    decoy.set_nonblocking(true).unwrap();
    assert_eq!(
        decoy.accept().unwrap_err().kind(),
        std::io::ErrorKind::WouldBlock
    );
    c.stop().unwrap();
}
