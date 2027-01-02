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
use weave_linux_foundation::{Attempt, DesktopState, Effect, Event, Failure, Phase, Presentation, ProfileId, Request};

const BINARY: &str = "/fixture/mihomo";
const RESPONSE: &[u8] = b"weave-native-rust-loopback";
const REQUEST_PATH: &str = "/weave-rust-fixture";
const TIMEOUT: Duration = Duration::from_secs(8);

pub type FixtureResult<T> = std::result::Result<T, &'static str>;
type Result<T> = FixtureResult<T>;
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
    reject_next: Arc<AtomicBool>,
    rejected: Arc<AtomicUsize>,
    stop: Arc<AtomicBool>,
    thread: Option<thread::JoinHandle<()>>,
}
impl Origin {
    fn new() -> Result<Self> {
        let listener = TcpListener::bind(endpoint(0)).map_err(fail)?;
        let port = listener.local_addr().map_err(fail)?.port();
        listener.set_nonblocking(true).map_err(fail)?;
        let count = Arc::new(AtomicUsize::new(0));
        let reject_next = Arc::new(AtomicBool::new(false));
        let rejected = Arc::new(AtomicUsize::new(0));
        let stop = Arc::new(AtomicBool::new(false));
        let thread_count = count.clone();
        let thread_reject_next = reject_next.clone();
        let thread_rejected = rejected.clone();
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
                            // One controlled negative response with the same exact body tests
                            // real HTTP status validation through the pinned loopback core.
                            let reject = thread_reject_next.swap(false, Ordering::AcqRel);
                            let status = if reject { "503 Service Unavailable" } else { "200 OK" };
                            let header = format!("HTTP/1.0 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", RESPONSE.len());
                            if stream.write_all(header.as_bytes()).and_then(|_| stream.write_all(RESPONSE)).is_ok() {
                                if reject { thread_rejected.fetch_add(1, Ordering::Release); }
                                thread_count.fetch_add(1, Ordering::Release);
                            }
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => thread::sleep(Duration::from_millis(20)),
                    Err(_) => break,
                }
            }
        });
        Ok(Self { port, count, reject_next, rejected, stop, thread: Some(handle) })
    }
    fn requests(&self) -> usize { self.count.load(Ordering::Acquire) }
    fn rejected_responses(&self) -> usize { self.rejected.load(Ordering::Acquire) }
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

/// A fixed-purpose local fixture session, reusable by isolated integration
/// tests. It cannot be constructed outside the loopback-only namespace,
/// accepts no production configuration or external target, and exclusively
/// owns its verified child, private workspace and synthetic origin.
/// A finite typed selection boundary, not a user-supplied configuration,
/// endpoint, file path or catalog label. Both profiles are fixture-only.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LocalTestProfile { A, B }
impl LocalTestProfile {
    pub fn id(self) -> ProfileId {
        ProfileId(match self { Self::A => 1, Self::B => 2 })
    }
    fn from_id(id: ProfileId) -> Result<Self> {
        match id.0 { 1 => Ok(Self::A), 2 => Ok(Self::B), _ => Err("unknown fixed fixture profile") }
    }
    fn index(self) -> usize { match self { Self::A => 0, Self::B => 1 } }
}

struct FixedProfile {
    port: u16,
    configuration: PathBuf,
}

pub struct FixtureSession {
    child: Option<(Attempt, OwnedProcess)>,
    model: DesktopState,
    core: VerifiedCore,
    workspace: Workspace,
    origin: Origin,
    profiles: [FixedProfile; 2],
    invalid: PathBuf,
}

impl FixtureSession {
    pub fn new() -> FixtureResult<Self> {
        let isolation = Isolation::verify()?;
        let core = VerifiedCore::open(isolation)?;
        let workspace = Workspace::create()?;
        let origin = Origin::new()?;
        let mut a = reserve_port()?;
        while a == origin.port { a = reserve_port()?; }
        let mut b = reserve_port()?;
        while b == origin.port || b == a { b = reserve_port()?; }
        let config_a = workspace.0.join("fixture-a.yaml");
        let config_b = workspace.0.join("fixture-b.yaml");
        let invalid = workspace.0.join("invalid.yaml");
        fs::write(&config_a, fixture_config(a)).map_err(fail)?;
        fs::write(&config_b, fixture_config(b)).map_err(fail)?;
        fs::write(&invalid, "synthetic-invalid: [unterminated\n").map_err(fail)?;
        let mut model = DesktopState::new();
        model.request(Request::Select(Some(LocalTestProfile::A.id())));
        let profiles = [FixedProfile { port: a, configuration: config_a },
                        FixedProfile { port: b, configuration: config_b }];
        Ok(Self { child: None, model, core, workspace, origin, profiles, invalid })
    }
    pub fn presentation(&self) -> Presentation { self.model.presentation() }

