//! Time-based loopback workload. Only sample the separate proxy process.
use super::*;
use std::net::Shutdown;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

fn dns() -> (SocketAddr, Arc<AtomicU64>) {
    let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let addr = socket.local_addr().unwrap();
    let count = Arc::new(AtomicU64::new(0));
    let issued = count.clone();
    thread::spawn(move || {
        let mut buf = [0u8; 512];
        loop {
            let (n, from) = socket.recv_from(&mut buf).unwrap();
            assert_eq!(&buf[12..n], b"\x06rotate\x04test\0\0\x01\0\x01");
            let mut packet = buf[..n].to_vec();
            packet[2..4].copy_from_slice(&[0x81, 0x80]);
            packet[7] = 1;
            packet.extend([192, 12, 0, 1, 0, 1, 0, 0, 0, 0, 0, 4, 127, 0, 0, 1]);
            issued.fetch_add(1, Ordering::Relaxed);
            socket.send_to(&packet, from).unwrap();
        }
    });
    (addr, count)
}

fn sample(pid: u32, t: Instant, rounds: u64, churn: u64, reloads: u64) {
    #[cfg(not(windows))]
    let memory = format!("rss_kib={} threads={}", rss(pid), threads(pid));
    #[cfg(windows)]
    let memory = {
        let output = Command::new("powershell.exe")
            .args(["-NoProfile","-NonInteractive","-Command",&format!(
                "$p=Get-Process -Id {pid}; $p.WorkingSet64; $p.Threads.Count; $p.HandleCount; $p.PrivateMemorySize64"
            )]).output().unwrap();
        assert!(output.status.success());
        let data = String::from_utf8(output.stdout).unwrap();
        let counters: Vec<u64> = data
            .split_whitespace()
            .map(|v| v.parse().unwrap())
            .collect();
        assert_eq!(counters.len(), 4);
        format!(
            "rss_kib={} threads={} handles={} private_kib={}",
            counters[0] / 1024,
            counters[1],
            counters[2],
            counters[3] / 1024
        )
    };
    println!(
        "SOAK seconds={} {memory} batches={rounds} churn={churn} reloads={reloads}",
        t.elapsed().as_secs()
    );
}

pub(super) fn run(program: &str, dir: &Path, seconds: u64, wide: bool) {
    assert!(seconds > 0);
    let dest = echo();
    let udp = udp_echo();
    let (server, queries) = dns();
    fs::create_dir(dir).unwrap();
    let rules = dir.join("soak.rules");
    fs::write(&rules,format!("DNS,{server},A\nDOMAIN,rotate.test,DIRECT\nIP-CIDR,127.0.0.0/8,DIRECT,no-resolve\nMATCH,REJECT\n")).unwrap();
    let mut command = Command::new(program);
    command.arg(rules);
    if wide {
        command.args(["0", "4", "512"]);
    }
    let mut child = Proxy(
        command
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .unwrap(),
    );
    let pid = child.0.id();
    let mut lines = BufReader::new(child.0.stdout.take().unwrap())
        .lines()
        .map(Result::unwrap);
    let addr: SocketAddr = lines
        .next()
        .unwrap()
        .strip_prefix("READY ")
        .unwrap()
        .parse()
        .unwrap();
    let input = child.0.stdin.as_mut().unwrap();
    let persistent = if wide { 507 } else { 120 };
    let mut peers: Vec<_> = (0..persistent).map(|_| tunnel(addr, dest)).collect();
    let mut datagrams: Vec<_> = (0..4).map(|i| Datagram::open(addr, udp, i)).collect();
    let mut data = [0x5a; 8192];
    let mut reply = [0; 8192];
    let start = Instant::now();
    let (mut rounds, mut churn, mut reloads) = (0u64, 0u64, 0u64);
    let mut next_sample = 60;
    let mut next_churn = 0;
    let mut next_reload = 15;
    sample(pid, start, rounds, churn, reloads);
    while start.elapsed().as_secs() < seconds {
        let pass = Instant::now();
        let elapsed = start.elapsed().as_secs();
        if elapsed >= next_reload {
            writeln!(input, "reload").unwrap();
            assert_eq!(lines.next().unwrap(), "OK");
            reloads += 1;
            next_reload = elapsed + 15;
        }
        if elapsed >= next_churn {
            let mut short = tunnel(addr, format!("rotate.test:{}", dest.port()));
            short.shutdown(Shutdown::Write).unwrap();
            assert_eq!(short.read(&mut [0]).unwrap(), 0);
            churn += 1;
            assert_eq!(churn, queries.load(Ordering::Relaxed));
            next_churn = elapsed + 1;
        }
        data[..8].copy_from_slice(&rounds.to_be_bytes());
        for (i, s) in peers.iter_mut().enumerate() {
            data[8..10].copy_from_slice(&(i as u16).to_be_bytes());
            s.write_all(&data).unwrap();
        }
        for (i, s) in peers.iter_mut().enumerate() {
            data[8..10].copy_from_slice(&(i as u16).to_be_bytes());
            s.read_exact(&mut reply).unwrap();
            assert!(reply == data, "bad payload in batch {rounds} tunnel {i}");
        }
        for d in &mut datagrams {
            d.round_trip(rounds as u32);
        }
        rounds += 1;
        if elapsed >= next_sample {
            sample(pid, start, rounds, churn, reloads);
            next_sample += 60;
        }
        sleep(Duration::from_millis(50).saturating_sub(pass.elapsed()));
    }
    sample(pid, start, rounds, churn, reloads);
    for mut s in peers {
        s.shutdown(Shutdown::Write).unwrap();
        assert_eq!(s.read(&mut [0]).unwrap(), 0);
    }
    drop(datagrams);
    let drain = Instant::now();
    let stats = loop {
        writeln!(input, "stats").unwrap();
        let line = lines.next().unwrap();
        if line.contains("active: 0,") {
            break line;
        }
        assert!(drain.elapsed() < LIMIT, "{line}");
        sleep(Duration::from_millis(25));
    };
    println!("DRAIN {stats}");
    for field in [
        "overloaded",
        "rejected",
        "failed",
        "udp_dropped",
        "udp_errors",
    ] {
        assert!(stats.contains(&format!("{field}: 0,")), "{stats}");
    }
    for (name, count) in [
        ("completed", persistent as u64 + 4 + churn),
        ("udp_received", 4 * rounds),
        ("udp_sent", 4 * rounds),
    ] {
        assert!(stats.contains(&format!("{name}: {count},")), "{stats}");
    }
    writeln!(input, "stop").unwrap();
    assert!(child.0.wait().unwrap().success());
    println!("SOAK_OK seconds={} tcp_bytes={} udp_packets={} dns_queries={churn} reloads={reloads} active=0",start.elapsed().as_secs(),rounds*persistent as u64*8192,rounds*4);
}
