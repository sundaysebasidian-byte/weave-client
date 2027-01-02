use crate::{
    policy::{Exit, Host},
    ready::Ready,
    wire::{self, Protocol, Target},
    Network, Outcome, Policy, Shared,
};
use std::io::{self, ErrorKind};
use std::net::{Ipv4Addr, SocketAddr, TcpStream, ToSocketAddrs, UdpSocket};
use std::sync::{Arc, Weak};
use std::time::{Duration, Instant};

const MAX_PATHS: usize = 32;
const EXPIRE: Duration = Duration::from_secs(60);
const MAX_PACKET: usize = 65507;

enum Via {
    Direct {
        target: Target,
        header: Vec<u8>,
        expires: Option<Instant>,
    },
    Socks {
        label: String,
        control: Arc<TcpStream>,
    },
}

pub(crate) struct Path {
    via: Via,
    socket: UdpSocket,
    used: Instant,
    data_index: usize,
    control_index: Option<usize>,
    #[cfg(windows)]
    registered: bool,
}

fn decode(packet: &[u8]) -> Option<(Target, &[u8])> {
    let [0, 0, 0, kind, rest @ ..] = packet else {
        return None;
    };
    let mut payload = rest;
    let target = wire::address(&mut payload, *kind).ok()?;
    (target.port != 0).then_some((target, payload))
}

fn connected(remote: SocketAddr, policy: &Policy) -> io::Result<UdpSocket> {
    let socket = policy.sockets.udp(remote)?;
    #[cfg(target_vendor = "apple")]
    crate::darwin::udp_send_buffer(&socket)?;
    socket.set_nonblocking(true)?;
    Ok(socket)
}

impl Path {
    fn matches(&self, target: &Target, label: &str, exit: &Exit) -> bool {
        match (&self.via, exit) {
            (Via::Direct { target: saved, .. }, Exit::Direct) => saved == target,
            (Via::Socks { label: saved, .. }, Exit::Socks(..)) => saved == label,
            _ => false,
        }
    }

    pub(crate) fn needs_refresh(&self, now: Instant) -> bool {
        matches!(&self.via,Via::Direct{expires:Some(end),..} if *end <= now)
    }

    pub(crate) fn refresh(&mut self, policy: &Policy) -> io::Result<bool> {
        let Via::Direct {
            target:
                Target {
                    host: Host::Name(name),
                    port,
                },
            expires: Some(end),
            header,
        } = &mut self.via
        else {
            return Ok(false);
        };
        if *end <= Instant::now() {
            let answer = policy.resolver().unwrap().lookup(name)?;
            let remote = SocketAddr::new(answer.ips[0], *port);
            // Preserve the local port and outstanding replies if the IP is unchanged.
            if self.socket.peer_addr()? != remote {
                self.socket = connected(remote, policy)?;
                #[cfg(windows)]
                {
                    self.registered = false;
                }
                if !header.is_empty() {
                    *header = wire::socks_header([0; 3], &Host::Ip(remote.ip()), *port);
                }
            }
            *end = answer.expires;
            return Ok(true);
        }
        Ok(false)
    }

    pub(crate) fn open(
        shared: &Shared,
        id: Option<u64>,
        target: Target,
        label: &str,
        exit: &Exit,
        policy: &Policy,
    ) -> io::Result<Self> {
        let (via, remote) = match exit {
            Exit::Direct => {
                let (remote, expires) = match (&target.host, policy.resolver()) {
                    (Host::Ip(ip), _) => (SocketAddr::new(*ip, target.port), None),
                    (Host::Name(name), Some(resolver)) => {
                        let answer = resolver.lookup(name)?;
                        (
                            SocketAddr::new(answer.ips[0], target.port),
                            Some(answer.expires),
                        )
                    }
                    (Host::Name(_), None) if policy.sockets.protected() => {
                        return Err(ErrorKind::PermissionDenied.into())
                    }
                    (Host::Name(name), None) => (
                        (name.as_str(), target.port)
                            .to_socket_addrs()?
                            .next()
                            .ok_or(ErrorKind::AddrNotAvailable)?,
                        None,
                    ),
                };
                let header = if id.is_some() {
                    wire::socks_header([0; 3], &Host::Ip(remote.ip()), remote.port())
                } else {
                    // A direct TUN reply uses its original IP tuple.
                    Vec::new()
                };
                (
                    Via::Direct {
                        target,
                        header,
                        expires,
                    },
                    remote,
                )
            }
            Exit::Socks(server, auth) => {
                let control = Arc::new(wire::dial(exit, &target, shared, policy)?);
                // Allow stop() to interrupt an in-flight handshake, just as for TCP.
                {
                    let mut state = shared.state.lock().unwrap();
                    if state.stopping {
                        return Err(ErrorKind::Interrupted.into());
                    }
                    if let Some(id) = id {
                        state.sessions.get_mut(&id).unwrap().remote = Some(control.clone());
                    }
                }
                let bound = (|| {
                    let mut input = wire::reader(&control, shared)?;
                    let source = Target {
                        host: Host::Ip(Ipv4Addr::UNSPECIFIED.into()),
                        port: 0,
                    };
                    wire::socks_request(&mut input, &control, auth.as_ref(), 3, &source)
                })();
                if let Some(id) = id {
                    shared
                        .state
                        .lock()
                        .unwrap()
                        .sessions
                        .get_mut(&id)
                        .unwrap()
                        .remote = None;
                }
                let bound = bound?;
                let Host::Ip(ip) = bound.host else {
                    return Err(ErrorKind::InvalidData.into());
                };
                if bound.port == 0 || !(ip.is_unspecified() || ip == server.ip()) {
                    return Err(ErrorKind::InvalidData.into());
                }
                let remote = SocketAddr::new(server.ip(), bound.port);
                (
                    Via::Socks {
                        label: label.into(),
                        control,
                    },
                    remote,
                )
            }
            _ => unreachable!(),
        };
        Ok(Self {
            via,
            socket: connected(remote, policy)?,
            used: Instant::now(),
            data_index: 0,
            control_index: None,
            #[cfg(windows)]
            registered: false,
        })
    }