    fn selected_profile(&self) -> FixtureResult<LocalTestProfile> {
        LocalTestProfile::from_id(self.model.presentation().selected.ok_or("no selected fixed profile")?)
    }
    fn active_port(&self) -> FixtureResult<u16> {
        let active = LocalTestProfile::from_id(self.model.presentation().active.ok_or("no active fixed profile")?)?;
        Ok(self.profiles[active.index()].port)
    }

    /// Validate the fixed candidate first, then retire the old owned attempt
    /// through the existing model. Selection and actual new startup are separate.
    pub fn select_profile(&mut self, profile: LocalTestProfile) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.selected_profile()? == profile {
            let view=self.model.presentation();
            if view.active.is_some_and(|active| active != profile.id()) || view.phase == Phase::Stopping {
                return Err("selected fixture is still waiting for the previous child to stop");
            }
            return Ok(());
        }
        if self.model.presentation().phase == Phase::Stopping {
            return Err("previous owned fixture must stop before another selection");
        }
        let fixed = &self.profiles[profile.index()];
        if !self.core.validate(&self.workspace.0, &fixed.configuration)? {
            return Err("fixed candidate configuration failed validation");
        }
        let effect = self.model.request(Request::Select(Some(profile.id())));
        match effect {
            Effect::Stop(attempt) if self.child.as_ref().map(|(owned, _)| *owned) == Some(attempt) => {
                self.stop()?;
            }
            Effect::None if self.child.is_none() => {}
            _ => return Err("fixed selection did not match the actual owned attempt"),
        }
        let view = self.model.presentation();
        if view.selected != Some(profile.id()) || view.active.is_some() || self.child.is_some()
            || view.phase != Phase::Idle || !view.can_begin
        {
            return Err("fixed candidate selection did not settle without a running child");
        }
        Ok(())
    }

    pub fn start(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.child.is_some() { return Err("owned fixture already active"); }
        let fixed = &self.profiles[self.selected_profile()?.index()];
        let (attempt, child) = launch(&mut self.model, &self.core, &self.workspace.0, &fixed.configuration, fixed.port)?;
        self.child = Some((attempt, child));
        Ok(())
    }
    pub fn verify(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.child.is_none() { return Err("no owned fixture session"); }
        let port=self.active_port()?;
        check(&mut self.model, port, &self.origin)
    }
    /// Only this fixed synthetic origin is altered, for one actual response.
    /// A failed probe must not be mistaken for either verification or child exit.
    pub fn reject_response_acceptance(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        let attempt = self.child.as_ref().ok_or("no live fixture to preserve")?.0;
        if self.model.presentation().phase != Phase::Verified {
            return Err("fixture rejection requires a previously verified session");
        }
        let port=self.active_port()?;
        let rejected_before = self.origin.rejected_responses();
        self.origin.reject_next.store(true, Ordering::Release);
        let result = check(&mut self.model, port, &self.origin);
        // A failed request may never reach the origin. Never leave a latent
        // negative response for a subsequent ordinary user recheck.
        self.origin.reject_next.store(false, Ordering::Release);
        if self.poll_exit()? || self.child.as_ref().map(|(active, _)| *active) != Some(attempt) {
            return Err("owned fixture exited during negative response");
        }
        let view = self.model.presentation();
        if result.is_ok() || self.origin.rejected_responses().checked_sub(rejected_before) != Some(1)
            || view.phase != Phase::ReadyUnverified || view.failure != Some(Failure::CheckFailed)
            || !view.can_check || !view.can_stop || view.can_begin
        {
            return Err("actual origin rejection did not preserve unverified owned session");
        }
        Ok(())
    }
    pub fn reject_invalid_candidate(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.child.is_none() { return Err("no live fixture to preserve"); }
        if self.core.validate(&self.workspace.0, &self.invalid)? {
            return Err("malformed fixture accepted");
        }
        self.poll_exit()?;
        if self.child.is_none() { return Err("rejected candidate disturbed live child"); }
        self.verify()
    }
    /// Update failed state only from an observed, reaped direct-child exit.
    pub fn poll_exit(&mut self) -> FixtureResult<bool> {
        let exited = match self.child.as_mut() {
            Some((_, child)) => child.poll()?.is_some(),
            None => false,
        };
        if !exited { return Ok(false); }
        // Active identity, not the selected candidate, owns the old listener.
        let port=self.active_port()?;
        if let Some((attempt, _)) = self.child.take() {
            self.model.observe(Event::RuntimeEnded(attempt));
        }
        if !listener_closed(port) { return Err("exited fixture listener remained active"); }
        Ok(true)
    }
    pub fn stop(&mut self) -> FixtureResult<bool> {
        self.poll_exit()?;
        let port=self.active_port()?;
        let Some((attempt, child)) = self.child.as_mut() else {
            return Err("no owned fixture to stop");
        };
        if self.model.presentation().phase != Phase::Stopping
            && self.model.request(Request::Stop) != Effect::Stop(*attempt)
        {
            return Err("wrong child stop identity");
        }
        let graceful = child.stop()?;
        if !listener_closed(port) { return Err("stopped fixture listener remained active"); }
        if let Some((attempt, _)) = self.child.take() {
            self.model.observe(Event::RuntimeEnded(attempt));
        }
        Ok(graceful)
    }
    pub fn crash_acceptance_child(&mut self) -> FixtureResult<()> {
        let Some((_, child)) = self.child.as_mut() else { return Err("no fixture child"); };
        child.crash_fixture()?;
        if !self.poll_exit()? { return Err("fixture crash was not observed"); }
        Ok(())
    }
}
impl Drop for FixtureSession {
    fn drop(&mut self) {
        // Stop the owned child before the workspace/origin fields are dropped.
        if self.child.is_some() {
            let _ = self.stop();
            self.child.take();
        }
    }
}

