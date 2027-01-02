#[cfg(target_vendor = "apple")]
#[path = "../src/darwin.rs"]
mod darwin;

use std::io::{ErrorKind, Read, Write};
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};
use weave_core::{Core, Network, Policy};

const LOCAL: Ipv4Addr = Ipv4Addr::LOCALHOST;
const WAIT: Duration = Duration::from_secs(4);
const DIRECT: &str = "NETWORK,UDP,DIRECT\nMATCH,REJECT";

fn run(text: &str) -> Core {
    Core::bind(0, Policy::compile(text).unwrap(), 128).unwrap()
}

fn until(done: impl Fn() -> bool) {
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < WAIT, "timed out waiting for worker");
        thread::sleep(Duration::from_millis(2));
    }
}

fn socket() -> UdpSocket {
    let s = UdpSocket::bind((LOCAL, 0)).unwrap();
    #[cfg(target_vendor = "apple")]
    darwin::udp_send_buffer(&s).unwrap();
    s.set_read_timeout(Some(WAIT)).unwrap();
    s
}

fn expect<const N: usize>(mut s: &TcpStream, bytes: [u8; N]) {
    let mut reply = [0; N];
    s.read_exact(&mut reply).unwrap();
    assert_eq!(reply, bytes);
}

fn request(core: &Core, ip: Ipv4Addr, port: u16) -> TcpStream {
    let mut s = TcpStream::connect(core.addr()).unwrap();
    s.set_read_timeout(Some(WAIT)).unwrap();
    s.write_all(&[5, 1, 0]).unwrap();
    expect(&s, [5, 0]);
    let mut msg = vec![5, 3, 0, 1];
    msg.extend(ip.octets());
    msg.extend(port.to_be_bytes());
    s.write_all(&msg).unwrap();
    s
}

fn association(core: &Core, declare: bool) -> (TcpStream, UdpSocket) {
    let s = socket();
    let mut ctrl = if declare {
        request(core, LOCAL, s.local_addr().unwrap().port())
    } else {
        request(core, Ipv4Addr::UNSPECIFIED, 0)
    };
    expect(&ctrl, [5, 0, 0, 1, 127, 0, 0, 1]);
    let mut port = [0; 2];
    ctrl.read_exact(&mut port).unwrap();
    s.connect((LOCAL, u16::from_be_bytes(port))).unwrap();
    (ctrl, s)
}

fn packet(dest: SocketAddr, data: &[u8]) -> Vec<u8> {
    let mut frame = vec![0, 0, 0];
    match dest {
        SocketAddr::V4(v) => {
            frame.push(1);
            frame.extend(v.ip().octets());
        }
        SocketAddr::V6(v) => {
            frame.push(4);
            frame.extend(v.ip().octets());
        }
    }
    frame.extend(dest.port().to_be_bytes());
    frame.extend(data);
    frame
}

fn recv(s: &UdpSocket, expected: &[u8]) -> SocketAddr {
    let mut buf = vec![0; 65535];
    let (n, src) = s.recv_from(&mut buf).unwrap();
    assert_eq!(n, expected.len());
    assert!(&buf[..n] == expected, "datagram contents changed");
    src
}

fn exchange(s: &UdpSocket, dest: &UdpSocket, data: &[u8]) {
    let frame = packet(dest.local_addr().unwrap(), data);
    s.send(&frame).unwrap();
    let from = recv(dest, data);
    dest.send_to(data, from).unwrap();
    recv(s, &frame);
}

fn empty(s: &UdpSocket) {
    s.set_nonblocking(true).unwrap();
    assert_eq!(
        s.recv_from(&mut [0; 10]).unwrap_err().kind(),
        ErrorKind::WouldBlock
    );
    s.set_nonblocking(false).unwrap();
}

