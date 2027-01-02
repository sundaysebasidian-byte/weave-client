use super::{weave_lab_apply_tls_v2, weave_lab_stop, INSTANCE};
use std::ffi::{c_char, c_void, CString};
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::time::{Duration, Instant};
use weave_core::{DnsTls, TlsStream};

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Callbacks {
    open:
        unsafe extern "C" fn(*const c_char, u16, *const c_char, *const u8, u32, u32) -> *mut c_void,
    read: unsafe extern "C" fn(*mut c_void, *mut u8, u32, u32) -> i32,
    close: unsafe extern "C" fn(*mut c_void),
    write: unsafe extern "C" fn(*mut c_void, *const u8, u32, u32) -> i32,
}

struct Stream {
    callbacks: Callbacks,
    handle: *mut c_void,
    deadline: Instant,
}

fn timeout(deadline: Instant) -> io::Result<u32> {
    let left = deadline.saturating_duration_since(Instant::now());
    if left.is_zero() {
        return Err(ErrorKind::TimedOut.into());
    }
    Ok(left.as_millis().max(1) as u32)
}

/// A process-local marker, never a live handle. Existing providers that
/// return null for every failure retain their original fail-closed behavior.
#[unsafe(no_mangle)]
pub extern "C" fn weave_lab_tls_unreachable_v1() -> *mut c_void {
    static UNREACHABLE: u8 = 0;
    std::ptr::from_ref(&UNREACHABLE).cast_mut().cast()
}

impl DnsTls for Callbacks {
    fn request(
        &self,
        server: SocketAddr,
        name: &str,
        data: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>> {
        let ip = CString::new(server.ip().to_string()).unwrap();
        let name = CString::new(name).unwrap();
        // SAFETY: both strings and the complete request stay alive for the call.
        let handle = unsafe {
            (self.open)(
                ip.as_ptr(),
                server.port(),
                name.as_ptr(),
                data.as_ptr(),
                data.len() as u32,
                timeout(deadline)?,
            )
        };
        if handle == weave_lab_tls_unreachable_v1() {
            return Err(ErrorKind::HostUnreachable.into());
        }
        if handle.is_null() {
            return Err(io::Error::other("TLS connection or request failed"));
        }
        Ok(Box::new(Stream {
            callbacks: *self,
            handle,
            deadline,
        }))
    }
}
// SAFETY: the v2 ABI requires a transferable, exclusively owned handle.
// The pool moves a Stream out before making any host call.
unsafe impl Send for Stream {}
impl TlsStream for Stream {
    fn send_next(&mut self, data: &[u8], deadline: Instant) -> io::Result<()> {
        self.deadline = deadline;
        // SAFETY: data is borrowed for this call and the handle has one owner.
        let rc = unsafe {
            (self.callbacks.write)(
                self.handle,
                data.as_ptr(),
                data.len() as u32,
                timeout(deadline)?,
            )
        };
        if rc != 0 {
            return Err(ErrorKind::BrokenPipe.into());
        }
        Ok(())
    }
}
impl Read for Stream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        // SAFETY: this thread owns the stream and borrows the output exclusively.
        let n = unsafe {
            (self.callbacks.read)(
                self.handle,
                buf.as_mut_ptr(),
                buf.len() as u32,
                timeout(self.deadline)?,
            )
        };
        if n < 0 || n as usize > buf.len() {
            return Err(io::Error::other("TLS read failed"));
        }
        Ok(n as usize)
    }
}
impl Drop for Stream {
    fn drop(&mut self) {
        // SAFETY: only a successful open constructs this owner.
        unsafe { (self.callbacks.close)(self.handle) }
    }
}

const LOCAL: Ipv4Addr = Ipv4Addr::LOCALHOST;

fn fixture_ip() -> Ipv4Addr {
    if cfg!(target_os = "android") && std::env::var("WEAVE_EMULATOR_LOOPBACK").as_deref() == Ok("1")
    {
        // Android Emulator's alias for the host's 127.0.0.1, only for this test.
        Ipv4Addr::new(10, 0, 2, 2)
    } else {
        LOCAL
    }
}
const WAIT: Duration = Duration::from_secs(6);

fn proxy(port: u16) -> TcpStream {
    let socket = TcpStream::connect((LOCAL, port)).unwrap();
    socket.set_read_timeout(Some(WAIT)).unwrap();
    socket
}

const OK: &str = "HTTP/1.1 200 Connection Established\r\n";
fn connect(port: u16, dest: u16, host: &str, status: &str) {
    let mut socket = proxy(port);
    write!(socket, "CONNECT {host}:{dest} HTTP/1.1\r\n\r\n").unwrap();
    let mut data = String::new();
    let mut stream = io::BufReader::new(socket);
    io::BufRead::read_line(&mut stream, &mut data).unwrap();
    assert_eq!(data, status, "{host}");
    data.clear();
    io::BufRead::read_line(&mut stream, &mut data).unwrap();
    assert_eq!(data, "\r\n");
}

fn datagram(port: u16, cycle: u32) {
    let echo = UdpSocket::bind((LOCAL, 0)).unwrap();
    echo.set_read_timeout(Some(WAIT)).unwrap();
    let mut control = proxy(port);
    control
        .write_all(&[5, 1, 0, 5, 3, 0, 1, 0, 0, 0, 0, 0, 0])
        .unwrap();
    let mut response = [0; 12];
    control.read_exact(&mut response).unwrap();
    assert_eq!(response[..6], [5, 0, 5, 0, 0, 1]);
    let relay = u16::from_be_bytes([response[10], response[11]]);
    let client = UdpSocket::bind((LOCAL, 0)).unwrap();
    client.set_read_timeout(Some(WAIT)).unwrap();
    let name = format!("udp{cycle}.test");
    let mut msg = vec![0, 0, 0, 3, name.len() as u8];
    msg.extend(name.as_bytes());
    msg.extend(echo.local_addr().unwrap().port().to_be_bytes());
    msg.extend(b"weave");
    client.send_to(&msg, (LOCAL, relay)).unwrap();
    let mut buf = [0; 64];
    let (n, from) = echo.recv_from(&mut buf).unwrap();
    assert_eq!(&buf[..n], b"weave");
    echo.send_to(&buf[..n], from).unwrap();
    let (n, _) = client.recv_from(&mut buf).unwrap();
    assert_eq!(&buf[n - 5..n], b"weave");
}

