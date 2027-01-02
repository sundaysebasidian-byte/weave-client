//! Disposable network fixture. The SOCKS peer only echoes the two documentation
//! addresses below. It never dials a target or forwards any other traffic.
#![cfg_attr(not(target_os = "android"), forbid(unsafe_code))]

#[cfg(target_os = "android")]
#[path = "tun_bench/android.rs"]
mod android;

use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};

const LOCAL: Ipv4Addr = Ipv4Addr::LOCALHOST;
const LIMIT: Duration = Duration::from_secs(12);
const V4: &str = "192.0.2.7:43434";
const V6: &str = "[2001:db8:4::7]:43434";

fn destination(version: &str) -> SocketAddr {
    match version {
        "4" => V4,
        "6" => V6,
        _ => panic!("fixture IP version"),
    }
    .parse()
    .unwrap()
}

fn valid(endpoint: &[u8]) -> bool {
    let (kind, tail) = endpoint.split_first().unwrap();
    let (address, port) = tail.split_at(tail.len() - 2);
    if port != 43434u16.to_be_bytes() {
        return false;
    }
    match kind {
        1 => address == [192, 0, 2, 7],
        4 => {
            address
                == "2001:db8:4::7"
                    .parse::<std::net::Ipv6Addr>()
                    .unwrap()
                    .octets()
        }
        _ => false,
    }
}

fn control(mut client: TcpStream, udp_port: u16) -> std::io::Result<()> {
    client.set_nodelay(true)?;
    client.set_read_timeout(Some(Duration::from_secs(60)))?;
    client.set_write_timeout(Some(LIMIT))?;
    let mut begin = [0; 2];
    client.read_exact(&mut begin)?;
    if begin[0] != 5 || begin[1] == 0 {
        return Ok(());
    }
    let mut methods = [0u8; 255];
    let methods = &mut methods[..begin[1] as usize];
    client.read_exact(methods)?;
    if !methods.contains(&0) {
        return Ok(());
    }
    client.write_all(&[5, 0])?;
    let mut request = [0u8; 22];
    client.read_exact(&mut request[..4])?;
    let n = match request[3] {
        1 => 10,
        4 => 22,
        _ => return Ok(()),
    };
    client.read_exact(&mut request[4..n])?;
    let [hi, lo] = udp_port.to_be_bytes();
    match request[1] {
        1 if valid(&request[3..n]) => {
            client.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 0, 1])?;
            let mut buffer = [0; 32768];
            loop {
                let n = client.read(&mut buffer)?;
                if n == 0 {
                    break;
                }
                client.write_all(&buffer[..n])?;
            }
        }
        3 => {
            client.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, hi, lo])?;
            client.set_read_timeout(None)?;
            let _ = client.read(&mut [0])?;
        }
        _ => client.write_all(&[5, 2, 0, 1, 0, 0, 0, 0, 0, 0])?,
    }
    Ok(())
}

fn fixture() {
    let udp = UdpSocket::bind((LOCAL, 0)).unwrap();
    let port = udp.local_addr().unwrap().port();
    thread::spawn(move || {
        let mut packet = [0; 8192];
        loop {
            let (n, from) = udp.recv_from(&mut packet).unwrap();
            if n < 10 || packet[..3] != [0, 0, 0] {
                continue;
            }
            let end = match packet[3] {
                1 => 10,
                4 => 22,
                _ => continue,
            };
            if n >= end && valid(&packet[3..end]) {
                udp.send_to(&packet[..n], from).unwrap();
            }
        }
    });
    let tcp = TcpListener::bind((LOCAL, 0)).unwrap();
    println!("FIXTURE {}", tcp.local_addr().unwrap().port());
    for client in tcp.incoming() {
        let client = client.unwrap();
        thread::spawn(move || {
            if let Err(error) = control(client, port) {
                eprintln!("fixture connection ended: {error}");
            }
        });
    }
}

fn percentiles(data: &mut [u128]) -> (u128, u128) {
    data.sort_unstable();
    (data[data.len() / 2 - 1], data[data.len() * 95 / 100])
}

fn check_tcp(stream: &mut TcpStream, data: &[u8], received: &mut [u8]) {
    stream.write_all(data).unwrap();
    stream.read_exact(received).unwrap();
    assert_eq!(data.len(), received.len());
    assert!(data == received, "TCP data mismatch");
}