    pub(crate) fn sockets(&self) -> (&UdpSocket, Option<&TcpStream>) {
        let control = match &self.via {
            Via::Socks { control, .. } => Some(control.as_ref()),
            Via::Direct { .. } => None,
        };
        (&self.socket, control)
    }

    pub(crate) fn watch(&mut self, ready: &mut Ready) -> io::Result<()> {
        #[cfg(windows)]
        if !self.registered {
            let (data, control) = self.sockets();
            self.registered = ready.watch_path(data, control)?;
        }
        let (data, control) = self.sockets();
        let read = ready.watch(data);
        self.control_index = control.map(|socket| ready.watch(socket));
        self.data_index = read;
        Ok(())
    }

    pub(crate) fn signaled(&self, ready: &Ready) -> io::Result<bool> {
        if self.control_index.is_some_and(|i| ready.signaled(i)) {
            return Err(ErrorKind::ConnectionAborted.into());
        }
        Ok(ready.signaled(self.data_index))
    }

    pub(crate) fn tunnel_send(
        &mut self,
        header: &[u8],
        data: &[u8],
        scratch: &mut [u8],
    ) -> io::Result<()> {
        if matches!(self.via, Via::Direct { .. }) {
            self.socket.send(data)?;
        } else {
            let n = header.len() + data.len();
            if n > MAX_PACKET {
                return Err(ErrorKind::InvalidData.into());
            }
            let (prefix, payload) = scratch[..n].split_at_mut(header.len());
            prefix.copy_from_slice(header);
            payload.copy_from_slice(data);
            self.socket.send(&scratch[..n])?;
        }
        self.used = Instant::now();
        Ok(())
    }

    pub(crate) fn tunnel_recv<'a>(
        &mut self,
        target: &Target,
        buf: &'a mut [u8],
    ) -> io::Result<&'a [u8]> {
        let n = self.socket.recv(buf)?;
        self.used = Instant::now();
        if matches!(self.via, Via::Direct { .. }) {
            return Ok(&buf[..n]);
        }
        let (from, data) = decode(&buf[..n]).ok_or(ErrorKind::InvalidData)?;
        if from.port != target.port
            || from.host != target.host
                && !matches!((&target.host, from.host), (Host::Name(_), Host::Ip(_)))
        {
            return Err(ErrorKind::InvalidData.into());
        }
        Ok(data)
    }

    fn receive(&mut self, buf: &mut [u8]) -> io::Result<Option<(usize, usize)>> {
        let result = match &self.via {
            Via::Direct { header, .. } => {
                let n = self.socket.recv(&mut buf[header.len()..])?;
                buf[..header.len()].copy_from_slice(header);
                Some((header.len() + n, n))
            }
            Via::Socks { .. } => {
                let n = self.socket.recv(buf)?;
                decode(&buf[..n]).map(|(_, payload)| (n, payload.len()))
            }
        };
        self.used = Instant::now();
        Ok(result.filter(|&(n, _)| n <= MAX_PACKET))
    }
}

struct Association<'a> {
    shared: &'a Shared,
    id: u64,
    control: &'a TcpStream,
    relay: UdpSocket,
    client: SocketAddr,
    paths: Vec<Path>,
}

