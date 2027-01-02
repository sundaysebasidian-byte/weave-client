use super::{weave_lab_apply_tls, weave_lab_stop, INSTANCE};
use std::ffi::{c_char, c_void, CString};
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::time::{Duration, Instant};
use weave_core::DnsTls;

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Callbacks {
    open:
        unsafe extern "C" fn(*const c_char, u16, *const c_char, *const u8, u32, u32) -> *mut c_void,
    read: unsafe extern "C" fn(*mut c_void, *mut u8, u32, u32) -> i32,
    close: unsafe extern "C" fn(*mut c_void),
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

impl DnsTls for Callbacks {
    fn request(
        &self,
        server: SocketAddr,
        name: &str,
        data: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn Read + '_>> {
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
const WAIT: Duration = Duration::from_secs(6);

fn proxy(port: u16) -> TcpStream {
    let socket = TcpStream::connect((LOCAL, port)).unwrap();
    socket.set_read_timeout(Some(WAIT)).unwrap();
    socket
}

fn connect(port: u16, dest: u16, host: &str, success: bool) {
    let mut socket = proxy(port);
    write!(socket, "CONNECT {host}:{dest} HTTP/1.1\r\n\r\n").unwrap();
    let status = if success {
        "HTTP/1.1 200 Connection Established\r\n"
    } else {
        "HTTP/1.1 502 Bad Gateway\r\n"
    };
    let mut data = String::new();
    let mut stream = io::BufReader::new(socket);
    io::BufRead::read_line(&mut stream, &mut data).unwrap();
    assert_eq!(data, status, "{host}");
    data.clear();
    io::BufRead::read_line(&mut stream, &mut data).unwrap();
    assert_eq!(data, "\r\n");
}

fn datagram(port: u16) {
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
    let mut msg = b"\0\0\0\x03\x08udp.test".to_vec();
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
/// The caller provides the same live callbacks as weave_lab_apply_tls.
/// Reserved for validation/encrypted.py, in a separate test process.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weave_lab_probe_tls(port: u16, tls: *const Callbacks) -> i32 {
    let listener = TcpListener::bind((LOCAL, 0)).unwrap();
    let dest = listener.local_addr().unwrap().port();
    let cycles: u32 = std::env::var("WEAVE_TLS_CYCLES")
        .map(|v| v.parse().unwrap())
        .unwrap_or(0);
    let mut start = Instant::now();
    for cycle in 0..cycles + 2 {
        if cycle == 2 {
            start = Instant::now();
        }
        let tick = Instant::now();
        let proto = if cycle % 2 == 0 { "DOT" } else { "DOH" };
        let path = if proto == "DOH" { ",/dns-query" } else { "" };
        let apply = |name: &str, mode: &str| {
            let text=format!("DNS,127.0.0.1:{port},{mode},{proto},{name}{path}\nDOMAIN-SUFFIX,test,DIRECT\nMATCH,REJECT");
            let bound = unsafe { weave_lab_apply_tls(text.as_ptr(), text.len(), tls) };
            assert!(bound > 0);
            bound as u16
        };
        let bound = apply("resolver.test", "DUAL");
        let names = if cycle < 2 { 8 } else { 1 };
        for i in 0..names {
            let name = format!("item{i}.test");
            for _ in 0..2 {
                connect(bound, dest, &name, true);
                drop(listener.accept().unwrap());
            }
        }
        datagram(bound);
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
        assert_eq!(
            (s.hits, s.entries, s.errors, s.udp_queries, s.tcp_queries),
            (names, names as usize + 1, 0, 0, 0)
        );
        let queries = (names + 1) * 2;
        assert_eq!(
            (s.dot_queries, s.doh_queries),
            if proto == "DOT" {
                (queries, 0)
            } else {
                (0, queries)
            }
        );
        if cycle >= 2 {
            std::thread::sleep(Duration::from_secs(1).saturating_sub(tick.elapsed()));
            let n = cycle - 1;
            if n % 60 == 0 || n == cycles {
                println!(
                    "TLS_LOAD seconds={} cycles={n} queries={} hits={n} tcp={} udp={n}",
                    start.elapsed().as_secs(),
                    n * 4,
                    n * 2
                );
            }
            continue;
        }
        for name in ["wrong.test", "untrusted.test", "stall.test"] {
            assert_eq!(apply(name, "A"), bound);
            let start = Instant::now();
            connect(bound, dest, "item.test", false);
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
        println!("TLS_OK {proto} queries=18 hits=8 tcp=16 udp=1 wrong_name=rejected untrusted=rejected stall=bounded cleartext=0");
    }
    weave_lab_stop()
}
