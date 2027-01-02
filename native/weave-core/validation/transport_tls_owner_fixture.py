"""Owned local TLS duplex lifecycle acceptance; no proxy or real endpoint."""
from pathlib import Path
import os
import queue
import socket
import ssl
import subprocess
import tempfile
import threading
from transport_tls_fixture import run_pwsh, exact

ROOT = Path(__file__).resolve().parent
PAYLOAD = bytes(i % 251 for i in range(64 * 1024))


def client(port, root, cancel, deadline):
    env = os.environ.copy()
    env.update({
        "WEAVE_OWNER_MAIN": str(ROOT / "TransportTlsFixture.cs"),
        "WEAVE_OWNER_SOURCE": str(ROOT / "BoundedTlsDuplex.cs"),
        "WEAVE_OWNER_TEST": str(ROOT / "TransportTlsOwnerFixture.cs"),
        "WEAVE_OWNER_PORT": str(port),
        "WEAVE_OWNER_CA": str(root),
        "WEAVE_OWNER_CANCEL": str(int(cancel)),
        "WEAVE_OWNER_DEADLINE": str(int(deadline)),
    })
    code = (
        "$ErrorActionPreference='Stop'; "
        "Add-Type -Path @($env:WEAVE_OWNER_MAIN,$env:WEAVE_OWNER_SOURCE,$env:WEAVE_OWNER_TEST); "
        "[TransportTlsOwnerFixture]::Run([int]$env:WEAVE_OWNER_PORT,"
        "$env:WEAVE_OWNER_CA,($env:WEAVE_OWNER_CANCEL -eq '1'),($env:WEAVE_OWNER_DEADLINE -eq '1'))"
    )
    subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", code],
                   env=env, check=True, timeout=20)


def case(directory, label, cancel, deadline=False):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(directory / "leaf.pem", directory / "leaf.key")
    result = queue.Queue(maxsize=1)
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
                        if not cancel and not deadline:
                            received = exact(peer, len(PAYLOAD))
                            count = len(received)
                            if received != PAYLOAD:
                                raise RuntimeError("caller buffer alias changed payload")
                            peer.sendall(received)
                        # This owner tests cancellation/disposal, not TLS half-close.
                        try:
                            trailing = peer.recv(1)
                        except (ssl.SSLEOFError, ConnectionResetError):
                            trailing = b""
                        if trailing:
                            raise RuntimeError("unexpected byte after owner close")
                result.put((count, None))
            except BaseException as error:
                result.put((count, error))

        worker = threading.Thread(target=serve, daemon=True)
        worker.start()
        print("TLS_DUPLEX_CASE_BEGIN", label, flush=True)
        try:
            client(port, directory / "root.pem", cancel, deadline)
        finally:
            worker.join(11)
            if worker.is_alive():
                raise RuntimeError("owned server did not retire")
        count, error = result.get_nowait()
        if error is not None:
            raise RuntimeError("owned TLS peer failure: " + type(error).__name__) from error
        if count != (0 if cancel or deadline else len(PAYLOAD)):
            raise RuntimeError("unexpected application byte count")
        listener.setblocking(False)
        try:
            other, _ = listener.accept()
        except BlockingIOError:
            pass
        else:
            other.close()
            raise RuntimeError("unexpected second connection")
        print("TLS_DUPLEX_CASE_PASS", label, "app_bytes=", count, flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="weave-owned-duplex-fixture-") as tmp:
        directory = Path(tmp)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        case(directory, "owned-copy", False)
        case(directory, "cancel-close", True)
        case(directory, "deadline-read", False, True)
    if directory.exists():
        raise RuntimeError("synthetic fixture directory not removed")
    print("WEAVE_TLS_DUPLEX_OWNER_GREEN bounded-copy duplicate-read cancel-drain deadline-drain close-once cleanup")
