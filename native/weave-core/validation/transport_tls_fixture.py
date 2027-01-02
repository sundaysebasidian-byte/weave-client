"""Owned Windows SslStream client / Python standard TLS server fixture.
The temporary key is generated solely for this synthetic test and deleted.
No production trust store, credentials, public endpoint, or arbitrary proxy.
"""
from pathlib import Path
import os
import queue
import socket
import ssl
import subprocess
import tempfile
import threading

PONG = bytes(range(8, 0, -1))
PING = bytes(range(1, 9))
SOURCE = Path(__file__).with_name("TransportTlsFixture.cs").resolve()


def run_pwsh(command, additions):
    env = os.environ.copy()
    env.update(additions)
    env["WEAVE_TLS_FIXTURE_SOURCE"] = str(SOURCE)
    subprocess.run(
        ["pwsh", "-NoProfile", "-NonInteractive", "-Command",
         "$ErrorActionPreference='Stop'; Add-Type -Path $env:WEAVE_TLS_FIXTURE_SOURCE; " + command],
        check=True, env=env, timeout=20,
    )


def exact(peer, n):
    data = bytearray()
    while len(data) < n:
        part = peer.recv(n - len(data))
        if not part:
            raise RuntimeError("early fixture EOF")
        data.extend(part)
    return bytes(data)


def fixture(directory, label, name, trust, cert, ca, cancel=False):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(directory / cert, directory / "leaf.key")
    outcomes = queue.Queue(maxsize=1)

    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(10)
        port = listener.getsockname()[1]

        def serve():
            count = 0
            try:
                with listener.accept()[0] as raw:
                    raw.settimeout(8)
                    with ctx.wrap_socket(raw, server_side=True, suppress_ragged_eofs=False) as peer:
                        if trust and not cancel:
                            payload = exact(peer, len(PING))
                            count = len(payload)
                            if payload != PING:
                                raise RuntimeError("payload mismatch")
                            peer.sendall(PONG)
                            if peer.recv(1) != b"":
                                raise RuntimeError("expected TLS orderly EOF")
                        else:
                            count = len(peer.recv(1))
                outcomes.put((count, None))
            except (ssl.SSLError, ConnectionResetError) as error:
                # For rejected trust or cancelled read only, the peer may abort TLS.
                outcomes.put((count, error))
            except BaseException as error:
                outcomes.put((count, error))

        worker = threading.Thread(target=serve, daemon=True)
        worker.start()
        print("TLS_HOST_CASE_BEGIN", label, flush=True)
        try:
            run_pwsh(
                "[TransportTlsFixture]::RunCase([int]$env:WEAVE_TLS_PORT, "
                "$env:WEAVE_TLS_CA, $env:WEAVE_TLS_IDENTITY, "
                "($env:WEAVE_TLS_TRUST -eq '1'), ($env:WEAVE_TLS_CANCEL -eq '1'))",
                {
                    "WEAVE_TLS_PORT": str(port),
                    "WEAVE_TLS_CA": str(directory / ca),
                    "WEAVE_TLS_IDENTITY": name,
                    "WEAVE_TLS_TRUST": str(int(trust)),
                    "WEAVE_TLS_CANCEL": str(int(cancel)),
                },
            )
        finally:
            worker.join(11)
            if worker.is_alive():
                raise RuntimeError("owned server did not retire")
        count, error = outcomes.get_nowait()
        if error is not None and (
            trust and not cancel
            or not isinstance(error, (ssl.SSLError, ConnectionResetError))
        ):
            raise RuntimeError("owned server failure: " + type(error).__name__) from error
        if count != (len(PING) if trust and not cancel else 0):
            raise RuntimeError("unexpected application bytes")
        listener.setblocking(False)
        try:
            second, _ = listener.accept()
        except BlockingIOError:
            pass
        else:
            second.close()
            raise RuntimeError("unexpected second connection")
        print("TLS_HOST_CASE_PASS", label, "app_bytes=", count, flush=True)


def main():
    with tempfile.TemporaryDirectory(prefix="weave-owned-tls-fixture-") as temporary:
        directory = Path(temporary)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        fixture(directory, "dns", "fixture.test", True, "leaf.pem", "root.pem")
        fixture(directory, "ip", "127.0.0.1", True, "leaf.pem", "root.pem")
        fixture(directory, "wrong-name", "wrong.test", False, "leaf.pem", "root.pem")
        fixture(directory, "untrusted", "fixture.test", False, "leaf.pem", "other.pem")
        fixture(directory, "expired", "fixture.test", False, "expired.pem", "root.pem")
        fixture(directory, "cancel-read", "fixture.test", True, "leaf.pem", "root.pem", True)
    if directory.exists():
        raise RuntimeError("synthetic fixture directory not removed")
    print("WEAVE_STANDARD_TLS_HOST_GREEN cases=6 dns-ip-trust wrong-name untrusted expired cancel-drain orderly-eof no-fallback cleanup")


if __name__ == "__main__":
    main()
