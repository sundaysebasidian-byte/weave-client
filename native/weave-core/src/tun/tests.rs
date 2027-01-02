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
        data: Q,
    };
    let data = send(&mut tun, key, ack);
    assert_eq!(data.len(), 6);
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
