//! Fixed owned loopback QA only. No caller-supplied host, port or data.
use crate::QaResult;
use std::io::{Read, Write};
use std::net::{Ipv4Addr, Shutdown, TcpListener, TcpStream};
use std::thread;
use std::time::{Duration, Instant};

const BLOCK: usize = 64 * 1024;
const DEADLINE: Duration = Duration::from_secs(3);

fn listener() -> QaResult<(TcpListener, std::net::SocketAddr)> {
    let server = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
    let address = server.local_addr()?;
    server.set_nonblocking(true)?;
    Ok((server, address))
}

fn configure(stream: &TcpStream) -> QaResult<()> {
    stream.set_nonblocking(false)?;
    stream.set_read_timeout(Some(DEADLINE))?;
    stream.set_write_timeout(Some(DEADLINE))?;
    Ok(())
}

fn accept(listener: TcpListener) -> QaResult<TcpStream> {
    let started = Instant::now();
    loop {
        match listener.accept() {
            Ok((stream, address)) => {
                assert!(address.ip().is_loopback());
                configure(&stream)?;
                return Ok(stream);
            }
            Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                if started.elapsed() >= DEADLINE {
                    return Err("owned accept deadline".into());
                }
                thread::sleep(Duration::from_millis(1));
            }
            Err(error) => return Err(error.into()),
        }
    }
}

fn connect(address: std::net::SocketAddr) -> QaResult<TcpStream> {
    assert!(address.ip().is_loopback());
    let stream = TcpStream::connect_timeout(&address, DEADLINE)?;
    configure(&stream)?;
    Ok(stream)
}

fn verify(bytes: &[u8]) {
    assert_eq!(bytes.len(), BLOCK);
    for (index, value) in bytes.iter().enumerate() {
        assert_eq!(*value, (index % 251) as u8);
    }
}

fn echo_server(stream: &mut (impl Read + Write)) -> QaResult<()> {
    let mut block = [0u8; BLOCK];
    stream.read_exact(&mut block)?;
    verify(&block);
    stream.write_all(&block)?;
    stream.flush()?;
    Ok(())
}

fn echo_client(stream: &mut (impl Read + Write)) -> QaResult<()> {
    let mut block = [0u8; BLOCK];
    for (index, value) in block.iter_mut().enumerate() {
        *value = (index % 251) as u8;
    }
    stream.write_all(&block)?;
    stream.flush()?;
    block.fill(0);
    stream.read_exact(&mut block)?;
    verify(&block);
    Ok(())
}

#[cfg(not(feature = "tls"))]
pub(super) fn matched() -> QaResult<()> {
    let (listener, address) = listener()?;
    let server = thread::spawn(move || -> QaResult<()> {
        let mut stream = accept(listener)?;
        echo_server(&mut stream)?;
        stream.shutdown(Shutdown::Write)?;
        assert_eq!(stream.read(&mut [0u8])?, 0);
        Ok(())
    });
    let mut client = connect(address)?;
    echo_client(&mut client)?;
    assert_eq!(client.read(&mut [0u8])?, 0);
    client.shutdown(Shutdown::Write)?;
    server.join().map_err(|_| "owned plain server panic")??;
    println!("WEAVE_OWNED_MATCHED_GREEN plain bytes_each={BLOCK}");
    Ok(())
}

#[cfg(feature = "tls")]
mod tls {
    use super::*;
    use rustls::pki_types::pem::PemObject;
    use rustls::pki_types::{CertificateDer, PrivateKeyDer, ServerName};
    use rustls::{
        ClientConfig, ClientConnection, RootCertStore, ServerConfig, ServerConnection, StreamOwned,
    };
    use std::io::ErrorKind;
    use std::path::Path;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{mpsc, Arc};