/// # Safety
/// The caller provides the same live callbacks as weave_lab_apply_tls_v2.
/// Reserved for validation/encrypted.py, in a separate test process.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_probe_tls_v2(port: u16, tls: *const Callbacks) -> i32 {
    if tls.is_null() {
        return -1;
    }
    #[cfg(all(feature = "device-test", not(target_os = "android")))]
    if let Ok(fd) = std::env::var("WEAVE_TEST_TUN") {
        // SAFETY: the host owns this table for the entire synchronous probe.
        return live_tun(unsafe { *tls }, port, &fd);
    }
    let listener = TcpListener::bind((LOCAL, 0)).unwrap();
    let dest = listener.local_addr().unwrap().port();
    let cycles: u32 = std::env::var("WEAVE_TLS_CYCLES")
        .map(|v| v.parse().unwrap())
        .unwrap_or(0);
    let mut start = Instant::now();
    let mut bound = 0;
    let span = if cycles % 60 == 0 { 30 } else { 1 };
    let mut total_opened = 0;
    let mut total_reused = 0;
    let mut total_pipelined = 0;
    for cycle in 0..cycles + 2 {
        if cycle == 2 {
            start = Instant::now();
        }
        let index = cycle.saturating_sub(2);
        let scope = if cycle < 2 { cycle } else { index / span };
        let proto = if scope % 2 == 0 { "DOT" } else { "DOH" };
        let path = if proto == "DOH" { ",/dns-query" } else { "" };
        let apply = |name: &str, mode: &str| {
            let ip = fixture_ip();
            let text=format!("DNS,{ip}:{port},{mode},{proto},{name}{path}\nDOMAIN-SUFFIX,test,DIRECT\nMATCH,REJECT");
            let bound = unsafe { weave_lab_apply_tls_v2(text.as_ptr(), text.len(), tls) };
            assert!(bound > 0);
            bound as u16
        };
        if cycle < 2 || index % span == 0 {
            bound = apply("resolver.test", "DUAL");
        }
        let names = if cycle < 2 { 8 } else { 1 };
        for i in 0..names {
            let name = format!("item{cycle}-{i}.test");
            for _ in 0..2 {
                connect(bound, dest, &name, OK);
                drop(listener.accept().unwrap());
            }
        }
        datagram(bound, cycle);
        let stats = || {
            INSTANCE
                .lock()
                .unwrap()
                .as_ref()
                .unwrap()
                .dns_stats()
                .unwrap()
        };
        let s = stats();
        let batches = u64::from(1 + index % span);
        assert_eq!(
            (s.hits, s.entries, s.errors, s.udp_queries, s.tcp_queries),
            (
                names * batches,
                (names as usize + 1) * batches as usize,
                0,
                0,
                0
            )
        );
        let queries = (names + 1) * 2 * batches;
        assert_eq!(
            (s.dot_queries, s.doh_queries),
            if proto == "DOT" {
                (queries, 0)
            } else {
                (0, queries)
            }
        );
        if cycle < 2 {
            assert!(
                s.tls_opened + s.tls_reused + s.dot_pipelined + s.doh_pipelined == 18
                    && s.tls_opened <= 2
                    && s.tls_reconnected == 0,
                "{s:?}"
            );
            let expected = if proto == "DOT" {
                (1, 8, 9, 0)
            } else {
                (1, 9, 0, 8)
            };
            assert_eq!(
                (s.tls_opened, s.tls_reused, s.dot_pipelined, s.doh_pipelined),
                expected
            );
            println!(
                "TLS_POOL {proto} opened={} reused={} idle={} pipelined={}",
                s.tls_opened,
                s.tls_reused,
                s.tls_idle,
                s.dot_pipelined + s.doh_pipelined
            );
        }
        if cycle >= 2 {
            if batches == u64::from(span) {
                assert_eq!(
                    s.tls_opened + s.tls_reused + s.dot_pipelined + s.doh_pipelined,
                    queries
                );
                assert!(s.tls_opened <= 2 && s.tls_idle <= 2, "{s:?}");
                total_opened += s.tls_opened;
                total_reused += s.tls_reused;
                total_pipelined += s.dot_pipelined + s.doh_pipelined;
            }
            let n = cycle - 1;
            // A fixed timeline prevents accumulated scheduler slack on macOS.
            std::thread::sleep(Duration::from_secs(n.into()).saturating_sub(start.elapsed()));
            if n % 60 == 0 || n == cycles {
                println!(
                    "TLS_LOAD seconds={} cycles={n} queries={} hits={n} tcp={} udp={n} opened={total_opened} reused={total_reused} pipelined={total_pipelined}",
                    start.elapsed().as_secs(),
                    n * 4,
                    n * 2
                );
            }
            continue;
        }
        let cfg = format!("DNS,{}:{port},DUAL,{proto},resolver.test{path}\nSELECT,出口,DIRECT,REJECT\nDOMAIN,item{cycle}-0.test,出口\nMATCH,REJECT",fixture_ip());
        let start = Instant::now();
        assert_eq!(
            unsafe { super::weave_lab_reload_rules_v1(cfg.as_ptr(), cfg.len()) },
            0
        );
        assert_eq!(stats().entries, 0);
        connect(bound, dest, &format!("item{cycle}-0.test"), OK);
        drop(listener.accept().unwrap());
        let s = stats();
        assert_eq!(
            (s.tls_opened, s.tls_reused, s.entries, s.errors),
            (0, 1, 1, 0)
        );
        println!(
            "TLS_RELOAD {proto} host=mixed opened=0 reused=1 queries=2 total_us={}",
            start.elapsed().as_micros()
        );
        let group = "出口";
        let choose = |name: &str| unsafe {
            super::weave_lab_select_v1(group.as_ptr(), group.len(), name.as_ptr(), name.len())
        };
        assert_eq!(choose("DIRECT"), 0);
        assert_eq!(choose("missing"), -1);
        assert_eq!(choose("REJECT"), 1);
        let host = format!("item{cycle}-0.test");
        connect(bound, dest, &host, "HTTP/1.1 403 Forbidden\r\n");
        assert_eq!(choose("DIRECT"), 1);
        connect(bound, dest, &host, OK);
        drop(listener.accept().unwrap());
        let selected = stats();
        assert_eq!(
            (selected.tls_idle, selected.entries, selected.hits),
            (1, 1, 1)
        );
        println!("TLS_SELECTION {proto} host=mixed idle=1 hits=1 changed=2");
        assert_eq!(super::weave_lab_trim_memory_v1(), 0);
        let after = stats();
        assert_eq!((after.entries, after.tls_idle, after.errors), (0, 0, 0));
        println!("TLS_TRIM {proto} host=mixed entries=0 idle=0");
        encrypted_tunnel(unsafe { *tls }, port, proto, path);
        pair_latency(unsafe { *tls }, port, proto, path);
        burst(unsafe { *tls }, port, proto, path);
        tun_burst(unsafe { *tls }, port, proto, path);
        reload_busy(unsafe { *tls }, port, proto, path);
        for identity in ["127.0.0.1", "::1"] {
            assert_eq!(apply(identity, "A"), bound);
            for name in ["ip-first.test", "ip-second.test"] {
                connect(bound, dest, name, OK);
                drop(listener.accept().unwrap());
            }
            let s = stats();
            assert_eq!(
                (s.tls_opened, s.tls_reused, s.entries, s.errors),
                (1, 1, 2, 0)
            );
        }
        for name in ["wrong.test", "untrusted.test", "127.0.0.2", "stall.test"] {
            assert_eq!(apply(name, "A"), bound);
            let start = Instant::now();
            connect(bound, dest, "item.test", "HTTP/1.1 502 Bad Gateway\r\n");
            let s = stats();
            assert_eq!(
                (s.errors, s.entries, s.udp_queries, s.tcp_queries),
                (1, 0, 0, 0)
            );
            if name == "stall.test" {
                assert!((Duration::from_millis(1500)..Duration::from_millis(3500))
                    .contains(&start.elapsed()));
            }
        }
        println!("TLS_IP {proto} vpn=off v4=2 v6=2 opened=2 reused=2 mismatched_ip=rejected");
        println!("TLS_OK {proto} queries=18 hits=8 tcp=16 udp=1 wrong_name=rejected untrusted=rejected stall=bounded cleartext=0");
    }
    encrypted_endpoints(unsafe { *tls }, port);
    weave_lab_stop()
}

