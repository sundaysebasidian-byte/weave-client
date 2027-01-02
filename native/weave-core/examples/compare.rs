//! Paired local measurements. All measurements sample only the proxy process.
#![forbid(unsafe_code)]
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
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

struct Proxy(Child);
impl Drop for Proxy {
    fn drop(&mut self) {
        let _ = self.0.kill();
        self.0.wait().unwrap();
    }
}

fn echo() -> SocketAddr {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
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

fn tunnel(proxy: SocketAddr, dest: SocketAddr) -> TcpStream {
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

fn start_proxy(
    program: &str,
    dir: &Path,
    rust: bool,
    lines: &str,
    extra: &str,
) -> (Proxy, SocketAddr) {
    // Windows can reserve a UDP port independently of TCP. Mihomo needs both.
    let addr = (0..16)
        .find_map(|_| {
            let tcp = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
            let candidate = tcp.local_addr().unwrap();
            UdpSocket::bind(candidate).ok().map(|_| candidate)
        })
        .expect("no loopback port available for both TCP and UDP");
    let label = if rust { "weave" } else { "mihomo" };
    let mut cmd = Command::new(program);
    if rust {
        let path = dir.join("fixture.rules");
        fs::write(&path, lines).unwrap();
        cmd.arg(path).arg(addr.port().to_string());
    } else {
        let path = dir.join("fixture.yaml");
        let mut yaml=format!("mixed-port: {}\nallow-lan: false\nbind-address: 127.0.0.1\nmode: rule\nlog-level: error\nfind-process-mode: off\ndns:\n  enable: false\n{extra}rules:\n",addr.port());
        for rule in lines.lines() {
            yaml.push_str(&format!("  - {rule}\n"));
        }
        fs::write(&path, yaml).unwrap();
        cmd.arg("-d").arg(dir).arg("-f").arg(path).env("GOGC", "50");
    }
    let mut child = Proxy(cmd.stdin(Stdio::piped()).spawn().unwrap());
    let start = Instant::now();
    while TcpStream::connect_timeout(&addr, Duration::from_millis(50)).is_err() {
        assert_eq!(child.0.try_wait().unwrap(), None, "{label} failed to start");
        assert!(start.elapsed() < LIMIT, "{label} not listening");
        sleep(Duration::from_millis(20));
    }
    (child, addr)
}

fn interop(rust: &str, reference: &str, dir: &Path, dest: SocketAddr) {
    let direct = "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT\n";
    for kind in ["SOCKS5", "HTTP"] {
        {
            let (_inner, server) = start_proxy(reference, dir, false, direct, "");
            let policy = format!("{kind},reference,{server}\nMATCH,reference\n");
            let (_outer, front) = start_proxy(rust, dir, true, &policy, "");
            drop(tunnel(front, dest));
            println!("INTEROP weave -> mihomo {kind} OK");
        }
        {
            let (_inner, server) = start_proxy(rust, dir, true, direct, "");
            let nodes = format!(
                "proxies:\n  - name: rust\n    type: {}\n    server: 127.0.0.1\n    port: {}\n",
                kind.to_ascii_lowercase(),
                server.port()
            );
            let (_outer, front) = start_proxy(reference, dir, false, "MATCH,rust\n", &nodes);
            drop(tunnel(front, dest));
            println!("INTEROP mihomo -> weave {kind} OK");
        }
    }
}

fn measure(program: &str, dir: &Path, rust: bool, round: usize, dest: SocketAddr) {
    let label = if rust { "weave" } else { "mihomo" };
    let mut lines = String::new();
    for i in 0..10_000 {
        lines.push_str(&format!("DOMAIN-SUFFIX,n{i}.test,REJECT\n"));
    }
    lines.push_str("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT\n");
    let (child, addr) = start_proxy(program, dir, rust, &lines, "");
    let pid = child.0.id();
    sleep(SETTLE);
    let idle = rss(pid);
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
    let loaded = rss(pid);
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
    drop(sockets);
    sleep(SETTLE);
    let after = rss(pid);
    println!("RESULT round={round} engine={label} idle_kib={idle} open32_kib={loaded} after_kib={after} setup_p50_us={} setup_p95_us={} echo_mib_s={rate:.2}",samples[39],samples[75]);
}

fn main() {
    let args: Vec<_> = env::args().collect();
    assert_eq!(
        args.len(),
        4,
        "compare WEAVE_BIN MIHOMO_BIN EMPTY_SCRATCH_DIR"
    );
    let dir = Path::new(&args[3]);
    assert!(dir.is_absolute());
    fs::create_dir(dir).unwrap();
    let dest = echo();
    interop(&args[1], &args[2], dir, dest);
    for round in 1..=3 {
        for rust in [round % 2 == 1, round % 2 == 0] {
            measure(&args[if rust { 1 } else { 2 }], dir, rust, round, dest);
        }
    }
}