    fn configs(mode: &str) -> QaResult<(Arc<ClientConfig>, Arc<ServerConfig>)> {
        let directory =
            std::env::var_os("WEAVE_RUSTLS_QA_DIRECTORY").ok_or("missing synthetic fixtures")?;
        let directory = Path::new(&directory);
        let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
        let mut roots = RootCertStore::empty();
        let root = if mode == "untrusted" {
            "other.pem"
        } else {
            "root.pem"
        };
        roots.add(CertificateDer::from_pem_file(directory.join(root))?)?;
        let client = ClientConfig::builder_with_provider(provider.clone())
            .with_protocol_versions(&[&rustls::version::TLS13])?
            .with_root_certificates(roots)
            .with_no_client_auth();
        let server = ServerConfig::builder_with_provider(provider)
            .with_protocol_versions(&[&rustls::version::TLS13])?
            .with_no_client_auth()
            .with_single_cert(
                vec![CertificateDer::from_pem_file(directory.join("leaf.pem"))?],
                PrivateKeyDer::from_pem_file(directory.join("leaf.key"))?,
            )?;
        Ok((Arc::new(client), Arc::new(server)))
    }

    fn client_stream(
        config: Arc<ClientConfig>,
        tcp: TcpStream,
        mode: &str,
    ) -> QaResult<StreamOwned<ClientConnection, TcpStream>> {
        let name = ServerName::try_from(if mode == "wrong-name" {
            "wrong.test"
        } else {
            "fixture.test"
        })?;
        let mut connection = ClientConnection::new(config, name)?;
        connection.set_buffer_limit(Some(BLOCK));
        Ok(StreamOwned::new(connection, tcp))
    }

    fn server_stream(
        config: Arc<ServerConfig>,
        tcp: TcpStream,
    ) -> QaResult<StreamOwned<ServerConnection, TcpStream>> {
        let mut connection = ServerConnection::new(config)?;
        connection.set_buffer_limit(Some(BLOCK));
        Ok(StreamOwned::new(connection, tcp))
    }

    pub(super) fn exchange(ragged: bool) -> QaResult<()> {
        let (client, server) = configs("valid")?;
        let (listener, address) = listener()?;
        let peer = thread::spawn(move || -> QaResult<()> {
            let mut stream = server_stream(server, accept(listener)?)?;
            echo_server(&mut stream)?;
            assert_eq!(
                stream.conn.protocol_version(),
                Some(rustls::ProtocolVersion::TLSv1_3)
            );
            if ragged {
                // Deliberate test-only raw FIN, not an authenticated closure.
                stream.sock.shutdown(Shutdown::Write)?;
            } else {
                stream.conn.send_close_notify();
                stream.flush()?;
                assert_eq!(stream.read(&mut [0u8])?, 0);
            }
            Ok(())
        });
        let mut stream = client_stream(client, connect(address)?, "valid")?;
        echo_client(&mut stream)?;
        assert_eq!(
            stream.conn.protocol_version(),
            Some(rustls::ProtocolVersion::TLSv1_3)
        );
        if ragged {
            assert_eq!(
                stream.read(&mut [0u8]).unwrap_err().kind(),
                ErrorKind::UnexpectedEof
            );
            println!("WEAVE_OWNED_RAGGED_GREEN");
        } else {
            assert_eq!(stream.read(&mut [0u8])?, 0);
            stream.conn.send_close_notify();
            stream.flush()?;
            println!("WEAVE_OWNED_MATCHED_GREEN tls13 bytes_each={BLOCK}");
        }
        peer.join().map_err(|_| "owned TLS server panic")??;
        Ok(())
    }