fn encrypted_endpoints(tls: Callbacks, port: u16) {
    let cfg = format!(
        "DNS-BOOTSTRAP,{}:{port},A,DOT,resolver.test\n\
         DNS,https://Resolver.Test:{port}/dns-query,A\n\
         DNS-POLICY,*.dot.test,tls://resolver.test:{port},A\n\
         MATCH,REJECT",
        fixture_ip()
    );
    let policy =
        weave_core::Policy::compile_with_tls(&cfg, Some(std::sync::Arc::new(tls))).unwrap();
    let resolver = policy.resolver().unwrap();
    for name in ["one.test", "two.test", "one.dot.test", "two.dot.test"] {
        assert_eq!(
            resolver.resolve(name).unwrap().as_ref(),
            &[std::net::IpAddr::from(LOCAL)]
        );
    }
    let s = resolver.stats();
    let b = resolver.bootstrap_stats().unwrap();
    assert_eq!(
        (
            s.tls_opened,
            s.tls_reused,
            s.doh_queries,
            s.dot_queries,
            s.entries
        ),
        (2, 2, 2, 2, 4)
    );
    assert_eq!(
        (b.tls_opened, b.dot_queries, b.hits, b.entries),
        (1, 1, 1, 1)
    );
    assert_eq!(
        s.udp_queries + s.tcp_queries + b.udp_queries + b.tcp_queries,
        0
    );
    let attempts = if cfg!(target_os = "android") && fixture_ip() == LOCAL {
        0
    } else {
        2
    };
    assert_eq!(
        (s.tls_alternate_attempts, b.tls_alternate_attempts),
        (attempts, 0)
    );
    println!("TLS_ALTERNATE attempts={attempts} opened=2 reused=2 bootstrap=1");
    resolver.trim_memory();
    let (s, b) = (resolver.stats(), resolver.bootstrap_stats().unwrap());
    assert_eq!(s.entries + b.entries + s.tls_idle + b.tls_idle, 0);
    println!("TLS_URLS bootstrap=1 doh=2 dot=2 opened=3 reused=2 cleartext=0 trimmed=1");
}

// Build IPv4 datagrams independently of the packet parser under test.
fn frame(ip: [u8; 4], port: u16, data: &[u8]) -> Vec<u8> {
    let mut packet = vec![0x45, 0];
    packet.extend(((28 + data.len()) as u16).to_be_bytes());
    packet.extend([0, 0, 0x40, 0, 64, 17, 0, 0, 10, 0, 0, 1]);
    packet.extend(ip);
    let mut sum = packet
        .chunks_exact(2)
        .map(|x| u32::from(u16::from_be_bytes([x[0], x[1]])))
        .sum::<u32>();
    while sum > 65535 {
        sum = (sum & 65535) + (sum >> 16);
    }
    packet[10..12].copy_from_slice(&(!(sum as u16)).to_be_bytes());
    packet.extend(24565u16.to_be_bytes());
    packet.extend(port.to_be_bytes());
    packet.extend(((8 + data.len()) as u16).to_be_bytes());
    packet.extend([0, 0]);
    packet.extend_from_slice(data);
    packet
}

