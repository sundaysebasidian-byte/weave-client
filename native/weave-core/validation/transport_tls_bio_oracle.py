"""No-socket standard-library TLS closure oracle. Synthetic certificate only."""
from pathlib import Path
import ssl
import tempfile
from transport_tls_fixture import run_pwsh

LIMIT = 1024 * 1024
BLOCK = b"closure!"
MODES = ("orderly", "ragged", "wrong-name", "untrusted")


class Pair:
    def __init__(self, directory, version, mode):
        self.cin, self.cout, self.sin, self.sout = (ssl.MemoryBIO() for _ in range(4))
        self.moved = 0
        client = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        server = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        for context in (client, server):
            context.minimum_version = context.maximum_version = version
        client.load_verify_locations(cafile=directory / ("other.pem" if mode == "untrusted" else "root.pem"))
        assert client.check_hostname and client.verify_mode == ssl.CERT_REQUIRED
        server.load_cert_chain(directory / "leaf.pem", directory / "leaf.key")
        self.client = client.wrap_bio(self.cin, self.cout,
                                     server_hostname="wrong.test" if mode == "wrong-name" else "fixture.test")
        self.server = server.wrap_bio(self.sin, self.sout, server_side=True)

    def transfer(self):
        for source, target in ((self.cout, self.sin), (self.sout, self.cin)):
            count = source.pending
            if self.moved + count > LIMIT:
                raise RuntimeError("fixture ciphertext budget")
            if count:
                data = source.read(count)
                assert len(data) == count and target.write(data) == count
                self.moved += count

    def handshake(self):
        done = [False, False]
        for _ in range(64):
            for i, endpoint in enumerate((self.client, self.server)):
                if not done[i]:
                    try:
                        endpoint.do_handshake()
                        done[i] = True
                    except ssl.SSLWantReadError:
                        pass
                self.transfer()
            if all(done):
                return
        raise RuntimeError("fixture handshake iteration budget")

    def close_exchange(self):
        try:
            self.server.unwrap()
        except ssl.SSLWantReadError:
            self.transfer()
        else:
            raise RuntimeError("peer closure returned before reply")
        try:
            value = self.client.read(1)
            assert value == b""
        except ssl.SSLZeroReturnError:
            pass
        self.client.unwrap()
        self.transfer()
        self.server.unwrap()
        self.transfer()

    def observe(self, mode):
        version = self.client.version()
        assert self.client.write(BLOCK) == len(BLOCK)
        self.transfer()
        assert self.server.read(len(BLOCK)) == BLOCK
        assert self.server.write(BLOCK) == len(BLOCK)
        self.transfer()
        assert self.client.read(len(BLOCK)) == BLOCK
        if mode == "orderly":
            self.close_exchange()
            print("TLS_BIO_CASE_GREEN", version, mode, "authenticated-close", flush=True)
        else:
            # No alert is generated. Mark underlying memory transport at EOF.
            self.cin.write_eof()
            try:
                self.client.read(1)
            except ssl.SSLEOFError:
                print("TLS_BIO_CASE_GREEN", version, mode, "SSLEOFError", flush=True)
            else:
                raise RuntimeError("ragged EOF not rejected")


def fixture(directory, version, mode):
    print("TLS_BIO_CASE_BEGIN", version.name, mode, flush=True)
    pair = Pair(directory, version, mode)
    if mode in ("wrong-name", "untrusted"):
        try:
            pair.handshake()
        except ssl.SSLCertVerificationError:
            print("TLS_BIO_CASE_GREEN", version.name, mode, "certificate-rejected", flush=True)
        else:
            raise RuntimeError("strict trust rejected neither identity nor root")
        return
    pair.handshake()
    assert pair.client.version() == pair.server.version()
    pair.observe(mode)


if __name__ == "__main__":
    print("TLS_BIO_RUNTIME", ssl.OPENSSL_VERSION, flush=True)
    with tempfile.TemporaryDirectory(prefix="weave-tls-bio-oracle-") as tmp:
        directory = Path(tmp)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        for version in (ssl.TLSVersion.TLSv1_2, ssl.TLSVersion.TLSv1_3):
            for mode in MODES:
                fixture(directory, version, mode)
    if directory.exists():
        raise RuntimeError("fixture directory not removed")
    print("WEAVE_TLS_BIO_ORACLE_GREEN cases=8 no-socket strict-trust closure-distinction cleanup")