    pub(super) fn reject(mode: &'static str) -> QaResult<()> {
        let (client, server) = configs(mode)?;
        let (listener, address) = listener()?;
        let peer = thread::spawn(move || -> QaResult<()> {
            let mut tls = server_stream(server, accept(listener)?)?;
            let result = tls.read(&mut [0u8]);
            assert!(
                result.is_err() || matches!(result, Ok(0)),
                "unexpected application byte"
            );
            Ok(())
        });
        let mut tls = client_stream(client, connect(address)?, mode)?;
        let error = tls
            .read(&mut [0u8])
            .expect_err("invalid server certificate admitted");
        assert!(matches!(
            error
                .get_ref()
                .and_then(|inner| inner.downcast_ref::<rustls::Error>()),
            Some(rustls::Error::InvalidCertificate(_))
        ));
        drop(tls);
        peer.join().map_err(|_| "owned trust peer panic")??;
        println!("WEAVE_OWNED_TRUST_GREEN {mode} app_bytes=0");
        Ok(())
    }

    pub(super) fn cancel() -> QaResult<()> {
        let (client, server) = configs("valid")?;
        let (listener, address) = listener()?;
        let (ready_tx, ready_rx) = mpsc::sync_channel(1);
        let (stop_tx, stop_rx) = mpsc::sync_channel(1);
        let peer = thread::spawn(move || -> QaResult<()> {
            let mut stream = server_stream(server, accept(listener)?)?;
            let mut marker = [0];
            stream.read_exact(&mut marker)?;
            assert_eq!(marker, [17]);
            // No response: this fixture holds the authenticated client read.
            ready_tx.send(())?;
            stop_rx.recv_timeout(DEADLINE)?;
            let terminal = stream
                .read(&mut [0u8])
                .expect_err("peer closure was not abortive");
            assert!(matches!(
                terminal.kind(),
                ErrorKind::UnexpectedEof
                    | ErrorKind::ConnectionReset
                    | ErrorKind::ConnectionAborted
            ));
            Ok(())
        });
        let mut stream = client_stream(client, connect(address)?, "valid")?;
        stream.write_all(&[17])?;
        stream.flush()?;
        ready_rx.recv_timeout(DEADLINE)?;
        // The Windows owned-socket clone shutdown did not reliably wake a
        // blocking read. Keep one stream owner and observe a bounded polling
        // timeout plus explicit cancellation; do not mistake peer EOF for it.
        stream
            .sock
            .set_read_timeout(Some(Duration::from_millis(25)))?;
        let pending = stream
            .read(&mut [0u8])
            .expect_err("held peer delivered data or EOF");
        assert!(matches!(
            pending.kind(),
            ErrorKind::WouldBlock | ErrorKind::TimedOut
        ));
        let canceled = Arc::new(AtomicBool::new(false));
        let signal = canceled.clone();
        let canceler = thread::spawn(move || {
            thread::sleep(Duration::from_millis(75));
            signal.store(true, Ordering::Release);
        });
        let began = Instant::now();
        let mut polls = 1;
        while !canceled.load(Ordering::Acquire) {
            let result = stream
                .read(&mut [0u8])
                .expect_err("held peer delivered data or EOF before cancellation");
            assert!(matches!(
                result.kind(),
                ErrorKind::WouldBlock | ErrorKind::TimedOut
            ));
            polls += 1;
            assert!(began.elapsed() < DEADLINE, "owner cancellation deadline");
        }
        let elapsed = began.elapsed();
        canceler
            .join()
            .map_err(|_| "owned cancellation thread panic")?;
        assert!(elapsed < DEADLINE, "owner cancellation deadline");
        drop(stream);
        stop_tx.send(())?;
        peer.join().map_err(|_| "owned cancellation peer panic")??;
        println!(
            "WEAVE_OWNED_CANCEL_GREEN mode=owner-poll elapsed_ms={} polls={polls}",
            elapsed.as_millis()
        );
        Ok(())
    }
}

#[cfg(feature = "tls")]
pub(super) fn matched() -> QaResult<()> {
    tls::exchange(false)
}

#[cfg(feature = "tls")]
pub(super) fn conformance() -> QaResult<()> {
    tls::exchange(true)?;
    tls::reject("wrong-name")?;
    tls::reject("untrusted")?;
    tls::cancel()?;
    println!("WEAVE_OWNED_TLS_LIFECYCLE_GREEN cases=4");
    Ok(())
}
