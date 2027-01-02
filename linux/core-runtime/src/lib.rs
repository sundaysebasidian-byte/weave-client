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
    sync::{Arc, atomic::{AtomicBool, AtomicU8, AtomicUsize, Ordering}},
    thread,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use weave_linux_foundation::{Attempt, DesktopState, Effect, Event, Failure, Phase, Presentation, ProfileId, Request};

#[cfg(feature="installed-validation")]
mod relay_acceptance;

const BINARY: &str = "/fixture/mihomo";
const RESPONSE: &[u8] = b"weave-native-rust-loopback";
const REQUEST_PATH: &str = "/weave-rust-fixture";
const TIMEOUT: Duration = Duration::from_secs(8);

pub type FixtureResult<T> = std::result::Result<T, &'static str>;
type Result<T> = FixtureResult<T>;
fn fail<T>(_: T) -> &'static str { "local fixture I/O failed" }

// One cancellation/settlement lease per submitted start. Atomic transition
// decides whether cancellation was accepted before readiness publication.
const START_OPEN:u8=0;
const START_CANCELLED:u8=1;
const START_SETTLED:u8=2;
struct StartInner { state:AtomicU8, claimed:AtomicBool }
#[derive(Clone)]
pub struct StartControl(Arc<StartInner>);
impl StartControl {
    pub fn new()->Self { Self(Arc::new(StartInner{state:AtomicU8::new(START_OPEN),claimed:AtomicBool::new(false)})) }
    pub fn can_cancel(&self)->bool {self.0.state.load(Ordering::Acquire)==START_OPEN}
    pub fn request_cancel(&self)->bool {
        self.0.state.compare_exchange(START_OPEN,START_CANCELLED,Ordering::AcqRel,Ordering::Acquire).is_ok()
    }
    fn cancelled(&self)->bool {self.0.state.load(Ordering::Acquire)==START_CANCELLED}
    fn claim(&self)->bool {self.0.claimed.compare_exchange(false,true,Ordering::AcqRel,Ordering::Acquire).is_ok()}
    fn settle(&self)->bool {
        self.0.state.compare_exchange(START_OPEN,START_SETTLED,Ordering::AcqRel,Ordering::Acquire).is_ok()
    }
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum StartPolicy { Normal, HoldReadyForAcceptance }
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum StartOutcome { Ready, Cancelled }
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum RestartOutcome { Ready, CancelledBeforeRetirement, CancelledAfterRetirement }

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
    weave_linux_foundation::core_identity::for_arch(std::env::consts::ARCH)
        .map(|identity| (identity.bytes, identity.sha256))
        .ok_or("unsupported fixture architecture")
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
/// A private installed direct-profile artifact. Creation is possible only
/// through typed canonical fixture values; the write/resize/seal restrictions
/// are required before either actual core validation or runtime spawn.
#[cfg(feature="installed-validation")]
struct SealedConfig {
    file:File,
    typed:weave_linux_foundation::fixture_config::FixtureConfig,
}
#[cfg(feature="installed-validation")]
impl SealedConfig {
    fn required_seals()->nix::fcntl::SealFlag{
        use nix::fcntl::SealFlag;
        SealFlag::F_SEAL_WRITE|SealFlag::F_SEAL_GROW|SealFlag::F_SEAL_SHRINK|SealFlag::F_SEAL_SEAL
    }
    fn new(typed:weave_linux_foundation::fixture_config::FixtureConfig)->Result<Self>{
        use nix::{fcntl::{fcntl,FcntlArg},sys::memfd::{memfd_create,MFdFlags}};
        use std::os::unix::fs::PermissionsExt;
        let fd=memfd_create("weave-fixed-direct-config",MFdFlags::MFD_CLOEXEC|MFdFlags::MFD_ALLOW_SEALING)
            .map_err(|_|"sealed config creation refused")?;
        let mut file=File::from(fd);
        file.set_permissions(fs::Permissions::from_mode(0o600)).map_err(fail)?;
        let raw=typed.encode();
        if weave_linux_foundation::fixture_config::FixtureConfig::parse(raw.as_bytes())!=Ok(typed){
            return Err("sealed config canonical encoding unconfirmed");
        }
        file.write_all(raw.as_bytes()).map_err(fail)?;
        fcntl(&file,FcntlArg::F_ADD_SEALS(Self::required_seals())).map_err(|_|"sealed config restrictions refused")?;
        let result=Self{file,typed};
        result.verify(typed)?;
        Ok(result)
    }
    fn verify(&self,expected:weave_linux_foundation::fixture_config::FixtureConfig)->Result<()>{
        use nix::fcntl::{fcntl,FcntlArg,FdFlag};
        use std::os::unix::fs::{FileExt,MetadataExt};
        if self.typed!=expected{return Err("sealed config typed identity changed");}
        let required=Self::required_seals().bits();
        if fcntl(&self.file,FcntlArg::F_GET_SEALS).map_err(fail)?&required!=required
            ||fcntl(&self.file,FcntlArg::F_GETFD).map_err(fail)?&FdFlag::FD_CLOEXEC.bits()==0{
            return Err("sealed config restrictions unconfirmed");
        }
        let raw=expected.encode();
        let before=self.file.metadata().map_err(fail)?;
        if !before.is_file()||before.mode()&0o777!=0o600||before.len()!=raw.len() as u64
            ||raw.len()>weave_linux_foundation::fixture_config::MAX_FIXTURE_BYTES{
            return Err("sealed config descriptor metadata changed");
        }
        let mut actual=vec![0u8;raw.len()];
        self.file.read_exact_at(&mut actual,0).map_err(fail)?;
        if actual!=raw.as_bytes(){return Err("sealed config exact bytes changed");}
        Ok(())
    }
    fn checked_path(&self)->Result<PathBuf>{
        use std::os::{fd::AsRawFd,unix::fs::MetadataExt};
        self.verify(self.typed)?;
        let path=PathBuf::from(format!("/proc/{}/fd/{}",std::process::id(),self.file.as_raw_fd()));
        let own=self.file.metadata().map_err(fail)?;
        let visible=fs::metadata(&path).map_err(|_|"sealed config descriptor unavailable")?;
        if own.dev()!=visible.dev()||own.ino()!=visible.ino()||own.len()!=visible.len(){
            return Err("sealed config descriptor identity unconfirmed");
        }
        Ok(path)
    }
}

#[derive(Clone,Copy)]
enum ConfigInput<'a>{
    Workspace(&'a Path),
    #[cfg(feature="installed-validation")]
    Sealed(&'a SealedConfig),
}
/// Contain only the child that this owned fixture is about to exec. A
/// normal close still uses the existing graceful protocol; abrupt loss
/// of the spawning parent/thread must not leave a live listener behind.
/// No allocation/locking/logging in the post-fork pre-exec closure.
fn contain_owned_child(command:&mut Command){
    configure_parent_death(command,std::process::id() as nix::libc::pid_t);
}
fn configure_parent_death(command:&mut Command,expected:nix::libc::pid_t){
    use std::os::unix::process::CommandExt;
    use nix::libc;
    // SAFETY: after fork the closure invokes only direct kernel/libc
    // process calls and constructs numeric I/O errors. The PID check
    // closes the race where the process parent died before prctl.
    unsafe {
        command.pre_exec(move ||{
            if libc::prctl(libc::PR_SET_PDEATHSIG,libc::SIGKILL as libc::c_ulong,
                0 as libc::c_ulong,0 as libc::c_ulong,0 as libc::c_ulong)!=0{
                return Err(std::io::Error::last_os_error());
            }
            if libc::getppid()!=expected{return Err(std::io::Error::from_raw_os_error(libc::ECHILD));}
            Ok(())
        });
    }
}
struct VerifiedCore {
    _isolation: Isolation,
    #[cfg(feature="installed-validation")]
    installed:Option<weave_linux_custody_check::VerifiedInstalled>,
}
impl VerifiedCore {
    fn open(isolation: Isolation) -> Result<Self> {
        let (size, digest) = expected_binary()?;
        verify_binary(Path::new(BINARY), size, digest)?;
        Ok(Self { _isolation: isolation,
            #[cfg(feature="installed-validation")]
            installed:None,
        })
    }
    #[cfg(feature="installed-validation")]
    fn open_installed(isolation:Isolation)->Result<Self>{
        installed_test_root()?;
        let installed=weave_linux_custody_check::verify_installed()
            .map_err(|_|"installed fixed core custody unconfirmed")?;
        Ok(Self{_isolation:isolation,installed:Some(installed)})
    }
    fn revalidate(&self)->Result<()> {
        #[cfg(feature="installed-validation")]
        if let Some(handle)=&self.installed{
            handle.revalidate().map_err(|_|"installed custody changed")?;
        }
        Ok(())
    }

    fn command(&self, workspace:&Path, input:ConfigInput<'_>, test:bool)->Result<Command>{
        #[cfg(feature="installed-validation")]
        let executable=if let Some(handle)=&self.installed{
            handle.checked_descriptor_path().map_err(|_|"installed custody changed")?
        }else{PathBuf::from(BINARY)};
        #[cfg(not(feature="installed-validation"))]
        let executable=BINARY;
        let configuration=match input{
            ConfigInput::Workspace(path)=>{
                #[cfg(feature="installed-validation")]
                if self.installed.is_some(){
                    // Legacy fixed malformed and loopback relay acceptance are
                    // kept separate; selected direct-profile paths may not
                    // silently fall back to an ordinary mutable pathname.
                    if path.parent()!=Some(workspace)||!matches!(path.file_name().and_then(|n|n.to_str()),Some("invalid.yaml"|"relay.yaml")){
                        return Err("installed selected profile requires sealed configuration");
                    }
                }
                path.to_path_buf()
            }
            #[cfg(feature="installed-validation")]
            ConfigInput::Sealed(config)=>{
                if self.installed.is_none(){return Err("sealed config requires installed fixture custody");}
                let path=config.checked_path()?;
                eprintln!("WEAVE_INSTALLED_SEALED_CONFIG_COMMAND phase={} exact-seals-and-bytes",if test{"validate"}else{"start"});
                path
            }
        };
        let mut cmd=Command::new(executable);
        cmd.env_clear().env("HOME",workspace).env("PATH","/usr/bin:/bin")
            .current_dir(workspace).arg("-d").arg(workspace).arg("-f").arg(configuration)
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
        if test{cmd.arg("-t");}
        contain_owned_child(&mut cmd);
        Ok(cmd)
    }

    fn validate(&self, workspace: &Path, configuration: ConfigInput<'_>) -> Result<bool> {
        let child = self.command(workspace, configuration, true)?.spawn().map_err(fail)?;
        let mut owned = OwnedProcess::new(child);
        let status = owned.wait_bounded(TIMEOUT)?.ok_or("core validation deadline expired")?;
        self.revalidate()?;
        Ok(status.success())
    }
    fn validate_start(&self,workspace:&Path,configuration:ConfigInput<'_>,control:&StartControl)->Result<Option<bool>> {
        if control.cancelled(){return Ok(None);}
        let child=self.command(workspace,configuration,true)?.spawn().map_err(fail)?;
        let mut owned=OwnedProcess::new(child);
        let started=Instant::now();
        loop {
            if control.cancelled(){owned.stop()?;return Ok(None);}
            if let Some(status)=owned.poll()?{self.revalidate()?;return Ok(Some(status.success()));}
            if started.elapsed()>=TIMEOUT{return Err("core validation deadline expired");}
            thread::sleep(Duration::from_millis(25));
        }
    }
    fn start(&self, workspace: &Path, configuration: ConfigInput<'_>) -> Result<OwnedProcess> {
        let child = self.command(workspace, configuration, false)?.spawn().map_err(fail)?;
        Ok(OwnedProcess::new(child))
    }
}

/// Only ever signals or reaps the direct child created by this object. It
/// exposes no arbitrary PID or process-name operation.
struct OwnedProcess {
    child: Child,
    exited: Option<ExitStatus>,
    ready_inode:Option<u64>,
}
impl OwnedProcess {
    fn new(child: Child) -> Self { Self { child, exited: None, ready_inode:None } }
    fn poll(&mut self) -> Result<Option<ExitStatus>> {
        if self.exited.is_none() {
            self.exited = self.child.try_wait().map_err(fail)?;
        }
        Ok(self.exited)
    }
    /// Isolated-only Linux witness. Require the one exact loopback listener
    /// inode to be in this still-owned direct child's descriptor table.
    /// Never scan or signal unrelated processes; not a production ownership API.
    fn owned_listener(&mut self,port:u16)->Result<Option<u64>> {
        if self.poll()?.is_some(){return Err("owned runtime exited during readiness");}
        let mut listeners=loopback_listeners(&read_tcp_table("/proc/net/tcp",false)?,port,"0100007F")?;
        listeners.extend(loopback_listeners(&read_tcp_table("/proc/net/tcp6",true)?,port,"0000000000000000FFFF00000100007F")?);
        if listeners.is_empty(){return Ok(None);}
        if listeners.len()!=1{return Err("ambiguous local listener ownership");}
        let inode=listeners[0];
        let directory=fs::read_dir(format!("/proc/{}/fd",self.child.id())).map_err(fail)?;
        let needle=format!("socket:[{inode}]");
        let mut found=false;
        for (count,entry) in directory.enumerate() {
            if count>=1024{return Err("owned descriptor inspection bound exceeded");}
            let entry=entry.map_err(fail)?;
            match fs::read_link(entry.path()) {
                Ok(target) if target.as_os_str()==std::ffi::OsStr::new(&needle)=>{found=true;break;}
                Ok(_)=>{},
                Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{},
                Err(_)=>return Err("owned descriptor inspection unconfirmed"),
            }
        }
        if self.poll()?.is_some(){return Err("owned runtime exited during readiness");}
        if !found{return Err("selected local listener is not owned by direct child");}
        Ok(Some(inode))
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
// Linux kernel proc TCP tables in the already guarded network-none namespace.
// Only matching port and listening state are retained, no raw rows are logged.
const TCP_TABLE_MAX:u64=64*1024;
fn read_tcp_table(path:&str,optional:bool)->Result<String> {
    let file=match File::open(path) {
        Ok(file)=>file,
        Err(e) if optional && e.kind()==std::io::ErrorKind::NotFound=>return Ok(String::new()),
        Err(_)=>return Err("local listener table unconfirmed"),
    };
    let mut raw=String::new();
    file.take(TCP_TABLE_MAX+1).read_to_string(&mut raw).map_err(fail)?;
    if raw.len() as u64>TCP_TABLE_MAX{return Err("local listener table bound exceeded");}
    Ok(raw)
}
fn loopback_listeners(table:&str,port:u16,expected_address:&str)->Result<Vec<u64>> {
    let mut result=Vec::new();
    for line in table.lines().skip(1).filter(|line|!line.trim().is_empty()) {
        let fields:Vec<_>=line.split_whitespace().collect();
        if fields.len()<10{return Err("malformed local listener table");}
        let (address,number)=fields[1].split_once(':').ok_or("malformed local listener address")?;
        let number=u16::from_str_radix(number,16).map_err(fail)?;
        if number!=port || fields[3]!="0A"{continue;}
        if address!=expected_address{return Err("unexpected address listening on selected port");}
        let inode=fields[9].parse::<u64>().map_err(fail)?;
        if inode==0{return Err("local listener inode unconfirmed");}
        result.push(inode);
    }
    Ok(result)
}
fn require_port_free(port:u16)->Result<()> {
    match TcpListener::bind(endpoint(port)) {
        Ok(listener)=>{drop(listener);Ok(())}
        Err(e) if e.kind()==std::io::ErrorKind::AddrInUse=>Err("selected loopback port already occupied"),
        Err(_)=>Err("selected loopback port availability unconfirmed"),
    }
}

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
    let fixture=weave_linux_foundation::fixture_config::FixtureConfig::from_port(port).expect("nonzero isolated listener");
    let encoded=fixture.encode();
    assert_eq!(weave_linux_foundation::fixture_config::FixtureConfig::parse(encoded.as_bytes()),Ok(fixture));
    encoded
}

fn valid_response(bytes: &[u8]) -> bool {
    let Some(index) = bytes.windows(4).position(|w| w == b"\r\n\r\n") else { return false; };
    let header = &bytes[..index];
    let body = &bytes[index+4..];
    (header.starts_with(b"HTTP/1.0 200 ") || header.starts_with(b"HTTP/1.1 200 ")) && body == RESPONSE
}

fn observed_fixture_response(port:u16,origin:&Origin,read_timeout:Duration)->std::io::Result<bool>{
    if port==origin.port{return Ok(false);}
    let before=origin.requests();
    let result=(||->std::io::Result<bool>{
        let mut stream = TcpStream::connect_timeout(&endpoint(port).into(), Duration::from_millis(700))?;
        stream.set_read_timeout(Some(read_timeout))?;
        stream.set_write_timeout(Some(Duration::from_millis(900)))?;
        write!(stream, "GET http://127.0.0.1:{}{REQUEST_PATH} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n", origin.port, origin.port)?;
        let mut bytes = Vec::new();
        stream.take(4097).read_to_end(&mut bytes)?;
        Ok(bytes.len() <= 4096 && valid_response(&bytes))
    })();
    result.map(|valid|valid&&origin.requests()>before)
}

fn wait_ready(child:&mut OwnedProcess,port:u16,control:&StartControl,policy:StartPolicy)->Result<StartOutcome> {
    let start=Instant::now();
    let mut held=None;
    while start.elapsed()<TIMEOUT {
        if control.cancelled(){return Ok(StartOutcome::Cancelled);}
        if child.poll()?.is_some(){return Err("owned runtime exited during startup");}
        if let Some(inode)=child.owned_listener(port)? {
            if let Some(previous)=held {
                if inode!=previous{return Err("held owned listener identity changed");}
            }else if TcpStream::connect_timeout(&endpoint(port).into(),Duration::from_millis(100)).is_ok(){
                if child.owned_listener(port)?!=Some(inode){return Err("owned listener changed during readiness");}
                if policy==StartPolicy::Normal {
                    child.ready_inode=Some(inode);
                    eprintln!("WEAVE_RUST_CORE_READY_OWNER_OK direct-child-exact-loopback-listener-alive");
                    return Ok(StartOutcome::Ready);
                }
                // Only guarded network-none acceptance can use this policy.
                held=Some(inode);
                eprintln!("WEAVE_RUST_CORE_START_HELD actual-owned-child-loopback-ready-not-published");
            }
        }else if held.is_some(){return Err("held owned listener disappeared");}
        thread::sleep(Duration::from_millis(30));
    }
    if control.cancelled(){return Ok(StartOutcome::Cancelled);}
    Err("owned runtime never became locally ready")
}

fn check(model:&mut DesktopState,core:&VerifiedCore,child:&mut OwnedProcess,port:u16,origin:&Origin)->Result<()> {
    check_observed(model,core,child,port,origin,Duration::from_millis(900),false)
}
fn check_observed(model:&mut DesktopState,core:&VerifiedCore,child:&mut OwnedProcess,port:u16,origin:&Origin,
                  read_timeout:Duration,require_eof:bool)->Result<()> {
    let Effect::Check(probe)=model.request(Request::Check) else{return Err("model refused fixture check");};
    if let Err(error)=core.revalidate(){
        model.observe(Event::CheckFinished(probe,false));
        return Err(error);
    }
    // A new check first demotes any previous success. No wire probe is allowed
    // unless the exact listener inode proven at this attempt's readiness is
    // still owned by the same living direct child.
    let inode=match child.owned_listener(port) {
        Ok(Some(inode)) if child.ready_inode==Some(inode)=>inode,
        _=>{
            model.observe(Event::CheckFinished(probe,false));
            eprintln!("WEAVE_RUST_CORE_VERIFY_OWNER_REFUSED before-probe no-local-request");
            return Err("owned verification listener unconfirmed before probe");
        }
    };
    let observed=observed_fixture_response(port,origin,read_timeout);
    let response=matches!(&observed,Ok(true));
    let continuous=matches!(child.owned_listener(port),Ok(Some(after)) if after==inode);
    let custody=core.revalidate();
    let success=response&&continuous&&custody.is_ok();
    model.observe(Event::CheckFinished(probe,success));
    custody?;
    if !continuous{
        eprintln!("WEAVE_RUST_CORE_VERIFY_OWNER_REFUSED after-probe response-not-accepted");
        return Err("owned verification listener unconfirmed after probe");
    }
    eprintln!("WEAVE_RUST_CORE_VERIFY_OWNER_CONTINUITY_OK same-ready-inode-before-after");
    if require_eof&&observed.is_err(){return Err("fixed probe completion not observed");}
    if !success || model.presentation().phase!=Phase::Verified{return Err("local fixture response did not verify");}
    Ok(())
}

enum Launch { Ready(OwnedProcess), CancelledBeforeRuntime, CancelledOwnedRuntime }
fn launch(model:&mut DesktopState,core:&VerifiedCore,ws:&Path,cfg:ConfigInput<'_>,port:u16,control:&StartControl,policy:StartPolicy)
    ->Result<Option<(Attempt,OwnedProcess)>> {
    if !control.claim(){return Err("start control already used");}
    let Effect::Begin(attempt)=model.request(Request::Begin) else{return Err("model refused fixture start");};
    let result=(|| {
        if control.cancelled(){return Ok(Launch::CancelledBeforeRuntime);}
        require_port_free(port)?;
        match core.validate_start(ws,cfg,control)? {
            None=>return Ok(Launch::CancelledBeforeRuntime),
            Some(false)=>return Err("synthetic config failed validation"),
            Some(true)=>{}
        }
        if control.cancelled(){return Ok(Launch::CancelledBeforeRuntime);}
        // A check before validation is not a reservation. Check again just
        // before spawn; readiness independently proves the child-owned inode.
        require_port_free(port)?;
        let mut child=core.start(ws,cfg)?;
        let ready=wait_ready(&mut child,port,control,policy).and_then(|outcome|{
            if outcome==StartOutcome::Ready{core.revalidate()?;}
            Ok(outcome)
        });
        match ready {
            Ok(StartOutcome::Ready) if control.settle()=>Ok(Launch::Ready(child)),
            Ok(_)=>{
                child.stop()?;
                if child.poll()?.is_none() || !listener_closed(port){return Err("cancelled owned runtime cleanup unconfirmed");}
                Ok(Launch::CancelledOwnedRuntime)
            }
            Err(error)=>{
                child.stop()?;
                if !listener_closed(port){return Err("failed owned runtime cleanup unconfirmed");}
                Err(error)
            }
        }
    })();
    match result {
        Ok(Launch::Ready(child))=>{
            model.observe(Event::RuntimeReady(attempt));
            if model.presentation().phase!=Phase::ReadyUnverified{return Err("readiness wrongly represented as verification");}
            Ok(Some((attempt,child)))
        }
        Ok(cancelled @ (Launch::CancelledBeforeRuntime|Launch::CancelledOwnedRuntime))=>{
            if model.request(Request::Stop)!=Effect::Stop(attempt){return Err("wrong cancellation attempt");}
            let owned=matches!(cancelled,Launch::CancelledOwnedRuntime);
            model.observe(if owned {Event::RuntimeEnded(attempt)}else{Event::StartFailed(attempt)});
            let view=model.presentation();
            if view.phase!=Phase::Idle || view.active.is_some() || view.failure.is_some(){
                return Err("cancelled start did not settle idle");
            }
            eprintln!("WEAVE_RUST_CORE_START_CANCEL_OK owned-runtime-cleaned={owned} no-ready-published");
            Ok(None)
        }
        Err(error)=>{
            control.settle();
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
    #[cfg(feature="installed-validation")]
    sealed:Option<SealedConfig>,
}
impl FixedProfile{
    fn input(&self)->ConfigInput<'_>{
        #[cfg(feature="installed-validation")]
        if let Some(sealed)=&self.sealed{return ConfigInput::Sealed(sealed);}
        ConfigInput::Workspace(&self.configuration)
    }
}

pub struct FixtureSession {
    child: Option<(Attempt, OwnedProcess)>,
    model: DesktopState,
    core: VerifiedCore,
    workspace: Workspace,
    origin: Origin,
    profiles: [FixedProfile; 2],
    invalid: PathBuf,
    #[cfg(feature="installed-validation")]
    installed_saved:Option<(weave_linux_foundation::local_workspace::TemplateStore,weave_linux_foundation::local_workspace::TemplateSnapshot)>,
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
        let profiles = [FixedProfile { port: a, configuration: config_a, #[cfg(feature="installed-validation")] sealed:None },
                        FixedProfile { port: b, configuration: config_b, #[cfg(feature="installed-validation")] sealed:None }];
        Ok(Self { child: None, model, core, workspace, origin, profiles, invalid,
            #[cfg(feature="installed-validation")]
            installed_saved:None,
        })
    }
    #[cfg(feature="installed-validation")]
    fn new_installed()->Result<(Self,weave_linux_foundation::local_workspace::TemplateStore,weave_linux_foundation::local_workspace::TemplateSnapshot)>{
        Self::new_installed_in(Workspace::create()?)
    }
    #[cfg(feature="installed-validation")]
    fn new_installed_in(workspace:Workspace)->Result<(Self,weave_linux_foundation::local_workspace::TemplateStore,weave_linux_foundation::local_workspace::TemplateSnapshot)>{
        use weave_linux_foundation::{fixture_config::FixtureConfig,local_workspace::{TemplateMutation,TemplateStore}};
        let core=VerifiedCore::open_installed(Isolation::verify()?)?;
        let store=TemplateStore::new(workspace.0.join("template-data")).map_err(fail)?;
        let empty=store.load().map_err(fail)?;
        let a=FixtureConfig::from_port(42424).map_err(fail)?;
        let b=FixtureConfig::from_port(42425).map_err(fail)?;
        let first=store.mutate(&empty,TemplateMutation::Save(a)).map_err(fail)?;
        let saved=store.mutate(&first,TemplateMutation::Save(b)).map_err(fail)?;
        let reviewed_a=store.reviewed_template(&saved,a.port()).map_err(fail)?;
        let reviewed_b=store.reviewed_template(&saved,b.port()).map_err(fail)?;
        require_port_free(reviewed_a.port())?;require_port_free(reviewed_b.port())?;
        let mut origin=Origin::new()?;
        while origin.port==reviewed_a.port()||origin.port==reviewed_b.port(){drop(origin);origin=Origin::new()?;}
        let config_a=workspace.0.join("fixture-a.yaml");
        let config_b=workspace.0.join("fixture-b.yaml");
        let invalid=workspace.0.join("invalid.yaml");
        installed_private_write(&config_a,reviewed_a.encode().as_bytes())?;
        installed_private_write(&config_b,reviewed_b.encode().as_bytes())?;
        installed_private_write(&invalid,b"synthetic-invalid: [unterminated\n")?;
        let mut model=DesktopState::new();
        model.request(Request::Select(Some(LocalTestProfile::A.id())));
        let profiles=[FixedProfile{port:reviewed_a.port(),configuration:config_a,sealed:Some(SealedConfig::new(reviewed_a)?)},
            FixedProfile{port:reviewed_b.port(),configuration:config_b,sealed:Some(SealedConfig::new(reviewed_b)?)}];
        Ok((Self{child:None,model,core,workspace,origin,profiles,invalid,installed_saved:Some((store.clone(),saved.clone()))},store,saved))
    }
    /// Explicit private installed GTK acceptance only; constructor retains
    /// the exact two synthetic saved templates and their fixed descriptor.
    #[cfg(feature="installed-validation")]
    pub fn new_installed_for_acceptance()->FixtureResult<Self>{
        let (session,_,_)=Self::new_installed()?;
        session.revalidate_installed_saved()?;
        Ok(session)
    }
    fn revalidate_installed_saved(&self)->Result<()> {
        #[cfg(feature="installed-validation")]
        if let Some((store,snapshot))=&self.installed_saved{
            for profile in &self.profiles{
                let exact=store.reviewed_template(snapshot,profile.port).map_err(|_|"installed saved template changed")?;
                profile.sealed.as_ref().ok_or("installed sealed configuration absent")?.verify(exact)?;
                // Private workspace generated from the typed saved value only.
                // Refuse a changed candidate before even local execution.
                use std::os::unix::fs::{MetadataExt,OpenOptionsExt};
                let encoded=exact.encode();
                let before=fs::symlink_metadata(&profile.configuration).map_err(fail)?;
                if !before.is_file()||before.uid()!=10001||before.mode()&0o077!=0||before.nlink()!=1
                    ||before.len()!=encoded.len() as u64{return Err("installed saved template artifact changed");}
                let file=fs::OpenOptions::new().read(true)
                    .custom_flags(nix::libc::O_NOFOLLOW|nix::libc::O_NONBLOCK|nix::libc::O_CLOEXEC)
                    .open(&profile.configuration).map_err(fail)?;
                let opened=file.metadata().map_err(fail)?;
                let same=|a:&fs::Metadata,b:&fs::Metadata|{
                    a.dev()==b.dev()&&a.ino()==b.ino()&&a.mode()==b.mode()&&a.uid()==b.uid()
                        &&a.nlink()==b.nlink()&&a.len()==b.len()&&a.mtime()==b.mtime()&&a.mtime_nsec()==b.mtime_nsec()
                        &&a.ctime()==b.ctime()&&a.ctime_nsec()==b.ctime_nsec()
                };
                let mut raw=Vec::new();
                (&file).take((weave_linux_foundation::fixture_config::MAX_FIXTURE_BYTES+1) as u64).read_to_end(&mut raw).map_err(fail)?;
                let final_fd=file.metadata().map_err(fail)?;
                let final_path=fs::symlink_metadata(&profile.configuration).map_err(fail)?;
                if !same(&before,&opened)||!same(&opened,&final_fd)||!same(&final_fd,&final_path)
                    ||raw!=encoded.as_bytes(){return Err("installed saved template artifact changed");}
            }
        }
        Ok(())
    }
    #[cfg(feature="installed-validation")]
    pub fn confirm_installed_fixture_cleanup(&self)->FixtureResult<()> {
        if self.installed_saved.is_none(){return Err("installed fixture not selected");}
        self.revalidate_installed_saved()?;
        if self.child.is_some()||self.model.presentation().active.is_some(){
            return Err("installed owned child remained active");
        }
        self.core.revalidate()?;
        for profile in &self.profiles { require_port_free(profile.port)?; }
        Ok(())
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
        self.revalidate_installed_saved()?;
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
        if !self.core.validate(&self.workspace.0, fixed.input())? {
            return Err("fixed candidate configuration failed validation");
        }
        self.revalidate_installed_saved()?;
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

    pub fn start(&mut self)->FixtureResult<()> {
        match self.start_cancellable(&StartControl::new(),StartPolicy::Normal)? {
            StartOutcome::Ready=>Ok(()),
            StartOutcome::Cancelled=>Err("unexpected cancellation of ordinary fixture start"),
        }
    }
    pub fn start_cancellable(&mut self,control:&StartControl,policy:StartPolicy)->FixtureResult<StartOutcome> {
        self.poll_exit()?;
        self.revalidate_installed_saved()?;
        if self.child.is_some(){return Err("owned fixture already active");}
        let fixed=&self.profiles[self.selected_profile()?.index()];
        match launch(&mut self.model,&self.core,&self.workspace.0,fixed.input(),fixed.port,control,policy)? {
            Some((attempt,mut child))=>{
                if let Err(error)=self.revalidate_installed_saved(){
                    if self.model.request(Request::Stop)!=Effect::Stop(attempt){return Err("installed saved template retirement identity changed");}
                    child.stop()?;
                    if !listener_closed(fixed.port){return Err("changed template listener remained active");}
                    self.model.observe(Event::RuntimeEnded(attempt));
                    return Err(error);
                }
                self.child=Some((attempt,child));Ok(StartOutcome::Ready)
            }
            None=>Ok(StartOutcome::Cancelled),
        }
    }

    /// Explicit same-selected restart of our own isolated child. Recheck the
    /// admitted fixed configuration before retiring anything. An accepted
    /// cancellation observed before retirement preserves the previous attempt;
    /// after the retirement checkpoint cancellation leaves idle, with no stale verified publication.
    pub fn restart_cancellable(&mut self,control:&StartControl,policy:StartPolicy)->FixtureResult<RestartOutcome>{
        self.poll_exit()?;
        let view=self.presentation();
        let selected=self.selected_profile()?;
        let old=self.child.as_ref().ok_or("no owned fixture to restart")?.0;
        if view.active!=Some(selected.id())||!matches!(view.phase,Phase::Verified|Phase::ReadyUnverified)
            ||control.0.claimed.load(Ordering::Acquire)||!(control.can_cancel()||control.cancelled()){
            return Err("restart identity or cancellation lease unconfirmed");
        }
        if control.cancelled(){
            if !control.claim(){return Err("restart control already used");}
            return Ok(RestartOutcome::CancelledBeforeRetirement);
        }
        // The same underlying saved/custody identities must still be valid;
        // lost custody or changed saved binding cannot leave a claimed-valid
        // installed session alive, just as the ordinary Verify path retires it.
        if self.revalidate_installed_saved().is_err()||self.core.revalidate().is_err(){
            self.stop()?;return Err("restart identity changed; owned child retired");
        }
        let fixed=&self.profiles[selected.index()];
        let validated=self.core.validate_start(&self.workspace.0,fixed.input(),control);
        // Check custody even when the validation worker returns an error.
        // A changed identity must not preserve a misleading active view.
        if self.revalidate_installed_saved().is_err()||self.core.revalidate().is_err(){
            self.stop()?;return Err("restart identity changed during preflight; owned child retired");
        }
        if self.poll_exit()?{return Err("old session ended during restart preflight");}
        match validated?{
            Some(true)=>{},
            Some(false)=>return Err("same selected restart preflight refused"),
            None=>{
                if !control.claim(){return Err("restart control already used");}
                return Ok(RestartOutcome::CancelledBeforeRetirement);
            }
        }
        if control.cancelled(){
            if !control.claim(){return Err("restart control already used");}
            return Ok(RestartOutcome::CancelledBeforeRetirement);
        }
        // The existing owned-only stop waits/reaps and confirms listener
        // closure; no other process is signalled or treated as a session.
        self.stop()?;
        let retired=self.presentation();
        if self.child.is_some()||retired.active.is_some()||retired.selected!=Some(selected.id())||retired.phase!=Phase::Idle{
            return Err("old session retirement unconfirmed");
        }
        eprintln!("WEAVE_RUST_CORE_SAME_RESTART_RETIRED old-attempt={old:?} exact-listener-closed");
        match self.start_cancellable(control,policy)?{
            StartOutcome::Ready=>{
                let next=self.child.as_ref().ok_or("restarted owned child absent")?.0;
                let active=self.presentation();
                if next==old||active.selected!=Some(selected.id())||active.active!=Some(selected.id())||active.phase!=Phase::ReadyUnverified{
                    return Err("restart did not establish a new unverified attempt");
                }
                eprintln!("WEAVE_RUST_CORE_SAME_RESTART_READY old={old:?} new={next:?} no-inherited-verification");
                Ok(RestartOutcome::Ready)
            }
            StartOutcome::Cancelled=>{
                let view=self.presentation();
                if self.child.is_some()||view.active.is_some()||view.phase!=Phase::Idle||view.selected!=Some(selected.id()){
                    return Err("cancelled restart did not settle idle");
                }
                eprintln!("WEAVE_RUST_CORE_SAME_RESTART_CANCELLED old-retired new-owned-child-absent");
                Ok(RestartOutcome::CancelledAfterRetirement)
            }
        }
    }

    /// Guarded, fixed-purpose adverse fixture: intentionally occupy selected
    /// loopback port with this independent inert listener. Startup must fail
    /// before validation/runtime spawn and leave the listener able to accept.
    pub fn reject_port_collision_acceptance(&mut self)->FixtureResult<()> {
        self.poll_exit()?;
        if self.child.is_some() || !self.model.presentation().can_begin{return Err("collision requires inactive fixture");}
        let port=self.profiles[self.selected_profile()?.index()].port;
        let blocker=TcpListener::bind(endpoint(port)).map_err(fail)?;
        blocker.set_nonblocking(true).map_err(fail)?;
        if self.start_cancellable(&StartControl::new(),StartPolicy::Normal)!=Err("selected loopback port already occupied")
            || self.child.is_some() || self.model.presentation().phase!=Phase::Failed
            || self.model.presentation().failure!=Some(Failure::StartFailed)
        {return Err("occupied selected port did not refuse startup");}
        let client=TcpStream::connect_timeout(&endpoint(port).into(),Duration::from_millis(250)).map_err(fail)?;
        let deadline=Instant::now();
        let peer=loop {
            match blocker.accept() {
                Ok((peer,address)) if address.ip().is_loopback()=>break peer,
                Ok(_)=>return Err("unexpected inert listener peer"),
                Err(e) if e.kind()==std::io::ErrorKind::WouldBlock && deadline.elapsed()<Duration::from_millis(500)=>{
                    thread::sleep(Duration::from_millis(10));
                }
                Err(_)=>return Err("inert listener acceptance unconfirmed"),
            }
        };
        drop(peer);drop(client);drop(blocker);
        if !listener_closed(port){return Err("inert listener did not retire");}
        eprintln!("WEAVE_RUST_CORE_PORT_COLLISION_OK refused-before-validation-spawn inert-listener-accepted retired");
        Ok(())
    }
    pub fn verify(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.revalidate_installed_saved().is_err(){
            if self.child.is_some(){self.stop()?;}
            return Err("installed saved template changed; owned child retired");
        }
        let port=self.active_port()?;
        let result={
            let (_,child)=self.child.as_mut().ok_or("no owned fixture session")?;
            check(&mut self.model,&self.core,child,port,&self.origin)
        };
        if self.poll_exit()? {return Err("owned child ended during verification");}
        if self.core.revalidate().is_err(){
            self.stop()?;
            return Err("installed custody changed; owned child retired");
        }
        if self.revalidate_installed_saved().is_err(){
            self.stop()?;
            return Err("installed saved template changed; owned child retired");
        }
        result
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
        let result=match self.child.as_mut(){
            Some((_,child))=>check(&mut self.model,&self.core,child,port,&self.origin),
            None=>Err("no live fixture to preserve"),
        };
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
    /// Guarded acceptance only: a separate inert loopback listener is alive,
    /// but not owned by the already verified direct child. Exercise the same
    /// verification gate; no local request may reach that listener.
    pub fn reject_unowned_probe_acceptance(&mut self)->FixtureResult<()> {
        self.poll_exit()?;
        let attempt=self.child.as_ref().ok_or("no owned fixture")?.0;
        if self.model.presentation().phase!=Phase::Verified{return Err("ownership test requires verified fixture");}
        let inert=TcpListener::bind(endpoint(0)).map_err(fail)?;
        let foreign_port=inert.local_addr().map_err(fail)?.port();
        inert.set_nonblocking(true).map_err(fail)?;
        let active_port=self.active_port()?;
        if foreign_port==active_port || foreign_port==self.origin.port{return Err("inert listener not distinct");}
        let requests=self.origin.requests();
        let result={
            let (_,child)=self.child.as_mut().ok_or("no owned fixture")?;
            check(&mut self.model,&self.core,child,foreign_port,&self.origin)
        };
        if result!=Err("owned verification listener unconfirmed before probe")
            || self.origin.requests()!=requests
            || !matches!(inert.accept(),Err(e) if e.kind()==std::io::ErrorKind::WouldBlock)
            || self.poll_exit()? || self.child.as_ref().map(|(id,_)|*id)!=Some(attempt)
        {return Err("unowned verification refusal did not preserve exact no-wire attempt");}
        let view=self.model.presentation();
        if view.phase!=Phase::ReadyUnverified || view.failure!=Some(Failure::CheckFailed)
            || !view.can_check || !view.can_stop || view.can_begin
        {return Err("unowned listener did not demote existing verification");}
        if inert.local_addr().map_err(fail)?.port()!=foreign_port{return Err("inert listener identity changed");}
        drop(inert);
        require_port_free(foreign_port)?; // No connection attempt to the inert port, even after retirement.
        eprintln!("WEAVE_RUST_CORE_VERIFY_UNOWNED_OK actual-inert-listener-no-probe same-owned-child unconfirmed");
        Ok(())
    }
    pub fn reject_invalid_candidate(&mut self) -> FixtureResult<()> {
        self.poll_exit()?;
        if self.child.is_none() { return Err("no live fixture to preserve"); }
        if self.core.validate(&self.workspace.0, ConfigInput::Workspace(&self.invalid))? {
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
    run_session_acceptance(&mut session)
}
fn run_session_acceptance(session:&mut FixtureSession)->FixtureResult<()> {
    if session.core.validate(&session.workspace.0, ConfigInput::Workspace(&session.invalid))? {
        return Err("malformed fixture accepted");
    }
    let cancelled=StartControl::new();
    if !cancelled.request_cancel() || session.start_cancellable(&cancelled,StartPolicy::Normal)?!=StartOutcome::Cancelled
        || session.child.is_some() || session.presentation().phase!=Phase::Idle
        || session.start_cancellable(&cancelled,StartPolicy::Normal).is_ok() {
        return Err("pre-start cancellation or lease reuse violated ownership");
    }
    println!("WEAVE_RUST_CORE_PRESTART_CANCEL_OK no-child idle single-use-lease");
    session.start()?;
    let first = session.child.as_ref().ok_or("owned session missing")?.0;
    session.verify()?;
    session.reject_unowned_probe_acceptance()?;
    session.verify()?;
    if session.child.as_ref().map(|(attempt,_)|*attempt)!=Some(first){return Err("ownership refusal replaced active child");}
    println!("WEAVE_RUST_CORE_VERIFY_UNOWNED_RECOVERY_OK exact-same-child-reverified");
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
    let cancel_restart=StartControl::new();
    if !cancel_restart.request_cancel()
        ||session.restart_cancellable(&cancel_restart,StartPolicy::Normal)?!=RestartOutcome::CancelledBeforeRetirement
        ||session.child.as_ref().map(|(attempt,_)|*attempt)!=Some(first)
        ||session.presentation().phase!=Phase::Verified
        ||session.restart_cancellable(&cancel_restart,StartPolicy::Normal).is_ok(){
        return Err("pre-retirement cancellation changed previous attempt or reused lease");
    }
    println!("WEAVE_RUST_CORE_SAME_RESTART_PRE_CANCEL_OK verified-old-child-preserved single-use-lease");
    if session.restart_cancellable(&StartControl::new(),StartPolicy::Normal)?!=RestartOutcome::Ready{
        return Err("same selected ordinary restart failed");
    }
    let restarted=session.child.as_ref().ok_or("restarted owned child missing")?.0;
    if restarted==first||session.presentation().phase!=Phase::ReadyUnverified{
        return Err("same selected restart inherited old identity or verification");
    }
    session.model.observe(Event::RuntimeEnded(first));
    if session.presentation().phase!=Phase::ReadyUnverified{return Err("stale retirement changed new attempt");}
    session.verify()?;
    println!("WEAVE_RUST_CORE_SAME_RESTART_VERIFIED actual-new-child explicit-response stale-old-ignored");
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
        || session.child.as_ref().map(|(attempt, _)| *attempt) == Some(restarted)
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
    session.reject_port_collision_acceptance()?;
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

// Separate private installed-component validation acceptance. Ordinary core
// fixture and default desktop cannot compile or invoke this feature.
#[cfg(feature="installed-validation")]
fn installed_test_root()->Result<PathBuf> {
    use std::os::unix::fs::MetadataExt;
    let root=PathBuf::from(std::env::var_os("WEAVE_SMOKE_ROOT").ok_or("missing private validation root")?);
    if root.parent()!=Some(Path::new("/tmp")) || !root.file_name().and_then(|n|n.to_str()).is_some_and(|n|n.starts_with("weave-linux-smoke.")){
        return Err("private validation root not admitted");
    }
    let info=fs::symlink_metadata(&root).map_err(fail)?;
    if !info.is_dir()||info.uid()!=10001||info.mode()&0o077!=0 {return Err("private validation root unsafe");}
    let marker=root.join("test-only");
    let info=fs::symlink_metadata(&marker).map_err(fail)?;
    if !info.is_file()||info.uid()!=10001||info.nlink()!=1||info.mode()&0o077!=0||info.len()>64{
        return Err("private validation marker unsafe");
    }
    if fs::read(&marker).map_err(fail)?!=b"WEAVE_LINUX_SYNTHETIC_TEST_ONLY\n" {
        return Err("private validation marker missing");
    }
    Ok(root)
}
#[cfg(feature="installed-validation")]
fn installed_private_write(path:&Path,bytes:&[u8])->Result<()> {
    use std::{fs::OpenOptions,os::unix::fs::OpenOptionsExt};
    let mut file=OpenOptions::new().write(true).create_new(true).mode(0o600).open(path).map_err(fail)?;
    file.write_all(bytes).map_err(fail)
}
#[cfg(feature="installed-validation")]
fn validate_installed_descriptor(handle:&weave_linux_custody_check::VerifiedInstalled,workspace:&Path,configuration:&Path)
    ->Result<bool> {
    // No caller-controlled executable or command line; this private adapter
    // takes only its own bounded canonical and fixed malformed fixture files.
    if configuration.parent()!=Some(workspace)
        || !matches!(configuration.file_name().and_then(|n|n.to_str()),Some("validated.yaml"|"invalid.yaml"))
    {return Err("installed validation input outside private fixture");}
    let descriptor=handle.checked_descriptor_path().map_err(|_|"installed custody changed before validation")?;
    let mut command=Command::new(descriptor);
    command.env_clear().env("HOME",workspace).env("PATH","/usr/bin:/bin")
        .current_dir(workspace).arg("-d").arg(workspace).arg("-f").arg(configuration).arg("-t")
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    contain_owned_child(&mut command);
    // The checked descriptor remains live in handle throughout spawn/wait.
    // No fallback execution by installed pathname is permitted.
    let child=command.spawn().map_err(|_|"verified descriptor execution refused")?;
    let mut owned=OwnedProcess::new(child);
    let status=owned.wait_bounded(TIMEOUT)?.ok_or("installed validation deadline expired")?;
    handle.revalidate().map_err(|_|"installed custody changed during validation")?;
    Ok(status.success())
}
#[cfg(feature="installed-validation")]
fn private_death_file(path:&Path)->Result<String>{
    use std::os::unix::fs::{MetadataExt,OpenOptionsExt};
    let before=fs::symlink_metadata(path).map_err(fail)?;
    if !before.is_file()||before.uid()!=10001||before.mode()&0o077!=0||before.nlink()!=1||before.len()>64{
        return Err("parent-death receipt custody unconfirmed");
    }
    let file=fs::OpenOptions::new().read(true)
        .custom_flags(nix::libc::O_NOFOLLOW|nix::libc::O_NONBLOCK|nix::libc::O_CLOEXEC)
        .open(path).map_err(fail)?;
    let opened=file.metadata().map_err(fail)?;
    let same=|a:&fs::Metadata,b:&fs::Metadata|a.dev()==b.dev()&&a.ino()==b.ino()
        &&a.mode()==b.mode()&&a.uid()==b.uid()&&a.nlink()==b.nlink()&&a.len()==b.len()
        &&a.mtime()==b.mtime()&&a.mtime_nsec()==b.mtime_nsec()&&a.ctime()==b.ctime()&&a.ctime_nsec()==b.ctime_nsec();
    if !same(&before,&opened){return Err("parent-death receipt descriptor changed");}
    let mut content=String::new();(&file).take(65).read_to_string(&mut content).map_err(fail)?;
    let after=file.metadata().map_err(fail)?;
    let path_after=fs::symlink_metadata(path).map_err(fail)?;
    if !same(&opened,&after)||!same(&after,&path_after)||content.len() as u64!=after.len(){
        return Err("parent-death receipt changed during read");
    }
    Ok(content)
}
#[cfg(feature="installed-validation")]
fn parent_death_held(root:&Path)->Result<()>{
    let permit=private_death_file(&root.join("installed-parent-death-permit"))?;
    if permit!=format!("{}\n",nix::unistd::getppid().as_raw()){
        return Err("parent-death supervisor identity unconfirmed");
    }
    let workspace=root.join("installed-parent-death-workspace");
    fs::DirBuilder::new().mode(0o700).create(&workspace).map_err(fail)?;
    let (mut session,_,_)=FixtureSession::new_installed_in(Workspace(workspace))?;
    session.start()?;session.verify()?;
    let child=session.child.as_ref().ok_or("parent-death held owned core absent")?.1.child.id();
    installed_private_write(&root.join("installed-parent-death-receipt"),
        format!("{} {}\n",std::process::id(),child).as_bytes())?;
    eprintln!("WEAVE_INSTALLED_PARENT_DEATH_HELD actual-verified-own-child");
    let started=Instant::now();
    while started.elapsed()<Duration::from_secs(20){
        if session.poll_exit()?{return Err("held owned core exited before parent loss");}
        thread::sleep(Duration::from_millis(50));
    }
    session.stop()?;
    Err("parent-death supervisor failed to retire its held parent")
}
#[cfg(feature="installed-validation")]
fn parent_death_acceptance(root:&Path)->Result<()>{
    use nix::sys::{prctl::{set_child_subreaper,get_child_subreaper},wait::{waitpid,WaitPidFlag,WaitStatus}};
    use std::os::unix::{fs::MetadataExt,process::ExitStatusExt};
    if std::env::current_exe().map_err(fail)?!=Path::new("/fixture/installed-validation-check"){
        return Err("parent-death supervisor executable not admitted");
    }
    set_child_subreaper(true).map_err(|_|"private subreaper not available")?;
    if !get_child_subreaper().map_err(fail)?{return Err("private subreaper unconfirmed");}
    let permit=root.join("installed-parent-death-permit");
    let receipt=root.join("installed-parent-death-receipt");
    let workspace=root.join("installed-parent-death-workspace");
    if fs::symlink_metadata(&receipt).is_ok()||fs::symlink_metadata(&workspace).is_ok(){
        return Err("parent-death fixture paths already present");
    }
    // Real negative control for the post-fork identity guard. This is
    // deliberately not an attempt to claim the exact death interleaving:
    // the impossible expected parent must refuse before any exec.
    let mut impossible=Command::new("/fixture/installed-validation-check");
    impossible.env_clear().arg("parent-death-held")
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    configure_parent_death(&mut impossible,0);
    match impossible.spawn(){
        Err(error) if error.raw_os_error()==Some(nix::libc::ECHILD)=>{},
        Ok(child)=>{let mut child=OwnedProcess::new(child);child.stop()?;return Err("wrong-parent pre-exec guard failed");}
        Err(_)=>return Err("wrong-parent pre-exec guard result unconfirmed"),
    }
    println!("WEAVE_INSTALLED_PARENT_DEATH_PREEXEC_GUARD_OK wrong-parent-refused-before-exec");
    installed_private_write(&permit,format!("{}\n",std::process::id()).as_bytes())?;
    let mut command=Command::new("/fixture/installed-validation-check");
    command.env_clear().env("HOME",root.join("home")).env("XDG_CONFIG_HOME",root.join("config"))
        .env("WEAVE_SMOKE_ROOT",root).env("PATH","/usr/bin:/bin")
        .current_dir(root).arg("parent-death-held")
        .stdin(Stdio::null()).stdout(Stdio::inherit()).stderr(Stdio::inherit());
    contain_owned_child(&mut command);
    let mut parent=OwnedProcess::new(command.spawn().map_err(fail)?);
    let expected=parent.child.id();
    let started=Instant::now();
    let raw=loop{
        if parent.poll()?.is_some(){return Err("owned held parent exited before receipt");}
        if fs::symlink_metadata(&receipt).is_ok(){
            if let Ok(value)=private_death_file(&receipt){
                if value.ends_with('\n'){break value;}
            }
        }
        if started.elapsed()>=TIMEOUT{return Err("owned held parent readiness deadline expired");}
        thread::sleep(Duration::from_millis(25));
    };
    let fields=raw.trim_end().split(' ').collect::<Vec<_>>();
    if fields.len()!=2||fields[0].parse::<u32>().ok()!=Some(expected){
        return Err("owned held parent receipt identity unconfirmed");
    }
    let child=fields[1].parse::<i32>().map_err(fail)?;
    if child<=1||child as u32==expected{return Err("held core PID invalid");}
    let status=fs::read_to_string(format!("/proc/{child}/status")).map_err(fail)?;
    if status.lines().find_map(|line|line.strip_prefix("PPid:").and_then(|v|v.trim().parse::<u32>().ok()))!=Some(expected){
        return Err("held core not direct child of exact owned parent");
    }
    // Only the original Child handle is killed. The adopted core must
    // receive its own kernel parent-death signal, not one from this test.
    parent.crash_fixture()?;
    if parent.exited.and_then(|status|status.signal())!=Some(nix::libc::SIGKILL){
        return Err("owned parent abrupt signal unconfirmed");
    }
    let descendant=Pid::from_raw(child);
    let started=Instant::now();
    loop{
        match waitpid(descendant,Some(WaitPidFlag::WNOHANG)).map_err(fail)?{
            WaitStatus::Signaled(id,Signal::SIGKILL,_) if id==descendant=>break,
            WaitStatus::StillAlive if started.elapsed()<TIMEOUT=>thread::sleep(Duration::from_millis(25)),
            WaitStatus::StillAlive=>{
                // Failure cleanup only: waitpid proved this is our still
                // unreaped adopted descendant, so its PID cannot be reused.
                kill(descendant,Signal::SIGKILL).map_err(fail)?;
                let _=waitpid(descendant,None).map_err(fail)?;
                return Err("kernel parent-death child retirement deadline expired");
            }
            _=>return Err("owned orphan did not report expected parent-death signal"),
        }
    }
    require_port_free(42424)?;require_port_free(42425)?;
    if !listener_closed(42424)||!listener_closed(42425){return Err("orphan listener remained");}
    let info=fs::symlink_metadata(&workspace).map_err(fail)?;
    if !info.is_dir()||info.uid()!=10001||info.mode()&0o077!=0{return Err("crash workspace custody unconfirmed");}
    fs::remove_dir_all(&workspace).map_err(fail)?;
    fs::remove_file(&receipt).map_err(fail)?;fs::remove_file(&permit).map_err(fail)?;
    println!("WEAVE_INSTALLED_PARENT_DEATH_NATIVE_GREEN exact-parent-sigkill kernel-child-sigkill subreaper-reaped both-ports-free fixture-workspace-cleaned");
    Ok(())
}
#[cfg(feature="installed-validation")]
pub fn run_installed_validation_acceptance(mode:&str)->FixtureResult<()> {
    use weave_linux_custody_check::{State,verify_installed};
    use weave_linux_foundation::{fixture_config::FixtureConfig,local_workspace::{TemplateStore,TemplateMutation}};
    use std::os::unix::fs::MetadataExt;
    let _isolation=Isolation::verify()?;
    let root=installed_test_root()?;
    if mode=="relay"{return relay_acceptance::run();}
    if mode=="parent-death"{return parent_death_acceptance(&root);}
    if mode=="parent-death-held"{return parent_death_held(&root);}
    if mode=="lifecycle"{
        let (mut session,store,saved)=FixtureSession::new_installed()?;
        println!("WEAVE_INSTALLED_LIFECYCLE_SOURCE_OK exact-saved-two-typed-profiles descriptor-custody");
        // Deliberately adverse checks on this owned, anonymous, synthetic
        // artifact only. No arbitrary file or process input is accepted.
        let mut descriptor_paths=Vec::new();
        {
            use std::os::unix::fs::FileExt;
            use nix::fcntl::{fcntl,FcntlArg};
            for profile in &session.profiles{
                let sealed=profile.sealed.as_ref().ok_or("installed sealed configuration absent")?;
                let config=store.reviewed_template(&saved,profile.port).map_err(fail)?;
                sealed.verify(config)?;
                let len=sealed.file.metadata().map_err(fail)?.len();
                let denied=|e:std::io::Result<()>|e.err().and_then(|e|e.raw_os_error())==Some(nix::libc::EPERM);
                if sealed.file.write_at(b"x",0).err().and_then(|e|e.raw_os_error())!=Some(nix::libc::EPERM)
                    ||!denied(sealed.file.set_len(0))||!denied(sealed.file.set_len(len+1))
                    ||fcntl(&sealed.file,FcntlArg::F_ADD_SEALS(SealedConfig::required_seals()))!=Err(nix::errno::Errno::EPERM){
                    return Err("installed sealed configuration mutation was not refused");
                }
                sealed.verify(config)?;
                descriptor_paths.push(sealed.checked_path()?);
                if session.core.validate(&session.workspace.0,ConfigInput::Workspace(&profile.configuration))
                    !=Err("installed selected profile requires sealed configuration"){
                    return Err("installed selected profile allowed mutable path fallback");
                }
            }
        }
        let original=session.profiles[0].configuration.clone();
        let moved=session.workspace.0.join("fixture-a-original.yaml");
        fs::rename(&original,&moved).map_err(fail)?;
        installed_private_write(&original,FixtureConfig::from_port(42426).map_err(fail)?.encode().as_bytes())?;
        if session.start()!=Err("installed saved template artifact changed")||session.child.is_some(){
            return Err("changed original config was admitted to installed lifecycle");
        }
        require_port_free(42424)?;require_port_free(42425)?;
        // Restore the original owned file exactly; normal sealed runtime
        // acceptance is still mandatory following the adverse control.
        fs::remove_file(&original).map_err(fail)?;
        fs::rename(&moved,&original).map_err(fail)?;
        session.revalidate_installed_saved()?;
        println!("WEAVE_INSTALLED_SEALED_CONFIG_ADVERSE_OK write-resize-reseal-refused no-path-fallback source-drift-refused");
        run_session_acceptance(&mut session)?;
        if session.child.is_some()||!listener_closed(42424)||!listener_closed(42425)
            ||store.load().map_err(fail)?!=saved{
            return Err("installed lifecycle final cleanup or saved snapshot unconfirmed");
        }
        require_port_free(42424)?;require_port_free(42425)?;
        drop(session);
        for path in descriptor_paths{
            if !matches!(fs::symlink_metadata(path),Err(error) if error.kind()==std::io::ErrorKind::NotFound){
                return Err("installed sealed descriptor remained after session drop");
            }
        }
        println!("WEAVE_INSTALLED_SEALED_CONFIG_NATIVE_OK actual-validate-start-owned-child closed-descriptors");
        println!("WEAVE_INSTALLED_LIFECYCLE_NATIVE_OK exact-saved-profile-switch collision-no-probe own-child-reaped recovery snapshot-unchanged");
        return Ok(());
    }
    if mode=="lifecycle-changed"{
        let (mut session,store,saved)=FixtureSession::new_installed()?;
        session.start()?;session.verify()?;
        let before=session.origin.requests();
        installed_private_write(&root.join("installed-lifecycle-held"),b"held\n")?;
        println!("WEAVE_INSTALLED_LIFECYCLE_HELD verified-owned-child");
        std::io::stdout().flush().map_err(fail)?;
        let signal=root.join("installed-lifecycle-continue");
        let started=Instant::now();
        loop {
            match fs::symlink_metadata(&signal){
                Ok(info) if info.is_file()&&info.uid()==10001&&info.mode()&0o077==0&&info.nlink()==1&&info.len()==9=>{
                    if fs::read(&signal).map_err(fail)?==b"continue\n"{break;}
                    return Err("invalid private lifecycle replacement signal");
                }
                Err(e) if e.kind()==std::io::ErrorKind::NotFound&&started.elapsed()<TIMEOUT=>{},
                _=>return Err("private lifecycle replacement signal unconfirmed"),
            }
            thread::sleep(Duration::from_millis(25));
        }
        if session.verify()!=Err("installed custody changed; owned child retired")
            ||session.child.is_some()||session.origin.requests()!=before
            ||session.presentation().phase!=Phase::Idle||!listener_closed(42424)
            ||store.load().map_err(fail)?!=saved{
            return Err("changed installed lifecycle did not refuse and retire exact child");
        }
        require_port_free(42424)?;
        println!("WEAVE_INSTALLED_LIFECYCLE_CHANGED_REFUSED no-additional-local-request exact-owned-child-retired listener-closed");
        return Ok(());
    }
    let refused=match mode {
        "missing"=>Some(State::Missing),
        "unsafe"=>Some(State::UnsafeCustody),
        "wrong-architecture"=>Some(State::WrongArchitecture),
        "wrong-digest"=>Some(State::WrongDigest),
        "validate"|"changed"=>None,
        _=>return Err("unknown private validation case"),
    };
    if let Some(expected)=refused {
        match verify_installed(){
            Err(actual) if actual==expected=>{
                println!("WEAVE_INSTALLED_VALIDATION_REFUSED {actual:?} before-execution");
                return Ok(());
            }
            _=>return Err("installed custody refusal did not match fixed adverse case"),
        }
    }
    let handle=verify_installed().map_err(|_|"installed fixed core custody unconfirmed")?;
    if mode=="changed" {
        // Disposable root-side harness atomically replaces the fixed file with
        // identical bytes but a new inode while this verified handle is live.
        installed_private_write(&root.join("installed-handle-held"),b"held\n")?;
        println!("WEAVE_INSTALLED_VALIDATION_HANDLE_HELD no-execution");
        std::io::stdout().flush().map_err(fail)?;
        let signal=root.join("installed-handle-continue");
        let started=Instant::now();
        loop {
            match fs::symlink_metadata(&signal) {
                Ok(info) if info.is_file()&&info.uid()==10001&&info.mode()&0o077==0&&info.nlink()==1&&info.len()==9=>{
                    if fs::read(&signal).map_err(fail)?==b"continue\n"{break;}
                    return Err("invalid private replacement signal");
                }
                Err(e) if e.kind()==std::io::ErrorKind::NotFound && started.elapsed()<TIMEOUT=>{},
                _=>return Err("private replacement signal unconfirmed"),
            }
            thread::sleep(Duration::from_millis(25));
        }
        if handle.checked_descriptor_path()!=Err(State::UnsafeCustody){
            return Err("changed installed identity not refused");
        }
        println!("WEAVE_INSTALLED_VALIDATION_CHANGED_REFUSED same-bytes-new-inode before-execution");
        return Ok(());
    }
    let workspace=Workspace::create()?;
    let store=TemplateStore::new(workspace.0.join("template-data")).map_err(fail)?;
    let empty=store.load().map_err(fail)?;
    let fixture=FixtureConfig::from_port(42424).map_err(fail)?;
    let saved=store.mutate(&empty,TemplateMutation::Save(fixture)).map_err(fail)?;
    let selected=store.reviewed_template(&saved,42424).map_err(fail)?;
    let valid=workspace.0.join("validated.yaml");
    let invalid=workspace.0.join("invalid.yaml");
    installed_private_write(&valid,selected.encode().as_bytes())?;
    installed_private_write(&invalid,b"synthetic-invalid: [unterminated\n")?;
    require_port_free(selected.port())?;
    if !validate_installed_descriptor(&handle,&workspace.0,&valid)?{return Err("installed valid saved template rejected");}
    require_port_free(selected.port())?;
    if validate_installed_descriptor(&handle,&workspace.0,&invalid)?{return Err("installed malformed fixture accepted");}
    require_port_free(selected.port())?;
    if store.load().map_err(fail)?!=saved{return Err("installed validation altered typed template state");}
    println!("WEAVE_INSTALLED_VALIDATION_OK descriptor-bound exact-saved-typed-valid malformed-rejected no-listener-retained child-reaped");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn proc_listener_parser_requires_exact_loopback_listening_inode() {
        let header="sl local_address rem_address st tx tr retr uid timeout inode";
        let row="0: 0100007F:1234 00000000:0000 0A 0:0 0:0 0 10001 0 987";
        let table=format!("{header}\n{row}\n");
        assert_eq!(loopback_listeners(&table,0x1234,"0100007F").unwrap(),vec![987]);
        assert!(loopback_listeners(&table,0x1235,"0100007F").unwrap().is_empty());
        assert!(loopback_listeners(&table.replace(" 0A "," 06 "),0x1234,"0100007F").unwrap().is_empty());
        assert!(loopback_listeners(&table.replace("0100007F","00000000"),0x1234,"0100007F").is_err());
        assert!(loopback_listeners(&table.replace("987","0"),0x1234,"0100007F").is_err());
        assert_eq!(loopback_listeners(&format!("{table}{row}\n"),0x1234,"0100007F").unwrap().len(),2);
    }
    #[test]
    fn start_control_linearizes_cancel_and_ready_and_is_single_use() {
        let early=StartControl::new();let ui=early.clone();
        assert!(ui.request_cancel());assert!(early.claim());assert!(!early.claim());
        assert!(early.cancelled());assert!(!early.settle());assert!(!ui.request_cancel());
        let ready=StartControl::new();let ui=ready.clone();
        assert!(ready.claim());assert!(ready.settle());assert!(!ui.request_cancel());
        assert!(!ui.can_cancel());assert!(!ready.cancelled());assert!(!ready.claim());
    }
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
