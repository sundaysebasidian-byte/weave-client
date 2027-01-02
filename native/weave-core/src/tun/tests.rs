use super::*;
use crate::{policy::Host, Core};
use packet::{FIN, PSH};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::thread;

const LOCAL: Ipv4Addr = Ipv4Addr::LOCALHOST;
const WAIT: Duration = Duration::from_secs(4);
const Q: &[u8] = b"\0\x1b\x01\x02\x01\0\0\x01\0\0\0\0\0\0\x04item\x04test\0\0\x01\0\x01";

fn from_client(destination: SocketAddr) -> Flow {
    Flow {
        client: destination,
        remote: "10.0.0.1:10001".parse().unwrap(),
    }
}

fn pump(tun: &mut Tun) -> Vec<u8> {
    let start = Instant::now();
    let mut recv = Vec::new();
    while recv.is_empty() {
        assert!(start.elapsed() < WAIT, "{:?}", tun.stats());
        tun.poll(Duration::from_millis(30), |data| {
            recv.extend_from_slice(data)
        })
        .unwrap();
    }
    recv
}

fn segment(raw: &[u8]) -> Segment<'_> {
    let (_, Transport::Tcp(tcp)) = packet::parse(raw).unwrap() else {
        panic!()
    };
    tcp
}

fn send(tun: &mut Tun, key: Flow, seg: Segment<'_>) -> Vec<Vec<u8>> {
    let mut input = Vec::new();
    key.tcp(&mut input, seg);
    let mut packets = Vec::new();
    tun.input(&input, |data| packets.push(data.to_vec()))
        .unwrap();
    packets
}

fn hello() -> Segment<'static> {
    Segment {
        seq: u32::MAX - 5,
        ack: 0,
        flags: SYN,
        window: 4096,
        mss: Some(1200),
        sack: Default::default(),
        data: &[],
    }
}

#[test]
fn udp_direct_and_upstream_socks_preserve_source_and_revoke_on_reload() {
    let rules = "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT";
    let core = Core::bind(0, Policy::compile(rules).unwrap(), 8).unwrap();
    let proxy = format!("SOCKS5,lab,{}\nMATCH,lab", core.addr());
    for policy in [rules, &proxy] {
        let echo = UdpSocket::bind((LOCAL, 0)).unwrap();
        echo.set_read_timeout(Some(WAIT)).unwrap();
        let key = from_client(echo.local_addr().unwrap());
        let task = thread::spawn(move || {
            let mut buf = [0; 32];
            let (n, from) = echo.recv_from(&mut buf).unwrap();
            assert_eq!(&buf[..n], b"weave");
            echo.send_to(b"verified", from).unwrap();
        });
        let mut tun = Tun::new(Policy::compile(policy).unwrap(), 1500, 8).unwrap();
        let mut input = Vec::new();
        key.udp(&mut input, b"weave");
        tun.input(&input, |_| panic!()).unwrap();
        let recv = pump(&mut tun);
        let (addr, Transport::Udp(payload)) = packet::parse(&recv).unwrap() else {
            panic!()
        };
        assert_eq!(addr, key);
        assert_eq!(payload, b"verified");
        assert_eq!(tun.stats().active_udp, 1);
        task.join().unwrap();
        tun.apply_policy(Policy::compile("MATCH,REJECT").unwrap());
        tun.input(&input, |_| panic!()).unwrap();
        let s = tun.stats();
        assert_eq!(
            (
                s.active_udp,
                s.rejected,
                s.failed,
                s.udp_sent,
                s.udp_received
            ),
            (0, 1, 0, 1, 1)
        );
    }
    core.stop().unwrap();
}

#[test]
fn dns_tcp_partial_duplicate_and_zero_window_with_sequence_wrap() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1280, 1).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let syn = hello();
    let reply = send(&mut tun, key, syn);
    let welcome = segment(&reply[0]);
    assert_eq!(
        (welcome.flags, welcome.ack, welcome.mss),
        (SYN | ACK, u32::MAX - 4, Some(1240))
    );
    assert_eq!(send(&mut tun, key, syn), reply);
    let mut data = Segment {
        seq: welcome.ack,
        ack: welcome.seq.wrapping_add(1),
        flags: PSH | ACK,
        window: 0,
        mss: None,
        sack: Default::default(),
        data: &Q[..7],
    };
    let first = send(&mut tun, key, data);
    assert_eq!(segment(&first[0]).ack, 2);
    assert_eq!(send(&mut tun, key, data), first);
    data.seq = 3;
    data.data = &Q[8..];
    assert_eq!(send(&mut tun, key, data), first);
    data.seq = 0;
    data.data = &Q[5..];
    let second = send(&mut tun, key, data);
    assert_eq!(segment(&second[0]).ack, 24);
    assert_eq!(tun.stats().dns_questions, 1);
    data.seq = 24;
    data.flags = ACK;
    data.data = &[];
    data.window = 10;
    let first_reply = send(&mut tun, key, data);
    let prefix = segment(&first_reply[0]);
    assert_eq!(prefix.data.len(), 10);
    assert_eq!(prefix.data[..4], [0, 43, 1, 2]);
    data.ack = data.ack.wrapping_add(10);
    data.window = 4096;
    let tail = send(&mut tun, key, data);
    let tail = segment(&tail[0]);
    assert_eq!(tail.data.len(), 35);
    assert_eq!(tail.data[31..], [198, 18, 0, 4]);
    data.flags |= FIN;
    data.ack = data.ack.wrapping_add(35);
    let finish = send(&mut tun, key, data);
    assert_eq!(segment(&finish[0]).flags, ACK | FIN);
    data.flags = ACK;
    data.seq += 1;
    data.ack = data.ack.wrapping_add(1);
    assert!(send(&mut tun, key, data).is_empty());
    assert_eq!(tun.stats().active_tcp, 0);
    assert_eq!(tun.stats().tcp_uploaded, Q.len() as u64);
}

#[test]
fn unassigned_virtual_ips_and_domain_without_a_resolver_never_dial() {
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 4).unwrap();
    let ip = "198.18.0.4".parse().unwrap();
    let key = from_client(SocketAddr::new(ip, 8080));
    let syn = hello();
    let denied = send(&mut tun, key, syn);
    assert_eq!(segment(&denied[0]).flags, ACK | RST);
    tun.engine.names.reply(&Q[2..], Instant::now()).unwrap();
    assert!(
        matches!(tun.engine.names.host(ip,Instant::now()),Some(Host::Name(n)) if n=="item.test")
    );
    assert_eq!(send(&mut tun, key, syn), denied);
    assert_eq!((tun.stats().rejected, tun.stats().connecting), (2, 0));
}

#[test]
fn a_lost_final_ack_does_not_occupy_a_live_socket_slot() {
    use std::io::{Read, Write};
    let server = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(server.local_addr().unwrap());
    let next = from_client("198.18.0.2:53".parse().unwrap());
    for body in [&[][..], b"tail"] {
        let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 1).unwrap();
        assert!(send(&mut tun, key, hello()).is_empty());
        let welcome = pump(&mut tun);
        let syn = segment(&welcome);
        let (mut peer, _) = server.accept().unwrap();
        peer.set_read_timeout(Some(WAIT)).unwrap();
        let fin = Segment {
            seq: syn.ack,
            ack: syn.seq.wrapping_add(1),
            flags: FIN | ACK,
            window: 4096,
            mss: None,
            sack: Default::default(),
            data: &[],
        };
        assert_eq!(segment(&send(&mut tun, key, fin)[0]).flags, ACK);
        assert_eq!(peer.read(&mut [0]).unwrap(), 0);
        peer.write_all(body).unwrap();
        if !body.is_empty() {
            assert_eq!(segment(&pump(&mut tun)).data, body);
        }
        drop(peer);
        let end = pump(&mut tun);
        let close = segment(&end);
        assert_eq!(close.flags, FIN | ACK);
        let mut ack = Segment {
            flags: ACK,
            seq: fin.seq.wrapping_add(1),
            ack: close.seq,
            ..fin
        };
        if !body.is_empty() {
            assert_eq!(tun.stats().active_tcp, 1);
            assert_eq!(segment(&send(&mut tun, next, hello())[0]).flags, RST | ACK);
            assert!(send(&mut tun, key, ack).is_empty());
        }
        assert_eq!((tun.stats().active_tcp, tun.tcp_buffer_bytes()), (0, 0));
        let reply = send(&mut tun, next, hello());
        assert_eq!(segment(&reply[0]).flags, SYN | ACK);
        // Keep the new session established while the first FIN is retransmitted.
        let welcome = segment(&reply[0]);
        assert!(send(
            &mut tun,
            next,
            Segment {
                seq: welcome.ack,
                ack: welcome.seq.wrapping_add(1),
                ..ack
            }
        )
        .is_empty());
        let resent = pump(&mut tun);
        assert_eq!(resent, end);
        assert_eq!(tun.stats().tcp_retransmits, 1);
        ack.ack = ack.ack.wrapping_add(1);
        assert!(send(&mut tun, key, ack).is_empty());
        assert_eq!(tun.stats().active_tcp, 1);
        assert_eq!(tun.stats().failed, 0);
    }
}

