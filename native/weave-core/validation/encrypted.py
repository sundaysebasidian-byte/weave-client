"""Local encrypted DNS fixture. Test roots exist only in this temporary directory."""
from collections import Counter
import ctypes as c
from pathlib import Path
import os
import platform
import socket
import socketserver
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time


DEVICE = int(os.environ.get("WEAVE_DEVICE_SECONDS", "0"))
assert 0 <= DEVICE <= 17280
CYCLES = int(os.environ.get("WEAVE_TLS_CYCLES", "0"))
assert 0 <= CYCLES <= 17280 and CYCLES % 2 == 0


def contexts(directory):
    def openssl(*args):
        result = subprocess.run(["openssl", *args], cwd=directory, capture_output=True)
        if result.returncode:
            raise RuntimeError(result.stderr.decode())

    def context(cert):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(directory / (cert + ".pem"), directory / "leaf.key")
        return ctx

    # Avoid merging a machine's default CA extensions with explicit duplicates.
    (directory / "lab.cnf").write_text(
        "[req]\ndistinguished_name=subject\nx509_extensions=root\n[subject]\n"
        "[root]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\n"
        "subjectKeyIdentifier=hash\n"
    )
    (directory / "extensions").write_text(
        "basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\n"
        "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n"
        "extendedKeyUsage=serverAuth\nsubjectAltName=DNS:resolver.test,DNS:stall.test,DNS:untrusted.test,IP:127.0.0.1,IP:::1\n"
    )
    openssl("req", "-config", "lab.cnf", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", "leaf.key",
            "-subj", "/CN=resolver.test", "-out", "leaf.csr")
    for name in ("lab", "unknown"):
        openssl("req", "-config", "lab.cnf", "-new", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2",
                "-keyout", name + ".key", "-subj", "/CN=Weave Test " + name,
                "-out", name + ".ca")
        openssl("x509", "-req", "-in", "leaf.csr", "-CA", name + ".ca", "-CAkey", name + ".key",
                "-set_serial", "42", "-days", "1", "-extfile", "extensions", "-out", name + ".pem")
    openssl("x509", "-in", "lab.ca", "-outform", "DER", "-out", "lab.der")
    good, untrusted = context("lab"), context("unknown")

    def sni(sock, name, _context):
        sock.requested = name
        sock.hello_ns = time.perf_counter_ns()
        if name == "untrusted.test":
            sock.context = untrusted

    good.sni_callback = sni
    return good


BINDING = b"\0\1\0\0\1\0\3\2h2\0\3\0\2\x01\xbb"
RECORDS = {
    12: b"\4node\4test\0",
    15: b"\0\x0a\4mail\xc0\x11",  # The suffix of q000.test in the question.
    16: b"\3d\0x\1\xff",
    33: b"\0\0\0\5\x20\xfb\3srv\4test\0",
    64: BINDING,
    65: BINDING,
}