fn shared_query(tun: &mut weave_core::Tun, proto: &str) {
    let start = Instant::now();
    let before = tun.dns_stats().unwrap();
    let mut seen = [false; 128];
    let mut accept = |data: &[u8]| {
        let answer = &data[28..];
        let id = usize::from(u16::from_be_bytes([answer[0], answer[1]]));
        assert!(!std::mem::replace(&mut seen[id], true));
        assert_eq!(&answer[2..8], &[129, 128, 0, 1, 0, 1]);
        assert_eq!(&answer[12..23], b"\x04real\x04test\0");
        if id % 2 == 0 {
            assert_eq!(answer[24], 1);
            assert!(answer.ends_with(&LOCAL.octets()));
        } else {
            assert_eq!(answer[24], 28);
            assert!(answer.ends_with(&std::net::Ipv6Addr::LOCALHOST.octets()));
        }
    };
    let count = tun.stats().dns_questions;
    let mut q = *b"\0\0\x01\0\0\x01\0\0\0\0\0\0\x04real\x04test\0\0\x01\0\x01";
    for id in 0..128 {
        q[1] = id;
        q[24] = if id % 2 == 0 { 1 } else { 28 };
        tun.input(&frame([198, 18, 0, 2], 53, &q), &mut accept)
            .unwrap();
    }
    while tun.stats().dns_questions - count < 128 {
        assert!(start.elapsed() < WAIT);
        tun.poll(Duration::from_millis(50), &mut accept).unwrap();
    }
    assert!(seen.into_iter().all(|v| v));
    let stats = tun.dns_stats().unwrap();
    let reuse = stats.tls_reused - before.tls_reused;
    let merged = stats.coalesced - before.coalesced;
    let hits = stats.hits - before.hits;
    assert_eq!(stats.tls_opened, before.tls_opened);
    assert_eq!(
        (reuse, stats.misses - before.misses, hits + merged),
        (1, 1, 127)
    );
    assert_eq!(
        stats.dot_queries + stats.doh_queries - before.dot_queries - before.doh_queries,
        2
    );
    println!("TLS_TUN_SHARED {proto} clients=128 upstream=2 opened=0 reused={reuse} coalesced={merged} hits={hits} total_us={}",start.elapsed().as_micros());
}

fn encrypted_tunnel(tls: Callbacks, port: u16, proto: &str, path: &str) {
    let ip = fixture_ip();
    let cfg = format!("DNS,{ip}:{port},DUAL,{proto},resolver.test{path}\nDNS-REAL,+.real.test\nDNS-REAL,four.test\nDNS-REAL,ipv6.test\nDNS-POLICY,four.test,{ip}:{port},A,{proto},resolver.test{path}\nDNS-POLICY,ipv6.test,{ip}:{port},AAAA,{proto},resolver.test{path}\nSELECT,出口,DIRECT,REJECT\nDOMAIN-SUFFIX,test,出口\nMATCH,REJECT");
    let policy =
        weave_core::Policy::compile_with_tls(&cfg, Some(std::sync::Arc::new(tls))).unwrap();
    let mut tun = weave_core::Tun::new(policy, 1500, 16).unwrap();
    let echo = UdpSocket::bind((LOCAL, 0)).unwrap();
    echo.set_read_timeout(Some(WAIT)).unwrap();
    let dest = echo.local_addr().unwrap().port();
    let server = std::thread::spawn(move || {
        let mut data = [0; 32];
        for i in 0..12u8 {
            let (n, from) = echo.recv_from(&mut data).unwrap();
            assert_eq!(&data[..n], &[i, 1, 2]);
            echo.send_to(&[i, 3, 4], from).unwrap();
        }
    });
    let start = Instant::now();
    let mut elapsed = [0; 12];
    for i in 0..12u8 {
        let began = Instant::now();
        let mut q = b"\0\x42\x01\0\0\x01\0\0\0\0\0\0\x04tunA\x04test\0\0\x01\0\x01".to_vec();
        q[16] += i;
        let mut address = None;
        tun.input(&frame([198, 18, 0, 2], 53, &q), |reply| {
            assert_eq!(&reply[28..32], &[0, 66, 129, 128]);
            address = Some(reply[reply.len() - 4..].try_into().unwrap());
        })
        .unwrap();
        let address = address.unwrap();
        assert_eq!(address, [198, 18, 0, 4 + i]);
        tun.input(&frame(address, dest, &[i, 1, 2]), |_| panic!())
            .unwrap();
        let mut ok = false;
        let sent = Instant::now();
        while !ok {
            assert!(sent.elapsed() < WAIT, "{:?}", tun.stats());
            tun.poll(Duration::from_millis(50), |reply| {
                assert_eq!(&reply[12..16], &address);
                assert_eq!(&reply[28..], &[i, 3, 4]);
                ok = true;
            })
            .unwrap();
        }
        elapsed[i as usize] = began.elapsed().as_micros();
    }
    server.join().unwrap();
    let total = start.elapsed().as_micros();
    elapsed[1..].sort_unstable();
    shared_query(&mut tun, proto);
    for (label, kind) in [(b"real", 28u8), (b"four", 1), (b"ipv6", 28)] {
        let mut question = b"\0\x42\x01\0\0\x01\0\0\0\0\0\0\x04real\x04test\0\0\x01\0\x01".to_vec();
        question[13..17].copy_from_slice(label);
        question[24] = kind;
        let mut response = Vec::new();
        tun.input(&frame([198, 18, 0, 2], 53, &question), |data| {
            response.extend_from_slice(&data[28..])
        })
        .unwrap();
        if label == b"real" && kind == 28 {
            assert!(!response.is_empty());
        }
        let query_start = Instant::now();
        while response.is_empty() {
            assert!(query_start.elapsed() < WAIT);
            tun.poll(Duration::from_millis(50), |data| {
                response.extend_from_slice(&data[28..])
            })
            .unwrap();
        }
        assert_eq!(&response[..8], &[0, 66, 129, 128, 0, 1, 0, 1]);
        assert_eq!(&response[12..question.len()], &question[12..]);
        if kind == 1 {
            assert!(response.ends_with(&LOCAL.octets()));
        } else {
            assert!(response.ends_with(&std::net::Ipv6Addr::LOCALHOST.octets()));
        }
    }
    let s = tun.dns_stats().unwrap();
    assert_eq!(
        (
            s.errors,
            s.udp_queries,
            s.tcp_queries,
            s.misses,
            s.hits + s.coalesced
        ),
        (0, 0, 0, 15, 128)
    );
    assert_eq!(s.dot_queries + s.doh_queries, 28);
    assert_eq!(
        s.tls_opened + s.tls_reused + s.dot_pipelined + s.doh_pipelined,
        28
    );
    assert!(s.tls_opened <= 2 && s.tls_reconnected == 0);
    let expected = if proto == "DOT" {
        (1, 14, 13, 0)
    } else {
        (1, 15, 0, 12)
    };
    assert_eq!(
        (s.tls_opened, s.tls_reused, s.dot_pipelined, s.doh_pipelined),
        expected
    );
    let t = tun.stats();
    assert_eq!(
        (
            t.udp_sent,
            t.udp_received,
            t.dns_questions,
            t.failed,
            t.udp_dropped
        ),
        (12, 12, 143, 0, 0)
    );
    let choose = |tun: &mut weave_core::Tun, name: &str| unsafe {
        let group = "出口";
        super::adapter::weave_lab_tun_select_v1(
            tun,
            group.as_ptr(),
            group.len(),
            name.as_ptr(),
            name.len(),
        )
    };
    assert_eq!(choose(&mut tun, "DIRECT"), 0);
    assert_eq!(choose(&mut tun, "missing"), -1);
    assert_eq!(tun.stats().active_udp, 12);
    assert_eq!(choose(&mut tun, "REJECT"), 1);
    assert_eq!(tun.stats().active_udp, 0);
    let selected = tun.dns_stats().unwrap();
    assert_eq!((selected.tls_idle, selected.entries), (1, s.entries));
    assert_eq!(choose(&mut tun, "DIRECT"), 1);
    println!("TLS_SELECTION {proto} host=tun idle=1 udp_retired=12 changed=2");
    let before = Instant::now();
    assert_eq!(
        unsafe { super::adapter::weave_lab_tun_reload_rules_v1(&mut tun, cfg.as_ptr(), cfg.len()) },
        0
    );
    let reset = tun.dns_stats().unwrap();
    assert_eq!(
        (reset.tls_idle, reset.entries, tun.stats().active_udp),
        (1, 0, 0)
    );
    let q = b"\0\x42\x01\0\0\x01\0\0\0\0\0\0\x04real\x04test\0\0\x01\0\x01";
    let mut answer = Vec::new();
    tun.input(&frame([198, 18, 0, 2], 53, q), |_| {
        panic!("old cache survived reload")
    })
    .unwrap();
    while answer.is_empty() {
        assert!(before.elapsed() < WAIT);
        tun.poll(Duration::from_millis(50), |data| {
            answer.extend_from_slice(&data[28..])
        })
        .unwrap();
    }
    assert!(answer.ends_with(&LOCAL.octets()));
    let after = tun.dns_stats().unwrap();
    assert_eq!(
        (
            after.tls_opened,
            after.tls_reused,
            after.entries,
            after.errors
        ),
        (0, 1, 1, 0)
    );
    println!(
        "TLS_RELOAD {proto} host=tun opened=0 reused=1 queries=2 total_us={}",
        before.elapsed().as_micros()
    );
    assert_eq!(
        unsafe { super::adapter::weave_lab_tun_trim_memory_v1(&mut tun) },
        0
    );
    let trimmed = tun.dns_stats().unwrap();
    assert_eq!(
        (trimmed.entries, trimmed.tls_idle, trimmed.errors),
        (0, 0, 0)
    );
    println!("TLS_TRIM {proto} host=tun entries=0 idle=0");
    println!("TLS_TUN {proto} domains=15 queries=28 real=131 opened={} reused={} pipelined={} udp=12 cleartext=0 virtual_us={total} first_us={} warm_p50_us={} warm_max_us={}",s.tls_opened,s.tls_reused,s.dot_pipelined + s.doh_pipelined,elapsed[0],elapsed[6],elapsed[11]);
}

