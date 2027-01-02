//! A single owner pumps raw IP frames. Route selection, TLS and upstream
//! protocols are the same as on the mixed listener. No system routes are changed.
mod datagrams;
mod dial;
mod fragment;
mod names;
mod packet;
mod reorder;
mod sack;
mod tcp;

use crate::{
    ready::Ready,
    udp,
    wire::{self, Target},
    Network, Policy, Shared,
};
use dial::{Connected, Dialers, Job, Work};
pub use names::TunAddresses;
use names::{Client, Dns, Names, Response};
use packet::{Flow, Segment, Transport, ACK, RST, SYN};
use std::collections::{HashMap, VecDeque};
use std::io::{self, ErrorKind};
#[cfg(unix)]
use std::os::fd::BorrowedFd;
#[cfg(windows)]
use std::os::windows::io::BorrowedHandle;
use std::sync::Arc;
use std::time::{Duration, Instant};

const UDP_IDLE: Duration = Duration::from_secs(60);
// A saturated adapter can also lose a client's FIN. Hold a bounded set of
// SYN headers for one initial retransmission interval while slots drain.
const SYN_WAIT: Duration = Duration::from_secs(1);
const SYN_BACKLOG: usize = 64;
const PENDING_PACKETS: usize = 8;
const PENDING_BYTES: usize = 1024 * 1024;

#[derive(Debug, Default, Clone, Copy)]
#[repr(C)]
pub struct TunStats {
    /// Data sessions. Excludes detached FIN retransmission state.
    pub active_tcp: usize,
    pub active_udp: usize,
    pub connecting: usize,
    pub received: u64,
    pub emitted: u64,
    pub invalid: u64,
    pub rejected: u64,
    pub overloaded: u64,
    pub failed: u64,
    pub tcp_retransmits: u64,
    pub tcp_uploaded: u64,
    pub tcp_downloaded: u64,
    pub udp_sent: u64,
    pub udp_received: u64,
    pub udp_dropped: u64,
    pub dns_questions: u64,
    pub link_control: u64,
    pub echo_replies: u64,
    pub ignored_multicast: u64,
}

struct Output<'a> {
    frame: &'a mut Vec<u8>,
    stats: &'a mut TunStats,
    emit: &'a mut dyn FnMut(&[u8]),
}
impl Output<'_> {
    fn send(&mut self) {
        (self.emit)(self.frame);
        self.stats.emitted += 1;
    }
    fn udp(&mut self, key: Flow, data: &[u8]) {
        key.udp(self.frame, data);
        self.send();
    }
    fn reset(&mut self, key: Flow, peer: Segment<'_>) {
        key.reset(self.frame, peer);
        self.send();
    }
}

enum First {
    Tcp(Segment<'static>),
    Udp(Vec<Box<[u8]>>),
}

impl First {
    fn queued(&self) -> usize {
        match self {
            Self::Udp(messages) => messages.iter().map(|b| b.len()).sum(),
            Self::Tcp(_) => 0,
        }
    }
}

struct WaitingSyn {
    flow: Flow,
    syn: Segment<'static>,
    target: Target,
    received: Instant,
}

struct Pending {
    ticket: u64,
    first: First,
    until: Instant,
}

struct Datagram {
    path: udp::Path,
    target: Target,
    header: Vec<u8>,
    until: Instant,
}

impl Datagram {
    fn send(
        &mut self,
        data: &[u8],
        scratch: &mut [u8],
        now: Instant,
        out: &mut Output<'_>,
    ) -> bool {
        match self.path.tunnel_send(&self.header, data, scratch) {
            Ok(()) => {
                self.until = now + UDP_IDLE;
                out.stats.udp_sent += 1;
                true
            }
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::InvalidData) => {
                out.stats.udp_dropped += 1;
                true
            }
            Err(_) => {
                out.stats.failed += 1;
                false
            }
        }
    }
}