class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        raw = self.request
        raw.settimeout(20)
        raw.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        stream = self.server.ctx.wrap_socket(raw, server_side=True, do_handshake_on_connect=False)
        with stream:
            try:
                start = time.perf_counter_ns()
                stream.do_handshake()
                finish = time.perf_counter_ns()
                if stream.requested == "resolver.test":
                    self.server.handshakes.append(((stream.hello_ns - start) // 1000,
                                                   (finish - stream.hello_ns) // 1000,
                                                   stream.session_reused))
            except (ssl.SSLError, ConnectionError):
                self.server.count(getattr(stream, "requested", "missing") or "ip_rejected")
                return
            with stream.makefile("rb") as src:
                if stream.requested in ("wrong.test", "untrusted.test"):
                    # A TLS 1.3 client can report certificate rejection on the first read.
                    try:
                        assert not src.read(1), "request disclosed after invalid certificate"
                    except (ssl.SSLError, ConnectionResetError):
                        pass
                    self.server.count(stream.requested)
                    return
                if stream.requested == "resolver.test":
                    self.server.count("authenticated")
                received = False
                while True:
                    try:
                        first = src.read(2)
                    except (ssl.SSLError, ConnectionResetError) as error:
                        if stream.requested is not None and not isinstance(error, ConnectionResetError):
                            raise
                        first = b""
                    if not first:
                        if not received and stream.requested is None:
                            self.server.count("ip_rejected")
                        return
                    if not received and stream.requested is None:
                        self.server.count("ip_authenticated")
                    received = True
                    http = first == b"PO"
                    if http:
                        assert src.readline() == b"ST /dns-query HTTP/1.1\r\n"
                        headers = dict(line.decode().strip().split(": ", 1)
                                       for line in iter(src.readline, b"\r\n"))
                        if stream.requested is None:
                            port = self.server.server_port
                            assert headers["Host"] in (f"127.0.0.1:{port}", f"[::1]:{port}")
                            self.server.count("ipv6_host" if headers["Host"].startswith("[") else "ipv4_host")
                        else:
                            assert headers["Host"] == f"{stream.requested}:{self.server.server_port}"
                        assert "Connection" not in headers
                        assert headers["Accept"] == headers["Content-Type"] == "application/dns-message"
                        n = int(headers["Content-Length"])
                    else:
                        n, = struct.unpack(">H", first)
                    q = src.read(n)
                    assert len(q) == n and q[2:12] == b"\1\0\0\1" + bytes(6)
                    if http:
                        assert q[:2] == bytes(2)
                    if stream.requested == "stall.test":
                        self.server.count(stream.requested)
                        time.sleep(4)
                        return
                    assert stream.requested in ("resolver.test", None)
                    if stream.requested is None:
                        assert q[13:16] == b"ip-", "request disclosed after invalid IP identity"
                    kind, dns_class = struct.unpack(">HH", q[-4:])
                    assert dns_class == 1
                    self.server.count(("DoH" if http else "DoT") + str(kind))
                    if kind in RECORDS:
                        assert stream.requested == "resolver.test"
                        addr = RECORDS[kind]
                    else:
                        assert kind in (1, 28)
                        addr = socket.inet_aton("127.0.0.1") if kind == 1 else bytes(15) + b"\1"
                    prefix = b""
                    if q[12:-4] == b"\x08resolver\x04test\0":
                        assert kind == 1 and not http and stream.requested == "resolver.test"
                        self.server.count("bootstrap")
                        if sys.argv[1:] == ["android-loopback"]:
                            addr = socket.inet_aton("10.0.2.2")
                        # adb reverse listens on every loopback address. Use
                        # the second, direct emulator run for a real refusal.
                        if sys.argv[1:] != ["android"]:
                            prefix = (struct.pack(">HHHIH", 0xc00c, 1, 1, 120, 4) + socket.inet_aton("127.0.0.2")) * 2
                    data = (q[:2] + b"\x81\x80\0\1\0" + bytes([3 if prefix else 1]) + q[8:] + prefix
                            + struct.pack(">HHHIH", 0xc00c, kind, 1, 120, len(addr)) + addr)
                    if not http:
                        response = struct.pack(">H", len(data)) + data
                    else:
                        response = b"HTTP/1.1 200 OK\r\nContent-Type: application/dns-message\r\nAge: 7\r\n"
                        if kind == 1:
                            response += b"Content-Length: %d\r\n\r\n" % len(data) + data
                        elif q[13:18] == b"burst":
                            response = b"HTTP/1.1 103 Early Hints\r\nX_Trace: 1\r\n\r\n" + response
                            response += b"Transfer-Encoding: chunked\r\nTrailer: Server-Timing\r\n\r\n"
                            response += b'%x; key="dns;6"\r\n' % len(data) + data
                            response += b"\r\n0;fin\r\nServer-Timing: dns\r\n\r\n"
                        else:
                            response += b"Transfer-Encoding: chunked\r\n\r\n%x\r\n" % len(data) + data + b"\r\n0\r\n\r\n"
                    if q[13:19] == b"single":
                        stream.sendall(response)
                    else:
                        stream.sendall(response[:1])
                        stream.sendall(response[1:])


class Server(socketserver.ThreadingTCPServer):
    daemon_threads = True
    request_queue_size = 16

    def __init__(self, directory):
        super().__init__(("127.0.0.1", 0), Handler)
        self.server_port = self.server_address[1]
        self.ctx = contexts(directory)
        self.counts = Counter()
        self.handshakes = []
        self.lock = threading.Lock()

    def count(self, key):
        with self.lock:
            self.counts[key] += 1

    def handle_error(self, request, address):
        self.count("server_error")
        super().handle_error(request, address)