fn check_udp(socket: &UdpSocket, data: &[u8], received: &mut [u8]) {
    assert_eq!(socket.send(data).unwrap(), data.len());
    let n = socket.recv(received).unwrap();
    assert!(data == &received[..n], "UDP data mismatch");
}

fn measure(version: &str) {
    #[cfg(target_os = "android")]
    android::bind_client();
    let addr = destination(version);
    let mut setup = Vec::new();
    let mut channels = Vec::new();
    for i in 0..32u8 {
        let now = Instant::now();
        let mut stream = TcpStream::connect_timeout(&addr, LIMIT).unwrap();
        stream.set_read_timeout(Some(LIMIT)).unwrap();
        stream.set_write_timeout(Some(LIMIT)).unwrap();
        stream.set_nodelay(true).unwrap();
        // A completed kernel connect alone does not imply upstream readiness.
        check_tcp(&mut stream, &[i; 64], &mut [0; 64]);
        setup.push(now.elapsed().as_micros());
        channels.push(stream);
    }
    let (s50, s95) = percentiles(&mut setup);
    let trials = 512usize;
    let mut samples = Vec::with_capacity(trials);
    for n in 0..trials {
        let mut msg = [0x6b; 64];
        msg[..4].copy_from_slice(&(n as u32).to_be_bytes());
        let now = Instant::now();
        check_tcp(&mut channels[n % 32], &msg, &mut [0; 64]);
        samples.push(now.elapsed().as_micros());
    }
    let (p50, p95) = percentiles(&mut samples);
    let start = Instant::now();
    thread::scope(|pool| {
        for (lane, stream) in channels[..8].iter_mut().enumerate() {
            pool.spawn(move || {
                let mut data = vec![lane as u8; 32768];
                let mut received = vec![0; data.len()];
                for index in 0..32u8 {
                    data[0] = index;
                    check_tcp(stream, &data, &mut received);
                }
            });
        }
    });
    let rate = 8.0 / start.elapsed().as_secs_f64();
    println!("TUN_TCP ip={version} open=32 samples={trials} setup_p50_us={s50} setup_p95_us={s95} p50_us={p50} p95_us={p95} bulk_mib_s={rate:.3} verified_mib=8");
    let mut datagrams = Vec::new();
    for i in 0..8u8 {
        let local: IpAddr = if addr.is_ipv4() {
            Ipv4Addr::UNSPECIFIED.into()
        } else {
            std::net::Ipv6Addr::UNSPECIFIED.into()
        };
        let socket = UdpSocket::bind((local, 0)).unwrap();
        socket.set_read_timeout(Some(LIMIT)).unwrap();
        socket.set_write_timeout(Some(LIMIT)).unwrap();
        socket.connect(addr).unwrap();
        check_udp(&socket, &[i; 1200], &mut [0; 1300]);
        datagrams.push(socket);
    }
    samples.clear();
    for n in 0..trials {
        let mut data = [0x6b; 1200];
        data[..4].copy_from_slice(&(n as u32).to_be_bytes());
        let now = Instant::now();
        check_udp(&datagrams[n % 8], &data, &mut [0; 1300]);
        samples.push(now.elapsed().as_micros());
    }
    let (p50, p95) = percentiles(&mut samples);
    let start = Instant::now();
    thread::scope(|pool| {
        for (lane, socket) in datagrams.iter().enumerate() {
            pool.spawn(move || {
                let mut data = [lane as u8; 1200];
                for sequence in 0..256u16 {
                    data[..2].copy_from_slice(&sequence.to_be_bytes());
                    check_udp(socket, &data, &mut [0; 1300]);
                }
            });
        }
    });
    let rate = 2048.0 / start.elapsed().as_secs_f64();
    println!("TUN_UDP ip={version} open=8 samples={trials} p50_us={p50} p95_us={p95} echo_per_sec={rate:.1} verified=2568");
    // Allow the parent to sample both transports while sockets remain live.
    println!("TUN_SAMPLE");
    let mut line = String::new();
    std::io::stdin().read_line(&mut line).unwrap();
    drop((channels, datagrams));
}

fn main() {
    match std::env::args().skip(1).collect::<Vec<_>>().as_slice() {
        #[cfg(target_os = "android")]
        [mode, lib, files, network] if mode == "suite" => android::run(lib, files, network),
        [mode] if mode == "echo" => fixture(),
        [mode, version] if mode == "measure" => measure(version),
        _ => panic!("tun_bench echo | measure 4|6, only with the isolated fixture"),
    }
}