struct Engine {
    shared: Arc<Shared>,
    dialers: Dialers,
    names: Names,
    pending: HashMap<(Flow, Network), Pending>,
    backlog: VecDeque<WaitingSyn>,
    queued_bytes: usize,
    fragments: fragment::Groups,
    fragment_id: u32,
    udp: datagrams::Table,
    tcp: tcp::Table,
    ready: Ready,
    buffer: Vec<u8>,
    next: u64,
    limit: usize,
    upload_segments: usize,
    mtu: usize,
    udp_reply_limit: usize,
}

pub use crate::ready::Waker as TunWaker;

pub struct Tun {
    engine: Engine,
    frame: Vec<u8>,
    stats: TunStats,
}

impl Tun {
    /// The host must route outbound sockets outside the adapter and supply raw
    /// layer-3 packets, with no link prefix or deferred checksum offload.
    pub fn new(policy: Policy, mtu: usize, limit: usize) -> io::Result<Self> {
        if !(1280..=9000).contains(&mtu) || !(1..=512).contains(&limit) {
            return Err(ErrorKind::InvalidInput.into());
        }
        let shared = Shared::new(policy);
        let dialers = Dialers::start(&shared, limit)?;
        Ok(Self {
            engine: Engine {
                shared,
                dialers,
                names: Names::new(),
                pending: HashMap::new(),
                backlog: VecDeque::new(),
                queued_bytes: 0,
                fragments: fragment::Groups::default(),
                fragment_id: u32::from_ne_bytes(crate::random::bytes()?),
                udp: datagrams::Table::default(),
                tcp: tcp::Table::new(limit),
                ready: Ready::default(),
                buffer: vec![0; 65535],
                next: 0,
                limit,
                upload_segments: tcp::UPLOAD_SEGMENTS,
                mtu,
                udp_reply_limit: mtu,
            },
            frame: Vec::with_capacity(mtu),
            stats: TunStats::default(),
        })
    }

    /// Call before handing the first IP packet to the owner. A live mapping
    /// must never be reinterpreted in another address range during reload.
    pub fn set_addresses(&mut self, addresses: TunAddresses) -> io::Result<()> {
        if self.stats.received != 0 {
            return Err(ErrorKind::AlreadyExists.into());
        }
        self.engine.names.configure(addresses)
    }

    pub fn waker(&self) -> TunWaker {
        self.engine.dialers.notify.clone()
    }

    pub fn stats(&self) -> TunStats {
        TunStats {
            active_tcp: self.engine.tcp.len(),
            active_udp: self.engine.udp.peers.len(),
            connecting: self.engine.pending.len() + self.engine.backlog.len(),
            overloaded: self.stats.overloaded + self.engine.names.overloaded,
            ..self.stats
        }
    }

    /// Reserved TCP queue bytes plus payloads waiting for a missing segment. Excludes sockets,
    /// shared scratch space, DNS state and allocator metadata.
    pub fn tcp_buffer_bytes(&self) -> usize {
        self.engine.tcp.buffer_bytes()
    }

    /// Run on the packet owner in response to host memory pressure. Retains
    /// virtual leases, live sockets, fragment groups and unacknowledged data.
    pub fn trim_memory(&mut self) {
        let e = &mut self.engine;
        e.shared.trim_memory();
        e.dialers.trim_memory();
        e.names.trim_memory(Instant::now());
        e.tcp.trim_memory();
        e.udp.shrink_to_fit();
        e.pending.shrink_to_fit();
        e.backlog.shrink_to_fit();
        self.frame.clear();
        self.frame.shrink_to(e.mtu);
    }

    pub fn dns_stats(&self) -> Option<crate::DnsStats> {
        self.engine
            .shared
            .policy
            .read()
            .unwrap()
            .resolver()
            .map(|resolver| {
                let mut stats = resolver.stats();
                stats.coalesced += self.engine.names.coalesced;
                stats
            })
    }

