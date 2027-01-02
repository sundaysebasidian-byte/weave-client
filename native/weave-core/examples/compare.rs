//! Four-way local measurements. All measurements sample only the proxy process.
#![forbid(unsafe_code)]
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::thread::{self, sleep};
use std::time::{Duration, Instant};
use std::{env, fs};

const LIMIT: Duration = Duration::from_secs(15);
const SETTLE: Duration = Duration::from_millis(750);

#[cfg(any(target_os = "linux", target_os = "android"))]
fn rss(pid: u32) -> u64 {
    let stats = fs::read_to_string(format!("/proc/{pid}/status")).unwrap();
    stats
        .lines()
        .find(|s| s.starts_with("VmRSS:"))
        .unwrap()
        .split_whitespace()
        .nth(1)
        .unwrap()
        .parse()
        .unwrap()
}
#[cfg(target_os = "macos")]
fn rss(pid: u32) -> u64 {
    let v = Command::new("ps")
        .args(["-o", "rss=", "-p", &pid.to_string()])
        .output()
        .unwrap();
    assert!(v.status.success());
    String::from_utf8(v.stdout).unwrap().trim().parse().unwrap()
}
#[cfg(windows)]
fn rss(pid: u32) -> u64 {
    let v = Command::new("powershell.exe")
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            &format!("(Get-Process -Id {pid}).WorkingSet64"),
        ])
        .output()
        .unwrap();
    assert!(v.status.success());
    String::from_utf8(v.stdout)
        .unwrap()
        .trim()
        .parse::<u64>()
        .unwrap()
        / 1024
}

// Extra measurements only in the explicit owned Windows two-engine profile.
static PROFILE_ACTIVE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

fn profile_enabled() -> bool {
    PROFILE_ACTIVE.load(std::sync::atomic::Ordering::Relaxed)
}

fn sample(pid: u32, round: usize, label: &str, phase: &str) -> u64 {
    #[cfg(windows)]
    if profile_enabled() {
        static ORIGIN: std::sync::OnceLock<Instant> = std::sync::OnceLock::new();
        let origin = ORIGIN.get_or_init(Instant::now);
        let start = Instant::now();
        // The PID is from the just-started benchmark-owned Child only.
        let script = format!(
            "$ErrorActionPreference='Stop'; $p=Get-Process -Id {pid}; $p.Refresh();              [Console]::WriteLine(('{{0}} {{1}} {{2}} {{3}} {{4}}' -f              $p.WorkingSet64,$p.PeakWorkingSet64,$p.PrivateMemorySize64,              $p.UserProcessorTime.Ticks,$p.PrivilegedProcessorTime.Ticks))"
        );
        let output = Command::new("powershell.exe")
            .args(["-NoProfile", "-NonInteractive", "-Command", &script])
            .output()
            .unwrap();
        assert!(output.status.success());
        let text = String::from_utf8(output.stdout).unwrap();
        let values: Vec<u64> = text
            .split_whitespace()
            .map(|v| v.parse().unwrap())
            .collect();
        let [working, peak, private, user, kernel] = values.as_slice() else {
            panic!("unexpected process measurement shape");
        };
        assert!(*peak >= *working);
        let end = Instant::now();
        println!(
            "PROFILE round={round} engine={label} phase={phase} working_kib={}              peak_working_kib={} private_kib={} user_100ns={user} kernel_100ns={kernel}              monotonic_us={} sample_window_us={}",
            working / 1024,
            peak / 1024,
            private / 1024,
            end.duration_since(*origin).as_micros(),
            end.duration_since(start).as_micros()
        );
        return working / 1024;
    }
    let _ = (round, label, phase);
    rss(pid)
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn threads(pid: u32) -> usize {
    fs::read_dir(format!("/proc/{pid}/task")).unwrap().count()
}

#[cfg(target_os = "macos")]
fn threads(pid: u32) -> usize {
    let output = Command::new("ps")
        .args(["-M", "-p", &pid.to_string()])
        .output()
        .unwrap();
    assert!(output.status.success());
    String::from_utf8(output.stdout).unwrap().lines().count() - 1
}

#[cfg(windows)]
fn threads(pid: u32) -> usize {
    let output = Command::new("powershell.exe")
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            &format!("(Get-Process -Id {pid}).Threads.Count"),
        ])
        .output()
        .unwrap();
    assert!(output.status.success());
    String::from_utf8(output.stdout)
        .unwrap()
        .trim()
        .parse()
        .unwrap()
}