#[test]
fn network_and_port_rules_are_ordered() {
    let p=Policy::compile("DOMAIN,first.test,DIRECT\nAND,((NETWORK,UDP),(DST-PORT,443/3478-3479)),REJECT\nNETWORK,UDP,DIRECT\nMATCH,REJECT").unwrap();
    assert_eq!(
        p.route_network("first.test", 443, Network::Udp),
        Some("DIRECT")
    );
    for port in [443, 3478, 3479] {
        assert_eq!(
            p.route_network("other.test", port, Network::Udp),
            Some("REJECT")
        );
    }
    assert_eq!(
        p.route_network("other.test", 53, Network::Udp),
        Some("DIRECT")
    );
    assert_eq!(p.route("other.test", 53), Some("REJECT"));
    for rule in [
        "NETWORK,unknown,DIRECT",
        "AND,((NETWORK,UDP),(DST-PORT,443),REJECT",
        "AND,((NETWORK,UDP),(DST-PORT,0)),DIRECT",
    ] {
        assert!(Policy::compile(&format!("{rule}\nMATCH,DIRECT")).is_err());
    }
}

#[test]
fn preserves_ipv4_ipv6_boundaries_and_control_lifetime() {
    let c = run(DIRECT);
    let (ctrl, s) = association(&c, false);
    let a = socket();
    let b = UdpSocket::bind((Ipv6Addr::LOCALHOST, 0)).unwrap();
    #[cfg(target_vendor = "apple")]
    darwin::udp_send_buffer(&b).unwrap();
    b.set_read_timeout(Some(WAIT)).unwrap();
    for len in [0, 1, 512, 1200, 8192, 32768] {
        let bytes = vec![0xa5; len];
        exchange(&s, &a, &bytes);
        exchange(&s, &b, &bytes);
    }
    drop(ctrl);
    until(|| c.stats().active == 0);
    let st = c.stats();
    assert_eq!(st.udp_sent, 12);
    assert_eq!(st.udp_received, 12);
    assert_eq!(st.uploaded, 2 * (1 + 512 + 1200 + 8192 + 32768));
    assert_eq!(st.downloaded, st.uploaded);
    assert_eq!(st.completed, 1);
    assert_eq!(st.udp_errors, 0);
    c.stop().unwrap();
}

#[test]
fn interleaved_datagrams_do_not_block_on_unanswered_targets() {
    let c = run(DIRECT);
    let (_ctrl, s) = association(&c, true);
    let servers = (0..32).map(|_| socket()).collect::<Vec<_>>();
    let mut senders = Vec::new();
    for (i, server) in servers.iter().enumerate() {
        s.send(&packet(server.local_addr().unwrap(), &[i as u8]))
            .unwrap();
        senders.push(recv(server, &[i as u8]));
    }
    let excess = socket();
    s.send(&packet(excess.local_addr().unwrap(), b"over"))
        .unwrap();
    until(|| c.stats().udp_dropped == 1);
    empty(&excess);
    for i in (0..32).rev() {
        let bytes = [i as u8; 16];
        servers[i].send_to(&bytes, senders[i]).unwrap();
        recv(&s, &packet(servers[i].local_addr().unwrap(), &bytes));
    }
    c.stop().unwrap();
}

#[test]
fn reject_bad_sources_fragments_truncation_and_forbidden_routes() {
    let c =
        run("AND,((NETWORK,UDP),(DST-PORT,443)),REJECT\nDOMAIN,blocked.test,REJECT\nMATCH,DIRECT");
    let other = request(&c, Ipv4Addr::new(127, 0, 0, 2), 0);
    expect(&other, [5, 2]);
    let (_ctrl, s) = association(&c, true);
    let dest = socket();
    let good = packet(dest.local_addr().unwrap(), b"ping");
    let unrelated = socket();
    unrelated.send_to(&good, s.peer_addr().unwrap()).unwrap();
    let mut bad = vec![
        vec![],
        vec![0, 0, 0, 9],
        vec![0, 0, 0, 3, 255],
        vec![0, 0, 0, 1, 127, 0, 0, 1, 0, 0],
        b"\0\0\0\x03\x0cblocked.test\x00\x50".to_vec(),
        packet((LOCAL, 443).into(), b"block"),
    ];
    for i in 0..3 {
        let mut msg = good.clone();
        msg[i] = 1;
        bad.push(msg);
    }
    for n in 0..10 {
        bad.push(good[..n].to_vec());
    }
    for msg in &bad {
        s.send(msg).unwrap();
    }
    until(|| c.stats().udp_dropped == bad.len() as u64 + 1);
    assert_eq!(c.stats().udp_sent, 0);
    empty(&dest);
    exchange(&s, &dest, b"ok");
}