    /// Only when network and TLS trust are unchanged. Reuse matching TLS pools
    /// with a fresh policy and cache. Use apply_policy otherwise.
    pub fn reload_rules(&mut self, text: &str) -> Result<(), crate::InvalidLine> {
        let current = self.engine.shared.policy.read().unwrap().clone();
        self.apply_policy(current.recompile(text)?);
        Ok(())
    }

    /// Invalidate unfinished dials and datagram paths immediately. Live TCP
    /// sessions retain their established sockets, including during a policy swap.
    pub fn apply_policy(&mut self, policy: Policy) {
        self.engine.shared.replace_policy(policy);
        self.engine.names.reload();
        self.reset_paths();
    }

    pub fn select(&mut self, group: &str, member: &str) -> Result<bool, crate::InvalidSelection> {
        let changed = self.engine.shared.select(group, member)?;
        if changed {
            self.reset_paths();
        }
        Ok(changed)
    }

    pub fn selected(&self, group: &str) -> Option<String> {
        self.engine
            .shared
            .policy
            .read()
            .unwrap()
            .selected(group)
            .map(str::to_owned)
    }

    fn reset_paths(&mut self) {
        let e = &mut self.engine;
        e.pending.clear();
        e.backlog.clear();
        e.queued_bytes = 0;
        e.fragments = fragment::Groups::default();
        e.udp = datagrams::Table::default();
    }

    /// Submit one packet. The callback may receive multiple frames, all borrowed.
    pub fn input(&mut self, packet: &[u8], mut emit: impl FnMut(&[u8])) -> io::Result<()> {
        self.stats.received += 1;
        if packet.len() > self.engine.mtu {
            self.stats.invalid += 1;
            return Ok(());
        }
        let Some((key, transport)) = packet::parse(packet) else {
            self.stats.invalid += 1;
            return Ok(());
        };
        if !self.engine.names.addresses.enabled(key.client.is_ipv4()) {
            self.stats.rejected += 1;
            return Ok(());
        }
        let mut out = Output {
            frame: &mut self.frame,
            stats: &mut self.stats,
            emit: &mut emit,
        };
        let now = Instant::now();
        match transport {
            Transport::LinkControl => out.stats.link_control += 1,
            Transport::LocalGroup => out.stats.ignored_multicast += 1,
            Transport::Echo(data) if self.engine.names.gateway(key.remote.ip()) => {
                key.echo(out.frame, data);
                out.stats.echo_replies += 1;
                out.send();
            }
            Transport::Echo(_) => out.stats.rejected += 1,
            Transport::Fragment(piece) => {
                let engine = &mut self.engine;
                out.stats.udp_dropped += engine.fragments.expire(now);
                match engine.fragments.push(key, piece, now) {
                    fragment::Outcome::Pending => (),
                    fragment::Outcome::Invalid => out.stats.invalid += 1,
                    fragment::Outcome::Full => out.stats.udp_dropped += 1,
                    fragment::Outcome::Datagram(bytes) => {
                        if let Some((flow, data)) =
                            packet::udp_packet(packet, key.client.ip(), key.remote.ip(), &bytes)
                        {
                            engine.datagram(flow, data, now, &mut out)?;
                        } else {
                            out.stats.invalid += 1;
                        }
                    }
                }
            }
            Transport::Udp(data) => self.engine.datagram(key, data, now, &mut out)?,
            Transport::Tcp(seg) => self.engine.segment(key, seg, now, &mut out)?,
        }
        Ok(())
    }

    /// Process network readiness, completed connections and TCP timers.
    /// Pass zero after a batch of input, or a bounded wait when the host is idle.
    pub fn poll(&mut self, wait: Duration, mut emit: impl FnMut(&[u8])) -> io::Result<()> {
        self.engine.poll(
            wait,
            None,
            &mut Output {
                frame: &mut self.frame,
                stats: &mut self.stats,
                emit: &mut emit,
            },
        )
    }

    /// Opt in only when injecting into a local stack that accepts a complete
    /// IP packet up to 65,575 bytes. The input MTU and TCP segments stay fixed.
    /// Adapters with MTU-sized output slots keep the default fragmentation.
    #[cfg(any(target_os = "macos", test))]
    fn allow_whole_udp_replies(&mut self) {
        self.engine.udp_reply_limit = 40 + usize::from(u16::MAX);
    }