struct Proxy(Child);
impl Drop for Proxy {
    fn drop(&mut self) {
        let _ = self.0.kill();
        self.0.wait().unwrap();
    }
}

fn echo() -> SocketAddr {
    echo_at(Ipv4Addr::LOCALHOST.into())
}

// Separate the two legs. On one IP a valid client can get the source port
// of another outbound flow and be rejected as a loop by the reference.
fn comparison_echo() -> SocketAddr {
    println!("TCP_FIXTURE listener=127.0.0.1 echo=::1");
    echo_at(Ipv6Addr::LOCALHOST.into())
}

fn echo_at(ip: IpAddr) -> SocketAddr {
    let listener = TcpListener::bind((ip, 0)).unwrap();
    let addr = listener.local_addr().unwrap();
    thread::spawn(move || {
        for stream in listener.incoming() {
            let mut peer = stream.unwrap();
            peer.set_nodelay(true).unwrap();
            thread::spawn(move || {
                let mut buf = [0u8; 32768];
                while let Ok(n) = peer.read(&mut buf) {
                    if n == 0 || peer.write_all(&buf[..n]).is_err() {
                        break;
                    }
                }
            });
        }
    });
    addr
}

fn tunnel(proxy: SocketAddr, dest: impl std::fmt::Display) -> TcpStream {
    let mut socket = TcpStream::connect_timeout(&proxy, LIMIT).unwrap();
    socket.set_nodelay(true).unwrap();
    socket.set_read_timeout(Some(LIMIT)).unwrap();
    socket.set_write_timeout(Some(LIMIT)).unwrap();
    write!(socket, "CONNECT {dest} HTTP/1.1\r\nHost: {dest}\r\n\r\n").unwrap();
    let mut headers = BufReader::new(&socket);
    let mut line = String::new();
    headers.read_line(&mut line).unwrap();
    assert!(line.contains(" 200 "), "unexpected status: {line}");
    loop {
        line.clear();
        assert_ne!(headers.read_line(&mut line).unwrap(), 0);
        if line == "\r\n" {
            break;
        }
    }
    socket.write_all(b"weave").unwrap();
    let mut reply = [0; 5];
    socket.read_exact(&mut reply).unwrap();
    assert_eq!(&reply, b"weave");
    socket
}

fn proxy_address(tcp: TcpListener, mixed: bool) -> io::Result<SocketAddr> {
    let addr = tcp.local_addr()?;
    if !mixed {
        // Weave allocates a separate UDP port for each association.
        return Ok(addr);
    }
    let mut last = match UdpSocket::bind(addr) {
        Ok(_) => return Ok(addr),
        Err(error) => error,
    };
    // Consecutive OS-assigned TCP ports can all overlap one Windows UDP reservation.
    // Space the remaining candidates across the dynamic port range.
    for step in 1..16 {
        let port = 49152 + addr.port().wrapping_add(step * 1021) % 16384;
        let candidate = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
        match TcpListener::bind(candidate)
            .and_then(|listener| UdpSocket::bind(listener.local_addr()?))
        {
            Ok(_) => return Ok(candidate),
            Err(error) => last = error,
        }
    }
    Err(last)
}