#[test]
fn reload_discards_late_replies_and_preserves_session_after_invalid_update() {
    let c = run(DIRECT);
    let (_ctrl, s) = association(&c, false);
    let dest = socket();
    let msg = packet(dest.local_addr().unwrap(), b"one");
    s.send(&msg).unwrap();
    let old = recv(&dest, b"one");
    c.reload("MATCH,REJECT").unwrap();
    dest.send_to(b"late", old).unwrap();
    s.send(&msg).unwrap();
    until(|| c.stats().udp_dropped == 1);
    empty(&s);
    empty(&dest);
    c.reload(DIRECT).unwrap();
    assert!(c.reload("MATCH,missing").is_err());
    exchange(&s, &dest, b"next");
    let other = socket();
    other.send_to(&msg, s.peer_addr().unwrap()).unwrap();
    until(|| c.stats().udp_dropped == 2);
    empty(&dest);
}

#[test]
fn socks_chain_and_no_http_downgrade() {
    let inner = run(DIRECT);
    let c = run(&format!(
        "SOCKS5,x,{}\nNETWORK,UDP,x\nMATCH,REJECT",
        inner.addr()
    ));
    let (ctrl, s) = association(&c, false);
    let d = socket();
    for i in 0..32 {
        exchange(&s, &d, &[i; 1232]);
    }
    assert_eq!(inner.stats().udp_sent, 32);
    c.reload("HTTP,x,127.0.0.1:1\nMATCH,x").unwrap();
    s.send(&packet(d.local_addr().unwrap(), b"deny")).unwrap();
    until(|| c.stats().udp_dropped == 1 && inner.stats().active == 0);
    empty(&d);
    drop(ctrl);
    until(|| c.stats().active == 0);
}

#[test]
fn authenticated_socks_keeps_domain_and_accepts_unspecified_relay_ip() {
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let c = run(&format!(
        "SOCKS5,x,{},u,p\nDOMAIN-SUFFIX,invalid,x\nMATCH,REJECT",
        server.local_addr().unwrap()
    ));
    let (ctrl, s) = association(&c, false);
    let frame = b"\0\0\0\x03\x0ffixture.invalid\x01\xbbdata";
    s.send(frame).unwrap();
    let (mut tcp, _) = server.accept().unwrap();
    tcp.set_read_timeout(Some(WAIT)).unwrap();
    expect(&tcp, [5, 1, 2]);
    tcp.write_all(&[5, 2]).unwrap();
    expect(&tcp, [1, 1, b'u', 1, b'p']);
    tcp.write_all(&[1, 0]).unwrap();
    expect(&tcp, [5, 3, 0, 1, 0, 0, 0, 0, 0, 0]);
    let relay = socket();
    let mut reply = vec![5, 0, 0, 1, 0, 0, 0, 0];
    reply.extend(relay.local_addr().unwrap().port().to_be_bytes());
    tcp.write_all(&reply).unwrap();
    let sender = recv(&relay, frame);
    relay.send_to(&[0, 0, 1, 3], sender).unwrap();
    relay.send_to(frame, sender).unwrap();
    recv(&s, frame);
    assert_eq!(c.stats().udp_dropped, 1);
    drop(ctrl);
    until(|| c.stats().active == 0);
}