    /// Configure queue limits on a connected macOS utun control socket once
    /// before starting the packet pump. Emit must accept complete local UDP
    /// replies (up to 65,575 bytes). Does not modify addresses or routes.
    #[cfg(target_os = "macos")]
    pub fn prepare_utun(&mut self, device: BorrowedFd<'_>) -> io::Result<()> {
        self.prepare_utun_queue(device, 4096, tcp::UPLOAD_SEGMENTS)
    }

    /// Same whole-packet output contract as prepare_utun, with explicit
    /// queue sizes for matching TCP upload credit to the host's utun queue.
    #[cfg(target_os = "macos")]
    pub fn prepare_utun_queue(
        &mut self,
        device: BorrowedFd<'_>,
        rx_kib: usize,
        frames: usize,
    ) -> io::Result<()> {
        if self.stats.received != 0
            || !(512..=6144).contains(&rx_kib)
            || !(2..=2048).contains(&frames)
        {
            return Err(ErrorKind::InvalidInput.into());
        }
        const SOL_SOCKET: i32 = 0xffff;
        const SO_RCVBUF: i32 = 0x1002;
        const SYSPROTO_CONTROL: i32 = 2;
        const UTUN_OPT_MAX_PENDING_PACKETS: i32 = 16;
        let receive_bytes = (rx_kib * 1024) as i32;
        // XNU pauses output once the packet count hits this independent limit
        // (one by default), even with room in the socket receive buffer.
        let pending = (receive_bytes / 2 / (self.engine.mtu as i32 + 4)).min(frames as i32);
        crate::darwin::set_option(device, SOL_SOCKET, SO_RCVBUF, receive_bytes)?;
        crate::darwin::set_option(
            device,
            SYSPROTO_CONTROL,
            UTUN_OPT_MAX_PENDING_PACKETS,
            pending,
        )?;
        self.engine.upload_segments = pending as usize;
        // The upstream socket has already reassembled the reply. Repeating
        // this on XNU can lose a complete echo even if all fragments arrive.
        self.allow_whole_udp_replies();
        Ok(())
    }

    /// Wait on the borrowed Wintun read event and outbound sockets on the
    /// packet owner. The host keeps the session alive and drains its ring.
    #[cfg(windows)]
    pub fn poll_event(
        &mut self,
        event: BorrowedHandle<'_>,
        wait: Duration,
        mut emit: impl FnMut(&[u8]),
    ) -> io::Result<()> {
        self.engine.poll(
            wait,
            Some(event),
            &mut Output {
                frame: &mut self.frame,
                stats: &mut self.stats,
                emit: &mut emit,
            },
        )
    }

    /// Also wake on the host adapter. The caller keeps ownership and reads it.
    #[cfg(unix)]
    pub fn poll_fd(
        &mut self,
        device: BorrowedFd<'_>,
        wait: Duration,
        mut emit: impl FnMut(&[u8]),
    ) -> io::Result<()> {
        self.engine.poll(
            wait,
            Some(device),
            &mut Output {
                frame: &mut self.frame,
                stats: &mut self.stats,
                emit: &mut emit,
            },
        )
    }
}

impl Drop for Tun {
    fn drop(&mut self) {
        self.engine.shared.state.lock().unwrap().stopping = true;
    }
}

impl Engine {
    fn full(&self) -> bool {
        self.pending.len() + self.udp.peers.len() + self.tcp.len() >= self.limit
    }