fn start_proxy(
    program: &str,
    dir: &Path,
    label: &str,
    lines: &str,
    extra: &str,
) -> (Proxy, SocketAddr) {
    let tcp = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let addr = proxy_address(tcp, label == "mihomo").expect("no suitable loopback test port");
    let mut cmd = Command::new(program);
    if label != "mihomo" {
        let path = dir.join("fixture.rules");
        fs::write(&path, lines).unwrap();
        cmd.arg(path).arg(addr.port().to_string());
        if label == "scale" {
            cmd.args(["4", "512"]);
        }
        if let Some(n) = label.strip_prefix("workers-") {
            cmd.arg(n);
        }
        if label == "eight" {
            cmd.arg("8");
        }
    } else {
        let path = dir.join("fixture.yaml");
        let mut yaml=format!("mixed-port: {}\nallow-lan: false\nbind-address: 127.0.0.1\nmode: rule\nipv6: true\nlog-level: warning\nfind-process-mode: off\ndns:\n  enable: false\n{extra}rules:\n",addr.port());
        for rule in lines.lines() {
            yaml.push_str(&format!("  - {rule}\n"));
        }
        fs::write(&path, yaml).unwrap();
        cmd.arg("-d")
            .arg(dir)
            .arg("-f")
            .arg(path)
            .env("GOGC", "50")
            .env("SKIP_SYSTEM_IPV6_CHECK", "true");
    }
    let mut child = Proxy(cmd.stdin(Stdio::piped()).spawn().unwrap());
    let start = Instant::now();
    while TcpStream::connect_timeout(&addr, Duration::from_millis(50)).is_err() {
        assert_eq!(child.0.try_wait().unwrap(), None, "{label} failed to start");
        assert!(start.elapsed() < LIMIT, "{label} not listening");
        sleep(Duration::from_millis(20));
    }
    // Mihomo opens the mixed listener before the routing table enters
    // Running. Give every process the same untimed startup interval.
    sleep(SETTLE);
    (child, addr)
}

fn udp_echo() -> SocketAddr {
    let listener = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let addr = listener.local_addr().unwrap();
    thread::spawn(move || {
        let mut bytes = [0u8; 2048];
        loop {
            let (n, peer) = listener.recv_from(&mut bytes).unwrap();
            listener.send_to(&bytes[..n], peer).unwrap();
        }
    });
    addr
}

fn greet(proxy: SocketAddr) -> TcpStream {
    let mut control = TcpStream::connect_timeout(&proxy, LIMIT).unwrap();
    control.set_nodelay(true).unwrap();
    control.set_read_timeout(Some(LIMIT)).unwrap();
    control.write_all(&[5, 1, 0]).unwrap();
    let mut method = [0; 2];
    control.read_exact(&mut method).unwrap();
    assert_eq!(method, [5, 0]);
    control
}

fn partial_load(program: &str, dir: &Path, label: &str, round: usize, dest: SocketAddr) {
    let (child, proxy) = start_proxy(program, dir, label, &rules(), "");
    let pid = child.0.id();
    let before = rss(pid);
    let mut waiting = Vec::new();
    let mut samples = Vec::new();
    for _ in 0..120 {
        let start = Instant::now();
        waiting.push(greet(proxy));
        samples.push(start.elapsed().as_micros());
    }
    let loaded = rss(pid);
    let count = threads(pid);
    samples.sort_unstable();
    let mut setup = Vec::new();
    for _ in 0..64 {
        let start = Instant::now();
        let connection = tunnel(proxy, dest);
        setup.push(start.elapsed().as_micros());
        drop(connection);
    }
    setup.sort_unstable();

    // Complete the oldest handshake to prove the sample was taken before expiry.
    let first = &mut waiting[0];
    let mut frame = vec![5, 1, 0, 4];
    frame.extend(Ipv6Addr::LOCALHOST.octets());
    frame.extend(dest.port().to_be_bytes());
    first.write_all(&frame).unwrap();
    let mut reply = [0; 22];
    first.read_exact(&mut reply[..4]).unwrap();
    assert_eq!(&reply[..3], &[5, 0, 0]);
    let end = match reply[3] {
        1 => 10,
        4 => 22,
        _ => panic!("unexpected bound address"),
    };
    first.read_exact(&mut reply[4..end]).unwrap();
    first.write_all(b"live").unwrap();
    first.read_exact(&mut reply[..4]).unwrap();
    assert_eq!(&reply[..4], b"live");
    println!("CAPACITY_PARTIAL round={round} engine={label} pending=120 idle_kib={before} rss_kib={loaded} threads={count} greet_p50_us={} greet_p95_us={} setup_p50_us={} setup_p95_us={} verified=65", samples[59], samples[113], setup[31], setup[60]);
}

struct Datagram {
    _control: TcpStream,
    socket: UdpSocket,
    frame: [u8; 1210],
}

