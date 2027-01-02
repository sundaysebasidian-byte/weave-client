//! Protect outbound descriptors before the first connect or datagram. Internal
//! wakeups, the local listener and its accepted sockets never use this path.
use std::io;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, TcpStream, UdpSocket};
use std::time::Duration;

#[derive(Clone, Default)]
pub(crate) struct Sockets {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    protect: Option<platform::Protector>,
}

impl Sockets {
    pub fn protected(&self) -> bool {
        #[cfg(any(target_os = "android", target_os = "linux"))]
        {
            self.protect.is_some()
        }
        #[cfg(not(any(target_os = "android", target_os = "linux")))]
        {
            false
        }
    }

    pub fn tcp(&self, peer: SocketAddr, timeout: Duration) -> io::Result<TcpStream> {
        #[cfg(any(target_os = "android", target_os = "linux"))]
        if let Some(protect) = &self.protect {
            return platform::connect_tcp(peer, timeout, protect);
        }
        TcpStream::connect_timeout(&peer, timeout)
    }

    pub fn udp(&self, peer: SocketAddr) -> io::Result<UdpSocket> {
        let socket = if peer.is_ipv4() {
            UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))?
        } else {
            UdpSocket::bind((Ipv6Addr::UNSPECIFIED, 0))?
        };
        #[cfg(any(target_os = "android", target_os = "linux"))]
        if let Some(protect) = &self.protect {
            use std::os::fd::AsFd;
            protect(socket.as_fd())?;
        }
        socket.connect(peer)?;
        Ok(socket)
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[allow(unsafe_code)]
mod platform {
    use super::{io, Duration, SocketAddr, TcpStream};
    use crate::{ready::Ready, Policy};
    use std::ffi::c_void;
    use std::io::ErrorKind;
    use std::os::fd::{AsFd, BorrowedFd, FromRawFd};
    use std::sync::Arc;
    use std::time::Instant;