    fn open(
        &mut self,
        key: (Flow, Network),
        first: First,
        now: Instant,
        out: &mut Output<'_>,
    ) -> bool {
        let (flow, network) = key;
        let Some(host) = self.names.host(flow.remote.ip(), now) else {
            out.stats.rejected += 1;
            return false;
        };
        let target = Target {
            host,
            port: flow.remote.port(),
        };
        let policy = self.shared.policy.read().unwrap().clone();
        if !dial::allowed(&policy, &target, network) {
            out.stats.rejected += 1;
            return false;
        }
        if self.full() || (network == Network::Tcp && !self.backlog.is_empty()) {
            if let First::Tcp(syn) = first {
                if self.backlog.len() < self.limit.min(SYN_BACKLOG) {
                    self.backlog.push_back(WaitingSyn {
                        flow,
                        syn,
                        target,
                        received: now,
                    });
                    return true;
                }
            }
            out.stats.overloaded += 1;
            return false;
        }
        self.start(key, first, policy, Work::Dial(target), now, out)
    }

    fn admit_waiters(&mut self, now: Instant, out: &mut Output<'_>) {
        while let Some(front) = self.backlog.front() {
            let expired = now >= front.received + SYN_WAIT;
            if !expired && self.full() {
                break;
            }
            let item = self.backlog.pop_front().unwrap();
            if expired {
                out.stats.overloaded += 1;
            } else {
                let policy = self.shared.policy.read().unwrap().clone();
                if self.start(
                    (item.flow, Network::Tcp),
                    First::Tcp(item.syn),
                    policy,
                    Work::Dial(item.target),
                    item.received,
                    out,
                ) {
                    continue;
                }
            }
            out.reset(item.flow, item.syn);
        }
    }

    fn start(
        &mut self,
        key: (Flow, Network),
        first: First,
        policy: Arc<Policy>,
        work: Work,
        now: Instant,
        out: &mut Output<'_>,
    ) -> bool {
        let until = now + wire::HANDSHAKE;
        self.next = self.next.wrapping_add(1);
        let ticket = self.next;
        if self
            .dialers
            .submit(Job {
                key,
                ticket,
                policy,
                work,
                until,
            })
            .is_err()
        {
            out.stats.overloaded += 1;
            return false;
        }
        self.queued_bytes += first.queued();
        self.pending.insert(
            key,
            Pending {
                ticket,
                first,
                until,
            },
        );
        true
    }

    fn datagram(
        &mut self,
        key: Flow,
        data: &[u8],
        now: Instant,
        out: &mut Output<'_>,
    ) -> io::Result<()> {
        if self.names.addresses.broadcast(key.remote.ip()) {
            out.stats.link_control += 1;
            return Ok(());
        }
        if key.remote.port() == 53 {
            let mut dns = Dns {
                names: &mut self.names,
                shared: &self.shared,
                workers: &mut self.dialers,
            };
            match dns.request(key, Network::Udp, data, now) {
                Some(Response::Ready(reply)) => {
                    out.stats.dns_questions += 1;
                    out.udp(key, &reply);
                }
                Some(Response::Waiting(_)) => (),
                None => out.stats.invalid += 1,
            }
            return Ok(());
        }
        if let Some(datagram) = self.udp.peers.get_mut(&key) {
            if now >= datagram.until {
                self.udp.remove(&key)?;
            } else if !datagram.path.needs_refresh(now) {
                if !datagram.send(data, &mut self.buffer, now, out) {
                    self.udp.remove(&key)?;
                }
                return Ok(());
            }
        }
        if self.queued_bytes + data.len() > PENDING_BYTES {
            out.stats.udp_dropped += 1;
            return Ok(());
        }
        let id = (key, Network::Udp);
        if let Some(pending) = self.pending.get_mut(&id) {
            let First::Udp(messages) = &mut pending.first else {
                unreachable!()
            };
            if messages.len() >= PENDING_PACKETS {
                out.stats.udp_dropped += 1;
            } else {
                self.queued_bytes += data.len();
                messages.push(data.into());
            }
            return Ok(());
        }
        let first = First::Udp(vec![data.into()]);
        if let Some(expired) = self.udp.remove(&key)? {
            let policy = self.shared.policy.read().unwrap().clone();
            self.start(id, first, policy, Work::Refresh(expired), now, out);
        } else {
            self.open(id, first, now, out);
        }
        Ok(())
    }

