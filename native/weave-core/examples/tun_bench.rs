//! Disposable network fixture. The SOCKS peer only echoes the two documentation
//! addresses below. It never dials a target or forwards any other traffic.
#![cfg_attr(
    not(any(target_os = "android", target_os = "macos")),
    forbid(unsafe_code)
)]

#[cfg(target_os = "android")]
#[path = "tun_bench/android.rs"]
mod android;
#[cfg(target_os = "macos")]
#[path = "tun_bench/darwin.rs"]
mod darwin;

#[cfg(feature = "device-test")]
#[path = "tun_bench/timing.rs"]
mod timing;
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
            // Stop holding the association on a clean close or a process reset.
            match client.read(&mut [0]) {
                Err(e) if e.kind() != std::io::ErrorKind::ConnectionReset => return Err(e),
                _ => (),
            }
        }
        _ => client.write_all(&[5, 2, 0, 1, 0, 0, 0, 0, 0, 0])?,
    }
    Ok(())
}

fn fixture() {
    #[cfg(feature = "device-test")]
    thread::spawn(|| loop {
        thread::sleep(Duration::from_millis(500));
        timing::progress();
    });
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
                #[cfg(feature = "device-test")]
                timing::elapsed("fixture", &packet[end..n]);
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

fn check_udp(
    socket: &UdpSocket,
    data: &[u8],
    received: &mut [u8],
    stage: &str,
    sequence: usize,
) -> bool {
    assert_eq!(socket.send(data).unwrap(), data.len());
    match socket.recv(received) {
        Ok(n) => {
            #[cfg(feature = "device-test")]
            timing::elapsed("client", &received[..n]);
            assert!(data == &received[..n], "UDP data mismatch stage={stage} sequence={sequence} size={n} expected={:?} received={:?}", &data[..8], &received[..n.min(8)]);
            true
        }
        Err(e)
            if matches!(
                e.kind(),
                std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
            ) =>
        {
            eprintln!(
                "TUN_UDP_MISS stage={stage} sequence={sequence} port={}",
                socket.local_addr().unwrap().port()
            );
            #[cfg(feature = "device-test")]
            {
                // Observe once without sending again. This still fails the trial.
                socket.set_nonblocking(true).unwrap();
                match socket.recv(received) {
                    Ok(n) => {
                        assert_eq!(data, &received[..n]);
                        timing::elapsed("queued_at_timeout", &received[..n]);
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        eprintln!("TUN_UDP_EMPTY stage={stage} sequence={sequence}");
                        // This trial remains failed. A *different* datagram
                        // reveals whether earlier data was stuck in a queue.
                        socket.set_nonblocking(false).unwrap();
                        socket
                            .set_read_timeout(Some(Duration::from_millis(500)))
                            .unwrap();
                        let marker = b"after-timeout";
                        assert_eq!(socket.send(marker).unwrap(), marker.len());
                        let mut released = false;
                        for _ in 0..2 {
                            match socket.recv(received) {
                                Ok(n) if data == &received[..n] => {
                                    timing::elapsed("after_marker", data);
                                    released = true;
                                }
                                Ok(n) if &received[..n] == marker => {
                                    eprintln!("TUN_UDP_MARKER stage={stage} sequence={sequence} released={released} delivered=true");
                                    break;
                                }
                                Ok(_) => panic!("unexpected data after UDP timeout"),
                                Err(e) => {
                                    eprintln!("TUN_UDP_MARKER stage={stage} sequence={sequence} released={released} delivered=false error={e}");
                                    break;
                                }
                            }
                        }
                    }
                    Err(e) => panic!("{e}"),
                }
            }
            false
        }
        Err(e) => panic!("{e}"),
    }
}

fn hold_sample() {
    println!("TUN_SAMPLE");
    let mut line = String::new();
    std::io::stdin().read_line(&mut line).unwrap();
}

fn parallel(channels: &mut [TcpStream]) -> f64 {
    let start = Instant::now();
    let width = channels.len() / 8;
    thread::scope(|pool| {
        for (lane, group) in channels.chunks_mut(width).enumerate() {
            pool.spawn(move || {
                let mut payload = vec![lane as u8; 16384];
                let mut reply = vec![0; payload.len()];
                for pass in 0..8 {
                    payload[0] = pass;
                    for (n, peer) in group.iter_mut().enumerate() {
                        payload[1] = n as u8;
                        peer.write_all(&payload).unwrap();
                    }
                    for (n, peer) in group.iter_mut().enumerate() {
                        payload[1] = n as u8;
                        peer.read_exact(&mut reply).unwrap();
                        assert!(reply == payload, "wrong payload in lane {lane} peer {n}");
                    }
                }
            });
        }
    });
    (channels.len() as f64 / 8.0) / start.elapsed().as_secs_f64()
}

fn open_udp(addr: SocketAddr) -> UdpSocket {
    let local: IpAddr = if addr.is_ipv4() {
        Ipv4Addr::UNSPECIFIED.into()
    } else {
        std::net::Ipv6Addr::UNSPECIFIED.into()
    };
    let socket = UdpSocket::bind((local, 0)).unwrap();
    socket
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    socket.set_write_timeout(Some(LIMIT)).unwrap();
    socket.connect(addr).unwrap();
    socket
}

// Rotate one outstanding datagram across many live IPv4 and IPv6 paths.
// This separates readiness cost from the eight-lane throughput measurement.
fn udp_scale(count: usize) {
    let mut sockets = Vec::with_capacity(count);
    let mut reply = [0; 128];
    let mut setup = Vec::with_capacity(count);
    for i in 0..count {
        let now = Instant::now();
        let socket = open_udp(destination(if i % 2 == 0 { "4" } else { "6" }));
        let mut opening = [i as u8; 64];
        opening[..4].copy_from_slice(&(i as u32).to_be_bytes());
        if !check_udp(&socket, &opening, &mut reply, "scale-open", i) {
            println!("TUN_UDP_ABORT ip=dual stage=open lane={i}");
            return hold_sample();
        }
        setup.push(now.elapsed().as_micros());
        sockets.push(socket);
    }
    let trials = 1024;
    #[cfg(feature = "device-test")]
    let trials = match std::env::var("WEAVE_UDP_SCALE_TRIALS").as_deref() {
        Ok("16384") => 16384,
        Ok("1048576") => 1048576,
        _ => trials,
    };
    let mut samples = Vec::with_capacity(trials);
    let mut data = [0x6b; 64];
    for n in 0..trials {
        let lane = (n * 19) % sockets.len();
        data[..4].copy_from_slice(&(n as u32).to_be_bytes());
        data[16..20].copy_from_slice(&(lane as u32).to_be_bytes());
        #[cfg(feature = "device-test")]
        {
            data[4..8].copy_from_slice(b"LAB6");
            data[8..16].copy_from_slice(&timing::millis().to_be_bytes());
        }
        let now = Instant::now();
        if !check_udp(&sockets[lane], &data, &mut reply, "scale", n) {
            println!("TUN_UDP_ABORT ip=dual stage=scale lane={lane} sequence={n}");
            return hold_sample();
        }
        samples.push(now.elapsed().as_micros());
    }
    let (s50, s95) = percentiles(&mut setup);
    let (p50, p95) = percentiles(&mut samples);
    let p99 = samples[samples.len() * 99 / 100];
    let max = samples[trials - 1];
    let p999 = samples[trials * 999 / 1000];
    println!("TUN_UDP_SCALE ip=dual open={count} samples={trials} setup_p50_us={s50} setup_p95_us={s95} p50_us={p50} p95_us={p95} p99_us={p99} p999_us={p999} max_us={max} verified={}", count + samples.len());
    hold_sample();
}

fn measure(version: &str, mode: &str) {
    #[cfg(target_os = "android")]
    android::bind_client();
    if version == "dual" {
        return udp_scale(if mode == "full" { 512 } else { 128 });
    }
    let addr = destination(version);
    let mut setup = Vec::new();
    let mut channels = Vec::new();
    let count = match mode {
        "scale" => 128,
        "full" => 512,
        _ => 32,
    };
    for i in 0..count {
        let now = Instant::now();
        let mut stream = TcpStream::connect_timeout(&addr, LIMIT).unwrap();
        stream.set_read_timeout(Some(LIMIT)).unwrap();
        stream.set_write_timeout(Some(LIMIT)).unwrap();
        stream.set_nodelay(true).unwrap();
        // A completed kernel connect alone does not imply upstream readiness.
        let mut opening = [i as u8; 64];
        opening[..4].copy_from_slice(&(i as u32).to_be_bytes());
        check_tcp(&mut stream, &opening, &mut [0; 64]);
        setup.push(now.elapsed().as_micros());
        channels.push(stream);
    }
    let (s50, s95) = percentiles(&mut setup);
    let trials = if count == 512 { 2048usize } else { 512 };
    let mut samples = Vec::with_capacity(trials);
    for n in 0..trials {
        let mut msg = [0x6b; 64];
        msg[..4].copy_from_slice(&(n as u32).to_be_bytes());
        let now = Instant::now();
        check_tcp(&mut channels[n % count], &msg, &mut [0; 64]);
        samples.push(now.elapsed().as_micros());
    }
    let (p50, p95) = percentiles(&mut samples);
    if count > 32 {
        let rate = parallel(&mut channels);
        let p99 = samples[trials * 99 / 100];
        let mib = count / 8;
        println!("TUN_SCALE ip={version} open={count} samples={trials} setup_p50_us={s50} setup_p95_us={s95} p50_us={p50} p95_us={p95} p99_us={p99} bulk_mib_s={rate:.3} verified_mib={mib}");
        #[cfg(target_os = "macos")]
        darwin::counters(&channels, version);
        hold_sample();
        if count == 512 {
            // Prove the idle sample still represents live, usable sessions.
            for (i, peer) in channels.iter_mut().enumerate() {
                let msg = (i as u32).to_be_bytes();
                check_tcp(peer, &msg, &mut [0; 4]);
            }
            println!("TUN_RESUME ip={version} verified={count}");
        }
        return;
    }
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
    #[cfg(target_os = "macos")]
    darwin::counters(&channels[..8], version);
    let mut datagrams = Vec::new();
    for i in 0..8u8 {
        let socket = open_udp(addr);
        if !check_udp(&socket, &[i; 1200], &mut [0; 1300], "open", usize::from(i)) {
            println!("TUN_UDP_ABORT ip={version} stage=open lane={i}");
            return hold_sample();
        }
        datagrams.push(socket);
    }
    samples.clear();
    #[cfg(feature = "device-test")]
    let trials = match std::env::var("WEAVE_TUN_UDP_TRIALS").as_deref() {
        Ok("16384") => 16384,
        _ => trials,
    };
    for n in 0..trials {
        let mut data = [0x6b; 1200];
        #[cfg(feature = "device-test")]
        {
            data[4..8].copy_from_slice(b"LAB6");
            data[8..16].copy_from_slice(&timing::millis().to_be_bytes());
        }
        data[..4].copy_from_slice(&(n as u32).to_be_bytes());
        let now = Instant::now();
        if check_udp(&datagrams[n % 8], &data, &mut [0; 1300], "sequential", n) {
            samples.push(now.elapsed().as_micros());
        } else {
            // A late datagram must never be mistaken for the next reply.
            println!("TUN_UDP_ABORT ip={version} stage=sequential sequence={n}");
            return hold_sample();
        }
    }

    let (p50, p95) = percentiles(&mut samples);
    let lost = std::sync::atomic::AtomicUsize::new(0);
    let start = Instant::now();
    thread::scope(|pool| {
        let lost = &lost;
        for (lane, socket) in datagrams.iter().enumerate() {
            pool.spawn(move || {
                let mut data = [lane as u8; 1200];
                for sequence in 0..256u16 {
                    data[..2].copy_from_slice(&sequence.to_be_bytes());
                    if !check_udp(
                        socket,
                        &data,
                        &mut [0; 1300],
                        "parallel",
                        lane * 256 + usize::from(sequence),
                    ) {
                        lost.fetch_add(
                            256 - usize::from(sequence),
                            std::sync::atomic::Ordering::Relaxed,
                        );
                        break;
                    }
                }
            });
        }
    });
    let lost_parallel = lost.into_inner();
    let rate = (2048 - lost_parallel) as f64 / start.elapsed().as_secs_f64();
    let missed = lost_parallel;
    let verified = 8 + trials + 2048 - missed;
    println!("TUN_UDP ip={version} open=8 samples={} p50_us={p50} p95_us={p95} echo_per_sec={rate:.1} verified={verified} lost_setup=0 lost_seq=0 lost_parallel={lost_parallel}",samples.len());
    if missed > 0 {
        eprintln!("TUN_UDP_LOSS ip={version} missing={missed}");
    }
    // Allow the parent to sample both transports while sockets remain live.
    hold_sample();
    drop((channels, datagrams));
}

fn main() {
    match std::env::args().skip(1).collect::<Vec<_>>().as_slice() {
        #[cfg(target_os = "android")]
        [mode, lib, files, network, mtu] if mode == "suite" => {
            android::run(lib, files, network, mtu)
        }
        [mode] if mode == "echo" => fixture(),
        [mode, version] if matches!(mode.as_str(), "measure" | "scale" | "full") => {
            measure(version, mode)
        }
        _ => {
            panic!("tun_bench echo | measure 4|6|dual | scale 4|6 | full 4|6|dual, only with the isolated fixture")
        }
    }
}