impl Datagram {
    fn open(proxy: SocketAddr, dest: SocketAddr, slot: u16) -> Self {
        let mut control = greet(proxy);
        control.write_all(&[5, 3, 0, 1, 0, 0, 0, 0, 0, 0]).unwrap();
        let mut reply = [0; 10];
        control.read_exact(&mut reply).unwrap();
        assert_eq!(&reply[..4], &[5, 0, 0, 1]);
        assert!(reply[4..8] == [0, 0, 0, 0] || reply[4..8] == [127, 0, 0, 1]);
        // macOS can give a client the same port as a wildcard UDP outbound.
        // Keep test clients in a separate range to avoid ambiguous local flows.
        let port = if cfg!(target_os = "macos") {
            28400 + slot
        } else {
            0
        };
        let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, port)).unwrap();
        socket.set_read_timeout(Some(LIMIT)).unwrap();
        socket
            .connect((
                Ipv4Addr::LOCALHOST,
                u16::from_be_bytes([reply[8], reply[9]]),
            ))
            .unwrap();
        let mut frame = [0xa5; 1210];
        frame[..8].copy_from_slice(&[0, 0, 0, 1, 127, 0, 0, 1]);
        frame[8..10].copy_from_slice(&dest.port().to_be_bytes());
        frame[10..12].copy_from_slice(&socket.local_addr().unwrap().port().to_be_bytes());
        Self {
            _control: control,
            socket,
            frame,
        }
    }

    fn round_trip(&mut self, seq: u32) {
        self.frame[12..16].copy_from_slice(&seq.to_be_bytes());
        self.socket.send(&self.frame).unwrap();
        let mut buf = [0u8; 1211];
        let n = self.socket.recv(&mut buf).unwrap();
        assert!(buf[..n] == self.frame, "invalid UDP response at {seq}");
    }
}

fn udp_measure(proxy: SocketAddr, dest: SocketAddr, pid: u32, round: usize, label: &str) {
    let mut peers: Vec<_> = (0..16).map(|i| Datagram::open(proxy, dest, i)).collect();
    for peer in &mut peers {
        peer.round_trip(0);
    }
    let memory = sample(pid, round, label, "udp16_open");
    let mut samples = Vec::with_capacity(1024);
    for i in 1..=1024 {
        let now = Instant::now();
        peers[0].round_trip(i);
        samples.push(now.elapsed().as_micros());
    }
    samples.sort_unstable();
    let now = Instant::now();
    thread::scope(|scope| {
        for peer in &mut peers {
            scope.spawn(move || {
                for i in 1025..=1280 {
                    peer.round_trip(i);
                }
            });
        }
    });
    let rate = 4096.0 / now.elapsed().as_secs_f64();
    if profile_enabled() {
        sample(pid, round, label, "udp16_after_load");
    }
    println!("DATAGRAM round={round} engine={label} open16_kib={memory} p50_us={} p95_us={} echo_per_sec={rate:.0} verified=5136",samples[511],samples[972]);
}

fn interop(rust: &str, reference: &str, dir: &Path, dest: SocketAddr, udp: SocketAddr) {
    let direct = "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT\n";
    for kind in ["SOCKS5", "HTTP"] {
        {
            let (_inner, server) = start_proxy(reference, dir, "mihomo", direct, "");
            let policy = format!("{kind},reference,{server}\nMATCH,reference\n");
            let (_outer, front) = start_proxy(rust, dir, "weave", &policy, "");
            drop(tunnel(front, dest));
            println!("INTEROP weave -> mihomo {kind} OK");
            if kind == "SOCKS5" {
                Datagram::open(front, udp, 0).round_trip(1);
                println!("INTEROP weave -> mihomo UDP OK");
            }
        }
        {
            let (_inner, server) = start_proxy(rust, dir, "weave", direct, "");
            let enable_udp = if kind == "SOCKS5" {
                "    udp: true\n"
            } else {
                ""
            };
            let nodes = format!(
                "proxies:\n  - name: rust\n    type: {}\n    server: 127.0.0.1\n    port: {}\n{enable_udp}",
                kind.to_ascii_lowercase(),
                server.port()
            );
            let (_outer, front) = start_proxy(reference, dir, "mihomo", "MATCH,rust\n", &nodes);
            drop(tunnel(front, dest));
            println!("INTEROP mihomo -> weave {kind} OK");
            if kind == "SOCKS5" {
                Datagram::open(front, udp, 0).round_trip(2);
                println!("INTEROP mihomo -> weave UDP OK");
            }
        }
    }
}