    fn segment(
        &mut self,
        key: Flow,
        seg: Segment<'_>,
        now: Instant,
        out: &mut Output<'_>,
    ) -> io::Result<()> {
        let streams = self.tcp.len();
        if let Some(tcp) = self.tcp.get_mut(&key) {
            let mut dns = Dns {
                names: &mut self.names,
                shared: &self.shared,
                workers: &mut self.dialers,
            };
            let credit = if streams > 32 {
                (self.upload_segments / streams).max(1) as u16
            } else {
                u16::MAX
            };
            match tcp.input(seg, credit, &mut dns, now, out) {
                Ok(true) => {
                    if tcp.awaiting_final_ack() {
                        self.tcp.detach(&key);
                    }
                    return Ok(());
                }
                Ok(false) => (),
                Err(_) => {
                    out.stats.failed += 1;
                    tcp.reset(out);
                }
            }
            self.tcp.remove(&key);
            return Ok(());
        }
        let id = (key, Network::Tcp);
        if seg.flags & RST != 0 {
            self.pending.remove(&id);
            self.backlog.retain(|wait| wait.flow != key);
            return Ok(());
        }
        if seg.flags & (SYN | ACK) != SYN {
            out.reset(key, seg);
            return Ok(());
        }
        if self.pending.contains_key(&id) || self.backlog.iter().any(|wait| wait.flow == key) {
            return Ok(());
        }
        if key.remote.port() == 53 && !self.full() {
            let dns = tcp::Session::new(key, seg, tcp::Backend::Dns, self.mtu, now, out)?;
            self.tcp.insert(dns);
        } else if key.remote.port() == 53 {
            out.stats.overloaded += 1;
            out.reset(key, seg);
        } else {
            let syn = Segment {
                data: &[],
                sack: if seg.sack == packet::Sack::Permitted {
                    packet::Sack::Permitted
                } else {
                    packet::Sack::Off
                },
                ..seg
            };
            if !self.open(id, First::Tcp(syn), now, out) {
                out.reset(key, seg);
            }
        }
        Ok(())
    }

    fn complete(&mut self, now: Instant, out: &mut Output<'_>) -> io::Result<()> {
        while let Some(done) = self.dialers.next() {
            let id = done.key;
            if let Ok(Connected::Dns(resolved)) = done.result {
                let live = resolved.generation.as_ptr()
                    == Arc::as_ptr(&self.shared.policy.read().unwrap().rules);
                let answer = resolved.answer.as_ref().filter(|_| live);
                let first = Client {
                    flow: id.0,
                    network: id.1,
                    ticket: done.ticket,
                    query: resolved.query,
                };
                for client in self.names.complete(first) {
                    let data = client.query.reply(answer, now);
                    match client.network {
                        Network::Udp => {
                            out.stats.dns_questions += 1;
                            out.udp(client.flow, &data);
                        }
                        Network::Tcp => {
                            if let Some(tcp) = self.tcp.get_mut(&client.flow) {
                                let mut dns = Dns {
                                    names: &mut self.names,
                                    shared: &self.shared,
                                    workers: &mut self.dialers,
                                };
                                if tcp
                                    .complete_dns(client.ticket, data, &mut dns, now, out)
                                    .is_err()
                                {
                                    out.stats.failed += 1;
                                    tcp.reset(out);
                                    self.tcp.remove(&client.flow);
                                }
                            }
                        }
                    }
                }
                continue;
            }
            if !self
                .pending
                .get(&id)
                .is_some_and(|p| p.ticket == done.ticket)
            {
                continue;
            }
            let first = self.pending.remove(&id).unwrap().first;
            self.queued_bytes -= first.queued();
            let key = id.0;
            match (first, done.result) {
                (First::Tcp(syn), Ok(Connected::Stream(stream, prefix))) => {
                    let tcp = tcp::Session::new(
                        key,
                        syn,
                        tcp::Backend::Remote(stream, prefix),
                        self.mtu,
                        now,
                        out,
                    )?;
                    self.tcp.insert(tcp);
                }
                (First::Udp(messages), Ok(Connected::Datagram(path, target, header))) => {
                    let mut udp = Datagram {
                        path,
                        target,
                        header,
                        until: now + UDP_IDLE,
                    };
                    if messages
                        .iter()
                        .all(|data| udp.send(data, &mut self.buffer, now, out))
                    {
                        self.udp.insert(key, udp)?;
                    }
                }
                (first, Err(_)) => {
                    out.stats.failed += 1;
                    if let First::Tcp(syn) = first {
                        out.reset(key, syn);
                    }
                }
                _ => unreachable!(),
            }
        }
        Ok(())
    }

