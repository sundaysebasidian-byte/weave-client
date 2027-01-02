"""QA-only owned loopback TLS1.3 closure observation; no product transport."""
from pathlib import Path
import os
import queue
import socket
import ssl
import subprocess
import tempfile
import threading
from transport_tls_fixture import run_pwsh, exact, PING, PONG, SOURCE

CLOSURE = Path(__file__).with_name("TransportTlsClosureFixture.cs").resolve()


def client(port, root, mode):
    env = os.environ.copy()
    env.update({"WEAVE_TLS_SOURCE": str(SOURCE), "WEAVE_CLOSURE_SOURCE": str(CLOSURE),
                "WEAVE_CLOSURE_PORT": str(port), "WEAVE_CLOSURE_CA": str(root),
                "WEAVE_CLOSURE_MODE": mode})
    code = ("$ErrorActionPreference='Stop'; "
            "Add-Type -Path @($env:WEAVE_TLS_SOURCE,$env:WEAVE_CLOSURE_SOURCE); "
            "[TransportTlsClosureFixture]::Run([int]$env:WEAVE_CLOSURE_PORT,"
            "$env:WEAVE_CLOSURE_CA,$env:WEAVE_CLOSURE_MODE)")
    subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", code],
                   env=env, check=True, timeout=20)


def fixture(directory, mode):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ctx.maximum_version = ssl.TLSVersion.TLSv1_3
    ctx.load_cert_chain(directory / "leaf.pem", directory / "leaf.key")
    result = queue.Queue(maxsize=1)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(10)
        port = listener.getsockname()[1]

        def serve():
            stage = "accept"
            try:
                with listener.accept()[0] as raw:
                    raw.settimeout(8)
                    stage = "authenticate"
                    with ctx.wrap_socket(raw, server_side=True, suppress_ragged_eofs=False) as peer:
                        if peer.version() != "TLSv1.3":
                            raise RuntimeError("unexpected TLS protocol")
                        stage = "payload"
                        if exact(peer, len(PING)) != PING:
                            raise RuntimeError("wrong fixture payload")
                        if mode == "half-close":
                            stage = "expect-client-notify"
                            if peer.recv(1) != b"":
                                raise RuntimeError("missing client closure")
                        stage = "reply"
                        peer.sendall(PONG)
                        if mode == "ragged":
                            # Deliberate ordinary TCP FIN, without TLS close_notify.
                            # Test-only owner of this single local socket.
                            stage = "ragged"
                            with socket.socket(fileno=peer.detach()) as bare:
                                bare.shutdown(socket.SHUT_WR)
                        else:
                            stage = "exchange-notify"
                            # unwrap completes the TLS closure exchange.
                            with peer.unwrap():
                                pass
                result.put((stage, None))
            except BaseException as error:
                result.put((stage, error))

        worker = threading.Thread(target=serve, daemon=True)
        worker.start()
        print("TLS_CLOSURE_CASE_BEGIN", mode, flush=True)
        try:
            client(port, directory / "root.pem", mode)
        finally:
            worker.join(11)
            if worker.is_alive():
                raise RuntimeError("owned peer did not retire")
        stage, error = result.get_nowait()
        if error is not None:
            raise RuntimeError("owned TLS peer failure stage=" + stage) from error
        listener.setblocking(False)
        try:
            second, _ = listener.accept()
        except BlockingIOError:
            pass
        else:
            second.close()
            raise RuntimeError("unexpected second connection")
        print("TLS_CLOSURE_PEER_GREEN", mode, stage, flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="weave-closure-fixture-") as tmp:
        directory = Path(tmp)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        for mode in ("orderly", "ragged", "half-close"):
            fixture(directory, mode)
    if directory.exists():
        raise RuntimeError("fixture directory not removed")
    print("WEAVE_TLS_CLOSURE_OBSERVATION_GREEN TLS1.3 orderly-ragged-half-close cleanup")
