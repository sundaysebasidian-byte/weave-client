"""Isolated test adapter. The only upstream sockets are local fixtures."""
import ctypes as c
import ipaddress
import os
from pathlib import Path
import platform
import socket
import socketserver
import struct
import subprocess
import threading
import time
from contextlib import contextmanager, ExitStack
from collections import Counter

WRITE = c.CFUNCTYPE(c.c_int32, c.c_void_p, c.c_void_p, c.c_size_t)
PTR = c.c_void_p
SIZE = c.c_size_t
U32 = c.c_uint32
V4 = "198.18.0.2"
V6 = "fdfe:dcba:9876:1::2"
# Desktop smoke uses the application's addresses. Linux repeats Windows slot 2.
APP_V4 = V4 if platform.system() == "Darwin" else "198.19.128.2"
APP_V6 = "fdfe:dcba:9876::2" if platform.system() == "Darwin" else "fd57:6561:7665:2::2"
APP_POOL = ipaddress.ip_network("198.18.0.0/16" if platform.system() == "Darwin" else "198.19.128.0/18")
LOCAL = ("127.0.0.1", 0)
LIMIT = 8
SAMPLES = 128
BURSTS = 8 if platform.system() == "Darwin" else 1


class Stats(c.Structure):
    _fields_ = [(k, SIZE) for k in ("active_tcp", "active_udp", "connecting")] + [
        (k, c.c_uint64) for k in "received emitted invalid rejected overloaded failed tcp_retransmits tcp_uploaded tcp_downloaded udp_sent udp_received udp_dropped dns_questions link_control echo_replies ignored_multicast".split()]

    def values(self):
        return {k: getattr(self, k) for k, _ in self._fields_}


class Engine:
    def __init__(self, rules, callbacks=None):
        name = {"Linux": "libweave_lab.so", "Darwin": "libweave_lab.dylib", "Windows": "weave_lab.dll"}
        lib = self.lib = c.CDLL(str(Path("target/release/examples", name[platform.system()]).resolve()))
        lib.weave_lab_tun_open_v2.argtypes = [PTR, SIZE, PTR, SIZE, SIZE]
        lib.weave_lab_tun_open_v2.restype = PTR
        lib.weave_lab_tun_set_addresses_v1.argtypes = [PTR, PTR, SIZE]
        lib.weave_lab_tun_apply_v2.argtypes = [PTR, PTR, SIZE, PTR]
        lib.weave_lab_tun_step.argtypes = [PTR, PTR, SIZE, U32, WRITE, PTR]
        if platform.system() != "Windows":
            lib.weave_lab_tun_wait_fd.argtypes = [PTR, c.c_int, U32, WRITE, PTR]
        lib.weave_lab_tun_waker.argtypes = [PTR]
        lib.weave_lab_tun_waker.restype = PTR
        lib.weave_lab_tun_wake.argtypes = [PTR]
        lib.weave_lab_tun_waker_close.argtypes = [PTR]
        lib.weave_lab_tun_waker_close.restype = None
        lib.weave_lab_tun_stats_v1.argtypes = [PTR, c.POINTER(Stats), SIZE]
        lib.weave_lab_tun_close.argtypes = [PTR]
        lib.weave_lab_tun_close.restype = None
        self.handle = lib.weave_lab_tun_open_v2(rules, len(rules), callbacks, 1500, 128)
        assert self.handle

    def addresses(self):
        packed = b"".join(ipaddress.ip_address(ip).packed for ip in
                          (APP_V4, APP_V6, APP_POOL.network_address, "fdfe:dcba:9876:1::"))
        packed += bytes([APP_POOL.prefixlen])
        return self.lib.weave_lab_tun_set_addresses_v1(self.handle, packed, len(packed))

    def apply(self, rules, callbacks=None):
        return self.lib.weave_lab_tun_apply_v2(self.handle, rules, len(rules), callbacks)

    def step(self, packet, wait, writer):
        rc = self.lib.weave_lab_tun_step(self.handle, packet, len(packet) if packet else 0, wait, writer, None)
        assert rc == 0, f"TUN step failed {rc}"

    def stats(self):
        result = Stats()
        assert self.lib.weave_lab_tun_stats_v1(self.handle, c.byref(result), c.sizeof(result)) == 0
        return result

    def close(self):
        self.lib.weave_lab_tun_close(self.handle)