fn pair_latency(tls: Callbacks, port: u16, proto: &str, path: &str) {
    let ip = fixture_ip();
    let cfg = format!("DNS,{ip}:{port},DUAL,{proto},resolver.test{path}\nMATCH,REJECT");
    let policy =
        weave_core::Policy::compile_with_tls(&cfg, Some(std::sync::Arc::new(tls))).unwrap();
    let resolver = policy.resolver().unwrap();
    for mode in ["single", "split"] {
        let mut samples = [0u128; 32];
        for i in 0..=32 {
            let name = format!("{mode}{i}.test");
            let start = Instant::now();
            let answer = resolver.resolve(&name).unwrap();
            let elapsed = start.elapsed().as_micros();
            assert_eq!(
                answer.as_ref(),
                &[
                    std::net::IpAddr::from(LOCAL),
                    std::net::Ipv6Addr::LOCALHOST.into()
                ]
            );
            if i != 0 {
                samples[i - 1] = elapsed;
            }
        }
        samples.sort_unstable();
        println!("TLS_LATENCY {proto} response_records={mode} names=32 queries=64 warm_p50_us={} warm_p95_us={} max_us={}",samples[15],samples[30],samples[31]);
    }
    let s = resolver.stats();
    assert_eq!(
        (
            s.tls_opened,
            s.tls_idle,
            s.tls_reconnected,
            s.doh_queries + s.dot_queries,
            s.hits,
            s.errors
        ),
        (1, 1, 0, 132, 0, 0)
    );
    assert_eq!(s.tls_reused + s.doh_pipelined + s.dot_pipelined, 131);
}

// Measure only the isolated TUN load, without logging any query or endpoint.
#[derive(Default)]
struct Timings {
    connect: AtomicU64,
    read: AtomicU64,
    write: AtomicU64,
    reads: AtomicU64,
}

struct Timed<T>(T, std::sync::Arc<Timings>);

