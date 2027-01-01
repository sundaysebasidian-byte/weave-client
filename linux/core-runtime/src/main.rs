//! Controlled native Rust runtime acceptance. This binary is explicitly not a
//! production core launcher: it refuses root and every non-loopback interface,
//! accepts no user config, external address, executable parameter or command.
use nix::{sys::signal::{kill, Signal}, unistd::Pid};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File},
    io::{Read, Write},
    net::{Ipv4Addr, SocketAddrV4, TcpListener, TcpStream},
    os::unix::fs::DirBuilderExt,
    path::{Path, PathBuf},
    process::{Child, Command, ExitStatus, Stdio},
    sync::{Arc, atomic::{AtomicBool, AtomicUsize, Ordering}},
    thread,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use weave_linux_foundation::{Attempt, DesktopState, Effect, Event, Phase, ProfileId, Request};

const BINARY: &str = "/fixture/mihomo";
const RESPONSE: &[u8] = b"weave-native-rust-loopback";
const REQUEST_PATH: &str = "/weave-rust-fixture";
const TIMEOUT: Duration = Duration::from_secs(8);

type Result<T> = std::result::Result<T, &'static str>;
fn fail<T>(_: T) -> &'static str { "local fixture I/O failed" }

#[derive(Clone, Copy)]
struct Isolation;
impl Isolation {
    fn verify() -> Result<Self> {
        let status = fs::read_to_string("/proc/self/status").map_err(fail)?;
        let uid = status.lines().find_map(|line| line.strip_prefix("Uid:").and_then(|l| l.split_whitespace().nth(1)));
        if uid.is_none() || uid == Some("0") {
            return Err("non-root isolated test account required");
        }
        let entries = fs::read_dir("/sys/class/net").map_err(fail)?;
        let mut interfaces = Vec::new();
        for entry in entries {
            interfaces.push(entry.map_err(fail)?.file_name());
        }
        if interfaces.len() != 1 || interfaces[0] != "lo" {
            return Err("network-none loopback-only namespace required");
        }
        let routes = fs::read_to_string("/proc/net/route").map_err(fail)?;
        if routes.lines().skip(1).filter_map(|line| line.split_whitespace().next()).any(|name| name != "lo") {
            return Err("unexpected non-loopback route");
        }
        Ok(Self)
    }
}

fn expected_binary() -> Result<(u64, &'static str)> {
    match std::env::consts::ARCH {
        "x86_64" => Ok((61997182, "183f7f842cd7cd5d545e663c83dfa40af50dd82ed1984670157297ad1f3aa6d4")),
        "aarch64" => Ok((57344126, "482a2c247334e892356598d956d492067d100cc7cc874145b0e0c96e4529db13")),
        _ => Err("unsupported fixture architecture"),
    }
}

fn verify_binary(path: &Path, size: u64, digest: &str) -> Result<()> {
    let info = fs::symlink_metadata(path).map_err(fail)?;
    if !info.is_file() || info.len() != size { return Err("unexpected binary type or size"); }
    let mut file = File::open(path).map_err(fail)?;
    let mut buffer = [0u8; 64 * 1024];
    let mut hasher = Sha256::new();
    let mut count = 0;
    loop {
        let n = file.read(&mut buffer).map_err(fail)?;
        if n == 0 { break; }
        if count == 0 && (n < 4 || &buffer[..4] != b"\x7fELF") {
            return Err("unexpected binary format");
        }
        count += n as u64;
        if count > size { return Err("unexpected binary growth"); }
        hasher.update(&buffer[..n]);
    }
    if count != size || format!("{:x}", hasher.finalize()) != digest {
        return Err("upstream binary digest mismatch");
    }
    Ok(())
}

/// The fixture binary is immutable through a read-only container mount.
/// Production must separately establish a private executable custody path.
struct VerifiedCore {
    _isolation: Isolation,
}
impl VerifiedCore {
    fn open(isolation: Isolation) -> Result<Self> {
        let (size, digest) = expected_binary()?;
        verify_binary(Path::new(BINARY), size, digest)?;
        Ok(Self { _isolation: isolation })
    }

    fn command(&self, workspace: &Path, configuration: &Path, test: bool) -> Command {
        let mut cmd = Command::new(BINARY);
        cmd.env_clear().env("HOME", workspace).env("PATH", "/usr/bin:/bin")
            .current_dir(workspace)
            .arg("-d").arg(workspace)
            .arg("-f").arg(configuration)
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
        if test { cmd.arg("-t"); }
        cmd
    }