class Dns(socketserver.BaseRequestHandler):
    def handle(self):
        q, server = self.request
        assert q[12:17] == self.server.label and q[17:] == b"\x04test\0\0\1\0\1"
        self.server.names += 1
        server.sendto(q[:2] + b"\x81\x80\0\1\0\1" + q[8:] +
                      bytes([192, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 127, 0, 0, 1]), self.client_address)


class Tcp(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(LIMIT)
        self.request.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        while data := self.request.recv(32768):
            self.request.sendall(data)
        self.request.sendall(b"closed")


class Udp(socketserver.BaseRequestHandler):
    def handle(self):
        packet, server = self.request
        server.sendto(packet, self.client_address)


@contextmanager
def fixture(kind, handler):
    with kind(LOCAL, handler) as server:
        server.names = 0
        thread = threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.shutdown()
            thread.join()


@contextmanager
def linux(app=False):
    import fcntl

    def ip(*args):
        subprocess.run(["ip", *args], check=True)

    if [dev for _, dev in socket.if_nameindex()] != ["lo"]:
        raise RuntimeError("run in a fresh isolated network namespace")
    ip("link", "set", "lo", "up")
    device = "weave-lab"
    fd = os.open("/dev/net/tun", os.O_RDWR | os.O_NONBLOCK)
    try:
        fcntl.ioctl(fd, 0x400454CA, struct.pack("16sH", device.encode(), 0x1001))
        ip("link", "set", device, "mtu", "1500", "up")
        ip("addr", "add", "198.19.128.1/18" if app else "198.18.0.1/16", "dev", device)
        if app:
            ip("-6", "addr", "add", "fd57:6561:7665:2::1/126", "dev", device, "nodad")
        ip("-6", "addr", "add", "fdfe:dcba:9876:1::1/112", "dev", device, "nodad")
        yield lambda: os.read(fd, 65535), lambda data: os.write(fd, data) == len(data), fd
    finally:
        os.close(fd)


@contextmanager
def macos(extra=(), app=False):
    # PF_SYSTEM kernel control. Closing the socket also removes the utun.
    with socket.socket(socket.PF_SYSTEM, socket.SOCK_DGRAM, socket.SYSPROTO_CONTROL) as dev:
        dev.connect("com.apple.net.utun_control")
        name = dev.getsockopt(socket.SYSPROTO_CONTROL, 2, 64).split(b"\0")[0].decode()
        assert name.startswith("utun") and name[4:].isdigit()
        subprocess.run(["ifconfig", name, "inet", "198.18.0.1", V4, "mtu", "1500", "up"], check=True)
        ipv6, prefix = ("fdfe:dcba:9876::1", "126") if app else ("fdfe:dcba:9876:1::1", "112")
        subprocess.run(["ifconfig", name, "inet6", ipv6, "prefixlen", prefix, "alias"], check=True)
        # No default route, resolver changes or access to other interfaces.
        for family, dest in [("-inet", "198.18.0.4"), ("-inet6", APP_V6 if app else V6), ("-inet6", "fdfe:dcba:9876:1::4"), *extra]:
            query = ["route", "-n", "get", family, dest]
            current = subprocess.run(query, text=True, capture_output=True)
            if "interface: " + name not in current.stdout:
                subprocess.run(["route", "-n", "add", family, "-host", dest, "-interface", name], check=True)
            assert "interface: " + name in subprocess.check_output(query, text=True)
        print("UTUN_INITIAL", dev.getsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF),
              dev.getsockopt(socket.SYSPROTO_CONTROL, 16), flush=True)
        dev.setblocking(False)

        def read():
            data = dev.recv(65535)
            assert struct.unpack("!I", data[:4])[0] in (socket.AF_INET, socket.AF_INET6)
            return data[4:]

        def write(data):
            family = socket.AF_INET if data[0] >> 4 == 4 else socket.AF_INET6
            return dev.send(struct.pack("!I", family) + data) == len(data) + 4

        yield read, write, dev.fileno()


def wintun(path):
    # Disposable Windows runner fixture only. The Rust library does not link or
    # distribute a driver. The pinned archive is the official signed build.
    import hashlib
    import io
    import urllib.request
    import zipfile

    with urllib.request.urlopen("https://www.wintun.net/builds/wintun-0.14.1.zip", timeout=60) as src:
        archive = src.read()
    if hashlib.sha256(archive).hexdigest() != "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51":
        raise ValueError("unexpected Wintun fixture digest")
    with zipfile.ZipFile(io.BytesIO(archive)) as src:
        path.write_bytes(src.read("wintun/bin/amd64/wintun.dll"))