fn capacity(proxy: SocketAddr, dest: SocketAddr, pid: u32, round: usize, label: &str) {
    let mut peers: Vec<_> = (0..128).map(|_| tunnel(proxy, dest)).collect();
    sleep(SETTLE);
    let open = sample(pid, round, label, "tcp128_open");
    let count = threads(pid);
    let mut request = [0xa5; 1024];
    let mut reply = [0u8; 1024];
    let mut samples = Vec::with_capacity(1024);
    for i in 0..1024usize {
        let socket = &mut peers[i % 128];
        request[..8].copy_from_slice(&(i as u64).to_be_bytes());
        let start = Instant::now();
        socket.write_all(&request).unwrap();
        socket.read_exact(&mut reply).unwrap();
        samples.push(start.elapsed().as_micros());
        assert_eq!(reply, request);
    }
    samples.sort_unstable();
    // Each round has one outstanding block per tunnel, including the idle ones.
    let start = Instant::now();
    let mut block = vec![0u8; 64 * 1024];
    let mut echoed = vec![0u8; block.len()];
    for pass in 0..64u8 {
        block[0] = pass;
        for (i, socket) in peers.iter_mut().enumerate() {
            block[1] = i as u8;
            socket.write_all(&block).unwrap();
        }
        for (i, socket) in peers.iter_mut().enumerate() {
            block[1] = i as u8;
            socket.read_exact(&mut echoed).unwrap();
            assert!(echoed == block, "invalid response at tunnel {i}");
        }
    }
    let rate = 512.0 / start.elapsed().as_secs_f64();
    let used = sample(pid, round, label, "tcp128_after_load");
    println!("CAPACITY round={round} engine={label} open128_kib={open} used128_kib={used} threads128={count} tcp_p50_us={} tcp_p95_us={} batch_mib_s={rate:.2}", samples[511],samples[972]);
}

fn rules() -> String {
    let mut lines = String::new();
    for i in 0..10_000 {
        lines.push_str(&format!("DOMAIN-SUFFIX,n{i}.test,REJECT\n"));
    }
    lines.push_str(
        "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nIP-CIDR6,::1/128,DIRECT,no-resolve\nMATCH,REJECT\n",
    );
    lines
}

fn sweep(args: &[String]) {
    let dir = Path::new(&args[4]);
    fs::create_dir(dir).unwrap();
    let dest = comparison_echo();
    let configs = [
        "workers-1",
        "workers-2",
        "workers-3",
        "workers-4",
        "workers-8",
        "mihomo",
    ];
    // Six rounds balance both placement and immediate predecessors.
    for round in 1..=configs.len() {
        for i in [0, 1, 5, 2, 4, 3] {
            let label = configs[(round + i - 1) % configs.len()];
            let program = if label == "mihomo" {
                &args[3]
            } else {
                &args[2]
            };
            let (child, addr) = start_proxy(program, dir, label, &rules(), "");
            sleep(SETTLE);
            capacity(addr, dest, child.0.id(), round, label);
        }
    }
}