    fn validate(&self, workspace: &Path, configuration: &Path) -> Result<bool> {
        let child = self.command(workspace, configuration, true).spawn().map_err(fail)?;
        let mut owned = OwnedProcess::new(child);
        let status = owned.wait_bounded(TIMEOUT)?.ok_or("core validation deadline expired")?;
        Ok(status.success())
    }
    fn start(&self, workspace: &Path, configuration: &Path) -> Result<OwnedProcess> {
        let child = self.command(workspace, configuration, false).spawn().map_err(fail)?;
        Ok(OwnedProcess::new(child))
    }
}

/// Only ever signals or reaps the direct child created by this object. It
/// exposes no arbitrary PID or process-name operation.
struct OwnedProcess {
    child: Child,
    exited: Option<ExitStatus>,
}
impl OwnedProcess {
    fn new(child: Child) -> Self { Self { child, exited: None } }
    fn poll(&mut self) -> Result<Option<ExitStatus>> {
        if self.exited.is_none() {
            self.exited = self.child.try_wait().map_err(fail)?;
        }
        Ok(self.exited)
    }
    fn wait_bounded(&mut self, deadline: Duration) -> Result<Option<ExitStatus>> {
        let started = Instant::now();
        loop {
            if let Some(status) = self.poll()? { return Ok(Some(status)); }
            if started.elapsed() >= deadline { return Ok(None); }
            thread::sleep(Duration::from_millis(25));
        }
    }
    fn stop(&mut self) -> Result<bool> {
        if self.poll()?.is_some() { return Ok(true); }
        // The owned child cannot have its PID reused until it has been reaped.
        let raw = i32::try_from(self.child.id()).map_err(fail)?;
        if kill(Pid::from_raw(raw), Signal::SIGTERM).is_err() && self.poll()?.is_none() {
            self.child.kill().map_err(fail)?;
            self.exited = Some(self.child.wait().map_err(fail)?);
            return Ok(false);
        }
        if self.wait_bounded(Duration::from_secs(3))?.is_some() { return Ok(true); }
        self.child.kill().map_err(fail)?;
        self.exited = Some(self.child.wait().map_err(fail)?);
        Ok(false)
    }
    fn crash_fixture(&mut self) -> Result<()> {
        if self.poll()?.is_none() {
            self.child.kill().map_err(fail)?;
            self.exited = Some(self.child.wait().map_err(fail)?);
        }
        Ok(())
    }
}
impl Drop for OwnedProcess {
    fn drop(&mut self) {
        if self.exited.is_none() && self.stop().is_err() {
            let _ = self.child.kill();
            let _ = self.child.wait();
        }
    }
}

struct Workspace(PathBuf);
impl Workspace {
    fn create() -> Result<Self> {
        let unique = SystemTime::now().duration_since(UNIX_EPOCH).map_err(fail)?.as_nanos();
        let path = PathBuf::from(format!("/tmp/weave-rust-fixture-{}-{unique}", std::process::id()));
        fs::DirBuilder::new().mode(0o700).create(&path).map_err(fail)?;
        Ok(Self(path))
    }
}
impl Drop for Workspace {
    fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
}

fn endpoint(port: u16) -> SocketAddrV4 { SocketAddrV4::new(Ipv4Addr::LOCALHOST, port) }
fn reserve_port() -> Result<u16> {
    let listener = TcpListener::bind(endpoint(0)).map_err(fail)?;
    Ok(listener.local_addr().map_err(fail)?.port())
}