def windows_addresses(name, app=False):
    subprocess.run(["powershell.exe", "-NoProfile", "-Command", """
            $ErrorActionPreference='Stop'
            $index=(Get-NetAdapter -Name @ADAPTER@).ifIndex
            foreach ($family in 'IPv4','IPv6') {
                Set-NetIPInterface -InterfaceIndex $index -AddressFamily $family -NlMtuBytes 1500 -DadTransmits 0 -PolicyStore ActiveStore
            }
            if (@APP@) {
                New-NetIPAddress -InterfaceIndex $index -IPAddress '198.19.128.1' -PrefixLength 18 -PolicyStore ActiveStore | Out-Null
                New-NetIPAddress -InterfaceIndex $index -IPAddress 'fd57:6561:7665:2::1' -PrefixLength 126 -PolicyStore ActiveStore | Out-Null
                New-NetRoute -InterfaceIndex $index -DestinationPrefix 'fdfe:dcba:9876:1::/112' -PolicyStore ActiveStore | Out-Null
            } else {
                New-NetIPAddress -InterfaceIndex $index -IPAddress '198.18.0.1' -PrefixLength 16 -PolicyStore ActiveStore | Out-Null
                New-NetIPAddress -InterfaceIndex $index -IPAddress 'fdfe:dcba:9876:1::1' -PrefixLength 112 -PolicyStore ActiveStore | Out-Null
            }
        """.replace("@ADAPTER@", name).replace("@APP@", "$true" if app else "$false")], check=True, timeout=45)


@contextmanager
def windows(app=False):
    path = Path(os.environ["RUNNER_TEMP"], "wintun.dll")
    wintun(path)
    lib = c.WinDLL(str(path), use_last_error=True)

    def api(name, result, *args):
        func = getattr(lib, "Wintun" + name)
        func.argtypes = args
        func.restype = result
        return func

    create = api("CreateAdapter", PTR, c.c_wchar_p, c.c_wchar_p, PTR)
    start = api("StartSession", PTR, PTR, U32)
    receive = api("ReceivePacket", PTR, PTR, c.POINTER(U32))
    release = api("ReleaseReceivePacket", None, PTR, PTR)
    allocate = api("AllocateSendPacket", PTR, PTR, U32)
    send = api("SendPacket", None, PTR, PTR)
    with ExitStack() as stack:
        adapter = create("WeaveLab", "WeaveResearch", None)
        if not adapter:
            raise c.WinError(c.get_last_error())
        stack.callback(api("CloseAdapter", None, PTR), adapter)
        session = start(adapter, 1024 * 1024)
        if not session:
            raise c.WinError(c.get_last_error())
        stack.callback(api("EndSession", None, PTR), session)
        windows_addresses("WeaveLab", app)

        def read():
            size = U32()
            packet = receive(session, c.byref(size))
            if not packet:
                error = c.get_last_error()
                if error == 259:  # ERROR_NO_MORE_ITEMS
                    return None
                raise c.WinError(error)
            try:
                return c.string_at(packet, size.value)
            finally:
                release(session, packet)

        def write(data):
            packet = allocate(session, len(data))
            if not packet:
                raise c.WinError(c.get_last_error())
            c.memmove(packet, data, len(data))
            send(session, packet)
            return True

        event = api("GetReadWaitEvent", PTR, PTR)(session)
        if not event:
            raise c.WinError(c.get_last_error())
        wait = c.WinDLL("kernel32", use_last_error=True).WaitForSingleObject
        wait.argtypes = [PTR, U32]
        wait.restype = U32

        def readable():
            result = wait(event, 100)
            if result not in (0, 258):
                raise c.WinError(c.get_last_error())
            return result == 0

        yield read, write, readable