pub fn run_isolated_acceptance() -> FixtureResult<()> {
    let mut session = FixtureSession::new()?;
    println!("WEAVE_RUST_CORE_ARTIFACT_OK exact-extracted-digest");
    if session.core.validate(&session.workspace.0, &session.invalid)? {
        return Err("malformed fixture accepted");
    }
    session.start()?;
    let first = session.child.as_ref().ok_or("owned session missing")?.0;
    session.verify()?;
    session.reject_response_acceptance()?;
    if session.child.as_ref().map(|(attempt, _)| *attempt) != Some(first) {
        return Err("negative response replaced the live owned child");
    }
    session.verify()?;
    if session.child.as_ref().map(|(attempt, _)| *attempt) != Some(first)
        || session.presentation().phase != Phase::Verified
    {
        return Err("ordinary recheck did not recover the same owned child");
    }
    println!("WEAVE_RUST_CORE_RESPONSE_RECOVERY_OK actual-http503 same-owned-child recheck-verified");
    session.reject_invalid_candidate()?;
    println!("WEAVE_RUST_CORE_SESSION_OK ready-unverified actual-loopback verified invalid-candidate-preserved");
    let first_port=session.active_port()?;
    session.select_profile(LocalTestProfile::B)?;
    if session.presentation().selected != Some(LocalTestProfile::B.id())
        || session.presentation().active.is_some() || !listener_closed(first_port)
    {
        return Err("switch failed to retire original owned listener before selecting B");
    }
    session.start()?;
    if session.presentation().active != Some(LocalTestProfile::B.id())
        || session.active_port()? == first_port
        || session.child.as_ref().map(|(attempt, _)| *attempt) == Some(first)
    {
        return Err("selected B did not receive a distinct actual child and listener");
    }
    session.verify()?;
    println!("WEAVE_RUST_CORE_PROFILE_SWITCH_OK fixed-candidate-validated old-listener-closed new-profile-child-verified");
    let graceful = session.stop()?;
    if session.presentation().phase != Phase::Idle {
        return Err("stopped model remained active");
    }
    println!("WEAVE_RUST_CORE_STOP_OK graceful={graceful} child-reaped listener-closed");
    session.start()?;
    let second = session.child.as_ref().ok_or("restarted session missing")?.0;
    if second == first { return Err("attempt identity reused"); }
    session.model.observe(Event::RuntimeEnded(first));
    if session.presentation().phase != Phase::ReadyUnverified { return Err("stale prior attempt changed state"); }
    session.verify()?;
    session.crash_acceptance_child()?;
    if session.presentation().phase != Phase::Failed {
        return Err("actual owned crash did not fail closed");
    }
    println!("WEAVE_RUST_CORE_RESTART_CRASH_OK stale-ignored restarted verified real-child-exit failed");
    Ok(())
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