    pub(super) type Protector = Arc<dyn Fn(BorrowedFd<'_>) -> io::Result<()> + Send + Sync>;

    impl Policy {
        /// Exclude outbound TCP, UDP and plain DNS from a host VPN before use.
        /// The callback borrows each socket synchronously and must not close it.
        /// A TLS host owns its sockets and must protect them itself.
        pub fn with_socket_protector(
            mut self,
            protect: impl Fn(BorrowedFd<'_>) -> io::Result<()> + Send + Sync + 'static,
        ) -> Self {
            self.install_sockets(super::Sockets {
                protect: Some(Arc::new(protect)),
            });
            self
        }
    }

    // The Rust standard library does not expose a pre-connect TcpStream hook.
    // Android's bionic and Linux use the same sockaddr_in and sockaddr_in6 ABI.
    #[repr(C)]
    struct Addr4 {
        family: u16,
        port: u16,
        address: [u8; 4],
        padding: [u8; 8],
    }
    #[repr(C)]
    struct Addr6 {
        family: u16,
        port: u16,
        flow: u32,
        address: [u8; 16],
        scope: u32,
    }
    unsafe extern "C" {
        fn socket(family: i32, kind: i32, protocol: i32) -> i32;
        fn connect(fd: i32, addr: *const c_void, len: u32) -> i32;
    }

    pub(super) fn connect_tcp(
        peer: SocketAddr,
        timeout: Duration,
        protect: &Protector,
    ) -> io::Result<TcpStream> {
        const AF_INET: u16 = 2;
        const AF_INET6: u16 = 10;
        const SOCK_STREAM: i32 = 1;
        const SOCK_CLOEXEC: i32 = 0o2000000;
        const EINPROGRESS: i32 = 115;
        let start = Instant::now();
        let family = if peer.is_ipv4() { AF_INET } else { AF_INET6 };
        // SAFETY: socket takes integers only and returns a fresh descriptor on success.
        let fd = unsafe { socket(family.into(), SOCK_STREAM | SOCK_CLOEXEC, 0) };
        if fd < 0 {
            return Err(io::Error::last_os_error());
        }
        // SAFETY: this is the sole owner of an open TCP stream socket.
        let stream = unsafe { TcpStream::from_raw_fd(fd) };
        protect(stream.as_fd())?;
        if start.elapsed() >= timeout {
            return Err(ErrorKind::TimedOut.into());
        }
        stream.set_nonblocking(true)?;
        let port = peer.port().to_be();
        let rc = match peer {
            SocketAddr::V4(v) => {
                let addr = Addr4 {
                    family,
                    port,
                    address: v.ip().octets(),
                    padding: [0; 8],
                };
                // SAFETY: connect reads the initialized IPv4 address during this call only.
                unsafe { connect(fd, (&raw const addr).cast(), size_of::<Addr4>() as u32) }
            }
            SocketAddr::V6(v) => {
                let addr = Addr6 {
                    family,
                    port,
                    flow: v.flowinfo().to_be(),
                    address: v.ip().octets(),
                    scope: v.scope_id(),
                };
                // SAFETY: same ownership and extent as IPv4, with the IPv6 layout.
                unsafe { connect(fd, (&raw const addr).cast(), size_of::<Addr6>() as u32) }
            }
        };
        if rc < 0 {
            let e = io::Error::last_os_error();
            if e.raw_os_error() != Some(EINPROGRESS) {
                return Err(e);
            }
            let mut ready = Ready::default();
            let id = ready.interest(&stream, false, true).unwrap();
            let left = timeout.saturating_sub(start.elapsed());
            ready.wait(left.as_nanos().div_ceil(1_000_000) as i32)?;
            if !ready.signaled(id) {
                return Err(ErrorKind::TimedOut.into());
            }
            if let Some(e) = stream.take_error()? {
                return Err(e);
            }
        }
        stream.set_nonblocking(false)?;
        Ok(stream)
    }
}

#[cfg(all(test, any(target_os = "linux", target_os = "android")))]
mod tests {
    use super::*;
    use crate::{Policy, Shared};
    use std::io::ErrorKind;
    use std::net::TcpListener;
    use std::sync::{
        atomic::{AtomicUsize, Ordering::SeqCst},
        Arc,
    };

    const WAIT: Duration = Duration::from_secs(3);
    fn plain() -> Policy {
        Policy::compile("MATCH,DIRECT").unwrap()
    }

    #[test]
    fn protection_precedes_connect_and_denial_survives_hot_reload() {
        let seen = Arc::new(AtomicUsize::new(0));
        let checks = seen.clone();
        let shared = Shared::new(plain().with_socket_protector(move |_| {
            checks.fetch_add(1, SeqCst);
            Err(ErrorKind::PermissionDenied.into())
        }));
        shared.replace_policy(Policy::compile("DNS,127.0.0.1:53,A\nMATCH,DIRECT").unwrap());
        let server = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        server.set_nonblocking(true).unwrap();
        let udp = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        udp.set_nonblocking(true).unwrap();
        let p = shared.policy.read().unwrap();
        assert_eq!(
            p.sockets
                .tcp(server.local_addr().unwrap(), WAIT)
                .unwrap_err()
                .kind(),
            ErrorKind::PermissionDenied
        );
        assert_eq!(
            p.sockets.udp(udp.local_addr().unwrap()).unwrap_err().kind(),
            ErrorKind::PermissionDenied
        );
        assert_eq!(
            p.resolver()
                .unwrap()
                .resolve("unused.test")
                .unwrap_err()
                .kind(),
            ErrorKind::PermissionDenied
        );
        assert_eq!(seen.load(SeqCst), 3);
        assert_eq!(server.accept().unwrap_err().kind(), ErrorKind::WouldBlock);
        assert_eq!(
            udp.recv_from(&mut [0; 1]).unwrap_err().kind(),
            ErrorKind::WouldBlock
        );
    }

    #[test]
    fn both_address_families_can_connect_only_after_approval() {
        for ip in ["127.0.0.1", "::1"] {
            let server = TcpListener::bind((ip, 0)).unwrap();
            let tcp = plain().with_socket_protector(|fd| {
                assert!(TcpStream::from(fd.try_clone_to_owned()?)
                    .peer_addr()
                    .is_err());
                Ok(())
            });
            let dest = server.local_addr().unwrap();
            let stream = tcp.sockets.tcp(dest, WAIT).unwrap();
            assert_eq!(stream.peer_addr().unwrap(), dest);
            assert_eq!(server.accept().unwrap().1, stream.local_addr().unwrap());
            let endpoint = UdpSocket::bind((ip, 0)).unwrap();
            let udp = plain().with_socket_protector(|fd| {
                assert!(UdpSocket::from(fd.try_clone_to_owned()?)
                    .peer_addr()
                    .is_err());
                Ok(())
            });
            let dest = endpoint.local_addr().unwrap();
            assert_eq!(udp.sockets.udp(dest).unwrap().peer_addr().unwrap(), dest);
        }
    }
}