@contextmanager
def pump(engine, adapter):
    stop = threading.Event()
    errors = []
    read, write, source = adapter
    drained = threading.Event()
    if platform.system() == "Darwin":
        engine.lib.weave_lab_tun_prepare_utun.argtypes = [PTR, c.c_int]
        assert engine.lib.weave_lab_tun_prepare_utun(engine.handle, source) == 0
    event_reader = callable(source)
    waker = engine.lib.weave_lab_tun_waker(engine.handle) if event_reader else None

    def notify():
        try:
            while not stop.is_set():
                if source():
                    drained.clear()
                    if stop.is_set():
                        return
                    assert engine.lib.weave_lab_tun_wake(waker) == 0
                    drained.wait()
        except Exception as error:
            errors.append(error)
    ignored = Counter()
    sent = set()
    repeats = Counter()

    @WRITE
    def send(_, data, n):
        try:
            packet = c.string_at(data, n)
            v = packet[0] >> 4
            off, proto = (40, packet[6]) if v == 6 else (20, packet[9])
            if proto == 6:
                flags = packet[off+13]
                size = n - off - (packet[off+12] >> 4)*4
                if size or flags & 3:
                    key = (v, packet[off:off+8], flags, size)
                    if key in sent:
                        repeats[(v, flags, size)] += 1
                    sent.add(key)
            return 0 if write(packet) else -1
        except OSError as error:
            errors.append(error)
            return -1

    def run():
        try:
            while not stop.is_set():
                count = 0
                for _ in range(32):
                    try:
                        frame = read()
                    except BlockingIOError:
                        break
                    if not frame:
                        break
                    before = engine.stats()
                    engine.step(frame, 0, send)
                    after = engine.stats()
                    if (before.invalid, before.rejected) != (after.invalid, after.rejected):
                        v = frame[0] >> 4
                        off, proto = (40, frame[6]) if v == 6 else ((frame[0] & 15) * 4, frame[9])
                        ip = ipaddress.ip_address(frame[24:40] if v == 6 else frame[16:20])
                        service = 0
                        if proto in (1, 58):
                            service = frame[off]
                        if proto in (6, 17):
                            port, = struct.unpack("!H", frame[off+2:off+4])
                            service = port if port in (53, 67, 68, 137, 138, 546, 547, 1900, 5353, 5355) else -1
                        ignored[(v, proto, ip.is_multicast, service, after.rejected > before.rejected)] += 1
                    count += 1
                if event_reader:
                    drained.set()
                    engine.step(None, 0 if count else 50, send)
                else:
                    status = engine.lib.weave_lab_tun_wait_fd(engine.handle, source, 0 if count else 50, send, None)
                    assert status == 0, f"TUN wait failed {status}"
        except Exception as error:
            errors.append(error)

    if event_reader:
        notifier = threading.Thread(target=notify)
        notifier.start()
    worker = threading.Thread(target=run)
    worker.start()
    try:
        yield
    finally:
        stop.set()
        drained.set()
        worker.join()
        if event_reader:
            notifier.join()
            engine.lib.weave_lab_tun_waker_close(waker)
        if repeats:
            print("TUN_REPEATS version/flags/length", dict(repeats), flush=True)
        if ignored:
            print("TUN_UNHANDLED version/protocol/multicast/service/rejected", dict(ignored), flush=True)
        if errors:
            raise errors[0]


def exact(sock, size):
    data = bytearray()
    while len(data) < size:
        part = sock.recv(size - len(data))
        assert part
        data.extend(part)
    return data


def measure(kind, version, send, recv):
    times = []
    for i in range(SAMPLES):
        block = bytes([i % 251])*64
        start = time.perf_counter_ns()
        send(block)
        assert recv() == block
        times.append((time.perf_counter_ns() - start) / 1000)
    times.sort()
    print(f"TUN_LATENCY v{version} {kind} samples={SAMPLES} p50_us={times[63]:.1f} p95_us={times[121]:.1f}", flush=True)