impl Association<'_> {
    fn send(
        &mut self,
        source: SocketAddr,
        packet: &[u8],
        policy: &Policy,
    ) -> io::Result<Option<usize>> {
        if source.ip() != self.client.ip()
            || (self.client.port() != 0 && self.client.port() != source.port())
        {
            return Ok(None);
        }
        let Some((target, payload)) = decode(packet) else {
            return Ok(None);
        };
        let (label, exit) = policy.lookup(&target.host, target.port, Network::Udp);
        if matches!(exit, Exit::Http(_) | Exit::Reject) {
            return Ok(None);
        }
        self.client = source;
        let (index, opened) = if let Some(i) = self
            .paths
            .iter()
            .position(|p| p.matches(&target, label, exit))
        {
            (i, self.paths[i].refresh(policy)?)
        } else {
            if self.paths.len() >= MAX_PATHS {
                return Ok(None);
            }
            let path = Path::open(self.shared, Some(self.id), target, label, exit, policy)?;
            self.paths.push(path);
            (self.paths.len() - 1, true)
        };
        if opened {
            // DNS and the upstream handshake can finish after the client disconnects.
            match self.control.peek(&mut [0]) {
                Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                _ => return Ok(None),
            }
        }
        // Serialize the nonblocking send with reload, never the handshake.
        let current = self.shared.policy.read().unwrap();
        if !std::ptr::eq(policy, current.as_ref()) {
            self.paths.clear();
            return Ok(None);
        }
        let path = &mut self.paths[index];
        let data = if matches!(exit, Exit::Direct) {
            payload
        } else {
            packet
        };
        path.socket.send(data)?;
        path.used = Instant::now();
        Ok(Some(payload.len()))
    }

    fn run(&mut self) -> io::Result<Outcome> {
        let mut ready = Ready::default();
        let mut generation = Weak::new();
        // Leave room to prepend an IPv6 source header to a full datagram.
        let mut buffer = vec![0; 65535 + 22];
        let (mut up, mut down) = (0, 0);
        loop {
            self.paths.retain(|p| p.used.elapsed() < EXPIRE);
            ready.clear();
            let client_control = ready.watch(self.control);
            let inbound = ready.watch(&self.relay);
            for path in &mut self.paths {
                path.watch(&mut ready)?;
            }
            let timeout = if cfg!(windows) {
                1000
            } else if self.paths.is_empty() {
                -1
            } else {
                let oldest = self.paths.iter().map(|p| p.used.elapsed()).max().unwrap();
                EXPIRE.saturating_sub(oldest).as_millis() as i32 + 1
            };
            match ready.wait(timeout) {
                Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                result => result?,
            }
            if ready.signaled(client_control) || self.shared.state.lock().unwrap().stopping {
                return Ok(Outcome::Complete(up, down));
            }
            let policy = self.shared.policy.read().unwrap();
            // A reload must invalidate cached routes and late replies from old exits.
            if generation.as_ptr() != Arc::as_ptr(&policy) {
                self.paths.clear();
                generation = Arc::downgrade(&policy);
            }
            self.paths.retain_mut(|path| {
                if path.control_index.is_some_and(|i| ready.signaled(i)) {
                    return false;
                }
                if !ready.signaled(path.data_index) {
                    return true;
                }
                match path.receive(&mut buffer) {
                    Ok(Some((n, bytes))) => {
                        if self.relay.send_to(&buffer[..n], self.client).is_ok() {
                            self.shared.state.lock().unwrap().stats.udp_received += 1;
                            down += bytes as u64;
                        } else {
                            self.shared.state.lock().unwrap().stats.udp_errors += 1;
                        }
                    }
                    Ok(None) => self.shared.state.lock().unwrap().stats.udp_dropped += 1,
                    Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                    Err(_) => {
                        self.shared.state.lock().unwrap().stats.udp_errors += 1;
                        return false;
                    }
                }
                true
            });
            if ready.signaled(inbound) {
                let (n, source) = match self.relay.recv_from(&mut buffer) {
                    Err(e) if e.kind() == ErrorKind::WouldBlock => continue,
                    r => r?,
                };
                let snapshot = Arc::clone(&policy);
                drop(policy);
                match self.send(source, &buffer[..n], &snapshot) {
                    Ok(Some(bytes)) => {
                        self.shared.state.lock().unwrap().stats.udp_sent += 1;
                        up += bytes as u64;
                    }
                    Ok(None) => self.shared.state.lock().unwrap().stats.udp_dropped += 1,
                    Err(_) => self.shared.state.lock().unwrap().stats.udp_errors += 1,
                }
            }
        }
    }
}

pub(super) fn associate(
    shared: &Shared,
    id: u64,
    control: &TcpStream,
    source: Target,
) -> io::Result<Outcome> {
    let peer = control.peer_addr()?.ip();
    if !matches!(source.host,Host::Ip(ip) if ip.is_unspecified() || ip==peer) {
        Protocol::Socks.reject(control, 2)?;
        return Ok(Outcome::Rejected);
    }
    let relay = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?;
    #[cfg(target_vendor = "apple")]
    crate::darwin::udp_send_buffer(&relay)?;
    relay.set_nonblocking(true)?;
    Protocol::Socks.ready(control, relay.local_addr()?)?;
    control.set_nonblocking(true)?;
    Association {
        control,
        shared,
        id,
        relay,
        client: SocketAddr::new(peer, source.port),
        paths: Vec::new(),
    }
    .run()
}