#[test]
fn a_full_adapter_holds_only_bounded_authorized_tcp_opens() {
    let server = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(server.local_addr().unwrap());
    let occupied = from_client("198.18.0.2:53".parse().unwrap());
    let policy = Policy::compile("IP-CIDR,127.0.0.1/32,DIRECT,no-resolve\nMATCH,REJECT").unwrap();
    let mut tun = Tun::new(policy, 1500, 1).unwrap();
    let response = send(&mut tun, occupied, hello());
    let close = Segment {
        flags: RST,
        seq: segment(&response[0]).ack,
        ..hello()
    };
    let blocked = from_client("192.0.2.1:443".parse().unwrap());
    assert_eq!(
        segment(&send(&mut tun, blocked, hello())[0]).flags,
        RST | ACK
    );
    for _ in 0..2 {
        assert!(send(&mut tun, key, hello()).is_empty());
    }
    let mut another = key;
    another.remote.set_port(15000);
    assert_eq!(
        segment(&send(&mut tun, another, hello())[0]).flags,
        RST | ACK
    );
    assert_eq!(
        (
            tun.stats().active_tcp,
            tun.stats().connecting,
            tun.stats().overloaded
        ),
        (1, 1, 1)
    );
    let cancel = Segment {
        flags: RST,
        ..hello()
    };
    assert!(send(&mut tun, key, cancel).is_empty());
    assert_eq!(tun.stats().connecting, 0);
    assert!(send(&mut tun, key, hello()).is_empty());
    assert!(send(&mut tun, occupied, close).is_empty());
    assert_eq!(segment(&pump(&mut tun)).flags, SYN | ACK);
    assert_eq!((tun.stats().active_tcp, tun.stats().connecting), (1, 0));
    assert!(send(&mut tun, another, hello()).is_empty());
    tun.engine.backlog.front_mut().unwrap().received -= SYN_WAIT;
    let mut expired = Vec::new();
    tun.poll(WAIT, |frame| expired.push(frame.to_vec()))
        .unwrap();
    assert_eq!(expired.len(), 1);
    assert_eq!(segment(&expired[0]).flags, RST | ACK);
    assert_eq!(
        (
            tun.stats().active_tcp,
            tun.stats().connecting,
            tun.stats().overloaded
        ),
        (1, 0, 2)
    );
    assert!(send(&mut tun, another, hello()).is_empty());
    tun.apply_policy(Policy::compile("MATCH,REJECT").unwrap());
    assert_eq!(tun.stats().connecting, 0);
}

#[test]
fn admission_is_bounded_and_reset_frees_the_slot() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let a = from_client("198.18.0.2:53".parse().unwrap());
    let mut b = a;
    b.remote.set_port(10002);
    let syn = hello();
    let response = send(&mut tun, a, syn);
    let next = segment(&response[0]).ack;
    assert_eq!(segment(&send(&mut tun, b, syn)[0]).flags, RST | ACK);
    assert_eq!(tun.stats().overloaded, 1);
    // Ambient services outside the permitted routes are rejected even at capacity.
    let mut packet = Vec::new();
    from_client("198.18.0.255:137".parse().unwrap()).udp(&mut packet, b"other");
    tun.input(&packet, |_| panic!()).unwrap();
    assert_eq!((tun.stats().rejected, tun.stats().overloaded), (1, 1));
    assert!(send(
        &mut tun,
        a,
        Segment {
            seq: next,
            flags: RST,
            ..syn
        }
    )
    .is_empty());
    assert_eq!(segment(&send(&mut tun, b, syn)[0]).flags, SYN | ACK);
    assert_eq!(tun.stats().active_tcp, 1);
}

#[test]
fn adapter_wakes_the_owner_without_submitting_a_network_packet() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let wake = tun.waker();
    let start = Instant::now();
    let notifier = thread::spawn(move || wake.wake().unwrap());
    tun.poll(WAIT, |_| panic!()).unwrap();
    notifier.join().unwrap();
    assert!(start.elapsed() < WAIT);
    assert_eq!(tun.stats().received, 0);
}

#[test]
fn retransmit_a_gap_once_after_three_duplicate_acknowledgements() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 4).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let syn = Segment {
        mss: Some(8),
        ..hello()
    };
    let handshake = send(&mut tun, key, syn);
    let ready = segment(&handshake[0]);
    let mut ack = Segment {
        seq: ready.ack,
        ack: ready.seq.wrapping_add(1),
        flags: ACK,
        window: 4096,
        mss: None,
        sack: Default::default(),
        data: Q,
    };
    let data = send(&mut tun, key, ack);
    assert_eq!(data.len(), 6);
    tun.trim_memory();
    ack.seq = ack.seq.wrapping_add(Q.len() as u32);
    ack.data = &[];
    for n in 1..=6 {
        let replies = send(&mut tun, key, ack);
        if n == 3 {
            assert_eq!(replies, vec![data[0].clone()]);
        } else {
            assert!(replies.is_empty());
        }
    }
    assert_eq!(tun.stats().tcp_retransmits, 1);
    let old_ack = ack.ack;
    ack.ack = ack.ack.wrapping_add(45);
    assert!(send(&mut tun, key, ack).is_empty());
    let old = Segment {
        ack: old_ack,
        data: Q,
        ..ack
    };
    let next = send(&mut tun, key, old);
    assert_eq!(segment(&next[0]).ack, ack.seq.wrapping_add(Q.len() as u32));
    assert_eq!(tun.stats().dns_questions, 2);
}

#[test]
fn partial_acks_repair_several_gaps_without_a_timer_or_duplicate_repair() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 4).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let handshake = send(
        &mut tun,
        key,
        Segment {
            mss: Some(8),
            ..hello()
        },
    );
    let ready = segment(&handshake[0]);
    let start = ready.seq.wrapping_add(1);
    let mut ack = Segment {
        seq: ready.ack,
        ack: start,
        flags: ACK,
        window: 4096,
        mss: None,
        sack: Default::default(),
        data: Q,
    };
    let data = send(&mut tun, key, ack);
    assert_eq!(data.len(), 6);
    ack.seq = ack.seq.wrapping_add(Q.len() as u32);
    ack.data = &[];
    for _ in 0..2 {
        assert!(send(&mut tun, key, ack).is_empty());
    }
    assert_eq!(send(&mut tun, key, ack), [data[0].clone()]);
    for offset in [2, 4] {
        ack.ack = start.wrapping_add(offset * 8);
        assert_eq!(send(&mut tun, key, ack), [data[offset as usize].clone()]);
        for _ in 0..5 {
            assert!(send(&mut tun, key, ack).is_empty());
        }
    }
    ack.ack = start.wrapping_add(45);
    assert!(send(&mut tun, key, ack).is_empty());
    assert_eq!(tun.stats().tcp_retransmits, 3);
    let next = send(&mut tun, key, Segment { data: Q, ..ack });
    assert_eq!(segment(&next[0]).seq, ack.ack);
}

// Darwin can repeat its FIN while advancing ACKs for the opposite direction.
#[test]
fn repeated_fin_carries_fresh_ack_after_half_close() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let response = send(&mut tun, key, hello());
    let syn = segment(&response[0]);
    let request = Segment {
        seq: syn.ack,
        ack: syn.seq.wrapping_add(1),
        flags: ACK | FIN | PSH,
        window: 65535,
        mss: None,
        sack: Default::default(),
        data: Q,
    };
    let response = send(&mut tun, key, request);
    assert_eq!(response.len(), 2);
    let fin = segment(&response[1]);
    assert_eq!(fin.flags, ACK | FIN);
    let again = Segment {
        seq: fin.ack.wrapping_sub(1),
        ack: fin.seq,
        flags: ACK | FIN,
        data: &[],
        ..request
    };
    let reply = send(&mut tun, key, again);
    assert_eq!(segment(&reply[0]).ack, fin.ack);
    assert_eq!(tun.stats().active_tcp, 1);
    let last = Segment {
        ack: fin.seq.wrapping_add(1),
        ..again
    };
    send(&mut tun, key, last);
    let stats = tun.stats();
    assert_eq!(
        (
            stats.active_tcp,
            stats.tcp_retransmits,
            stats.dns_questions,
            stats.tcp_uploaded
        ),
        (0, 0, 1, Q.len() as u64)
    );
}