fn scale(args: &[String]) {
    let dir = Path::new(&args[4]);
    fs::create_dir(dir).unwrap();
    let dest = comparison_echo();
    let engines = [("scale", &args[2]), ("mihomo", &args[3])];
    for round in 1..=4 {
        for i in 0..2 {
            let (label, program) = engines[(i + usize::from(round == 2 || round == 3)) % 2];
            let (child, addr) = start_proxy(program, dir, label, &rules(), "");
            let mut peers: Vec<_> = (0..512).map(|_| tunnel(addr, dest)).collect();
            sleep(SETTLE);
            let start = Instant::now();
            thread::scope(|scope| {
                for (lane, group) in peers.chunks_mut(64).enumerate() {
                    scope.spawn(move || {
                        let mut data = [lane as u8; 32768];
                        let mut output = [0; 32768];
                        for batch in 0..64 {
                            data[0] = batch;
                            for (i, s) in group.iter_mut().enumerate() {
                                data[1] = i as u8;
                                s.write_all(&data).unwrap();
                            }
                            for (i, s) in group.iter_mut().enumerate() {
                                data[1] = i as u8;
                                s.read_exact(&mut output).unwrap();
                                assert!(
                                    data == output,
                                    "corrupt data in batch {batch} lane {lane} tunnel {i}"
                                );
                            }
                        }
                    });
                }
            });
            let rate = 1024.0 / start.elapsed().as_secs_f64();
            let memory = rss(child.0.id());
            let count = threads(child.0.id());
            println!("SCALE round={round} engine={label} used512_kib={memory} threads512={count} parallel_mib_s={rate:.2}");
            drop(peers);
            sleep(SETTLE);
        }
    }
}

fn measure(
    program: &str,
    dir: &Path,
    label: &str,
    round: usize,
    dest: SocketAddr,
    udp: SocketAddr,
) {
    let lines = rules();
    let (mut child, addr) = start_proxy(program, dir, label, &lines, "");
    let pid = child.0.id();
    if profile_enabled() {
        sample(pid, round, label, "idle_start");
        sleep(Duration::from_secs(1));
    }
    let idle = sample(pid, round, label, "idle_end");
    for _ in 0..8 {
        drop(tunnel(addr, dest));
    }
    let mut samples = Vec::new();
    for _ in 0..80 {
        let t = Instant::now();
        let s = tunnel(addr, dest);
        samples.push(t.elapsed().as_micros());
        drop(s);
    }
    samples.sort_unstable();
    let mut sockets: Vec<_> = (0..32).map(|_| tunnel(addr, dest)).collect();
    sleep(SETTLE);
    let loaded = sample(pid, round, label, "tcp32_open");
    const STREAMS: usize = 8;
    const BLOCK: usize = 64 * 1024;
    const BLOCKS: usize = 1024;
    let start = Instant::now();
    thread::scope(|scope| {
        for (i, mut s) in sockets.drain(..STREAMS).enumerate() {
            scope.spawn(move || {
                let mut buf: Vec<_> = (0..BLOCK).map(|j| (j + i) as u8).collect();
                let mut reply = vec![0; buf.len()];
                for seq in 0..BLOCKS {
                    buf[..8].copy_from_slice(&(seq as u64).to_be_bytes());
                    s.write_all(&buf).unwrap();
                    s.read_exact(&mut reply).unwrap();
                    assert!(reply == buf, "data mismatch");
                }
            });
        }
    });
    let rate = (STREAMS * BLOCK * BLOCKS) as f64 / 1048576.0 / start.elapsed().as_secs_f64();
    if profile_enabled() {
        sample(pid, round, label, "tcp32_after_load");
    }
    drop(sockets);
    sleep(SETTLE);
    let after = sample(pid, round, label, "tcp32_closed");
    println!("RESULT round={round} engine={label} idle_kib={idle} open32_kib={loaded} after_kib={after} setup_p50_us={} setup_p95_us={} echo_mib_s={rate:.2}",samples[39],samples[75]);
    capacity(addr, dest, pid, round, label);
    sleep(SETTLE);
    udp_measure(addr, udp, pid, round, label);
    if profile_enabled() {
        sleep(SETTLE);
        sample(pid, round, label, "all_closed");
        if matches!(label, "trim" | "control") {
            let action: &[u8] = if label == "trim" {
                b"trim\n"
            } else {
                b"noop\n"
            };
            child.0.stdin.as_mut().unwrap().write_all(action).unwrap();
            sleep(SETTLE);
            sample(pid, round, label, "after_action");
            child
                .0
                .stdin
                .as_mut()
                .unwrap()
                .write_all(b"stop\n")
                .unwrap();
            let start = Instant::now();
            loop {
                if let Some(status) = child.0.try_wait().unwrap() {
                    assert!(status.success(), "owned trim profile child failed to stop");
                    break;
                }
                assert!(
                    start.elapsed() < LIMIT,
                    "owned trim profile child did not stop"
                );
                sleep(Duration::from_millis(20));
            }
        }
    }
}

