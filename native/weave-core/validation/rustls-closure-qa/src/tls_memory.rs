//! QA-only memory transport probe. No sockets, user settings or network endpoints.
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, ServerName};
use rustls::{
    ClientConfig, ClientConnection, Connection, ProtocolVersion, RootCertStore, ServerConfig,
    ServerConnection, SupportedProtocolVersion,
};
use std::error::Error;
use std::io::{self, Cursor, Read, Write};
use std::path::Path;
use std::sync::Arc;

type TestResult<T> = Result<T, Box<dyn Error>>;
const LIMIT: usize = 1 << 20;
const PAYLOAD: &[u8] = b"closure!";

fn pair(
    directory: &Path,
    version: &'static SupportedProtocolVersion,
    mode: &str,
) -> TestResult<(Connection, Connection)> {
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let mut root = RootCertStore::empty();
    root.add(CertificateDer::from_pem_file(directory.join(
        if mode == "untrusted" {
            "other.pem"
        } else {
            "root.pem"
        },
    ))?)?;
    let client = ClientConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[version])?
        .with_root_certificates(root)
        .with_no_client_auth();
    let server = ServerConfig::builder_with_provider(provider)
        .with_protocol_versions(&[version])?
        .with_no_client_auth()
        .with_single_cert(
            vec![CertificateDer::from_pem_file(directory.join("leaf.pem"))?],
            PrivateKeyDer::from_pem_file(directory.join("leaf.key"))?,
        )?;
    let name = ServerName::try_from(if mode == "wrong-name" {
        "wrong.test"
    } else {
        "fixture.test"
    })?;
    let mut client = Connection::Client(ClientConnection::new(Arc::new(client), name)?);
    let mut server = Connection::Server(ServerConnection::new(Arc::new(server))?);
    client.set_buffer_limit(Some(64 * 1024));
    server.set_buffer_limit(Some(64 * 1024));
    Ok((client, server))
}

fn transfer(from: &mut Connection, to: &mut Connection, moved: &mut usize) -> TestResult<()> {
    for _ in 0..64 {
        if !from.wants_write() {
            return Ok(());
        }
        let mut wire = Vec::new();
        let count = from.write_tls(&mut wire)?;
        assert!(count > 0 && count == wire.len());
        *moved = moved.checked_add(count).ok_or("fixture byte overflow")?;
        assert!(*moved <= LIMIT, "fixture byte budget");
        let mut cursor = Cursor::new(wire.as_slice());
        for _ in 0..64 {
            if cursor.position() == count as u64 {
                break;
            }
            let count = to.read_tls(&mut cursor)?;
            assert!(count > 0, "unexpected transport EOF");
            to.process_new_packets()?;
        }
        assert_eq!(cursor.position(), count as u64);
    }
    Err("fixture transfer iteration budget".into())
}

fn handshake(
    client: &mut Connection,
    server: &mut Connection,
    moved: &mut usize,
) -> TestResult<()> {
    for _ in 0..64 {
        transfer(client, server, moved)?;
        transfer(server, client, moved)?;
        if !client.is_handshaking() && !server.is_handshaking() {
            return Ok(());
        }
    }
    Err("fixture handshake iteration budget".into())
}

fn assert_read(c: &mut Connection, expected: &[u8]) -> TestResult<()> {
    let mut value = [0u8; PAYLOAD.len()];
    c.reader().read_exact(&mut value)?;
    assert_eq!(&value, expected);
    Ok(())
}

fn fixture(
    directory: &Path,
    version: &'static SupportedProtocolVersion,
    expected: ProtocolVersion,
    mode: &str,
) -> TestResult<()> {
    let (mut client, mut server) = pair(directory, version, mode)?;
    let mut moved = 0;
    let hand = handshake(&mut client, &mut server, &mut moved);
    if mode == "wrong-name" || mode == "untrusted" {
        let error = hand.expect_err("invalid certificate admitted");
        assert!(matches!(
            error.downcast_ref::<rustls::Error>(),
            Some(rustls::Error::InvalidCertificate(_))
        ));
        println!("WEAVE_RUSTLS_CASE_GREEN {expected:?} {mode} certificate-rejected");
        return Ok(());
    }
    hand?;
    assert_eq!(client.protocol_version(), Some(expected));
    assert_eq!(server.protocol_version(), Some(expected));
    client.writer().write_all(PAYLOAD)?;
    transfer(&mut client, &mut server, &mut moved)?;
    assert_read(&mut server, PAYLOAD)?;
    server.writer().write_all(PAYLOAD)?;
    transfer(&mut server, &mut client, &mut moved)?;
    assert_read(&mut client, PAYLOAD)?;
    // The empty-buffer result is never an EOF witness.
    assert_eq!(client.reader().read(&mut [])?, 0);
    assert_eq!(
        client.reader().read(&mut [0]).unwrap_err().kind(),
        io::ErrorKind::WouldBlock
    );
    if mode == "orderly" {
        server.send_close_notify();
        transfer(&mut server, &mut client, &mut moved)?;
        assert_eq!(client.reader().read(&mut [0])?, 0);
        client.send_close_notify();
        transfer(&mut client, &mut server, &mut moved)?;
        assert_eq!(server.reader().read(&mut [0])?, 0);
        println!("WEAVE_RUSTLS_CASE_GREEN {expected:?} {mode} authenticated-close");
    } else {
        assert_eq!(mode, "ragged");
        // An EOF on the fixed memory transport without authenticated alert.
        assert_eq!(client.read_tls(&mut io::empty())?, 0);
        client.process_new_packets()?;
        assert_eq!(
            client.reader().read(&mut [0]).unwrap_err().kind(),
            io::ErrorKind::UnexpectedEof
        );
        println!("WEAVE_RUSTLS_CASE_GREEN {expected:?} {mode} UnexpectedEof");
    }
    Ok(())
}

pub(super) fn run() -> TestResult<()> {
    // Only invoked by the QA runner's existing ephemeral synthetic CA generator.
    let directory =
        std::env::var_os("WEAVE_RUSTLS_QA_DIRECTORY").ok_or("missing synthetic fixtures")?;
    let directory = Path::new(&directory);
    for (version, expected) in [
        (&rustls::version::TLS12, ProtocolVersion::TLSv1_2),
        (&rustls::version::TLS13, ProtocolVersion::TLSv1_3),
    ] {
        for mode in ["orderly", "ragged", "wrong-name", "untrusted"] {
            println!("WEAVE_RUSTLS_CASE_BEGIN {expected:?} {mode}");
            fixture(directory, version, expected, mode)?;
        }
    }
    println!("WEAVE_RUSTLS_CLOSURE_GREEN cases=8 no-socket strict-trust three-state");
    Ok(())
}