def linux(port, ca):
    ctx = ssl.create_default_context(cafile=str(ca))
    sessions = {}

    @c.CFUNCTYPE(c.c_void_p, c.c_char_p, c.c_uint16, c.c_char_p, c.c_void_p, c.c_uint32, c.c_uint32)
    def start(ip, number, name, data, length, ms):
        try:
            deadline = time.monotonic() + ms / 1000
            try:
                raw = socket.create_connection((ip.decode(), number), ms / 1000)
            except ConnectionRefusedError:
                return lib.weave_lab_tls_unreachable_v1()
            raw.settimeout(max(0.001, deadline - time.monotonic()))
            conn = ctx.wrap_socket(raw, server_hostname=name.decode())
            conn.settimeout(max(0.001, deadline - time.monotonic()))
            conn.sendall(c.string_at(data, length))
            sessions[id(conn)] = conn
            return id(conn)
        except OSError:
            return None

    @c.CFUNCTYPE(c.c_int32, c.c_void_p, c.c_void_p, c.c_uint32, c.c_uint32)
    def read(handle, buf, length, ms):
        sock = sessions[handle]
        sock.settimeout(ms / 1000)
        try:
            data = sock.recv(length)
            c.memmove(buf, data, len(data))
            return len(data)
        except OSError:
            return -1

    @c.CFUNCTYPE(None, c.c_void_p)
    def close(handle):
        sessions.pop(handle).close()

    @c.CFUNCTYPE(c.c_int32, c.c_void_p, c.c_void_p, c.c_uint32, c.c_uint32)
    def write(handle, data, length, ms):
        sock = sessions[handle]
        sock.settimeout(ms / 1000)
        try:
            sock.sendall(c.string_at(data, length))
            return 0
        except OSError:
            return -1

    table = (c.c_void_p * 4)(*(c.cast(f, c.c_void_p) for f in (start, read, close, write)))
    lib = c.CDLL("target/release/examples/libweave_lab.so")
    lib.weave_lab_tls_unreachable_v1.restype = c.c_void_p
    lib.weave_lab_probe_tls_v2.argtypes = [c.c_uint16, c.c_void_p]
    assert lib.weave_lab_probe_tls_v2(port, table) == 0 and not sessions


def windows_provider(port):
    return ["pwsh", "-NoProfile", "-Command",
                   '$ErrorActionPreference="Stop"; $env:PATH="$(Resolve-Path target/release/examples);$env:PATH"; '
                   'Add-Type -Path bridge/Probe.cs,bridge/DnsTls.cs; '
                   f"[DnsTls]::Test({port}, $env:WEAVE_TEST_CA)"]


def run(directory, server):
    port = server.server_port
    ca = directory / "lab.der"
    if sys.argv[1:] == ["vpn"]:
        command = ["bash", "validation/vpn/test.sh", str(port), str(ca)]
    elif sys.argv[1:] in (["android"], ["android-loopback"]):
        guest = "/data/local/tmp"
        direct = sys.argv[1] == "android-loopback"
        if not direct:
            mapping = "tcp:" + str(port)
            subprocess.run(["adb", "reverse", mapping, mapping], check=True)
        subprocess.run(["adb", "push", ca, guest + "/lab.der"], check=True)
        print("TLS_EMULATOR_TRANSPORT", "host-loopback" if direct else "adb-reverse", flush=True)
        command = ["adb", "shell", f"WEAVE_EMULATOR_LOOPBACK={int(direct)}", f"WEAVE_TLS_CYCLES={CYCLES}", f"CLASSPATH={guest}/classes.dex", "app_process", "/system/bin",
                   "WeaveProbe", guest + "/libweave_lab.so", guest + "/libprobe.so",
                   str(port), guest + "/lab.der"]
    elif platform.system() == "Windows":
        command = windows_provider(port)
        os.environ["WEAVE_TEST_CA"] = str(ca)
    elif platform.system() == "Darwin":
        command = ["target/probe", str(port), str(ca)]
    else:
        linux(port, directory / "lab.ca")
        return
    subprocess.run(command, check=True, timeout=150 + (DEVICE if sys.argv[1:] == ["vpn"] else CYCLES)*1.2)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp, Server(Path(tmp)) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run(Path(tmp), server)
        finally:
            server.shutdown()
            for reused in (False, True):
                spans = [(a,b) for a,b,r in server.handshakes if r == reused]
                if spans:
                    print(f"TLS_PEER resumed={int(reused)} count={len(spans)}"
                          f" hello_max_us={max(a for a,_ in spans)} finish_max_us={max(b for _,b in spans)}"
                          f" slow={sum(a+b >= 100000 for a,b in spans)}", flush=True)
            print("TLS_FIXTURE", dict(server.counts), flush=True)
        if sys.argv[1:] == ["vpn"]:
            n = DEVICE or 33
            assert server.counts == {"authenticated": 2, "DoH1": n, "DoH28": n, "DoT1": n, "DoT28": n}
            sys.exit(0)
        expected = 9 + 14 + 66 + 2 + 16 + 128 + 32 + CYCLES
        handshakes = server.counts.pop("authenticated")
        span = 30 if CYCLES % 60 == 0 else 1
        assert 13 + CYCLES // span <= handshakes <= 51 + CYCLES // span
        for kind in RECORDS:
            for proto in ("DoH", "DoT"):
                assert server.counts.pop(proto + str(kind)) == (33 if kind == 65 else 1)
        assert server.counts == {"DoH1": expected+24, "DoH28": expected, "DoT1": expected+25, "DoT28": expected,
                                 "bootstrap": 1,
                                 "ip_authenticated": 4, "ip_rejected": 2, "ipv4_host": 2, "ipv6_host": 2,
                                 "wrong.test": 2, "untrusted.test": 2, "stall.test": 2}