#[path = "compare/select.rs"]
mod select;
#[path = "compare/soak.rs"]
mod soak;

fn main() {
    let args: Vec<_> = env::args().collect();
    if let [_, flag, fixture, directory] = args.as_slice() {
        if flag == "--trim-profile" {
            assert!(
                cfg!(windows) && env::var_os("WEAVE_CORE_PROFILE_COMPARE").is_some(),
                "trim profile is an explicit Windows QA mode"
            );
            PROFILE_ACTIVE.store(true, std::sync::atomic::Ordering::Relaxed);
            let dir = Path::new(directory);
            assert!(dir.is_absolute());
            fs::create_dir(dir).unwrap();
            let dest = comparison_echo();
            let udp = udp_echo();
            for round in 1..=4 {
                let actions = ["trim", "control"];
                for offset in 0..2 {
                    let label = actions[(round - 1 + offset) % 2];
                    measure(fixture, dir, label, round, dest, udp);
                }
            }
            return;
        }
    }
    if let [_, flag, weave, reference, directory] = args.as_slice() {
        if flag == "--profile" {
            assert!(
                cfg!(windows) && env::var_os("WEAVE_CORE_PROFILE_COMPARE").is_some(),
                "profile is an explicit Windows QA mode"
            );
            PROFILE_ACTIVE.store(true, std::sync::atomic::Ordering::Relaxed);
            let dir = Path::new(directory);
            assert!(dir.is_absolute());
            fs::create_dir(dir).unwrap();
            let dest = echo();
            let udp = udp_echo();
            interop(weave, reference, dir, dest, udp);
            let dest = comparison_echo();
            for round in 1..=4 {
                let engines = [("weave", weave), ("mihomo", reference)];
                for offset in 0..2 {
                    let (label, binary) = engines[(round - 1 + offset) % 2];
                    measure(binary, dir, label, round, dest, udp);
                }
            }
            return;
        }
    }
    if let [_, flag, program, directory, seconds] = args.as_slice() {
        if flag == "--sweep" {
            sweep(&args);
            return;
        }
        if flag == "--scale" {
            scale(&args);
            return;
        }
        if flag == "--soak" || flag == "--soak-512" {
            soak::run(
                program,
                Path::new(directory),
                seconds.parse().unwrap(),
                flag == "--soak-512",
            );
            return;
        }
    }
    if args.get(1).is_some_and(|flag| flag == "--select") {
        select::run();
        return;
    }
    assert_eq!(
        args.len(),
        5,
        "compare WEAVE_BIN MIHOMO_BIN PREVIOUS_WEAVE_BIN EMPTY_SCRATCH_DIR"
    );
    select::run();
    let dir = Path::new(&args[4]);
    assert!(dir.is_absolute());
    fs::create_dir(dir).unwrap();
    let dest = echo();
    let udp = udp_echo();
    for _ in 0..3 {
        interop(&args[1], &args[2], dir, dest, udp);
    }
    let dest = comparison_echo();
    let alternative = if cfg!(any(windows, target_os = "macos")) {
        "workers-4"
    } else {
        "eight"
    };
    let engines = [
        ("weave", 1),
        ("mihomo", 2),
        ("previous", 3),
        (alternative, 1),
    ];
    // Balance position and immediate predecessor over the four rounds.
    for round in 1..=4 {
        for offset in [0, 1, 3, 2] {
            let (label, binary) = engines[(offset + round - 1) % 4];
            measure(&args[binary], dir, label, round, dest, udp);
            if matches!(label, "weave" | "mihomo") {
                partial_load(&args[binary], dir, label, round, dest);
            }
        }
    }
}

#[test]
fn a_udp_reservation_only_moves_the_mixed_listener() {
    for mixed in [false, true] {
        let tcp = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let original = tcp.local_addr().unwrap();
        // Either this bind succeeds or the OS has already reserved the port.
        let reservation = UdpSocket::bind(original);
        let chosen = proxy_address(tcp, mixed).unwrap();
        assert_eq!(chosen != original, mixed);
        drop(reservation);
    }
}