#[test]
fn refused_associate_never_falls_back_to_direct() {
    let upstream = TcpListener::bind((LOCAL, 0)).unwrap();
    let c = run(&format!(
        "SOCKS5,x,{}\nMATCH,x",
        upstream.local_addr().unwrap()
    ));
    let (_ctrl, s) = association(&c, false);
    let dest = socket();
    s.send(&packet(dest.local_addr().unwrap(), b"deny"))
        .unwrap();
    let (mut tcp, _) = upstream.accept().unwrap();
    tcp.set_read_timeout(Some(WAIT)).unwrap();
    expect(&tcp, [5, 1, 0]);
    tcp.write_all(&[5, 0]).unwrap();
    expect(&tcp, [5, 3, 0, 1, 0, 0, 0, 0, 0, 0]);
    tcp.write_all(&[5, 7, 0, 1, 0, 0, 0, 0, 0, 0]).unwrap();
    until(|| c.stats().udp_errors == 1);
    assert_eq!(c.stats().udp_sent, 0);
    empty(&dest);
}

#[test]
fn stop_closes_idle_associations_and_active_upstreams() {
    let inner = run(DIRECT);
    let c = run(&format!("SOCKS5,x,{}\nMATCH,x", inner.addr()));
    let sessions: Vec<_> = (0..16).map(|_| association(&c, false)).collect();
    let dest = socket();
    for (_, s) in sessions.iter().take(8) {
        exchange(s, &dest, b"ping");
    }
    c.stop().unwrap();
    until(|| inner.stats().active == 0);
    assert_eq!(inner.stats().completed, 8);
}

#[test]
fn reload_during_upstream_handshake_cancels_the_pending_datagram() {
    let server = TcpListener::bind((LOCAL, 0)).unwrap();
    let c = run(&format!(
        "SOCKS5,x,{}\nMATCH,x",
        server.local_addr().unwrap()
    ));
    let (_ctrl, s) = association(&c, false);
    let dest = socket();
    s.send(&packet(dest.local_addr().unwrap(), b"pending"))
        .unwrap();
    let (mut tcp, _) = server.accept().unwrap();
    tcp.set_read_timeout(Some(WAIT)).unwrap();
    expect(&tcp, [5, 1, 0]);
    tcp.write_all(&[5, 0]).unwrap();
    expect(&tcp, [5, 3, 0, 1, 0, 0, 0, 0, 0, 0]);
    c.reload("MATCH,REJECT").unwrap();
    let relay = socket();
    let mut response = vec![5, 0, 0, 1, 127, 0, 0, 1];
    response.extend(relay.local_addr().unwrap().port().to_be_bytes());
    tcp.write_all(&response).unwrap();
    until(|| c.stats().udp_sent + c.stats().udp_dropped > 0);
    assert_eq!(c.stats().udp_sent, 0);
    assert_eq!(tcp.read(&mut [0]).unwrap(), 0);
    empty(&relay);
    empty(&dest);
}

#[test]
fn selecting_a_different_exit_retires_udp_paths() {
    let c = run("SELECT,出口,DIRECT,REJECT\nMATCH,出口");
    let (_ctrl, s) = association(&c, false);
    let dest = socket();
    let msg = packet(dest.local_addr().unwrap(), b"one");
    s.send(&msg).unwrap();
    let old = recv(&dest, b"one");
    assert!(!c.select("出口", "DIRECT").unwrap());
    assert!(c.select("出口", "missing").is_err());
    dest.send_to(b"one", old).unwrap();
    recv(&s, &msg);
    assert!(c.select("出口", "REJECT").unwrap());
    dest.send_to(b"late", old).unwrap();
    s.send(&msg).unwrap();
    until(|| c.stats().udp_dropped == 1);
    empty(&s);
    empty(&dest);
    assert!(c.select("出口", "DIRECT").unwrap());
    exchange(&s, &dest, b"next");
}