fn dns_frame(name: &str, kind: u16) -> Vec<u8> {
    let mut q = vec![0x1e, 0xce, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in name.split('.') {
        q.push(label.len() as u8);
        q.extend(label.as_bytes());
    }
    q.push(0);
    q.extend(kind.to_be_bytes());
    q.extend([0, 1]);
    q
}

fn local_lookup(tun: &mut Tun, host: &str, kind: u16) -> Option<Vec<u8>> {
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let mut data = vec![];
    key.udp(&mut data, &dns_frame(host, kind));
    let mut received = None;
    tun.input(&data, |packet| {
        let (_, Transport::Udp(answer)) = packet::parse(packet).unwrap() else {
            panic!()
        };
        assert_eq!(answer[..2], [0x1e, 0xce]);
        received = Some(answer.to_vec());
    })
    .unwrap();
    received
}

fn upstream_answer(server: &UdpSocket, flags: u8) {
    let mut q = [0; 512];
    let (n, peer) = server.recv_from(&mut q).unwrap();
    let mut reply = q[..n].to_vec();
    reply[2] = 0x81;
    reply[3] = 0x80 | flags;
    if flags == 0 {
        reply[7] = 1;
        reply.extend([192, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 192, 0, 2, 20]);
    }
    server.send_to(&reply, peer).unwrap();
}

fn real_dns() -> (Tun, UdpSocket) {
    let server = UdpSocket::bind((LOCAL, 0)).unwrap();
    server.set_read_timeout(Some(WAIT)).unwrap();
    let cfg=format!("DNS,{},A\nDNS-REAL,+.real.test\nDNS-REAL,*.lan\nDNS-HOST,localhost,127.0.0.1,::1\nMATCH,REJECT",server.local_addr().unwrap());
    (
        Tun::new(Policy::compile(&cfg).unwrap(), 1500, 4).unwrap(),
        server,
    )
}

#[test]
fn real_dns_misses_do_not_block_the_adapter_and_hot_reload_revokes_answers() {
    let (mut tun, server) = real_dns();
    // The upstream will not answer until the adapter has served the next questions.
    assert!(local_lookup(&mut tun, "a.real.test", 1).is_none());
    let local = local_lookup(&mut tun, "localhost", 28).unwrap();
    assert_eq!(
        &local[local.len() - 16..],
        &std::net::Ipv6Addr::LOCALHOST.octets()
    );
    for (id, host) in ["lan", "xreal.test", "lan.test"].iter().enumerate() {
        let v = local_lookup(&mut tun, host, 1).unwrap();
        assert_eq!(&v[v.len() - 4..], &[198, 18, 0, 4 + id as u8]);
    }
    upstream_answer(&server, 0);
    let data = pump(&mut tun);
    assert_eq!(&data[data.len() - 4..], &[192, 0, 2, 20]);
    let hit = local_lookup(&mut tun, "A.Real.test", 1).unwrap();
    assert_eq!(&hit[hit.len() - 4..], &[192, 0, 2, 20]);
    let nodata = local_lookup(&mut tun, "a.real.test", 28).unwrap();
    assert_eq!((nodata[3], nodata[7]), (0x80, 0));
    assert!(local_lookup(&mut tun, "printer.lan", 1).is_none());
    upstream_answer(&server, 3);
    let negative = pump(&mut tun);
    assert_eq!((negative[31], negative[35]), (0x83, 0));
    assert!(local_lookup(&mut tun, "real.test", 1).is_none());
    upstream_answer(&server, 0);
    tun.apply_policy(Policy::compile("MATCH,REJECT").unwrap());
    let stale = pump(&mut tun);
    assert_eq!((stale[31], stale[35]), (0x82, 0));
    assert_eq!(tun.stats().failed, 0);
}

#[test]
fn real_dns_over_tcp_preserves_order_when_a_query_and_fin_arrive_together() {
    let (mut tun, server) = real_dns();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let handshake = send(&mut tun, key, hello());
    let syn = segment(&handshake[0]);
    let q = dns_frame("real.test", 1);
    let mut pipelined = (q.len() as u16).to_be_bytes().to_vec();
    pipelined.extend(&q);
    pipelined.extend(Q);
    let request = Segment {
        seq: syn.ack,
        ack: syn.seq.wrapping_add(1),
        flags: ACK | FIN,
        window: 65000,
        mss: None,
        sack: Default::default(),
        data: &pipelined,
    };
    let first = send(&mut tun, key, request);
    assert_eq!(segment(&first[0]).flags, ACK);
    upstream_answer(&server, 0);
    let mut msgs = vec![];
    let start = Instant::now();
    while msgs.is_empty() {
        assert!(start.elapsed() < WAIT);
        tun.poll(Duration::from_millis(20), |p| msgs.push(p.to_vec()))
            .unwrap();
    }
    let data = segment(&msgs[0]).data;
    let end = usize::from(u16::from_be_bytes([data[0], data[1]])) + 2;
    assert_eq!(&data[2..4], &[0x1e, 0xce]);
    assert_eq!(&data[end - 4..end], &[192, 0, 2, 20]);
    assert_eq!(&data[end + 2..end + 4], &[1, 2]);
    assert_eq!(&data[data.len() - 4..], &[198, 18, 0, 4]);
    assert_eq!(segment(&msgs[1]).flags, ACK | FIN);
    assert_eq!(tun.stats().dns_questions, 2);
}

#[test]
fn oversized_real_dns_rrset_is_truncated_only_for_udp() {
    let ips = (1..=48)
        .map(|i| format!("192.0.2.{i}"))
        .collect::<Vec<_>>()
        .join(",");
    let cfg = format!("DNS,127.0.0.1:53,A\nDNS-HOST,full.test,{ips}\nMATCH,REJECT");
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), 1280, 4).unwrap();
    let q = dns_frame("full.test", 1);
    let hit = local_lookup(&mut tun, "full.test", 1).unwrap();
    assert_eq!((hit[2], hit[7], hit.len()), (0x83, 0, q.len()));
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let mut frame = vec![];
    let mut edns = q.clone();
    edns[11] = 1;
    edns.extend([0, 0, 41, 4, 208, 0, 0, 0, 0, 0, 0]);
    key.udp(&mut frame, &edns);
    let mut answer = vec![];
    tun.input(&frame, |p| answer.extend_from_slice(p)).unwrap();
    assert_eq!((answer[30], answer[35]), (0x81, 48));
    let handshake = send(&mut tun, key, hello());
    let syn = segment(&handshake[0]);
    let mut tcp = (q.len() as u16).to_be_bytes().to_vec();
    tcp.extend(q);
    let request = Segment {
        seq: syn.ack,
        ack: syn.seq.wrapping_add(1),
        flags: ACK,
        window: 65000,
        mss: None,
        sack: Default::default(),
        data: &tcp,
    };
    let response = send(&mut tun, key, request);
    let full = segment(&response[0]).data;
    assert_eq!((full[4], full[9]), (0x81, 48));
    assert_eq!(&full[full.len() - 4..], &[192, 0, 2, 48]);
}

#[test]
fn idle_tcp_flows_release_large_buffers_and_can_resume() {
    release_buffers(false);
}

#[test]
fn memory_pressure_releases_buffers_before_idle_timeout() {
    release_buffers(true);
}

fn release_buffers(trim: bool) {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 128).unwrap();
    let mut peers = Vec::new();
    let payload = Q.repeat(45);
    for i in 0..128 {
        let mut flow = from_client("198.18.0.2:53".parse().unwrap());
        flow.remote.set_port(14000 + i);
        let reply = send(&mut tun, flow, hello());
        let syn = segment(&reply[0]);
        let mut request = Segment {
            seq: syn.ack,
            ack: syn.seq.wrapping_add(1),
            flags: ACK,
            window: 65535,
            mss: None,
            sack: Default::default(),
            data: &[],
        };
        for _ in 0..5 {
            let frames = send(
                &mut tun,
                flow,
                Segment {
                    data: &payload,
                    ..request
                },
            );
            assert!(!frames.is_empty());
            request.seq = request.seq.wrapping_add(payload.len() as u32);
        }
        request.ack = request.ack.wrapping_add(45 * 45 * 5);
        assert!(send(&mut tun, flow, request).is_empty());
        peers.push((flow, request));
    }
    let bytes = tun.tcp_buffer_bytes();
    assert!(bytes >= 128 * 10000);
    let start = Instant::now();
    if trim {
        tun.trim_memory();
        assert_eq!(tun.tcp_buffer_bytes(), 0);
    }
    while tun.tcp_buffer_bytes() > 0 && start.elapsed() < Duration::from_secs(3) {
        tun.poll(Duration::from_millis(100), |_| {
            panic!("unexpected retransmission")
        })
        .unwrap();
    }
    println!(
        "TUN_BUFFERS active=128 before={bytes} after={} elapsed_ms={} trim={trim}",
        tun.tcp_buffer_bytes(),
        start.elapsed().as_millis()
    );
    assert_eq!(tun.stats().active_tcp, 128);
    assert_eq!(tun.tcp_buffer_bytes(), 0);
    for (flow, request) in peers {
        let reply = send(&mut tun, flow, Segment { data: Q, ..request });
        assert_eq!(segment(&reply[0]).data.len(), 45);
    }
}

#[test]
fn expired_udp_address_is_rechecked_off_thread_without_changing_the_source_port() {
    let dns = UdpSocket::bind((LOCAL, 0)).unwrap();
    dns.set_read_timeout(Some(WAIT)).unwrap();
    let echo = UdpSocket::bind((LOCAL, 0)).unwrap();
    echo.set_nonblocking(true).unwrap();
    let policy = Policy::compile(&format!(
        "DNS,{},A\nDOMAIN,item.test,DIRECT\nMATCH,REJECT",
        dns.local_addr().unwrap()
    ))
    .unwrap();
    let mut tun = Tun::new(policy, 1500, 4).unwrap();
    let addr = local_lookup(&mut tun, "item.test", 1).unwrap();
    let ip = Ipv4Addr::from(<[u8; 4]>::try_from(&addr[addr.len() - 4..]).unwrap());
    let key = from_client((ip, echo.local_addr().unwrap().port()).into());
    let mut first = None;
    for i in 0..2u8 {
        let mut packet = Vec::new();
        key.udp(&mut packet, &[i]);
        tun.input(&packet, |_| panic!()).unwrap();
        assert_eq!(tun.stats().connecting, 1);
        let mut buf = [0; 512];
        let (n, peer) = dns.recv_from(&mut buf).unwrap();
        let mut reply = buf[..n].to_vec();
        reply[2] = 0x81;
        reply[3] = 0x80;
        reply[7] = 1;
        reply.extend([192, 12, 0, 1, 0, 1, 0, 0, 0, 0, 0, 4, 127, 0, 0, 1]);
        dns.send_to(&reply, peer).unwrap();
        let start = Instant::now();
        let remote = loop {
            assert!(start.elapsed() < WAIT);
            tun.poll(Duration::from_millis(30), |_| panic!()).unwrap();
            if let Ok((n, source)) = echo.recv_from(&mut buf) {
                assert_eq!(&buf[..n], &[i]);
                break source;
            }
        };
        assert_eq!(*first.get_or_insert(remote), remote);
        echo.send_to(&[i, 2, 3], remote).unwrap();
        let reply = pump(&mut tun);
        assert_eq!(&reply[reply.len() - 3..], &[i, 2, 3]);
    }
    assert_eq!(tun.dns_stats().unwrap().udp_queries, 2);
    assert_eq!(tun.stats().udp_dropped, 0);
}

