//! App-private benchmark supervisor for the disposable VpnService fixture.
use std::fs::{self, File};
use std::io::{BufRead, BufReader, Write};
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

#[link(name = "android")]
extern "C" {
    fn android_setprocnetwork(network: u64) -> i32;
}

pub fn bind_client() {
    let handle = std::env::var("TEST_VPN_NETWORK").unwrap().parse().unwrap();
    // SAFETY: the harness supplies a Network handle while VpnService holds the interface open.
    assert_eq!(unsafe { android_setprocnetwork(handle) }, 0);
}

fn memory(engine: &Child) -> u64 {
    let status = fs::read_to_string(format!("/proc/{}/status", engine.id())).unwrap();
    let rss = status
        .lines()
        .find_map(|s| s.strip_prefix("VmRSS:"))
        .unwrap();
    rss.split_whitespace().next().unwrap().parse().unwrap()
}

fn measure(bin: &Path, network: &str, engine: &mut Child, tag: &str, version: &str, scale: bool) {
    let full = option_env!("WEAVE_TUN_SCALE") == Some("512");
    let count = if full { 512 } else { 128 };
    let mode = if full {
        "full"
    } else if scale {
        "scale"
    } else {
        "measure"
    };
    let mut client = Command::new(bin)
        .args([mode, version])
        .env("TEST_VPN_NETWORK", network)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut lines = BufReader::new(client.stdout.take().unwrap()).lines();
    let keys: &[&str] = if version == "dual" {
        &["TUN_UDP_SCALE"]
    } else if scale {
        &["TUN_SCALE"]
    } else {
        &["TUN_TCP", "TUN_UDP"]
    };
    for &key in keys {
        let line = lines.next().unwrap().unwrap();
        let (actual, rest) = line.split_once(' ').unwrap();
        assert_eq!(key, actual);
        println!("{key} {tag} {rest}");
        let expected = match key {
            "TUN_UDP" => "verified=2568",
            "TUN_UDP_SCALE" if full => "verified=1536",
            "TUN_UDP_SCALE" => "verified=1152",
            "TUN_SCALE" if full => "verified_mib=64",
            "TUN_SCALE" => "verified_mib=16",
            _ => "verified_mib=8",
        };
        assert!(
            rest.split_whitespace().any(|p| p == expected),
            "incomplete {key}"
        );
    }
    assert_eq!(lines.next().unwrap().unwrap(), "TUN_SAMPLE");
    if version == "dual" {
        println!(
            "TUN_UDP_SCALE_MEMORY {tag} ip=dual open_udp={count} rss_kib={}",
            memory(engine)
        );
    } else if scale {
        let report = full && tag.ends_with("engine=weave");
        if report {
            writeln!(engine.stdin.as_mut().unwrap(), "sample").unwrap();
        }
        println!(
            "TUN_SCALE_MEMORY {tag} ip={version} open_tcp={count} rss_kib={}",
            memory(engine)
        );
        if full {
            thread::sleep(Duration::from_secs(3));
            if report {
                writeln!(engine.stdin.as_mut().unwrap(), "sample").unwrap();
            }
            println!(
                "TUN_IDLE_MEMORY {tag} ip={version} open_tcp=512 rss_kib={}",
                memory(engine)
            );
        }
    } else {
        println!(
            "TUN_MEMORY {tag} ip={version} open_tcp=32 open_udp=8 rss_kib={}",
            memory(engine)
        );
    }
    drop(client.stdin.take());
    if full && scale {
        let line = lines.next().unwrap().unwrap();
        assert_eq!(line, format!("TUN_RESUME ip={version} verified=512"));
        println!("TUN_RESUME {tag} ip={version} verified=512");
    }
    assert!(client.wait().unwrap().success());
}

pub fn run(lib: &str, files: &str, network: &str, mtu: &str) {
    let root = Path::new(files);
    let lib = Path::new(lib);
    let bin = lib.join("libtun_bench.so");
    let template = fs::read_to_string(root.join("tun-template"))
        .unwrap()
        .replace("@MTU@", mtu);
    let mut echo = Command::new(&bin)
        .arg("echo")
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut line = String::new();
    BufReader::new(echo.stdout.take().unwrap())
        .read_line(&mut line)
        .unwrap();
    let port = line.trim().strip_prefix("FIXTURE ").unwrap();
    let mut modes = ["weave", "system", "mixed", "gvisor"];
    for index in 1..=modes.len() {
        for mode in modes {
            let weave = mode == "weave";
            let path = root.join(format!("{mode}-{index}"));
            fs::create_dir(&path).unwrap();
            let log = path.join("engine.log");
            let stream = File::create(&log).unwrap();
            let mut command = if weave {
                let mut cmd = Command::new(lib.join("libtun_device.so"));
                cmd.args([port, "3", mtu]);
                cmd
            } else {
                fs::write(
                    path.join("config.yaml"),
                    template.replace("@PORT@", port).replace("@STACK@", mode),
                )
                .unwrap();
                let mut cmd = Command::new(lib.join("libmihomoref.so"));
                cmd.arg("-d")
                    .arg(&path)
                    .env("GOGC", "50")
                    .env("SKIP_SYSTEM_IPV6_CHECK", "true");
                cmd
            };
            let mut engine = command
                .current_dir(&path)
                .env("HOME", &path)
                .stdin(Stdio::piped())
                .stdout(stream.try_clone().unwrap())
                .stderr(stream)
                .spawn()
                .unwrap();
            let tag = format!(
                "round={index} engine={}{mode}",
                if weave { "" } else { "mihomo-" }
            );
            let marker = if weave {
                "DEVICE_READY"
            } else {
                "Tun adapter listening at"
            };
            let deadline = Instant::now() + Duration::from_secs(30);
            loop {
                let output = fs::read_to_string(&log).unwrap();
                if output.contains(marker) {
                    break;
                }
                if engine.try_wait().unwrap().is_some()
                    || output.contains("Start TUN listening error")
                    || Instant::now() > deadline
                {
                    panic!("adapter {tag} failed: {output}");
                }
                thread::sleep(Duration::from_millis(50));
            }
            thread::sleep(Duration::from_millis(750));
            println!("TUN_BEGIN {tag} mtu={mtu} idle_kib={}", memory(&engine));
            let full = option_env!("WEAVE_TUN_SCALE") == Some("512");
            for scale in [false, true] {
                if full && !scale {
                    continue;
                }
                for version in ["4", "6"] {
                    measure(&bin, network, &mut engine, &tag, version, scale);
                    if full {
                        thread::sleep(Duration::from_millis(500));
                    }
                }
            }
            measure(&bin, network, &mut engine, &tag, "dual", false);
            assert!(engine.try_wait().unwrap().is_none());
            if weave {
                drop(engine.stdin.take());
            } else {
                engine.kill().unwrap();
            }
            let result = engine.wait().unwrap();
            let output = fs::read_to_string(&log).unwrap();
            if full && weave {
                assert_eq!(output.matches("DEVICE_CAPACITY tcp=512 udp=0 ").count(), 4);
            }
            for row in output.lines() {
                if !row.contains("level=info") || row.contains("Tun adapter listening") {
                    println!("{row}");
                }
            }
            assert!(!weave || result.success());
            println!("TUN_FINISHED {tag}");
        }
        modes.rotate_left(1);
    }
    echo.kill().unwrap();
    echo.wait().unwrap();
}