    fn poll(
        &mut self,
        wait: Duration,
        #[cfg(unix)] device: Option<BorrowedFd<'_>>,
        #[cfg(windows)] device: Option<BorrowedHandle<'_>>,
        out: &mut Output<'_>,
    ) -> io::Result<()> {
        let start = Instant::now();
        let mut end = start + wait.min(Duration::from_secs(60));
        if let Some(expiry) = self.fragments.expires() {
            end = end.min(expiry);
        }
        if let Some(syn) = self.backlog.front() {
            end = if self.full() {
                end.min(syn.received + SYN_WAIT)
            } else {
                start
            };
        }
        for pending in self.pending.values() {
            end = end.min(pending.until);
        }
        let ready = &mut self.ready;
        ready.clear();
        #[cfg(unix)]
        if let Some(fd) = device {
            ready.watch(&fd);
        }
        #[cfg(windows)]
        if device.is_some() {
            ready.start_network(&self.dialers.signal)?;
        }
        let signal = ready.watch(&self.dialers.signal);
        end = self.udp.watch(ready, end)?;
        end = self.tcp.watch(ready, start, end)?;
        let left = end.saturating_duration_since(Instant::now());
        let millis = left.as_nanos().div_ceil(1_000_000);
        #[cfg(unix)]
        ready.wait(millis as i32)?;
        #[cfg(windows)]
        if let Some(event) = device {
            ready.wait_event(event, millis as u32)?;
        } else {
            ready.wait(millis as i32)?;
        }
        let now = Instant::now();
        if ready.signaled(signal) {
            self.dialers.drain_signal()?;
        }
        out.stats.udp_dropped += self.fragments.expire(now);
        self.pending.retain(|(key, _), p| {
            if now < p.until {
                return true;
            }
            self.queued_bytes -= p.first.queued();
            if let First::Tcp(syn) = p.first {
                out.reset(*key, syn);
            }
            out.stats.failed += 1;
            false
        });
        self.udp.poll(ready, now, |key, udp| {
            match udp.path.tunnel_recv(&udp.target, &mut self.buffer) {
                Ok(data) if data.len() <= if key.client.is_ipv4() { 65507 } else { 65527 } => {
                    if data.len() + 8 + key.ip_len() <= self.udp_reply_limit {
                        out.udp(key, data);
                    } else {
                        self.fragment_id = self.fragment_id.wrapping_add(1);
                        key.split_udp(out.frame, data, self.mtu, self.fragment_id, |frame| {
                            (out.emit)(frame);
                            out.stats.emitted += 1;
                        });
                    }
                    out.stats.udp_received += 1;
                    udp.until = now + UDP_IDLE;
                }
                Ok(_) => out.stats.udp_dropped += 1,
                Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                Err(e) if e.kind() == ErrorKind::InvalidData => out.stats.udp_dropped += 1,
                Err(_) => {
                    out.stats.failed += 1;
                    return false;
                }
            }
            true
        })?;
        let mut dns = Dns {
            names: &mut self.names,
            shared: &self.shared,
            workers: &mut self.dialers,
        };
        self.tcp.poll(ready, &mut self.buffer, &mut dns, now, out);
        self.complete(now, out)?;
        self.admit_waiters(now, out);
        Ok(())
    }
}
#[cfg(test)]
mod tests;