#[test]
fn bulk_segments_share_acks_and_flush_on_poll_or_push() {
    use std::io::Read;
    let server = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(server.local_addr().unwrap());
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 1).unwrap();
    assert!(send(&mut tun, key, hello()).is_empty());
    let reply = pump(&mut tun);
    let syn = segment(&reply);
    let (mut upstream, _) = server.accept().unwrap();
    upstream.set_read_timeout(Some(WAIT)).unwrap();
    let mut bulk = Segment {
        seq: syn.ack,
        ack: syn.seq.wrapping_add(1),
        flags: ACK,
        window: 65535,
        mss: None,
        sack: Default::default(),
        data: &[1; 1460],
    };
    assert!(send(&mut tun, key, bulk).is_empty());
    bulk.seq = bulk.seq.wrapping_add(1460);
    bulk.data = &[2; 1460];
    let ack = send(&mut tun, key, bulk);
    assert_eq!(ack.len(), 1);
    assert_eq!(segment(&ack[0]).ack, bulk.seq + 1460);
    bulk.seq += 1460;
    bulk.data = &[3; 1460];
    assert!(send(&mut tun, key, bulk).is_empty());
    let mut replies = Vec::new();
    tun.poll(Duration::ZERO, |frame| replies.push(frame.to_vec()))
        .unwrap();
    assert_eq!(replies.len(), 1);
    assert_eq!(segment(&replies[0]).ack, bulk.seq + 1460);
    bulk.seq += 1460;
    bulk.data = &[4; 1460];
    assert!(send(&mut tun, key, bulk).is_empty());
    bulk.seq += 1460;
    bulk.flags |= PSH;
    bulk.data = &[5; 1460];
    let push = send(&mut tun, key, bulk);
    assert_eq!(push.len(), 1);
    assert_eq!(segment(&push[0]).ack, bulk.seq + 1460);
    for byte in 1..=5 {
        let mut data = [0; 1460];
        upstream.read_exact(&mut data).unwrap();
        assert_eq!(data, [byte; 1460]);
    }
    assert_eq!(tun.stats().tcp_uploaded, 7300);
}

#[test]
fn reordered_tcp_keeps_the_gap_across_wrap_and_delivers_fin_once() {
    use std::io::Read;
    let server = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(server.local_addr().unwrap());
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 1).unwrap();
    assert!(send(&mut tun, key, hello()).is_empty());
    let raw = pump(&mut tun);
    let ack = segment(&raw);
    let (mut peer, _) = server.accept().unwrap();
    peer.set_read_timeout(Some(WAIT)).unwrap();
    let base = Segment {
        seq: ack.ack,
        ack: ack.seq.wrapping_add(1),
        flags: ACK,
        window: u16::MAX,
        mss: None,
        sack: Default::default(),
        data: &[],
    };
    assert!(send(&mut tun, key, base).is_empty());
    for (offset, data, fin) in [
        (11, &b"lmno"[..], true),
        (7, &b"hijkl"[..], false),
        (3, &b"defgh"[..], false),
        (7, &b"hijkl"[..], false),
    ] {
        let r = send(
            &mut tun,
            key,
            Segment {
                seq: base.seq.wrapping_add(offset),
                data,
                flags: if fin { ACK | FIN } else { ACK },
                ..base
            },
        );
        assert_eq!(segment(&r[0]).ack, base.seq);
    }
    assert_eq!(tun.stats().tcp_uploaded, 0);
    assert_eq!(tun.tcp_buffer_bytes(), 12);
    let result = send(
        &mut tun,
        key,
        Segment {
            data: b"abcd",
            ..base
        },
    );
    assert_eq!(segment(&result[0]).ack, base.seq.wrapping_add(16));
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).unwrap();
    assert_eq!(bytes, b"abcdefghijklmno");
    let duplicate = send(
        &mut tun,
        key,
        Segment {
            seq: base.seq.wrapping_add(11),
            data: b"lmno",
            flags: ACK | FIN,
            ..base
        },
    );
    assert_eq!(segment(&duplicate[0]).ack, base.seq.wrapping_add(16));
    assert_eq!(tun.stats().tcp_uploaded, 15);
    assert_eq!(tun.stats().failed, 0);
}

#[test]
fn tcp_dns_reordered_tail_waits_for_the_missing_length_and_body() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let frames = send(&mut tun, key, hello());
    let reply = segment(&frames[0]);
    let base = Segment {
        seq: reply.ack,
        ack: reply.seq.wrapping_add(1),
        flags: ACK,
        window: u16::MAX,
        mss: None,
        sack: Default::default(),
        data: &[],
    };
    send(&mut tun, key, base);
    for index in (1..Q.len()).rev() {
        let response = send(
            &mut tun,
            key,
            Segment {
                seq: base.seq.wrapping_add(index as u32),
                data: &Q[index..index + 1],
                ..base
            },
        );
        assert_eq!(segment(&response[0]).ack, base.seq);
        assert_eq!(tun.stats().dns_questions, 0);
    }
    let response = send(
        &mut tun,
        key,
        Segment {
            data: &Q[..1],
            ..base
        },
    );
    assert_eq!(segment(&response[0]).data.len(), 45);
    assert_eq!(tun.stats().dns_questions, 1);
}

#[test]
fn remote_receive_credit_tracks_pressure_without_retracting_accepted_bytes() {
    for count in [128, 512] {
        check_receive_credit(count);
    }
}

fn check_receive_credit(count: usize) {
    use std::io::Read;
    let server = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(server.local_addr().unwrap());
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, count).unwrap();
    assert!(send(&mut tun, key, hello()).is_empty());
    let reply = pump(&mut tun);
    let syn = segment(&reply);
    let (mut remote, _) = server.accept().unwrap();
    remote.set_read_timeout(Some(WAIT)).unwrap();
    assert_eq!(syn.window, 2 * 1460);
    let mut data = Segment {
        seq: syn.ack,
        ack: syn.seq.wrapping_add(1),
        flags: ACK | PSH,
        window: 65535,
        mss: None,
        sack: Default::default(),
        data: &[9; 1460],
    };
    let reply = send(&mut tun, key, data);
    let mut old = segment(&reply[0]).window;
    assert_eq!(old, u16::MAX);
    data.seq = data.seq.wrapping_add(1460);
    let mut sessions = Vec::new();
    for i in 1..count as u16 {
        let mut dns = from_client("198.18.0.2:53".parse().unwrap());
        dns.remote.set_port(14000 + i);
        let reply = send(&mut tun, dns, hello());
        let tcp = segment(&reply[0]);
        // Framed DNS needs room for a complete question before consuming it.
        assert_eq!(tcp.window, u16::MAX);
        sessions.push((dns, tcp.ack));
    }
    assert_eq!(tun.stats().active_tcp, count);
    for _ in 0..48 {
        let reply = send(&mut tun, key, data);
        let ack = segment(&reply[0]);
        data.seq = data.seq.wrapping_add(1460);
        assert_eq!(ack.ack, data.seq);
        assert!(u32::from(ack.window) + 1460 >= u32::from(old));
        old = ack.window;
        let mut buf = [0; 1460];
        remote.read_exact(&mut buf).unwrap();
        assert_eq!(buf, [9; 1460]);
    }
    assert_eq!(old, (tcp::UPLOAD_SEGMENTS / count).max(1) as u16 * 1460);
    if old == 1460 {
        // Forward the last segment before acknowledging it. A writable peer
        // should never see zero credit followed by a redundant window update.
        let mut segment_data = Segment { flags: ACK, ..data };
        for _ in 0..3 {
            assert!(send(&mut tun, key, segment_data).is_empty());
            segment_data.seq = segment_data.seq.wrapping_add(1460);
            let reply = pump(&mut tun);
            let ack = segment(&reply);
            assert_eq!((ack.ack, ack.window), (segment_data.seq, 1460));
        }
        data.seq = segment_data.seq;
    }
    for (dns, seq) in sessions {
        assert!(send(
            &mut tun,
            dns,
            Segment {
                seq,
                flags: RST,
                ..hello()
            }
        )
        .is_empty());
    }
    let reply = send(&mut tun, key, data);
    assert_eq!(segment(&reply[0]).window, u16::MAX);
    assert_eq!(tun.stats().active_tcp, 1);
}

#[test]
fn app_address_ranges_are_isolated_and_survive_rule_changes() {
    for slot in 0..4 {
        let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 4).unwrap();
        let addresses = TunAddresses {
            dns_v4: [198, 19, slot * 64, 2],
            pool_v4: [198, 19, slot * 64, 0],
            prefix_v4: 18,
            dns_v6: [
                0xfd, 0x57, 0x65, 0x61, 0x76, 0x65, 0, slot, 0, 0, 0, 0, 0, 0, 0, 2,
            ],
            ..TunAddresses::default()
        };
        tun.set_addresses(addresses).unwrap();
        let response = local_lookup(&mut tun, "item.test", 1).unwrap();
        let addr = [198, 19, slot * 64, 4];
        assert!(response.ends_with(&addr));
        tun.reload_rules("MATCH,REJECT").unwrap();
        tun.trim_memory();
        assert!(tun.set_addresses(TunAddresses::default()).is_err());
        let names = &mut tun.engine.names;
        let now = Instant::now();
        assert!(matches!(names.host(addr.into(), now), Some(Host::Name(v)) if v == "item.test"));
        assert!(names.host([198, 19, slot * 64, 5].into(), now).is_none());
        assert!(matches!(
            names.host([198, 19, (slot ^ 1) * 64, 4].into(), now),
            Some(Host::Ip(_))
        ));
        assert!(names.gateway(addresses.dns_v6.into()));
    }
}