struct Origin {
    port: u16,
    count: Arc<AtomicUsize>,
    stop: Arc<AtomicBool>,
    thread: Option<thread::JoinHandle<()>>,
}
impl Origin {
    fn new() -> Result<Self> {
        let listener = TcpListener::bind(endpoint(0)).map_err(fail)?;
        let port = listener.local_addr().map_err(fail)?.port();
        listener.set_nonblocking(true).map_err(fail)?;
        let count = Arc::new(AtomicUsize::new(0));
        let stop = Arc::new(AtomicBool::new(false));
        let thread_count = count.clone();
        let thread_stop = stop.clone();
        let handle = thread::spawn(move || {
            while !thread_stop.load(Ordering::Acquire) {
                match listener.accept() {
                    Ok((mut stream, peer)) => {
                        if !peer.ip().is_loopback() { continue; }
                        let _ = stream.set_read_timeout(Some(Duration::from_millis(800)));
                        let _ = stream.set_write_timeout(Some(Duration::from_millis(800)));
                        let mut request = Vec::new();
                        let mut buf = [0u8; 512];
                        while request.len() < 2048 {
                            match stream.read(&mut buf) {
                                Ok(0) | Err(_) => break,
                                Ok(n) => {
                                    request.extend_from_slice(&buf[..n]);
                                    if request.windows(4).any(|w| w == b"\r\n\r\n") { break; }
                                }
                            }
                        }
                        if request.starts_with(format!("GET {REQUEST_PATH} ").as_bytes()) {
                            let header = format!("HTTP/1.0 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", RESPONSE.len());
                            let _ = stream.write_all(header.as_bytes()).and_then(|_| stream.write_all(RESPONSE));
                            thread_count.fetch_add(1, Ordering::Release);
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => thread::sleep(Duration::from_millis(20)),
                    Err(_) => break,
                }
            }
        });
        Ok(Self { port, count, stop, thread: Some(handle) })
    }
    fn requests(&self) -> usize { self.count.load(Ordering::Acquire) }
}
impl Drop for Origin {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(thread) = self.thread.take() { let _ = thread.join(); }
    }
}

fn fixture_config(port: u16) -> String {
    format!("mixed-port: {port}\nallow-lan: false\nbind-address: 127.0.0.1\nmode: direct\nlog-level: error\nipv6: false\ntun:\n  enable: false\ndns:\n  enable: false\n")
}

fn valid_response(bytes: &[u8]) -> bool {
    let Some(index) = bytes.windows(4).position(|w| w == b"\r\n\r\n") else { return false; };
    let header = &bytes[..index];
    let body = &bytes[index+4..];
    (header.starts_with(b"HTTP/1.0 200 ") || header.starts_with(b"HTTP/1.1 200 ")) && body == RESPONSE
}

fn observed_fixture_response(port: u16, origin: &Origin) -> bool {
    if port == origin.port { return false; }
    let before = origin.requests();
    let result = (|| -> std::io::Result<bool> {
        let mut stream = TcpStream::connect_timeout(&endpoint(port).into(), Duration::from_millis(700))?;
        stream.set_read_timeout(Some(Duration::from_millis(900)))?;
        stream.set_write_timeout(Some(Duration::from_millis(900)))?;
        write!(stream, "GET http://127.0.0.1:{}{REQUEST_PATH} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n", origin.port, origin.port)?;
        let mut bytes = Vec::new();
        stream.take(4097).read_to_end(&mut bytes)?;
        Ok(bytes.len() <= 4096 && valid_response(&bytes))
    })();
    result.unwrap_or(false) && origin.requests() > before
}

fn wait_ready(child: &mut OwnedProcess, port: u16) -> Result<()> {
    let start = Instant::now();
    while start.elapsed() < TIMEOUT {
        if child.poll()?.is_some() { return Err("owned runtime exited during startup"); }
        if TcpStream::connect_timeout(&endpoint(port).into(), Duration::from_millis(100)).is_ok() { return Ok(()); }
        thread::sleep(Duration::from_millis(30));
    }
    Err("owned runtime never became locally ready")
}

fn check(model: &mut DesktopState, port: u16, origin: &Origin) -> Result<()> {
    let Effect::Check(probe) = model.request(Request::Check) else { return Err("model refused fixture check"); };
    let success = observed_fixture_response(port, origin);
    model.observe(Event::CheckFinished(probe, success));
    if !success || model.presentation().phase != Phase::Verified {
        return Err("local fixture response did not verify");
    }
    Ok(())
}

fn launch(model: &mut DesktopState, core: &VerifiedCore, ws: &Path, cfg: &Path, port: u16) -> Result<(Attempt, OwnedProcess)> {
    let Effect::Begin(attempt) = model.request(Request::Begin) else { return Err("model refused fixture start"); };
    let result = (|| {
        if !core.validate(ws, cfg)? { return Err("synthetic config failed validation"); }
        let mut child = core.start(ws, cfg)?;
        wait_ready(&mut child, port)?;
        Ok(child)
    })();
    match result {
        Ok(child) => {
            model.observe(Event::RuntimeReady(attempt));
            if model.presentation().phase != Phase::ReadyUnverified {
                return Err("readiness wrongly represented as verification");
            }
            Ok((attempt, child))
        }
        Err(error) => {
            model.observe(Event::StartFailed(attempt));
            Err(error)
        }
    }
}

fn listener_closed(port: u16) -> bool {
    TcpStream::connect_timeout(&endpoint(port).into(), Duration::from_millis(150)).is_err()
}

fn fixture() -> Result<()> {
    let isolation = Isolation::verify()?;
    let core = VerifiedCore::open(isolation)?;
    println!("WEAVE_RUST_CORE_ARTIFACT_OK exact-extracted-digest");
    let workspace = Workspace::create()?;
    let origin = Origin::new()?;
    let mut port = reserve_port()?;
    while port == origin.port { port = reserve_port()?; }
    let valid = workspace.0.join("fixture.yaml");
    let invalid = workspace.0.join("invalid.yaml");
    fs::write(&valid, fixture_config(port)).map_err(fail)?;
    fs::write(&invalid, "synthetic-invalid: [unterminated\n").map_err(fail)?;
    if core.validate(&workspace.0, &invalid)? { return Err("malformed fixture accepted"); }
    let mut model = DesktopState::new();
    model.request(Request::Select(Some(ProfileId(1))));
    let (first, mut child) = launch(&mut model, &core, &workspace.0, &valid, port)?;
    check(&mut model, port, &origin)?;
    if core.validate(&workspace.0, &invalid)? || child.poll()?.is_some() { return Err("rejected candidate disturbed live child"); }
    check(&mut model, port, &origin)?;
    println!("WEAVE_RUST_CORE_SESSION_OK ready-unverified actual-loopback verified invalid-candidate-preserved");
    if model.request(Request::Stop) != Effect::Stop(first) {
        return Err("wrong child stop identity");
    }
    let graceful = child.stop()?;
    model.observe(Event::RuntimeEnded(first));
    if model.presentation().phase != Phase::Idle || !listener_closed(port) {
        return Err("stopped listener or model remained active");
    }
    println!("WEAVE_RUST_CORE_STOP_OK graceful={graceful} child-reaped listener-closed");
    let (second, mut restarted) = launch(&mut model, &core, &workspace.0, &valid, port)?;
    if second == first { return Err("attempt identity reused"); }
    model.observe(Event::RuntimeEnded(first));
    if model.presentation().phase != Phase::ReadyUnverified { return Err("stale prior attempt changed state"); }
    check(&mut model, port, &origin)?;
    restarted.crash_fixture()?;
    model.observe(Event::RuntimeEnded(second));
    if model.presentation().phase != Phase::Failed || !listener_closed(port) {
        return Err("actual owned crash did not fail closed");
    }
    println!("WEAVE_RUST_CORE_RESTART_CRASH_OK stale-ignored restarted verified real-child-exit failed");
    Ok(())
}

fn main() {
    if std::env::args_os().len() != 1 {
        eprintln!("This isolated fixture accepts no arguments.");
        std::process::exit(1);
    }
    if let Err(error) = fixture() {
        eprintln!("WEAVE_RUST_CORE_REFUSED {error}");
        std::process::exit(1);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn binary_verifier_checks_bytes_digest_and_type_before_use() {
        let workspace = Workspace::create().unwrap();
        let path = workspace.0.join("synthetic-elf");
        let bytes = b"\x7fELF synthetic fixture data";
        fs::write(&path, bytes).unwrap();
        let digest = format!("{:x}", Sha256::digest(bytes));
        assert!(verify_binary(&path, bytes.len() as u64, &digest).is_ok());
        assert!(verify_binary(&path, bytes.len() as u64, &"0".repeat(64)).is_err());
        assert!(verify_binary(&path, bytes.len() as u64 + 1, &digest).is_err());
        let link = workspace.0.join("link");
        std::os::unix::fs::symlink(&path, &link).unwrap();
        assert!(verify_binary(&link, bytes.len() as u64, &digest).is_err());
    }
    #[test]
    fn http_status_and_exact_fixture_body_required() {
        let mut good = b"HTTP/1.1 200 OK\r\nContent-Length: 26\r\n\r\n".to_vec();
        good.extend_from_slice(RESPONSE);
        assert!(valid_response(&good));
        let mut bad = b"HTTP/1.1 500 Error\r\n\r\n".to_vec();
        bad.extend_from_slice(RESPONSE);
        assert!(!valid_response(&bad));
        assert!(!valid_response(b"HTTP/1.1 200 OK\r\n\r\nwrong"));
        good.push(b'!');
        assert!(!valid_response(&good));
    }
}