impl DnsTls for Timed<Callbacks> {
    fn request(
        &self,
        server: SocketAddr,
        name: &str,
        data: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>> {
        let start = Instant::now();
        let stream = self.0.request(server, name, data, deadline)?;
        self.1
            .connect
            .fetch_max(start.elapsed().as_micros() as u64, Relaxed);
        Ok(Box::new(Timed(stream, self.1.clone())))
    }
}

impl TlsStream for Timed<Box<dyn TlsStream>> {
    fn send_next(&mut self, data: &[u8], deadline: Instant) -> io::Result<()> {
        let start = Instant::now();
        self.0.send_next(data, deadline)?;
        self.1
            .write
            .fetch_max(start.elapsed().as_micros() as u64, Relaxed);
        Ok(())
    }
}

impl Read for Timed<Box<dyn TlsStream>> {
    fn read(&mut self, data: &mut [u8]) -> io::Result<usize> {
        let start = Instant::now();
        let n = self.0.read(data)?;
        self.1
            .read
            .fetch_max(start.elapsed().as_micros() as u64, Relaxed);
        self.1.reads.fetch_add(1, Relaxed);
        Ok(n)
    }
}

fn reload_busy(tls: Callbacks, port: u16, proto: &str, path: &str) {
    use std::sync::{mpsc, Arc, Mutex};
    struct Held {
        tls: Callbacks,
        opened: mpsc::Sender<()>,
        release: Mutex<()>,
    }
    impl DnsTls for Held {
        fn request(
            &self,
            server: SocketAddr,
            name: &str,
            data: &[u8],
            deadline: Instant,
        ) -> io::Result<Box<dyn TlsStream>> {
            let stream = self.tls.request(server, name, data, deadline)?;
            // The provider has already authenticated and sent the question.
            // Let the owner change rules before Rust consumes the first byte.
            self.opened.send(()).unwrap();
            drop(self.release.lock().unwrap());
            Ok(stream)
        }
    }
    let (opened, signal) = mpsc::channel();
    let provider = Arc::new(Held {
        tls,
        opened,
        release: Mutex::new(()),
    });
    let cfg = format!(
        "DNS,{}:{port},A,{proto},resolver.test{path}\nDNS-MODE,redir-host\nMATCH,REJECT",
        fixture_ip()
    );
    let policy = weave_core::Policy::compile_with_tls(&cfg, Some(provider.clone())).unwrap();
    let mut tun = weave_core::Tun::new(policy, 1500, 8).unwrap();
    let mut q = *b"\0\0\x01\0\0\x01\0\0\0\0\0\0\x04busy\x04test\0\0\x01\0\x01";
    let hold = provider.release.lock().unwrap();
    tun.input(&frame([198, 18, 0, 2], 53, &q), |_| panic!())
        .unwrap();
    signal.recv_timeout(WAIT).unwrap();
    tun.reload_rules(&cfg.replace("MATCH,REJECT", "DST-PORT,443,REJECT\nMATCH,REJECT"))
        .unwrap();
    assert_eq!(tun.dns_stats().unwrap().tls_active, 1);
    drop(hold);
    for expected in [0, 1] {
        let start = Instant::now();
        if expected == 1 {
            q[1] = 1;
            tun.input(&frame([198, 18, 0, 2], 53, &q), |_| {
                panic!("stale DNS answer")
            })
            .unwrap();
        }
        let mut received = false;
        while !received {
            assert!(start.elapsed() < WAIT);
            tun.poll(Duration::from_millis(25), |data| {
                let a = &data[28..];
                assert_eq!((a[1], a[7]), (expected, expected));
                assert_eq!(a[3] & 15, if expected == 1 { 0 } else { 2 });
                if expected == 1 {
                    assert!(a.ends_with(&LOCAL.octets()));
                }
                received = true;
            })
            .unwrap();
        }
        let s = tun.dns_stats().unwrap();
        assert_eq!(
            (s.tls_opened, s.tls_idle, s.entries, s.tls_reused),
            (0, 1, expected as usize, expected as u64)
        );
        if expected == 1 {
            println!(
                "TLS_BUSY_RELOAD {proto} active=1 retired=1 opened=0 reused=1 elapsed_us={}",
                start.elapsed().as_micros()
            );
        }
    }
    assert!(signal.try_recv().is_err());
}

// Unlike shared_query, every packet here requires its own cache miss.
// Check question, address family and payload even if answers arrive out of order.
fn tun_burst(tls: Callbacks, port: u16, proto: &str, path: &str) {
    let cfg = format!(
        "DNS,{}:{port},DUAL,{proto},resolver.test{path}\nDNS-MODE,redir-host\nMATCH,REJECT",
        fixture_ip()
    );
    let metrics = std::sync::Arc::new(Timings::default());
    let tls = Timed(tls, metrics.clone());
    let policy =
        weave_core::Policy::compile_with_tls(&cfg, Some(std::sync::Arc::new(tls))).unwrap();
    let mut tun = weave_core::Tun::new(policy, 1500, 64).unwrap();
    for phase in 0..2usize {
        let before = tun.dns_stats().unwrap();
        let mut times = [None; 64];
        let start = Instant::now();
        let mut q = *b"\0\0\x01\0\0\x01\0\0\0\0\0\0\x04q000\x04test\0\0\x01\0\x01";
        for i in 0..64 {
            let id = phase * 64 + i;
            q[1] = id as u8;
            q[14..17].copy_from_slice(format!("{id:03}").as_bytes());
            q[24] = if i % 2 == 0 { 1 } else { 28 };
            tun.input(&frame([198, 18, 0, 2], 53, &q), |_| {
                panic!("expected asynchronous lookup {id}")
            })
            .unwrap();
        }
        while (tun.stats().dns_questions as usize) < (phase + 1) * 64 {
            assert!(start.elapsed() < WAIT);
            tun.poll(Duration::from_millis(50), |data| {
                let answer = &data[28..];
                let id = u16::from_be_bytes([answer[0], answer[1]]) as usize;
                assert_eq!(id / 64, phase);
                assert!(times[id % 64]
                    .replace(start.elapsed().as_micros())
                    .is_none());
                assert_eq!(&answer[2..8], &[129, 128, 0, 1, 0, 1]);
                assert_eq!(&answer[13..17], format!("q{id:03}").as_bytes());
                if id % 2 == 0 {
                    assert_eq!(answer[24], 1);
                    assert!(answer.ends_with(&LOCAL.octets()));
                } else {
                    assert_eq!(answer[24], 28);
                    assert!(answer.ends_with(&std::net::Ipv6Addr::LOCALHOST.octets()));
                }
            })
            .unwrap();
        }
        let s = tun.dns_stats().unwrap();
        let opened = s.tls_opened - before.tls_opened;
        let reused = s.tls_reused - before.tls_reused;
        let pipelined =
            s.dot_pipelined + s.doh_pipelined - before.dot_pipelined - before.doh_pipelined;
        assert_eq!(
            (s.errors, s.tls_active, s.in_flight, s.entries),
            (0, 0, 0, (phase + 1) * 64)
        );
        assert_eq!(opened + reused + pipelined, 128);
        assert!(s.tls_opened <= 4 && s.tls_reconnected == 0 && s.tls_idle == s.tls_opened as usize);
        let mut times = times.map(Option::unwrap);
        times.sort_unstable();
        println!("TLS_TUN_IO {proto} phase={phase} open_max_us={} write_max_us={} read_max_us={} reads={} first_us={}",metrics.connect.swap(0,Relaxed),metrics.write.swap(0,Relaxed),metrics.read.swap(0,Relaxed),metrics.reads.swap(0,Relaxed),times[0]);
        println!("TLS_TUN_BURST {proto} phase={phase} names=64 queries=128 opened={opened} reused={reused} pipelined={pipelined} idle={} p50_us={} p95_us={} max_us={}",s.tls_idle,times[31],times[60],times[63]);
    }
    tun_records(&mut tun, proto);
    browser_burst(&mut tun, proto);
}

// Address and HTTPS questions for the same names must retain distinct
// answers even when they share a connection and a single transport write.
fn browser_burst(tun: &mut weave_core::Tun, proto: &str) {
    let before = tun.dns_stats().unwrap();
    let count = tun.stats().dns_questions;
    let mut times = [None; 64];
    let start = Instant::now();
    for id in 0..64u8 {
        let mut q = *b"\0\0\x01\0\0\x01\0\0\0\0\0\0\x04b000\x04test\0\0\x01\0\x01";
        q[1] = id;
        q[14..17].copy_from_slice(format!("{:03}", id / 2).as_bytes());
        q[24] = [1, 65, 28, 65][id as usize % 4];
        tun.input(&frame([198, 18, 0, 2], 53, &q), |_| {
            panic!("unexpected cache hit")
        })
        .unwrap();
    }
    while tun.stats().dns_questions < count + 64 {
        assert!(start.elapsed() < WAIT);
        tun.poll(Duration::from_millis(50), |data| {
            let answer = &data[28..];
            let id = u16::from_be_bytes([answer[0], answer[1]]) as usize;
            assert!(times[id].replace(start.elapsed().as_micros()).is_none());
            assert_eq!(&answer[2..8], &[129, 128, 0, 1, 0, 1]);
            assert_eq!(&answer[13..17], format!("b{:03}", id / 2).as_bytes());
            let kind = [1, 65, 28, 65][id % 4];
            assert_eq!((answer[24], answer[30]), (kind, kind));
            match kind {
                1 => assert!(answer.ends_with(&LOCAL.octets())),
                28 => assert!(answer.ends_with(&std::net::Ipv6Addr::LOCALHOST.octets())),
                _ => assert!(answer.ends_with(b"\0\x01\0\0\x01\0\x03\x02h2\0\x03\0\x02\x01\xbb")),
            }
        })
        .unwrap();
    }
    let s = tun.dns_stats().unwrap();
    let opened = s.tls_opened - before.tls_opened;
    let reused = s.tls_reused - before.tls_reused;
    let pipelined = s.dot_pipelined + s.doh_pipelined - before.dot_pipelined - before.doh_pipelined;
    assert_eq!(
        s.dot_queries + s.doh_queries - before.dot_queries - before.doh_queries,
        96
    );
    assert_eq!(
        (s.errors, s.tls_active, s.in_flight, s.entries),
        (0, 0, 0, before.entries + 64)
    );
    assert_eq!(opened + reused + pipelined, 96);
    let mut times = times.map(Option::unwrap);
    times.sort_unstable();
    println!("TLS_TUN_BROWSER {proto} names=32 queries=96 opened={opened} reused={reused} pipelined={pipelined} p50_us={} p95_us={} max_us={}",times[31],times[60],times[63]);
}

fn tun_records(tun: &mut weave_core::Tun, proto: &str) {
    let binding = b"\0\x01\0\0\x01\0\x03\x02h2\0\x03\0\x02\x01\xbb";
    let cases: &[(u16, &str, &[u8])] = &[
        (12, "7.2.0.192.in-addr.arpa", b"\x04node\x04test\0"),
        (15, "q000.test", b"\0\x0a\x04mail\x04test\0"),
        (16, "q000.test", b"\x03d\0x\x01\xff"),
        (33, "_sip._tcp.test", b"\0\0\0\x05\x20\xfb\x03srv\x04test\0"),
        (64, "_dns.test", binding),
        (65, "q000.test", binding),
    ];
    let initial = tun.dns_stats().unwrap();
    for pass in 0..2u8 {
        for &(kind, name, value) in cases {
            let mut q = vec![pass, kind as u8, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0];
            for label in name.split('.') {
                q.push(label.len() as u8);
                q.extend(label.as_bytes());
            }
            q.push(0);
            q.extend(kind.to_be_bytes());
            q.extend([0, 1]);
            let mut result = Vec::new();
            tun.input(&frame([198, 18, 0, 2], 53, &q), |frame| {
                result.extend_from_slice(&frame[28..])
            })
            .unwrap();
            assert_eq!(result.is_empty(), pass == 0);
            let end = Instant::now() + WAIT;
            while result.is_empty() {
                assert!(Instant::now() < end);
                tun.poll(Duration::from_millis(30), |frame| {
                    result.extend_from_slice(&frame[28..])
                })
                .unwrap();
            }
            assert_eq!(result[..2], q[..2]);
            assert_eq!(result[2..8], [129, 128, 0, 1, 0, 1]);
            assert_eq!(result[12..q.len()], q[12..]);
            let record = &result[q.len()..];
            assert_eq!(record[..6], [192, 12, 0, kind as u8, 0, 1]);
            let ttl = u32::from_be_bytes(record[6..10].try_into().unwrap());
            assert!((1..=if proto == "DOH" { 113 } else { 120 }).contains(&ttl));
            assert_eq!(
                usize::from(u16::from_be_bytes(record[10..12].try_into().unwrap())),
                value.len()
            );
            assert_eq!(&record[12..], value);
        }
    }
    let s = tun.dns_stats().unwrap();
    assert_eq!(
        (s.tls_opened, s.tls_reused, s.hits, s.errors, s.entries),
        (
            initial.tls_opened,
            initial.tls_reused + 6,
            initial.hits + 6,
            0,
            initial.entries + 6
        )
    );
    assert_eq!((s.udp_queries, s.tcp_queries), (0, 0));
    println!("TLS_TUN_RECORDS {proto} types=PTR,MX,TXT,SRV,SVCB,HTTPS reused=6 hits=6 cleartext=0");
}

// New names prevent the cache or identical-question coalescing from hiding load.
fn burst(tls: Callbacks, port: u16, proto: &str, path: &str) {
    let ip = fixture_ip();
    let cfg = format!("DNS,{ip}:{port},A,{proto},resolver.test{path}\nDNS-POLICY,+.dual.test,{ip}:{port},DUAL,{proto},resolver.test{path}\nMATCH,REJECT");
    let policy =
        weave_core::Policy::compile_with_tls(&cfg, Some(std::sync::Arc::new(tls))).unwrap();
    let resolver = policy.resolver().unwrap();
    for (suffix, n) in [("test", 1), ("dual.test", 2)] {
        let before = resolver.stats();
        let start = std::sync::Barrier::new(16);
        let begin = Instant::now();
        let mut times = std::thread::scope(|tasks| {
            let mut jobs = Vec::new();
            for i in 0..16 {
                let gate = &start;
                jobs.push(tasks.spawn(move || {
                    gate.wait();
                    let sent = Instant::now();
                    let result = resolver.resolve(&format!("burst{i}.{suffix}")).unwrap();
                    assert_eq!(result.len(), n);
                    assert_eq!(result[0], std::net::IpAddr::V4(LOCAL));
                    if n == 2 {
                        assert_eq!(
                            result[1],
                            std::net::IpAddr::V6(std::net::Ipv6Addr::LOCALHOST)
                        );
                    }
                    sent.elapsed().as_micros()
                }));
            }
            jobs.into_iter()
                .map(|t| t.join().unwrap())
                .collect::<Vec<_>>()
        });
        times.sort_unstable();
        let s = resolver.stats();
        let opened = s.tls_opened - before.tls_opened;
        let reused = s.tls_reused - before.tls_reused;
        let pipelined =
            s.dot_pipelined + s.doh_pipelined - before.dot_pipelined - before.doh_pipelined;
        let queries = (16 * n) as u64;
        assert_eq!((s.errors, s.entries, s.tls_active), (0, 16 * n, 0));
        assert_eq!(opened + reused + pipelined, queries);
        assert!(
            s.tls_peak <= 4
                && s.tls_opened <= 4
                && s.tls_idle <= 4
                && reused > 0
                && s.tls_reconnected == 0,
            "{s:?}"
        );
        println!("TLS_NATIVE_BURST {proto} queries={queries} active_peak={} waited={} opened={opened} reused={reused} pipelined={pipelined} idle={} elapsed_us={} p50_us={} max_us={}",s.tls_peak,s.tls_waits-before.tls_waits,s.tls_idle,begin.elapsed().as_micros(),times[7],times[15]);
    }
}

#[cfg(all(feature = "device-test", not(target_os = "android")))]
fn live_tun(tls: Callbacks, port: u16, fd: &str) -> i32 {
    let dns: u16 = std::env::var("WEAVE_PLAIN_PORT").unwrap().parse().unwrap();
    let cycles: u64 = std::env::var("WEAVE_DEVICE_SECONDS")
        .unwrap()
        .parse()
        .unwrap();
    let datagrams: u64 = std::env::var("WEAVE_EXPECT_DATAGRAMS")
        .unwrap()
        .parse()
        .unwrap();
    let rules = format!(
        "DNS,127.0.0.1:{dns},A\n\
         DNS-REAL,+.dot.test\nDNS-REAL,+.doh.test\n\
         DNS-POLICY,+.dot.test,127.0.0.1:{port},DUAL,DOT,resolver.test\n\
         DNS-POLICY,+.doh.test,127.0.0.1:{port},DUAL,DOH,resolver.test,/dns-query\n\
         DOMAIN,item.test,DIRECT\nMATCH,REJECT"
    );
    let policy =
        weave_core::Policy::compile_with_tls(&rules, Some(std::sync::Arc::new(tls))).unwrap();
    let mut tun = weave_core::Tun::new(policy, 1500, 128).unwrap();
    let batch = cfg!(target_os = "macos").then_some((1500, 64));
    if let Err(e) = super::pump::drive(&mut tun, fd, batch) {
        eprintln!("DEVICE_FAILURE {e}");
        return -2;
    }
    let s = tun.stats();
    let dns = tun.dns_stats().unwrap();
    println!("LIVE_TUN {s:?} reserved_bytes={}", tun.tcp_buffer_bytes());
    println!("LIVE_DNS {dns:?}");
    if (
        s.active_tcp,
        s.connecting,
        s.failed,
        s.overloaded,
        s.udp_dropped,
    ) != (0, 0, 0, 0, 0)
        || s.udp_sent != datagrams
        || s.udp_received != datagrams
        || s.dns_questions != cycles * 4 + 2
        || (dns.errors, dns.dot_queries, dns.doh_queries, dns.tls_opened)
            != (0, cycles * 2, cycles * 2, 2)
        || dns.tls_active != 0
        || dns.entries > 512
        || dns.in_flight != 0
        || dns.tls_opened + dns.tls_reused + dns.dot_pipelined + dns.doh_pipelined != cycles * 4
    {
        return -3;
    }
    0
}