#[test]
fn disabled_families_get_no_address_even_for_static_hosts() {
    for ipv4 in [true, false] {
        let policy =
            Policy::compile("DNS,127.0.0.1:53,DUAL\nDNS-HOST,pin.test,127.0.0.1,::1\nMATCH,REJECT")
                .unwrap();
        let mut tun = Tun::new(policy, 9000, 4).unwrap();
        let mut addresses = TunAddresses::default();
        if ipv4 {
            addresses.dns_v4 = [172, 19, 0, 2];
            addresses.dns_v6 = [0; 16];
        } else {
            addresses.dns_v6 = "fdfe:dcba:9876::2"
                .parse::<std::net::Ipv6Addr>()
                .unwrap()
                .octets();
            addresses.dns_v4 = [0; 4];
        }
        tun.set_addresses(addresses).unwrap();
        for name in ["pin.test", "item.test"] {
            for kind in [1, 28] {
                let key = if ipv4 {
                    from_client("172.19.0.2:53".parse().unwrap())
                } else {
                    Flow {
                        client: "[fdfe:dcba:9876::2]:53".parse().unwrap(),
                        remote: "[fdfe:dcba:9876::1]:1234".parse().unwrap(),
                    }
                };
                let mut packet = Vec::new();
                key.udp(&mut packet, &dns_frame(name, kind));
                let mut seen = false;
                tun.input(&packet, |frame| {
                    let (_, Transport::Udp(answer)) = packet::parse(frame).unwrap() else {
                        panic!()
                    };
                    assert_eq!(answer[3], 0x80);
                    assert_eq!(answer[7], u8::from((kind == 1) == ipv4));
                    seen = true;
                })
                .unwrap();
                assert!(seen);
            }
        }
        assert_eq!(tun.dns_stats().unwrap().udp_queries, 0);
    }
}

#[test]
fn invalid_tunnel_layouts_never_replace_the_default() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let base = TunAddresses::default();
    for layout in [
        TunAddresses {
            dns_v4: [0; 4],
            dns_v6: [0; 16],
            ..base
        },
        TunAddresses {
            prefix_v4: 15,
            ..base
        },
        TunAddresses {
            prefix_v4: 31,
            ..base
        },
        TunAddresses {
            pool_v4: [198, 18, 64, 0],
            ..base
        },
        TunAddresses {
            pool_v6: base.dns_v6,
            ..base
        },
        TunAddresses {
            dns_v4: [224, 0, 0, 1],
            ..base
        },
        TunAddresses {
            dns_v4: [198, 18, 0, 4],
            ..base
        },
    ] {
        assert!(tun.set_addresses(layout).is_err());
    }
    assert!(local_lookup(&mut tun, "example.test", 1)
        .unwrap()
        .ends_with(&[198, 18, 0, 4]));
}

#[test]
fn virtual_pool_broadcast_stays_on_the_link_even_with_a_default_route() {
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 8).unwrap();
    let mut packet = Vec::new();
    from_client("198.18.255.255:137".parse().unwrap()).udp(&mut packet, b"local");
    tun.input(&packet, |_| panic!()).unwrap();
    let stats = tun.stats();
    assert_eq!(
        (
            stats.link_control,
            stats.invalid,
            stats.rejected,
            stats.connecting
        ),
        (1, 0, 0, 0)
    );
    from_client("198.18.0.255:137".parse().unwrap()).udp(&mut packet, b"other");
    tun.input(&packet, |_| panic!()).unwrap();
    assert_eq!((tun.stats().link_control, tun.stats().rejected), (1, 1));
}

#[test]
fn queued_sessions_preserve_socket_identity_across_resets_and_reuse() {
    use std::io::Write;
    let listener = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 48).unwrap();
    let mut sessions = Vec::new();
    for pass in 0..3u8 {
        let mut seqs = [None; 48];
        for i in 0..48u16 {
            let mut key = from_client(listener.local_addr().unwrap());
            key.remote.set_port(14000 + i);
            assert!(send(&mut tun, key, hello()).is_empty());
            let reply = pump(&mut tun);
            let syn = segment(&reply);
            let (socket, _) = listener.accept().unwrap();
            let ack = Segment {
                seq: syn.ack,
                ack: syn.seq.wrapping_add(1),
                flags: ACK,
                window: 65535,
                mss: None,
                sack: Default::default(),
                data: &[],
            };
            assert!(send(&mut tun, key, ack).is_empty());
            sessions.push((key, ack, socket));
        }
        // Leave queued writes, reads and out-of-order deletions interspersed.
        for i in (0..48).map(|n| (n * 17) % 48) {
            let (key, ack, peer) = &mut sessions[i];
            if i % 3 == usize::from(pass) {
                assert!(send(&mut tun, *key, Segment { flags: RST, ..*ack }).is_empty());
            } else {
                assert!(send(&mut tun, *key, *ack).is_empty());
                peer.write_all(&[pass, i as u8]).unwrap();
            }
        }
        let mut seen = 0;
        let start = Instant::now();
        while seen < 32 {
            tun.poll(Duration::from_millis(100), |raw| {
                let (key, Transport::Tcp(msg)) = packet::parse(raw).unwrap() else {
                    panic!()
                };
                let i = usize::from(key.remote.port() - 14000);
                assert_eq!(key, sessions[i].0);
                assert_eq!(msg.data, &[pass, i as u8]);
                assert!(seqs[i].replace(msg.ack).is_none());
                seen += 1;
            })
            .unwrap();
            assert!(start.elapsed() < WAIT);
        }
        tun.trim_memory();
        for (i, (key, ack, _)) in sessions.drain(..).enumerate() {
            if let Some(seq) = seqs[i] {
                assert!(send(
                    &mut tun,
                    key,
                    Segment {
                        flags: RST,
                        seq,
                        ..ack
                    }
                )
                .is_empty());
            }
        }
        assert_eq!(tun.stats().active_tcp, 0);
        tun.poll(Duration::ZERO, |_| panic!("closed session"))
            .unwrap();
    }
    assert_eq!((tun.stats().tcp_downloaded, tun.stats().failed), (192, 0));
}

#[test]
fn only_the_outstanding_syn_wakes_after_the_stream_table_shrinks() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 32).unwrap();
    let mut resets = Vec::new();
    for i in 0..32 {
        let mut key = from_client("198.18.0.2:53".parse().unwrap());
        key.remote.set_port(15000 + i);
        let syn = send(&mut tun, key, hello());
        let seq = segment(&syn[0]).ack;
        resets.push((
            key,
            Segment {
                seq,
                flags: RST,
                ..hello()
            },
        ));
    }
    tun.poll(Duration::ZERO, |_| panic!()).unwrap();
    let (survivor, rst) = resets.swap_remove(15);
    for (key, reset) in resets {
        assert!(send(&mut tun, key, reset).is_empty());
    }
    tun.trim_memory();
    let retry = pump(&mut tun);
    assert_eq!(packet::parse(&retry).unwrap().0, survivor);
    assert_eq!(segment(&retry).flags, SYN | ACK);
    assert_eq!(tun.stats().tcp_retransmits, 1);
    assert!(send(&mut tun, survivor, rst).is_empty());
    tun.poll(Duration::ZERO, |_| panic!()).unwrap();
    assert_eq!(tun.stats().active_tcp, 0);
}

#[test]
fn repeated_dns_misses_share_one_worker_across_udp_and_tcp() {
    let (mut tun, server) = real_dns();
    let mut flow = from_client("198.18.0.2:53".parse().unwrap());
    let mut packet = Vec::new();
    for n in 0..128u16 {
        flow.remote.set_port(15000 + n);
        let mut q = dns_frame(
            if n % 2 == 0 { "Real.Test" } else { "real.test" },
            if n % 4 == 1 { 28 } else { 1 },
        );
        q[..2].copy_from_slice(&n.to_be_bytes());
        flow.udp(&mut packet, &q);
        tun.input(&packet, |_| panic!("early answer for query {n}"))
            .unwrap();
    }
    let syn = send(&mut tun, flow, hello());
    let start = segment(&syn[0]);
    let q = dns_frame("REAL.TEST", 1);
    let mut data = (q.len() as u16).to_be_bytes().to_vec();
    data.extend(q);
    let ack = send(
        &mut tun,
        flow,
        Segment {
            seq: start.ack,
            ack: start.seq.wrapping_add(1),
            flags: ACK,
            mss: None,
            sack: Default::default(),
            window: u16::MAX,
            data: &data,
        },
    );
    assert_eq!(ack.len(), 1);
    assert!(segment(&ack[0]).data.is_empty());
    // A different name must still have room to reach the server.
    assert!(local_lookup(&mut tun, "printer.lan", 1).is_none());
    tun.trim_memory();
    upstream_answer(&server, 0);
    upstream_answer(&server, 0);
    let mut tcp = 0;
    let mut other = 0;
    let mut seen = std::collections::HashSet::new();
    let until = Instant::now() + WAIT;
    while tcp + other + seen.len() < 130 {
        assert!(Instant::now() < until);
        tun.poll(Duration::from_millis(20), |frame| {
            let (key, kind) = packet::parse(frame).unwrap();
            match kind {
                Transport::Udp(body) if body[..2] == [0x1e, 0xce] => {
                    assert_eq!(&body[body.len() - 4..], &[192, 0, 2, 20]);
                    other += 1;
                }
                Transport::Udp(body) => {
                    let n = u16::from_be_bytes(body[..2].try_into().unwrap());
                    assert!(seen.insert(n));
                    assert_eq!(key.remote.port(), 15000 + n);
                    assert_eq!(body[3], 0x80);
                    assert_eq!(body[13], if n % 2 == 0 { b'R' } else { b'r' });
                    assert_eq!(body[7], u8::from(n % 4 != 1));
                }
                Transport::Tcp(msg) => {
                    assert_eq!(key, flow);
                    assert_eq!(&msg.data[2..4], &[0x1e, 0xce]);
                    assert_eq!(&msg.data[msg.data.len() - 4..], &[192, 0, 2, 20]);
                    tcp += 1;
                }
                _ => panic!(),
            }
        })
        .unwrap();
    }
    let stats = tun.dns_stats().unwrap();
    assert_eq!((tcp, other, seen.len()), (1, 1, 128));
    assert_eq!(
        (stats.udp_queries, stats.coalesced, stats.errors),
        (2, 128, 0)
    );
    assert_eq!(tun.stats().dns_questions, 130);
}