def traffic(version, tcp_port, udp_port):
    family, dns, qtype, width = ((socket.AF_INET, APP_V4, 1, 4) if version == 4 else
                                (socket.AF_INET6, APP_V6, 28, 16))
    q = b"\xa5\x5a\1\0\0\1" + bytes(6) + b"\4item\4test\0" + struct.pack("!HH", qtype, 1)
    with socket.socket(family, socket.SOCK_DGRAM) as client:
        client.settimeout(LIMIT)
        client.connect((dns, 53))
        client.send(q)
        reply = client.recv(512)
    assert reply[:2] == q[:2] and reply[2:8] == b"\x81\x80\0\1\0\1" and reply[12:len(q)] == q[12:]
    addr = str(ipaddress.ip_address(reply[-width:]))
    assert addr == (str(APP_POOL[4]) if version == 4 else "fdfe:dcba:9876:1::4")
    print(f"TUN_DNS v{version} {addr} via={dns}", flush=True)
    real = q[:13] + b"real" + q[17:-4] + b"\0\1\0\1"
    with socket.socket(family, socket.SOCK_DGRAM) as client:
        client.settimeout(LIMIT)
        client.connect((dns, 53))
        client.send(real)
        actual = client.recv(512)
        assert actual[12:len(real)] == real[12:] and actual[-4:] == b"\x7f\0\0\1"
    print(f"TUN_DNS_REAL v{version} split=ok", flush=True)
    with socket.create_connection((dns, 53), timeout=LIMIT) as client:
        frame = struct.pack("!H", len(q)) + q
        client.sendall(frame[:1])
        client.sendall(frame[1:] + frame)
        assert exact(client, 2*(len(reply)+2)) == 2*(struct.pack("!H", len(reply)) + reply)
        client.shutdown(socket.SHUT_WR)
        assert client.recv(1) == b""
    with socket.socket(family, socket.SOCK_DGRAM) as client:
        client.settimeout(LIMIT)
        client.connect((addr, udp_port))
        for n in (1, 128, 1451, 1024, 17, 4096, 6153):
            data = bytes(i % 251 for i in range(n))
            client.send(data)
            assert client.recv(8192) == data
        measure("udp", version, client.send, lambda: client.recv(2048))
    payload = bytes(range(251))*1045
    elapsed = []
    for run in range(BURSTS):
        with socket.create_connection((addr, tcp_port), timeout=LIMIT) as client:
            client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            if run == 0:
                measure("tcp", version, client.sendall, lambda: exact(client, 64))
            start = time.perf_counter()
            client.sendall(payload)
            client.shutdown(socket.SHUT_WR)
            assert exact(client, len(payload)) == payload
            assert exact(client, 6) == b"closed"
            assert client.recv(1) == b""
            elapsed.append(round((time.perf_counter()-start)*1000, 1))
    print(f"TUN_TRAFFIC v{version} tcp_bytes={len(payload)*BURSTS} bulk_ms={elapsed} udp={7+SAMPLES} max_udp=6153 half_close=ok", flush=True)
    return len(payload)*BURSTS+64*SAMPLES


def main():
    with ExitStack() as stack:
        system = platform.system()
        if system != "Linux" and os.environ.get("GITHUB_ACTIONS") != "true":
            raise RuntimeError("desktop device test requires a disposable runner")
        adapter = stack.enter_context({"Linux": linux, "Darwin": macos, "Windows": windows}[system](app=True))
        dns = stack.enter_context(fixture(socketserver.UDPServer, Dns))
        other = stack.enter_context(fixture(socketserver.UDPServer, Dns))
        dns.label, other.label = b"\4item", b"\4real"
        tcp = stack.enter_context(fixture(socketserver.ThreadingTCPServer, Tcp))
        udp = stack.enter_context(fixture(socketserver.UDPServer, Udp))
        rules = f"DNS,127.0.0.1:{dns.server_address[1]},A\nDNS-REAL,+.real.test\nDNS-POLICY,real.test,127.0.0.1:{other.server_address[1]},A\nDOMAIN,item.test,DIRECT\nMATCH,REJECT".encode()
        engine = Engine(rules)
        stack.callback(engine.close)
        assert engine.addresses() == 0
        assert engine.apply(b"MATCH,bad") == -1
        try:
            with pump(engine, adapter):
                count = sum(traffic(v, tcp.server_address[1], udp.server_address[1]) for v in (4, 6))
                time.sleep(0.1)
        finally:
            stats = engine.stats()
            print("TUN_STATS", stats.values(), flush=True)
        assert stats.active_tcp == stats.connecting == stats.failed == stats.overloaded == 0
        assert stats.tcp_uploaded == count + 4 * 29 and stats.tcp_downloaded == count + 12*BURSTS
        assert stats.udp_sent == stats.udp_received == 14+2*SAMPLES and stats.udp_dropped == 0
        assert stats.dns_questions == 8 and dns.names == other.names == 1
        assert engine.addresses() == -1
        assert engine.apply(b"MATCH,REJECT") == 0
        assert engine.stats().active_udp == 0
        print("TUN_DEVICE_OK", platform.system(), "ipv4 ipv6 dns tcp udp reload")


if __name__ == "__main__":
    main()