#[test]
fn coalesced_clients_are_not_transferred_to_a_new_dns_policy() {
    let (mut tun, old) = real_dns();
    let new = UdpSocket::bind((LOCAL, 0)).unwrap();
    new.set_read_timeout(Some(WAIT)).unwrap();
    for _ in 0..3 {
        assert!(local_lookup(&mut tun, "real.test", 1).is_none());
    }
    // Establish that the old generation is already awaiting its answer.
    let mut q = [0; 512];
    old.peek_from(&mut q).unwrap();
    tun.reload_rules(&format!(
        "DNS,{},A\nDNS-REAL,+.real.test\nMATCH,REJECT",
        new.local_addr().unwrap()
    ))
    .unwrap();
    for _ in 0..2 {
        assert!(local_lookup(&mut tun, "real.test", 1).is_none());
    }
    upstream_answer(&old, 0);
    upstream_answer(&new, 0);
    let mut replies = vec![];
    let until = Instant::now() + WAIT;
    while replies.len() < 5 {
        assert!(Instant::now() < until);
        tun.poll(Duration::from_millis(20), |frame| replies.push(frame[31]))
            .unwrap();
    }
    replies.sort_unstable();
    assert_eq!(replies, [0x80, 0x80, 0x82, 0x82, 0x82]);
    let stats = tun.dns_stats().unwrap();
    assert_eq!(
        (stats.udp_queries, stats.coalesced, stats.entries),
        (1, 1, 1)
    );
}

#[test]
fn dns_waiter_limit_reports_overload_then_releases_all_slots() {
    let (mut tun, server) = real_dns();
    for name in ["one.real.test", "two.real.test"] {
        for _ in 0..513 {
            assert!(local_lookup(&mut tun, name, 1).is_none());
        }
        let overflow = local_lookup(&mut tun, name, 1).unwrap();
        assert_eq!((overflow[3], overflow[7]), (0x82, 0));
        upstream_answer(&server, 0);
        let mut count = 0;
        let until = Instant::now() + WAIT;
        while count < 513 {
            assert!(Instant::now() < until);
            tun.poll(Duration::from_millis(20), |frame| {
                assert_eq!(&frame[frame.len() - 4..], &[192, 0, 2, 20]);
                count += 1;
            })
            .unwrap();
        }
        assert_eq!(count, 513);
    }
    assert_eq!(tun.stats().overloaded, 2);
    assert_eq!(tun.stats().dns_questions, 1028);
    assert_eq!(tun.dns_stats().unwrap().coalesced, 1024);
}

#[test]
fn local_whole_udp_opt_in_preserves_mtu_for_input_and_default_output() {
    let reference = (0..6153).map(|i| (i % 251) as u8).collect::<Vec<_>>();
    for dest in ["127.0.0.1:0", "[::1]:0"] {
        for whole in [false, true] {
            let echo = UdpSocket::bind(dest).unwrap();
            echo.set_read_timeout(Some(WAIT)).unwrap();
            let target = echo.local_addr().unwrap();
            let flow = Flow {
                client: target,
                remote: if target.is_ipv4() {
                    "10.0.0.1:9001"
                } else {
                    "[fd57::1]:9001"
                }
                .parse()
                .unwrap(),
            };
            let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 8).unwrap();
            if whole {
                tun.allow_whole_udp_replies();
            }
            let mut frame = Vec::new();
            flow.udp(&mut frame, &reference);
            tun.input(&frame, |_| panic!()).unwrap();
            assert_eq!(tun.stats().invalid, 1);
            let task = thread::spawn(move || {
                let mut buf = [0; 8192];
                let (n, peer) = echo.recv_from(&mut buf).unwrap();
                assert_eq!(n, 6153);
                echo.send_to(&buf[..n], peer).unwrap();
            });
            flow.split_udp(&mut frame, &reference, 1500, 35, |piece| {
                tun.input(piece, |_| panic!()).unwrap();
            });
            let mut replies = Vec::new();
            let start = Instant::now();
            while replies.is_empty() {
                assert!(start.elapsed() < WAIT, "{:?}", tun.stats());
                tun.poll(Duration::from_millis(20), |p| replies.push(p.to_vec()))
                    .unwrap();
            }
            task.join().unwrap();
            assert_eq!(tun.stats().udp_received, 1);
            if whole {
                assert_eq!(replies.len(), 1);
                let (key, Transport::Udp(data)) = packet::parse(&replies[0]).unwrap() else {
                    panic!()
                };
                assert_eq!(key, flow);
                assert_eq!(data, reference);
                assert!(tun.frame.capacity() > 1500);
                tun.trim_memory();
                assert_eq!(tun.frame.capacity(), 1500);
            } else {
                assert_eq!(replies.len(), 5);
                for fragment in replies {
                    assert!(fragment.len() <= 1500);
                    assert!(matches!(
                        packet::parse(&fragment),
                        Some((_, Transport::Fragment(_)))
                    ));
                }
            }
        }
    }
}

#[test]
fn redir_host_returns_real_addresses_without_relabeling_traffic_to_shared_ips() {
    let server = UdpSocket::bind((LOCAL, 0)).unwrap();
    server.set_read_timeout(Some(WAIT)).unwrap();
    let endpoint = server.local_addr().unwrap();
    let rules = format!("DNS,{endpoint},A\nDNS-MODE,redir-host\nDNS-HOST,local.test,::1\nDOMAIN,shared.test,DIRECT\nMATCH,REJECT");
    let mut tun = Tun::new(Policy::compile(&rules).unwrap(), 1500, 8).unwrap();
    assert!(local_lookup(&mut tun, "shared.test", 1).is_none());
    upstream_answer(&server, 0);
    let packet = pump(&mut tun);
    let (_, Transport::Udp(data)) = packet::parse(&packet).unwrap() else {
        panic!()
    };
    assert!(data.ends_with(&[192, 0, 2, 20]));
    assert_eq!(local_lookup(&mut tun, "Shared.TEST", 28).unwrap()[7], 0);
    assert!(local_lookup(&mut tun, "local.test", 28)
        .unwrap()
        .ends_with(&std::net::Ipv6Addr::LOCALHOST.octets()));
    let flow = from_client("192.0.2.20:80".parse().unwrap());
    let refused = send(&mut tun, flow, hello());
    assert_eq!(segment(&refused[0]).flags, RST | ACK);
    assert_eq!(tun.stats().connecting, 0);
    assert_eq!(tun.dns_stats().unwrap().udp_queries, 1);
    tun.reload_rules(&rules.replace("redir-host", "fake-ip"))
        .unwrap();
    let virtual_ip = local_lookup(&mut tun, "shared.test", 1).unwrap();
    assert!(virtual_ip.ends_with(&[198, 18, 0, 4]));
    assert_eq!(tun.dns_stats().unwrap().udp_queries, 0);
    assert!(tun
        .reload_rules("DNS-MODE,redir-host\nMATCH,DIRECT")
        .is_err());
}

#[test]
fn udp_events_survive_reuse_expiry_and_socks_control_close() {
    let echo = UdpSocket::bind((LOCAL, 0)).unwrap();
    echo.set_read_timeout(Some(WAIT)).unwrap();
    let dest = echo.local_addr().unwrap();
    let service = Core::bind(0, Policy::compile("MATCH,DIRECT").unwrap(), 48).unwrap();
    let proxy = format!("SOCKS5,local,{}\nMATCH,local", service.addr());
    let mut tun = Tun::new(Policy::compile("MATCH,DIRECT").unwrap(), 1500, 48).unwrap();
    const N: usize = 24;
    let task = thread::spawn(move || {
        let mut data = [0; 128];
        for _ in 0..4 * N {
            let (n, src) = echo.recv_from(&mut data).unwrap();
            echo.send_to(&data[..n], src).unwrap();
        }
    });
    for pass in 0..4 {
        if pass == 2 {
            tun.apply_policy(Policy::compile(&proxy).unwrap());
            assert_eq!(tun.stats().active_udp, 0);
        }
        for j in 0..N {
            let index = (j * 17) % N;
            let mut key = from_client(dest);
            key.remote.set_port(9000 + index as u16);
            let bytes = [pass, index as u8, 255];
            let mut frame = Vec::new();
            key.udp(&mut frame, &bytes);
            tun.input(&frame, |_| panic!()).unwrap();
            let reply = pump(&mut tun);
            let (flow, Transport::Udp(payload)) = packet::parse(&reply).unwrap() else {
                panic!()
            };
            assert_eq!((flow, payload), (key, &bytes[..]));
        }
        assert_eq!(tun.stats().active_udp, N);
        tun.trim_memory();
        if pass == 0 {
            // A refresh can return the very same socket. Re-register it, then
            // expire another idle peer without waiting a minute for the clock.
            let table = &mut tun.engine.udp;
            let keys: Vec<_> = table.peers.keys().copied().take(2).collect();
            for (i, key) in keys.into_iter().enumerate() {
                let mut peer = table.remove(&key).unwrap().unwrap();
                if i == 1 {
                    peer.until = Instant::now();
                }
                table.insert(key, *peer).unwrap();
            }
            tun.poll(Duration::ZERO, |_| panic!()).unwrap();
            assert_eq!(tun.stats().active_udp, N - 1);
        }
    }
    task.join().unwrap();
    service.stop().unwrap();
    let start = Instant::now();
    while tun.stats().active_udp != 0 {
        assert!(start.elapsed() < WAIT, "{:?}", tun.stats());
        tun.poll(Duration::from_millis(25), |_| panic!()).unwrap();
    }
    let stats = tun.stats();
    assert_eq!(
        (
            stats.udp_sent,
            stats.udp_received,
            stats.failed,
            stats.udp_dropped
        ),
        (96, 96, 0, 0)
    );
}

#[test]
fn slow_upstream_handshakes_do_not_starve_real_dns() {
    use std::io::Read;
    let socks = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let server = UdpSocket::bind((LOCAL, 0)).unwrap();
    server
        .set_read_timeout(Some(Duration::from_secs(1)))
        .unwrap();
    let cfg = format!(
        "DNS,{},A\nDNS-REAL,+.real.test\nSOCKS5,lab,{}\nMATCH,lab",
        server.local_addr().unwrap(),
        socks.local_addr().unwrap()
    );
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), 1500, 8).unwrap();
    assert_eq!(tun.engine.dialers.counts(), (0, 0));
    let mut stalled = Vec::new();
    let until = Instant::now() + WAIT;
    socks.set_nonblocking(true).unwrap();
    for n in 0..4 {
        let flow = from_client(SocketAddr::from(([192, 0, 2, 1], 4000 + n)));
        assert!(send(&mut tun, flow, hello()).is_empty());
        let mut stream = loop {
            match socks.accept() {
                Ok((stream, _)) => break stream,
                Err(e) if e.kind() == ErrorKind::WouldBlock && Instant::now() < until => {
                    thread::sleep(Duration::from_millis(1));
                }
                Err(e) => panic!("{e}"),
            }
        };
        stream.set_nonblocking(false).unwrap();
        stream.set_read_timeout(Some(WAIT)).unwrap();
        let mut greeting = [0; 3];
        stream.read_exact(&mut greeting).unwrap();
        assert_eq!(greeting, [5, 1, 0]);
        stalled.push(stream);
    }
    assert_eq!(tun.stats().connecting, 4);
    assert!(local_lookup(&mut tun, "first.real.test", 1).is_none());
    upstream_answer(&server, 0);
    let response = pump(&mut tun);
    let (_, Transport::Udp(reply)) = packet::parse(&response).unwrap() else {
        panic!()
    };
    assert!(reply.ends_with(&[192, 0, 2, 20]));
    assert_eq!(tun.stats().connecting, 4);
    assert_eq!(tun.engine.dialers.counts(), (4, 1));
    tun.trim_memory();
    assert_eq!(tun.engine.dialers.counts(), (4, 0));
    assert!(local_lookup(&mut tun, "second.real.test", 1).is_none());
    upstream_answer(&server, 0);
    assert!(pump(&mut tun).ends_with(&[192, 0, 2, 20]));
    assert_eq!(tun.engine.dialers.counts(), (4, 1));
    drop(stalled);
}

#[test]
fn a_full_real_dns_queue_leaves_room_for_transport_connections() {
    let server = UdpSocket::bind((LOCAL, 0)).unwrap();
    server.set_read_timeout(Some(WAIT)).unwrap();
    let cfg = format!(
        "DNS,{},A\nDNS-MODE,redir-host\nMATCH,DIRECT",
        server.local_addr().unwrap()
    );
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), 1500, 4).unwrap();
    let mut waiting = Vec::new();
    for n in 0..4 {
        assert!(local_lookup(&mut tun, &format!("n{n}.test"), 1).is_none());
        let mut query = [0; 512];
        let (length, peer) = server.recv_from(&mut query).unwrap();
        let mut reply = query[..length].to_vec();
        reply[2..4].copy_from_slice(&[0x81, 0x83]);
        waiting.push((reply, peer));
    }
    assert_eq!(local_lookup(&mut tun, "excess.test", 1).unwrap()[3] & 15, 2);
    assert_eq!(tun.stats().overloaded, 1);
    let listener = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let key = from_client(listener.local_addr().unwrap());
    assert!(send(&mut tun, key, hello()).is_empty());
    assert_eq!(segment(&pump(&mut tun)).flags, SYN | ACK);
    tun.trim_memory();
    assert_eq!(tun.engine.dialers.counts(), (0, 4));
    for (reply, peer) in waiting {
        server.send_to(&reply, peer).unwrap();
    }
    let until = Instant::now() + WAIT;
    while tun.stats().dns_questions < 5 {
        assert!(Instant::now() < until);
        tun.poll(Duration::from_millis(20), |frame| {
            let (_, Transport::Udp(body)) = packet::parse(frame).unwrap() else {
                panic!()
            };
            assert_eq!(body[3] & 15, 3);
        })
        .unwrap();
    }
    tun.trim_memory();
    assert_eq!(tun.engine.dialers.counts(), (0, 0));
}

#[test]
fn tun_text_and_address_answers_are_independent_and_serve_only_selected_names() {
    let (mut tun, upstream) = real_dns();
    for name in ["fake.test", "localhost"] {
        assert_eq!(local_lookup(&mut tun, name, 16).unwrap()[3] & 15, 4);
    }
    let name = "real.test";
    assert!(local_lookup(&mut tun, name, 1).is_none());
    assert!(local_lookup(&mut tun, name, 16).is_none());
    assert!(local_lookup(&mut tun, name, 16).is_none());
    assert_eq!(tun.dns_stats().unwrap().coalesced, 1);
    let mut kinds = Vec::new();
    for _ in 0..2 {
        let mut bytes = [0u8; 512];
        let (n, peer) = upstream.recv_from(&mut bytes).unwrap();
        let kind = bytes[n - 3];
        kinds.push(kind);
        let mut data = bytes[..n].to_vec();
        data[2..4].copy_from_slice(&[129, 128]);
        data[7] = 1;
        data.extend([192, 12, 0, kind, 0, 1, 0, 0, 0, 60, 0, 4]);
        data.extend(if kind == 1 {
            [192, 0, 2, 20]
        } else {
            [2, 0, 255, 0]
        });
        upstream.send_to(&data, peer).unwrap();
    }
    kinds.sort();
    assert_eq!(kinds, [1, 16]);
    let limit = Instant::now() + WAIT;
    let mut replies = Vec::new();
    while replies.len() < 3 {
        assert!(Instant::now() < limit);
        tun.poll(Duration::from_millis(20), |frame| {
            let (_, Transport::Udp(data)) = packet::parse(frame).unwrap() else {
                panic!()
            };
            replies.push(data.to_vec());
        })
        .unwrap();
    }
    assert_eq!(
        replies
            .iter()
            .filter(|x| x.ends_with(&[2, 0, 255, 0]))
            .count(),
        2
    );
    assert_eq!(
        replies
            .iter()
            .filter(|x| x.ends_with(&[192, 0, 2, 20]))
            .count(),
        1
    );
    assert!(local_lookup(&mut tun, name, 16)
        .unwrap()
        .ends_with(&[2, 0, 255, 0]));
    assert!(local_lookup(&mut tun, name, 1)
        .unwrap()
        .ends_with(&[192, 0, 2, 20]));
    let s = tun.dns_stats().unwrap();
    assert_eq!((s.udp_queries, s.misses, s.entries, s.hits), (2, 2, 2, 2));
    tun.trim_memory();
    assert_eq!(tun.dns_stats().unwrap().entries, 0);
}

#[test]
fn real_ptr_never_discloses_virtual_leases_or_the_gateway() {
    let (mut tun, server) = real_dns();
    assert!(local_lookup(&mut tun, "device.test", 1)
        .unwrap()
        .ends_with(&[198, 18, 0, 4]));
    let config = format!(
        "DNS,{},A\nDNS-MODE,redir-host\nMATCH,REJECT",
        server.local_addr().unwrap()
    );
    tun.reload_rules(&config).unwrap();
    let response = local_lookup(&mut tun, "4.0.18.198.in-addr.arpa", 12).unwrap();
    assert!(response.ends_with(b"\x06device\x04test\0"));
    for reverse in [
        "2.0.18.198.in-addr.arpa",
        "5.0.18.198.in-addr.arpa",
        "04.0.18.198.in-addr.arpa",
    ] {
        assert_ne!(local_lookup(&mut tun, reverse, 12).unwrap()[3] & 15, 0);
    }
    assert_eq!(tun.dns_stats().unwrap().udp_queries, 0);
    let actual = "7.2.0.192.in-addr.arpa";
    assert!(local_lookup(&mut tun, actual, 12).is_none());
    let mut q = [0; 512];
    let (n, peer) = server.recv_from(&mut q).unwrap();
    assert_eq!(q[2..n], dns_frame(actual, 12)[2..]);
    let mut reply = q[..n].to_vec();
    reply[2..4].copy_from_slice(&[129, 128]);
    reply[7] = 1;
    reply.extend([192, 12, 0, 12, 0, 1, 0, 0, 0, 60, 0, 6]);
    reply.extend(b"\x04node\0");
    server.send_to(&reply, peer).unwrap();
    assert!(pump(&mut tun).ends_with(b"\x04node\0"));
    assert_eq!(tun.dns_stats().unwrap().udp_queries, 1);
}

#[test]
fn text_alias_can_span_two_questions_and_udp_truncation_is_not_cached() {
    use std::io::{Read, Write};
    let service = std::net::TcpListener::bind((LOCAL, 0)).unwrap();
    let cfg = format!(
        "DNS,{},DUAL,TCP\nDNS-MODE,redir-host\nMATCH,REJECT",
        service.local_addr().unwrap()
    );
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), 1500, 4).unwrap();
    let name = "alias.test";
    let mut value = Vec::new();
    for c in [1, 2, 3] {
        value.push(200);
        value.extend([c; 200]);
    }
    assert!(local_lookup(&mut tun, name, 16).is_none());
    let (mut upstream, _) = service.accept().unwrap();
    upstream.set_read_timeout(Some(WAIT)).unwrap();
    let mut alias = Vec::new();
    crate::dns::push_name(&mut alias, "final.test");
    for (host, kind, body) in [(name, 5, &alias), ("final.test", 16, &value)] {
        let mut size = [0; 2];
        upstream.read_exact(&mut size).unwrap();
        let mut data = vec![0; usize::from(u16::from_be_bytes(size))];
        upstream.read_exact(&mut data).unwrap();
        assert_eq!(data[2..], dns_frame(host, 16)[2..]);
        data[2..4].copy_from_slice(&[129, 128]);
        data[7] = 1;
        data.extend([192, 12, 0, kind, 0, 1, 0, 0, 0, 60]);
        data.extend((body.len() as u16).to_be_bytes());
        data.extend(body);
        let mut wire = (data.len() as u16).to_be_bytes().to_vec();
        wire.extend(data);
        upstream.write_all(&wire).unwrap();
    }
    let first = pump(&mut tun);
    assert_eq!((first[30], first[35]), (131, 0));
    let q = dns_frame(name, 16);
    let mut framed = (q.len() as u16).to_be_bytes().to_vec();
    framed.extend(q);
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let handshake = send(&mut tun, key, hello());
    let syn = segment(&handshake[0]);
    let frames = send(
        &mut tun,
        key,
        Segment {
            seq: syn.ack,
            ack: syn.seq.wrapping_add(1),
            flags: ACK,
            window: 65000,
            mss: None,
            sack: Default::default(),
            data: &framed,
        },
    );
    let answer = segment(&frames[0]).data;
    assert_eq!((answer[4], answer[9]), (129, 2));
    assert!(answer.ends_with(&value));
    let stats = tun.dns_stats().unwrap();
    assert_eq!(
        (
            stats.tcp_queries,
            stats.tcp_opened,
            stats.tcp_reused,
            stats.hits,
            stats.entries
        ),
        (2, 1, 1, 1, 1)
    );
    tun.reload_rules(&cfg).unwrap();
    assert_eq!(tun.dns_stats().unwrap().entries, 0);
}

#[cfg(unix)]
#[test]
fn a_full_wakeup_pipe_is_already_ready_and_allows_a_new_wakeup_after_drain() {
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 4).unwrap();
    let waker = tun.waker();
    for _ in 0..65536 {
        waker.wake().unwrap();
    }
    let start = Instant::now();
    tun.poll(WAIT, |_| panic!()).unwrap();
    waker.wake().unwrap();
    tun.poll(WAIT, |_| panic!()).unwrap();
    assert!(start.elapsed() < WAIT);
}

#[test]
fn negotiated_sack_reports_only_held_data_across_wrap_and_joins_ranges() {
    use packet::Sack;
    for offered in [Sack::Permitted, Sack::Off] {
        let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
        let key = from_client("198.18.0.2:53".parse().unwrap());
        let opening = send(
            &mut tun,
            key,
            Segment {
                sack: offered,
                ..hello()
            },
        );
        let ready = segment(&opening[0]);
        assert_eq!(ready.sack, offered);
        let base = Segment {
            seq: ready.ack,
            ack: ready.seq.wrapping_add(1),
            flags: ACK,
            window: 4096,
            mss: None,
            sack: Sack::Off,
            data: &[],
        };
        assert!(send(&mut tun, key, base).is_empty());
        for (offset, width, expected) in [
            (10, 2, &[(10, 12)][..]),
            (3, 2, &[(3, 5), (10, 12)][..]),
            (16, 2, &[(16, 18), (3, 5), (10, 12)][..]),
            (7, 2, &[(7, 9), (16, 18), (3, 5), (10, 12)][..]),
            (19, 2, &[(19, 21), (7, 9), (16, 18), (3, 5)][..]),
            (5, 2, &[(3, 9), (19, 21), (16, 18), (10, 12)][..]),
            (9, 1, &[(3, 12), (19, 21), (16, 18)][..]),
            (18, 1, &[(16, 21), (3, 12)][..]),
        ] {
            let replies = send(
                &mut tun,
                key,
                Segment {
                    seq: base.seq.wrapping_add(offset),
                    data: &Q[offset as usize..offset as usize + width],
                    ..base
                },
            );
            assert_eq!(replies.len(), 1);
            let reply = segment(&replies[0]);
            assert_eq!(reply.ack, base.seq);
            let reference: Vec<_> = expected
                .iter()
                .flat_map(|&(l, r)| [l, r])
                .flat_map(|edge| base.seq.wrapping_add(edge).to_be_bytes())
                .collect();
            assert_eq!(
                reply.sack,
                if offered == Sack::Permitted {
                    Sack::Blocks(&reference)
                } else {
                    Sack::Off
                }
            );
        }
        let result = send(&mut tun, key, Segment { data: Q, ..base });
        let ack = segment(&result[0]);
        assert_eq!(ack.ack, base.seq.wrapping_add(Q.len() as u32));
        assert_eq!(ack.sack, Sack::Off);
        assert!(ack.data.len() > Q.len());
        assert_eq!(tun.stats().tcp_uploaded, Q.len() as u64);
    }
}

#[test]
fn selective_ack_recovers_the_unreported_prefix_without_releasing_the_queue() {
    use packet::Sack;
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let opening = send(
        &mut tun,
        key,
        Segment {
            sack: Sack::Permitted,
            mss: Some(8),
            ..hello()
        },
    );
    let ready = segment(&opening[0]);
    let mut base = Segment {
        seq: ready.ack,
        ack: ready.seq.wrapping_add(1),
        flags: ACK,
        window: 4096,
        mss: None,
        sack: Sack::Off,
        data: Q,
    };
    let sent = send(&mut tun, key, base);
    let original: Vec<u8> = sent
        .iter()
        .flat_map(|f| segment(f).data.iter().copied())
        .collect();
    assert_eq!(original.len(), 45);
    base.seq = base.seq.wrapping_add(Q.len() as u32);
    base.data = &[];
    let untrusted = [
        base.ack.wrapping_add(5).to_be_bytes(),
        base.ack.wrapping_add(46).to_be_bytes(),
    ]
    .concat();
    assert!(send(
        &mut tun,
        key,
        Segment {
            sack: Sack::Blocks(&untrusted),
            ..base
        }
    )
    .is_empty());
    let block = [
        base.ack.wrapping_add(5).to_be_bytes(),
        base.ack.wrapping_add(25).to_be_bytes(),
    ]
    .concat();
    let recovery = send(
        &mut tun,
        key,
        Segment {
            sack: Sack::Blocks(&block),
            window: 4076,
            ..base
        },
    );
    assert_eq!(recovery.len(), 1);
    let repair = segment(&recovery[0]);
    assert_eq!(repair.seq, base.ack);
    assert_eq!(repair.data, &original[..5]);
    assert_eq!(tun.stats().tcp_retransmits, 1);
    for _ in 0..3 {
        assert!(send(
            &mut tun,
            key,
            Segment {
                sack: Sack::Blocks(&block),
                window: 4076,
                ..base
            }
        )
        .is_empty());
    }
    let rest = send(
        &mut tun,
        key,
        Segment {
            ack: base.ack.wrapping_add(25),
            ..base
        },
    );
    assert_eq!(segment(&rest[0]).data, &original[25..33]);
    assert!(send(
        &mut tun,
        key,
        Segment {
            ack: base.ack.wrapping_add(45),
            ..base
        }
    )
    .is_empty());
    tun.trim_memory();
    assert_eq!(tun.tcp_buffer_bytes(), 0);
}

#[test]
fn sack_and_cumulative_progress_together() {
    use packet::Sack;
    let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 1).unwrap();
    let key = from_client("198.18.0.2:53".parse().unwrap());
    let opening = send(
        &mut tun,
        key,
        Segment {
            sack: Sack::Permitted,
            mss: Some(8),
            ..hello()
        },
    );
    let ready = segment(&opening[0]);
    let mut base = Segment {
        seq: ready.ack,
        ack: ready.seq.wrapping_add(1),
        flags: ACK,
        window: 4096,
        mss: None,
        sack: Sack::Off,
        data: Q,
    };
    let sent = send(&mut tun, key, base);
    let original: Vec<u8> = sent
        .iter()
        .flat_map(|f| segment(f).data.iter().copied())
        .collect();
    assert_eq!(original.len(), 45);
    base.seq = base.seq.wrapping_add(Q.len() as u32);
    base.data = &[];
    let block = [
        base.ack.wrapping_add(16).to_be_bytes(),
        base.ack.wrapping_add(45).to_be_bytes(),
    ]
    .concat();
    let repair = send(
        &mut tun,
        key,
        Segment {
            ack: base.ack.wrapping_add(8),
            sack: Sack::Blocks(&block),
            ..base
        },
    );
    assert_eq!(repair.len(), 1);
    assert_eq!(segment(&repair[0]).data, &original[8..16]);
}
